package com.vyomyn.ai.feature.prostudio

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material.icons.outlined.ZoomIn
import androidx.compose.material.icons.outlined.ZoomOut
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vyomyn.ai.core.common.FormatUtils
import com.vyomyn.ai.core.designsystem.ObsidianColors
import com.vyomyn.ai.core.designsystem.obsidianPressable
import com.vyomyn.ai.domain.model.ProjectDocument

/**
 * Multi-track interactive Obsidian timeline matching 02_auto_and_pro_studios.png:
 * - Time ruler with zoom & snapping controls
 * - Video track with real extracted frame thumbnails, speed/transition/reverse badges, + add button
 * - Audio track with real PCM waveform peaks & beat markers
 * - Overlay / Text / Effects track
 * - Precision orange playhead scrubbing triggering adaptive 144 Hz hints via onSeek(isDragging = true)
 */
@Composable
fun ProStudioMultiTrackTimeline(
    doc: ProjectDocument,
    playheadUs: Long,
    selectedVideoClipId: String?,
    selectedAudioClipId: String?,
    selectedTextOverlayId: String?,
    zoomPxPerSec: Float,
    snapEnabled: Boolean,
    thumbnails: Map<String, Bitmap>,
    waveforms: Map<String, List<Float>>,
    onSeek: (timeUs: Long, isDragging: Boolean) -> Unit,
    onDragEnded: () -> Unit,
    onSelectVideoClip: (String) -> Unit,
    onSelectAudioClip: (String) -> Unit,
    onSelectTextOverlay: (String) -> Unit,
    onAddVideoClick: () -> Unit,
    onZoomIn: () -> Unit,
    onZoomOut: () -> Unit,
    onToggleSnap: () -> Unit,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val totalSec = ((doc.totalDurationUs.coerceAtLeast(10_000_000L)) / 1_000_000f) + 4f
    val pxPerSec = zoomPxPerSec.coerceIn(16f, 180f)
    val trackWidthDp = with(density) { (totalSec * pxPerSec).toDp().coerceAtLeast(320.dp) }
    val scrollState = rememberScrollState()

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xFF0C0D10))
            .border(1.dp, ObsidianColors.BevelSubtle, RoundedCornerShape(14.dp))
            .padding(vertical = 6.dp)
            .testTag("pro_timeline_container")
    ) {
        // Timeline utility header: precise playhead time, Snap toggle, Zoom -, Zoom +
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "${FormatUtils.formatPreciseTimeUs(playheadUs)} / ${FormatUtils.formatDurationUs(doc.totalDurationUs)}",
                style = MaterialTheme.typography.labelMedium,
                color = ObsidianColors.OrangeCore
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (snapEnabled) Color(0xFF2D1B0F) else ObsidianColors.SurfaceCardMid)
                        .border(1.dp, if (snapEnabled) ObsidianColors.OrangeBorder else ObsidianColors.BevelMid, RoundedCornerShape(8.dp))
                        .obsidianPressable(onClick = onToggleSnap)
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = if (snapEnabled) "Snap ON" else "Snap OFF",
                        style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.2.sp),
                        color = if (snapEnabled) ObsidianColors.OrangeBright else ObsidianColors.TextSecondary
                    )
                }
                IconButton(onClick = onZoomOut, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Outlined.ZoomOut, contentDescription = "Zoom out timeline", tint = ObsidianColors.IconPrimary, modifier = Modifier.size(18.dp))
                }
                IconButton(onClick = onZoomIn, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Outlined.ZoomIn, contentDescription = "Zoom in timeline", tint = ObsidianColors.IconPrimary, modifier = Modifier.size(18.dp))
                }
            }
        }

        Spacer(modifier = Modifier.height(4.dp))

        Row(modifier = Modifier.fillMaxWidth()) {
            // Left Track Header Icons matching 02_auto_and_pro_studios.png
            Column(
                modifier = Modifier
                    .width(34.dp)
                    .padding(top = 22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(modifier = Modifier.height(46.dp), contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.Videocam, contentDescription = "Video track", tint = ObsidianColors.IconMuted, modifier = Modifier.size(18.dp))
                }
                Box(modifier = Modifier.height(36.dp), contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.MusicNote, contentDescription = "Audio track", tint = ObsidianColors.IconMuted, modifier = Modifier.size(18.dp))
                }
                Box(modifier = Modifier.height(28.dp), contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.Layers, contentDescription = "Overlays and text track", tint = ObsidianColors.IconMuted, modifier = Modifier.size(18.dp))
                }
            }

            // Scrollable Multi-Track Lane with Playhead Needle
            Box(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(scrollState)
                    .pointerInput(pxPerSec, doc.totalDurationUs) {
                        detectTapGestures { offset ->
                            val us = ((offset.x / pxPerSec) * 1_000_000f).toLong()
                            onSeek(us, false)
                        }
                    }
                    .pointerInput(pxPerSec, doc.totalDurationUs) {
                        detectHorizontalDragGestures(
                            onDragEnd = { onDragEnded() },
                            onDragCancel = { onDragEnded() },
                            onHorizontalDrag = { change, _ ->
                                change.consume()
                                val us = ((change.position.x / pxPerSec) * 1_000_000f).toLong()
                                onSeek(us, true)
                            }
                        )
                    }
            ) {
                Column(
                    modifier = Modifier.width(trackWidthDp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    // Time Ruler + Beat Marker Diamonds
                    Canvas(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(20.dp)
                    ) {
                        val stepSec = when {
                            pxPerSec < 28f -> 10
                            pxPerSec < 60f -> 5
                            else -> 2
                        }
                        var s = 0
                        while (s <= totalSec.toInt()) {
                            val x = s * pxPerSec
                            drawLine(
                                color = ObsidianColors.BevelMid,
                                start = Offset(x, size.height * 0.45f),
                                end = Offset(x, size.height),
                                strokeWidth = 1.dp.toPx()
                            )
                            s += stepSec
                        }
                        // Beat Markers in Orange
                        doc.beatMarkers.forEach { marker ->
                            val mx = (marker.timeUs / 1_000_000f) * pxPerSec
                            drawCircle(
                                color = ObsidianColors.OrangeBright,
                                radius = 3.5.dp.toPx(),
                                center = Offset(mx, size.height * 0.45f)
                            )
                        }
                    }

                    // 1. Video Track Row
                    Row(
                        modifier = Modifier.height(46.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val primaryClips = doc.videoClips.filter { it.trackIndex == 0 }.sortedBy { it.timelineStartUs }
                        primaryClips.forEach { clip ->
                            val clipWidthDp = with(density) {
                                ((clip.timelineDurationUs / 1_000_000f) * pxPerSec).toDp().coerceAtLeast(36.dp)
                            }
                            val isSelected = clip.id == selectedVideoClipId
                            val bmp = thumbnails[clip.assetId]
                            Box(
                                modifier = Modifier
                                    .width(clipWidthDp)
                                    .fillMaxHeight()
                                    .padding(end = 2.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Color(0xFF1A1C22))
                                    .border(
                                        width = if (isSelected) 1.8.dp else 1.dp,
                                        color = if (isSelected) ObsidianColors.OrangeCore else ObsidianColors.BevelMid,
                                        shape = RoundedCornerShape(8.dp)
                                    )
                                    .obsidianPressable(onClick = { onSelectVideoClip(clip.id) })
                            ) {
                                if (bmp != null) {
                                    Image(
                                        bitmap = bmp.asImageBitmap(),
                                        contentDescription = "Clip thumbnail",
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize(),
                                        alpha = 0.72f
                                    )
                                }
                                val assetName = doc.assets.find { it.id == clip.assetId }?.displayName ?: "Clip"
                                val badges = buildString {
                                    if (clip.isFreezeFrame) append("FREEZE ")
                                    if (clip.isReversed) append("REV ")
                                    if (kotlin.math.abs(clip.effectiveSpeed - 1f) > 0.05f) {
                                        append(String.format("%.1fx ", clip.effectiveSpeed))
                                    }
                                    append(assetName)
                                }
                                Text(
                                    text = badges,
                                    style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.sp, fontSize = 10.sp),
                                    color = ObsidianColors.TextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier
                                        .align(Alignment.BottomStart)
                                        .background(Color(0x99000000))
                                        .padding(horizontal = 4.dp, vertical = 2.dp)
                                )
                            }
                        }

                        // Inline '+' Add Video Clip button matching 02_auto_and_pro_studios.png
                        Box(
                            modifier = Modifier
                                .padding(start = 6.dp)
                                .size(38.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(ObsidianColors.SurfaceCardMid)
                                .border(1.dp, ObsidianColors.BevelMid, RoundedCornerShape(10.dp))
                                .testTag("timeline_add_video_button")
                                .obsidianPressable(onClick = onAddVideoClick),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Outlined.Add, contentDescription = "Add clip", tint = ObsidianColors.IconPrimary, modifier = Modifier.size(20.dp))
                        }
                    }

                    // 2. Audio Track Row (Real PCM Waveforms)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(36.dp)
                    ) {
                        if (doc.audioClips.isEmpty()) {
                            // Show waveform of primary video's embedded audio if available
                            val firstVideo = doc.videoClips.firstOrNull()
                            val peaks = firstVideo?.let { waveforms[it.assetId] }
                            if (firstVideo != null && !peaks.isNullOrEmpty()) {
                                val wDp = with(density) {
                                    ((doc.totalDurationUs / 1_000_000f) * pxPerSec).toDp().coerceAtLeast(64.dp)
                                }
                                WaveformBarBox(
                                    label = "Source Audio",
                                    peaks = peaks,
                                    selected = false,
                                    muted = firstVideo.muted,
                                    modifier = Modifier
                                        .width(wDp)
                                        .fillMaxHeight()
                                )
                            }
                        } else {
                            doc.audioClips.forEach { aClip ->
                                val offsetDp = with(density) { ((aClip.timelineStartUs / 1_000_000f) * pxPerSec).toDp() }
                                val wDp = with(density) { ((aClip.timelineDurationUs / 1_000_000f) * pxPerSec).toDp().coerceAtLeast(48.dp) }
                                val peaks = waveforms[aClip.assetId].orEmpty()
                                WaveformBarBox(
                                    label = aClip.label,
                                    peaks = peaks,
                                    selected = aClip.id == selectedAudioClipId,
                                    muted = aClip.muted,
                                    modifier = Modifier
                                        .offset(x = offsetDp)
                                        .width(wDp)
                                        .fillMaxHeight()
                                        .obsidianPressable(onClick = { onSelectAudioClip(aClip.id) })
                                )
                            }
                        }
                    }

                    // 3. Text & Image Overlays / Effects Track Row
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(28.dp)
                    ) {
                        doc.textOverlays.forEach { item ->
                            val offsetDp = with(density) { ((item.startUs / 1_000_000f) * pxPerSec).toDp() }
                            val wDp = with(density) { ((item.durationUs / 1_000_000f) * pxPerSec).toDp().coerceAtLeast(44.dp) }
                            val selected = item.id == selectedTextOverlayId
                            Box(
                                modifier = Modifier
                                    .offset(x = offsetDp)
                                    .width(wDp)
                                    .fillMaxHeight()
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (selected) Color(0xFF3A2312) else Color(0xFF1F222B))
                                    .border(
                                        1.dp,
                                        if (selected) ObsidianColors.OrangeCore else ObsidianColors.BevelMid,
                                        RoundedCornerShape(6.dp)
                                    )
                                    .obsidianPressable(onClick = { onSelectTextOverlay(item.id) })
                                    .padding(horizontal = 6.dp),
                                contentAlignment = Alignment.CenterStart
                            ) {
                                Text(
                                    text = item.text,
                                    style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.sp, fontSize = 10.sp),
                                    color = ObsidianColors.TextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        doc.imageOverlays.forEach { img ->
                            val offsetDp = with(density) { ((img.startUs / 1_000_000f) * pxPerSec).toDp() }
                            val wDp = with(density) { ((img.durationUs / 1_000_000f) * pxPerSec).toDp().coerceAtLeast(44.dp) }
                            Box(
                                modifier = Modifier
                                    .offset(x = offsetDp)
                                    .width(wDp)
                                    .fillMaxHeight()
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(Color(0xFF1B2733))
                                    .border(1.dp, ObsidianColors.StatusInfo.copy(alpha = 0.6f), RoundedCornerShape(6.dp))
                                    .padding(horizontal = 6.dp),
                                contentAlignment = Alignment.CenterStart
                            ) {
                                Text(
                                    text = if (img.isPiP) "PiP: ${img.label}" else "IMG: ${img.label}",
                                    style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.sp, fontSize = 10.sp),
                                    color = ObsidianColors.TextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }

                // Vertical Glowing Orange Playhead Needle
                val playheadX = with(density) { ((playheadUs / 1_000_000f) * pxPerSec).toDp() }
                Box(
                    modifier = Modifier
                        .offset(x = playheadX)
                        .width(2.dp)
                        .height(142.dp)
                        .background(ObsidianColors.OrangeBright)
                )
            }
        }
    }
}

@Composable
private fun WaveformBarBox(
    label: String,
    peaks: List<Float>,
    selected: Boolean,
    muted: Boolean,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(7.dp))
            .background(Color(0xFF1E1A30))
            .border(
                width = if (selected) 1.5.dp else 1.dp,
                color = if (selected) ObsidianColors.OrangeCore else Color(0x557C68C8),
                shape = RoundedCornerShape(7.dp)
            )
    ) {
        Canvas(modifier = Modifier.fillMaxSize().padding(horizontal = 4.dp, vertical = 4.dp)) {
            val count = peaks.size.coerceAtLeast(1)
            val barStep = size.width / count
            val midY = size.height / 2f
            val color = if (muted) ObsidianColors.TextMuted else Color(0xFF9C8CE8)
            peaks.forEachIndexed { i, amp ->
                val halfH = (amp.coerceIn(0.08f, 1f) * midY)
                val x = i * barStep + barStep / 2f
                drawLine(
                    color = color,
                    start = Offset(x, midY - halfH),
                    end = Offset(x, midY + halfH),
                    strokeWidth = (barStep * 0.55f).coerceIn(1.5f, 4f)
                )
            }
        }
        Text(
            text = if (muted) "$label (Muted)" else label,
            style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.sp, fontSize = 9.sp),
            color = ObsidianColors.TextPrimary.copy(alpha = 0.85f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(horizontal = 5.dp, vertical = 2.dp)
        )
    }
}
