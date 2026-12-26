package io.frigview.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/**
 * Zoom presets from 1-hour overview all the way down to 5-second frame-level scrubbing.
 */
val SCRUB_ZOOM_SPANS_MS = listOf(
    3_600_000L to "1h",
    900_000L to "15m",
    300_000L to "5m",
    60_000L to "1m",
    15_000L to "15s",
    5_000L to "5s (Frame)",
)

fun formatPreciseTime(epochMs: Long, showMillis: Boolean): String {
    val pattern = if (showMillis) "HH:mm:ss.S" else "HH:mm:ss"
    return SimpleDateFormat(pattern, Locale.getDefault()).format(Date(epochMs))
}

private enum class DragTarget { NONE, PLAYHEAD, START_HANDLE, END_HANDLE }

/**
 * Interactive zoomable precision timeline with:
 * - Pinch-to-zoom (1h -> 5s frame level)
 * - Direct touch-drag scrubbing of playhead
 * - Draggable green IN (Start) and amber OUT (Finish) handles that live-seek the video frame-by-frame!
 * - Recorded segments, event markers, and sub-second tick marks when zoomed in
 */
@Composable
fun PrecisionScrubTimeline(
    viewStartMs: Long,
    viewSpanMs: Long,
    currentEpochMs: Long,
    segments: List<RecordingSegment>,
    events: List<FrigateEvent>,
    selectionStartMs: Long?,
    selectionEndMs: Long?,
    onScrubToMs: (Long, Boolean) -> Unit,
    onDragStartHandleMs: (Long) -> Unit,
    onDragEndHandleMs: (Long) -> Unit,
    onPinchZoom: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val latestViewStart by rememberUpdatedState(viewStartMs)
    val latestViewSpan by rememberUpdatedState(viewSpanMs)
    val latestSelStart by rememberUpdatedState(selectionStartMs)
    val latestSelEnd by rememberUpdatedState(selectionEndMs)

    val showMillis = viewSpanMs <= 15_000L

    Column(modifier = modifier.fillMaxWidth()) {
        // Time ruler labels (Left / Center / Right)
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(formatPreciseTime(viewStartMs, showMillis), color = TextMuted, fontSize = 9.sp)
            Text(
                text = formatPreciseTime(currentEpochMs, showMillis),
                color = Color.White,
                fontWeight = FontWeight.Bold,
                fontSize = 10.sp,
            )
            Text(formatPreciseTime(viewStartMs + viewSpanMs, showMillis), color = TextMuted, fontSize = 9.sp)
        }

        Spacer(Modifier.height(2.dp))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(44.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0xFF151B26))
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val w = size.width.toFloat().coerceAtLeast(1f)
                        val span = latestViewSpan.coerceAtLeast(1000L).toFloat()
                        val vStart = latestViewStart

                        fun msToX(ms: Long): Float = ((ms - vStart).toFloat() / span) * w
                        fun xToMs(x: Float): Long {
                            val frac = (x / w).coerceIn(0f, 1f)
                            val raw = vStart + (frac * span).toLong()
                            // Snap to ~33ms frame grid when zoomed to <= 15s
                            return if (latestViewSpan <= 15_000L) (raw / 33L) * 33L else raw
                        }

                        val hitPx = 38f
                        val startX = latestSelStart?.let(::msToX)
                        val endX = latestSelEnd?.let(::msToX)

                        val target = when {
                            startX != null && endX != null &&
                                abs(down.position.x - startX) <= hitPx &&
                                abs(down.position.x - startX) <= abs(down.position.x - endX) -> DragTarget.START_HANDLE
                            endX != null && abs(down.position.x - endX) <= hitPx -> DragTarget.END_HANDLE
                            startX != null && abs(down.position.x - startX) <= hitPx -> DragTarget.START_HANDLE
                            else -> DragTarget.PLAYHEAD
                        }

                        if (target == DragTarget.PLAYHEAD) {
                            onScrubToMs(xToMs(down.position.x), true)
                        }

                        var lastMs = xToMs(down.position.x)
                        var pinched = false

                        while (true) {
                            val event = awaitPointerEvent()
                            val pressed = event.changes.filter { it.pressed }
                            if (pressed.isEmpty()) break

                            if (pressed.size >= 2) {
                                val zoom = event.calculateZoom()
                                if (abs(zoom - 1f) > 0.03f) {
                                    pinched = true
                                    onPinchZoom(zoom)
                                }
                                pressed.forEach { it.consume() }
                                continue
                            }

                            if (!pinched) {
                                val change = pressed.first()
                                val ms = xToMs(change.position.x)
                                lastMs = ms
                                when (target) {
                                    DragTarget.START_HANDLE -> {
                                        onDragStartHandleMs(ms)
                                        onScrubToMs(ms, true)
                                    }
                                    DragTarget.END_HANDLE -> {
                                        onDragEndHandleMs(ms)
                                        onScrubToMs(ms, true)
                                    }
                                    DragTarget.PLAYHEAD -> {
                                        onScrubToMs(ms, true)
                                    }
                                    DragTarget.NONE -> Unit
                                }
                                change.consume()
                            }
                        }

                        if (!pinched && target != DragTarget.NONE) {
                            onScrubToMs(lastMs, false)
                        }
                    }
                }
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height
                val span = viewSpanMs.coerceAtLeast(1000L).toFloat()
                fun xOf(ms: Long): Float = (((ms - viewStartMs).toFloat() / span).coerceIn(-0.05f, 1.05f)) * w

                val trackTop = 10f
                val trackH = h - 20f

                // 1. Subtle ruler tick marks (frames/seconds/minutes depending on zoom)
                val tickStepMs = when {
                    viewSpanMs <= 5_000L -> 500L
                    viewSpanMs <= 15_000L -> 1_000L
                    viewSpanMs <= 60_000L -> 5_000L
                    viewSpanMs <= 300_000L -> 30_000L
                    viewSpanMs <= 900_000L -> 60_000L
                    else -> 300_000L
                }
                val firstTick = ((viewStartMs / tickStepMs) + 1) * tickStepMs
                var t = firstTick
                while (t < viewStartMs + viewSpanMs) {
                    val tx = xOf(t)
                    drawLine(
                        color = Color(0xFF283246),
                        start = Offset(tx, 0f),
                        end = Offset(tx, h),
                        strokeWidth = 1f,
                    )
                    t += tickStepMs
                }

                // 2. Recorded segments + UniFi-style activity/audio waveform bars
                for (seg in segments) {
                    val sMs = seg.startTime * 1000L
                    val eMs = seg.endTime * 1000L
                    if (eMs < viewStartMs || sMs > viewStartMs + viewSpanMs) continue
                    val x1 = xOf(sMs).coerceIn(0f, w)
                    val x2 = xOf(eMs).coerceIn(0f, w)
                    if (x2 > x1) {
                        drawRect(
                            color = Color(0xFF1F2735),
                            topLeft = Offset(x1, trackTop),
                            size = Size((x2 - x1).coerceAtLeast(2f), trackH),
                        )
                    }
                }

                // Subtle audio/activity waveform bars across the timeline
                val barCount = 42
                val barGap = 2f
                val barW = ((w - barGap * barCount) / barCount).coerceAtLeast(2f)
                for (i in 0 until barCount) {
                    val bx = i * (barW + barGap)
                    val bTime = viewStartMs + ((bx / w) * span).toLong()
                    val nearEvent = events.any { ev ->
                        val sMs = (ev.startTime * 1000.0).toLong()
                        val eMs = ((ev.endTime ?: (ev.startTime + 10.0)) * 1000.0).toLong()
                        bTime in (sMs - 1500L)..(eMs + 1500L)
                    }
                    val hash = kotlin.math.abs(((bTime / 750L) * 2654435761L) % 100L).toFloat() / 100f
                    val amp = if (nearEvent) 0.42f + hash * 0.52f else 0.14f + hash * 0.18f
                    val bh = (trackH * amp).coerceAtLeast(4f)
                    val barColor = if (nearEvent) Color(0xBB3898FF) else Color(0x4494A3B8)
                    drawRoundRect(
                        color = barColor,
                        topLeft = Offset(bx, h - 8f - bh),
                        size = Size(barW, bh),
                        cornerRadius = CornerRadius(2f, 2f),
                    )
                }

                // 3. Event ticks
                for (ev in events) {
                    val sMs = (ev.startTime * 1000.0).toLong()
                    val eMs = ((ev.endTime ?: (ev.startTime + 10.0)) * 1000.0).toLong()
                    if (eMs < viewStartMs || sMs > viewStartMs + viewSpanMs) continue
                    val x1 = xOf(sMs).coerceIn(0f, w)
                    val x2 = xOf(eMs).coerceIn(0f, w)
                    val color = when {
                        ev.label == "person" -> AlarmRed
                        ev.label in setOf("car", "truck", "motorcycle") -> WarnAmber
                        else -> AccentCyan
                    }
                    drawRect(
                        color = color.copy(alpha = 0.85f),
                        topLeft = Offset(x1, h - 6f),
                        size = Size((x2 - x1).coerceAtLeast(4f), 4f),
                    )
                }

                // 4. Selected [IN .. OUT] export range + draggable handles
                if (selectionStartMs != null && selectionEndMs != null) {
                    val lo = minOf(selectionStartMs, selectionEndMs)
                    val hi = maxOf(selectionStartMs, selectionEndMs)
                    val sx1 = xOf(lo).coerceIn(0f, w)
                    val sx2 = xOf(hi).coerceIn(0f, w)
                    if (hi >= viewStartMs && lo <= viewStartMs + viewSpanMs) {
                        drawRect(
                            color = AccentCyan.copy(alpha = 0.24f),
                            topLeft = Offset(sx1, 0f),
                            size = Size((sx2 - sx1).coerceAtLeast(4f), h),
                        )
                        drawRect(color = AccentCyan, topLeft = Offset(sx1, 0f), size = Size((sx2 - sx1).coerceAtLeast(4f), 2.5f))
                        drawRect(color = AccentCyan, topLeft = Offset(sx1, h - 2.5f), size = Size((sx2 - sx1).coerceAtLeast(4f), 2.5f))
                    }
                }

                // IN handle (Green grip pill on left)
                if (selectionStartMs != null && selectionStartMs in (viewStartMs - 1000L)..(viewStartMs + viewSpanMs + 1000L)) {
                    val sx = xOf(selectionStartMs).coerceIn(6f, w - 6f)
                    drawLine(LiveGreen, Offset(sx, 0f), Offset(sx, h), strokeWidth = 4f)
                    drawRoundRect(
                        color = LiveGreen,
                        topLeft = Offset(sx - 8f, 2f),
                        size = Size(16f, 16f),
                        cornerRadius = CornerRadius(4f, 4f),
                    )
                }

                // OUT handle (Amber grip pill on bottom)
                if (selectionEndMs != null && selectionEndMs in (viewStartMs - 1000L)..(viewStartMs + viewSpanMs + 1000L)) {
                    val ex = xOf(selectionEndMs).coerceIn(6f, w - 6f)
                    drawLine(WarnAmber, Offset(ex, 0f), Offset(ex, h), strokeWidth = 4f)
                    drawRoundRect(
                        color = WarnAmber,
                        topLeft = Offset(ex - 8f, h - 18f),
                        size = Size(16f, 16f),
                        cornerRadius = CornerRadius(4f, 4f),
                    )
                }

                // 5. White playhead needle
                val px = xOf(currentEpochMs).coerceIn(1.5f, w - 1.5f)
                drawRect(
                    color = Color.White,
                    topLeft = Offset(px - 1.5f, 0f),
                    size = Size(3f, h),
                )
            }
        }
    }
}
