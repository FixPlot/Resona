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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsModalSheet(
    st: DjUiState, theme: ThemeConfig, accent: Color, initialTab: Int,
    onRescan: () -> Unit, onImportIndex: () -> Unit, onOpenFolders: () -> Unit, onDismiss: () -> Unit
) {
    val s = LocalStrings.current
    var tab by remember { mutableIntStateOf(initialTab) }
    var showGradColorPicker by remember { mutableStateOf(false) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Color(0xFF11141D), contentColor = Color.White
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 26.dp)
                .animateContentSize(spring(dampingRatio = 0.86f, stiffness = Spring.StiffnessMediumLow))
        ) {
            SegmentedChoice(
                listOf(0 to s.tabMixer, 1 to s.tabTheme, 2 to s.tabAiDj, 3 to s.tabLastFm, 4 to "PC"),
                tab, accent
            ) { tab = it }
            Spacer(Modifier.height(16.dp))

            AnimatedContent(
                targetState = tab,
                transitionSpec = {
                    val dir = if (targetState > initialState) 1 else -1
                    (slideInHorizontally(tween(260, easing = FastOutSlowInEasing)) { dir * it / 8 } + fadeIn(tween(230))) togetherWith
                        (slideOutHorizontally(tween(200, easing = FastOutSlowInEasing)) { -dir * it / 8 } + fadeOut(tween(150))) using
                        SizeTransform(clip = false) { _, _ -> spring(dampingRatio = 0.86f, stiffness = Spring.StiffnessMediumLow) }
                },
                label = "settingsTab"
            ) { currentTab ->
                Column(Modifier.fillMaxWidth().heightIn(max = 530.dp).verticalScroll(rememberScrollState())) {
                    when (currentTab) {
                        0 -> {
                            ToggleRow(s.autoMixTitle, s.autoMixSub, st.autoMix, accent) { DjEngine.setAutoMix(it) }
                            ToggleRow(s.bassSwapTitle, s.bassSwapSub, st.bassSwap, accent) { DjEngine.setBassSwap(it) }
                            ToggleRow(s.smartDjTitle, s.smartDjSub, st.smartDj, accent) { DjEngine.toggleSmartDj() }
                            ToggleRow(s.tempoMatchTitle, s.tempoMatchSub, st.tempoMatch, accent) { DjEngine.setTempoMatch(it) }
                            ToggleRow(s.lufsNormTitle, s.lufsNormSub, st.lufsNorm, accent) { DjEngine.setLufsNorm(it) }
                            AnimatedVisibility(visible = st.lufsNorm, enter = expandVertically(tween(220, easing = FastOutSlowInEasing)) + fadeIn(tween(180)), exit = shrinkVertically(tween(180, easing = FastOutSlowInEasing)) + fadeOut(tween(120))) {
                                val tgtKey = when { st.lufsTarget >= -10f -> -9; st.lufsTarget >= -11.5f -> -11; st.lufsTarget >= -13f -> -12; else -> -14 }
                                Column(Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
                                    SegmentedChoice(listOf(-14 to "-14", -12 to "-12", -11 to "-11", -9 to "-9 LUFS"), tgtKey, accent) { DjEngine.setLufsTarget(it.toFloat()) }
                                }
                            }
                            ToggleRow(s.prevRewindTitle, s.prevRewindSub, st.prevRewinds, accent) { DjEngine.setPrevRewinds(it) }
                            AnimatedVisibility(
                                visible = !st.autoMix,
                                enter = expandVertically(tween(220, easing = FastOutSlowInEasing)) + fadeIn(tween(180)),
                                exit = shrinkVertically(tween(180, easing = FastOutSlowInEasing)) + fadeOut(tween(120))
                            ) {
                                SliderRow(s.autoCrossfade, "${st.crossfadeSec.toInt()} ${s.secShort}", st.crossfadeSec, 4f..14f, accent) { DjEngine.setCrossfade(it) }
                            }
                            SliderRow(s.quickSkip, if (st.quickFadeMs <= 20) s.instant else "${st.quickFadeMs} ${s.msShort}", st.quickFadeMs.toFloat(), 0f..500f, accent) { DjEngine.setQuickFade(it.toInt()) }
                            Spacer(Modifier.height(6.dp))
                            val folderCtx = LocalContext.current
                            val folderLabel = remember(st.tracksCount, theme.appLanguage) { TrackRepository.folderSummary(folderCtx) }
                            Row(
                                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                                    .background(Color.White.copy(alpha = 0.05f))
                                    .border(0.6.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(12.dp))
                                    .clickable { onOpenFolders() }
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(s.musicFolders, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                    Text(folderLabel, color = accent, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                                }
                                Text(s.selectArrow, color = Color.White.copy(alpha = 0.72f), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            }
                            Spacer(Modifier.height(8.dp))
                            AudioAnalyzerCard(st, accent)
                            Spacer(Modifier.height(8.dp))
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("EQ: ${if (st.eqSessionCount > 0) s.eqActive else s.eqWaiting} · BPM: ${st.indexedCount}", color = Color.White.copy(alpha = 0.6f), fontSize = 12.sp)
                                Row {
                                    TextButton(onClick = { onImportIndex() }) { Text(s.indexJsonBtn, color = Color.White.copy(alpha = 0.85f), fontSize = 12.sp) }
                                    TextButton(onClick = { onRescan(); onDismiss() }) { Text(s.refreshBtn, color = accent, fontWeight = FontWeight.Bold, fontSize = 12.sp) }
                                }
                            }
                        }
                        1 -> {
                            SectionLabel(s.appLanguage)
                            SegmentedChoice(
                                listOf(AppLanguage.RU to "Русский", AppLanguage.EN to "English"),
                                theme.appLanguage, accent
                            ) { lang -> ThemeStore.update { it.copy(appLanguage = lang) } }
                            Spacer(Modifier.height(12.dp))

                            SectionLabel(s.colorPalette)
                            SegmentedChoice(listOf(ThemeColorMode.COVER to s.paletteCover, ThemeColorMode.MATERIAL_YOU to "Material You", ThemeColorMode.AMOLED to "AMOLED"), theme.colorMode, accent) { m -> ThemeStore.update { it.copy(colorMode = m) } }
                            Spacer(Modifier.height(12.dp))
                            SectionLabel(s.bgStyle)
                            SegmentedChoice(listOf(BgStyle.BLUR_COVER to s.bgBlur, BgStyle.GRADIENT to s.bgGradient, BgStyle.SOLID to s.bgSolid), theme.bgStyle, accent) { b -> ThemeStore.update { it.copy(bgStyle = b) } }
                            Spacer(Modifier.height(8.dp))

                            AnimatedVisibility(
                                visible = theme.bgStyle == BgStyle.BLUR_COVER,
                                enter = expandVertically(tween(260, easing = FastOutSlowInEasing)) + fadeIn(tween(240)),
                                exit = shrinkVertically(tween(220, easing = FastOutSlowInEasing)) + fadeOut(tween(150))
                            ) {
                                Column(Modifier.fillMaxWidth()) {
                                    SliderRow(if (s.isEn) "Background Blur" else "Размытие фона", "${theme.bgBlurLevel}", theme.bgBlurLevel.toFloat(), 1f..10f, accent) { v -> ThemeStore.update { it.copy(bgBlurLevel = v.roundToInt().coerceIn(1, 10)) } }
                                    SliderRow(if (s.isEn) "Background Details" else "Детализация фона", "${theme.bgDetails}", theme.bgDetails.toFloat(), 1f..10f, accent) { v -> ThemeStore.update { it.copy(bgDetails = v.roundToInt().coerceIn(1, 10)) } }
                                    SliderRow(if (s.isEn) "Background Intensity" else "Яркость фона", "${(theme.bgIntensity * 100).roundToInt()}%", theme.bgIntensity, 0.25f..1.25f, accent) { v -> ThemeStore.update { it.copy(bgIntensity = v) } }
                                    SliderRow(if (s.isEn) "Background Saturation" else "Насыщенность фона", "${(theme.bgSaturation * 100).roundToInt()}%", theme.bgSaturation, 0f..2.0f, accent) { v -> ThemeStore.update { it.copy(bgSaturation = v) } }
                                }
                            }

                            AnimatedVisibility(
                                visible = theme.bgStyle == BgStyle.GRADIENT,
                                enter = expandVertically(tween(280, easing = FastOutSlowInEasing)) + fadeIn(tween(240)),
                                exit = shrinkVertically(tween(230, easing = FastOutSlowInEasing)) + fadeOut(tween(150))
                            ) {
                                Column(Modifier.fillMaxWidth()) {
                                    SliderRow(s.gradientTint, "${(theme.gradientTint * 100).toInt()}%", theme.gradientTint, 0f..1f, accent) { v -> ThemeStore.update { it.copy(gradientTint = v) } }
                                    SliderRow(s.scrimDarkness, "${(theme.scrimDarkness * 100).toInt()}%", theme.scrimDarkness, 0.15f..0.85f, accent) { v -> ThemeStore.update { it.copy(scrimDarkness = v) } }
                                    ToggleRow(s.angledGradTitle, s.angledGradSub, theme.gradientAngled, accent) { v -> ThemeStore.update { it.copy(gradientAngled = v) } }
                                }
                            }

                            SliderRow(
                                if (s.isEn) "Bottom gradient" else "Нижний градиент",
                                if (theme.bottomGradStrength == 0) (if (s.isEn) "Off" else "Выкл") else "${theme.bottomGradStrength}",
                                theme.bottomGradStrength.toFloat(), 0f..10f, accent
                            ) { v -> ThemeStore.update { it.copy(bottomGradStrength = v.roundToInt().coerceIn(0, 10)) } }

                            AnimatedVisibility(
                                visible = theme.bottomGradStrength > 0,
                                enter = expandVertically(tween(240, easing = FastOutSlowInEasing)) + fadeIn(tween(220)),
                                exit = shrinkVertically(tween(200, easing = FastOutSlowInEasing)) + fadeOut(tween(140))
                            ) {
                                Column(Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
                                    val previewCol = if (theme.bottomGradColor != 0) Color(theme.bottomGradColor) else accent
                                    val colorLabel = if (theme.bottomGradColor == 0) (if (s.isEn) "Auto · Cover" else "Авто · Обложка")
                                        else String.format(Locale.US, "#%06X", theme.bottomGradColor and 0xFFFFFF)
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(Color.White.copy(alpha = 0.05f))
                                            .border(0.6.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(12.dp))
                                            .clickable { showGradColorPicker = true }
                                            .padding(horizontal = 14.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Column(Modifier.weight(1f)) {
                                            Text(if (s.isEn) "Bottom gradient color" else "Цвет нижнего градиента", color = Color.White, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                                            Text(colorLabel, color = Color.White.copy(alpha = 0.56f), fontSize = 11.sp)
                                        }
                                        Box(
                                            Modifier.width(42.dp).height(24.dp).clip(RoundedCornerShape(50))
                                                .background(previewCol)
                                                .border(0.8.dp, Color.White.copy(alpha = 0.25f), RoundedCornerShape(50))
                                        )
                                    }
                                    ToggleRow(
                                        if (s.isEn) "Gradient for lists & EQ" else "Градиент в списках и EQ",
                                        if (s.isEn) "Apply bottom gradient to library, search & equalizer" else "Применять нижний градиент в библиотеке, поиске и EQ",
                                        theme.bottomGradForLists, accent
                                    ) { v -> ThemeStore.update { it.copy(bottomGradForLists = v) } }
                                }
                            }

                            SliderRow(s.coverCorners, "${theme.coverCornerDp.toInt()} dp", theme.coverCornerDp, 8f..34f, accent) { v -> ThemeStore.update { it.copy(coverCornerDp = v) } }
                            SectionLabel(s.waveformStyle)
                            SegmentedChoice(listOf(WaveformStyle.TAPE to s.waveTape, WaveformStyle.STATIC to s.waveStatic), theme.waveformStyle, accent) { w -> ThemeStore.update { it.copy(waveformStyle = w) } }
                            Spacer(Modifier.height(8.dp))
                            ToggleRow(s.showRemTitle, s.showRemSub, theme.showRemaining, accent) { v -> ThemeStore.update { it.copy(showRemaining = v) } }
                            Spacer(Modifier.height(10.dp))
                            Column(
                                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                                    .background(Color.White.copy(alpha = 0.045f))
                                    .border(0.6.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(14.dp))
                                    .padding(horizontal = 14.dp, vertical = 12.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    IconLyrics(accent, 16.dp)
                                    Text(
                                        if (s.isEn) "Lyrics (Spicy Lyrics)" else "Текст песен (Spicy Lyrics)",
                                        color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold
                                    )
                                }
                                Spacer(Modifier.height(6.dp))
                                ToggleRow(
                                    if (s.isEn) "Online syllable sync" else "Авто-поиск послоговых текстов",
                                    if (s.isEn) "Auto-fetch Apple / LyricsPlus timings & cache offline" else "Подтягивает послоговый синк онлайн и кэширует офлайн",
                                    theme.lyricsOnlineRich, accent
                                ) { v -> ThemeStore.update { it.copy(lyricsOnlineRich = v) } }
                                ToggleRow(
                                    if (s.isEn) "Blur inactive lines" else "Размытие неактивных строк",
                                    if (s.isEn) "Depth-of-field blur (clears when scrolling)" else "Эффект глубины резкости (снимается при скролле)",
                                    theme.lyricsBlurInactive, accent
                                ) { v -> ThemeStore.update { it.copy(lyricsBlurInactive = v) } }
                                ToggleRow(
                                    if (s.isEn) "Cascade scroll wave" else "Каскадная прокрутка (лесенкой)",
                                    if (s.isEn) "Poweramp-style elastic wave on line transitions" else "Плавное подтягивание строк волной как в Poweramp",
                                    theme.lyricsCascadeScroll, accent
                                ) { v -> ThemeStore.update { it.copy(lyricsCascadeScroll = v) } }
                                ToggleRow(
                                    if (s.isEn) "Dynamic fluid background" else "Динамический фон текста",
                                    if (s.isEn) "Slowly rotating blurred artwork behind lyrics" else "Живой переливающийся фон из обложки за текстом",
                                    theme.lyricsFluidBg, accent
                                ) { v -> ThemeStore.update { it.copy(lyricsFluidBg = v) } }
                                SliderRow(
                                    if (s.isEn) "Lyrics sync offset" else "Сдвиг синхронизации текста",
                                    if (theme.lyricsOffsetMs == 0) "0 ms" else String.format(Locale.US, "%+d ms", theme.lyricsOffsetMs),
                                    theme.lyricsOffsetMs.toFloat(), -400f..400f, accent
                                ) { v ->
                                    val snapped = if (kotlin.math.abs(v) < 16f) 0 else (v / 10f).roundToInt() * 10
                                    ThemeStore.update { it.copy(lyricsOffsetMs = snapped.coerceIn(-400, 400)) }
                                }
                                Spacer(Modifier.height(4.dp))
                                SectionLabel(if (s.isEn) "Lyrics font size" else "Размер шрифта текста")
                                SegmentedChoice(
                                    listOf(
                                        LyricsFontSize.COMPACT to (if (s.isEn) "Compact" else "Компакт"),
                                        LyricsFontSize.STANDARD to (if (s.isEn) "Standard" else "Стандарт"),
                                        LyricsFontSize.LARGE to (if (s.isEn) "Large" else "Крупный")
                                    ),
                                    theme.lyricsFontSize, accent
                                ) { sz -> ThemeStore.update { it.copy(lyricsFontSize = sz) } }
                                Spacer(Modifier.height(8.dp))
                                ToggleRow(
                                    if (s.isEn) "Word-by-word breakdown" else "Пословный разбор при переводе",
                                    if (s.isEn) "Show phrase gloss cards under the active line" else "Карточки оригинал/перевод под активной строкой",
                                    theme.lyricsWordBreakdown, accent
                                ) { v -> ThemeStore.update { it.copy(lyricsWordBreakdown = v) } }
                                Spacer(Modifier.height(4.dp))
                                SectionLabel(if (s.isEn) "AI translation language" else "Язык AI-перевода")
                                SegmentedChoice(
                                    listOf(
                                        LyricsTranslateLang.AUTO to (if (s.isEn) "Auto" else "Авто"),
                                        LyricsTranslateLang.RU to "Русский",
                                        LyricsTranslateLang.EN to "English"
                                    ),
                                    theme.lyricsTranslateLang, accent
                                ) { lg -> ThemeStore.update { it.copy(lyricsTranslateLang = lg) } }
                                Spacer(Modifier.height(10.dp))
                                val lyrCtx = LocalContext.current
                                var showSpicyKey by remember { mutableStateOf(false) }
                                val lyrFieldColors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = accent, unfocusedBorderColor = Color.White.copy(alpha = 0.18f),
                                    focusedTextColor = Color.White, unfocusedTextColor = Color.White, cursorColor = accent,
                                    focusedContainerColor = Color.White.copy(alpha = 0.05f), unfocusedContainerColor = Color.White.copy(alpha = 0.03f)
                                )
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text(
                                        if (s.isEn) "Spicy Lyrics Key (Community)" else "Ключ Spicy Lyrics (Community)",
                                        color = Color.White.copy(alpha = 0.72f), fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        if (s.isEn) "Get free key →" else "Получить ключ →",
                                        color = accent, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                                        modifier = Modifier.clickable {
                                            runCatching { lyrCtx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://developers.spicylyrics.org/"))) }
                                        }
                                    )
                                }
                                Spacer(Modifier.height(5.dp))
                                OutlinedTextField(
                                    value = theme.spicyLyricsKey,
                                    onValueChange = { v ->
                                        val clean = v.trim()
                                        ThemeStore.update { it.copy(spicyLyricsKey = clean) }
                                        if (clean.length >= 12) LyricsLoader.clearAllMisses(lyrCtx)
                                    },
                                    placeholder = { Text("sl_sk_... / sl_pk_...", color = Color.White.copy(alpha = 0.35f), fontSize = 12.sp) },
                                    singleLine = true,
                                    visualTransformation = if (showSpicyKey) VisualTransformation.None else PasswordVisualTransformation(),
                                    trailingIcon = {
                                        Text(
                                            if (showSpicyKey) s.hide else s.show,
                                            color = accent, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                                            modifier = Modifier.clickable { showSpicyKey = !showSpicyKey }.padding(horizontal = 8.dp)
                                        )
                                    },
                                    shape = RoundedCornerShape(12.dp),
                                    colors = lyrFieldColors,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                                TextButton(onClick = { ThemeStore.reset() }) { Text(s.resetTheme, color = Color.White.copy(alpha = 0.65f)) }
                            }
                        }
                        2 -> AiDjSettingsTab(st, accent)
                        3 -> LastFmSettingsTab(accent)
                        else -> ConnectSettingsTab(st, accent)
                    }
                }
            }
        }
    }
    if (showGradColorPicker) {
        BottomGradientColorDialog(
            initialArgb = theme.bottomGradColor,
            fallbackCoverColor = accent,
            accent = accent,
            onSelect = { argb -> ThemeStore.update { it.copy(bottomGradColor = argb) } },
            onDismiss = { showGradColorPicker = false }
        )
    }
}

@Composable
private fun AiDjSettingsTab(st: DjUiState, accent: Color) {
    val s = LocalStrings.current
    val cfg by AiDjStore.config.collectAsState()
    val aiUi by AiDjController.uiState.collectAsState()
    val ctx = LocalContext.current

    var showKeys by remember { mutableStateOf(false) }
    var showAdvanced by remember { mutableStateOf(false) }

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = accent, unfocusedBorderColor = Color.White.copy(alpha = 0.18f),
        focusedTextColor = Color.White, unfocusedTextColor = Color.White, cursorColor = accent,
        focusedContainerColor = Color.White.copy(alpha = 0.05f), unfocusedContainerColor = Color.White.copy(alpha = 0.03f)
    )
    val keyVisual = if (showKeys) VisualTransformation.None else PasswordVisualTransformation()

    ToggleRow(s.aiDjToggleTitle, s.aiDjToggleSub, cfg.enabled, accent) { on ->
        AiDjStore.update { it.copy(enabled = on) }
        if (!on) AiDjController.stopSpeaking()
    }

    Spacer(Modifier.height(10.dp))

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Text(s.studioKeys, color = Color.White.copy(alpha = 0.65f), fontSize = 12.sp, fontWeight = FontWeight.Medium)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                if (showKeys) s.hide else s.show,
                color = Color.White.copy(alpha = 0.7f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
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
        placeholder = { Text(s.key2Hint, color = Color.White.copy(alpha = 0.35f), fontSize = 12.sp) },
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
            placeholder = { Text(s.customPromptHint, color = Color.White.copy(alpha = 0.38f), fontSize = 12.sp) },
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
                        items(voices) { ev ->
                            val sel = active == ev
                            Column(Modifier.clip(RoundedCornerShape(12.dp)).background(if (sel) accent else Color.White.copy(alpha = 0.07f)).clickable { AiDjStore.update { it.copy(edgeVoice = ev) } }.padding(horizontal = 13.dp, vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(ev.displayName, color = if (sel) Color(0xFF0A0B0F) else Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                Text(ev.hint(s.isEn), color = if (sel) Color(0xFF0A0B0F).copy(alpha = 0.72f) else Color.White.copy(alpha = 0.55f), fontSize = 10.sp)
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
                items(GeminiVoice.entries) { v ->
                    val sel = cfg.voice == v
                    Column(
                        modifier = Modifier.clip(RoundedCornerShape(12.dp))
                            .background(if (sel) accent else Color.White.copy(alpha = 0.07f))
                            .clickable { AiDjStore.update { it.copy(voice = v) } }
                            .padding(horizontal = 13.dp, vertical = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(v.apiName, color = if (sel) Color(0xFF0A0B0F) else Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        Text(s.voiceHint(v), color = if (sel) Color(0xFF0A0B0F).copy(alpha = 0.72f) else Color.White.copy(alpha = 0.55f), fontSize = 10.sp)
                    }
                }
            }
        }
    }

    val nextSoon = st.tracksSinceLastDj + 1 >= st.nextDjTarget
    Spacer(Modifier.height(6.dp))
    Text(
        text = if (s.isEn) {
            "On-air & auto vibe shift: 4–10 tracks · now ${st.tracksSinceLastDj} / ${st.nextDjTarget}" +
                if (nextSoon) " · next transition!" else ""
        } else {
            "Эфир и смена вайба: 4–10 треков · сейчас ${st.tracksSinceLastDj} / ${st.nextDjTarget}" +
                if (nextSoon) " · на следующем переходе!" else ""
        },
        color = if (nextSoon && cfg.enabled) accent else Color.White.copy(alpha = 0.62f),
        fontSize = 11.5.sp,
        fontWeight = if (nextSoon) FontWeight.SemiBold else FontWeight.Normal,
        modifier = Modifier.padding(bottom = 6.dp)
    )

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
        color = Color.White.copy(alpha = 0.58f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.clickable { showAdvanced = !showAdvanced }.padding(vertical = 6.dp)
    )
    AnimatedVisibility(
        visible = showAdvanced,
        enter = expandVertically(tween(240, easing = FastOutSlowInEasing)) + fadeIn(tween(220)),
        exit = shrinkVertically(tween(200, easing = FastOutSlowInEasing)) + fadeOut(tween(140))
    ) {
        Column(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
            SegmentedChoice(GeminiTextModel.entries.map { it to it.label }, cfg.textModel, accent) { m ->
                AiDjStore.update { it.copy(textModel = m) }
            }
            Spacer(Modifier.height(8.dp))
            SegmentedChoice(GeminiTtsModel.entries.map { it to it.label }, cfg.ttsModel, accent) { m ->
                AiDjStore.update { it.copy(ttsModel = m) }
            }
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = cfg.baseUrl,
                onValueChange = { v -> AiDjStore.update { it.copy(baseUrl = v) } },
                label = { Text(s.proxyUrlLabel, fontSize = 12.sp) },
                placeholder = { Text("https://generativelanguage.googleapis.com", color = Color.White.copy(alpha = 0.35f), fontSize = 11.sp) },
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
        Text("${s.lastBroadcast}: ${aiUi.lastEngine}", color = Color.White.copy(alpha = 0.52f), fontSize = 11.sp, lineHeight = 15.sp)
    }

    Spacer(Modifier.height(12.dp))
    RadioSettingsCard(st, accent)

    Spacer(Modifier.height(10.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Button(
            onClick = { AiDjController.speakLive(st.current, st.next, isVibeShift = false, isTest = true) },
            enabled = !aiUi.isLiveLoading,
            modifier = Modifier.weight(1f),
            colors = ButtonDefaults.buttonColors(containerColor = accent)
        ) {
            if (aiUi.isLiveLoading) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = Color(0xFF0A0B0F))
                Spacer(Modifier.width(8.dp))
                Text(s.generating, color = Color(0xFF0A0B0F), fontWeight = FontWeight.Bold)
            } else {
                Text(s.testOnAir, color = Color(0xFF0A0B0F), fontWeight = FontWeight.Bold)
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
private fun LastFmSettingsTab(accent: Color) {
    val s = LocalStrings.current
    val lfm by LastFmStore.state.collectAsState()
    val ctx = LocalContext.current
    var userInput by remember(lfm.username) { mutableStateOf(lfm.username) }
    var keyInput by remember(lfm.apiKey) { mutableStateOf(lfm.apiKey) }
    var editingCreds by remember { mutableStateOf(false) }
    var showAccountMenu by remember { mutableStateOf(false) }

    LaunchedEffect(lfm.profile?.syncedAtMs) {
        if (lfm.profile != null) editingCreds = false
    }

    val isConnectedView = lfm.profile != null && !editingCreds

    AnimatedContent(
        targetState = isConnectedView,
        transitionSpec = {
            (fadeIn(tween(260)) + slideInVertically(tween(260)) { it / 14 }) togetherWith
                (fadeOut(tween(160)) + slideOutVertically(tween(180)) { -it / 14 }) using
                SizeTransform(clip = false) { _, _ -> spring(dampingRatio = 0.86f, stiffness = Spring.StiffnessMediumLow) }
        },
        label = "lfmView"
    ) { connected ->
        if (connected && lfm.profile != null) {
            val prof = lfm.profile!!
            val nf = remember { NumberFormat.getIntegerInstance(Locale.US) }
            val syncStr = remember(prof.syncedAtMs) {
                SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()).format(Date(prof.syncedAtMs))
            }
            val chevRot by animateFloatAsState(if (showAccountMenu) 180f else 0f, tween(240), label = "chev")

            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                val avShape = RoundedCornerShape(26.dp)
                Box(
                    modifier = Modifier.size(152.dp).shadow(16.dp, avShape)
                        .clip(avShape).background(accent.copy(alpha = 0.16f))
                        .border(1.dp, Color.White.copy(alpha = 0.12f), avShape),
                    contentAlignment = Alignment.Center
                ) {
                    val av = lfm.avatar
                    if (av != null) {
                        Image(av, "Last.fm Avatar", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    } else {
                        Text(prof.username.take(1).uppercase(), color = accent, fontSize = 52.sp, fontWeight = FontWeight.Black)
                    }
                }

                Spacer(Modifier.height(14.dp))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.clip(RoundedCornerShape(50))
                        .clickable { showAccountMenu = !showAccountMenu }
                        .padding(horizontal = 10.dp, vertical = 2.dp)
                ) {
                    Text(prof.username, color = accent, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    Box(
                        modifier = Modifier.size(28.dp).clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.10f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Box(Modifier.graphicsLayer { rotationZ = chevRot }) {
                            IconChevronDown(Color.White.copy(alpha = 0.88f), 15.dp)
                        }
                    }
                }
                Text("${s.lfmUpdatedPrefix}$syncStr", color = Color.White.copy(alpha = 0.56f), fontSize = 12.sp)

                AnimatedVisibility(
                    visible = showAccountMenu,
                    enter = expandVertically(tween(240, easing = FastOutSlowInEasing)) + fadeIn(tween(220)),
                    exit = shrinkVertically(tween(200, easing = FastOutSlowInEasing)) + fadeOut(tween(150))
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(top = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { showAccountMenu = false; editingCreds = true },
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                        ) { Text(s.lfmKeyBtn, color = Color.White, fontSize = 12.sp, maxLines = 1) }

                        OutlinedButton(
                            onClick = {
                                showAccountMenu = false
                                runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.last.fm/user/${prof.username}"))) }
                            },
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                        ) { Text(s.lfmProfileBtn, color = Color.White, fontSize = 12.sp, maxLines = 1) }

                        OutlinedButton(
                            onClick = { showAccountMenu = false; LastFmStore.disconnect(); userInput = ""; keyInput = "" },
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                        ) { Text(s.lfmLogoutBtn, color = Color(0xFFF87171), fontSize = 12.sp, maxLines = 1) }
                    }
                }

                Spacer(Modifier.height(14.dp))

                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    StatChip(nf.format(prof.totalScrobbles)) { IconPlayOutline(Color.White.copy(alpha = 0.85f), 15.dp) }
                    if (prof.artistCount > 0L) StatChip(nf.format(prof.artistCount)) { IconMic(Color.White.copy(alpha = 0.85f), 15.dp) }
                    if (prof.albumCount > 0L) StatChip(nf.format(prof.albumCount)) { IconAlbum(Color.White.copy(alpha = 0.85f), 15.dp) }
                    if (prof.trackCount > 0L) StatChip(nf.format(prof.trackCount)) { IconMusicNote(Color.White.copy(alpha = 0.85f), 15.dp) }
                }

                Spacer(Modifier.height(14.dp))

                Button(
                    onClick = { LastFmStore.sync(lfm.username, lfm.apiKey) },
                    enabled = !lfm.isSyncing,
                    shape = RoundedCornerShape(50),
                    colors = ButtonDefaults.buttonColors(containerColor = accent.copy(alpha = 0.22f)),
                    contentPadding = PaddingValues(horizontal = 24.dp, vertical = 10.dp)
                ) {
                    if (lfm.isSyncing) {
                        CircularProgressIndicator(modifier = Modifier.size(15.dp), strokeWidth = 2.dp, color = accent)
                        Spacer(Modifier.width(8.dp))
                        Text(s.lfmUpdating, color = accent, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    } else {
                        Text(s.lfmRefreshHistory, color = accent, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                }

                lfm.error?.let { err ->
                    Spacer(Modifier.height(6.dp))
                    Text(err, color = Color(0xFFF87171), fontSize = 12.sp)
                }

                Spacer(Modifier.height(14.dp))
                LastFmScrobbleSection(accent)
                Spacer(Modifier.height(12.dp))

                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                        .background(Color.White.copy(alpha = 0.045f))
                        .border(0.6.dp, Color.White.copy(alpha = 0.09f), RoundedCornerShape(14.dp))
                        .padding(14.dp)
                ) {
                    val topList = prof.topArtistsMonth.ifEmpty { prof.topArtistsOverall }
                    if (topList.isNotEmpty()) {
                        Text(
                            if (prof.topArtistsMonth.isNotEmpty()) s.lfmTopMonth else s.lfmTopAll,
                            color = Color.White.copy(alpha = 0.55f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold
                        )
                        Spacer(Modifier.height(3.dp))
                        Text(
                            topList.take(6).joinToString(" · ") { "${it.name} (${it.plays})" },
                            color = Color.White.copy(alpha = 0.90f), fontSize = 12.sp, lineHeight = 17.sp
                        )
                    }
                    if (prof.recentTracks.isNotEmpty()) {
                        Spacer(Modifier.height(10.dp))
                        Text(s.lfmRecent, color = Color.White.copy(alpha = 0.55f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(3.dp))
                        prof.recentTracks.take(4).forEach { t ->
                            Text("• ${t.artist} — ${t.title}", color = Color.White.copy(alpha = 0.78f), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        } else {
            Column(Modifier.fillMaxWidth()) {
                Text(s.lfmIntro, color = Color.White.copy(alpha = 0.7f), fontSize = 12.sp, lineHeight = 17.sp)
                Spacer(Modifier.height(12.dp))

                val fieldColors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = accent, unfocusedBorderColor = Color.White.copy(alpha = 0.2f),
                    focusedTextColor = Color.White, unfocusedTextColor = Color.White, cursorColor = accent,
                    focusedContainerColor = Color.White.copy(alpha = 0.05f), unfocusedContainerColor = Color.White.copy(alpha = 0.03f)
                )

                OutlinedTextField(
                    value = userInput, onValueChange = { userInput = it },
                    label = { Text(s.lfmUserLabel, fontSize = 12.sp) },
                    singleLine = true, shape = RoundedCornerShape(12.dp), colors = fieldColors,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = keyInput, onValueChange = { keyInput = it },
                    label = { Text("Last.fm API Key", fontSize = 12.sp) },
                    singleLine = true, shape = RoundedCornerShape(12.dp), colors = fieldColors,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    s.lfmGetKeyArrow,
                    color = accent, fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.clickable {
                        runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.last.fm/api/account/create"))) }
                    }.padding(vertical = 4.dp)
                )

                lfm.error?.let { err ->
                    Spacer(Modifier.height(6.dp))
                    Text(err, color = Color(0xFFF87171), fontSize = 12.sp, fontWeight = FontWeight.Medium)
                }

                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = { LastFmStore.sync(userInput, keyInput) },
                        enabled = !lfm.isSyncing,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = accent)
                    ) {
                        if (lfm.isSyncing) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = Color(0xFF0A0B0F))
                            Spacer(Modifier.width(8.dp))
                            Text(s.lfmLoading, color = Color(0xFF0A0B0F), fontWeight = FontWeight.Bold)
                        } else {
                            Text(s.lfmConnect, color = Color(0xFF0A0B0F), fontWeight = FontWeight.Bold)
                        }
                    }
                    if (lfm.profile != null) {
                        OutlinedButton(onClick = { editingCreds = false }) {
                            Text(s.back, color = Color.White.copy(alpha = 0.85f))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatChip(value: String, icon: @Composable () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        icon()
        Text(value, color = Color.White.copy(alpha = 0.92f), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(text, color = Color.White.copy(alpha = 0.6f), fontSize = 12.sp, fontWeight = FontWeight.Medium)
    Spacer(Modifier.height(6.dp))
}

@Composable
internal fun <T> SegmentedChoice(options: List<Pair<T, String>>, selected: T, accent: Color, onSelect: (T) -> Unit) {
    val selIdx = options.indexOfFirst { it.first == selected }.coerceAtLeast(0)
    BoxWithConstraints(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .background(Color.White.copy(alpha = 0.07f)).padding(3.dp)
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
                    if (sel) Color(0xFF0A0B0F) else Color.White.copy(alpha = 0.78f),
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
private fun ToggleRow(title: String, sub: String, checked: Boolean, accent: Color, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Column(Modifier.weight(1f).padding(end = 10.dp)) {
            Text(title, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Text(sub, color = Color.White.copy(alpha = 0.55f), fontSize = 11.sp)
        }
        Switch(checked = checked, onCheckedChange = onChange, colors = SwitchDefaults.colors(checkedTrackColor = accent, checkedThumbColor = Color(0xFF0A0B0F)))
    }
}

@Composable
private fun SliderRow(title: String, valueText: String, value: Float, range: ClosedFloatingPointRange<Float>, accent: Color, onChange: (Float) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(title, color = Color.White, fontSize = 13.sp)
            Text(valueText, color = accent, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        }
        Slider(value = value, onValueChange = onChange, valueRange = range, colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QueueModalSheet(st: DjUiState, accent: Color, onJump: (Int) -> Unit, onVibe: () -> Unit, onDismiss: () -> Unit) {
    val s = LocalStrings.current
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Color(0xFF11141D), contentColor = Color.White) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text("${s.mixQueueTitle} (${st.queue.size})", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                TextButton(onClick = { onVibe(); onDismiss() }) { IconSparkle(accent, 15.dp); Spacer(Modifier.width(5.dp)); Text(s.newVibeBtn, color = accent, fontWeight = FontWeight.Bold) }
            }
            Spacer(Modifier.height(8.dp))
            val start = (st.queueIndex - 2).coerceAtLeast(0)
            val slice = if (st.queue.isNotEmpty()) st.queue.subList(start, st.queue.size) else emptyList()
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
                itemsIndexed(slice) { offset, tr ->
                    val realIdx = start + offset
                    val isCur = realIdx == st.queueIndex
                    Row(
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                            .background(if (isCur) accent.copy(alpha = 0.16f) else Color.Transparent)
                            .clickable { onJump(realIdx); onDismiss() }.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("${realIdx + 1}", color = if (isCur) accent else Color.White.copy(alpha = 0.4f), fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(30.dp))
                        Column(Modifier.weight(1f)) {
                            Text(tr.title, color = if (isCur) accent else Color.White, fontSize = 14.sp, fontWeight = if (isCur) FontWeight.Bold else FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(tr.artist, color = Color.White.copy(alpha = 0.6f), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (tr.bpm > 0f) Text("${tr.bpm.toInt()} BPM", color = Color.White.copy(alpha = 0.55f), fontSize = 11.sp)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrackInfoSheet(track: Track, spec: String, accent: Color, onOpenLyrics: () -> Unit = {}, onDismiss: () -> Unit) {
    val s = LocalStrings.current
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = Color(0xFF11141D), contentColor = Color.White) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 22.dp).padding(bottom = 28.dp)) {
            Text(track.title, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(track.artist, fontSize = 14.sp, color = Color.White.copy(alpha = 0.65f))
            Spacer(Modifier.height(10.dp))
            Text(spec.ifEmpty { track.fileName }, fontSize = 12.sp, color = accent, fontWeight = FontWeight.SemiBold)
            Text("${s.fileLabel}${track.fileName}", fontSize = 11.sp, color = Color.White.copy(alpha = 0.45f), maxLines = 2, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(16.dp))
            OutlinedButton(
                onClick = onOpenLyrics,
                modifier = Modifier.fillMaxWidth()
            ) {
                IconLyrics(accent, 16.dp)
                Spacer(Modifier.width(8.dp))
                Text(if (s.isEn) "Lyrics / Import .lrc" else "Текст песни / Импорт .lrc", color = Color.White, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}


@Composable
private fun AudioAnalyzerCard(st: DjUiState, accent: Color) {
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    val ana by TrackAnalyzer.state.collectAsState()
    val missing = (st.tracksCount - st.indexedCount).coerceAtLeast(0)

    Column(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .background(Color.White.copy(alpha = 0.05f))
            .border(0.6.dp, if (ana.isRunning) accent.copy(alpha = 0.45f) else Color.White.copy(alpha = 0.10f), RoundedCornerShape(12.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Column(Modifier.weight(1f).padding(end = 10.dp)) {
                Text(
                    if (en) "Built-in Audio Analyzer" else "Встроенный анализ треков",
                    color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold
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
                        missing == 0 && st.tracksCount > 0 ->
                            if (en) "All ${st.tracksCount} tracks analyzed (BPM, key, LUFS, peaks)"
                            else "Все ${st.tracksCount} треков готовы (BPM, ключ, LUFS, волна)"
                        else ->
                            if (en) "Analyzed ${st.indexedCount} / ${st.tracksCount} · background auto-scan"
                            else "Готово ${st.indexedCount} / ${st.tracksCount} · авто-анализ в фоне"
                    },
                    color = if (missing == 0 && st.tracksCount > 0 && !ana.isRunning) accent else Color.White.copy(alpha = 0.62f),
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
                trackColor = Color.White.copy(alpha = 0.12f),
                modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(50))
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Text(
                if (en) "Auto-analyze new tracks" else "Авто-анализ новых треков",
                color = Color.White.copy(alpha = 0.72f), fontSize = 11.5.sp, fontWeight = FontWeight.Medium
            )
            Switch(
                checked = st.autoAnalyze,
                onCheckedChange = { DjEngine.setAutoAnalyze(it) },
                colors = SwitchDefaults.colors(checkedTrackColor = accent, checkedThumbColor = Color(0xFF0A0B0F))
            )
        }
    }
}
