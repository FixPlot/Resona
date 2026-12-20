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

@Composable
internal fun CompressorOutputPage(
    cfg: EqConfig,
    accent: Color,
    isPlaying: Boolean,
    isVisible: Boolean,
    onOpenAudioSettings: () -> Unit,
    onRequestNumericEdit: (NumericEditRequest) -> Unit
) {
    val rc = LocalResonaColors.current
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
                    fontSize = if (isLand) 18.sp else 20.sp, fontWeight = FontWeight.Bold, color = rc.ink, maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                Text(
                    buildString {
                        append("C++ 64-bit Engine")
                        if (cfg.dvcEnabled) append(" · DVC")
                        if (cfg.ditherEnabled) append(" · TPDF")
                    },
                    fontSize = 11.sp,
                    color = if (cfg.compEnabled || cfg.dvcEnabled) accent else rc.ink.copy(alpha = 0.55f)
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
                .background(rc.cardBg)
                .border(
                    if (cfg.compEnabled) 0.7.dp else 0.6.dp,
                    if (cfg.compEnabled) accent.copy(alpha = 0.42f) else rc.ink.copy(alpha = 0.09f),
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
                            .background(if (cfg.compEnabled) accent else rc.ink.copy(alpha = 0.28f))
                    )
                    Text(
                        if (en) "Soft-Knee Compressor" else "Компрессор",
                        color = rc.ink, fontSize = 14.sp, fontWeight = FontWeight.Bold
                    )
                }
                Text(
                    if (!cfg.compEnabled) (if (en) "OFF" else "ВЫКЛ")
                    else if (grDb > 0.1f) String.format(Locale.US, "GR -%.1f dB", grDb)
                    else "GR 0.0 dB",
                    color = if (cfg.compEnabled && grDb > 0.2f) (if (rc.isLight) Color(0xFFD97706) else Color(0xFFF59E0B)) else if (cfg.compEnabled) accent else rc.ink.copy(alpha = 0.50f),
                    fontSize = 11.sp, fontWeight = FontWeight.Bold
                )
            }

            Spacer(Modifier.height(7.dp))

            Box(
                Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(50))
                    .background(rc.ink.copy(alpha = 0.08f))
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
                CompQuickChip(if (en) "Reset" else "Сброс", rc.ink.copy(alpha = 0.72f), Modifier.weight(0.9f)) {
                    Haptics.snap(ctx, view)
                    EqStore.resetCompressorAndOutput()
                }
            }

            if (!cfg.compEnabled) {
                Spacer(Modifier.height(7.dp))
                Text(
                    if (en) "Tap Comp or a preset above to enable studio soft-knee dynamics."
                    else "Нажми «Комп» или любой пресет выше, чтобы включить динамику.",
                    color = rc.ink.copy(alpha = if (rc.isLight) 0.68f else 0.52f),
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
                .background(rc.cardBg)
                .border(0.6.dp, rc.cardBorder, RoundedCornerShape(14.dp))
                .padding(horizontal = 12.dp, vertical = 11.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    if (en) "Output & Audio Quality" else "Выход и качество звука",
                    color = rc.ink, fontSize = 14.sp, fontWeight = FontWeight.Bold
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
                .background(rc.cardBg)
                .border(0.6.dp, rc.cardBorder, RoundedCornerShape(14.dp))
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
                        color = rc.ink, fontSize = 13.5.sp, fontWeight = FontWeight.Bold
                    )
                    Text(
                        djSt.activeOutputSpec.ifBlank { if (cfg.driver == AudioDriver.AAUDIO) "AAUDIO · 32-BIT FLOAT" else "AUDIOTRACK" } + if (cfg.dvcEnabled) " · DVC" else "",
                        color = accent, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1
                    )
                }
                IconChevronRight(rc.ink.copy(alpha = 0.6f), 16.dp)
            }
            Text(
                buildString {
                    if (cfg.dvcEnabled) {
                        append(if (dvcHeadroom > 0.1f) String.format(Locale.US, "DVC +%.1f dB · ", dvcHeadroom) else "FX Bypass · ")
                    }
                    if (profilesOn) append(routeLabel(activeRoute, activeDev, en) + " · ")
                    append(if (en) "Driver, DVC, Buffer & Resampler" else "Драйвер, DVC, буфер и ресемплер")
                },
                color = rc.ink.copy(alpha = 0.56f), fontSize = 10.5.sp, maxLines = 2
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
            Spacer(Modifier.height(4.dp + LocalMiniPlayerBottomInset.current))
        }
    }
}

@Composable
internal fun CompQuickChip(label: String, tint: Color, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val rc = LocalResonaColors.current
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(9.dp))
            .background(rc.ink.copy(alpha = 0.07f))
            .border(0.5.dp, rc.cardBorder, RoundedCornerShape(9.dp))
            .clickable { onClick() }
            .padding(vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, color = tint, fontSize = 10.5.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}
