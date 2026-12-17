package com.vyomyn.ai.ghost.v1

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Preserve AAC decoder pre-roll in the media timeline and expose only the logical PCM interval.
 * Operates solely on our own newly muxed non-fragmented MP4. Moving metadata to EOF leaves
 * all original absolute sample offsets untouched, even for large video files.
 */
internal object V1AacEditList {
    private const val LIMIT = 64 * 1024 * 1024
    private fun ByteArray.be() = ByteBuffer.wrap(this).order(ByteOrder.BIG_ENDIAN)
    private data class Box(val type: String, val payload: ByteArray) {
        fun bytes(): ByteArray = ByteBuffer.allocate(8 + payload.size).order(ByteOrder.BIG_ENDIAN)
            .putInt(8 + payload.size).put(type.toByteArray(Charsets.US_ASCII)).put(payload).array()
        fun children(): List<Box> {
            val result = mutableListOf<Box>()
            val b = payload.be()
            while (b.hasRemaining()) {
                require(b.remaining() >= 8)
                val size = b.int
                val name = ByteArray(4).also { b.get(it) }.toString(Charsets.US_ASCII)
                require(size >= 8 && size - 8 <= b.remaining()) { "Unsupported nested MP4 box $name/$size" }
                result += Box(name, ByteArray(size - 8).also { b.get(it) })
            }
            return result
        }
    }
    private fun container(name: String, boxes: List<Box>): Box {
        val total = boxes.sumOf { it.payload.size.toLong() + 8 }
        require(total <= LIMIT)
        val b = ByteBuffer.allocate(total.toInt())
        boxes.forEach { b.put(it.bytes()) }
        return Box(name, b.array())
    }
    private fun List<Box>.one(name: String) = single { it.type == name }
    private fun version(box: Box) = box.payload[0].toInt().also { require(it in 0..1) }
    private fun scale(box: Box): Long = box.payload.be().getInt(if (version(box) == 0) 12 else 20)
        .toLong().and(0xffffffffL).also { require(it > 0) }
    private fun duration(box: Box, track: Boolean): Long {
        val v = version(box)
        val offset = if (track) { if (v == 0) 20 else 28 } else { if (v == 0) 16 else 24 }
        return if (v == 0) box.payload.be().getInt(offset).toLong().and(0xffffffffL)
               else box.payload.be().getLong(offset).also { require(it >= 0) }
    }
    private fun withDuration(box: Box, value: Long, track: Boolean): Box {
        require(value >= 0)
        val v = version(box)
        val offset = if (track) { if (v == 0) 20 else 28 } else { if (v == 0) 16 else 24 }
        val data = box.payload.copyOf()
        if (v == 0) {
            require(value <= 0xffffffffL)
            data.be().putInt(offset, value.toInt())
        } else data.be().putLong(offset, value)
        return Box(box.type, data)
    }
    private fun gcd(a: Long, b: Long): Long {
        var x=a;var y=b
        while(y!=0L){val r=x%y;x=y;y=r}
        return x
    }

    // The movie clock must express both existing movie ticks and every audio
    // sample exactly. Merely rounding an edit to the muxer's 10 kHz clock can
    // silently trim two or more samples from otherwise correct AAC.
    private fun commonScale(old: Long, rate: Int): Long =
        Math.multiplyExact(old/gcd(old,rate.toLong()),rate.toLong()).also {
            require(it in 1..0xffffffffL) { "Exact movie timescale exceeds MP4 range" }
        }

    private fun withScale(box: Box, newScale: Long): Box {
        val data=box.payload.copyOf()
        data.be().putInt(if(version(box)==0)12 else 20,newScale.toInt())
        return Box(box.type,data)
    }

    // Non-audio edit-list durations are movie ticks; media_time and rate are
    // in the original media clock and must remain untouched.
    private fun scaleEdits(edts: Box, factor: Long): Box =
        container("edts",edts.children().map { box ->
            if(box.type!="elst")return@map box
            val data=box.payload.copyOf()
            val b=data.be()
            val v=version(box)
            val stride=if(v==0)12 else 20
            require(data.size>=8)
            val count=b.getInt(4)
            require(count>=0 && 8L+count.toLong()*stride==data.size.toLong())
            repeat(count){i->
                val off=8+i*stride
                val n=if(v==0)b.getInt(off).toLong().and(0xffffffffL) else b.getLong(off)
                require(n>=0)
                val scaled=Math.multiplyExact(n,factor)
                if(v==0){require(scaled<=0xffffffffL);b.putInt(off,scaled.toInt())}
                else b.putLong(off,scaled)
            }
            Box(box.type,data)
        })

    fun apply(file: File, delay: Long, frames: Long, rate: Int, checkpoint: () -> Unit = {}) {
        require(delay >= 0 && frames > 0 && rate > 0)
        RandomAccessFile(file, "rw").use { raf ->
            val length = raf.length()
            var pos = 0L
            var movieOffset = -1L
            var movie: Box? = null
            var mediaFound = false
            while (pos < length) {
                checkpoint()
                require(length - pos >= 8)
                raf.seek(pos)
                val shortSize = raf.readInt().toLong().and(0xffffffffL)
                val type = ByteArray(4).also { raf.readFully(it) }.toString(Charsets.US_ASCII)
                val header = if (shortSize == 1L) 16 else 8
                val size = if (shortSize == 1L) raf.readLong() else shortSize
                // Size-to-EOF boxes would absorb appended metadata; reject rather than corrupt.
                require(size >= header && size <= length - pos) { "Unsupported top-level MP4 box $type/$size" }
                if (type == "moof") error("Fragmented MP4 is not supported by V1 AAC trim")
                if (type == "mdat") mediaFound = true
                if (type == "moov") {
                    require(movie == null && size - header <= LIMIT)
                    movieOffset = pos
                    movie = Box(type, ByteArray((size - header).toInt()).also { raf.readFully(it) })
                }
                pos += size
            }
            require(mediaFound)
            val children = requireNotNull(movie).children()
            val header = children.one("mvhd")
            val oldMovieScale = scale(header)
            val movieScale = commonScale(oldMovieScale,rate)
            val factor = movieScale/oldMovieScale
            val logicalDuration = Math.multiplyExact(frames,movieScale/rate)
            require(logicalDuration > 0)
            var audioCount = 0
            var movieDuration = 0L
            val tracks = children.map { trak ->
                if (trak.type != "trak") return@map trak
                val parts = trak.children()
                val mdia = parts.one("mdia")
                val media = mdia.children()
                val handler = media.one("hdlr").payload
                require(handler.size >= 12)
                val kind = handler.copyOfRange(8, 12).toString(Charsets.US_ASCII)
                val tkhd = parts.one("tkhd")
                if (kind != "soun") {
                    val scaledDuration=Math.multiplyExact(duration(tkhd,true),factor)
                    movieDuration=maxOf(movieDuration,scaledDuration)
                    return@map container("trak",parts.map {
                        when(it.type){
                            "tkhd"->withDuration(it,scaledDuration,true)
                            "edts"->scaleEdits(it,factor)
                            else->it
                        }
                    })
                }
                audioCount++
                val mdhd = media.one("mdhd")
                val mediaScale = scale(mdhd)
                require(mediaScale == rate.toLong()) { "Unexpected AAC media timescale: $mediaScale" }
                require(duration(mdhd, false) >= delay + frames) { "AAC physical media does not cover logical interval" }
                // ISO BMFF edit list version 1: movie duration, media start, 1.0 media rate.
                val elst = Box("elst", ByteBuffer.allocate(28).order(ByteOrder.BIG_ENDIAN)
                    .putInt(0x01000000).putInt(1).putLong(logicalDuration).putLong(delay)
                    .putShort(1.toShort()).putShort(0.toShort()).array())
                val edts = container("edts", listOf(elst))
                movieDuration = maxOf(movieDuration, logicalDuration)
                val updated = parts.filterNot { it.type == "edts" }.map {
                    if (it.type == "tkhd") withDuration(it, logicalDuration, true) else it
                }.toMutableList()
                updated.add(updated.indexOfFirst { it.type == "tkhd" } + 1, edts)
                container("trak", updated)
            }
            require(audioCount == 1)
            val replacement = container("moov", tracks.map {
                if (it.type == "mvhd") withDuration(withScale(it,movieScale), movieDuration, false) else it
            }).bytes()
            checkpoint()
            // Append first, then retire the old movie box without shifting any mdat bytes.
            // Caller owns this private temporary file and deletes it on any failure.
            raf.seek(length)
            raf.write(replacement)
            raf.seek(movieOffset + 4)
            raf.write("free".toByteArray(Charsets.US_ASCII))
            raf.fd.sync()
        }
    }
}
