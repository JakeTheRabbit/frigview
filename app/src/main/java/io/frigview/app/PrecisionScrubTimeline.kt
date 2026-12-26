package io.frigview.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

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
 * UniFi Protect-style Precision Waveform Timeline with:
 * - Pinch-to-zoom (1h -> 5s frame level)
 * - Activity/audio waveform bars spiked on detections
 * - Draggable green IN and amber OUT handles with crisp pill badges that live-seek frame-by-frame
 * - Glowing white playhead needle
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
    var trackWidthPx by remember { mutableIntStateOf(1) }
    val density = LocalDensity.current

    Column(modifier = modifier.fillMaxWidth()) {
        // Time ruler labels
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

        Spacer(Modifier.height(3.dp))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(60.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(Color(0xFF131722))
                .border(BorderStroke(1.dp, UniFiHairline), RoundedCornerShape(10.dp))
                .onSizeChanged { trackWidthPx = it.width.coerceAtLeast(1) }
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
                            return if (latestViewSpan <= 15_000L) (raw / 33L) * 33L else raw
                        }

                        val hitPx = 44f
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
                                    DragTarget.PLAYHEAD -> onScrubToMs(ms, true)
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

                // 1. Subtle ruler grid lines
                val tickStepMs = when {
                    viewSpanMs <= 5_000L -> 500L
                    viewSpanMs <= 15_000L -> 1_000L
                    viewSpanMs <= 60_000L -> 5_000L
                    viewSpanMs <= 300_000L -> 30_000L
                    viewSpanMs <= 900_000L -> 60_000L
                    else -> 300_000L
                }
                var t = ((viewStartMs / tickStepMs) + 1) * tickStepMs
                while (t < viewStartMs + viewSpanMs) {
                    val tx = xOf(t)
                    drawLine(Color(0x14FFFFFF), Offset(tx, 0f), Offset(tx, h), strokeWidth = 1f)
                    t += tickStepMs
                }

                // 2. Recorded segments backdrop
                for (seg in segments) {
                    val sMs = seg.startTime * 1000L
                    val eMs = seg.endTime * 1000L
                    if (eMs < viewStartMs || sMs > viewStartMs + viewSpanMs) continue
                    val x1 = xOf(sMs).coerceIn(0f, w)
                    val x2 = xOf(eMs).coerceIn(0f, w)
                    if (x2 > x1) {
                        drawRect(Color(0xFF1B2230), Offset(x1, 8f), Size((x2 - x1).coerceAtLeast(2f), h - 16f))
                    }
                }

                // 3. UniFi-style Audio/Activity Waveform Bars
                val barCount = 46
                val barGap = 2.5f
                val barW = ((w - barGap * (barCount + 1)) / barCount).coerceAtLeast(2.5f)
                val maxBarH = h - 16f
                for (i in 0 until barCount) {
                    val bx = barGap + i * (barW + barGap)
                    val bTime = viewStartMs + ((bx / w) * span).toLong()
                    val nearEvent = events.any { ev ->
                        val sMs = (ev.startTime * 1000.0).toLong()
                        val eMs = ((ev.endTime ?: (ev.startTime + 10.0)) * 1000.0).toLong()
                        bTime in (sMs - 1500L)..(eMs + 1500L)
                    }
                    val hash = abs(((bTime / 650L) * 2654435761L) % 100L).toFloat() / 100f
                    val amp = if (nearEvent) 0.45f + hash * 0.50f else 0.14f + hash * 0.22f
                    val bh = (maxBarH * amp).coerceAtLeast(5f)
                    val barColor = if (nearEvent) Color(0xCC3898FF) else Color(0x4794A3B8)
                    drawRoundRect(
                        color = barColor,
                        topLeft = Offset(bx, h - 7f - bh),
                        size = Size(barW, bh),
                        cornerRadius = CornerRadius(3f, 3f),
                    )
                }

                // 4. Event indicator dots along bottom edge
                for (ev in events) {
                    val sMs = (ev.startTime * 1000.0).toLong()
                    val eMs = ((ev.endTime ?: (ev.startTime + 10.0)) * 1000.0).toLong()
                    if (eMs < viewStartMs || sMs > viewStartMs + viewSpanMs) continue
                    val x1 = xOf(sMs).coerceIn(0f, w)
                    val x2 = xOf(eMs).coerceIn(0f, w)
                    val color = when {
                        ev.label == "person" -> AlarmRed
                        ev.label in setOf("car", "truck", "motorcycle") -> WarnAmber
                        else -> UniFiBlueSoft
                    }
                    drawRect(color, Offset(x1, h - 4f), Size((x2 - x1).coerceAtLeast(5f), 4f))
                }

                // 5. Electric Blue selected [IN .. OUT] range
                if (selectionStartMs != null && selectionEndMs != null) {
                    val lo = minOf(selectionStartMs, selectionEndMs)
                    val hi = maxOf(selectionStartMs, selectionEndMs)
                    val sx1 = xOf(lo).coerceIn(0f, w)
                    val sx2 = xOf(hi).coerceIn(0f, w)
                    if (hi >= viewStartMs && lo <= viewStartMs + viewSpanMs) {
                        drawRect(AccentCyan.copy(alpha = 0.22f), Offset(sx1, 0f), Size((sx2 - sx1).coerceAtLeast(4f), h))
                        drawRect(AccentCyan, Offset(sx1, 0f), Size((sx2 - sx1).coerceAtLeast(4f), 2.5f))
                        drawRect(AccentCyan, Offset(sx1, h - 2.5f), Size((sx2 - sx1).coerceAtLeast(4f), 2.5f))
                    }
                }

                // 6. Green IN & Amber OUT vertical handle lines
                if (selectionStartMs != null && selectionStartMs in (viewStartMs - 1000L)..(viewStartMs + viewSpanMs + 1000L)) {
                    val sx = xOf(selectionStartMs).coerceIn(4f, w - 4f)
                    drawLine(LiveGreen, Offset(sx, 0f), Offset(sx, h), strokeWidth = 3.5f)
                }
                if (selectionEndMs != null && selectionEndMs in (viewStartMs - 1000L)..(viewStartMs + viewSpanMs + 1000L)) {
                    val ex = xOf(selectionEndMs).coerceIn(4f, w - 4f)
                    drawLine(WarnAmber, Offset(ex, 0f), Offset(ex, h), strokeWidth = 3.5f)
                }

                // 7. Crisp glowing white playhead needle
                val px = xOf(currentEpochMs).coerceIn(2f, w - 2f)
                drawRect(Color(0x44FFFFFF), Offset(px - 3.5f, 0f), Size(7f, h))
                drawRect(Color.White, Offset(px - 1.25f, 0f), Size(2.5f, h))
            }

            // Crisp floating "IN" badge on green start handle
            if (selectionStartMs != null && selectionStartMs in viewStartMs..(viewStartMs + viewSpanMs)) {
                val frac = ((selectionStartMs - viewStartMs).toFloat() / viewSpanMs.coerceAtLeast(1000L).toFloat()).coerceIn(0f, 1f)
                val badgeHalfPx = with(density) { 12.dp.roundToPx() }
                val xPx = (frac * trackWidthPx).roundToInt().coerceIn(badgeHalfPx, (trackWidthPx - badgeHalfPx).coerceAtLeast(badgeHalfPx)) - badgeHalfPx
                Box(
                    modifier = Modifier
                        .offset { IntOffset(xPx, 3) }
                        .clip(RoundedCornerShape(4.dp))
                        .background(LiveGreen)
                        .padding(horizontal = 4.dp, vertical = 1.dp)
                ) {
                    Text("IN", color = Color(0xFF04210E), fontWeight = FontWeight.ExtraBold, fontSize = 8.sp)
                }
            }

            // Crisp floating "OUT" badge on amber finish handle
            if (selectionEndMs != null && selectionEndMs in viewStartMs..(viewStartMs + viewSpanMs)) {
                val frac = ((selectionEndMs - viewStartMs).toFloat() / viewSpanMs.coerceAtLeast(1000L).toFloat()).coerceIn(0f, 1f)
                val badgeHalfPx = with(density) { 15.dp.roundToPx() }
                val xPx = (frac * trackWidthPx).roundToInt().coerceIn(badgeHalfPx, (trackWidthPx - badgeHalfPx).coerceAtLeast(badgeHalfPx)) - badgeHalfPx
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .offset { IntOffset(xPx, -3) }
                        .clip(RoundedCornerShape(4.dp))
                        .background(WarnAmber)
                        .padding(horizontal = 4.dp, vertical = 1.dp)
                ) {
                    Text("OUT", color = Color(0xFF261603), fontWeight = FontWeight.ExtraBold, fontSize = 8.sp)
                }
            }
        }
    }
}

