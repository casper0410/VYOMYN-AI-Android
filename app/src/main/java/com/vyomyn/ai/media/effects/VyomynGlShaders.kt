package com.vyomyn.ai.media.effects

import android.content.Context
import android.opengl.GLES20
import androidx.annotation.OptIn
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import com.vyomyn.ai.domain.editing.TimelineEditorEngine
import com.vyomyn.ai.domain.model.MaskShape
import com.vyomyn.ai.domain.model.MotionEffectType
import com.vyomyn.ai.domain.model.VideoClip
import kotlin.math.abs

/**
 * Unified OpenGL ES 2.0/3.0 GPU fragment shader pass implementing:
 * - Luminance-weighted Highlights & Shadows (E22)
 * - True 3-channel HSL (Hue Shift, Saturation, Lightness) (E22)
 * - 5-tap Unsharp Mask Sharpness (E22)
 * - 9-tap Gaussian Blur (E21: BLUR)
 * - Radial Vignette (E21: VIGNETTE)
 * - Horizontal RGB Chromatic Aberration (E21: CHROMATIC)
 * - Deterministic Time-Seeded Scanline Glitch (E21: GLITCH)
 * - Signed-Distance Masks: Rectangle, Circle/Ellipse, Linear Split with feather & invert (E27)
 * - Per-frame Keyframed Opacity (E26)
 */
@OptIn(UnstableApi::class)
class VyomynUnifiedVideoEffect(
    private val clip: VideoClip
) : GlEffect {

    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram {
        return VyomynUnifiedShaderProgram(clip, useHdr)
    }

    override fun isNoOp(inputWidth: Int, inputHeight: Int): Boolean {
        return !needsShaderPass(clip)
    }

    companion object {
        fun needsShaderPass(clip: VideoClip): Boolean {
            val g = clip.colorGrade
            val hasColorShader = abs(g.highlights) > 0.005f ||
                abs(g.shadows) > 0.005f ||
                abs(g.hslHueShift) > 0.5f ||
                abs(g.hslSaturation) > 0.005f ||
                abs(g.hslLightness) > 0.005f ||
                g.sharpness > 0.005f
            val hasMotionShader = clip.motionEffect.type in setOf(
                MotionEffectType.BLUR,
                MotionEffectType.VIGNETTE,
                MotionEffectType.CHROMATIC,
                MotionEffectType.GLITCH
            ) && clip.motionEffect.intensity > 0.005f
            val hasMask = clip.mask.shape != MaskShape.NONE
            val hasOpacity = clip.transform.opacity < 0.995f || clip.keyframes.any { it.transform.opacity < 0.995f }
            return hasColorShader || hasMotionShader || hasMask || hasOpacity
        }
    }
}

@OptIn(UnstableApi::class)
private class VyomynUnifiedShaderProgram(
    private val clip: VideoClip,
    useHdr: Boolean
) : BaseGlShaderProgram(useHdr, /* texturePoolCapacity = */ 1) {

    private val glProgram: GlProgram
    private var texWidth = 1920
    private var texHeight = 1080

    init {
        try {
            glProgram = GlProgram(VERTEX_SHADER, FRAGMENT_SHADER)
            glProgram.setBufferAttribute(
                "aFramePosition",
                GlUtil.getNormalizedCoordinateBounds(),
                GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE
            )
        } catch (t: Throwable) {
            throw VideoFrameProcessingException(t)
        }
    }

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        texWidth = inputWidth.coerceAtLeast(1)
        texHeight = inputHeight.coerceAtLeast(1)
        return Size(texWidth, texHeight)
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        try {
            glProgram.use()
            glProgram.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
            glProgram.setFloatsUniform("uTexelSize", floatArrayOf(1f / texWidth.toFloat(), 1f / texHeight.toFloat()))

            val g = clip.colorGrade
            glProgram.setFloatUniform("uHighlights", g.highlights.coerceIn(-1f, 1f))
            glProgram.setFloatUniform("uShadows", g.shadows.coerceIn(-1f, 1f))
            glProgram.setFloatUniform("uHslHue", (g.hslHueShift / 360f).coerceIn(-0.5f, 0.5f))
            glProgram.setFloatUniform("uHslSat", g.hslSaturation.coerceIn(-1f, 1f))
            glProgram.setFloatUniform("uHslLight", g.hslLightness.coerceIn(-1f, 1f))
            glProgram.setFloatUniform("uSharpness", g.sharpness.coerceIn(0f, 1f))

            val fxActive = presentationTimeUs <= clip.motionEffect.durationUs
            val fxInt = if (fxActive) clip.motionEffect.intensity.coerceIn(0f, 1f) else 0f
            glProgram.setFloatUniform("uBlur", if (clip.motionEffect.type == MotionEffectType.BLUR) fxInt else 0f)
            glProgram.setFloatUniform("uVignette", if (clip.motionEffect.type == MotionEffectType.VIGNETTE) fxInt else 0f)
            glProgram.setFloatUniform("uChromatic", if (clip.motionEffect.type == MotionEffectType.CHROMATIC) fxInt else 0f)
            glProgram.setFloatUniform("uGlitch", if (clip.motionEffect.type == MotionEffectType.GLITCH) fxInt else 0f)
            glProgram.setFloatUniform("uTimeSec", (presentationTimeUs / 1_000_000.0).toFloat())

            val mask = clip.mask
            val maskType = when (mask.shape) {
                MaskShape.NONE -> 0
                MaskShape.RECTANGLE -> 1
                MaskShape.CIRCLE -> 2
                MaskShape.LINEAR_SPLIT -> 3
            }
            glProgram.setIntUniform("uMaskType", maskType)
            glProgram.setFloatsUniform("uMaskCenter", floatArrayOf(mask.centerX.coerceIn(0f, 1f), mask.centerY.coerceIn(0f, 1f)))
            glProgram.setFloatsUniform("uMaskSize", floatArrayOf(mask.width.coerceIn(0.05f, 1f), mask.height.coerceIn(0.05f, 1f)))
            glProgram.setFloatUniform("uMaskFeather", mask.feather.coerceIn(0.001f, 0.35f))
            glProgram.setIntUniform("uMaskInvert", if (mask.inverted) 1 else 0)

            val opacity = TimelineEditorEngine.interpolateTransform(clip, presentationTimeUs).opacity.coerceIn(0f, 1f)
            glProgram.setFloatUniform("uOpacity", opacity)

            glProgram.bindAttributesAndUniforms()
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GlUtil.checkGlError()
        } catch (t: Throwable) {
            throw VideoFrameProcessingException(t, presentationTimeUs)
        }
    }

    override fun release() {
        super.release()
        runCatching { glProgram.delete() }
    }

    companion object {
        private const val VERTEX_SHADER = """
            attribute vec4 aFramePosition;
            varying vec2 vTexCoord;
            void main() {
                gl_Position = aFramePosition;
                vTexCoord = vec2(aFramePosition.x * 0.5 + 0.5, aFramePosition.y * 0.5 + 0.5);
            }
        """

        private const val FRAGMENT_SHADER = """
            precision mediump float;
            uniform sampler2D uTexSampler;
            uniform vec2 uTexelSize;
            uniform float uHighlights;
            uniform float uShadows;
            uniform float uHslHue;
            uniform float uHslSat;
            uniform float uHslLight;
            uniform float uSharpness;
            uniform float uBlur;
            uniform float uVignette;
            uniform float uChromatic;
            uniform float uGlitch;
            uniform float uTimeSec;
            uniform int uMaskType;
            uniform vec2 uMaskCenter;
            uniform vec2 uMaskSize;
            uniform float uMaskFeather;
            uniform int uMaskInvert;
            uniform float uOpacity;
            varying vec2 vTexCoord;

            float hash12(vec2 p) {
                vec3 p3 = fract(vec3(p.xyx) * 0.1031);
                p3 += dot(p3, p3.yzx + 33.33);
                return fract((p3.x + p3.y) * p3.z);
            }

            vec3 rgb2hsl(vec3 c) {
                float maxC = max(max(c.r, c.g), c.b);
                float minC = min(min(c.r, c.g), c.b);
                float h = 0.0;
                float s = 0.0;
                float l = (maxC + minC) * 0.5;
                if (maxC != minC) {
                    float d = maxC - minC;
                    s = l > 0.5 ? d / (2.0 - maxC - minC) : d / (maxC + minC);
                    if (maxC == c.r) {
                        h = (c.g - c.b) / d + (c.g < c.b ? 6.0 : 0.0);
                    } else if (maxC == c.g) {
                        h = (c.b - c.r) / d + 2.0;
                    } else {
                        h = (c.r - c.g) / d + 4.0;
                    }
                    h /= 6.0;
                }
                return vec3(h, s, l);
            }

            float hue2rgb(float p, float q, float t) {
                float tt = t;
                if (tt < 0.0) tt += 1.0;
                if (tt > 1.0) tt -= 1.0;
                if (tt < 1.0 / 6.0) return p + (q - p) * 6.0 * tt;
                if (tt < 0.5) return q;
                if (tt < 2.0 / 3.0) return p + (q - p) * (2.0 / 3.0 - tt) * 6.0;
                return p;
            }

            vec3 hsl2rgb(vec3 hsl) {
                if (hsl.y <= 0.0001) return vec3(hsl.z);
                float q = hsl.z < 0.5 ? hsl.z * (1.0 + hsl.y) : hsl.z + hsl.y - hsl.z * hsl.y;
                float p = 2.0 * hsl.z - q;
                return vec3(
                    hue2rgb(p, q, hsl.x + 1.0 / 3.0),
                    hue2rgb(p, q, hsl.x),
                    hue2rgb(p, q, hsl.x - 1.0 / 3.0)
                );
            }

            void main() {
                vec2 uv = vTexCoord;

                // Glitch UV slice displacement (E21)
                if (uGlitch > 0.005) {
                    float band = floor(uv.y * 28.0);
                    float rnd = hash12(vec2(band, floor(uTimeSec * 18.0)));
                    if (rnd > 0.72) {
                        uv.x = clamp(uv.x + (rnd - 0.85) * 0.14 * uGlitch, 0.0, 1.0);
                    }
                }

                vec4 baseSample = texture2D(uTexSampler, uv);
                vec3 color = baseSample.rgb;

                // Chromatic aberration & glitch RGB split (E21)
                float chromaShift = (uChromatic * 0.012) + (uGlitch * 0.009);
                if (chromaShift > 0.0005) {
                    float r = texture2D(uTexSampler, vec2(clamp(uv.x + chromaShift, 0.0, 1.0), uv.y)).r;
                    float b = texture2D(uTexSampler, vec2(clamp(uv.x - chromaShift, 0.0, 1.0), uv.y)).b;
                    color = vec3(r, color.g, b);
                }

                // 9-tap Gaussian Blur (E21)
                if (uBlur > 0.005) {
                    vec2 stepUv = uTexelSize * (1.5 + uBlur * 6.5);
                    vec3 acc = color * 0.25;
                    acc += texture2D(uTexSampler, clamp(uv + vec2(stepUv.x, 0.0), 0.0, 1.0)).rgb * 0.125;
                    acc += texture2D(uTexSampler, clamp(uv - vec2(stepUv.x, 0.0), 0.0, 1.0)).rgb * 0.125;
                    acc += texture2D(uTexSampler, clamp(uv + vec2(0.0, stepUv.y), 0.0, 1.0)).rgb * 0.125;
                    acc += texture2D(uTexSampler, clamp(uv - vec2(0.0, stepUv.y), 0.0, 1.0)).rgb * 0.125;
                    acc += texture2D(uTexSampler, clamp(uv + vec2(stepUv.x, stepUv.y), 0.0, 1.0)).rgb * 0.0625;
                    acc += texture2D(uTexSampler, clamp(uv + vec2(-stepUv.x, stepUv.y), 0.0, 1.0)).rgb * 0.0625;
                    acc += texture2D(uTexSampler, clamp(uv + vec2(stepUv.x, -stepUv.y), 0.0, 1.0)).rgb * 0.0625;
                    acc += texture2D(uTexSampler, clamp(uv - vec2(stepUv.x, stepUv.y), 0.0, 1.0)).rgb * 0.0625;
                    color = acc;
                }

                // 5-tap Unsharp Mask Sharpness (E22)
                if (uSharpness > 0.005) {
                    vec3 n1 = texture2D(uTexSampler, clamp(uv + vec2(uTexelSize.x, 0.0), 0.0, 1.0)).rgb;
                    vec3 n2 = texture2D(uTexSampler, clamp(uv - vec2(uTexelSize.x, 0.0), 0.0, 1.0)).rgb;
                    vec3 n3 = texture2D(uTexSampler, clamp(uv + vec2(0.0, uTexelSize.y), 0.0, 1.0)).rgb;
                    vec3 n4 = texture2D(uTexSampler, clamp(uv - vec2(0.0, uTexelSize.y), 0.0, 1.0)).rgb;
                    vec3 blurLocal = (n1 + n2 + n3 + n4) * 0.25;
                    color = clamp(color + (color - blurLocal) * (uSharpness * 1.45), 0.0, 1.0);
                }

                // Luminance-weighted Highlights & Shadows (E22)
                if (abs(uHighlights) > 0.005 || abs(uShadows) > 0.005) {
                    float luma = dot(color, vec3(0.2126, 0.7152, 0.0722));
                    float highWeight = smoothstep(0.45, 1.0, luma);
                    float shadowWeight = 1.0 - smoothstep(0.0, 0.55, luma);
                    color += vec3(highWeight * uHighlights * 0.35 + shadowWeight * uShadows * 0.35);
                    color = clamp(color, 0.0, 1.0);
                }

                // True 3-channel HSL (E22)
                if (abs(uHslHue) > 0.001 || abs(uHslSat) > 0.005 || abs(uHslLight) > 0.005) {
                    vec3 hsl = rgb2hsl(color);
                    hsl.x = fract(hsl.x + uHslHue + 1.0);
                    hsl.y = clamp(hsl.y * (1.0 + uHslSat), 0.0, 1.0);
                    hsl.z = clamp(hsl.z + uHslLight * 0.35, 0.0, 1.0);
                    color = hsl2rgb(hsl);
                }

                // Radial Vignette (E21)
                if (uVignette > 0.005) {
                    vec2 centered = (uv - vec2(0.5)) * vec2(1.15, 1.0);
                    float dist = length(centered);
                    float vig = smoothstep(0.32, 0.85, dist) * uVignette * 0.85;
                    color *= (1.0 - vig);
                }

                // Signed-Distance Masks (E27)
                float maskFactor = 1.0;
                if (uMaskType == 1) {
                    vec2 halfSize = uMaskSize * 0.5;
                    vec2 d = abs(uv - uMaskCenter) - halfSize;
                    float sdf = length(max(d, 0.0)) + min(max(d.x, d.y), 0.0);
                    maskFactor = 1.0 - smoothstep(-uMaskFeather, uMaskFeather, sdf);
                } else if (uMaskType == 2) {
                    vec2 radius = max(uMaskSize * 0.5, vec2(0.01));
                    float d = length((uv - uMaskCenter) / radius) - 1.0;
                    maskFactor = 1.0 - smoothstep(-uMaskFeather, uMaskFeather, d);
                } else if (uMaskType == 3) {
                    float d = uv.x - uMaskCenter.x;
                    maskFactor = 1.0 - smoothstep(-uMaskFeather, uMaskFeather, d);
                }
                if (uMaskType > 0 && uMaskInvert == 1) {
                    maskFactor = 1.0 - maskFactor;
                }

                float finalAlpha = baseSample.a * maskFactor * uOpacity;
                gl_FragColor = vec4(color * maskFactor * uOpacity, finalAlpha);
            }
        """
    }
}
