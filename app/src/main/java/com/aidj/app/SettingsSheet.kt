package com.aidj.app

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

@Composable
internal fun AiDjSettingsTab(st: DjUiState, accent: Color) {
    val rc = LocalResonaColors.current
    val s = LocalStrings.current
    val cfg by AiDjStore.config.collectAsState()
    val aiUi by AiDjController.uiState.collectAsState()
    val ctx = LocalContext.current

    var showKeys by remember { mutableStateOf(false) }
    var showAdvanced by remember { mutableStateOf(false) }

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = accent, unfocusedBorderColor = rc.ink.copy(alpha = 0.18f),
        focusedTextColor = rc.ink, unfocusedTextColor = rc.ink, cursorColor = accent,
        focusedContainerColor = rc.ink.copy(alpha = 0.05f), unfocusedContainerColor = rc.ink.copy(alpha = 0.03f)
    )
    val keyVisual = if (showKeys) VisualTransformation.None else PasswordVisualTransformation()

    ToggleRow(s.aiDjToggleTitle, s.aiDjToggleSub, cfg.enabled, accent) { on ->
        AiDjStore.update { it.copy(enabled = on) }
        if (!on) AiDjController.stopSpeaking()
    }

    Spacer(Modifier.height(10.dp))

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Text(s.studioKeys, color = rc.ink.copy(alpha = 0.65f), fontSize = 12.sp, fontWeight = FontWeight.Medium)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                if (showKeys) s.hide else s.show,
                color = rc.ink.copy(alpha = 0.7f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clickable { showKeys = !showKeys }
            )
            Text(
                s.getKeyArrow,
                color = accent, fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clickable {
                    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://aistudio.google.com/apikey"))) }
                }
            )
        }
    }
    Spacer(Modifier.height(6.dp))

    OutlinedTextField(
        value = cfg.djApiKey,
        onValueChange = { v -> AiDjStore.update { it.copy(djApiKey = v) } },
        label = { Text(s.key1Label, fontSize = 12.sp) },
        singleLine = true, visualTransformation = keyVisual, shape = RoundedCornerShape(12.dp), colors = fieldColors,
        modifier = Modifier.fillMaxWidth()
    )
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(
        value = cfg.ttsApiKey,
        onValueChange = { v -> AiDjStore.update { it.copy(ttsApiKey = v) } },
        label = { Text(s.key2Label, fontSize = 12.sp) },
        placeholder = { Text(s.key2Hint, color = rc.ink.copy(alpha = 0.35f), fontSize = 12.sp) },
        singleLine = true, visualTransformation = keyVisual, shape = RoundedCornerShape(12.dp), colors = fieldColors,
        modifier = Modifier.fillMaxWidth()
    )

    Spacer(Modifier.height(12.dp))

    SectionLabel(s.djLanguage)
    SegmentedChoice(listOf(DjLanguage.RU to "Русский", DjLanguage.EN to "English"), cfg.language, accent) { l ->
        AiDjStore.update { it.copy(language = l) }
    }

    Spacer(Modifier.height(12.dp))

    SectionLabel(s.djPersona)
    SegmentedChoice(
        DjPersona.entries.map { it to s.personaLabel(it) },
        cfg.persona, accent
    ) { p -> AiDjStore.update { it.copy(persona = p) } }

    AnimatedVisibility(
        visible = cfg.persona == DjPersona.CUSTOM,
        enter = expandVertically(tween(240, easing = FastOutSlowInEasing)) + fadeIn(tween(220)),
        exit = shrinkVertically(tween(200, easing = FastOutSlowInEasing)) + fadeOut(tween(140))
    ) {
        OutlinedTextField(
            value = cfg.customPrompt,
            onValueChange = { v -> AiDjStore.update { it.copy(customPrompt = v) } },
            label = { Text(s.customPromptLabel, fontSize = 12.sp) },
            placeholder = { Text(s.customPromptHint, color = rc.ink.copy(alpha = 0.38f), fontSize = 12.sp) },
            minLines = 2, maxLines = 4, shape = RoundedCornerShape(12.dp), colors = fieldColors,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
        )
    }

    Spacer(Modifier.height(10.dp))

    ToggleRow(s.economyTitle, s.economySub, cfg.economyMode, accent) { eco ->
        AiDjStore.update { it.copy(economyMode = eco) }
    }

    AnimatedVisibility(visible = cfg.economyMode, enter = expandVertically(tween(250, easing = FastOutSlowInEasing)) + fadeIn(tween(220)), exit = shrinkVertically(tween(200, easing = FastOutSlowInEasing)) + fadeOut(tween(140))) {
        Column(Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 6.dp)) {
            SegmentedChoice(listOf(EconomyTtsEngine.EDGE to "Edge TTS (Neural)", EconomyTtsEngine.ANDROID to "Android TTS"), cfg.economyTts, accent) { eng -> AiDjStore.update { it.copy(economyTts = eng) } }
            AnimatedVisibility(visible = cfg.economyTts == EconomyTtsEngine.EDGE) {
                val voices = remember(cfg.language) { EdgeVoice.forLanguage(cfg.language) }
                val active = cfg.effectiveEdgeVoice
                Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                    SectionLabel(if (s.isEn) "Edge Neural voice" else "Голос Edge TTS")
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(voices, key = { it.name }) { ev ->
                            val sel = active == ev
                            Column(Modifier.clip(RoundedCornerShape(12.dp)).background(if (sel) accent else rc.ink.copy(alpha = 0.07f)).clickable { AiDjStore.update { it.copy(edgeVoice = ev) } }.padding(horizontal = 13.dp, vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(ev.displayName, color = if (sel) onAccentColor(accent) else rc.ink, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                Text(ev.hint(s.isEn), color = if (sel) onAccentColor(accent).copy(alpha = 0.72f) else rc.ink.copy(alpha = 0.55f), fontSize = 10.sp)
                            }
                        }
                    }
                }
            }
        }
    }

    AnimatedVisibility(
        visible = !cfg.economyMode,
        enter = expandVertically(tween(250, easing = FastOutSlowInEasing)) + fadeIn(tween(220)),
        exit = shrinkVertically(tween(200, easing = FastOutSlowInEasing)) + fadeOut(tween(140))
    ) {
        Column(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 6.dp)) {
            SectionLabel(s.geminiVoice)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(GeminiVoice.entries, key = { it.name }) { v ->
                    val sel = cfg.voice == v
                    Column(
                        modifier = Modifier.clip(RoundedCornerShape(12.dp))
                            .background(if (sel) accent else rc.ink.copy(alpha = 0.07f))
                            .clickable { AiDjStore.update { it.copy(voice = v) } }
                            .padding(horizontal = 13.dp, vertical = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(v.apiName, color = if (sel) onAccentColor(accent) else rc.ink, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        Text(s.voiceHint(v), color = if (sel) onAccentColor(accent).copy(alpha = 0.72f) else rc.ink.copy(alpha = 0.55f), fontSize = 10.sp)
                    }
                }
            }
        }
    }

    Spacer(Modifier.height(8.dp))
    SectionLabel(if (s.isEn) "DJ transition style" else "Стиль выхода в эфир")
    SegmentedChoice(
        listOf(
            DjTransitionStyle.OVER_MIX to (if (s.isEn) "Over Auto-Mix" else "Поверх микса"),
            DjTransitionStyle.CLEAN_BREAK to (if (s.isEn) "Clean break" else "Пауза (Spotify)")
        ),
        cfg.transitionStyle, accent
    ) { ts -> AiDjStore.update { it.copy(transitionStyle = ts) } }

    Spacer(Modifier.height(12.dp))
    SectionLabel(if (s.isEn) "Broadcast frequency" else "Частота выхода в эфир")
    SegmentedChoice(
        listOf(
            DjFrequencyMode.EVERY_N to (if (s.isEn) "Every N" else "Каждые N"),
            DjFrequencyMode.RANGE to (if (s.isEn) "Range (min–max)" else "От и до")
        ),
        cfg.frequencyMode, accent
    ) { m ->
        AiDjStore.update { it.copy(frequencyMode = m) }
        DjEngine.onAiDjFrequencyChanged()
    }
    Spacer(Modifier.height(4.dp))
    if (cfg.frequencyMode == DjFrequencyMode.EVERY_N) {
        SliderRow(
            title = if (s.isEn) "Every N tracks" else "Через сколько треков",
            valueText = if (cfg.freqEveryN == 1) (if (s.isEn) "Every track" else "Каждый трек") else "${cfg.freqEveryN}",
            value = cfg.freqEveryN.toFloat(),
            range = 1f..20f,
            accent = accent
        ) { v ->
            val n = v.roundToInt().coerceIn(1, 20)
            if (n != cfg.freqEveryN) {
                AiDjStore.update { it.copy(freqEveryN = n) }
                DjEngine.onAiDjFrequencyChanged()
            }
        }
    } else {
        SliderRow(
            title = if (s.isEn) "From (min tracks)" else "От (мин. треков)",
            valueText = "${cfg.freqMinTracks}",
            value = cfg.freqMinTracks.toFloat(),
            range = 1f..20f,
            accent = accent
        ) { v ->
            val mn = v.roundToInt().coerceIn(1, 20)
            if (mn != cfg.freqMinTracks) {
                AiDjStore.update { it.copy(freqMinTracks = mn, freqMaxTracks = maxOf(mn, it.freqMaxTracks)) }
                DjEngine.onAiDjFrequencyChanged()
            }
        }
        SliderRow(
            title = if (s.isEn) "To (max tracks)" else "До (макс. треков)",
            valueText = "${cfg.freqMaxTracks}",
            value = cfg.freqMaxTracks.toFloat(),
            range = 1f..20f,
            accent = accent
        ) { v ->
            val mx = v.roundToInt().coerceIn(1, 20)
            if (mx != cfg.freqMaxTracks) {
                AiDjStore.update { it.copy(freqMaxTracks = mx, freqMinTracks = minOf(it.freqMinTracks, mx)) }
                DjEngine.onAiDjFrequencyChanged()
            }
        }
    }

    val nextSoon = st.tracksSinceLastDj + 1 >= st.nextDjTarget
    Row(
        Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = if (s.isEn) {
                "Counter: ${st.tracksSinceLastDj} / ${st.nextDjTarget}" + if (nextSoon) " · next transition!" else ""
            } else {
                "Счётчик: ${st.tracksSinceLastDj} / ${st.nextDjTarget}" + if (nextSoon) " · на следующем переходе!" else ""
            },
            color = if (nextSoon && cfg.enabled) accent else rc.ink.copy(alpha = 0.62f),
            fontSize = 11.5.sp,
            fontWeight = if (nextSoon) FontWeight.SemiBold else FontWeight.Normal,
            modifier = Modifier.weight(1f).padding(end = 8.dp)
        )
        Text(
            text = if (s.isEn) "Reset" else "Сброс",
            color = accent,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { DjEngine.resetAiDjCounter() }.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }

    ToggleRow(s.speakVibeTitle, s.speakVibeSub, cfg.speakOnVibe, accent) { v ->
        AiDjStore.update { it.copy(speakOnVibe = v) }
    }
    ToggleRow(s.subtitlesTitle, s.subtitlesSub, cfg.showSubtitles, accent) { v ->
        AiDjStore.update { it.copy(showSubtitles = v) }
    }
    ToggleRow(
        if (s.isEn) "Radio studio voice FX" else "Радийный голос (EQ + комп)",
        if (s.isEn) "Warm proximity EQ & broadcast compression on Deck C" else "Тёплый близкий микрофон и компрессор на голосе DJ",
        cfg.radioVoiceFx, accent
    ) { v -> AiDjStore.update { it.copy(radioVoiceFx = v) } }

    Text(
        if (showAdvanced) s.hideAdvanced else s.showAdvanced,
        color = rc.ink.copy(alpha = 0.58f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.clickable { showAdvanced = !showAdvanced }.padding(vertical = 6.dp)
    )
    AnimatedVisibility(
        visible = showAdvanced,
        enter = expandVertically(tween(240, easing = FastOutSlowInEasing)) + fadeIn(tween(220)),
        exit = shrinkVertically(tween(200, easing = FastOutSlowInEasing)) + fadeOut(tween(140))
    ) {
        Column(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
            SegmentedChoice(GeminiTextModel.entries.map { it to it.label }, cfg.textModel, accent) { m ->
                AiDjStore.update { it.copy(textModel = m, customTextModel = "") }
            }
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = cfg.customTextModel,
                onValueChange = { v -> AiDjStore.update { it.copy(customTextModel = v) } },
                label = { Text(if (s.isEn) "Custom Text Model ID (optional)" else "Своя текстовая модель (необяз.)", fontSize = 12.sp) },
                placeholder = { Text(cfg.textModel.modelId, color = rc.ink.copy(alpha = 0.35f), fontSize = 11.sp) },
                singleLine = true, shape = RoundedCornerShape(12.dp), colors = fieldColors,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(8.dp))
            SegmentedChoice(GeminiTtsModel.entries.map { it to it.label }, cfg.ttsModel, accent) { m ->
                AiDjStore.update { it.copy(ttsModel = m, customTtsModel = "") }
            }
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = cfg.customTtsModel,
                onValueChange = { v -> AiDjStore.update { it.copy(customTtsModel = v) } },
                label = { Text(if (s.isEn) "Custom TTS Model ID (optional)" else "Своя TTS-модель (необяз.)", fontSize = 12.sp) },
                placeholder = { Text(cfg.ttsModel.modelId, color = rc.ink.copy(alpha = 0.35f), fontSize = 11.sp) },
                singleLine = true, shape = RoundedCornerShape(12.dp), colors = fieldColors,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = cfg.baseUrl,
                onValueChange = { v -> AiDjStore.update { it.copy(baseUrl = v) } },
                label = { Text(s.proxyUrlLabel, fontSize = 12.sp) },
                placeholder = { Text("https://generativelanguage.googleapis.com", color = rc.ink.copy(alpha = 0.35f), fontSize = 11.sp) },
                singleLine = true, shape = RoundedCornerShape(12.dp), colors = fieldColors,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }

    aiUi.lastError?.let { err ->
        Spacer(Modifier.height(6.dp))
        Text(err, color = Color(0xFFF87171), fontSize = 12.sp, lineHeight = 16.sp)
    }

    if (aiUi.lastEngine.isNotEmpty() && aiUi.lastError == null) {
        Text("${s.lastBroadcast}: ${aiUi.lastEngine}", color = rc.ink.copy(alpha = 0.52f), fontSize = 11.sp, lineHeight = 15.sp)
    }

    Spacer(Modifier.height(10.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Button(
            onClick = { AiDjController.speakLive(st.current, st.next, isVibeShift = false, isTest = true) },
            enabled = !aiUi.isLiveLoading,
            modifier = Modifier.weight(1f),
            colors = ButtonDefaults.buttonColors(containerColor = accent)
        ) {
            if (aiUi.isLiveLoading) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = onAccentColor(accent))
                Spacer(Modifier.width(8.dp))
                Text(s.generating, color = onAccentColor(accent), fontWeight = FontWeight.Bold)
            } else {
                Text(s.testOnAir, color = onAccentColor(accent), fontWeight = FontWeight.Bold)
            }
        }
        if (aiUi.isSpeaking) {
            OutlinedButton(onClick = { AiDjController.stopSpeaking() }) {
                Text(s.stop, color = Color(0xFFF87171), fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
internal fun SectionLabel(text: String) {
    val rc = LocalResonaColors.current
    Text(text, color = rc.ink.copy(alpha = 0.6f), fontSize = 12.sp, fontWeight = FontWeight.Medium)
    Spacer(Modifier.height(6.dp))
}

@Composable
internal fun <T> SegmentedChoice(options: List<Pair<T, String>>, selected: T, accent: Color, onSelect: (T) -> Unit) {
    val rc = LocalResonaColors.current
    val selIdx = options.indexOfFirst { it.first == selected }.coerceAtLeast(0)
    BoxWithConstraints(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .background(rc.ink.copy(alpha = 0.07f)).padding(3.dp)
    ) {
        val count = options.size.coerceAtLeast(1)
        val slotW = maxWidth / count
        val indOffset by animateDpAsState(
            targetValue = slotW * selIdx,
            animationSpec = spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessMediumLow),
            label = "segOff"
        )
        Box(
            Modifier.offset(x = indOffset).width(slotW).height(36.dp)
                .clip(RoundedCornerShape(9.dp)).background(accent)
        )
        Row(Modifier.fillMaxWidth().height(36.dp)) {
            options.forEach { (v, lbl) ->
                val sel = v == selected
                val txtCol by animateColorAsState(
                    if (sel) onAccentColor(accent) else rc.ink.copy(alpha = 0.78f),
                    tween(220), label = "segTxt"
                )
                Box(
                    modifier = Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(9.dp))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { onSelect(v) },
                    contentAlignment = Alignment.Center
                ) {
                    Text(lbl, color = txtCol, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 3.dp))
                }
            }
        }
    }
}

@Composable
internal fun ToggleRow(title: String, sub: String, checked: Boolean, accent: Color, onChange: (Boolean) -> Unit) {
    val rc = LocalResonaColors.current
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Column(Modifier.weight(1f).padding(end = 10.dp)) {
            Text(title, color = rc.ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Text(sub, color = rc.ink.copy(alpha = 0.55f), fontSize = 11.sp)
        }
        Switch(checked = checked, onCheckedChange = onChange, colors = SwitchDefaults.colors(checkedTrackColor = accent, checkedThumbColor = onAccentColor(accent), uncheckedTrackColor = rc.chipBg, uncheckedThumbColor = rc.inkAlpha(0.55f), uncheckedBorderColor = rc.cardBorder))
    }
}

@Composable
internal fun SliderRow(title: String, valueText: String, value: Float, range: ClosedFloatingPointRange<Float>, accent: Color, onChange: (Float) -> Unit) {
    val rc = LocalResonaColors.current
    Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(title, color = rc.ink, fontSize = 13.sp)
            Text(valueText, color = accent, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        }
        Slider(value = value, onValueChange = onChange, valueRange = range, colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent))
    }
}

@Composable
internal fun AudioAnalyzerCard(st: DjUiState, accent: Color) {
    val rc = LocalResonaColors.current
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    val ana by TrackAnalyzer.state.collectAsState()
    val failedInLib = remember(st.allTracks, ana.failedCount) { st.allTracks.count { TrackAnalyzer.isFailed(it.id) } }
    val missing = (st.tracksCount - st.indexedCount - failedInLib).coerceAtLeast(0)

    Column(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .background(rc.ink.copy(alpha = 0.05f))
            .border(0.6.dp, if (ana.isRunning) accent.copy(alpha = 0.45f) else rc.ink.copy(alpha = 0.10f), RoundedCornerShape(12.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Column(Modifier.weight(1f).padding(end = 10.dp)) {
                Text(
                    if (en) "Built-in Audio Analyzer" else "Встроенный анализ треков",
                    color = rc.ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    if (missing == 0 && st.tracksCount > 0 && !ana.isRunning) IconCheck(accent, 12.dp)
                    Text(
                    when {
                        ana.isRunning && ana.isBatch -> {
                            val spd = if (ana.tracksPerSec >= 0.2f) {
                                String.format(Locale.US, if (en) " (%.1f/s)" else " (%.1f/с)", ana.tracksPerSec)
                            } else ""
                            (if (en) "Analyzing ${ana.done}/${ana.total}$spd: " else "Анализ ${ana.done}/${ana.total}$spd: ") + ana.currentTitle
                        }
                        ana.isRunning ->
                            (if (en) "Background: " else "В фоне: ") + ana.currentTitle
                        missing == 0 && st.tracksCount > 0 -> {
                            val skipTag = if (failedInLib > 0) (if (en) " · $failedInLib skipped" else " · $failedInLib проп.") else ""
                            (if (en) "Analyzed ${st.indexedCount}/${st.tracksCount} (BPM, key, LUFS)" else "Готово ${st.indexedCount}/${st.tracksCount} (BPM, ключ, LUFS)") + skipTag
                        }
                        else ->
                            if (en) "Analyzed ${st.indexedCount} / ${st.tracksCount} · background auto-scan"
                            else "Готово ${st.indexedCount} / ${st.tracksCount} · авто-анализ в фоне"
                    },
                    color = if (missing == 0 && st.tracksCount > 0 && !ana.isRunning) accent else rc.ink.copy(alpha = 0.62f),
                    fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                }
            }
            if (ana.isRunning && ana.isBatch) {
                TextButton(
                    onClick = { TrackAnalyzer.stopBatch() },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                ) { Text(if (en) "Stop" else "Стоп", color = Color(0xFFF87171), fontSize = 12.sp, fontWeight = FontWeight.Bold) }
            } else if (missing > 0) {
                Button(
                    onClick = { TrackAnalyzer.startBatchAnalysis(ctx, st.allTracks, DjEngine.priorityAnalyzeList(), isAuto = false) },
                    shape = RoundedCornerShape(50),
                    colors = ButtonDefaults.buttonColors(containerColor = accent.copy(alpha = 0.22f)),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    modifier = Modifier.height(34.dp)
                ) {
                    Text(
                        if (en) "Scan ($missing)" else "Скан ($missing)",
                        color = accent, fontSize = 12.sp, fontWeight = FontWeight.Bold
                    )
                }
            }
        }
        if (ana.isRunning && ana.isBatch && ana.total > 0) {
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(
                progress = { (ana.done.toFloat() / ana.total).coerceIn(0f, 1f) },
                color = accent,
                trackColor = rc.ink.copy(alpha = 0.12f),
                modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(50))
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Text(
                if (en) "Auto-analyze new tracks" else "Авто-анализ новых треков",
                color = rc.ink.copy(alpha = 0.72f), fontSize = 11.5.sp, fontWeight = FontWeight.Medium
            )
            Switch(
                checked = st.autoAnalyze,
                onCheckedChange = { DjEngine.setAutoAnalyze(it) },
                colors = SwitchDefaults.colors(checkedTrackColor = accent, checkedThumbColor = onAccentColor(accent), uncheckedTrackColor = rc.chipBg, uncheckedThumbColor = rc.inkAlpha(0.55f), uncheckedBorderColor = rc.cardBorder)
            )
        }
    }
}
