package com.aidj.app

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.sin

internal fun fmtTime(ms: Long): String {
    val t = (ms / 1000L).coerceAtLeast(0L)
    return "${t / 60}:${(t % 60).toString().padStart(2, '0')}"
}

internal fun synthBars(trackId: Long, n: Int): FloatArray {
    var s = (trackId xor 0x5DEECE66DL).coerceAtLeast(1L)
    return FloatArray(n) { i ->
        s = (s * 1103515245L + 12345L) and 0x7fffffffL
        val r = (s % 1000L) / 1000f
        val p = i.toFloat() / (n - 1)
        val env = (0.30f + 0.70f * sin(p * Math.PI).toFloat()) * (0.65f + 0.35f * abs(sin(p * 11f)))
        (env * (0.28f + 0.72f * abs(sin(i * 0.42f + r * 3.1f)))).coerceIn(0.14f, 1.0f)
    }
}

internal fun decodeBars(trackId: Long, peaks: String, n: Int): FloatArray {
    if (peaks.length < 16) return synthBars(trackId, n)
    val src = FloatArray(peaks.length) { i ->
        val ch = peaks[i]
        val v = when (ch) {
            in '0'..'9' -> ch - '0'
            in 'a'..'z' -> 10 + (ch - 'a')
            in 'A'..'Z' -> 10 + (ch - 'A')
            else -> 12
        }
        (v / 35f).coerceIn(0.10f, 1.0f)
    }
    if (src.size == n) return src
    return FloatArray(n) { i -> src[(i.toFloat() / n * src.size).toInt().coerceIn(0, src.lastIndex)] }
}

@Composable
fun PowerampTapeWaveform(
    trackId: Long, peaks: String = "", positionMs: Long, durationMs: Long, isPlaying: Boolean,
    isMixing: Boolean, accent: Color, showRemaining: Boolean,
    onToggle: () -> Unit, onPrev: () -> Unit, onNext: () -> Unit, onSeek: (Long) -> Unit
) {
    val bars = remember(trackId, peaks) { decodeBars(trackId, peaks, 130) }
    var dragMs by remember { mutableStateOf<Long?>(null) }
    val curDur by rememberUpdatedState(durationMs)
    val curPos by rememberUpdatedState(positionMs)
    val curSeek by rememberUpdatedState(onSeek)
    val isScrubbing = dragMs != null
    val shownMs = dragMs ?: positionMs

    val ovAlpha by animateFloatAsState(if (isScrubbing) 0f else 1f, tween(170), label = "oa")
    val ovScale by animateFloatAsState(if (isScrubbing) 0.84f else 1f, tween(170), label = "os")
    val scrubAlpha by animateFloatAsState(if (isScrubbing) 1f else 0f, tween(150), label = "sa")

    Box(Modifier.fillMaxWidth().height(114.dp), contentAlignment = Alignment.Center) {
        Canvas(
            modifier = Modifier.fillMaxSize().pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { if (curDur > 0L) dragMs = curPos },
                    onHorizontalDrag = { ch, dx ->
                        ch.consume()
                        val d = curDur; if (d > 0L) {
                            val totalW = bars.size * 7.dp.toPx()
                            val base = dragMs ?: curPos
                            dragMs = (base - (dx / totalW) * d).toLong().coerceIn(0L, d)
                        }
                    },
                    onDragEnd = { dragMs?.let { curSeek(it) }; dragMs = null },
                    onDragCancel = { dragMs = null }
                )
            }
        ) {
            val step = 7.dp.toPx(); val barW = 3.6.dp.toPx()
            val totalW = bars.size * step; val cx = size.width / 2f; val cy = size.height / 2f
            val frac = if (curDur > 0L) (shownMs.toFloat() / curDur).coerceIn(0f, 1f) else 0f
            val headX = frac * totalW
            val upcomingCol = if (isMixing) accent else Color.White

            for (i in bars.indices) {
                val x = cx + (i * step - headX)
                if (x < -barW || x > size.width + barW) continue
                val edge = (minOf(x, size.width - x) / (size.width * 0.14f)).coerceIn(0.15f, 1f)
                val h = size.height * 0.86f * bars[i]
                val col = if (x <= cx) Color.White.copy(alpha = 0.28f * edge) else upcomingCol.copy(alpha = 0.86f * edge)
                drawRoundRect(col, Offset(x - barW / 2f, cy - h / 2f), Size(barW, h), CornerRadius(barW / 2f, barW / 2f))
            }
            if (scrubAlpha > 0.02f) {
                drawLine(Color.White.copy(alpha = 0.95f * scrubAlpha), Offset(cx, 6.dp.toPx()), Offset(cx, size.height - 6.dp.toPx()), strokeWidth = 2.5.dp.toPx(), cap = StrokeCap.Round)
            }
        }

        if (scrubAlpha > 0.05f) {
            Box(
                modifier = Modifier.align(Alignment.TopCenter).alpha(scrubAlpha)
                    .clip(RoundedCornerShape(50)).background(Color.Black.copy(alpha = 0.88f))
                    .padding(horizontal = 12.dp, vertical = 4.dp)
            ) { Text(fmtTime(shownMs), color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold) }
        }

        Row(
            modifier = Modifier.alpha(ovAlpha).scale(ovScale),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(Modifier.size(38.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.45f)).clickable(enabled = !isScrubbing) { onPrev() }, contentAlignment = Alignment.Center) {
                IconPrev(Color.White, 18.dp)
            }
            TimePill(fmtTime(shownMs))
            Box(
                modifier = Modifier.size(68.dp).shadow(14.dp, CircleShape).clip(CircleShape)
                    .background(Color.Black).clickable(enabled = !isScrubbing) { onToggle() },
                contentAlignment = Alignment.Center
            ) { if (isPlaying) IconPause(Color.White, 28.dp) else IconPlay(Color.White, 28.dp) }
            val rightTxt = if (durationMs <= 0L) "0:00" else if (showRemaining) "-${fmtTime((durationMs - shownMs).coerceAtLeast(0L))}" else fmtTime(durationMs)
            TimePill(rightTxt)
            Box(Modifier.size(38.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.45f)).clickable(enabled = !isScrubbing) { onNext() }, contentAlignment = Alignment.Center) {
                IconNext(Color.White, 18.dp)
            }
        }
    }
}

@Composable
private fun TimePill(text: String) {
    Box(Modifier.clip(RoundedCornerShape(50)).background(Color.Black.copy(alpha = 0.82f)).padding(horizontal = 9.dp, vertical = 4.dp)) {
        Text(text, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
fun StaticWaveformControls(
    trackId: Long, peaks: String = "", positionMs: Long, durationMs: Long, isPlaying: Boolean,
    isMixing: Boolean, accent: Color, showRemaining: Boolean,
    onToggle: () -> Unit, onPrev: () -> Unit, onNext: () -> Unit, onSeek: (Long) -> Unit
) {
    val bars = remember(trackId, peaks) { decodeBars(trackId, peaks, 54) }
    var widthPx by remember { mutableFloatStateOf(1f) }
    var dragFrac by remember { mutableStateOf<Float?>(null) }
    val curDur by rememberUpdatedState(durationMs); val curSeek by rememberUpdatedState(onSeek)
    val shownFrac = dragFrac ?: if (durationMs > 0L) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    val shownMs = if (dragFrac != null && durationMs > 0L) (dragFrac!! * durationMs).toLong() else positionMs

    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
        Canvas(
            modifier = Modifier.fillMaxWidth().height(46.dp).onSizeChanged { widthPx = it.width.toFloat().coerceAtLeast(1f) }
                .pointerInput(Unit) { detectTapGestures { off -> if (curDur > 0L) curSeek(((off.x / widthPx).coerceIn(0f, 1f) * curDur).toLong()) } }
                .pointerInput(Unit) {
                    detectHorizontalDragGestures(
                        onDragStart = { off -> dragFrac = (off.x / widthPx).coerceIn(0f, 1f) },
                        onHorizontalDrag = { ch, _ -> ch.consume(); dragFrac = (ch.position.x / widthPx).coerceIn(0f, 1f) },
                        onDragEnd = { dragFrac?.let { if (curDur > 0L) curSeek((it * curDur).toLong()) }; dragFrac = null },
                        onDragCancel = { dragFrac = null }
                    )
                }
        ) {
            val slot = size.width / bars.size; val barW = (slot * 0.56f).coerceAtLeast(2f); val cy = size.height / 2f
            val actCol = if (isMixing) accent else Color.White; val inactCol = Color.White.copy(alpha = 0.28f)
            for (i in bars.indices) {
                val h = size.height * bars[i]; val x = i * slot + (slot - barW) / 2f
                drawRoundRect(if ((i + 0.5f) / bars.size <= shownFrac) actCol else inactCol, Offset(x, cy - h / 2f), Size(barW, h), CornerRadius(barW / 2f, barW / 2f))
            }
        }
        Spacer(Modifier.height(4.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(fmtTime(shownMs), color = Color.White.copy(alpha = 0.78f), fontSize = 11.sp, fontWeight = FontWeight.Medium)
            val rightTxt = if (durationMs <= 0L) "0:00" else if (showRemaining) "-${fmtTime((durationMs - shownMs).coerceAtLeast(0L))}" else fmtTime(durationMs)
            Text(rightTxt, color = Color.White.copy(alpha = 0.65f), fontSize = 11.sp, fontWeight = FontWeight.Medium)
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceEvenly) {
            IconButton(onClick = onPrev, modifier = Modifier.size(48.dp)) { IconPrev(Color.White, 26.dp) }
            Box(Modifier.size(62.dp).shadow(12.dp, CircleShape).clip(CircleShape).background(Color.White).clickable { onToggle() }, contentAlignment = Alignment.Center) {
                if (isPlaying) IconPause(Color(0xFF0A0B0F), 28.dp) else IconPlay(Color(0xFF0A0B0F), 28.dp)
            }
            IconButton(onClick = onNext, modifier = Modifier.size(48.dp)) { IconNext(Color.White, 26.dp) }
        }
    }
}
