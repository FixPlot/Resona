package com.aidj.app

import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.*

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun EqualizerScreenContent(
    accent: Color,
    isPlaying: Boolean,
    onOpenExternalEq: () -> Unit,
    onImportPreset: () -> Unit = {},
    onOpenAudioSettings: () -> Unit = {}
) {
    val rc = LocalResonaColors.current
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    val view = LocalView.current
    val cfg by EqStore.config.collectAsState()
    val th by ThemeStore.config.collectAsState()
    val pagerState = rememberPagerState(initialPage = UiSessionState.eqPage, pageCount = { 2 })
    LaunchedEffect(pagerState.currentPage) { UiSessionState.eqPage = pagerState.currentPage }
    val tourReqPage by TourAnchors.requestedEqPage
    LaunchedEffect(tourReqPage) {
        if (tourReqPage in 0..1 && pagerState.currentPage != tourReqPage) {
            pagerState.animateScrollToPage(tourReqPage)
        }
    }
    val scope = rememberCoroutineScope()
    var editRequest by remember { mutableStateOf<NumericEditRequest?>(null) }

    val isForeground = LocalAppForeground.current
    val needSpectrumBus = isForeground && pagerState.currentPage == 0
    DisposableEffect(needSpectrumBus) {
        if (needSpectrumBus) AudioSpectrumBus.registerObserver()
        onDispose {
            if (needSpectrumBus) AudioSpectrumBus.unregisterObserver()
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(rc.surface.copy(alpha = if (rc.isLight) (if (th.bottomGradStrength > 0 && th.bottomGradForLists) 0.78f else 0.94f) else if (th.bottomGradStrength > 0 && th.bottomGradForLists) 0.48f else 0.78f))
            .statusBarsPadding()
    ) {
        val eqLand = isLandscapeLayout()
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp)
                .padding(top = if (eqLand) 4.dp else 10.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Row(
                modifier = Modifier
                    .tourTarget("eq_tabs")
                    .clip(RoundedCornerShape(50))
                    .background(rc.ink.copy(alpha = 0.06f))
                    .border(0.5.dp, rc.cardBorder, RoundedCornerShape(50))
                    .padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                PageMiniPill(
                    label = if (en) "Equalizer" else "Эквалайзер",
                    selected = pagerState.currentPage == 0,
                    activeDot = cfg.eqEnabled || cfg.toneEnabled,
                    accent = accent
                ) {
                    Haptics.tick(ctx, view)
                    scope.launch { pagerState.animateScrollToPage(0) }
                }

                PageMiniPill(
                    label = if (en) "Dynamics · DVC" else "Динамика · DVC",
                    selected = pagerState.currentPage == 1,
                    activeDot = cfg.compEnabled || cfg.dvcEnabled,
                    accent = accent
                ) {
                    Haptics.tick(ctx, view)
                    scope.launch { pagerState.animateScrollToPage(1) }
                }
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
                    isVisible = pagerState.currentPage == 0,
                    onOpenExternalEq = onOpenExternalEq,
                    onImportPreset = onImportPreset,
                    onRequestNumericEdit = { editRequest = it }
                )
            } else {
                CompressorOutputPage(
                    cfg = cfg,
                    accent = accent,
                    isPlaying = isPlaying,
                    isVisible = pagerState.currentPage == 1,
                    onOpenAudioSettings = onOpenAudioSettings,
                    onRequestNumericEdit = { editRequest = it }
                )
            }
        }
    }

    editRequest?.let { req ->
        NumericValueDialog(
            req = req,
            accent = accent,
            onDismiss = { editRequest = null }
        )
    }
}

@Composable
internal fun PageMiniPill(
    label: String,
    selected: Boolean,
    activeDot: Boolean,
    accent: Color,
    onClick: () -> Unit
) {
    val rc = LocalResonaColors.current
    val bg by animateColorAsState(if (selected) accent.copy(alpha = 0.22f) else Color.Transparent, tween(180), label = "pmp")
    val tc by animateColorAsState(if (selected) accent else rc.ink.copy(alpha = 0.62f), tween(180), label = "pmt")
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
    isVisible: Boolean,
    onOpenExternalEq: () -> Unit,
    onImportPreset: () -> Unit,
    onRequestNumericEdit: (NumericEditRequest) -> Unit
) {
    val rc = LocalResonaColors.current
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    val view = LocalView.current
    val customPresets by EqStore.customPresets.collectAsState()
    val activeRoute by EqStore.activeRoute.collectAsState()
    val activeDev by EqStore.activeDeviceName.collectAsState()
    val profilesOn by EqStore.deviceProfilesEnabled.collectAsState()
    val dvcHeadroom by AudioProfileManager.dvcHeadroomDb.collectAsState()

    var activeGraphicBand by remember { mutableIntStateOf(-1) }
    var selectedBandId by remember { mutableLongStateOf(UiSessionState.eqSelectedBandId.takeIf { it != -1L } ?: cfg.parametricBands.firstOrNull()?.id ?: -1L) }
    var showSaveDialog by remember { mutableStateOf(false) }
    var presetToDelete by remember { mutableStateOf<String?>(null) }
    var toneTuneIsBass by remember { mutableStateOf<Boolean?>(null) }

    val selectedBand = remember(cfg.parametricBands, selectedBandId) {
        cfg.parametricBands.firstOrNull { it.id == selectedBandId } ?: cfg.parametricBands.firstOrNull()
    }
    LaunchedEffect(selectedBand?.id) {
        selectedBand?.id?.let { if (selectedBandId != it) selectedBandId = it; UiSessionState.eqSelectedBandId = it }
    }

    val srForCurve = AudioSpectrumBus.sampleRate
    val responseCurve = remember(
        cfg.mode, cfg.eqFilterMode, cfg.eqEnabled, cfg.toneEnabled, cfg.bands, cfg.parametricBands, cfg.bassDb, cfg.trebleDb, cfg.bassFreqHz, cfg.bassQ, cfg.trebleFreqHz, cfg.trebleQ, cfg.preampDb, srForCurve
    ) {
        EqMath.computeResponseCurve(cfg, points = 72, sampleRate = srForCurve)
    }
    val parametricLobes = remember(cfg.mode, cfg.eqFilterMode, cfg.eqEnabled, cfg.parametricBands, srForCurve) {
        if (cfg.mode == EqMode.PARAMETRIC && cfg.eqEnabled) {
            cfg.parametricBands.map { b -> b to EqMath.computeBandCurve(b, points = 72, filterMode = cfg.eqFilterMode, sampleRate = srForCurve) }
        } else emptyList()
    }

    val strokePath = remember { Path() }
    val fillPath = remember { Path() }
    val lobeFillPath = remember { Path() }
    val lobeLinePath = remember { Path() }

    val displayBars = remember { FloatArray(AudioSpectrumBus.BARS) }
    val targetBars = remember { FloatArray(AudioSpectrumBus.BARS) }
    val specFrame = remember { mutableIntStateOf(0) }
    val playingState by rememberUpdatedState(isPlaying)

    val isForeground = LocalAppForeground.current
    val uiActive = isVisible && isForeground
    LaunchedEffect(isPlaying, uiActive) {
        if (!uiActive) return@LaunchedEffect
        var lastNanos = 0L
        while (isActive) {
            var keepRunning = false
            withFrameNanos { now ->
                val dt = if (lastNanos == 0L) 0.016f else ((now - lastNanos) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
                lastNanos = now
                var anyVisible = false

                if (playingState && AudioSpectrumBus.sampleAt(SystemClock.elapsedRealtime(), targetBars)) {
                    val attK = 1f - exp(-dt / 0.018f)
                    val relK = 1f - exp(-dt / 0.095f)
                    for (i in 0 until AudioSpectrumBus.BARS) {
                        val target = targetBars[i]
                        val cur = displayBars[i]
                        val k = if (target > cur) attK else relK
                        val next = cur + (target - cur) * k
                        displayBars[i] = if (next < 0.003f) 0f else next
                        if (displayBars[i] > 0f) anyVisible = true
                    }
                } else {
                    val decay = exp(-dt / 0.090f)
                    for (i in 0 until AudioSpectrumBus.BARS) {
                        val next = displayBars[i] * decay
                        displayBars[i] = if (next < 0.003f) 0f else next
                        if (displayBars[i] > 0f) anyVisible = true
                    }
                }
                if (playingState || anyVisible) {
                    specFrame.intValue = specFrame.intValue + 1
                    keepRunning = true
                }
            }
            if (!keepRunning) break
        }
    }

    val isLand = isLandscapeLayout()
    val headerSection: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    if (en) "Equalizer" else "Эквалайзер",
                    fontSize = 20.sp, fontWeight = FontWeight.Bold, color = rc.ink,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(end = 6.dp)
                )
                Row(
                    modifier = Modifier.tourTarget("eq_pills"),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    EqTogglePill(label = if (en) "Limit" else "Лимитер", checked = cfg.limiter, accent = accent) {
                        Haptics.tick(ctx, view); EqStore.update { it.copy(limiter = !it.limiter) }
                    }
                    EqTogglePill(label = if (en) "Tone" else "Тембр", checked = cfg.toneEnabled, accent = accent) {
                        Haptics.tick(ctx, view); EqStore.update { it.copy(toneEnabled = !it.toneEnabled) }
                    }
                    EqTogglePill(label = "Equ", checked = cfg.eqEnabled, accent = accent) {
                        Haptics.tick(ctx, view); EqStore.update { it.copy(eqEnabled = !it.eqEnabled) }
                    }
                }
            }
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    buildString {
                        append(if (cfg.mode == EqMode.PARAMETRIC) {
                            if (en) "Parametric (${cfg.parametricBands.size})" else "Параметрик (${cfg.parametricBands.size})"
                        } else {
                            if (en) "10-band + Tone" else "10 полос + Тембр"
                        })
                        if (profilesOn) append(" · " + routeLabel(activeRoute, activeDev, en))
                    },
                    fontSize = 11.5.sp, color = rc.ink.copy(alpha = 0.62f),
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(end = 8.dp)
                )
                LimiterStatusBadge(cfg.limiter, cfg.anyDspActive, isPlaying, uiActive, accent)
            }
        }

        if (!cfg.dvcEnabled && cfg.allowExternalEq && (cfg.eqEnabled || cfg.toneEnabled)) {
            Spacer(Modifier.height(8.dp))
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(11.dp))
                    .background(Color(0xFFF59E0B).copy(alpha = 0.13f))
                    .border(0.7.dp, Color(0xFFF59E0B).copy(alpha = 0.45f), RoundedCornerShape(11.dp))
                    .padding(horizontal = 11.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    if (en) "External EQ session active — disable internal EQ to avoid double-EQ"
                    else "Активен внешний EQ — отключи встроенный, чтобы не двоило",
                    color = if (rc.isLight) Color(0xFFB45309) else Color(0xFFFBBF24), fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f).padding(end = 8.dp)
                )
                Text(
                    if (en) "Bypass" else "Откл.",
                    color = Color(0xFF0A0B0F), fontSize = 10.5.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(Color(0xFFFBBF24))
                        .clickable { Haptics.snap(ctx, view); EqStore.update { it.copy(eqEnabled = false, toneEnabled = false) } }
                        .padding(horizontal = 9.dp, vertical = 4.dp)
                )
            }
        }

    }

    val presetsAndModeSection: @Composable () -> Unit = {
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(7.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            items(customPresets, key = { "c:" + it.name }) { cp ->
                val sel = cfg.activeCustomPreset == cp.name
                val bg by animateColorAsState(if (sel) accent else rc.ink.copy(alpha = 0.10f), tween(180), label = "cpbg")
                val tc by animateColorAsState(if (sel) onAccentColor(accent) else rc.ink.copy(alpha = 0.90f), tween(180), label = "cptc")
                Box(
                    modifier = Modifier.clip(RoundedCornerShape(50))
                        .background(bg)
                        .combinedClickable(
                            onClick = {
                                Haptics.tick(ctx, view)
                                EqStore.applyCustomPreset(cp)
                            },
                            onLongClick = {
                                Haptics.snap(ctx, view)
                                presetToDelete = cp.name
                            }
                        )
                        .padding(horizontal = 13.dp, vertical = 7.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) { IconStar(tc, filled = true, size = 12.dp); Text(cp.name, color = tc, fontSize = 11.5.sp, fontWeight = FontWeight.Bold) }
                }
            }
            items(EqPreset.entries, key = { it.name }) { preset ->
                val sel = cfg.activeCustomPreset == null && cfg.preset == preset
                val bg by animateColorAsState(if (sel) accent else rc.ink.copy(alpha = 0.08f), tween(180), label = "pbg")
                val tc by animateColorAsState(if (sel) onAccentColor(accent) else rc.ink.copy(alpha = 0.84f), tween(180), label = "ptc")
                Box(
                    modifier = Modifier.clip(RoundedCornerShape(50))
                        .background(bg)
                        .clickable {
                            Haptics.tick(ctx, view)
                            EqStore.applyPreset(preset)
                        }
                        .padding(horizontal = 13.dp, vertical = 7.dp)
                ) {
                    Text(preset.label(en), color = tc, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        SegmentedChoice(
            options = listOf(
                EqMode.GRAPHIC to (if (en) "Graphic 10-band" else "Графический (10)"),
                EqMode.PARAMETRIC to (if (en) "Parametric" else "Параметрический")
            ),
            selected = cfg.mode,
            accent = accent
        ) { m ->
            Haptics.tick(ctx, view)
            EqStore.update { it.copy(mode = m) }
        }

    }

    val curBands by rememberUpdatedState(cfg.parametricBands)
    val curMode by rememberUpdatedState(cfg.mode)
    val curveSection: @Composable (Dp) -> Unit = { boxH ->
        Box(
            modifier = Modifier.fillMaxWidth().height(boxH)
                .clip(RoundedCornerShape(14.dp))
                .background(rc.cardBg)
                .border(0.6.dp, rc.cardBorder, RoundedCornerShape(14.dp))
                .pointerInput(Unit) {
                    detectTapGestures { offset ->
                        if (curMode == EqMode.PARAMETRIC && curBands.isNotEmpty()) {
                            val padX = 8.dp.toPx()
                            val w = (size.width - padX * 2f).coerceAtLeast(1f)
                            val tapNorm = ((offset.x - padX) / w).coerceIn(0f, 1f)
                            val nearest = curBands.minByOrNull { b -> abs(freqToNorm(b.freqHz) - tapNorm) }
                            if (nearest != null) {
                                Haptics.tick(ctx, view)
                                selectedBandId = nearest.id
                            }
                        }
                    }
                }
        ) {
            val curveAlpha = if (cfg.eqEnabled || cfg.toneEnabled) 1f else 0.35f
            Canvas(Modifier.fillMaxSize().padding(horizontal = 8.dp, vertical = 8.dp)) {
                @Suppress("UNUSED_VARIABLE")
                val tick = specFrame.intValue
                val w = size.width; val h = size.height
                val midY = h / 2f
                val maxDb = 16f

                listOf(-6f, 0f, 6f).forEach { db ->
                    val y = midY - (db / maxDb) * (h / 2f)
                    drawLine(
                        color = rc.ink.copy(alpha = if (db == 0f) 0.14f else 0.05f),
                        start = Offset(0f, y), end = Offset(w, y),
                        strokeWidth = if (db == 0f) 1.dp.toPx() else 0.7.dp.toPx()
                    )
                }
                listOf(100f, 1000f, 10000f).forEach { f ->
                    val x = freqToNorm(f) * w
                    drawLine(
                        color = rc.ink.copy(alpha = 0.05f),
                        start = Offset(x, 0f), end = Offset(x, h),
                        strokeWidth = 0.7.dp.toPx()
                    )
                }

                val barCount = displayBars.size
                val slotW = w / barCount
                val barW = (slotW * 0.56f).coerceAtLeast(1.8.dp.toPx())
                val maxBarHalfH = h * 0.45f
                for (i in 0 until barCount) {
                    val v = displayBars[i]
                    if (v <= 0.006f) continue
                    val halfH = (v * maxBarHalfH).coerceAtLeast(barW * 0.55f)
                    val bx = i * slotW + (slotW - barW) / 2f
                    val alpha = (0.16f + v * 0.46f).coerceIn(0.14f, 0.62f)
                    drawRoundRect(
                        color = rc.ink.copy(alpha = alpha),
                        topLeft = Offset(bx, midY - halfH),
                        size = Size(barW, halfH * 2f),
                        cornerRadius = CornerRadius(barW / 2f, barW / 2f)
                    )
                }

                if (cfg.mode == EqMode.PARAMETRIC && parametricLobes.isNotEmpty()) {
                    for ((band, pts) in parametricLobes) {
                        val isSel = band.id == selectedBand?.id
                        val col = bandColor(band)
                        lobeFillPath.reset()
                        lobeLinePath.reset()
                        for (i in pts.indices) {
                            val x = (i.toFloat() / (pts.size - 1)) * w
                            val y = (midY - (pts[i].coerceIn(-maxDb, maxDb) / maxDb) * (h / 2f)).coerceIn(2f, h - 2f)
                            if (i == 0) {
                                lobeFillPath.moveTo(x, midY); lobeFillPath.lineTo(x, y)
                                lobeLinePath.moveTo(x, y)
                            } else {
                                lobeFillPath.lineTo(x, y); lobeLinePath.lineTo(x, y)
                            }
                        }
                        lobeFillPath.lineTo(w, midY); lobeFillPath.close()
                        drawPath(lobeFillPath, col.copy(alpha = (if (isSel) 0.28f else 0.14f) * curveAlpha))
                        drawPath(
                            lobeLinePath,
                            col.copy(alpha = (if (isSel) 0.85f else 0.38f) * curveAlpha),
                            style = Stroke(width = (if (isSel) 1.5f else 0.9f).dp.toPx())
                        )
                    }
                }

                strokePath.reset()
                fillPath.reset()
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
                            0f to accent.copy(alpha = 0.22f * curveAlpha),
                            1f to Color.Transparent
                        )
                    )
                }
                drawPath(
                    path = strokePath,
                    color = (if (cfg.mode == EqMode.PARAMETRIC) rc.ink else accent).copy(alpha = 0.96f * curveAlpha),
                    style = Stroke(width = 2.1.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                )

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
                        if (isSel) drawCircle(rc.ink, r * 0.42f, Offset(cx, cy))
                    }
                }
            }
        }

    }

    val faderSection: @Composable () -> Unit = {
        AnimatedContent(
            targetState = cfg.mode,
            transitionSpec = {
                fadeIn(tween(220, easing = FastOutSlowInEasing)) togetherWith
                    fadeOut(tween(140, easing = FastOutSlowInEasing))
            },
            modifier = Modifier.tourTarget("eq_bank"),
            label = "eqModeBody"
        ) { mode ->
            if (mode == EqMode.GRAPHIC) {
                GraphicFaderBank(
                    cfg = cfg,
                    accent = accent,
                    activeBand = activeGraphicBand,
                    faderHeight = if (isLand) 152.dp else 192.dp,
                    onActiveBandChange = { activeGraphicBand = it },
                    onRequestNumericEdit = onRequestNumericEdit
                )
            } else {
                ParametricEditorPanel(
                    cfg = cfg,
                    selectedBand = selectedBand,
                    accent = accent,
                    onSelectBand = { selectedBandId = it },
                    onAddBand = { EqStore.addParametricBand()?.let { selectedBandId = it.id } },
                    onRequestNumericEdit = onRequestNumericEdit
                )
            }
        }
    }

    val toneAndAutoSection: @Composable () -> Unit = {

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CompactToneSlider(
                title = if (en) "Preamp" else "Преамп",
                valueText = fmtDb(cfg.preampDb),
                value = cfg.preampDb.coerceIn(-15f, 12f),
                range = -15f..12f,
                snapTarget = 0f,
                accent = accent,
                modifier = Modifier.weight(1f),
                onValueClick = {
                    Haptics.tick(ctx, view)
                    onRequestNumericEdit(
                        NumericEditRequest(
                            title = if (en) "Preamp" else "Преамп",
                            unit = "dB",
                            initialText = fmtPlain(cfg.preampDb, 1),
                            min = -15f, max = 12f, defaultValue = 0f
                        ) { v -> EqStore.update { it.copy(eqEnabled = true, preampDb = v) } }
                    )
                }
            ) { v ->
                val snapped = if (abs(v) < 0.35f) 0f else (v * 2f).roundToInt() / 2f
                EqStore.update { it.copy(eqEnabled = true, preampDb = snapped) }
            }

            CompactToneSlider(
                title = if (en) "Stereo" else "Стерео",
                valueText = "${(cfg.stereoWidth * 100).roundToInt()}%",
                value = cfg.stereoWidth,
                range = 0f..1.5f,
                snapTarget = 1.0f,
                accent = accent,
                modifier = Modifier.weight(1f),
                onValueClick = {
                    Haptics.tick(ctx, view)
                    onRequestNumericEdit(
                        NumericEditRequest(
                            title = if (en) "Stereo Width" else "Ширина стерео",
                            unit = "%",
                            initialText = fmtPlain(cfg.stereoWidth * 100f, 0),
                            min = 0f, max = 150f, defaultValue = 100f
                        ) { pct -> EqStore.update { it.copy(eqEnabled = true, stereoWidth = (pct / 100f).coerceIn(0f, 1.5f)) } }
                    )
                }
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
                extraChipText = "${cfg.bassFreqHz.roundToInt()}Hz",
                onExtraChipClick = { Haptics.tick(ctx, view); toneTuneIsBass = true },
                value = cfg.bassDb,
                range = -10f..10f,
                snapTarget = 0f,
                accent = accent,
                modifier = Modifier.weight(1f),
                onValueClick = {
                    Haptics.tick(ctx, view)
                    onRequestNumericEdit(
                        NumericEditRequest(
                            title = if (en) "Bass Tone" else "Тембр: Бас",
                            unit = "dB",
                            initialText = fmtPlain(cfg.bassDb, 1),
                            min = -10f, max = 10f, defaultValue = 0f
                        ) { v -> EqStore.update { it.copy(toneEnabled = true, preset = EqPreset.CUSTOM, activeCustomPreset = null, bassDb = v) } }
                    )
                }
            ) { v ->
                val snapped = if (abs(v) < 0.35f) 0f else (v * 2f).roundToInt() / 2f
                EqStore.update { it.copy(toneEnabled = true, preset = EqPreset.CUSTOM, activeCustomPreset = null, bassDb = snapped) }
            }

            CompactToneSlider(
                title = if (en) "Treble" else "Верха",
                valueText = fmtDb(cfg.trebleDb),
                extraChipText = fmtFreqShort(cfg.trebleFreqHz),
                onExtraChipClick = { Haptics.tick(ctx, view); toneTuneIsBass = false },
                value = cfg.trebleDb,
                range = -10f..10f,
                snapTarget = 0f,
                accent = accent,
                modifier = Modifier.weight(1f),
                onValueClick = {
                    Haptics.tick(ctx, view)
                    onRequestNumericEdit(
                        NumericEditRequest(
                            title = if (en) "Treble Tone" else "Тембр: Верха",
                            unit = "dB",
                            initialText = fmtPlain(cfg.trebleDb, 1),
                            min = -10f, max = 10f, defaultValue = 0f
                        ) { v -> EqStore.update { it.copy(toneEnabled = true, preset = EqPreset.CUSTOM, activeCustomPreset = null, trebleDb = v) } }
                    )
                }
            ) { v ->
                val snapped = if (abs(v) < 0.35f) 0f else (v * 2f).roundToInt() / 2f
                EqStore.update { it.copy(toneEnabled = true, preset = EqPreset.CUSTOM, activeCustomPreset = null, trebleDb = snapped) }
            }
        }

        Spacer(Modifier.height(8.dp))

        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                .background(rc.cardBg)
                .border(0.5.dp, rc.cardBorder, RoundedCornerShape(12.dp))
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            val cut = remember(cfg, srForCurve, dvcHeadroom) { EqMath.computeAutoPreampCutDb(cfg, srForCurve, dvcHeadroom) }
            val dvcTag = if (cfg.dvcEnabled && dvcHeadroom > 0.1f) String.format(Locale.US, "DVC +%.1f dB · ", dvcHeadroom) else ""
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(if (en) "Auto-Preamp (Headroom)" else "Авто-преамп (запас)", color = rc.ink, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    when {
                        cfg.autoPreampMode != AutoPreampMode.OFF && cut > 0.05f ->
                            dvcTag + String.format(Locale.US, "-%.1f dB", cut)
                        cfg.autoPreampMode == AutoPreampMode.OFF ->
                            dvcTag + (if (en) "Max Loudness" else "Макс. громкость")
                        else -> dvcTag + "0.0 dB"
                    },
                    color = if (cut > 0.05f || dvcHeadroom > 0.1f) accent else rc.ink.copy(alpha = 0.55f),
                    fontSize = 11.sp, fontWeight = FontWeight.Bold
                )
            }
            SegmentedChoice(
                options = listOf(
                    AutoPreampMode.OFF to (if (en) "Off (Loud)" else "Выкл"),
                    AutoPreampMode.HALF to (if (en) "50% Balance" else "50% Баланс"),
                    AutoPreampMode.FULL to (if (en) "100% Pure" else "100% Чистый")
                ),
                selected = cfg.autoPreampMode,
                accent = accent
            ) { m -> Haptics.tick(ctx, view); EqStore.update { it.copy(autoPreampMode = m) } }
        }

    }

    val footerActions: @Composable () -> Unit = {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            TextButton(
                onClick = { Haptics.tick(ctx, view); showSaveDialog = true },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
            ) { Text(if (en) "+ Save" else "+ Сохранить", color = accent, fontSize = 12.sp, fontWeight = FontWeight.Bold) }

            Row {
                TextButton(
                    onClick = { Haptics.snap(ctx, view); EqStore.reset() },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                ) { Text(if (en) "Reset" else "Сброс", color = rc.ink.copy(alpha = 0.72f), fontSize = 12.sp) }

                TextButton(
                    onClick = { Haptics.tick(ctx, view); onImportPreset() },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                ) { Text(if (en) "Import" else "Импорт", color = accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }

                TextButton(
                    onClick = { Haptics.tick(ctx, view); onOpenExternalEq() },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                ) { Text(if (en) "Ext EQ" else "Внешн.", color = rc.ink.copy(alpha = 0.60f), fontSize = 12.sp) }
            }
        }
    }

    if (isLand) {
        Row(
            Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(
                Modifier.weight(0.45f).fillMaxHeight().verticalScroll(rememberSessionScrollState("eq_p0_l")),
                verticalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                headerSection()
                curveSection(118.dp)
                presetsAndModeSection()
                footerActions()
            }
            Column(
                Modifier.weight(0.55f).fillMaxHeight().verticalScroll(rememberSessionScrollState("eq_p0_r")),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                faderSection()
                toneAndAutoSection()
                Spacer(Modifier.height(4.dp))
            }
        }
    } else {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberSessionScrollState("eq_p0"))
                .padding(horizontal = 18.dp, vertical = 10.dp)
        ) {
            headerSection()
            Spacer(Modifier.height(12.dp))
            presetsAndModeSection()
            Spacer(Modifier.height(10.dp))
            curveSection(104.dp)
            Spacer(Modifier.height(12.dp))
            faderSection()
            Spacer(Modifier.height(12.dp))
            toneAndAutoSection()
            Spacer(Modifier.height(10.dp))
            footerActions()
            Spacer(Modifier.height(LocalMiniPlayerBottomInset.current))
        }
    }

    if (showSaveDialog) {
        var nameInput by remember { mutableStateOf(cfg.activeCustomPreset ?: "") }
        AlertDialog(
            onDismissRequest = { showSaveDialog = false },
            containerColor = rc.dialogBg,
            titleContentColor = rc.ink,
            textContentColor = rc.ink,
            title = { Text(if (en) "Save EQ Preset" else "Сохранить пресет EQ", fontSize = 17.sp, fontWeight = FontWeight.Bold) },
            text = {
                OutlinedTextField(
                    value = nameInput,
                    onValueChange = { nameInput = it },
                    placeholder = { Text(if (en) "Preset name..." else "Название пресета...", color = rc.ink.copy(alpha = 0.4f)) },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = accent, unfocusedBorderColor = rc.ink.copy(alpha = 0.22f),
                        focusedTextColor = rc.ink, unfocusedTextColor = rc.ink, cursorColor = accent
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (nameInput.isNotBlank()) {
                            Haptics.snap(ctx, view)
                            EqStore.saveCustomPreset(nameInput)
                            showSaveDialog = false
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = accent)
                ) { Text(if (en) "Save" else "Сохранить", color = onAccentColor(accent), fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { showSaveDialog = false }) {
                    Text(if (en) "Cancel" else "Отмена", color = rc.ink.copy(alpha = 0.7f))
                }
            }
        )
    }

    toneTuneIsBass?.let { isBass -> ToneShelfTuningDialog(isBass, cfg, accent) { toneTuneIsBass = null } }

    presetToDelete?.let { name ->
        AlertDialog(
            onDismissRequest = { presetToDelete = null },
            containerColor = rc.dialogBg,
            titleContentColor = rc.ink,
            textContentColor = rc.ink.copy(alpha = 0.8f),
            title = { Text(if (en) "Delete preset?" else "Удалить пресет?", fontSize = 17.sp, fontWeight = FontWeight.Bold) },
            text = { Text("«$name»") },
            confirmButton = {
                TextButton(onClick = { Haptics.snap(ctx, view); EqStore.deleteCustomPreset(name); presetToDelete = null }) {
                    Text(if (en) "Delete" else "Удалить", color = rc.danger, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { presetToDelete = null }) {
                    Text(if (en) "Cancel" else "Отмена", color = rc.ink.copy(alpha = 0.7f))
                }
            }
        )
    }
}
