package com.vyomyn.ai.media.effects

import android.content.Context
import android.graphics.*
import android.opengl.GLES20
import android.opengl.GLUtils
import androidx.annotation.OptIn
import androidx.media3.common.util.*
import androidx.media3.effect.*
import com.vyomyn.ai.ghost.creative.*
import kotlin.math.*

@OptIn(UnstableApi::class)
internal class GhostEffect(private val frames: CreativeFrames) : GlEffect {
    override fun toGlShaderProgram(context: Context,useHdr: Boolean): GlShaderProgram {
        require(!useHdr) { "GHOST effects require SDR" }
        return Program(frames)
    }
    override fun isNoOp(inputWidth: Int,inputHeight: Int) = false
}

@OptIn(UnstableApi::class)
private class Program(val frames: CreativeFrames) : BaseGlShaderProgram(false,1) {
    private val shader = GlProgram("""
        attribute vec4 position;
        varying vec2 uv;
        void main(){gl_Position=position;uv=.5+.5*position.xy;}
    ""","""
        precision highp float;
        uniform sampler2D video;
        uniform sampler2D plate;
        uniform sampler2D graphics;
        uniform float radius;
        uniform float weight;
        uniform float art;
        uniform float zoom;
        uniform float impact;
        uniform float scope;
        uniform float aspect;
        varying vec2 uv;
        vec2 reflectEdge(vec2 p){return 1.-abs(1.-abs(p));}
        void main(){
            vec2 picture=.5+(uv-.5)/(1.+zoom);
            vec4 v=texture2D(video,picture);
            if(radius>0.){
                for(int i=1;i<=13;i++){
                    if(float(i)>radius)break;
                    vec2 d=vec2(float(i)/1600.,0.);
                    v+=texture2D(video,reflectEdge(picture+d))+texture2D(video,reflectEdge(picture-d));
                }
                v/=1.+2.*radius;
            }
            vec2 p=vec2(uv.x,1.-uv.y);
            if(weight>0.){
                vec4 b=vec4(0.);
                for(int i=-2;i<=2;i++)for(int j=-1;j<=1;j++)
                    b+=texture2D(plate,reflectEdge(p+vec2(float(i)*.005375,float(j)*.0097222)));
                v=mix(v,b/15.,weight);
            }
            if(art>0.){
                vec4 a=texture2D(graphics,p);
                v=a+v*(1.-a.a);
            }
            vec2 c=(uv-.5)*vec2(aspect,1.);
            float dist=length(c);
            if(impact>0.){
                float edge=smoothstep(.27,.62,dist);
                v.rgb=mix(v.rgb,vec3(.96,.68,.32),impact*edge*.10);
            }
            if(scope>0.){
                float aperture=1.-scope*.40;
                v.rgb *= 1.-.48*scope*smoothstep(aperture-.11,aperture+.02,dist);
            }
            gl_FragColor=v;
        }
    """)
    private val art = Bitmap.createBitmap(800,360,Bitmap.Config.ARGB_8888)
    private val canvas = Canvas(art)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val id = IntArray(2)
    init {
        shader.setBufferAttribute("position",GlUtil.getNormalizedCoordinateBounds(),4)
        GLES20.glGenTextures(2,id,0)
        for (tex in id) {
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D,tex)
            for (k in intArrayOf(GLES20.GL_TEXTURE_MIN_FILTER,GLES20.GL_TEXTURE_MAG_FILTER))
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,k,GLES20.GL_LINEAR)
            for (k in intArrayOf(GLES20.GL_TEXTURE_WRAP_S,GLES20.GL_TEXTURE_WRAP_T))
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,k,GLES20.GL_CLAMP_TO_EDGE)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D,0,art,0)
        }
    }
    private var aspect = 1f
    override fun configure(inputWidth: Int,inputHeight: Int): Size {
        aspect = inputWidth.toFloat() / inputHeight
        return Size(inputWidth, inputHeight)
    }
    private fun drawArt(q: Direction.Accent,t: Long) {
        art.eraseColor(Color.TRANSPARENT)
        val j = (t-q.us)*.00006
        val age = (t-q.start)*.00006
        val left = (q.end-t)*.00006
        fun ease(x: Double) = x.coerceIn(0.0,1.0).let { it*it*(3-2*it) }
        fun sprite(b: Bitmap?,x: Float,y: Float,r: Float,s: Double) {
            paint.color = 0xffffb069.toInt()
            paint.alpha = (255*s).toInt().coerceIn(0,255)
            if (b == null) canvas.drawRect(x-r,y-1,x+r,y+1,paint)
            else {
                paint.colorFilter = PorterDuffColorFilter(paint.color or 0xff000000.toInt(),PorterDuff.Mode.SRC_IN)
                canvas.drawBitmap(b,null,RectF(x-r,y-r,x+r,y+r),paint)
                paint.colorFilter = null
            }
        }
        if (q.kind=="shutter") {
            val amount = ease((j+13)/13)*ease((16-j)/16)
            for (side in 0..1) {
                canvas.save()
                if (side==1) canvas.scale(-1f,1f,400f,180f)
                val x = (-100+amount*206).toFloat()
                paint.color = 0xdfff501d.toInt()
                canvas.drawPath(Path().apply {
                    moveTo(x,88f);lineTo(x+9,88f);lineTo(x-64,272f);lineTo(x-73,272f);close()
                },paint)
                sprite(frames.slash,x-32,180f,102f,amount*q.strength)
                canvas.restore()
            }
        } else {
            val right = frames.sides[q.us] ?: return
            val close = q.kind=="close"
            val a = ease(age/9)*ease(left/(if (close) 10 else 15))
            val x = (if (right) 568f else 34f)+24f*(1-ease(age/19)).toFloat()
            paint.color = 0xff0a0c14.toInt()
            paint.alpha = (172*a).toInt()
            canvas.drawRect(x-8,135f,x+204,216f,paint)
            paint.color = 0xffff6828.toInt()
            paint.alpha = (255*a).toInt()
            canvas.drawRect(x,144f,x+32,147f,paint)
            paint.typeface = Typeface.DEFAULT_BOLD
            paint.textSize = if (close) 38f else 45f
            paint.color = Color.WHITE
            paint.alpha = (255*a).toInt()
            canvas.drawText(if(close) "VYOMYN" else "GHOST",x,193f,paint)
            val s = exp(-(j/(if(j<0) 10 else 14)).pow(2))
            sprite(frames.star,x+192,201f,(20+42*s).toFloat(),s*a)
        }
    }
    override fun drawFrame(inputTexId: Int,presentationTimeUs: Long) {
        val t = presentationTimeUs
        val join = frames.plan.joins.firstOrNull { abs(t-it.us)<51000 }
        val q = frames.plan.accents.firstOrNull { t in it.start until it.end }
        var radius = 0
        var weight = 0f
        var overlay = false
        var image: Bitmap? = null
        if (join != null) {
            val dt = (t-join.us)*.00006
            val j = if (dt < 0) ceil(-dt).toInt()-1 else floor(dt).toInt()
            if (j in Direction.mix.indices) {
                image = frames.edges[if (dt < 0) -join.us else join.us]
                radius = Direction.width(j) * join.percent / 200
                if (image != null) weight = Direction.mix[j] * (join.percent / 100f)
            }
        }
        if (q != null) {
            drawArt(q,t)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE2)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D,id[1])
            GLUtils.texSubImage2D(GLES20.GL_TEXTURE_2D,0,0,0,art)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            overlay = true
        }
        shader.use()
        if (image != null) {
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D,id[0])
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D,0,image,0)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        }
        shader.setSamplerTexIdUniform("video",inputTexId,0)
        shader.setSamplerTexIdUniform("plate",id[0],1)
        shader.setSamplerTexIdUniform("graphics",id[1],2)
        shader.setFloatUniform("radius",radius.toFloat())
        shader.setFloatUniform("weight",weight)
        shader.setFloatUniform("art",if(overlay) 1f else 0f)
        val pulse = frames.plan.pulses.lastOrNull { t >= it.impactUs }?.takeIf { t < it.endUs }
        val impact = pulse?.let { (1f - (t - it.impactUs) / 110_000f).coerceIn(0f, 1f) * it.strength } ?: 0f
        val zoom = pulse?.takeIf { t >= it.zoomStartUs }?.let {
            sin(PI * (t - it.zoomStartUs) / (it.endUs - it.zoomStartUs)).pow(2).toFloat() * .045f
        } ?: 0f
        val scope = if (join != null && join.us in frames.plan.scopeJoins)
            (1f - abs(t - join.us) / 51_000f).coerceIn(0f, 1f) * (join.percent / 100f) else 0f
        shader.setFloatUniform("impact",impact)
        shader.setFloatUniform("zoom",zoom)
        shader.setFloatUniform("scope",scope)
        shader.setFloatUniform("aspect",aspect)
        shader.bindAttributesAndUniforms()
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP,0,4)
        GlUtil.checkGlError()
        if (impact > 0f) com.vyomyn.ai.feature.diagnostics.BenchmarkTrace.hit("Render.impactFrame")
        if (zoom > 0f) com.vyomyn.ai.feature.diagnostics.BenchmarkTrace.hit("Render.zoomFrame")
        if (scope > 0f) com.vyomyn.ai.feature.diagnostics.BenchmarkTrace.hit("Render.scopeFrame")
        if (weight > 0f || radius > 0) com.vyomyn.ai.feature.diagnostics.BenchmarkTrace.hit("Render.panFrame")
        if (overlay) com.vyomyn.ai.feature.diagnostics.BenchmarkTrace.hit("Render.artFrame")
    }
    override fun release() {
        super.release()
        shader.delete()
        GLES20.glDeleteTextures(2,id,0)
        art.recycle()
    }
}
