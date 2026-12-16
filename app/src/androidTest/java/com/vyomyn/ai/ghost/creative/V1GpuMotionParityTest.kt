package com.vyomyn.ai.ghost.v1

import android.opengl.EGL14 as E
import android.opengl.GLES20 as G
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.roundToInt
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Isolated GPU convolution qualification. No LK inference, production activation or frame blending. */
@RunWith(AndroidJUnit4::class)
class V1GpuMotionParityTest {
    @Test fun directionalKernelMatchesRgb8Convolution() {
        val w = 480
        val h = 64
        val display = E.eglGetDisplay(E.EGL_DEFAULT_DISPLAY)
        check(E.eglInitialize(display, IntArray(1), 0, IntArray(1), 0))
        val configs = arrayOfNulls<android.opengl.EGLConfig>(1)
        val count = IntArray(1)
        var context = E.EGL_NO_CONTEXT
        var surface = E.EGL_NO_SURFACE
        try {
            check(E.eglChooseConfig(display, intArrayOf(E.EGL_SURFACE_TYPE, E.EGL_PBUFFER_BIT,
                E.EGL_RENDERABLE_TYPE, E.EGL_OPENGL_ES2_BIT, E.EGL_RED_SIZE, 8, E.EGL_GREEN_SIZE, 8,
                E.EGL_BLUE_SIZE, 8, E.EGL_ALPHA_SIZE, 8, E.EGL_NONE), 0, configs, 0, 1, count, 0) && count[0] > 0)
            context = E.eglCreateContext(display, configs[0], E.EGL_NO_CONTEXT,
                intArrayOf(E.EGL_CONTEXT_CLIENT_VERSION, 2, E.EGL_NONE), 0)
            surface = E.eglCreatePbufferSurface(display, configs[0], intArrayOf(E.EGL_WIDTH, w, E.EGL_HEIGHT, h, E.EGL_NONE), 0)
            check(context != E.EGL_NO_CONTEXT && surface != E.EGL_NO_SURFACE)
            check(E.eglMakeCurrent(display, surface, surface, context))
            val rgb = ByteArray(w*h*4) { i ->
                val x = i / 4 % w
                val y = i / 4 / w
                if (i % 4 == 3) 255.toByte() else ((x*17 + y*29 + (i%4)*71 + (x/9%2)*103) % 256).toByte()
            }
            val pixels = ByteBuffer.allocateDirect(rgb.size).apply { put(rgb); position(0) }
            val textures = IntArray(1)
            G.glGenTextures(1, textures, 0)
            try {
                G.glActiveTexture(G.GL_TEXTURE0)
                G.glBindTexture(G.GL_TEXTURE_2D, textures[0])
                for (p in listOf(G.GL_TEXTURE_MIN_FILTER, G.GL_TEXTURE_MAG_FILTER)) G.glTexParameteri(G.GL_TEXTURE_2D,p,G.GL_NEAREST)
                for (p in listOf(G.GL_TEXTURE_WRAP_S, G.GL_TEXTURE_WRAP_T)) G.glTexParameteri(G.GL_TEXTURE_2D,p,G.GL_CLAMP_TO_EDGE)
                G.glTexImage2D(G.GL_TEXTURE_2D,0,G.GL_RGBA,w,h,0,G.GL_RGBA,G.GL_UNSIGNED_BYTE,pixels)
                G.glViewport(0,0,w,h)
                G.glDisable(G.GL_DITHER)
                for ((dx,dy) in listOf(5.0 to 0.0, 5.0 to 4.0, 0.0 to 30.0, -10.0 to 6.0)) {
                    val taps = V1Motion.kernel(dx,dy,w)
                    val terms = taps.joinToString("\n") { t ->
                        "sum += texture2D(source, uv + vec2(${t.x.toFloat()}, ${t.y.toFloat()}) / vec2(480.0,64.0)).rgb * ${t.weight};"
                    }
                    val p = program("""
                        precision highp float;
                        varying vec2 uv;
                        uniform sampler2D source;
                        void main() {
                            vec3 sum=vec3(0.0);
                            $terms
                            gl_FragColor=vec4(floor(clamp(sum,0.0,1.0)*255.0+0.5)/255.0,1.0);
                        }
                    """.trimIndent())
                    try {
                        G.glUseProgram(p)
                        G.glUniform1i(G.glGetUniformLocation(p,"source"),0)
                        val loc = G.glGetAttribLocation(p,"position")
                        val vertices = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer()
                        vertices.put(floatArrayOf(-1f,-1f,1f,-1f,-1f,1f,1f,1f)).position(0)
                        G.glEnableVertexAttribArray(loc)
                        G.glVertexAttribPointer(loc,2,G.GL_FLOAT,false,0,vertices)
                        G.glDrawArrays(G.GL_TRIANGLE_STRIP,0,4)
                        val actual = ByteBuffer.allocateDirect(rgb.size)
                        G.glReadPixels(0,0,w,h,G.GL_RGBA,G.GL_UNSIGNED_BYTE,actual)
                        check(G.glGetError()==G.GL_NO_ERROR)
                        val margin = taps.maxOf { maxOf(abs(it.x),abs(it.y)) }
                        var maxError = 0
                        var changed = 0
                        for (y in margin until h-margin) for (x in margin until w-margin) for (c in 0..2) {
                            val i = (y*w+x)*4+c
                            val expected = taps.sumOf { t ->
                                (rgb[((y+t.y)*w+x+t.x)*4+c].toInt() and 255)*t.weight.toDouble()
                            }.roundToInt().coerceIn(0,255)
                            val got = actual.get(i).toInt() and 255
                            maxError = maxOf(maxError,abs(expected-got))
                            if (abs(got-(rgb[i].toInt() and 255))>3) changed++
                        }
                        // Interior pixels only: border policy is not qualified here.
                        assertTrue("dx=$dx dy=$dy max RGB8 error=$maxError",maxError<=1)
                        assertTrue("Effect must actually alter pixels",changed>0)
                        android.util.Log.i("GhostCreative","dx=$dx dy=$dy taps=${taps.size} maxError=$maxError changedChannels=$changed")
                        G.glDisableVertexAttribArray(loc)
                    } finally { G.glDeleteProgram(p) }
                }
            } finally { G.glDeleteTextures(1,textures,0) }
        } finally {
            E.eglMakeCurrent(display,E.EGL_NO_SURFACE,E.EGL_NO_SURFACE,E.EGL_NO_CONTEXT)
            if(surface!=E.EGL_NO_SURFACE) E.eglDestroySurface(display,surface)
            if(context!=E.EGL_NO_CONTEXT) E.eglDestroyContext(display,context)
            E.eglTerminate(display)
        }
    }

    private fun program(fragment: String): Int {
        fun compile(type: Int, source: String): Int {
            val id=G.glCreateShader(type)
            G.glShaderSource(id,source)
            G.glCompileShader(id)
            val status=IntArray(1)
            G.glGetShaderiv(id,G.GL_COMPILE_STATUS,status,0)
            check(status[0]!=0) { G.glGetShaderInfoLog(id) }
            return id
        }
        val vertex=compile(G.GL_VERTEX_SHADER,"attribute vec2 position; varying vec2 uv; void main(){gl_Position=vec4(position,0.0,1.0); uv=(position+1.0)*0.5;}")
        val frag=compile(G.GL_FRAGMENT_SHADER,fragment)
        val p=G.glCreateProgram()
        G.glAttachShader(p,vertex)
        G.glAttachShader(p,frag)
        G.glLinkProgram(p)
        G.glDeleteShader(vertex)
        G.glDeleteShader(frag)
        val status=IntArray(1)
        G.glGetProgramiv(p,G.GL_LINK_STATUS,status,0)
        check(status[0]!=0) { G.glGetProgramInfoLog(p) }
        return p
    }
}
