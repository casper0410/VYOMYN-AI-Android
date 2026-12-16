package com.vyomyn.ai.ghost.v1

import android.opengl.GLES20 as GL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.roundToInt

/** Diagnostic full-raster paired rendering. A reusable RGBA8 FBO resolves the actual
 * decoded OES presentation in display orientation before the directional kernel.
 * No shipping activation; the original reference blend/border parity is still gated.
 */
internal class V1PairedGpuBlur(private val width: Int, private val height: Int) : AutoCloseable {
    private data class Kernel(val dx: Double, val dy: Double)
    private data class Shader(val id: Int, val position: Int, val source: Int, val strength: Int)
    private val programs = linkedMapOf<Kernel?, Shader>()
    private var texture = 0
    private var framebuffer = 0
    private val vertices = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
        put(floatArrayOf(-1f,-1f,1f,-1f,-1f,1f,1f,1f)); position(0)
    }
    private val exhaustive = width <= 640 && height <= 360
    private val sw = if(exhaustive) width else minOf(width, 96)
    private val sh = if(exhaustive) height else minOf(height, 54)
    private val pixels = ByteBuffer.allocateDirect(sw * sh * 4)
    private data class RuntimeShader(val id:Int,val position:Int,val source:Int,val strength:Int,val taps:Int)
    private val runtimePrograms=linkedMapOf<Int,RuntimeShader>()

    init {
        require(width>0 && height>0)
        val limit=IntArray(1)
        GL.glGetIntegerv(GL.GL_MAX_TEXTURE_SIZE,limit,0)
        require(width<=limit[0] && height<=limit[0]) { "Full-raster texture exceeds device GPU limit" }
        try {
            val names = IntArray(1)
            GL.glGenTextures(1, names, 0)
            texture = names[0]
            GL.glBindTexture(GL.GL_TEXTURE_2D, texture)
            for (p in listOf(GL.GL_TEXTURE_MIN_FILTER, GL.GL_TEXTURE_MAG_FILTER))
                GL.glTexParameteri(GL.GL_TEXTURE_2D, p, GL.GL_NEAREST)
            for (p in listOf(GL.GL_TEXTURE_WRAP_S, GL.GL_TEXTURE_WRAP_T))
                GL.glTexParameteri(GL.GL_TEXTURE_2D, p, GL.GL_CLAMP_TO_EDGE)
            GL.glTexImage2D(GL.GL_TEXTURE_2D,0,GL.GL_RGBA,width,height,0,GL.GL_RGBA,GL.GL_UNSIGNED_BYTE,null)
            GL.glGenFramebuffers(1,names,0)
            framebuffer = names[0]
            GL.glBindFramebuffer(GL.GL_FRAMEBUFFER,framebuffer)
            GL.glFramebufferTexture2D(GL.GL_FRAMEBUFFER,GL.GL_COLOR_ATTACHMENT0,GL.GL_TEXTURE_2D,texture,0)
            check(GL.glCheckFramebufferStatus(GL.GL_FRAMEBUFFER)==GL.GL_FRAMEBUFFER_COMPLETE)
            GL.glBindFramebuffer(GL.GL_FRAMEBUFFER,0)
            check(GL.glGetError()==GL.GL_NO_ERROR)
        } catch (failure: Throwable) {
            close()
            throw failure
        }
    }

    fun drawPair(established: V1MotionEvidence?, candidate: V1MotionEvidence?,
        resolveOes: () -> Unit): Pair<ByteArray,ByteArray> {
        GL.glDisable(GL.GL_DITHER)
        GL.glBindFramebuffer(GL.GL_FRAMEBUFFER,framebuffer)
        GL.glViewport(0,0,width,height)
        resolveOes()
        if(!exhaustive) {
            GL.glBindFramebuffer(GL.GL_FRAMEBUFFER,0)
            // Render both recipes on the same small viewport using the full-resolution
            // texture and kernel. Only the final selected recipe is drawn at full size.
            GL.glViewport(0,0,sw,sh)
            drawRuntime(established)
            val first=read()
            val second=if(established==candidate)first else {
                drawRuntime(candidate);read()
            }
            GL.glViewport(0,0,width,height)
            drawRuntime(candidate)
            check(GL.glGetError()==GL.GL_NO_ERROR)
            return first to second
        }
        val original = read()
        GL.glBindFramebuffer(GL.GL_FRAMEBUFFER,0)
        val first = draw(established)
        verify(original, first, established)
        val second = if (candidate == established) first else draw(candidate)
        if (candidate != established) verify(original, second, candidate)
        // The last draw remains on the encoder surface, even when both recipes are identical.
        return first to second
    }

    private fun draw(effect: V1MotionEvidence?): ByteArray {
        val key = effect?.let { Kernel(it.dx,it.dy) }
        val program = programs.getOrPut(key) {
            check(programs.size < 16) { "Synthetic probe kernel cache limit exceeded" }
            compile(key)
        }
        GL.glUseProgram(program.id)
        GL.glActiveTexture(GL.GL_TEXTURE0)
        GL.glBindTexture(GL.GL_TEXTURE_2D,texture)
        GL.glUniform1i(program.source,0)
        if (effect != null) GL.glUniform1f(program.strength,effect.strength.toFloat())
        vertices.position(0)
        GL.glEnableVertexAttribArray(program.position)
        GL.glVertexAttribPointer(program.position,2,GL.GL_FLOAT,false,0,vertices)
        GL.glDrawArrays(GL.GL_TRIANGLE_STRIP,0,4)
        GL.glDisableVertexAttribArray(program.position)
        return read()
    }

    private fun read(): ByteArray {
        pixels.clear()
        GL.glReadPixels(0,0,sw,sh,GL.GL_RGBA,GL.GL_UNSIGNED_BYTE,pixels)
        check(GL.glGetError()==GL.GL_NO_ERROR) { "Paired GPU render/readback failed" }
        return ByteArray(sw*sh*3) { i -> pixels.get(i/3*4+i%3) }
    }

    private fun verify(original: ByteArray, actual: ByteArray, effect: V1MotionEvidence?) {
        if (effect == null) {
            check(original.contentEquals(actual)) { "Identity presentation changed" }
            return
        }
        val taps = V1Motion.kernel(effect.dx,effect.dy,width)
        var maxError = 0
        // Independent CPU convolution. GL rows are bottom-up; motion dy is display-down.
        // Clamp borders for this diagnostic, not a claim of Python border-policy parity.
        for (y in 0 until height) for (x in 0 until width) for (c in 0..2) {
            val i = (y*width+x)*3+c
            var sum = 0.0
            for (tap in taps) {
                val sx = (x+tap.x).coerceIn(0,width-1)
                val sy = (y-tap.y).coerceIn(0,height-1)
                sum += (original[(sy*width+sx)*3+c].toInt() and 255)*tap.weight.toDouble()
            }
            val blurred = sum.roundToInt().coerceIn(0,255)
            val clean = original[i].toInt() and 255
            val expected = (clean+(blurred-clean)*effect.strength).roundToInt().coerceIn(0,255)
            maxError = maxOf(maxError,abs(expected-(actual[i].toInt() and 255)))
        }
        check(maxError<=2) { "Paired GPU blur CPU mismatch: $maxError RGB8 levels" }
        android.util.Log.i("GhostPairedBlur","frame=${effect.frame} group=${effect.group} maxError=$maxError")
    }

    private fun compile(kernel: Kernel?): Shader {
        val terms = kernel?.let { V1Motion.kernel(it.dx,it.dy,width).joinToString("\n") { tap ->
            "sum += texture2D(source, uv+vec2(${tap.x.toFloat()},${(-tap.y).toFloat()})/vec2(${width.toFloat()},${height.toFloat()})).rgb*${tap.weight};"
        } }
        val body = if (terms == null) "gl_FragColor=texture2D(source,uv);" else """
            vec4 orig=texture2D(source,uv);
            vec3 sum=vec3(0.0);
            $terms
            vec3 blurred=floor(clamp(sum,0.0,1.0)*255.0+0.5)/255.0;
            gl_FragColor=vec4(floor(mix(orig.rgb,blurred,strength)*255.0+0.5)/255.0,orig.a);
        """.trimIndent()
        fun shader(kind: Int, code: String): Int {
            val id=GL.glCreateShader(kind)
            GL.glShaderSource(id,code); GL.glCompileShader(id)
            val status=IntArray(1); GL.glGetShaderiv(id,GL.GL_COMPILE_STATUS,status,0)
            if(status[0]==0) {
                val error=GL.glGetShaderInfoLog(id); GL.glDeleteShader(id); error(error)
            }
            return id
        }
        val vs=shader(GL.GL_VERTEX_SHADER,"attribute vec2 position; varying vec2 uv; void main(){gl_Position=vec4(position,0.0,1.0); uv=(position+1.0)*0.5;}")
        try {
            val fs=shader(GL.GL_FRAGMENT_SHADER,"precision highp float; varying vec2 uv; uniform sampler2D source; uniform float strength; void main(){ $body }")
            try {
                val id=GL.glCreateProgram()
                GL.glAttachShader(id,vs); GL.glAttachShader(id,fs); GL.glLinkProgram(id)
                val status=IntArray(1); GL.glGetProgramiv(id,GL.GL_LINK_STATUS,status,0)
                if(status[0]==0) {
                    val error=GL.glGetProgramInfoLog(id); GL.glDeleteProgram(id); error(error)
                }
                return Shader(id,GL.glGetAttribLocation(id,"position"),GL.glGetUniformLocation(id,"source"),GL.glGetUniformLocation(id,"strength"))
            } finally { GL.glDeleteShader(fs) }
        } finally { GL.glDeleteShader(vs) }
    }

    /** Runtime program is keyed by tap count, not per-frame LK direction. Exact
     * existing kernel offsets/weights are uploaded as uniforms; no quantization.
     */
    private fun drawRuntime(effect:V1MotionEvidence?) {
        val taps=effect?.let{V1Motion.kernel(it.dx,it.dy,width)}.orEmpty()
        val count=taps.size
        val program=runtimePrograms[count]?:run {
            if(runtimePrograms.size>=16) {
                val oldest=runtimePrograms.entries.first()
                GL.glDeleteProgram(oldest.value.id);runtimePrograms.remove(oldest.key)
            }
            compileRuntime(count).also{runtimePrograms[count]=it}
        }
        GL.glUseProgram(program.id)
        GL.glActiveTexture(GL.GL_TEXTURE0)
        GL.glBindTexture(GL.GL_TEXTURE_2D,texture)
        GL.glUniform1i(program.source,0)
        if(effect!=null) {
            val uniforms=FloatArray(count*3)
            for((i,t) in taps.withIndex()) {
                uniforms[3*i]=t.x.toFloat()/width
                uniforms[3*i+1]=-t.y.toFloat()/height
                uniforms[3*i+2]=t.weight
            }
            GL.glUniform3fv(program.taps,count,uniforms,0)
            GL.glUniform1f(program.strength,effect.strength.toFloat())
        }
        vertices.position(0)
        GL.glEnableVertexAttribArray(program.position)
        GL.glVertexAttribPointer(program.position,2,GL.GL_FLOAT,false,0,vertices)
        GL.glDrawArrays(GL.GL_TRIANGLE_STRIP,0,4)
        GL.glDisableVertexAttribArray(program.position)
    }

    private fun compileRuntime(count:Int):RuntimeShader {
        val limit=IntArray(1)
        GL.glGetIntegerv(GL.GL_MAX_FRAGMENT_UNIFORM_VECTORS,limit,0)
        require(count+4<=limit[0]) { "GPU uniform budget cannot represent exact blur kernel" }
        val declaration=if(count>0)"uniform vec3 taps[$count]; uniform float strength;" else ""
        val body=if(count==0)"gl_FragColor=texture2D(source,uv);" else """
            vec4 orig=texture2D(source,uv);
            vec3 sum=vec3(0.0);
            for(int i=0;i<$count;i++){sum+=texture2D(source,uv+taps[i].xy).rgb*taps[i].z;}
            vec3 blurred=floor(clamp(sum,0.0,1.0)*255.0+0.5)/255.0;
            gl_FragColor=vec4(floor(mix(orig.rgb,blurred,strength)*255.0+0.5)/255.0,orig.a);
        """.trimIndent()
        fun shader(kind:Int,code:String):Int {
            val id=GL.glCreateShader(kind);GL.glShaderSource(id,code);GL.glCompileShader(id)
            val status=IntArray(1);GL.glGetShaderiv(id,GL.GL_COMPILE_STATUS,status,0)
            if(status[0]==0){val err=GL.glGetShaderInfoLog(id);GL.glDeleteShader(id);error(err)}
            return id
        }
        val vs=shader(GL.GL_VERTEX_SHADER,"attribute vec2 position; varying vec2 uv; void main(){gl_Position=vec4(position,0.0,1.0);uv=(position+1.0)*0.5;}")
        try {
            val fs=shader(GL.GL_FRAGMENT_SHADER,"precision highp float; varying vec2 uv; uniform sampler2D source; $declaration void main(){ $body }")
            try {
                val id=GL.glCreateProgram();GL.glAttachShader(id,vs);GL.glAttachShader(id,fs);GL.glLinkProgram(id)
                val status=IntArray(1);GL.glGetProgramiv(id,GL.GL_LINK_STATUS,status,0)
                if(status[0]==0){val err=GL.glGetProgramInfoLog(id);GL.glDeleteProgram(id);error(err)}
                return RuntimeShader(id,GL.glGetAttribLocation(id,"position"),GL.glGetUniformLocation(id,"source"),
                    GL.glGetUniformLocation(id,"strength"),GL.glGetUniformLocation(id,"taps[0]"))
            } finally {GL.glDeleteShader(fs)}
        } finally {GL.glDeleteShader(vs)}
    }

    override fun close() {
        runtimePrograms.values.forEach{GL.glDeleteProgram(it.id)};runtimePrograms.clear()
        GL.glBindFramebuffer(GL.GL_FRAMEBUFFER,0)
        programs.values.forEach { GL.glDeleteProgram(it.id) }; programs.clear()
        if(framebuffer!=0) GL.glDeleteFramebuffers(1,intArrayOf(framebuffer),0)
        if(texture!=0) GL.glDeleteTextures(1,intArrayOf(texture),0)
        framebuffer=0; texture=0
    }
}
