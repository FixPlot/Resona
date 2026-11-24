package com.aidj.app

import android.content.Context
import android.media.AudioManager
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.*

private val BAND_PALETTE = listOf(
    Color(0xFFF43F5E), // Rose
    Color(0xFF38BDF8), // Sky
    Color(0xFF34D399), // Emerald
    Color(0xFFFBBF24), // Amber
    Color(0xFFA78BFA), // Violet
    Color(0xFFFB7185), // Coral
    Color(0xFF2DD4BF), // Teal
    Color(0xFF60A5FA)  // Blue
)

private fun bandColor(b: EqBand): Color = BAND_PALETTE[b.colorIndex.mod(BAND_PALETTE.size)]

private fun logToNorm(value: Float, minV: Float, maxV: Float): Float =
    (ln(value.coerceIn(minV, maxV) / minV.toDouble()) / ln(maxV.toDouble() / minV.toDouble())).toFloat().coerceIn(0f, 1f)

private fun normToLog(norm: Float, minV: Float, maxV: Float): Float =
    (minV.toDouble() * (maxV.toDouble() / minV.toDouble()).pow(norm.coerceIn(0f, 1f).toDouble())).toFloat().coerceIn(minV, maxV)

private fun freqToNorm(freqHz: Float): Float = logToNorm(freqHz, 20f, 20000f)
private fun normToFreq(norm: Float): Float = normToLog(norm, 20f, 20000f)
private fun qToNorm(q: Float): Float = logToNorm(q, 0.1f, 12f)
private fun normToQ(norm: Float): Float = normToLog(norm, 0.1f, 12f)

private fun fmtFreq(hz: Float): String = when {
    hz < 1000f -> "${hz.roundToInt()} Hz"
    hz < 10000f -> {
        val khz = (hz / 100f).roundToInt() / 10f
        if (abs(khz - khz.roundToInt()) < 0.05f) "${khz.roundToInt()} kHz"
        else String.format(Locale.US, "%.1f kHz", khz)
    }
    else -> "${(hz / 1000f).roundToInt()} kHz"
}

private fun fmtFreqShort(hz: Float): String = when {
    hz < 1000f -> "${hz.roundToInt()}"
    else -> {
        val khz = (hz / 100f).roundToInt() / 10f
        if (abs(khz - khz.roundToInt()) < 0.05f) "${khz.roundToInt()}K"
        else String.format(Locale.US, "%.1fK", khz)
    }
}

private fun fmtMs(ms: Float): String =
    if (ms < 100f) String.format(Locale.US, "%.1fms", ms) else "${ms.roundToInt()}ms"

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun EqualizerScreenContent(
    accent: Color,
    isPlaying: Boolean,
    onOpenExternalEq: () -> Unit,
    onImportPreset: () -> Unit = {}
) {
    val en = LocalStrings.current.isEn
    val cfg by EqStore.config.collectAsState()
    val pagerState = rememberPagerState(initialPage = 0, pageCount = { 2 })
    val scope = rememberCoroutineScope()

    // Activate live FFT spectrum tap ONLY while this screen is mounted
    DisposableEffect(Unit) {
        AudioSpectrumBus.registerObserver()
        onDispose { AudioSpectrumBus.unregisterObserver() }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(Color(0xFF0A0D14).copy(alpha = 0.78f))
            .statusBarsPadding()
    ) {
        // Subtle top page switcher: swipe left <-> right or tap pill
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp)
                .padding(top = 10.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(Color.White.copy(alpha = 0.06f))
                    .border(0.5.dp, Color.White.copy(alpha = 0.09f), RoundedCornerShape(50))
                    .padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                PageMiniPill(
                    label = if (en) "Equalizer" else "Эквалайзер",
                    selected = pagerState.currentPage == 0,
                    activeDot = cfg.eqEnabled || cfg.toneEnabled,
                    accent = accent
                ) { scope.launch { pagerState.animateScrollToPage(0) } }

                PageMiniPill(
                    label = if (en) "Compressor · DVC" else "Компрессор · DVC",
                    selected = pagerState.currentPage == 1,
                    activeDot = cfg.compEnabled || cfg.dvcEnabled,
                    accent = accent
                ) { scope.launch { pagerState.animateScrollToPage(1) } }
            }
        }

        HorizontalPager(
            state = pagerState,
            beyondViewportPageCount = 1,
            modifier = Modifier.fillMaxSize()
        ) { page ->
            if (page == 0) {
                EqualizerMainPage(
                    cfg = cfg,
                    accent = accent,
                    isPlaying = isPlaying,
                    onOpenExternalEq = onOpenExternalEq,
                    onImportPreset = onImportPreset
                )
            } else {
                CompressorOutputPage(
                    cfg = cfg,
                    accent = accent,
                    isPlaying = isPlaying
                )
            }
        }
    }
}

@Composable
private fun PageMiniPill(
    label: String,
    selected: Boolean,
    activeDot: Boolean,
    accent: Color,
    onClick: () -> Unit
) {
    val bg by animateColorAsState(if (selected) accent.copy(alpha = 0.22f) else Color.Transparent, tween(180), label = "pmp")
    val tc by animateColorAsState(if (selected) accent else Color.White.copy(alpha = 0.62f), tween(180), label = "pmt")
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(bg)
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (activeDot) {
            Box(Modifier.size(5.dp).clip(CircleShape).background(accent))
        }
        Text(label, color = tc, fontSize = 11.sp, fontWeight = FontWeight.Bold)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EqualizerMainPage(
    cfg: EqConfig,
    accent: Color,
    isPlaying: Boolean,
    onOpenExternalEq: () -> Unit,
    onImportPreset: () -> Unit
) {
    val en = LocalStrings.current.isEn
    val customPresets by EqStore.customPresets.collectAsState()

    var activeGraphicBand by remember { mutableIntStateOf(-1) }
    var selectedBandId by remember { mutableLongStateOf(cfg.parametricBands.firstOrNull()?.id ?: -1L) }
    var showSaveDialog by remember { mutableStateOf(false) }
    var presetToDelete by remember { mutableStateOf<String?>(null) }

    val selectedBand = remember(cfg.parametricBands, selectedBandId) {
        cfg.parametricBands.firstOrNull { it.id == selectedBandId } ?: cfg.parametricBands.firstOrNull()
    }
    LaunchedEffect(selectedBand?.id) {
        selectedBand?.id?.let { if (selectedBandId != it) selectedBandId = it }
    }

    val responseCurve = remember(cfg) {
        DspEqualizerProcessor.computeResponseCurve(cfg, points = 72)
    }
    val parametricLobes = remember(cfg.mode, cfg.eqEnabled, cfg.parametricBands) {
        if (cfg.mode == EqMode.PARAMETRIC && cfg.eqEnabled) {
            cfg.parametricBands.map { b -> b to DspEqualizerProcessor.computeBandCurve(b, points = 72) }
        } else emptyList()
    }

    // 120Hz smooth spectrum animation state (redraws ONLY the curve Canvas!)
    val displayBars = remember { FloatArray(AudioSpectrumBus.BARS) }
    val rawBars = remember { FloatArray(AudioSpectrumBus.BARS) }
    val specFrame = remember { mutableIntStateOf(0) }
    val playingState by rememberUpdatedState(isPlaying)

    LaunchedEffect(Unit) {
        while (isActive) {
            withFrameNanos {
                var anyVisible = false
                if (playingState) {
                    AudioSpectrumBus.readBars(rawBars)
                    for (i in displayBars.indices) {
                        val t = rawBars[i]
                        val c = displayBars[i]
                        val next = if (t > c) c + (t - c) * 0.45f else c * 0.88f
                        displayBars[i] = if (next < 0.004f) 0f else next
                        if (displayBars[i] > 0f) anyVisible = true
                    }
                } else {
                    for (i in displayBars.indices) {
                        val next = displayBars[i] * 0.84f
                        displayBars[i] = if (next < 0.004f) 0f else next
                        if (displayBars[i] > 0f) anyVisible = true
                    }
                }
                if (playingState || anyVisible) {
                    specFrame.intValue = specFrame.intValue + 1
                }
            }
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 10.dp)
    ) {
        // Header: title + Limit / Tone / Equ toggles
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Text(
                    if (en) "Equalizer" else "Эквалайзер",
                    fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White
                )
                Text(
                    if (cfg.mode == EqMode.PARAMETRIC) {
                        if (en) "64-bit DSP · Parametric (${cfg.parametricBands.size})"
                        else "64-bit DSP · Параметрический (${cfg.parametricBands.size})"
                    } else {
                        if (en) "64-bit DSP · 10-band + Tone" else "64-bit DSP · 10 полос + Тембр"
                    },
                    fontSize = 11.sp, color = Color.White.copy(alpha = 0.55f)
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
                EqTogglePill(
                    label = if (en) "Limit" else "Лимитер",
                    checked = cfg.limiter,
                    accent = accent
                ) { EqStore.update { it.copy(limiter = !it.limiter) } }

                EqTogglePill(
                    label = if (en) "Tone" else "Тембр",
                    checked = cfg.toneEnabled,
                    accent = accent
                ) { EqStore.update { it.copy(toneEnabled = !it.toneEnabled) } }

                EqTogglePill(
                    label = "Equ",
                    checked = cfg.eqEnabled,
                    accent = accent
                ) { EqStore.update { it.copy(eqEnabled = !it.eqEnabled) } }
            }
        }

        Spacer(Modifier.height(12.dp))

        // Presets carousel
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(7.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            items(customPresets, key = { "c:" + it.name }) { cp ->
                val sel = cfg.activeCustomPreset == cp.name
                val bg by animateColorAsState(if (sel) accent else Color.White.copy(alpha = 0.10f), tween(180), label = "cpbg")
                val tc by animateColorAsState(if (sel) Color(0xFF0A0B0F) else Color.White.copy(alpha = 0.90f), tween(180), label = "cptc")
                Box(
                    modifier = Modifier.clip(RoundedCornerShape(50))
                        .background(bg)
                        .combinedClickable(
                            onClick = { EqStore.applyCustomPreset(cp) },
                            onLongClick = { presetToDelete = cp.name }
                        )
                        .padding(horizontal = 13.dp, vertical = 7.dp)
                ) {
                    Text("★ ${cp.name}", color = tc, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                }
            }
            items(EqPreset.entries) { preset ->
                val sel = cfg.activeCustomPreset == null && cfg.preset == preset
                val bg by animateColorAsState(if (sel) accent else Color.White.copy(alpha = 0.08f), tween(180), label = "pbg")
                val tc by animateColorAsState(if (sel) Color(0xFF0A0B0F) else Color.White.copy(alpha = 0.84f), tween(180), label = "ptc")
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

        Spacer(Modifier.height(10.dp))

        // Mode switcher: Graphic <-> Parametric
        SegmentedChoice(
            options = listOf(
                EqMode.GRAPHIC to (if (en) "Graphic 10-band" else "Графический (10)"),
                EqMode.PARAMETRIC to (if (en) "Parametric" else "Параметрический")
            ),
            selected = cfg.mode,
            accent = accent
        ) { m -> EqStore.update { it.copy(mode = m) } }

        Spacer(Modifier.height(10.dp))

        // Live Frequency Response Curve + Mirrored Realtime Spectrum Visualizer!
        val curBands by rememberUpdatedState(cfg.parametricBands)
        val curMode by rememberUpdatedState(cfg.mode)
        Box(
            modifier = Modifier.fillMaxWidth().height(104.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(Color.White.copy(alpha = 0.04f))
                .border(0.6.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(14.dp))
                .pointerInput(Unit) {
                    detectTapGestures { offset ->
                        if (curMode == EqMode.PARAMETRIC && curBands.isNotEmpty()) {
                            val padX = 8.dp.toPx()
                            val w = (size.width - padX * 2f).coerceAtLeast(1f)
                            val tapNorm = ((offset.x - padX) / w).coerceIn(0f, 1f)
                            val nearest = curBands.minByOrNull { b -> abs(freqToNorm(b.freqHz) - tapNorm) }
                            if (nearest != null) selectedBandId = nearest.id
                        }
                    }
                }
        ) {
            val curveAlpha = if (cfg.eqEnabled || cfg.toneEnabled) 1f else 0.35f
            Canvas(Modifier.fillMaxSize().padding(horizontal = 8.dp, vertical = 8.dp)) {
                // Subscribe to 120Hz spectrum ticks inside DrawScope only (zero recomposition!)
                @Suppress("UNUSED_VARIABLE")
                val tick = specFrame.intValue
                val w = size.width; val h = size.height
                val midY = h / 2f
                val maxDb = 16f

                // Reference grid
                listOf(-6f, 0f, 6f).forEach { db ->
                    val y = midY - (db / maxDb) * (h / 2f)
                    drawLine(
                        color = Color.White.copy(alpha = if (db == 0f) 0.14f else 0.05f),
                        start = Offset(0f, y), end = Offset(w, y),
                        strokeWidth = if (db == 0f) 1.dp.toPx() else 0.7.dp.toPx()
                    )
                }
                listOf(100f, 1000f, 10000f).forEach { f ->
                    val x = freqToNorm(f) * w
                    drawLine(
                        color = Color.White.copy(alpha = 0.05f),
                        start = Offset(x, 0f), end = Offset(x, h),
                        strokeWidth = 0.7.dp.toPx()
                    )
                }

                // 1. Mirrored Real-Time Audio Spectrum Bars (Poweramp style, up & down from center)
                val barCount = displayBars.size
                val slotW = w / barCount
                val barW = (slotW * 0.54f).coerceAtLeast(1.8.dp.toPx())
                val maxBarHalfH = h * 0.46f
                for (i in 0 until barCount) {
                    val v = displayBars[i]
                    if (v <= 0.008f) continue
                    val halfH = (v * maxBarHalfH).coerceAtLeast(barW * 0.6f)
                    val bx = i * slotW + (slotW - barW) / 2f
                    val alpha = (0.20f + v * 0.42f).coerceIn(0.18f, 0.64f)
                    drawRoundRect(
                        color = Color.White.copy(alpha = alpha),
                        topLeft = Offset(bx, midY - halfH),
                        size = Size(barW, halfH * 2f),
                        cornerRadius = CornerRadius(barW / 2f, barW / 2f)
                    )
                }

                // 2. Parametric per-band translucent colored lobes
                if (cfg.mode == EqMode.PARAMETRIC && parametricLobes.isNotEmpty()) {
                    for ((band, pts) in parametricLobes) {
                        val isSel = band.id == selectedBand?.id
                        val col = bandColor(band)
                        val fillP = Path()
                        val lineP = Path()
                        for (i in pts.indices) {
                            val x = (i.toFloat() / (pts.size - 1)) * w
                            val y = (midY - (pts[i].coerceIn(-maxDb, maxDb) / maxDb) * (h / 2f)).coerceIn(2f, h - 2f)
                            if (i == 0) {
                                fillP.moveTo(x, midY); fillP.lineTo(x, y)
                                lineP.moveTo(x, y)
                            } else {
                                fillP.lineTo(x, y); lineP.lineTo(x, y)
                            }
                        }
                        fillP.lineTo(w, midY); fillP.close()
                        drawPath(fillP, col.copy(alpha = (if (isSel) 0.28f else 0.14f) * curveAlpha))
                        drawPath(
                            lineP,
                            col.copy(alpha = (if (isSel) 0.85f else 0.38f) * curveAlpha),
                            style = Stroke(width = (if (isSel) 1.5f else 0.9f).dp.toPx())
                        )
                    }
                }

                // 3. Total combined EQ response curve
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

                if (cfg.mode == EqMode.GRAPHIC) {
                    drawPath(
                        path = fillPath,
                        brush = Brush.verticalGradient(
                            0f to accent.copy(alpha = 0.24f * curveAlpha),
                            1f to Color.Transparent
                        )
                    )
                }
                drawPath(
                    path = strokePath,
                    color = (if (cfg.mode == EqMode.PARAMETRIC) Color.White else accent).copy(alpha = 0.96f * curveAlpha),
                    style = Stroke(width = 2.1.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                )

                // 4. Parametric band node markers
                if (cfg.mode == EqMode.PARAMETRIC) {
                    for (b in cfg.parametricBands) {
                        val isSel = b.id == selectedBand?.id
                        val col = bandColor(b)
                        val cx = freqToNorm(b.freqHz) * w
                        val gainForDot = when (b.type) {
                            EqFilterType.LOW_PASS, EqFilterType.HIGH_PASS, EqFilterType.BAND_PASS -> 0f
                            else -> b.gainDb
                        }
                        val cy = (midY - ((gainForDot + cfg.preampDb).coerceIn(-maxDb, maxDb) / maxDb) * (h / 2f))
                            .coerceIn(5.dp.toPx(), h - 5.dp.toPx())
                        val r = if (isSel) 5.5.dp.toPx() else 3.6.dp.toPx()
                        if (isSel) drawCircle(col.copy(alpha = 0.30f), r * 1.9f, Offset(cx, cy))
                        drawCircle(col.copy(alpha = curveAlpha), r, Offset(cx, cy))
                        if (isSel) drawCircle(Color.White, r * 0.42f, Offset(cx, cy))
                    }
                }
            }

            // Top-right readout badge
            val badgeText = when {
                cfg.mode == EqMode.GRAPHIC && activeGraphicBand in 0..9 ->
                    "${EqStore.BAND_LABELS[activeGraphicBand]} Hz · ${fmtDb(cfg.bands[activeGraphicBand])}"
                cfg.mode == EqMode.PARAMETRIC && selectedBand != null ->
                    "${fmtFreq(selectedBand.freqHz)} · ${fmtDb(selectedBand.gainDb)} · Q ${String.format(Locale.US, "%.2f", selectedBand.q)}"
                cfg.eqEnabled || cfg.toneEnabled -> if (cfg.mode == EqMode.PARAMETRIC) "+15 / -15 dB" else "+12 / -12 dB"
                else -> if (en) "BYPASS" else "ВЫКЛ"
            }
            val isHighlightedBadge = (cfg.mode == EqMode.GRAPHIC && activeGraphicBand in 0..9) ||
                (cfg.mode == EqMode.PARAMETRIC && selectedBand != null && (cfg.eqEnabled || cfg.toneEnabled))
            Box(
                Modifier.align(Alignment.TopEnd).padding(6.dp)
                    .clip(RoundedCornerShape(50))
                    .background(if (isHighlightedBadge) Color.Black.copy(alpha = 0.65f) else Color.Transparent)
                    .padding(horizontal = 8.dp, vertical = 2.dp)
            ) {
                Text(
                    badgeText,
                    color = if (isHighlightedBadge) (if (cfg.mode == EqMode.PARAMETRIC && selectedBand != null) bandColor(selectedBand) else accent) else Color.White.copy(alpha = 0.38f),
                    fontSize = 9.5.sp, fontWeight = FontWeight.Bold
                )
            }
        }

        Spacer(Modifier.height(12.dp))

        // Mode-specific editor below response curve
        AnimatedContent(
            targetState = cfg.mode,
            transitionSpec = {
                fadeIn(tween(220, easing = FastOutSlowInEasing)) togetherWith
                    fadeOut(tween(140, easing = FastOutSlowInEasing))
            },
            label = "eqModeBody"
        ) { mode ->
            if (mode == EqMode.GRAPHIC) {
                GraphicFaderBank(
                    cfg = cfg,
                    accent = accent,
                    activeBand = activeGraphicBand,
                    onActiveBandChange = { activeGraphicBand = it }
                )
            } else {
                ParametricEditorPanel(
                    cfg = cfg,
                    selectedBand = selectedBand,
                    accent = accent,
                    onSelectBand = { selectedBandId = it },
                    onAddBand = { EqStore.addParametricBand()?.let { selectedBandId = it.id } }
                )
            }
        }

        Spacer(Modifier.height(12.dp))

        // Shared 2x2 Tone & Stage controls
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CompactToneSlider(
                title = if (en) "Preamp" else "Преамп",
                valueText = fmtDb(cfg.preampDb),
                value = cfg.preampDb.coerceIn(-15f, 12f),
                range = -15f..12f,
                accent = accent,
                modifier = Modifier.weight(1f)
            ) { v ->
                val snapped = if (abs(v) < 0.35f) 0f else (v * 2f).roundToInt() / 2f
                EqStore.update { it.copy(eqEnabled = true, preampDb = snapped) }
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
                EqStore.update { it.copy(eqEnabled = true, stereoWidth = snapped) }
            }
        }
        Spacer(Modifier.height(8.dp))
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
                EqStore.update { it.copy(toneEnabled = true, preset = EqPreset.CUSTOM, activeCustomPreset = null, bassDb = snapped) }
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
                EqStore.update { it.copy(toneEnabled = true, preset = EqPreset.CUSTOM, activeCustomPreset = null, trebleDb = snapped) }
            }
        }

        Spacer(Modifier.height(10.dp))

        // Footer actions
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            TextButton(
                onClick = { showSaveDialog = true },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
            ) { Text(if (en) "+ Save" else "+ Сохранить", color = accent, fontSize = 12.sp, fontWeight = FontWeight.Bold) }

            Row {
                TextButton(
                    onClick = { EqStore.reset() },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                ) { Text(if (en) "Reset" else "Сброс", color = Color.White.copy(alpha = 0.72f), fontSize = 12.sp) }

                TextButton(
                    onClick = onImportPreset,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                ) { Text(if (en) "Import" else "Импорт", color = accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }

                TextButton(
                    onClick = onOpenExternalEq,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                ) { Text(if (en) "Ext EQ" else "Внешн.", color = Color.White.copy(alpha = 0.60f), fontSize = 12.sp) }
            }
        }
    }

    if (showSaveDialog) {
        var nameInput by remember { mutableStateOf(cfg.activeCustomPreset ?: "") }
        AlertDialog(
            onDismissRequest = { showSaveDialog = false },
            containerColor = Color(0xFF141824),
            titleContentColor = Color.White,
            textContentColor = Color.White,
            title = { Text(if (en) "Save EQ Preset" else "Сохранить пресет EQ", fontSize = 17.sp, fontWeight = FontWeight.Bold) },
            text = {
                OutlinedTextField(
                    value = nameInput,
                    onValueChange = { nameInput = it },
                    placeholder = { Text(if (en) "Preset name..." else "Название пресета...", color = Color.White.copy(alpha = 0.4f)) },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = accent, unfocusedBorderColor = Color.White.copy(alpha = 0.22f),
                        focusedTextColor = Color.White, unfocusedTextColor = Color.White, cursorColor = accent
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (nameInput.isNotBlank()) {
                            EqStore.saveCustomPreset(nameInput)
                            showSaveDialog = false
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = accent)
                ) { Text(if (en) "Save" else "Сохранить", color = Color(0xFF0A0B0F), fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { showSaveDialog = false }) {
                    Text(if (en) "Cancel" else "Отмена", color = Color.White.copy(alpha = 0.7f))
                }
            }
        )
    }

    presetToDelete?.let { name ->
        AlertDialog(
            onDismissRequest = { presetToDelete = null },
            containerColor = Color(0xFF141824),
            titleContentColor = Color.White,
            textContentColor = Color.White.copy(alpha = 0.8f),
            title = { Text(if (en) "Delete preset?" else "Удалить пресет?", fontSize = 17.sp, fontWeight = FontWeight.Bold) },
            text = { Text("«$name»") },
            confirmButton = {
                TextButton(onClick = { EqStore.deleteCustomPreset(name); presetToDelete = null }) {
                    Text(if (en) "Delete" else "Удалить", color = Color(0xFFF87171), fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { presetToDelete = null }) {
                    Text(if (en) "Cancel" else "Отмена", color = Color.White.copy(alpha = 0.7f))
                }
            }
        )
    }
}

@Composable
private fun CompressorOutputPage(
    cfg: EqConfig,
    accent: Color,
    isPlaying: Boolean
) {
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    val am = remember(ctx) { ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    val maxVol = remember(am) { am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1) }
    var volNorm by remember {
        mutableFloatStateOf(am.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / maxVol)
    }
    var grDb by remember { mutableFloatStateOf(0f) }

    // Sync hardware volume changes & live compressor GR meter
    LaunchedEffect(isPlaying, cfg.compEnabled) {
        while (isActive) {
            val sysNorm = am.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / maxVol
            if (abs(sysNorm - volNorm) > 0.04f) volNorm = sysNorm
            val targetGr = if (isPlaying && cfg.compEnabled) AudioSpectrumBus.compGrDb else 0f
            grDb = if (targetGr > grDb) targetGr else grDb * 0.82f
            if (grDb < 0.05f) grDb = 0f
            delay(65L)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Header: Compressor & DVC toggle
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Text(
                    if (en) "Dynamics & Output" else "Компрессор и Выход",
                    fontSize = 19.sp, fontWeight = FontWeight.Bold, color = Color.White
                )
                Text(
                    if (cfg.dvcEnabled) {
                        if (en) "DVC Active · 32-bit Float · System DRC bypassed"
                        else "DVC активен · 32-bit Float · без системного DRC"
                    } else {
                        if (en) "64-bit Soft-Knee Compressor · Balance"
                        else "64-bit Soft-Knee компрессор · Баланс"
                    },
                    fontSize = 11.sp,
                    color = if (cfg.dvcEnabled) accent else Color.White.copy(alpha = 0.55f)
                )
            }

            EqTogglePill(
                label = "DVC",
                checked = cfg.dvcEnabled,
                accent = accent
            ) {
                EqStore.update { it.copy(dvcEnabled = !it.dvcEnabled) }
                DjEngine.applyDvcSessionMode()
            }
        }

        Spacer(Modifier.height(14.dp))

        // Row 1: Attack, Release, Ratio
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            RotaryKnob(
                title = if (en) "Attack" else "Атака",
                valueText = fmtMs(cfg.compAttackMs),
                norm = logToNorm(cfg.compAttackMs, 0.5f, 200f),
                ringColor = Color(0xFF22D3EE),
                size = 66.dp,
                active = cfg.compEnabled,
                onChange = { n ->
                    val v = (normToLog(n, 0.5f, 200f) * 10f).roundToInt() / 10f
                    EqStore.update { it.copy(compEnabled = true, compAttackMs = v) }
                },
                onReset = { EqStore.update { it.copy(compAttackMs = 25.0f) } }
            )
            RotaryKnob(
                title = if (en) "Release" else "Релиз",
                valueText = fmtMs(cfg.compReleaseMs),
                norm = logToNorm(cfg.compReleaseMs, 5f, 1000f),
                ringColor = Color(0xFF3B82F6),
                size = 66.dp,
                active = cfg.compEnabled,
                onChange = { n ->
                    val v = (normToLog(n, 5f, 1000f) * 10f).roundToInt() / 10f
                    EqStore.update { it.copy(compEnabled = true, compReleaseMs = v) }
                },
                onReset = { EqStore.update { it.copy(compReleaseMs = 60.0f) } }
            )
            RotaryKnob(
                title = if (en) "Ratio" else "Сжатие",
                valueText = String.format(Locale.US, "%.1f", cfg.compRatio),
                norm = logToNorm(cfg.compRatio, 1.0f, 20f),
                ringColor = Color(0xFF6366F1),
                size = 66.dp,
                active = cfg.compEnabled,
                onChange = { n ->
                    val v = (normToLog(n, 1.0f, 20f) * 10f).roundToInt() / 10f
                    EqStore.update { it.copy(compEnabled = true, compRatio = v) }
                },
                onReset = { EqStore.update { it.copy(compRatio = 2.0f) } }
            )
        }

        Spacer(Modifier.height(14.dp))

        // Row 2: Frequency, Threshold, Gain
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            RotaryKnob(
                title = if (en) "Frequency" else "Частота",
                valueText = if (cfg.compFreqHz >= 23500f) "24.0K" else fmtFreqShort(cfg.compFreqHz),
                norm = logToNorm(cfg.compFreqHz, 20f, 24000f),
                ringColor = Color(0xFFEF4444),
                size = 66.dp,
                active = cfg.compEnabled,
                onChange = { n ->
                    val raw = normToLog(n, 20f, 24000f)
                    val v = if (raw > 22500f) 24000f else if (raw < 1000f) raw.roundToInt().toFloat() else (raw / 100f).roundToInt() * 100f
                    EqStore.update { it.copy(compEnabled = true, compFreqHz = v) }
                },
                onReset = { EqStore.update { it.copy(compFreqHz = 24000f) } }
            )
            RotaryKnob(
                title = if (en) "Threshold" else "Порог",
                valueText = String.format(Locale.US, "%.1fdB", cfg.compThresholdDb),
                norm = ((cfg.compThresholdDb + 40f) / 40f).coerceIn(0f, 1f),
                ringColor = Color(0xFFF59E0B),
                size = 66.dp,
                active = cfg.compEnabled,
                onChange = { n ->
                    val v = ((n * 40f - 40f) * 10f).roundToInt() / 10f
                    EqStore.update { it.copy(compEnabled = true, compThresholdDb = v.coerceIn(-40f, 0f)) }
                },
                onReset = { EqStore.update { it.copy(compThresholdDb = -15.0f) } }
            )
            RotaryKnob(
                title = if (en) "Gain" else "Усиление",
                valueText = String.format(Locale.US, "%.1fdB", cfg.compGainDb),
                norm = (cfg.compGainDb / 24f).coerceIn(0f, 1f),
                ringColor = Color(0xFF38BDF8),
                size = 66.dp,
                active = cfg.compEnabled,
                onChange = { n ->
                    val v = ((n * 24f) * 10f).roundToInt() / 10f
                    EqStore.update { it.copy(compEnabled = true, compGainDb = v.coerceIn(0f, 24f)) }
                },
                onReset = { EqStore.update { it.copy(compGainDb = 4.0f) } }
            )
        }

        Spacer(Modifier.height(14.dp))

        // Compressor Power Pill + Live Gain Reduction indicator
        val compBg by animateColorAsState(
            if (cfg.compEnabled) accent else Color.White.copy(alpha = 0.09f),
            tween(180), label = "cmpbg"
        )
        val compTc by animateColorAsState(
            if (cfg.compEnabled) Color(0xFF0A0B0F) else Color.White.copy(alpha = 0.80f),
            tween(180), label = "cmptc"
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .background(compBg)
                    .clickable { EqStore.update { it.copy(compEnabled = !it.compEnabled) } }
                    .padding(horizontal = 24.dp, vertical = 10.dp)
            ) {
                Text(
                    if (en) "Compressor" else "Компрессор",
                    color = compTc, fontSize = 13.5.sp, fontWeight = FontWeight.Bold
                )
            }

            if (cfg.compEnabled) {
                Column(horizontalAlignment = Alignment.Start, modifier = Modifier.width(74.dp)) {
                    Text(
                        if (grDb > 0.1f) String.format(Locale.US, "GR -%.1f dB", grDb) else "GR 0.0 dB",
                        color = if (grDb > 0.2f) Color(0xFFF59E0B) else Color.White.copy(alpha = 0.45f),
                        fontSize = 10.sp, fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.height(3.dp))
                    Box(
                        Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(50))
                            .background(Color.White.copy(alpha = 0.10f))
                    ) {
                        Box(
                            Modifier.fillMaxHeight().fillMaxWidth((grDb / 18f).coerceIn(0f, 1f))
                                .clip(RoundedCornerShape(50)).background(Color(0xFFF59E0B))
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(18.dp))

        // Balance Knob + Reset button on the right
        Box(Modifier.fillMaxWidth()) {
            RotaryKnob(
                title = if (en) "Balance" else "Баланс",
                valueText = when {
                    abs(cfg.balance) < 0.02f -> "0.00"
                    cfg.balance < 0f -> String.format(Locale.US, "L %.2f", -cfg.balance)
                    else -> String.format(Locale.US, "R %.2f", cfg.balance)
                },
                norm = ((cfg.balance + 1f) / 2f).coerceIn(0f, 1f),
                ringColor = accent,
                size = 82.dp,
                bipolar = true,
                active = true,
                modifier = Modifier.align(Alignment.Center),
                onChange = { n ->
                    val raw = n * 2f - 1f
                    val snapped = if (abs(raw) < 0.04f) 0f else (raw * 50f).roundToInt() / 50f
                    EqStore.update { it.copy(balance = snapped) }
                },
                onReset = { EqStore.update { it.copy(balance = 0f) } }
            )

            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.White.copy(alpha = 0.07f))
                    .border(0.6.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(12.dp))
                    .clickable { EqStore.resetCompressorAndOutput() }
                    .padding(horizontal = 14.dp, vertical = 9.dp)
            ) {
                Text(if (en) "Reset" else "Сброс", color = Color.White.copy(alpha = 0.85f), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
        }

        Spacer(Modifier.height(14.dp))

        // Large Volume Rotary Knob (live synced with device media volume)
        RotaryKnob(
            title = if (en) "Volume" else "Громкость",
            valueText = "${(volNorm * 100f).roundToInt()}%",
            norm = volNorm,
            ringColor = Color(0xFF22C55E),
            size = 112.dp,
            active = true,
            onChange = { n ->
                volNorm = n.coerceIn(0f, 1f)
                val targetStep = (volNorm * maxVol).roundToInt().coerceIn(0, maxVol)
                if (am.getStreamVolume(AudioManager.STREAM_MUSIC) != targetStep) {
                    runCatching { am.setStreamVolume(AudioManager.STREAM_MUSIC, targetStep, 0) }
                }
            },
            onReset = {
                volNorm = 0.5f
                runCatching { am.setStreamVolume(AudioManager.STREAM_MUSIC, (maxVol * 0.5f).roundToInt(), 0) }
            }
        )

        Spacer(Modifier.height(6.dp))
        Text(
            if (en) "Drag knob up/down · double-tap to reset"
            else "Тяни крутилку вверх/вниз · 2× тап — сброс",
            color = Color.White.copy(alpha = 0.36f), fontSize = 10.sp
        )
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun RotaryKnob(
    title: String,
    valueText: String,
    norm: Float,
    ringColor: Color,
    size: Dp,
    active: Boolean,
    bipolar: Boolean = false,
    modifier: Modifier = Modifier,
    onChange: (Float) -> Unit,
    onReset: () -> Unit
) {
    val curNorm by rememberUpdatedState(norm)
    val curOnChange by rememberUpdatedState(onChange)
    val curOnReset by rememberUpdatedState(onReset)
    var dragging by remember { mutableStateOf(false) }

    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Canvas(
            modifier = Modifier
                .size(size)
                .pointerInput(Unit) {
                    detectTapGestures(onDoubleTap = { curOnReset() })
                }
                .pointerInput(Unit) {
                    var startNorm = 0f
                    var accumDy = 0f
                    detectVerticalDragGestures(
                        onDragStart = {
                            dragging = true
                            startNorm = curNorm
                            accumDy = 0f
                        },
                        onVerticalDrag = { ch, dy ->
                            ch.consume()
                            accumDy -= dy
                            val sensitivity = 210.dp.toPx().coerceAtLeast(120f)
                            val next = (startNorm + accumDy / sensitivity).coerceIn(0f, 1f)
                            curOnChange(next)
                        },
                        onDragEnd = { dragging = false },
                        onDragCancel = { dragging = false }
                    )
                }
        ) {
            val w = this.size.width
            val pad = 6.dp.toPx()
            val arcSize = Size(w - pad * 2f, w - pad * 2f)
            val topLeft = Offset(pad, pad)
            val strokeW = (if (dragging) 4.2f else 3.2f).dp.toPx()
            val glowAlpha = if (active) (if (dragging) 0.42f else 0.24f) else 0.08f
            val ringAlpha = if (active) 0.96f else 0.32f

            // Background track arc (270 deg)
            drawArc(
                color = Color.White.copy(alpha = 0.10f),
                startAngle = 135f,
                sweepAngle = 270f,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = strokeW, cap = StrokeCap.Round)
            )

            // Active glowing arc
            val startA = if (bipolar) 270f else 135f
            val sweepA = if (bipolar) (norm - 0.5f) * 270f else norm * 270f
            if (abs(sweepA) > 0.5f) {
                drawArc(
                    color = ringColor.copy(alpha = glowAlpha),
                    startAngle = startA,
                    sweepAngle = sweepA,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = strokeW * 2.6f, cap = StrokeCap.Round)
                )
                drawArc(
                    color = ringColor.copy(alpha = ringAlpha),
                    startAngle = startA,
                    sweepAngle = sweepA,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = strokeW, cap = StrokeCap.Round)
                )
            }

            // Inner matte dark dial body
            val center = Offset(w / 2f, w / 2f)
            val bodyR = (w / 2f - pad - strokeW * 1.15f).coerceAtLeast(10f)
            drawCircle(
                brush = Brush.verticalGradient(
                    listOf(Color(0xFF232734), Color(0xFF151822))
                ),
                radius = bodyR,
                center = center
            )
            drawCircle(
                color = Color.White.copy(alpha = if (dragging) 0.22f else 0.08f),
                radius = bodyR,
                center = center,
                style = Stroke(width = 0.8.dp.toPx())
            )

            // Indicator notch on the dial
            val angleDeg = 135.0 + norm.coerceIn(0f, 1f) * 270.0
            val rad = Math.toRadians(angleDeg)
            val rInner = bodyR * 0.54f
            val rOuter = bodyR * 0.78f
            val p1 = Offset(center.x + (cos(rad) * rInner).toFloat(), center.y + (sin(rad) * rInner).toFloat())
            val p2 = Offset(center.x + (cos(rad) * rOuter).toFloat(), center.y + (sin(rad) * rOuter).toFloat())
            drawLine(
                color = if (active) Color.White.copy(alpha = 0.92f) else Color.White.copy(alpha = 0.45f),
                start = p1,
                end = p2,
                strokeWidth = 2.6.dp.toPx(),
                cap = StrokeCap.Round
            )
        }

        Spacer(Modifier.height(5.dp))
        Text(
            title,
            color = Color.White.copy(alpha = if (active) 0.90f else 0.55f),
            fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1
        )
        Text(
            valueText,
            color = if (active) ringColor else Color.White.copy(alpha = 0.42f),
            fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1
        )
    }
}

@Composable
private fun GraphicFaderBank(
    cfg: EqConfig,
    accent: Color,
    activeBand: Int,
    onActiveBandChange: (Int) -> Unit
) {
    val bandsRef by rememberUpdatedState(cfg.bands)
    var lastTapBand by remember { mutableIntStateOf(-1) }
    var lastTapMs by remember { mutableLongStateOf(0L) }

    Column(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Color.White.copy(alpha = 0.035f))
            .border(0.6.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(14.dp))
            .padding(horizontal = 6.dp, vertical = 10.dp)
    ) {
        Canvas(
            modifier = Modifier.fillMaxWidth().height(192.dp)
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
                            onActiveBandChange(idx)
                            val norm = 1f - ((pos.y - padY) / trackH).coerceIn(0f, 1f)
                            val rawDb = norm * 24f - 12f
                            val snapped = if (abs(rawDb) < 0.45f) 0f else (rawDb * 2f).roundToInt() / 2f
                            if (abs(bandsRef[idx] - snapped) >= 0.25f) EqStore.setBand(idx, snapped)
                        }

                        if (isDoubleTap) {
                            onActiveBandChange(downBand)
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
                        onActiveBandChange(-1)
                    }
                }
        ) {
            val padY = 12.dp.toPx()
            val trackH = size.height - padY * 2f
            val midY = padY + trackH / 2f
            val slotW = size.width / 10f
            val trackW = 4.dp.toPx()
            val onAlpha = if (cfg.eqEnabled) 1f else 0.42f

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

                drawRoundRect(
                    Color.White.copy(alpha = if (isAct) 0.18f else 0.09f),
                    Offset(cx - trackW / 2f, padY),
                    Size(trackW, trackH),
                    CornerRadius(trackW / 2f)
                )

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

                val r = if (isAct) 8.5.dp.toPx() else 6.2.dp.toPx()
                if (isAct) drawCircle(accent.copy(alpha = 0.28f), r * 1.65f, Offset(cx, thumbY))
                drawCircle(
                    if (isAct || abs(db) > 0.1f) accent.copy(alpha = onAlpha) else Color.White.copy(alpha = 0.82f * onAlpha),
                    r, Offset(cx, thumbY)
                )
                drawCircle(Color(0xFF0E1119), r * 0.36f, Offset(cx, thumbY))
            }
        }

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
                        color = if (abs(db) >= 0.05f && cfg.eqEnabled) accent.copy(alpha = 0.9f) else Color.White.copy(alpha = 0.38f),
                        fontSize = 8.5.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center, maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
private fun ParametricEditorPanel(
    cfg: EqConfig,
    selectedBand: EqBand?,
    accent: Color,
    onSelectBand: (Long) -> Unit,
    onAddBand: () -> Unit
) {
    val en = LocalStrings.current.isEn
    val stripState = rememberLazyListState()

    LaunchedEffect(selectedBand?.id) {
        val idx = cfg.parametricBands.indexOfFirst { it.id == selectedBand?.id }
        if (idx >= 0) stripState.animateScrollToItem(idx)
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        LazyRow(
            state = stripState,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            itemsIndexed(cfg.parametricBands, key = { _, b -> b.id }) { idx, b ->
                val isSel = b.id == selectedBand?.id
                val col = bandColor(b)
                Column(
                    modifier = Modifier
                        .width(68.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (isSel) col.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.045f))
                        .border(
                            width = if (isSel) 1.2.dp else 0.6.dp,
                            color = if (isSel) col else Color.White.copy(alpha = 0.09f),
                            shape = RoundedCornerShape(12.dp)
                        )
                        .clickable { onSelectBand(b.id) }
                        .padding(horizontal = 6.dp, vertical = 7.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Box(Modifier.size(6.dp).clip(CircleShape).background(col))
                        Text(
                            "#${idx + 1} ${b.type.shortLabel}",
                            color = if (isSel) Color.White else Color.White.copy(alpha = 0.7f),
                            fontSize = 9.5.sp, fontWeight = FontWeight.Bold, maxLines = 1
                        )
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        fmtFreqShort(b.freqHz),
                        color = Color.White,
                        fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1
                    )
                    Text(
                        when (b.type) {
                            EqFilterType.LOW_PASS, EqFilterType.HIGH_PASS, EqFilterType.BAND_PASS -> "Q ${String.format(Locale.US, "%.1f", b.q)}"
                            else -> if (abs(b.gainDb) < 0.05f) "0.0 dB" else String.format(Locale.US, "%+.1f", b.gainDb)
                        },
                        color = if (isSel) col else Color.White.copy(alpha = 0.54f),
                        fontSize = 9.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1
                    )
                }
            }

            if (cfg.parametricBands.size < EqStore.MAX_PARAMETRIC_BANDS) {
                item(key = "add_band") {
                    Column(
                        modifier = Modifier
                            .width(64.dp)
                            .height(60.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(accent.copy(alpha = 0.12f))
                            .border(0.7.dp, accent.copy(alpha = 0.38f), RoundedCornerShape(12.dp))
                            .clickable { onAddBand() },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        IconPlus(accent, 18.dp)
                        Spacer(Modifier.height(2.dp))
                        Text(if (en) "Band" else "Полоса", color = accent, fontSize = 9.5.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        if (selectedBand != null) {
            val b = selectedBand
            val col = bandColor(b)
            val idx = cfg.parametricBands.indexOfFirst { it.id == b.id }.coerceAtLeast(0)
            val gainApplies = b.type == EqFilterType.PEAKING || b.type == EqFilterType.LOW_SHELF || b.type == EqFilterType.HIGH_SHELF

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color.White.copy(alpha = 0.04f))
                    .border(0.7.dp, col.copy(alpha = 0.42f), RoundedCornerShape(14.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp)
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(Modifier.size(10.dp).clip(CircleShape).background(col))
                        Text(
                            if (en) "Band #${idx + 1}" else "Полоса #${idx + 1}",
                            color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold
                        )
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color.White.copy(alpha = 0.09f))
                                .clickable(enabled = !b.locked) {
                                    val nextCh = when (b.channel) {
                                        EqChannel.STEREO -> EqChannel.LEFT
                                        EqChannel.LEFT -> EqChannel.RIGHT
                                        EqChannel.RIGHT -> EqChannel.STEREO
                                    }
                                    EqStore.updateParametricBand(b.id) { it.copy(channel = nextCh) }
                                }
                                .padding(horizontal = 9.dp, vertical = 4.dp)
                        ) {
                            Text(b.channel.label, color = col, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (b.locked) col.copy(alpha = 0.24f) else Color.White.copy(alpha = 0.07f))
                                .clickable { EqStore.toggleBandLock(b.id) }
                                .padding(horizontal = 8.dp, vertical = 5.dp)
                        ) {
                            Text(
                                if (b.locked) (if (en) "Locked" else "Замок") else (if (en) "Lock" else "Блок"),
                                color = if (b.locked) col else Color.White.copy(alpha = 0.72f),
                                fontSize = 10.5.sp, fontWeight = FontWeight.Bold
                            )
                        }

                        if (cfg.parametricBands.size > 1 && !b.locked) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Color(0xFFF87171).copy(alpha = 0.14f))
                                    .clickable { EqStore.removeParametricBands(setOf(b.id)) }
                                    .padding(horizontal = 8.dp, vertical = 5.dp)
                            ) {
                                Text(
                                    if (en) "Del" else "Удал.",
                                    color = Color(0xFFF87171), fontSize = 10.5.sp, fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.height(9.dp))

                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    EqFilterType.entries.forEach { ft ->
                        val sel = b.type == ft
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(9.dp))
                                .background(if (sel) col else Color.White.copy(alpha = 0.06f))
                                .clickable(enabled = !b.locked) {
                                    EqStore.updateParametricBand(b.id) { it.copy(type = ft) }
                                }
                                .padding(vertical = 5.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            FilterShapeIcon(
                                type = ft,
                                tint = if (sel) Color(0xFF0A0B0F) else Color.White.copy(alpha = 0.78f),
                                size = 16.dp
                            )
                            Text(
                                ft.shortLabel,
                                color = if (sel) Color(0xFF0A0B0F) else Color.White.copy(alpha = 0.65f),
                                fontSize = 9.sp, fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }

                Spacer(Modifier.height(8.dp))

                ParamSliderRow(
                    label = if (en) "Frequency" else "Частота",
                    valueText = fmtFreq(b.freqHz),
                    value = freqToNorm(b.freqHz),
                    range = 0f..1f,
                    color = col,
                    enabled = !b.locked
                ) { norm ->
                    val raw = normToFreq(norm)
                    val rounded = when {
                        raw < 100f -> raw.roundToInt().toFloat()
                        raw < 1000f -> (raw / 5f).roundToInt() * 5f
                        else -> (raw / 50f).roundToInt() * 50f
                    }
                    EqStore.updateParametricBand(b.id) { it.copy(freqHz = rounded) }
                }

                ParamSliderRow(
                    label = if (en) "Gain" else "Усиление",
                    valueText = if (gainApplies) fmtDb(b.gainDb) else "—",
                    value = if (gainApplies) b.gainDb else 0f,
                    range = -15f..15f,
                    color = col,
                    enabled = !b.locked && gainApplies
                ) { g ->
                    val snapped = if (abs(g) < 0.35f) 0f else (g * 2f).roundToInt() / 2f
                    EqStore.updateParametricBand(b.id) { it.copy(gainDb = snapped) }
                }

                ParamSliderRow(
                    label = "Q",
                    valueText = String.format(Locale.US, "%.2f", b.q),
                    value = qToNorm(b.q),
                    range = 0f..1f,
                    color = col,
                    enabled = !b.locked
                ) { norm ->
                    val rounded = (normToQ(norm) * 20f).roundToInt() / 20f
                    EqStore.updateParametricBand(b.id) { it.copy(q = rounded.coerceIn(0.1f, 12f)) }
                }
            }
        }
    }
}

@Composable
private fun ParamSliderRow(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    color: Color,
    enabled: Boolean,
    onChange: (Float) -> Unit
) {
    Column(Modifier.fillMaxWidth().padding(top = 2.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(label, color = Color.White.copy(alpha = if (enabled) 0.80f else 0.38f), fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
            Text(valueText, color = if (enabled) color else Color.White.copy(alpha = 0.35f), fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onChange,
            enabled = enabled,
            valueRange = range,
            colors = SliderDefaults.colors(
                thumbColor = color,
                activeTrackColor = color,
                inactiveTrackColor = Color.White.copy(alpha = 0.14f),
                disabledThumbColor = Color.White.copy(alpha = 0.25f),
                disabledActiveTrackColor = Color.White.copy(alpha = 0.18f)
            ),
            modifier = Modifier.fillMaxWidth().height(28.dp)
        )
    }
}

@Composable
private fun FilterShapeIcon(type: EqFilterType, tint: Color, size: Dp = 16.dp) {
    Canvas(Modifier.size(width = size * 1.35f, height = size)) {
        val w = this.size.width; val h = this.size.height
        val p = Path()
        when (type) {
            EqFilterType.PEAKING -> {
                p.moveTo(w * 0.08f, h * 0.72f)
                p.cubicTo(w * 0.32f, h * 0.72f, w * 0.36f, h * 0.20f, w * 0.50f, h * 0.20f)
                p.cubicTo(w * 0.64f, h * 0.20f, w * 0.68f, h * 0.72f, w * 0.92f, h * 0.72f)
            }
            EqFilterType.LOW_SHELF -> {
                p.moveTo(w * 0.08f, h * 0.28f)
                p.lineTo(w * 0.34f, h * 0.28f)
                p.cubicTo(w * 0.52f, h * 0.28f, w * 0.52f, h * 0.72f, w * 0.70f, h * 0.72f)
                p.lineTo(w * 0.92f, h * 0.72f)
            }
            EqFilterType.HIGH_SHELF -> {
                p.moveTo(w * 0.08f, h * 0.72f)
                p.lineTo(w * 0.30f, h * 0.72f)
                p.cubicTo(w * 0.48f, h * 0.72f, w * 0.48f, h * 0.28f, w * 0.66f, h * 0.28f)
                p.lineTo(w * 0.92f, h * 0.28f)
            }
            EqFilterType.LOW_PASS -> {
                p.moveTo(w * 0.08f, h * 0.30f)
                p.lineTo(w * 0.46f, h * 0.30f)
                p.cubicTo(w * 0.64f, h * 0.30f, w * 0.74f, h * 0.58f, w * 0.88f, h * 0.85f)
            }
            EqFilterType.HIGH_PASS -> {
                p.moveTo(w * 0.12f, h * 0.85f)
                p.cubicTo(w * 0.26f, h * 0.58f, w * 0.36f, h * 0.30f, w * 0.54f, h * 0.30f)
                p.lineTo(w * 0.92f, h * 0.30f)
            }
            EqFilterType.BAND_PASS -> {
                p.moveTo(w * 0.10f, h * 0.84f)
                p.cubicTo(w * 0.28f, h * 0.55f, w * 0.38f, h * 0.22f, w * 0.50f, h * 0.22f)
                p.cubicTo(w * 0.62f, h * 0.22f, w * 0.72f, h * 0.55f, w * 0.90f, h * 0.84f)
            }
        }
        drawPath(p, tint, style = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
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
            .padding(horizontal = 11.dp, vertical = 6.dp)
    ) {
        Text(label, color = tc, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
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
            .background(Color.White.copy(alpha = 0.045f))
            .border(0.5.dp, Color.White.copy(alpha = 0.09f), RoundedCornerShape(12.dp))
            .padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(title, color = Color.White.copy(alpha = 0.82f), fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
            Text(valueText, color = accent, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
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
