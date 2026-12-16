package com.vyomyn.ai.ghost.v1

import com.vyomyn.ai.ghost.edit.MontageSpan
import kotlin.math.abs

/** Shared timeline for the 60 fps surface writer and its 48 kHz PCM producer. */
internal object V1OutputClock {
    const val TICKS_PER_SECOND = 6_000_000L
    const val VIDEO_FPS = 60
    const val AUDIO_RATE = 48_000
    const val FRAME_TICKS = TICKS_PER_SECOND / VIDEO_FPS
    const val SAMPLE_TICKS = TICKS_PER_SECOND / AUDIO_RATE

    fun usToTicks(us: Long): Long {
        require(us >= 0)
        return Math.multiplyExact(us, 6L)
    }

    fun videoTick(index: Long): Long = Math.multiplyExact(index, FRAME_TICKS)
    fun audioTick(index: Long): Long = Math.multiplyExact(index, SAMPLE_TICKS)
    fun videoPtsUs(index: Long): Long = videoTick(index) / 6

    fun frameCount(durationTicks: Long): Long {
        require(durationTicks > 0)
        return (durationTicks - 1) / FRAME_TICKS + 1
    }

    fun audioFrameCount(durationTicks: Long): Long {
        require(durationTicks > 0)
        return (durationTicks - 1) / SAMPLE_TICKS + 1
    }
}

internal data class V1ScheduledFrame(val index: Long, val outputTick: Long, val sourcePtsUs: Long, val clipIndex: Int)
internal data class V1FramePin(val index: Long, val sourcePtsUs: Long, val clipIndex: Int)

/**
 * Selects existing source presentations, with a bounded hold from the preceding frame.
 * The output grid stays continuous across cuts. No frame is drawn from outside its source span.
 */
internal class V1FrameSchedule(
    private val framePtsUs: LongArray,
    private val spans: List<MontageSpan>,
    sourceDurationUs: Long,
    checkpoint: () -> Unit = {},
    pins: List<V1FramePin> = emptyList()
) {
    private val pinned = pins.associateBy(V1FramePin::index)
    private val nativeEnd = V1OutputClock.usToTicks(sourceDurationUs)
    val durationTicks: Long

    init {
        require(spans.isNotEmpty() && framePtsUs.isNotEmpty() && framePtsUs[0] >= 0)
        for (i in 1..framePtsUs.lastIndex) {
            if (i % 4096 == 0) checkpoint()
            require(framePtsUs[i] > framePtsUs[i - 1]) { "Source presentations are not strictly ordered" }
        }
        require(framePtsUs.last() < sourceDurationUs)
        var end = 0L
        for (span in spans) {
            require(span.start >= end && span.endExclusive > span.start && span.endExclusive <= nativeEnd)
            require(span.start % 6L == 0L && span.endExclusive % 6L == 0L)
            require(framePtsUs.binarySearch(span.start / 6) >= 0) { "Clip start is not a decoded source presentation" }
            require(span.endExclusive == nativeEnd || framePtsUs.binarySearch(span.endExclusive / 6) >= 0) {
                "Clip end is not a decoded presentation or source end"
            }
            end = span.endExclusive
        }
        require(pins.size == pinned.size) { "Two protected presentations occupy the same 60 Hz frame" }
        val clipStarts = LongArray(spans.size)
        for (i in 1 until spans.size) {
            clipStarts[i] = Math.addExact(clipStarts[i - 1], spans[i - 1].endExclusive - spans[i - 1].start)
        }
        for (pin in pins) {
            val span = spans.getOrNull(pin.clipIndex) ?: error("Protected presentation has no retained clip")
            val output = V1OutputClock.videoTick(pin.index)
            val start = clipStarts[pin.clipIndex]
            require(output in start until start + span.endExclusive - span.start)
            require(V1OutputClock.usToTicks(pin.sourcePtsUs) in span.start until span.endExclusive &&
                framePtsUs.binarySearch(pin.sourcePtsUs) >= 0) { "Protected presentation is absent from its retained clip" }
        }
        durationTicks = spans.fold(0L) { sum, span ->
            val before = if (sum == 0L) 0L else V1OutputClock.frameCount(sum)
            val after = Math.addExact(sum, span.endExclusive - span.start)
            require(V1OutputClock.frameCount(after) > before) { "A clip has no sample on the 60 Hz output clock" }
            after
        }
    }

    fun frames(): Sequence<V1ScheduledFrame> = sequence {
        var outputBase = 0L
        var index = 0L
        var previous = -1L
        for ((clipIndex, span) in spans.withIndex()) {
            val outputEnd = outputBase + (span.endExclusive - span.start)
            var sourceFrame = framePtsUs.binarySearch(span.start / 6)
            while (V1OutputClock.videoTick(index) < outputEnd) {
                val out = V1OutputClock.videoTick(index)
                val targetUs = (span.start + (out - outputBase)) / 6L
                while (sourceFrame < framePtsUs.lastIndex && framePtsUs[sourceFrame + 1] <= targetUs) sourceFrame++
                val selected = pinned[index]?.sourcePtsUs ?: framePtsUs[sourceFrame]
                require(selected >= previous) { "Pin would reverse source frame order" }
                yield(V1ScheduledFrame(index, out, selected, clipIndex))
                previous = selected
                index++
            }
            outputBase = outputEnd
        }
    }
}

/** MP4 demuxer microseconds may round by one at a rational 60 Hz grid point. */
internal class V1EncodedCadence(durationUs: Long) {
    private val expectedCount = V1OutputClock.frameCount(V1OutputClock.usToTicks(durationUs))
    private var frames = 0L

    fun accept(ptsUs: Long) {
        require(frames < expectedCount) { "60 Hz export has more frames than its edit duration" }
        val expectedUs = V1OutputClock.videoPtsUs(frames)
        require(ptsUs >= 0 && abs(ptsUs - expectedUs) <= 1) {
            "60 Hz export frame $frames: expected $expectedUs µs, read $ptsUs µs"
        }
        frames++
    }

    fun finish() {
        require(frames == expectedCount) { "60 Hz export has $frames frames, expected $expectedCount" }
    }
}
