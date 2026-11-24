package com.aidj.app

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EqualizerModalSheet(
    accent: Color,
    onOpenExternalEq: () -> Unit,
    onDismiss: () -> Unit
) {
    val en = LocalStrings.current.isEn
    val cfg by EqStore.config.collectAsState()
    var activeBand by remember { mutableIntStateOf(-1) }

    val responseCurve = remember(cfg.bands, cfg.bassDb, cfg.trebleDb, cfg.preampDb) {
        DspEqualizerProcessor.computeResponseCurve(cfg, points = 72)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Color(0xFF0E1119),
        contentColor = Color.White
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 18.dp).padding(bottom = 22.dp)
        ) {
            // Header: title + EQ & Limiter toggles
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column {
                    Text(
                        if (en) "Equalizer" else "Эквалайзер",
                        fontSize = 19.sp, fontWeight = FontWeight.Bold, color = Color.White
                    )
                    Text(
                        if (en) "64-bit DSP · 10-band + Tone" else "64-bit DSP · 10 полос + Тембр",
                        fontSize = 11.sp, color = Color.White.copy(alpha = 0.55f)
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    EqTogglePill(
                        label = if (en) "Limit" else "Лимитер",
                        checked = cfg.limiter,
                        accent = accent
                    ) { EqStore.update { it.copy(limiter = !it.limiter) } }

                    EqTogglePill(
                        label = "EQ",
                        checked = cfg.enabled,
                        accent = accent
                    ) { EqStore.update { it.copy(enabled = !it.enabled) } }
                }
            }

            Spacer(Modifier.height(12.dp))

            // Presets carousel
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                items(EqPreset.entries) { preset ->
                    val sel = cfg.preset == preset
                    val bg by animateColorAsState(
                        if (sel) accent else Color.White.copy(alpha = 0.07f),
                        tween(180), label = "pbg"
                    )
                    val tc by animateColorAsState(
                        if (sel) Color(0xFF0A0B0F) else Color.White.copy(alpha = 0.82f),
                        tween(180), label = "ptc"
                    )
                    Box(
                        modifier = Modifier.clip(RoundedCornerShape(50))
                            .background(bg)
                            .clickable { EqStore.applyPreset(preset) }
                            .padding(horizontal = 13.dp, vertical = 7.dp)
                    ) {
                        Text(preset.label(en), color = tc, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            // Live Frequency Response Curve (20 Hz .. 20 kHz)
            Box(
                modifier = Modifier.fillMaxWidth().height(84.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color.White.copy(alpha = 0.035f))
                    .border(0.6.dp, Color.White.copy(alpha = 0.09f), RoundedCornerShape(14.dp))
            ) {
                val curveAlpha = if (cfg.enabled) 1f else 0.35f
                Canvas(Modifier.fillMaxSize().padding(horizontal = 8.dp, vertical = 8.dp)) {
                    val w = size.width; val h = size.height
                    val midY = h / 2f
                    val maxDb = 15f

                    // Reference grid (+6, 0, -6 dB)
                    listOf(-6f, 0f, 6f).forEach { db ->
                        val y = midY - (db / maxDb) * (h / 2f)
                        drawLine(
                            color = Color.White.copy(alpha = if (db == 0f) 0.16f else 0.06f),
                            start = Offset(0f, y), end = Offset(w, y),
                            strokeWidth = if (db == 0f) 1.dp.toPx() else 0.7.dp.toPx()
                        )
                    }

                    val strokePath = Path()
                    val fillPath = Path()
                    for (i in responseCurve.indices) {
                        val x = (i.toFloat() / (responseCurve.size - 1)) * w
                        val y = (midY - (responseCurve[i].coerceIn(-maxDb, maxDb) / maxDb) * (h / 2f)).coerceIn(2f, h - 2f)
                        if (i == 0) {
                            strokePath.moveTo(x, y)
                            fillPath.moveTo(x, h)
                            fillPath.lineTo(x, y)
                        } else {
                            strokePath.lineTo(x, y)
                            fillPath.lineTo(x, y)
                        }
                    }
                    fillPath.lineTo(w, h)
                    fillPath.close()

                    drawPath(
                        path = fillPath,
                        brush = Brush.verticalGradient(
                            0f to accent.copy(alpha = 0.32f * curveAlpha),
                            1f to Color.Transparent
                        )
                    )
                    drawPath(
                        path = strokePath,
                        color = accent.copy(alpha = 0.95f * curveAlpha),
                        style = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                    )
                }

                // Active band readout badge
                if (activeBand in 0..9) {
                    val db = cfg.bands[activeBand]
                    val txt = "${EqStore.BAND_LABELS[activeBand]} Hz · ${fmtDb(db)}"
                    Box(
                        Modifier.align(Alignment.TopEnd).padding(6.dp)
                            .clip(RoundedCornerShape(50)).background(Color.Black.copy(alpha = 0.72f))
                            .padding(horizontal = 9.dp, vertical = 3.dp)
                    ) {
                        Text(txt, color = accent, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                } else {
                    Text(
                        if (cfg.enabled) "+12 / -12 dB" else (if (en) "BYPASS" else "ВЫКЛ"),
                        color = Color.White.copy(alpha = 0.38f),
                        fontSize = 9.5.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.align(Alignment.TopEnd).padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }

            Spacer(Modifier.height(10.dp))

            // 10-Band Multi-Touch Vertical Fader Bank (supports sweeping across bands & double-tap reset)
            val bandsRef by rememberUpdatedState(cfg.bands)
            var lastTapBand by remember { mutableIntStateOf(-1) }
            var lastTapMs by remember { mutableLongStateOf(0L) }

            Column(
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color.White.copy(alpha = 0.03f))
                    .border(0.6.dp, Color.White.copy(alpha = 0.07f), RoundedCornerShape(14.dp))
                    .padding(horizontal = 6.dp, vertical = 8.dp)
            ) {
                Canvas(
                    modifier = Modifier.fillMaxWidth().height(176.dp)
                        .pointerInput(Unit) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                down.consume()
                                val padY = 12.dp.toPx()
                                val trackH = (size.height - padY * 2f).coerceAtLeast(1f)
                                val downBand = ((down.position.x / size.width) * 10f).toInt().coerceIn(0, 9)
                                val now = System.currentTimeMillis()
                                val isDoubleTap = (downBand == lastTapBand && now - lastTapMs < 300L)
                                lastTapBand = downBand
                                lastTapMs = now

                                fun applyTouch(pos: Offset) {
                                    val idx = ((pos.x / size.width) * 10f).toInt().coerceIn(0, 9)
                                    activeBand = idx
                                    val norm = 1f - ((pos.y - padY) / trackH).coerceIn(0f, 1f)
                                    val rawDb = norm * 24f - 12f
                                    val snapped = if (abs(rawDb) < 0.45f) 0f else (rawDb * 2f).roundToInt() / 2f
                                    if (abs(bandsRef[idx] - snapped) >= 0.25f) EqStore.setBand(idx, snapped)
                                }

                                if (isDoubleTap) {
                                    activeBand = downBand
                                    EqStore.setBand(downBand, 0f)
                                    lastTapBand = -1
                                } else {
                                    applyTouch(down.position)
                                }

                                var moved = false
                                while (true) {
                                    val ev = awaitPointerEvent()
                                    val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                                    if (!ch.pressed) {
                                        ch.consume()
                                        break
                                    }
                                    ch.consume()
                                    if (!isDoubleTap || moved || (ch.position - down.position).getDistance() > 14f) {
                                        moved = true
                                        applyTouch(ch.position)
                                    }
                                }
                                activeBand = -1
                            }
                        }
                ) {
                    val padY = 12.dp.toPx()
                    val trackH = size.height - padY * 2f
                    val midY = padY + trackH / 2f
                    val slotW = size.width / 10f
                    val trackW = 4.dp.toPx()
                    val onAlpha = if (cfg.enabled) 1f else 0.42f

                    // Center 0dB line
                    drawLine(
                        Color.White.copy(alpha = 0.12f),
                        Offset(slotW * 0.3f, midY), Offset(size.width - slotW * 0.3f, midY),
                        strokeWidth = 1.dp.toPx()
                    )

                    for (i in 0 until 10) {
                        val cx = slotW * (i + 0.5f)
                        val db = cfg.bands.getOrElse(i) { 0f }.coerceIn(-12f, 12f)
                        val norm = (db + 12f) / 24f
                        val thumbY = padY + (1f - norm) * trackH
                        val isAct = i == activeBand

                        // Background rail
                        drawRoundRect(
                            Color.White.copy(alpha = if (isAct) 0.18f else 0.09f),
                            Offset(cx - trackW / 2f, padY),
                            Size(trackW, trackH),
                            CornerRadius(trackW / 2f)
                        )

                        // Active fill from 0 dB center to thumb
                        val fillTop = minOf(midY, thumbY)
                        val fillH = abs(thumbY - midY)
                        if (fillH > 1f) {
                            drawRoundRect(
                                accent.copy(alpha = (if (isAct) 1f else 0.85f) * onAlpha),
                                Offset(cx - trackW / 2f, fillTop),
                                Size(trackW, fillH),
                                CornerRadius(trackW / 2f)
                            )
                        }

                        // Glowing thumb knob
                        val r = if (isAct) 8.5.dp.toPx() else 6.2.dp.toPx()
                        if (isAct) {
                            drawCircle(accent.copy(alpha = 0.28f), r * 1.65f, Offset(cx, thumbY))
                        }
                        drawCircle(
                            if (isAct || abs(db) > 0.1f) accent.copy(alpha = onAlpha) else Color.White.copy(alpha = 0.82f * onAlpha),
                            r, Offset(cx, thumbY)
                        )
                        drawCircle(Color(0xFF0E1119), r * 0.36f, Offset(cx, thumbY))
                    }
                }

                // Crisp frequency labels + current dB values under every band
                Row(Modifier.fillMaxWidth()) {
                    for (i in 0 until 10) {
                        val db = cfg.bands.getOrElse(i) { 0f }
                        val isAct = i == activeBand
                        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                EqStore.BAND_LABELS[i],
                                color = if (isAct) accent else Color.White.copy(alpha = 0.72f),
                                fontSize = 9.5.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, maxLines = 1
                            )
                            Text(
                                if (abs(db) < 0.05f) "0" else String.format(Locale.US, "%+.0f", db),
                                color = if (abs(db) >= 0.05f && cfg.enabled) accent.copy(alpha = 0.9f) else Color.White.copy(alpha = 0.38f),
                                fontSize = 8.5.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center, maxLines = 1
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            // 2x2 Tone & Stage controls: Preamp, Stereo, Bass, Treble
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CompactToneSlider(
                    title = if (en) "Preamp" else "Преамп",
                    valueText = fmtDb(cfg.preampDb),
                    value = cfg.preampDb,
                    range = -12f..6f,
                    accent = accent,
                    modifier = Modifier.weight(1f)
                ) { v ->
                    val snapped = if (abs(v) < 0.35f) 0f else (v * 2f).roundToInt() / 2f
                    EqStore.update { it.copy(enabled = true, preampDb = snapped) }
                }

                CompactToneSlider(
                    title = if (en) "Stereo" else "Стерео",
                    valueText = "${(cfg.stereoWidth * 100).roundToInt()}%",
                    value = cfg.stereoWidth,
                    range = 0f..1.5f,
                    accent = accent,
                    modifier = Modifier.weight(1f)
                ) { v ->
                    val snapped = if (abs(v - 1f) < 0.04f) 1f else (v * 20f).roundToInt() / 20f
                    EqStore.update { it.copy(enabled = true, stereoWidth = snapped) }
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CompactToneSlider(
                    title = if (en) "Bass" else "Бас",
                    valueText = fmtDb(cfg.bassDb),
                    value = cfg.bassDb,
                    range = -10f..10f,
                    accent = accent,
                    modifier = Modifier.weight(1f)
                ) { v ->
                    val snapped = if (abs(v) < 0.35f) 0f else (v * 2f).roundToInt() / 2f
                    EqStore.update { it.copy(enabled = true, preset = EqPreset.CUSTOM, bassDb = snapped) }
                }

                CompactToneSlider(
                    title = if (en) "Treble" else "Верха",
                    valueText = fmtDb(cfg.trebleDb),
                    value = cfg.trebleDb,
                    range = -10f..10f,
                    accent = accent,
                    modifier = Modifier.weight(1f)
                ) { v ->
                    val snapped = if (abs(v) < 0.35f) 0f else (v * 2f).roundToInt() / 2f
                    EqStore.update { it.copy(enabled = true, preset = EqPreset.CUSTOM, trebleDb = snapped) }
                }
            }

            Spacer(Modifier.height(8.dp))

            // Footer: Reset + External EQ shortcut
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    if (en) "Double-tap band to reset · drag across to draw"
                    else "2× тап — сброс полосы · проведи поперёк чтобы нарисовать",
                    color = Color.White.copy(alpha = 0.38f), fontSize = 9.5.sp,
                    modifier = Modifier.weight(1f).padding(end = 6.dp)
                )
                Row {
                    TextButton(
                        onClick = { EqStore.reset() },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                    ) { Text(if (en) "Reset" else "Сброс", color = Color.White.copy(alpha = 0.72f), fontSize = 12.sp) }

                    TextButton(
                        onClick = { onDismiss(); onOpenExternalEq() },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                    ) { Text(if (en) "External EQ" else "Внешний EQ", color = accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
                }
            }
        }
    }
}

@Composable
private fun EqTogglePill(label: String, checked: Boolean, accent: Color, onClick: () -> Unit) {
    val bg by animateColorAsState(if (checked) accent else Color.White.copy(alpha = 0.09f), tween(180), label = "etp")
    val tc by animateColorAsState(if (checked) Color(0xFF0A0B0F) else Color.White.copy(alpha = 0.75f), tween(180), label = "etc")
    Box(
        modifier = Modifier.clip(RoundedCornerShape(50))
            .background(bg)
            .clickable { onClick() }
            .padding(horizontal = 13.dp, vertical = 6.dp)
    ) {
        Text(label, color = tc, fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun CompactToneSlider(
    title: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    accent: Color,
    modifier: Modifier = Modifier,
    onChange: (Float) -> Unit
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(Color.White.copy(alpha = 0.04f))
            .border(0.5.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(12.dp))
            .padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(title, color = Color.White.copy(alpha = 0.82f), fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
            Text(valueText, color = accent, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
        }
        Slider(
            value = value,
            onValueChange = onChange,
            valueRange = range,
            colors = SliderDefaults.colors(
                thumbColor = accent,
                activeTrackColor = accent,
                inactiveTrackColor = Color.White.copy(alpha = 0.14f)
            ),
            modifier = Modifier.fillMaxWidth().height(28.dp)
        )
    }
}

private fun fmtDb(db: Float): String =
    if (abs(db) < 0.05f) "0.0 dB" else String.format(Locale.US, "%+.1f dB", db)
