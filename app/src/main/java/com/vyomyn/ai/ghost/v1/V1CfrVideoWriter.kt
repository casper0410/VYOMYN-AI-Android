package com.vyomyn.ai.ghost.v1

import android.content.Context
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.opengl.EGL14
import android.opengl.EGLExt
import android.opengl.GLES11Ext
import android.opengl.GLES20 as GL
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import com.vyomyn.ai.domain.model.MediaAssetRef
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

internal data class V1VideoWriteResult(val decoder: String, val encoder: String, val frames: Long)

internal fun openSource(context: Context, source: MediaAssetRef): MediaExtractor {
    val extractor = MediaExtractor()
    try {
        val path = source.managedCopyPath
        if (path != null) extractor.setDataSource(path)
        else {
            val uri = Uri.parse(source.uriString)
            require(uri.scheme == "content") { "A local media document is required" }
            extractor.setDataSource(context, uri, null)
        }
        return extractor
    } catch (failure: Throwable) {
        extractor.release()
        throw failure
    }
}

/** Sequential surface decode, exact presentation-time writes and AVC/HEVC output. One decoded texture at a time. */
internal object V1CfrVideoWriter {
    private const val POLL_US = 4_000L
    private const val STALL_NS = 15_000_000_000L

    fun write(
        context: Context, source: V1Source, schedule: V1FrameSchedule, output: File,
        outputMime: String, bitrate: Int, checkpoint: () -> Unit, progress: (Long, Long) -> Unit
    ): V1VideoWriteResult {
        require(outputMime in setOf("video/avc", "video/hevc") && bitrate > 0 && !output.exists())
        val extractor = openSource(context, source.asset)
        var complete = false
        try {
            val index = (0 until extractor.trackCount).single {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            }
            val input = extractor.getTrackFormat(index)
            val inputMime = requireNotNull(input.getString(MediaFormat.KEY_MIME))
            require(inputMime in setOf("video/avc", "video/hevc"))
            val rotation = input.getInteger(MediaFormat.KEY_ROTATION, 0)
            require(rotation in listOf(0, 90, 180, 270))
            require(input.getInteger("sar-width", 1) == input.getInteger("sar-height", 1))
            val w = input.getInteger(MediaFormat.KEY_WIDTH)
            val h = input.getInteger(MediaFormat.KEY_HEIGHT)
            val width = if (rotation % 180 == 0) w else h
            val height = if (rotation % 180 == 0) h else w
            val transfer = input.getInteger(MediaFormat.KEY_COLOR_TRANSFER, 0)
            require(transfer == 0 || transfer == MediaFormat.COLOR_TRANSFER_SDR_VIDEO) { "HDR requires a qualified render path" }
            require(width == source.displayWidth && height == source.displayHeight && width % 2 == 0 && height % 2 == 0)
            input.setInteger(MediaFormat.KEY_ROTATION, 0)
            val config = MediaFormat.createVideoFormat(outputMime, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_FRAME_RATE, 60)
                setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
                for (key in listOf(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.KEY_COLOR_RANGE)) {
                    if (input.containsKey(key)) setInteger(key, input.getInteger(key))
                }
            }
            val encoder = startCodec(config, encoder = true, target = null, checkpoint = checkpoint)
            val sink = requireNotNull(encoder.second)
            try {
                V1EglFrames(sink, rotation, width, height).use { frames ->
                    extractor.selectTrack(index)
                    val decoder = startCodec(input, encoder = false, target = frames.input, checkpoint = checkpoint).first
                    try {
                        val muxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                        try {
                            val count = transfer(extractor, decoder, encoder.first, muxer, frames, schedule, checkpoint, progress)
                            muxer.stop()
                            complete = true
                            return V1VideoWriteResult(decoder.name, encoder.first.name, count)
                        } finally { muxer.release() }
                    } finally { release(decoder) }
                }
            } finally {
                try { release(encoder.first) } finally { sink.release() }
            }
        } finally {
            extractor.release()
            if (!complete) output.delete()
        }
    }

    private fun startCodec(format: MediaFormat, encoder: Boolean, target: Surface?, checkpoint: () -> Unit): Pair<MediaCodec, Surface?> {
        val mime = requireNotNull(format.getString(MediaFormat.KEY_MIME))
        val codecs = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            .filter { it.isEncoder == encoder && !it.isAlias && mime in it.supportedTypes }
            .sortedByDescending(MediaCodecInfo::isHardwareAccelerated)
        var last: Exception? = null
        for (info in codecs) {
            checkpoint()
            var codec: MediaCodec? = null
            var surface: Surface? = null
            try {
                if (encoder && !info.getCapabilitiesForType(mime).isFormatSupported(format)) continue
                codec = MediaCodec.createByCodecName(info.name)
                codec.configure(format, target, null, if (encoder) MediaCodec.CONFIGURE_FLAG_ENCODE else 0)
                surface = if (encoder) codec.createInputSurface() else null
                codec.start()
                return codec to surface
            } catch (failure: Exception) {
                runCatching { surface?.release() }
                runCatching { codec?.release() }
                last = failure
            }
        }
        throw IllegalStateException("No compatible ${if (encoder) "encoder" else "decoder"} for $mime", last)
    }

    private fun transfer(
        extractor: MediaExtractor, decoder: MediaCodec, encoder: MediaCodec, muxer: MediaMuxer, frames: V1EglFrames,
        schedule: V1FrameSchedule, checkpoint: () -> Unit, progress: (Long, Long) -> Unit
    ): Long {
        val sequence = schedule.frames().iterator()
        var target = if (sequence.hasNext()) sequence.next() else error("No output frames")
        val count = V1OutputClock.frameCount(schedule.durationTicks)
        var submitted = 0L
        val validator = V1EncodedCadence(schedule.durationTicks / 6L)
        val decodeInfo = MediaCodec.BufferInfo()
        val encodeInfo = MediaCodec.BufferInfo()
        var muxTrack = -1
        var inputEnded = false
        var encodedEos = false
        var lastDecoded = -1L
        var active = System.nanoTime()

        fun drainEncoder(wait: Boolean) {
            while (!encodedEos) {
                checkpoint()
                val out = encoder.dequeueOutputBuffer(encodeInfo, if (wait) POLL_US else 0)
                if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    check(muxTrack < 0)
                    muxTrack = muxer.addTrack(encoder.outputFormat)
                    muxer.start()
                }
                if (out < 0) return
                active = System.nanoTime()
                try {
                    if (encodeInfo.size > 0 && encodeInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        check(muxTrack >= 0)
                        validator.accept(encodeInfo.presentationTimeUs)
                        val bytes = requireNotNull(encoder.getOutputBuffer(out))
                        bytes.position(encodeInfo.offset)
                        bytes.limit(encodeInfo.offset + encodeInfo.size)
                        muxer.writeSampleData(muxTrack, bytes, encodeInfo)
                    }
                    encodedEos = encodeInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                } finally { encoder.releaseOutputBuffer(out, false) }
            }
        }

        while (submitted < count) {
            checkpoint()
            check(System.nanoTime() - active < STALL_NS) { "Video codec stopped advancing" }
            drainEncoder(false)
            if (!inputEnded) {
                val ix = decoder.dequeueInputBuffer(POLL_US)
                if (ix >= 0) {
                    val input = requireNotNull(decoder.getInputBuffer(ix))
                    input.clear()
                    require(extractor.sampleSize <= input.capacity())
                    val size = extractor.readSampleData(input, 0)
                    if (size < 0) {
                        decoder.queueInputBuffer(ix, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputEnded = true
                    } else {
                        require(extractor.sampleTime >= 0)
                        decoder.queueInputBuffer(ix, 0, size, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                    active = System.nanoTime()
                }
            }
            val out = decoder.dequeueOutputBuffer(decodeInfo, POLL_US)
            if (out < 0) continue
            active = System.nanoTime()
            var released = false
            try {
                if (decodeInfo.size > 0 && decodeInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                    val pts = decodeInfo.presentationTimeUs
                    check(pts > lastDecoded && pts <= target.sourcePtsUs) { "Source presentation mismatch at ${target.sourcePtsUs} µs" }
                    lastDecoded = pts
                    if (pts == target.sourcePtsUs) {
                        decoder.releaseOutputBuffer(out, true)
                        released = true
                        frames.await(checkpoint)
                        do {
                            frames.draw(target.index)
                            submitted++
                            drainEncoder(false)
                            if (submitted % 60L == 0L || submitted == count) progress(submitted, count)
                            if (!sequence.hasNext()) break
                            target = sequence.next()
                        } while (target.sourcePtsUs == pts)
                    }
                }
                check(decodeInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM == 0 || submitted == count) {
                    "Decoder ended before all scheduled presentations"
                }
            } finally { if (!released) decoder.releaseOutputBuffer(out, false) }
        }
        encoder.signalEndOfInputStream()
        active = System.nanoTime()
        while (!encodedEos) {
            check(System.nanoTime() - active < STALL_NS) { "Video encoder did not drain" }
            drainEncoder(true)
        }
        validator.finish()
        return submitted
    }

    private fun release(codec: MediaCodec) {
        try { runCatching { codec.stop() } } finally { codec.release() }
    }
}

private class V1EglFrames(encoder: Surface, rotation: Int, private val width: Int, private val height: Int) : AutoCloseable {
    private val signal = Semaphore(0)
    private val callback = HandlerThread("ghost-v1-decoder-surface")
    private val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    private var eglContext = EGL14.EGL_NO_CONTEXT
    private var window = EGL14.EGL_NO_SURFACE
    private var texture = 0
    private var program = 0
    private var decoded: SurfaceTexture? = null
    private var decoderSurface: Surface? = null
    val input get() = requireNotNull(decoderSurface)
    private val transform = FloatArray(16)
    private val vertices = ByteBuffer.allocateDirect(16 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private var position = -1
    private var coordinate = -1
    private var matrix = -1

    init {
        try {
            check(display != EGL14.EGL_NO_DISPLAY && EGL14.eglInitialize(display, IntArray(1), 0, IntArray(1), 0))
            val matches = arrayOfNulls<android.opengl.EGLConfig>(1)
            val count = IntArray(1)
            val attributes = intArrayOf(EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                0x3142, 1, EGL14.EGL_NONE)
            check(EGL14.eglChooseConfig(display, attributes, 0, matches, 0, 1, count, 0) && count[0] > 0)
            val config = requireNotNull(matches[0])
            eglContext = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
            window = EGL14.eglCreateWindowSurface(display, config, encoder, intArrayOf(EGL14.EGL_NONE), 0)
            check(window != EGL14.EGL_NO_SURFACE && eglContext != EGL14.EGL_NO_CONTEXT &&
                EGL14.eglMakeCurrent(display, window, window, eglContext))
            val names = IntArray(1)
            GL.glGenTextures(1, names, 0)
            texture = names.single()
            GL.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture)
            GL.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GL.GL_TEXTURE_MIN_FILTER, GL.GL_LINEAR)
            GL.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GL.GL_TEXTURE_MAG_FILTER, GL.GL_LINEAR)
            GL.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GL.GL_TEXTURE_WRAP_S, GL.GL_CLAMP_TO_EDGE)
            GL.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GL.GL_TEXTURE_WRAP_T, GL.GL_CLAMP_TO_EDGE)
            decoded = SurfaceTexture(texture)
            callback.start()
            decoded!!.setOnFrameAvailableListener({ signal.release() }, Handler(callback.looper))
            decoderSurface = Surface(decoded)
            program = link()
            position = GL.glGetAttribLocation(program, "position")
            coordinate = GL.glGetAttribLocation(program, "coord")
            matrix = GL.glGetUniformLocation(program, "transform")
            for ((x, y) in listOf(0f to 0f, 1f to 0f, 0f to 1f, 1f to 1f)) {
                vertices.put(x * 2 - 1).put(y * 2 - 1)
                val (u, v) = when (rotation) {
                    0 -> x to y
                    90 -> (1 - y) to x
                    180 -> (1 - x) to (1 - y)
                    else -> y to (1 - x)
                }
                vertices.put(u).put(v)
            }
            vertices.position(0)
            GL.glViewport(0, 0, width, height)
        } catch (failure: Throwable) {
            close()
            throw failure
        }
    }

    fun await(checkpoint: () -> Unit) {
        val deadline = System.nanoTime() + 15_000_000_000L
        while (!signal.tryAcquire(10, TimeUnit.MILLISECONDS)) {
            checkpoint()
            check(System.nanoTime() < deadline) { "Decoder surface did not deliver the selected frame" }
        }
        val ready = requireNotNull(decoded)
        ready.updateTexImage()
        ready.getTransformMatrix(transform)
    }

    fun draw(index: Long) {
        GL.glUseProgram(program)
        GL.glActiveTexture(GL.GL_TEXTURE0)
        GL.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture)
        GL.glUniformMatrix4fv(matrix, 1, false, transform, 0)
        GL.glEnableVertexAttribArray(position)
        GL.glEnableVertexAttribArray(coordinate)
        vertices.position(0)
        GL.glVertexAttribPointer(position, 2, GL.GL_FLOAT, false, 16, vertices)
        vertices.position(2)
        GL.glVertexAttribPointer(coordinate, 2, GL.GL_FLOAT, false, 16, vertices)
        GL.glDrawArrays(GL.GL_TRIANGLE_STRIP, 0, 4)
        check(GL.glGetError() == GL.GL_NO_ERROR) { "GPU frame draw failed" }
        check(EGLExt.eglPresentationTimeANDROID(display, window, Math.multiplyExact(index, 1_000_000_000L) / 60))
        check(EGL14.eglSwapBuffers(display, window)) { "Encoder surface swap failed" }
    }

    private fun link(): Int {
        fun shader(kind: Int, code: String): Int {
            val id = GL.glCreateShader(kind)
            GL.glShaderSource(id, code)
            GL.glCompileShader(id)
            val status = IntArray(1)
            GL.glGetShaderiv(id, GL.GL_COMPILE_STATUS, status, 0)
            if (status[0] == 0) {
                val error = GL.glGetShaderInfoLog(id)
                GL.glDeleteShader(id)
                error(error)
            }
            return id
        }
        val vertex = shader(GL.GL_VERTEX_SHADER, """
            attribute vec2 position; attribute vec2 coord; uniform mat4 transform; varying vec2 uv;
            void main() { gl_Position=vec4(position,0.,1.); uv=(transform*vec4(coord,0.,1.)).xy; }
        """.trimIndent())
        val fragment = try {
            shader(GL.GL_FRAGMENT_SHADER, """
                #extension GL_OES_EGL_image_external : require
                precision mediump float; varying vec2 uv; uniform samplerExternalOES video;
                void main() { gl_FragColor=texture2D(video,uv); }
            """.trimIndent())
        } catch (failure: Throwable) {
            GL.glDeleteShader(vertex)
            throw failure
        }
        val id = GL.glCreateProgram()
        GL.glAttachShader(id, vertex)
        GL.glAttachShader(id, fragment)
        GL.glLinkProgram(id)
        GL.glDeleteShader(vertex)
        GL.glDeleteShader(fragment)
        val status = IntArray(1)
        GL.glGetProgramiv(id, GL.GL_LINK_STATUS, status, 0)
        if (status[0] == 0) {
            val error = GL.glGetProgramInfoLog(id)
            GL.glDeleteProgram(id)
            error(error)
        }
        return id
    }

    override fun close() {
        decoderSurface?.release()
        decoded?.setOnFrameAvailableListener(null)
        decoded?.release()
        callback.quitSafely()
        if (eglContext != EGL14.EGL_NO_CONTEXT && EGL14.eglGetCurrentContext() == eglContext) {
            if (program != 0) GL.glDeleteProgram(program)
            if (texture != 0) GL.glDeleteTextures(1, intArrayOf(texture), 0)
        }
        if (display != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (window != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, window)
            if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, eglContext)
            EGL14.eglTerminate(display)
        }
    }
}
