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

private data class NumericEditRequest(
    val title: String,
    val unit: String,
    val initialText: String,
    val min: Float,
    val max: Float,
    val defaultValue: Float,
    val onApply: (Float) -> Unit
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
    if (ms < 100f) String.format(Locale.US, "%.1f ms", ms) else "${ms.roundToInt()} ms"

private fun routeLabel(route: AudioOutputRoute, devName: String, en: Boolean): String = when (route) {
    AudioOutputRoute.BLUETOOTH -> if (devName.isNotBlank()) "BT · $devName" else "Bluetooth"
    AudioOutputRoute.WIRED -> if (devName.isNotBlank()) (if (en) "Wired · $devName" else "Провод · $devName") else (if (en) "Wired / USB" else "Проводные / USB")
    AudioOutputRoute.SPEAKER -> if (en) "Speaker" else "Динамик"
}

private fun fmtPlain(v: Float, decimals: Int = 1): String =
    if (decimals == 0) v.roundToInt().toString()
    else String.format(Locale.US, "%.${decimals}f", v)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun EqualizerScreenContent(
    accent: Color,
    isPlaying: Boolean,
    onOpenExternalEq: () -> Unit,
    onImportPreset: () -> Unit = {},
    onOpenAudioSettings: () -> Unit = {}
) {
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
            .background(Color(0xFF0A0D14).copy(alpha = if (th.bottomGradStrength > 0 && th.bottomGradForLists) 0.48f else 0.78f))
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
private fun NumericValueDialog(
    req: NumericEditRequest,
    accent: Color,
    onDismiss: () -> Unit
) {
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    val view = LocalView.current
    var text by remember(req) { mutableStateOf(req.initialText) }
    val focusReq = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(80); runCatching { focusReq.requestFocus() } }

    fun submit() {
        val parsed = text.trim().replace(',', '.').toFloatOrNull()
        if (parsed != null) {
            req.onApply(parsed.coerceIn(req.min, req.max))
            Haptics.snap(ctx, view)
            onDismiss()
        }
    }

    val rangeHint = "${fmtPlain(req.min, if (req.min % 1f == 0f) 0 else 1)} .. ${fmtPlain(req.max, if (req.max % 1f == 0f) 0 else 1)} ${req.unit}".trim()

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF141824),
        titleContentColor = Color.White,
        textContentColor = Color.White,
        title = {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text(req.title, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                Text(rangeHint, color = Color.White.copy(alpha = 0.45f), fontSize = 11.sp)
            }
        },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { s ->
                    if (s.length <= 10 && s.all { it.isDigit() || it == '.' || it == ',' || it == '-' || it == '+' }) {
                        text = s
                    }
                },
                singleLine = true,
                suffix = if (req.unit.isNotEmpty()) {
                    { Text(req.unit, color = accent, fontSize = 12.sp, fontWeight = FontWeight.Bold) }
                } else null,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submit() }),
                shape = RoundedCornerShape(12.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = accent, unfocusedBorderColor = Color.White.copy(alpha = 0.22f),
                    focusedTextColor = Color.White, unfocusedTextColor = Color.White, cursorColor = accent
                ),
                modifier = Modifier.fillMaxWidth().focusRequester(focusReq)
            )
        },
        confirmButton = {
            Button(
                onClick = { submit() },
                colors = ButtonDefaults.buttonColors(containerColor = accent)
            ) { Text("OK", color = Color(0xFF0A0B0F), fontWeight = FontWeight.Bold) }
        },
        dismissButton = {
            Row {
                TextButton(onClick = {
                    req.onApply(req.defaultValue)
                    Haptics.snap(ctx, view)
                    onDismiss()
                }) { Text(if (en) "Reset" else "Сброс", color = accent, fontWeight = FontWeight.SemiBold) }
                TextButton(onClick = onDismiss) {
                    Text(if (en) "Cancel" else "Отмена", color = Color.White.copy(alpha = 0.65f))
                }
            }
        }
    )
}

@Composable
private fun ValueBadgeChip(
    text: String,
    color: Color,
    enabled: Boolean,
    editable: Boolean
) {
    if (editable && enabled) {
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(7.dp))
                .background(color.copy(alpha = 0.14f))
                .border(0.6.dp, color.copy(alpha = 0.34f), RoundedCornerShape(7.dp))
                .padding(horizontal = 7.dp, vertical = 2.dp)
        ) {
            Text(text, color = color, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        }
    } else {
        Text(
            text,
            color = if (enabled) color else Color.White.copy(alpha = 0.35f),
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold
        )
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
    isVisible: Boolean,
    onOpenExternalEq: () -> Unit,
    onImportPreset: () -> Unit,
    onRequestNumericEdit: (NumericEditRequest) -> Unit
) {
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
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(Modifier.weight(1f).padding(end = 6.dp)) {
                Text(
                    if (en) "Equalizer" else "Эквалайзер",
                    fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(
                        buildString {
                            append(if (cfg.mode == EqMode.PARAMETRIC) {
                                if (en) "Parametric (${cfg.parametricBands.size})" else "Параметрик (${cfg.parametricBands.size})"
                            } else {
                                if (en) "10-band + Tone" else "10 полос + Тембр"
                            })
                            if (profilesOn) append(" · " + routeLabel(activeRoute, activeDev, en))
                        },
                        fontSize = 11.sp, color = Color.White.copy(alpha = 0.55f),
                        maxLines = 1, modifier = Modifier.weight(1f, fill = false)
                    )
                    LimiterStatusBadge(cfg.limiter, cfg.anyDspActive, isPlaying, uiActive, accent)
                }
            }
            Row(
                modifier = Modifier.tourTarget("eq_pills"),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                EqTogglePill(
                    label = if (en) "Limit" else "Лимитер",
                    checked = cfg.limiter,
                    accent = accent
                ) {
                    Haptics.tick(ctx, view)
                    EqStore.update { it.copy(limiter = !it.limiter) }
                }

                EqTogglePill(
                    label = if (en) "Tone" else "Тембр",
                    checked = cfg.toneEnabled,
                    accent = accent
                ) {
                    Haptics.tick(ctx, view)
                    EqStore.update { it.copy(toneEnabled = !it.toneEnabled) }
                }

                EqTogglePill(
                    label = "Equ",
                    checked = cfg.eqEnabled,
                    accent = accent
                ) {
                    Haptics.tick(ctx, view)
                    EqStore.update { it.copy(eqEnabled = !it.eqEnabled) }
                }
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
                    color = Color(0xFFFBBF24), fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold,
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
                val bg by animateColorAsState(if (sel) accent else Color.White.copy(alpha = 0.10f), tween(180), label = "cpbg")
                val tc by animateColorAsState(if (sel) Color(0xFF0A0B0F) else Color.White.copy(alpha = 0.90f), tween(180), label = "cptc")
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
            items(EqPreset.entries) { preset ->
                val sel = cfg.activeCustomPreset == null && cfg.preset == preset
                val bg by animateColorAsState(if (sel) accent else Color.White.copy(alpha = 0.08f), tween(180), label = "pbg")
                val tc by animateColorAsState(if (sel) Color(0xFF0A0B0F) else Color.White.copy(alpha = 0.84f), tween(180), label = "ptc")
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
                .background(Color.White.copy(alpha = 0.04f))
                .border(0.6.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(14.dp))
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
                        color = Color.White.copy(alpha = alpha),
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
                    color = (if (cfg.mode == EqMode.PARAMETRIC) Color.White else accent).copy(alpha = 0.96f * curveAlpha),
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
                        if (isSel) drawCircle(Color.White, r * 0.42f, Offset(cx, cy))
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
                .background(Color.White.copy(alpha = 0.04f))
                .border(0.5.dp, Color.White.copy(alpha = 0.09f), RoundedCornerShape(12.dp))
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            val cut = remember(cfg, srForCurve, dvcHeadroom) { EqMath.computeAutoPreampCutDb(cfg, srForCurve, dvcHeadroom) }
            val dvcTag = if (cfg.dvcEnabled && dvcHeadroom > 0.1f) String.format(Locale.US, "DVC +%.1f dB · ", dvcHeadroom) else ""
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(if (en) "Auto-Preamp (Headroom)" else "Авто-преамп (запас)", color = Color.White, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    when {
                        cfg.autoPreampMode != AutoPreampMode.OFF && cut > 0.05f ->
                            dvcTag + String.format(Locale.US, "-%.1f dB", cut)
                        cfg.autoPreampMode == AutoPreampMode.OFF ->
                            dvcTag + (if (en) "Max Loudness" else "Макс. громкость")
                        else -> dvcTag + "0.0 dB"
                    },
                    color = if (cut > 0.05f || dvcHeadroom > 0.1f) accent else Color.White.copy(alpha = 0.55f),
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
                ) { Text(if (en) "Reset" else "Сброс", color = Color.White.copy(alpha = 0.72f), fontSize = 12.sp) }

                TextButton(
                    onClick = { Haptics.tick(ctx, view); onImportPreset() },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                ) { Text(if (en) "Import" else "Импорт", color = accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }

                TextButton(
                    onClick = { Haptics.tick(ctx, view); onOpenExternalEq() },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                ) { Text(if (en) "Ext EQ" else "Внешн.", color = Color.White.copy(alpha = 0.60f), fontSize = 12.sp) }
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
                            Haptics.snap(ctx, view)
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

    toneTuneIsBass?.let { isBass -> ToneShelfTuningDialog(isBass, cfg, accent) { toneTuneIsBass = null } }

    presetToDelete?.let { name ->
        AlertDialog(
            onDismissRequest = { presetToDelete = null },
            containerColor = Color(0xFF141824),
            titleContentColor = Color.White,
            textContentColor = Color.White.copy(alpha = 0.8f),
            title = { Text(if (en) "Delete preset?" else "Удалить пресет?", fontSize = 17.sp, fontWeight = FontWeight.Bold) },
            text = { Text("«$name»") },
            confirmButton = {
                TextButton(onClick = { Haptics.snap(ctx, view); EqStore.deleteCustomPreset(name); presetToDelete = null }) {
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
    isPlaying: Boolean,
    isVisible: Boolean,
    onOpenAudioSettings: () -> Unit,
    onRequestNumericEdit: (NumericEditRequest) -> Unit
) {
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    val view = LocalView.current
    val am = remember(ctx) { ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    val maxVol = remember(am) { am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1) }
    var volNorm by remember {
        mutableFloatStateOf(am.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / maxVol)
    }
    var grDb by remember { mutableFloatStateOf(0f) }

    val isForeground = LocalAppForeground.current
    val uiActive = isVisible && isForeground
    val telBuf = remember { FloatArray(4) }

    LaunchedEffect(isPlaying, cfg.compEnabled, uiActive) {
        if (!uiActive) return@LaunchedEffect
        while (isActive) {
            val sysStep = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            if (sysStep != (volNorm * maxVol).roundToInt()) volNorm = sysStep.toFloat() / maxVol
            val targetGr = if (isPlaying && cfg.compEnabled && NativeAudioEngine.loaded) {
                NativeAudioEngine.getTelemetry(telBuf)
                telBuf[0]
            } else 0f
            grDb = if (targetGr > grDb) grDb + (targetGr - grDb) * 0.55f else grDb * 0.82f
            if (grDb < 0.05f) grDb = 0f
            delay(if (isPlaying && cfg.compEnabled) 50L else 250L)
        }
    }

    val isLand = isLandscapeLayout()
    val dynHeader: @Composable () -> Unit = {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                Text(
                    if (en) "Dynamics & Output" else "Динамика и выход",
                    fontSize = if (isLand) 18.sp else 20.sp, fontWeight = FontWeight.Bold, color = Color.White
                )
                Text(
                    buildString {
                        append("C++ 64-bit Engine")
                        if (cfg.dvcEnabled) append(" · DVC")
                        if (cfg.ditherEnabled) append(" · TPDF")
                    },
                    fontSize = 11.sp,
                    color = if (cfg.compEnabled || cfg.dvcEnabled) accent else Color.White.copy(alpha = 0.55f)
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
                EqTogglePill(
                    label = "DVC",
                    checked = cfg.dvcEnabled,
                    accent = accent
                ) {
                    Haptics.snap(ctx, view)
                    EqStore.update { it.copy(dvcEnabled = !it.dvcEnabled) }
                    DjEngine.recreateDecksForAudioConfig()
                }
                EqTogglePill(
                    label = if (en) "Comp" else "Комп",
                    checked = cfg.compEnabled,
                    accent = accent
                ) {
                    Haptics.tick(ctx, view)
                    EqStore.update { it.copy(compEnabled = !it.compEnabled) }
                }
            }
        }
    }

    val compCard: @Composable () -> Unit = {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(Color.White.copy(alpha = 0.04f))
                .border(
                    if (cfg.compEnabled) 0.7.dp else 0.6.dp,
                    if (cfg.compEnabled) accent.copy(alpha = 0.42f) else Color.White.copy(alpha = 0.09f),
                    RoundedCornerShape(14.dp)
                )
                .padding(horizontal = 12.dp, vertical = 11.dp)
        ) {
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable {
                    Haptics.tick(ctx, view)
                    EqStore.update { it.copy(compEnabled = !it.compEnabled) }
                },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(
                        Modifier.size(9.dp).clip(CircleShape)
                            .background(if (cfg.compEnabled) accent else Color.White.copy(alpha = 0.28f))
                    )
                    Text(
                        if (en) "Soft-Knee Compressor" else "Компрессор",
                        color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold
                    )
                }
                Text(
                    if (!cfg.compEnabled) (if (en) "OFF" else "ВЫКЛ")
                    else if (grDb > 0.1f) String.format(Locale.US, "GR -%.1f dB", grDb)
                    else "GR 0.0 dB",
                    color = if (cfg.compEnabled && grDb > 0.2f) Color(0xFFF59E0B) else if (cfg.compEnabled) accent else Color.White.copy(alpha = 0.38f),
                    fontSize = 11.sp, fontWeight = FontWeight.Bold
                )
            }

            Spacer(Modifier.height(7.dp))

            Box(
                Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(50))
                    .background(Color.White.copy(alpha = 0.08f))
            ) {
                val frac = if (cfg.compEnabled) (grDb / 18f).coerceIn(0f, 1f) else 0f
                if (frac > 0.005f) {
                    Box(
                        Modifier.fillMaxHeight().fillMaxWidth(frac)
                            .clip(RoundedCornerShape(50))
                            .background(Brush.horizontalGradient(listOf(accent, Color(0xFFF59E0B))))
                    )
                }
            }

            Spacer(Modifier.height(9.dp))

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                CompQuickChip(if (en) "Soft" else "Мягкий", accent, Modifier.weight(1f)) {
                    Haptics.tick(ctx, view)
                    EqStore.update {
                        it.copy(compEnabled = true, compThresholdDb = -14f, compRatio = 1.8f, compGainDb = 2.5f, compAttackMs = 28f, compReleaseMs = 110f, compFreqHz = 24000f)
                    }
                }
                CompQuickChip(if (en) "Punch" else "Панч", accent, Modifier.weight(1f)) {
                    Haptics.tick(ctx, view)
                    EqStore.update {
                        it.copy(compEnabled = true, compThresholdDb = -16f, compRatio = 2.6f, compGainDb = 4.5f, compAttackMs = 18f, compReleaseMs = 65f, compFreqHz = 24000f)
                    }
                }
                CompQuickChip(if (en) "Glue" else "Плотный", accent, Modifier.weight(1f)) {
                    Haptics.tick(ctx, view)
                    EqStore.update {
                        it.copy(compEnabled = true, compThresholdDb = -20f, compRatio = 3.5f, compGainDb = 6.5f, compAttackMs = 10f, compReleaseMs = 90f, compFreqHz = 24000f)
                    }
                }
                CompQuickChip(if (en) "Reset" else "Сброс", Color.White.copy(alpha = 0.72f), Modifier.weight(0.9f)) {
                    Haptics.snap(ctx, view)
                    EqStore.resetCompressorAndOutput()
                }
            }

            if (!cfg.compEnabled) {
                Spacer(Modifier.height(7.dp))
                Text(
                    if (en) "Tap Comp or a preset above to enable studio soft-knee dynamics."
                    else "Нажми «Комп» или любой пресет выше, чтобы включить динамику.",
                    color = Color.White.copy(alpha = 0.50f),
                    fontSize = 11.sp,
                    lineHeight = 15.sp
                )
            }

            AnimatedVisibility(
                visible = cfg.compEnabled,
                enter = expandVertically(tween(240, easing = FastOutSlowInEasing)) + fadeIn(tween(200)),
                exit = shrinkVertically(tween(200, easing = FastOutSlowInEasing)) + fadeOut(tween(140))
            ) {
            Column(Modifier.fillMaxWidth()) {
            Spacer(Modifier.height(8.dp))

            ParamSliderRow(
                label = if (en) "Threshold" else "Порог",
                valueText = String.format(Locale.US, "%.1f dB", cfg.compThresholdDb),
                value = cfg.compThresholdDb,
                range = -40f..0f,
                color = accent,
                enabled = true,
                onValueClick = {
                    Haptics.tick(ctx, view)
                    onRequestNumericEdit(
                        NumericEditRequest(
                            title = if (en) "Threshold" else "Порог",
                            unit = "dB",
                            initialText = fmtPlain(cfg.compThresholdDb, 1),
                            min = -40f, max = 0f, defaultValue = -15f
                        ) { v -> EqStore.update { it.copy(compEnabled = true, compThresholdDb = v) } }
                    )
                }
            ) { v ->
                val snapped = (v * 2f).roundToInt() / 2f
                EqStore.update { it.copy(compEnabled = true, compThresholdDb = snapped.coerceIn(-40f, 0f)) }
            }

            ParamSliderRow(
                label = if (en) "Ratio" else "Сжатие (Ratio)",
                valueText = String.format(Locale.US, "%.1f : 1", cfg.compRatio),
                value = logToNorm(cfg.compRatio, 1.0f, 20f),
                range = 0f..1f,
                color = accent,
                enabled = true,
                onValueClick = {
                    Haptics.tick(ctx, view)
                    onRequestNumericEdit(
                        NumericEditRequest(
                            title = if (en) "Ratio" else "Сжатие (Ratio)",
                            unit = ": 1",
                            initialText = fmtPlain(cfg.compRatio, 1),
                            min = 1f, max = 20f, defaultValue = 2.0f
                        ) { v -> EqStore.update { it.copy(compEnabled = true, compRatio = v) } }
                    )
                }
            ) { n ->
                val v = (normToLog(n, 1.0f, 20f) * 10f).roundToInt() / 10f
                EqStore.update { it.copy(compEnabled = true, compRatio = v.coerceIn(1f, 20f)) }
            }

            ParamSliderRow(
                label = if (en) "Makeup Gain" else "Усиление (Gain)",
                valueText = String.format(Locale.US, "+%.1f dB", cfg.compGainDb),
                value = cfg.compGainDb,
                range = 0f..24f,
                color = accent,
                enabled = true,
                onValueClick = {
                    Haptics.tick(ctx, view)
                    onRequestNumericEdit(
                        NumericEditRequest(
                            title = if (en) "Makeup Gain" else "Усиление (Gain)",
                            unit = "dB",
                            initialText = fmtPlain(cfg.compGainDb, 1),
                            min = 0f, max = 24f, defaultValue = 0f
                        ) { v -> EqStore.update { it.copy(compEnabled = true, compGainDb = v) } }
                    )
                }
            ) { v ->
                val snapped = (v * 2f).roundToInt() / 2f
                EqStore.update { it.copy(compEnabled = true, compGainDb = snapped.coerceIn(0f, 24f)) }
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CompactParamSlider(
                    label = if (en) "Attack" else "Атака",
                    valueText = fmtMs(cfg.compAttackMs),
                    value = logToNorm(cfg.compAttackMs, 0.5f, 200f),
                    color = accent,
                    modifier = Modifier.weight(1f),
                    onValueClick = {
                        Haptics.tick(ctx, view)
                        onRequestNumericEdit(
                            NumericEditRequest(
                                title = if (en) "Attack" else "Атака",
                                unit = "ms",
                                initialText = fmtPlain(cfg.compAttackMs, 1),
                                min = 0.5f, max = 200f, defaultValue = 25f
                            ) { v -> EqStore.update { it.copy(compEnabled = true, compAttackMs = v) } }
                        )
                    }
                ) { n ->
                    val v = (normToLog(n, 0.5f, 200f) * 10f).roundToInt() / 10f
                    EqStore.update { it.copy(compEnabled = true, compAttackMs = v) }
                }
                CompactParamSlider(
                    label = if (en) "Release" else "Релиз",
                    valueText = fmtMs(cfg.compReleaseMs),
                    value = logToNorm(cfg.compReleaseMs, 5f, 1000f),
                    color = accent,
                    modifier = Modifier.weight(1f),
                    onValueClick = {
                        Haptics.tick(ctx, view)
                        onRequestNumericEdit(
                            NumericEditRequest(
                                title = if (en) "Release" else "Релиз",
                                unit = "ms",
                                initialText = fmtPlain(cfg.compReleaseMs, 1),
                                min = 5f, max = 1000f, defaultValue = 60f
                            ) { v -> EqStore.update { it.copy(compEnabled = true, compReleaseMs = v) } }
                        )
                    }
                ) { n ->
                    val v = (normToLog(n, 5f, 1000f) * 10f).roundToInt() / 10f
                    EqStore.update { it.copy(compEnabled = true, compReleaseMs = v) }
                }
            }

            ParamSliderRow(
                label = if (en) "Detector Freq" else "Частота детектора",
                valueText = if (cfg.compFreqHz >= 23000f) (if (en) "Full (24 kHz)" else "Весь (24 кГц)") else fmtFreq(cfg.compFreqHz),
                value = logToNorm(cfg.compFreqHz, 20f, 24000f),
                range = 0f..1f,
                color = accent,
                enabled = true,
                onValueClick = {
                    Haptics.tick(ctx, view)
                    onRequestNumericEdit(
                        NumericEditRequest(
                            title = if (en) "Detector Freq" else "Частота детектора",
                            unit = "Hz",
                            initialText = fmtPlain(cfg.compFreqHz, 0),
                            min = 20f, max = 24000f, defaultValue = 24000f
                        ) { v -> EqStore.update { it.copy(compEnabled = true, compFreqHz = v) } }
                    )
                }
            ) { n ->
                val raw = normToLog(n, 20f, 24000f)
                val v = if (raw > 22200f) 24000f else if (raw < 1000f) raw.roundToInt().toFloat() else (raw / 100f).roundToInt() * 100f
                EqStore.update { it.copy(compEnabled = true, compFreqHz = v) }
            }
            }
            }
        }
    }

    val outputCard: @Composable () -> Unit = {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(Color.White.copy(alpha = 0.04f))
                .border(0.6.dp, Color.White.copy(alpha = 0.09f), RoundedCornerShape(14.dp))
                .padding(horizontal = 12.dp, vertical = 11.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    if (en) "Output & Audio Quality" else "Выход и качество звука",
                    color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold
                )
                if (abs(cfg.balance) > 0.01f) {
                    Text(
                        if (en) "Center" else "Центр",
                        color = accent, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.clickable {
                            Haptics.snap(ctx, view)
                            EqStore.update { it.copy(balance = 0f) }
                        }
                    )
                }
            }

            ParamSliderRow(
                label = if (en) "Balance (L / R)" else "Баланс (L / R)",
                valueText = when {
                    abs(cfg.balance) < 0.02f -> if (en) "Center" else "Центр"
                    cfg.balance < 0f -> String.format(Locale.US, "L %.0f%%", -cfg.balance * 100f)
                    else -> String.format(Locale.US, "R %.0f%%", cfg.balance * 100f)
                },
                value = cfg.balance,
                range = -1f..1f,
                snapTarget = 0f,
                color = accent,
                enabled = true,
                onValueClick = {
                    Haptics.tick(ctx, view)
                    onRequestNumericEdit(
                        NumericEditRequest(
                            title = if (en) "Balance (-100 L .. +100 R)" else "Баланс (-100 L .. +100 R)",
                            unit = "%",
                            initialText = fmtPlain(cfg.balance * 100f, 0),
                            min = -100f, max = 100f, defaultValue = 0f
                        ) { pct -> EqStore.update { it.copy(balance = (pct / 100f).coerceIn(-1f, 1f)) } }
                    )
                }
            ) { v ->
                val snapped = if (abs(v) < 0.05f) 0f else (v * 50f).roundToInt() / 50f
                EqStore.update { it.copy(balance = snapped) }
            }

            ParamSliderRow(
                label = if (en) "Output Gain" else "Усиление выхода",
                valueText = fmtDb(cfg.outputBoostDb), value = cfg.outputBoostDb, range = -6f..6f, snapTarget = 0f, color = accent, enabled = true,
                onValueClick = {
                    Haptics.tick(ctx, view)
                    onRequestNumericEdit(NumericEditRequest(if (en) "Output Boost" else "Усиление выхода", "dB", fmtPlain(cfg.outputBoostDb, 1), -6f, 6f, 0f) { v -> EqStore.update { it.copy(outputBoostDb = v) } })
                }
            ) { v -> EqStore.update { it.copy(outputBoostDb = if (abs(v) < 0.3f) 0f else (v * 2f).roundToInt() / 2f) } }

            ParamSliderRow(
                label = if (en) "Volume" else "Громкость",
                valueText = "${(volNorm * 100f).roundToInt()}%",
                value = volNorm,
                range = 0f..1f,
                color = accent,
                enabled = true
            ) { n ->
                volNorm = n.coerceIn(0f, 1f)
                val targetStep = (volNorm * maxVol).roundToInt().coerceIn(0, maxVol)
                if (am.getStreamVolume(AudioManager.STREAM_MUSIC) != targetStep) {
                    runCatching { am.setStreamVolume(AudioManager.STREAM_MUSIC, targetStep, 0) }
                    AudioProfileManager.refreshDvcHeadroom()
                }
            }

            ParamSliderRow(
                label = if (en) "Spectrum Delay (BT Sync)" else "Задержка спектра (BT)",
                valueText = if (cfg.spectrumDelayMs == 0) "0 ms" else String.format(Locale.US, "%+d ms", cfg.spectrumDelayMs),
                value = cfg.spectrumDelayMs.toFloat(),
                range = -300f..500f,
                snapTarget = 0f,
                color = accent,
                enabled = true,
                onValueClick = {
                    Haptics.tick(ctx, view)
                    onRequestNumericEdit(
                        NumericEditRequest(
                            title = if (en) "Spectrum Delay" else "Задержка спектра",
                            unit = "ms",
                            initialText = cfg.spectrumDelayMs.toString(),
                            min = -300f, max = 500f, defaultValue = 0f
                        ) { v -> EqStore.update { it.copy(spectrumDelayMs = v.roundToInt().coerceIn(-300, 500)) } }
                    )
                }
            ) { v ->
                val snapped = if (abs(v) < 12f) 0 else (v / 5f).roundToInt() * 5
                EqStore.update { it.copy(spectrumDelayMs = snapped.coerceIn(-300, 500)) }
            }

        }
    }

    val audioEngineCard: @Composable () -> Unit = {
        val djSt by DjEngine.state.collectAsState()
        val activeRoute by EqStore.activeRoute.collectAsState()
        val activeDev by EqStore.activeDeviceName.collectAsState()
        val profilesOn by EqStore.deviceProfilesEnabled.collectAsState()
        val dvcHeadroom by AudioProfileManager.dvcHeadroomDb.collectAsState()

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(Color.White.copy(alpha = 0.04f))
                .border(0.6.dp, Color.White.copy(alpha = 0.09f), RoundedCornerShape(14.dp))
                .clickable { Haptics.tick(ctx, view); onOpenAudioSettings() }
                .padding(horizontal = 12.dp, vertical = 11.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                        if (en) "Audio Engine & DVC" else "Аудиодвижок и DVC",
                        color = Color.White, fontSize = 13.5.sp, fontWeight = FontWeight.Bold
                    )
                    Text(
                        djSt.activeOutputSpec.ifBlank { if (cfg.driver == AudioDriver.AAUDIO) "AAUDIO · 32-BIT FLOAT" else "AUDIOTRACK" } + if (cfg.dvcEnabled) " · DVC" else "",
                        color = accent, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1
                    )
                }
                IconChevronRight(Color.White.copy(alpha = 0.6f), 16.dp)
            }
            Text(
                buildString {
                    if (cfg.dvcEnabled) {
                        append(if (dvcHeadroom > 0.1f) String.format(Locale.US, "DVC +%.1f dB · ", dvcHeadroom) else "FX Bypass · ")
                    }
                    if (profilesOn) append(routeLabel(activeRoute, activeDev, en) + " · ")
                    append(if (en) "Driver, DVC, Buffer & Resampler" else "Драйвер, DVC, буфер и ресемплер")
                },
                color = Color.White.copy(alpha = 0.56f), fontSize = 10.5.sp, maxLines = 2
            )
        }
    }

    if (isLand) {
        Column(
            Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            dynHeader()
            Row(
                Modifier.weight(1f).fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Column(
                    Modifier.weight(0.5f).fillMaxHeight().verticalScroll(rememberSessionScrollState("eq_p1_l")),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    compCard()
                    audioEngineCard()
                    Spacer(Modifier.height(4.dp))
                }
                Column(
                    Modifier.weight(0.5f).fillMaxHeight().verticalScroll(rememberSessionScrollState("eq_p1_r")),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    outputCard()
                    Spacer(Modifier.height(4.dp))
                }
            }
        }
    } else {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberSessionScrollState("eq_p1"))
                .padding(horizontal = 18.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            dynHeader()
            compCard()
            outputCard()
            audioEngineCard()
            Spacer(Modifier.height(4.dp))
        }
    }
}

@Composable
private fun CompQuickChip(label: String, tint: Color, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(9.dp))
            .background(Color.White.copy(alpha = 0.07f))
            .border(0.5.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(9.dp))
            .clickable { onClick() }
            .padding(vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, color = tint, fontSize = 10.5.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

@Composable
private fun CompactParamSlider(
    label: String,
    valueText: String,
    value: Float,
    color: Color,
    modifier: Modifier = Modifier,
    onValueClick: (() -> Unit)? = null,
    onChange: (Float) -> Unit
) {
    Column(modifier.padding(top = 2.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .then(if (onValueClick != null) Modifier.clickable { onValueClick() } else Modifier)
                .padding(vertical = 3.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(label, color = Color.White.copy(alpha = 0.80f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            ValueBadgeChip(valueText, color, enabled = true, editable = onValueClick != null)
        }
        Slider(
            value = value.coerceIn(0f, 1f),
            onValueChange = onChange,
            valueRange = 0f..1f,
            colors = SliderDefaults.colors(
                thumbColor = color,
                activeTrackColor = color,
                inactiveTrackColor = Color.White.copy(alpha = 0.14f)
            ),
            modifier = Modifier.fillMaxWidth().height(28.dp)
        )
    }
}

@Composable
private fun GraphicFaderBank(
    cfg: EqConfig,
    accent: Color,
    activeBand: Int,
    faderHeight: Dp = 192.dp,
    onActiveBandChange: (Int) -> Unit,
    onRequestNumericEdit: (NumericEditRequest) -> Unit
) {
    val ctx = LocalContext.current
    val view = LocalView.current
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
            modifier = Modifier.fillMaxWidth().height(faderHeight)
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
                            val prev = bandsRef[idx]
                            if (abs(prev - snapped) >= 0.25f) {
                                if (snapped == 0f && prev != 0f) {
                                    Haptics.snap(ctx, view)
                                }
                                EqStore.setBand(idx, snapped)
                            }
                        }

                        if (isDoubleTap) {
                            onActiveBandChange(downBand)
                            EqStore.setBand(downBand, 0f)
                            Haptics.snap(ctx, view)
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
                Column(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(6.dp))
                        .clickable {
                            Haptics.tick(ctx, view)
                            onRequestNumericEdit(
                                NumericEditRequest(
                                    title = "${EqStore.BAND_LABELS[i]} Hz",
                                    unit = "dB",
                                    initialText = fmtPlain(db, 1),
                                    min = -12f, max = 12f, defaultValue = 0f
                                ) { v -> EqStore.setBand(i, v) }
                            )
                        }
                        .padding(vertical = 3.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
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
    onAddBand: () -> Unit,
    onRequestNumericEdit: (NumericEditRequest) -> Unit
) {
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    val view = LocalView.current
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
                        .clickable {
                            Haptics.tick(ctx, view)
                            onSelectBand(b.id)
                        }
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
                            .clickable {
                                Haptics.tick(ctx, view)
                                onAddBand()
                            },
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
                                    Haptics.tick(ctx, view)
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
                                .clickable {
                                    Haptics.tick(ctx, view)
                                    EqStore.toggleBandLock(b.id)
                                }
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
                                    .clickable {
                                        Haptics.snap(ctx, view)
                                        EqStore.removeParametricBands(setOf(b.id))
                                    }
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
                                    Haptics.tick(ctx, view)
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
                    enabled = !b.locked,
                    onValueClick = if (!b.locked) {
                        {
                            Haptics.tick(ctx, view)
                            onRequestNumericEdit(
                                NumericEditRequest(
                                    title = if (en) "Frequency" else "Частота",
                                    unit = "Hz",
                                    initialText = fmtPlain(b.freqHz, 0),
                                    min = 20f, max = 20000f, defaultValue = 1000f
                                ) { f -> EqStore.updateParametricBand(b.id) { it.copy(freqHz = f) } }
                            )
                        }
                    } else null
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
                    snapTarget = 0f,
                    color = col,
                    enabled = !b.locked && gainApplies,
                    onValueClick = if (!b.locked && gainApplies) {
                        {
                            Haptics.tick(ctx, view)
                            onRequestNumericEdit(
                                NumericEditRequest(
                                    title = if (en) "Gain" else "Усиление",
                                    unit = "dB",
                                    initialText = fmtPlain(b.gainDb, 1),
                                    min = -15f, max = 15f, defaultValue = 0f
                                ) { g -> EqStore.updateParametricBand(b.id) { it.copy(gainDb = g) } }
                            )
                        }
                    } else null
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
                    enabled = !b.locked,
                    onValueClick = if (!b.locked) {
                        {
                            Haptics.tick(ctx, view)
                            onRequestNumericEdit(
                                NumericEditRequest(
                                    title = "Q Factor",
                                    unit = "",
                                    initialText = fmtPlain(b.q, 2),
                                    min = 0.1f, max = 12f, defaultValue = 1.41f
                                ) { qv -> EqStore.updateParametricBand(b.id) { it.copy(q = qv) } }
                            )
                        }
                    } else null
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
    snapTarget: Float? = null,
    onValueClick: (() -> Unit)? = null,
    onChange: (Float) -> Unit
) {
    val ctx = LocalContext.current
    val view = LocalView.current
    var wasAtSnap by remember { mutableStateOf(snapTarget != null && abs(value - snapTarget) < 0.02f) }

    Column(Modifier.fillMaxWidth().padding(top = 2.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .then(if (enabled && onValueClick != null) Modifier.clickable { onValueClick() } else Modifier)
                .padding(vertical = 3.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(label, color = Color.White.copy(alpha = if (enabled) 0.80f else 0.38f), fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
            ValueBadgeChip(valueText, color, enabled = enabled, editable = onValueClick != null)
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = { v ->
                if (snapTarget != null) {
                    val tol = (range.endInclusive - range.start) * 0.025f
                    val nowAtSnap = abs(v - snapTarget) <= tol
                    if (nowAtSnap && !wasAtSnap) Haptics.snap(ctx, view)
                    wasAtSnap = nowAtSnap
                }
                onChange(v)
            },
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
    snapTarget: Float? = null,
    extraChipText: String? = null,
    onExtraChipClick: (() -> Unit)? = null,
    onValueClick: (() -> Unit)? = null,
    onChange: (Float) -> Unit
) {
    val ctx = LocalContext.current
    val view = LocalView.current
    var wasAtSnap by remember { mutableStateOf(snapTarget != null && abs(value - snapTarget) < 0.04f) }

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(Color.White.copy(alpha = 0.045f))
            .border(0.5.dp, Color.White.copy(alpha = 0.09f), RoundedCornerShape(12.dp))
            .padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(7.dp))
                .then(if (onValueClick != null) Modifier.clickable { onValueClick() } else Modifier)
                .padding(vertical = 2.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(title, color = Color.White.copy(alpha = 0.82f), fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                if (extraChipText != null && onExtraChipClick != null) { Box(Modifier.clip(RoundedCornerShape(6.dp)).background(Color.White.copy(alpha = 0.08f)).clickable { onExtraChipClick() }.padding(horizontal = 5.dp, vertical = 1.dp)) { Text(extraChipText, color = Color.White.copy(alpha = 0.68f), fontSize = 9.5.sp, fontWeight = FontWeight.Bold) } }
            }
            ValueBadgeChip(valueText, accent, enabled = true, editable = onValueClick != null)
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = { v ->
                if (snapTarget != null) {
                    val tol = (range.endInclusive - range.start) * 0.025f
                    val nowAtSnap = abs(v - snapTarget) <= tol
                    if (nowAtSnap && !wasAtSnap) Haptics.snap(ctx, view)
                    wasAtSnap = nowAtSnap
                }
                onChange(v)
            },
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

@Composable
private fun LimiterStatusBadge(limiterOn: Boolean, anyDspActive: Boolean, isPlaying: Boolean, isUiActive: Boolean, accent: Color) {
    var gr by remember { mutableFloatStateOf(0f) }
    var clip by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(isPlaying, limiterOn, isUiActive) {
        if (!isPlaying || !isUiActive) {
            if (!isPlaying) {
                gr = 0f
                clip = 0f
            }
            return@LaunchedEffect
        }
        while (isActive) {
            val tGr = if (limiterOn) AudioSpectrumBus.limGrDb else 0f
            gr = if (tGr > gr) gr + (tGr - gr) * 0.65f else gr * 0.80f
            if (gr < 0.05f) gr = 0f
            clip = if (!limiterOn) AudioSpectrumBus.clipPeakDb else 0f
            delay(60L)
        }
    }
    if (!limiterOn) {
        if (clip >= 0.10f) {
            Text(
                text = String.format(Locale.US, "· CLIP +%.1f", clip),
                color = Color(0xFFF87171),
                fontSize = 10.sp,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 1
            )
        }
        return
    }
    if (!anyDspActive) return
    val hot = gr >= 0.15f
    Text(
        text = if (hot) String.format(Locale.US, "· LIM -%.1f", gr) else "· LIM 0.0",
        color = if (hot) Color(0xFFF59E0B) else accent.copy(alpha = 0.78f),
        fontSize = 10.sp,
        fontWeight = FontWeight.Bold,
        maxLines = 1
    )
}

private fun fmtDb(db: Float): String =
    if (abs(db) < 0.05f) "0.0 dB" else String.format(Locale.US, "%+.1f dB", db)

@Composable
private fun ToneShelfTuningDialog(isBass: Boolean, cfg: EqConfig, accent: Color, onDismiss: () -> Unit) {
    val en = LocalStrings.current.isEn; val ctx = LocalContext.current; val view = LocalView.current
    val freq = if (isBass) cfg.bassFreqHz else cfg.trebleFreqHz
    val qVal = if (isBass) cfg.bassQ else cfg.trebleQ
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = Color(0xFF141824), titleContentColor = Color.White, textContentColor = Color.White,
        title = { Text(if (isBass) (if (en) "Bass Tone Shelf" else "Полка тембра: Бас") else (if (en) "Treble Tone Shelf" else "Полка тембра: Верха"), fontSize = 16.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                ParamSliderRow(if (en) "Cutoff Frequency" else "Частота среза", fmtFreq(freq), freq, if (isBass) 40f..200f else 4000f..16000f, accent, true) { v ->
                    val r = if (isBass) (v / 5f).roundToInt() * 5f else (v / 100f).roundToInt() * 100f
                    EqStore.update { if (isBass) it.copy(bassFreqHz = r) else it.copy(trebleFreqHz = r) }
                }
                ParamSliderRow(if (en) "Slope (Q)" else "Крутизна (Q)", String.format(Locale.US, "%.2f", qVal), qVal, 0.40f..1.50f, accent, true, snapTarget = 0.85f) { v ->
                    val r = (v * 20f).roundToInt() / 20f
                    EqStore.update { if (isBass) it.copy(bassQ = r) else it.copy(trebleQ = r) }
                }
            }
        },
        confirmButton = { Button(onClick = { Haptics.tick(ctx, view); onDismiss() }, colors = ButtonDefaults.buttonColors(containerColor = accent)) { Text("OK", color = Color(0xFF0A0B0F), fontWeight = FontWeight.Bold) } },
        dismissButton = { TextButton(onClick = { Haptics.snap(ctx, view); EqStore.update { if (isBass) it.copy(bassFreqHz = 95f, bassQ = 0.85f) else it.copy(trebleFreqHz = 8500f, trebleQ = 0.85f) } }) { Text(if (en) "Reset" else "Сброс", color = accent, fontWeight = FontWeight.SemiBold) } }
    )
}
