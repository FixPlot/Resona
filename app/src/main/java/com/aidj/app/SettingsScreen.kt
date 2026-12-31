package com.aidj.app

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

enum class SettingsSection {
    AUDIO_OUTPUT, MIXER, LIBRARY, APPEARANCE, APP_ICON, PLUGINS, LYRICS, AI_DJ, RADIO, LOCAL_STATS, LASTFM, PC_CONNECT, APP_SYSTEM
}

private fun sectionTitle(sec: SettingsSection, en: Boolean): String = when (sec) {
    SettingsSection.AUDIO_OUTPUT -> if (en) "Audio & Output" else "Аудио и вывод"
    SettingsSection.MIXER -> if (en) "DJ Mixer & Playback" else "DJ-микшер и плеер"
    SettingsSection.LIBRARY -> if (en) "Library & Analysis" else "Библиотека и анализ"
    SettingsSection.APPEARANCE -> if (en) "Look & Theme" else "Интерфейс и тема"
    SettingsSection.APP_ICON -> if (en) "App Icon & Name" else "Иконка и название"
    SettingsSection.PLUGINS -> if (en) "Plugins & Extensions" else "Плагины и модули"
    SettingsSection.LYRICS -> if (en) "Lyrics" else "Тексты песен"
    SettingsSection.AI_DJ -> if (en) "Voice AI DJ" else "Голосовой AI DJ"
    SettingsSection.RADIO -> if (en) "Discovery Radio" else "Discovery Радио"
    SettingsSection.LOCAL_STATS -> if (en) "Listening Stats" else "Статистика (офлайн)"
    SettingsSection.LASTFM -> "ListenBrainz"
    SettingsSection.PC_CONNECT -> "PC Connect"
    SettingsSection.APP_SYSTEM -> if (en) "Backup & Updates" else "Бэкап и обновления"
}

internal fun settingsRouteLabel(route: AudioOutputRoute, devName: String, en: Boolean): String = when (route) {
    AudioOutputRoute.BLUETOOTH -> if (devName.isNotBlank()) "BT · $devName" else "Bluetooth"
    AudioOutputRoute.WIRED -> if (devName.isNotBlank()) (if (en) "Wired · $devName" else "Провод · $devName") else (if (en) "Wired / USB" else "Проводные / USB")
    AudioOutputRoute.SPEAKER -> if (en) "Speaker" else "Динамик"
}

@Composable
fun SettingsScreenContent(
    st: DjUiState,
    theme: ThemeConfig,
    accent: Color,
    section: SettingsSection?,
    onSelectSection: (SettingsSection?) -> Unit,
    onRescan: () -> Unit,
    onImportIndex: () -> Unit,
    onOpenFolders: () -> Unit,
    onOpenGuide: () -> Unit = {},
    onOpenOnboarding: () -> Unit = {},
    onExportBackup: (includeSecrets: Boolean) -> Unit = {},
    onImportBackup: () -> Unit = {},
    onOpenUpdateSheet: () -> Unit = {},
    onPickIconImage: ((Uri) -> Unit) -> Unit = {},
    onOpenVisualizer: () -> Unit = {},
    onOpenPlayer: () -> Unit = {}
) {
    val rc = LocalResonaColors.current
    val s = LocalStrings.current
    val en = s.isEn
    val ctx = LocalContext.current
    val view = LocalView.current
    var showGradColorPicker by remember { mutableStateOf(false) }
    var showAccentColorPicker by remember { mutableStateOf(false) }

    val isLand = isLandscapeLayout()
    val sectionBody: @Composable (SettingsSection) -> Unit = { cur ->
        if (cur == SettingsSection.LYRICS) {
            Box(Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = 12.dp)) {
                LyricsSettingsPanel(st, theme, accent)
            }
        } else Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberSessionScrollState("settings_${cur.name}"))
                .imePadding()
                .padding(horizontal = 18.dp, vertical = 12.dp)
        ) {
            when (cur) {
                SettingsSection.AUDIO_OUTPUT -> AudioOutputSettingsContent(st, accent)
                SettingsSection.MIXER -> MixerSettingsContent(st, accent)
                SettingsSection.LIBRARY -> LibrarySettingsContent(st, theme, accent, onOpenFolders, onImportIndex, onRescan)
                SettingsSection.APPEARANCE -> AppearanceSettingsContent(theme, accent, { showGradColorPicker = true }, { showAccentColorPicker = true })
                SettingsSection.APP_ICON -> AppIconSettingsContent(accent = accent, onPickGalleryImage = onPickIconImage)
                SettingsSection.PLUGINS -> PluginsSettingsContent(accent = accent)
                SettingsSection.LYRICS -> LyricsSettingsPanel(st, theme, accent)
                SettingsSection.AI_DJ -> AiDjSettingsTab(st, accent)
                SettingsSection.RADIO -> RadioSettingsCard(st, accent)
                SettingsSection.LOCAL_STATS -> LocalStatsScreenContent(
                    st = st,
                    accent = accent,
                    scrollable = false,
                    onPlayTrack = { tr -> PlaybackRouter.playTrackFromLibrary(tr); if (!JamManager.isGuestActive()) AppToast.show("▶ ${tr.title}") }
                )
                SettingsSection.LASTFM -> ListenBrainzSettingsTab(accent)
                SettingsSection.PC_CONNECT -> ConnectSettingsTab(st, accent, onOpenPlayer = onOpenPlayer)
                SettingsSection.APP_SYSTEM -> AppSystemSettingsContent(
                    accent = accent,
                    onExportBackup = onExportBackup,
                    onImportBackup = onImportBackup,
                    onOpenUpdateSheet = onOpenUpdateSheet
                )
            }
            Spacer(Modifier.height(14.dp + LocalMiniPlayerBottomInset.current))
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(rc.surface.copy(alpha = if (rc.isLight) (if (theme.bottomGradStrength > 0 && theme.bottomGradForLists) 0.78f else 0.94f) else if (theme.bottomGradStrength > 0 && theme.bottomGradForLists) 0.50f else 0.84f))
            .statusBarsPadding()
    ) {
        if (isLand) {
            val activeSec = section ?: SettingsSection.AUDIO_OUTPUT
            Row(Modifier.fillMaxSize()) {
                Box(Modifier.weight(0.41f).fillMaxHeight()) {
                    SettingsRootMenu(
                        st = st,
                        theme = theme,
                        accent = accent,
                        selectedSection = activeSec,
                        onOpenGuide = { Haptics.tick(ctx, view); onOpenGuide() },
                        onOpenOnboarding = { Haptics.tick(ctx, view); onOpenOnboarding() },
                        onOpenUpdateSheet = { Haptics.tick(ctx, view); onOpenUpdateSheet() },
                        onOpenVisualizer = { Haptics.tick(ctx, view); onOpenVisualizer() }
                    ) { target ->
                        Haptics.tick(ctx, view)
                        onSelectSection(target)
                    }
                }
                Box(Modifier.fillMaxHeight().width(0.6.dp).background(rc.ink.copy(alpha = 0.09f)))
                Column(Modifier.weight(0.59f).fillMaxHeight()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(sectionTitle(activeSec, en), color = rc.ink, fontSize = 19.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Box(Modifier.fillMaxWidth().height(0.6.dp).background(rc.ink.copy(alpha = 0.08f)))
                    AnimatedContent(
                        targetState = activeSec,
                        transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(120)) },
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        label = "settingsDetailLand"
                    ) { cur -> sectionBody(cur) }
                }
            }
        } else {
            AnimatedContent(
                targetState = section,
                transitionSpec = {
                    val forward = targetState != null && initialState == null
                    if (forward) {
                        (slideInHorizontally(tween(240, easing = FastOutSlowInEasing)) { it / 5 } + fadeIn(tween(210))) togetherWith
                            (slideOutHorizontally(tween(180, easing = FastOutSlowInEasing)) { -it / 10 } +
                                scaleOut(tween(180, easing = FastOutSlowInEasing), targetScale = 0.95f) +
                                fadeOut(tween(125)))
                    } else {
                        (slideInHorizontally(tween(240, easing = FastOutSlowInEasing)) { -it / 10 } +
                            scaleIn(tween(240, easing = FastOutSlowInEasing), initialScale = 0.95f) +
                            fadeIn(tween(210))) togetherWith
                            (slideOutHorizontally(tween(180, easing = FastOutSlowInEasing)) { it / 5 } +
                                fadeOut(tween(120)))
                    }
                },
                modifier = Modifier.fillMaxSize(),
                label = "settingsNav"
            ) { cur ->
                if (cur == null) {
                    SettingsRootMenu(
                        st = st,
                        theme = theme,
                        accent = accent,
                        onOpenGuide = { Haptics.tick(ctx, view); onOpenGuide() },
                        onOpenOnboarding = { Haptics.tick(ctx, view); onOpenOnboarding() },
                        onOpenUpdateSheet = { Haptics.tick(ctx, view); onOpenUpdateSheet() },
                        onOpenVisualizer = { Haptics.tick(ctx, view); onOpenVisualizer() }
                    ) { target ->
                        Haptics.tick(ctx, view)
                        onSelectSection(target)
                    }
                } else {
                    Column(Modifier.fillMaxSize()) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                modifier = Modifier.size(36.dp).clip(CircleShape)
                                    .background(rc.ink.copy(alpha = 0.08f))
                                    .clickable { Haptics.tick(ctx, view); onSelectSection(null) },
                                contentAlignment = Alignment.Center
                            ) { IconBack(rc.ink, 19.dp) }
                            Text(sectionTitle(cur, en), color = rc.ink, fontSize = 19.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Box(Modifier.fillMaxWidth().height(0.6.dp).background(rc.ink.copy(alpha = 0.08f)))
                        sectionBody(cur)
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
    if (showAccentColorPicker) {
        BottomGradientColorDialog(
            initialArgb = theme.customAccentColor,
            fallbackCoverColor = accent,
            accent = accent,
            titleText = if (en) "Accent Color" else "Цвет акцента",
            allowAuto = false,
            onSelect = { argb -> if (argb != 0) ThemeStore.update { it.copy(customAccentColor = argb) } },
            onDismiss = { showAccentColorPicker = false }
        )
    }
}

@Composable
private fun SettingsRootMenu(
    st: DjUiState,
    theme: ThemeConfig,
    accent: Color,
    selectedSection: SettingsSection? = null,
    onOpenGuide: () -> Unit = {},
    onOpenOnboarding: () -> Unit = {},
    onOpenUpdateSheet: () -> Unit = {},
    onOpenVisualizer: () -> Unit = {},
    onOpen: (SettingsSection) -> Unit
) {
    val rc = LocalResonaColors.current
    val s = LocalStrings.current
    val en = s.isEn

    val mixerSub = remember(st.autoMix, st.crossfadeSec, st.mixLengthMode, st.lufsNorm, st.lufsTarget, en) {
        buildString {
            append(if (st.autoMix) "Auto-Mix" else "${st.crossfadeSec.toInt()}s Fade")
            when (st.mixLengthMode) {
                MixLengthMode.CLUB_MID -> append(if (en) " · Club Set" else " · Клубный")
                MixLengthMode.DYNAMIC_AI -> append(if (en) " · AI Set" else " · AI Сет")
                else -> {}
            }
            if (st.lufsNorm) append(" · LUFS ${st.lufsTarget.toInt()}")
        }
    }
    val lookSub = remember(theme.colorMode, theme.bgStyle, theme.waveformStyle, s) {
        buildString {
            append(when (theme.colorMode) { ThemeColorMode.COVER -> s.paletteCover; ThemeColorMode.MATERIAL_YOU -> "Material You"; ThemeColorMode.AMOLED -> "AMOLED"; ThemeColorMode.CUSTOM -> if (en) "Custom" else "Свой цвет"; ThemeColorMode.MONOCHROME -> if (en) "Mono" else "Монохром" })
            append(" · ")
            append(when (theme.bgStyle) { BgStyle.BLUR_COVER -> s.bgBlur; BgStyle.GRADIENT -> s.bgGradient; BgStyle.SOLID -> s.bgSolid })
            append(" · ")
            append(when (theme.waveformStyle) { WaveformStyle.TAPE -> s.waveTape; WaveformStyle.STATIC -> s.waveStatic; WaveformStyle.SQUIGGLY -> if (en) "Squiggly" else "Змейка"; WaveformStyle.MINIMAL -> if (en) "Line" else "Линия" })
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberSessionScrollState("settings_root"))
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Text(if (en) "Settings" else "Настройки", color = rc.ink, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            SettingsVersionBadgeSlot(accent = accent, onOpenUpdateSheet = onOpenUpdateSheet)
        }

        SettingsUpdateBannerSlot(en = en, accent = accent, onOpenUpdateSheet = onOpenUpdateSheet)

        SettingsGroupHeader(if (en) "GENERAL" else "ОСНОВНЫЕ")
        SettingsCategoryGroup {
            SettingsAudioRowSlot(en, accent, selectedSection == SettingsSection.AUDIO_OUTPUT) { onOpen(SettingsSection.AUDIO_OUTPUT) }
            SettingsDivider()
            SettingsMenuRow(sectionTitle(SettingsSection.MIXER, en), mixerSub, accent, active = st.autoMix, selected = selectedSection == SettingsSection.MIXER, icon = { IconCrossfade(accent, 19.dp) }) { onOpen(SettingsSection.MIXER) }
            SettingsDivider()
            SettingsLibraryRowSlot(st.tracksCount, st.indexedCount, en, accent, selectedSection == SettingsSection.LIBRARY) { onOpen(SettingsSection.LIBRARY) }
            SettingsDivider()
            SettingsMenuRow(sectionTitle(SettingsSection.APPEARANCE, en), lookSub, accent, selected = selectedSection == SettingsSection.APPEARANCE, icon = { IconPalette(accent, 19.dp) }) { onOpen(SettingsSection.APPEARANCE) }
            SettingsDivider()
            SettingsVisualizerRowSlot(en, accent, onOpenVisualizer)
            SettingsDivider()
            SettingsLyricsRowSlot(theme, en, accent, selectedSection == SettingsSection.LYRICS) { onOpen(SettingsSection.LYRICS) }
        }

        Spacer(Modifier.height(2.dp))
        SettingsGroupHeader(if (en) "INTEGRATIONS & ONLINE" else "ИНТЕГРАЦИИ И ОНЛАЙН")
        SettingsCategoryGroup {
            SettingsAiDjRowSlot(s, en, accent, selectedSection == SettingsSection.AI_DJ) { onOpen(SettingsSection.AI_DJ) }
            SettingsDivider()
            SettingsRadioRowSlot(en, accent, selectedSection == SettingsSection.RADIO) { onOpen(SettingsSection.RADIO) }
            SettingsDivider()
            SettingsLocalStatsRowSlot(en, accent, selectedSection == SettingsSection.LOCAL_STATS) { onOpen(SettingsSection.LOCAL_STATS) }
            SettingsDivider()
            SettingsLastFmRowSlot(en, accent, selectedSection == SettingsSection.LASTFM) { onOpen(SettingsSection.LASTFM) }
            SettingsDivider()
            SettingsPcConnectRowSlot(en, accent, selectedSection == SettingsSection.PC_CONNECT) { onOpen(SettingsSection.PC_CONNECT) }
        }

        Spacer(Modifier.height(2.dp))
        SettingsGroupHeader(if (en) "APP & BACKUP" else "ПРИЛОЖЕНИЕ И БЭКАП")
        SettingsCategoryGroup {
            SettingsAppSystemRowSlot(en, accent, selectedSection == SettingsSection.APP_SYSTEM) { onOpen(SettingsSection.APP_SYSTEM) }
            SettingsDivider()
            SettingsAppIconRowSlot(en, accent, selectedSection == SettingsSection.APP_ICON) { onOpen(SettingsSection.APP_ICON) }
            SettingsDivider()
            SettingsPluginsRowSlot(en, accent, selectedSection == SettingsSection.PLUGINS) { onOpen(SettingsSection.PLUGINS) }
            SettingsDivider()
            SettingsMenuRow(
                title = if (en) "Interactive Guide" else "Интерактивный гид",
                subtitle = if (en) "Quick walkthrough of gestures & mixer" else "Краткий тур по жестам и функциям плеера",
                accent = accent,
                icon = { IconSparkle(accent, 18.dp) }
            ) { onOpenGuide() }
            SettingsDivider()
            SettingsMenuRow(
                title = if (en) "Setup Wizard" else "Мастер настройки",
                subtitle = if (en) "Permissions, folders & starter presets" else "Доступ к музыке, папки и базовые настройки",
                accent = accent,
                icon = { IconSliders(accent, 18.dp) }
            ) { onOpenOnboarding() }
        }

        Spacer(Modifier.height(6.dp))
        Text(
            text = "C++ Engine v2 · 64-bit DSP · Lookahead Limiter" + if (st.activeOutputSpec.isNotBlank()) "\n${st.activeOutputSpec}" else "",
            color = rc.ink.copy(alpha = 0.36f),
            fontSize = 11.sp,
            lineHeight = 16.sp,
            modifier = Modifier.padding(horizontal = 6.dp)
        )
        Spacer(Modifier.height(4.dp))
        SettingsSocialLinksRow(accent = accent)
        Spacer(Modifier.height(8.dp + LocalMiniPlayerBottomInset.current))
    }
}

@Composable
private fun SettingsVersionBadgeSlot(accent: Color, onOpenUpdateSheet: () -> Unit) {
    val rc = LocalResonaColors.current
    val ctx = LocalContext.current
    val upd by AppUpdater.state.collectAsState()
    val pkgVer = remember(ctx) { runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "" }.getOrDefault("") }
    val versionName = upd.currentVersion.ifBlank { pkgVer }
    if (versionName.isNotBlank()) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .background(if (upd.hasUpdate) accent.copy(alpha = 0.22f) else rc.ink.copy(alpha = 0.08f))
                .border(0.7.dp, if (upd.hasUpdate) accent.copy(alpha = 0.6f) else Color.Transparent, RoundedCornerShape(50))
                .clickable {
                    if (upd.latest == null && !upd.isChecking) AppUpdater.checkNow(ctx, silent = false)
                    onOpenUpdateSheet()
                }
                .padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            if (upd.hasUpdate) Box(Modifier.size(6.dp).clip(CircleShape).background(accent))
            Text("v$versionName", color = accent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun SettingsUpdateBannerSlot(en: Boolean, accent: Color, onOpenUpdateSheet: () -> Unit) {
    val rc = LocalResonaColors.current
    val upd by AppUpdater.state.collectAsState()
    if (upd.hasUpdate && upd.latest != null) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(accent.copy(alpha = 0.15f))
                .border(0.8.dp, accent.copy(alpha = 0.52f), RoundedCornerShape(14.dp))
                .clickable { onOpenUpdateSheet() }
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                Text(
                    if (en) "Update available: ${upd.latest!!.tagName}" else "Доступна Resona ${upd.latest!!.tagName}",
                    color = rc.ink, fontSize = 14.sp, fontWeight = FontWeight.Bold
                )
                Text(
                    if (en) "Tap to see changelog and install APK" else "Нажми, чтобы посмотреть изменения и скачать APK",
                    color = accent, fontSize = 11.5.sp, fontWeight = FontWeight.Medium
                )
            }
            IconChevronRight(accent, 17.dp)
        }
    }
}

@Composable
private fun SettingsAudioRowSlot(en: Boolean, accent: Color, selected: Boolean, onClick: () -> Unit) {
    val rc = LocalResonaColors.current
    val eq by EqStore.config.collectAsState()
    val sub = remember(eq.driver, eq.dvcEnabled, eq.aaudioExclusive) {
        buildString {
            append(if (eq.driver == AudioDriver.AAUDIO) "AAudio 32-bit" else "AudioTrack")
            if (eq.dvcEnabled) append(" · DVC")
            if (eq.aaudioExclusive && eq.driver == AudioDriver.AAUDIO) append(" · Exclusive")
        }
    }
    SettingsMenuRow(sectionTitle(SettingsSection.AUDIO_OUTPUT, en), sub, accent, active = eq.dvcEnabled, selected = selected, icon = { IconSpeaker(accent, 19.dp) }, onClick = onClick)
}

@Composable
private fun SettingsLibraryRowSlot(tracksCount: Int, indexedCount: Int, en: Boolean, accent: Color, selected: Boolean, onClick: () -> Unit) {
    val rc = LocalResonaColors.current
    val libAi by LibraryAiStore.config.collectAsState()
    val ana by TrackAnalyzer.state.collectAsState()
    val sub = when {
        ana.isRunning && ana.isBatch -> if (en) "Analyzing ${ana.done}/${ana.total}..." else "Анализ ${ana.done}/${ana.total}..."
        else -> (if (en) "$tracksCount tracks · BPM: $indexedCount" else "$tracksCount треков · BPM: $indexedCount") +
            if (libAi.hasOwnKey) " · ${libAi.provider.shortLabel}" else ""
    }
    SettingsMenuRow(sectionTitle(SettingsSection.LIBRARY, en), sub, accent, active = ana.isRunning, selected = selected, icon = { IconFolder(accent, 19.dp) }, onClick = onClick)
}

@Composable
private fun SettingsVisualizerRowSlot(en: Boolean, accent: Color, onClick: () -> Unit) {
    val rc = LocalResonaColors.current
    val visCfg by VisualizerStore.config.collectAsState()
    val visPresets by VisualizerStore.presets.collectAsState()
    val activeVis = remember(visCfg.activePresetId, visPresets) { VisualizerStore.activePreset(visCfg, visPresets) }
    val sub = if (visCfg.isActive) {
        val modeLbl = when (visCfg.placement) {
            VisualizerPlacement.BACKGROUND -> if (en) "Backdrop" else "Фон"
            VisualizerPlacement.COVER -> if (en) "Cover" else "Обложка"
            VisualizerPlacement.IMMERSIVE -> if (en) "Stage" else "Экран"
            VisualizerPlacement.OFF -> ""
        }
        "${activeVis.name} · $modeLbl"
    } else (if (en) "Off · OpenGL scenes & .glsl shaders" else "Выкл · OpenGL сцены и .glsl шейдеры")
    SettingsMenuRow(if (en) "Visualizer" else "Визуализатор", sub, accent, active = visCfg.isActive, icon = { IconVisualizer(accent, 19.dp) }, onClick = onClick)
}

@Composable
private fun SettingsLyricsRowSlot(theme: ThemeConfig, en: Boolean, accent: Color, selected: Boolean, onClick: () -> Unit) {
    val rc = LocalResonaColors.current
    val trCfg by LyricsTranslateStore.config.collectAsState()
    val sub = remember(theme.lyricsOnlineRich, theme.lyricsOffsetMs, trCfg.provider, trCfg.autoTranslate, en) {
        buildString {
            append(if (theme.lyricsOnlineRich) "Spicy Lyrics" else if (en) "Local only" else "Только локальные")
            append(" · " + trCfg.provider.shortLabel)
            if (trCfg.autoTranslate) append(if (en) " · Auto-TR" else " · Авто-перевод")
            if (theme.lyricsOffsetMs != 0) append(String.format(Locale.US, " · %+dms", theme.lyricsOffsetMs))
        }
    }
    SettingsMenuRow(sectionTitle(SettingsSection.LYRICS, en), sub, accent, active = theme.lyricsOnlineRich, selected = selected, icon = { IconLyrics(accent, 18.dp) }, onClick = onClick)
}

@Composable
private fun SettingsAiDjRowSlot(s: Strings, en: Boolean, accent: Color, selected: Boolean, onClick: () -> Unit) {
    val rc = LocalResonaColors.current
    val ai by AiDjStore.config.collectAsState()
    val sub = if (ai.enabled) (if (en) "On · " else "Вкл · ") + s.personaLabel(ai.persona)
    else (if (en) "Off · Optional AI voice host" else "Выкл · Голосовой ведущий (Deck C)")
    SettingsMenuRow(sectionTitle(SettingsSection.AI_DJ, en), sub, accent, active = ai.enabled, selected = selected, icon = { IconSparkle(accent, 19.dp) }, onClick = onClick)
}

@Composable
private fun SettingsRadioRowSlot(en: Boolean, accent: Color, selected: Boolean, onClick: () -> Unit) {
    val rc = LocalResonaColors.current
    val radio by RadioStore.config.collectAsState()
    val plSt by PluginManager.state.collectAsState()
    val hasPlugin = remember(plSt.installed) { plSt.installed.any { it.enabled && ResonaPluginContract.CAP_RADIO_ENGINE in it.capabilities } }
    val sub = when {
        !hasPlugin -> if (en) "Plugin module · Tap to install" else "Отдельный плагин · Нажми для установки"
        radio.mode == RadioMode.MIX -> if (en) "Mix 1:${radio.mixEveryN}" else "Микс 1:${radio.mixEveryN}"
        radio.mode == RadioMode.ONLY -> if (en) "Radio Only" else "Только радио"
        else -> if (en) "Off · Similar tracks stream" else "Выкл · Поток похожих треков"
    }
    SettingsMenuRow(sectionTitle(SettingsSection.RADIO, en), sub, accent, active = hasPlugin && radio.mode != RadioMode.OFF, selected = selected, icon = { IconRadio(accent, 19.dp) }, onClick = onClick)
}

@Composable
private fun SettingsLocalStatsRowSlot(en: Boolean, accent: Color, selected: Boolean, onClick: () -> Unit) {
    val rc = LocalResonaColors.current
    val localHist by LocalStatsStore.events.collectAsState()
    val sub = if (localHist.isNotEmpty()) {
        if (en) "${localHist.size} plays · charts & history" else "${localHist.size} просл. · графики и хронология"
    } else (if (en) "Offline history, charts & BPM stats" else "Офлайн-история, графики и итоги месяца")
    SettingsMenuRow(sectionTitle(SettingsSection.LOCAL_STATS, en), sub, accent, active = localHist.isNotEmpty(), selected = selected, icon = { IconEqBars(accent, 19.dp) }, onClick = onClick)
}

@Composable
private fun SettingsLastFmRowSlot(en: Boolean, accent: Color, selected: Boolean, onClick: () -> Unit) {
    val rc = LocalResonaColors.current
    val lfm by LastFmStore.state.collectAsState()
    val sub = if (lfm.profile != null) {
        "@${lfm.profile!!.username}" + if (lfm.isScrobbleAuthorized && lfm.scrobbleEnabled) (if (en) " · Scrobbling" else " · Скробблинг") else ""
    } else (if (en) "Not connected" else "Не подключено")
    SettingsMenuRow(sectionTitle(SettingsSection.LASTFM, en), sub, accent, active = lfm.profile != null, selected = selected, icon = { IconMusicNote(accent, 19.dp) }, onClick = onClick)
}

@Composable
private fun SettingsPcConnectRowSlot(en: Boolean, accent: Color, selected: Boolean, onClick: () -> Unit) {
    val rc = LocalResonaColors.current
    val conn by PhoneConnectManager.state.collectAsState()
    val sub = when {
        conn.pcConnected -> conn.pcState.deviceName
        conn.serverRunning -> "${conn.localIp}:${PhoneConnectManager.PHONE_HTTP_PORT}"
        else -> if (en) "Off · Wi-Fi sync & remote" else "Выкл · Стриминг и пульт ПК"
    }
    SettingsMenuRow(sectionTitle(SettingsSection.PC_CONNECT, en), sub, accent, active = conn.pcConnected || conn.serverRunning, selected = selected, icon = { IconLaptop(accent, 19.dp) }, onClick = onClick)
}

@Composable
private fun SettingsAppSystemRowSlot(en: Boolean, accent: Color, selected: Boolean, onClick: () -> Unit) {
    val rc = LocalResonaColors.current
    val upd by AppUpdater.state.collectAsState()
    val sub = when {
        upd.hasUpdate && upd.latest != null -> if (en) "New version ${upd.latest!!.tagName} · Backup .resona" else "Новое обновление ${upd.latest!!.tagName} · Бэкап"
        else -> if (en) "Full .resona backup & GitHub updates" else "Бэкап в один файл и обновления с GitHub"
    }
    SettingsMenuRow(sectionTitle(SettingsSection.APP_SYSTEM, en), sub, accent, active = upd.hasUpdate, selected = selected, icon = { IconRefresh(accent, 18.dp) }, onClick = onClick)
}

@Composable
private fun SettingsAppIconRowSlot(en: Boolean, accent: Color, selected: Boolean, onClick: () -> Unit) {
    val rc = LocalResonaColors.current
    val appId by AppIconManager.state.collectAsState()
    SettingsMenuRow(
        title = sectionTitle(SettingsSection.APP_ICON, en),
        subtitle = "${appId.name.label} · ${if (en) appId.icon.en else appId.icon.ru}",
        accent = accent,
        active = appId.icon != AppIconStyle.CLASSIC || appId.name != AppLauncherName.RESONA,
        selected = selected,
        icon = { IconPhoneDevice(accent, 19.dp) },
        onClick = onClick
    )
}

@Composable
private fun SettingsPluginsRowSlot(en: Boolean, accent: Color, selected: Boolean, onClick: () -> Unit) {
    val rc = LocalResonaColors.current
    val plugSt by PluginManager.state.collectAsState()
    val sub = if (plugSt.installed.isNotEmpty()) {
        val onCnt = plugSt.installed.count { it.enabled }
        if (en) "$onCnt / ${plugSt.installed.size} active · companion APKs" else "Активно: $onCnt из ${plugSt.installed.size} · модули"
    } else {
        if (en) "Download AI modules & companion APKs" else "Скачать AI-модули и дополнения (.apk)"
    }
    SettingsMenuRow(
        title = sectionTitle(SettingsSection.PLUGINS, en),
        subtitle = sub,
        accent = accent,
        active = plugSt.installed.any { it.enabled },
        selected = selected,
        icon = { IconPlugin(accent, 19.dp) },
        onClick = onClick
    )
}

@Composable
private fun SettingsGroupHeader(title: String) {
    val rc = LocalResonaColors.current
    Text(
        text = title,
        color = rc.ink.copy(alpha = 0.48f),
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 1.0.sp,
        modifier = Modifier.padding(start = 6.dp, top = 4.dp)
    )
}

@Composable
private fun SettingsCategoryGroup(content: @Composable ColumnScope.() -> Unit) {
    val rc = LocalResonaColors.current
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
            .background(rc.cardBg)
            .border(0.6.dp, rc.cardBorder, RoundedCornerShape(16.dp)),
        content = content
    )
}

@Composable
private fun SettingsDivider() {
    val rc = LocalResonaColors.current
    Box(Modifier.fillMaxWidth().padding(start = 60.dp).height(0.6.dp).background(rc.ink.copy(alpha = 0.07f)))
}

@Composable
private fun SettingsMenuRow(
    title: String,
    subtitle: String,
    accent: Color,
    active: Boolean = false,
    selected: Boolean = false,
    icon: @Composable () -> Unit,
    onClick: () -> Unit
) {
    val rc = LocalResonaColors.current
    Row(
        modifier = Modifier.fillMaxWidth()
            .background(if (selected) accent.copy(alpha = 0.14f) else Color.Transparent)
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier.size(36.dp).clip(RoundedCornerShape(10.dp))
                .background(accent.copy(alpha = if (active) 0.18f else 0.10f)),
            contentAlignment = Alignment.Center
        ) { icon() }
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(title, color = rc.ink, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (active) Box(Modifier.size(6.dp).clip(CircleShape).background(accent))
            }
            Text(subtitle, color = rc.ink.copy(alpha = 0.56f), fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        IconChevronRight(rc.ink.copy(alpha = 0.42f), 16.dp)
    }
}

@Composable
private fun AppearanceSettingsContent(theme: ThemeConfig, accent: Color, onOpenColorPicker: () -> Unit, onOpenAccentPicker: () -> Unit) {
    val rc = LocalResonaColors.current
    val s = LocalStrings.current
    val en = s.isEn
    val ctx = LocalContext.current
    val view = LocalView.current
    val customFontName by CustomLyricsFontStore.fontName.collectAsState()
    val fontPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            CustomLyricsFontStore.installFromUri(ctx, uri)
                .onSuccess { name ->
                    ThemeStore.update { it.copy(lyricsFontFamily = LyricsFontFamily.CUSTOM, applyFontToUi = true) }
                    AppToast.show(if (en) "Font installed: $name" else "Шрифт установлен: $name")
                }
                .onFailure { err -> AppToast.show(err.message ?: (if (en) "Invalid font" else "Неверный файл шрифта"), isError = true) }
        }
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SettingsCard(if (s.isEn) "Theme & Background" else "Тема и фон") {
            SectionLabel(s.appLanguage)
            SegmentedChoice(listOf(AppLanguage.RU to "Русский", AppLanguage.EN to "English"), theme.appLanguage, accent) { lang -> ThemeStore.update { it.copy(appLanguage = lang) } }
            Spacer(Modifier.height(10.dp))
            SectionLabel(if (en) "Appearance" else "Тема оформления")
            SegmentedChoice(
                listOf(
                    AppThemeMode.DARK to (if (en) "Dark" else "Тёмная"),
                    AppThemeMode.LIGHT to (if (en) "Light" else "Светлая"),
                    AppThemeMode.SYSTEM to (if (en) "System" else "Система")
                ),
                theme.themeMode, accent
            ) { tm -> ThemeStore.update { it.copy(themeMode = tm) } }
            Spacer(Modifier.height(10.dp))
            SectionLabel(s.colorPalette)
            SegmentedChoice(
                listOf(
                    ThemeColorMode.COVER to s.paletteCover,
                    ThemeColorMode.MATERIAL_YOU to "System",
                    ThemeColorMode.AMOLED to "AMOLED",
                    ThemeColorMode.CUSTOM to (if (en) "Custom" else "Свой"),
                    ThemeColorMode.MONOCHROME to (if (en) "Mono" else "Моно")
                ),
                theme.colorMode, accent
            ) { m -> ThemeStore.update { it.copy(colorMode = m) } }
            AnimatedVisibility(visible = theme.colorMode == ThemeColorMode.CUSTOM) {
                val accPreview = Color(if (theme.customAccentColor != 0) theme.customAccentColor else 0xFF6366F1.toInt())
                val accHex = String.format(Locale.US, "#%06X", theme.customAccentColor and 0xFFFFFF)
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(12.dp))
                        .background(rc.ink.copy(alpha = 0.05f)).border(0.6.dp, rc.ink.copy(alpha = 0.10f), RoundedCornerShape(12.dp))
                        .clickable { Haptics.tick(ctx, view); onOpenAccentPicker() }.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(if (en) "Accent color" else "Цвет акцента", color = rc.ink, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                        Text(accHex, color = rc.ink.copy(alpha = 0.56f), fontSize = 11.sp)
                    }
                    Box(Modifier.width(40.dp).height(22.dp).clip(RoundedCornerShape(50)).background(accPreview).border(0.8.dp, rc.ink.copy(alpha = 0.25f), RoundedCornerShape(50)))
                }
            }
            Spacer(Modifier.height(10.dp))
            SectionLabel(s.bgStyle)
            SegmentedChoice(listOf(BgStyle.BLUR_COVER to s.bgBlur, BgStyle.GRADIENT to s.bgGradient, BgStyle.SOLID to (if (rc.isLight) (if (en) "Solid" else "Сплошной") else s.bgSolid)), theme.bgStyle, accent) { b -> ThemeStore.update { it.copy(bgStyle = b) } }

            AnimatedVisibility(visible = theme.bgStyle == BgStyle.BLUR_COVER) {
                Column(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                    SliderRow(if (s.isEn) "Background Blur" else "Размытие фона", "${theme.bgBlurLevel}", theme.bgBlurLevel.toFloat(), 1f..10f, accent) { v -> ThemeStore.update { it.copy(bgBlurLevel = v.roundToInt().coerceIn(1, 10)) } }
                    SliderRow(if (s.isEn) "Background Details" else "Детализация фона", "${theme.bgDetails}", theme.bgDetails.toFloat(), 1f..10f, accent) { v -> ThemeStore.update { it.copy(bgDetails = v.roundToInt().coerceIn(1, 10)) } }
                    SliderRow(if (s.isEn) "Background Intensity" else "Яркость фона", "${(theme.bgIntensity * 100).roundToInt()}%", theme.bgIntensity, 0.25f..1.25f, accent) { v -> ThemeStore.update { it.copy(bgIntensity = v) } }
                    SliderRow(if (s.isEn) "Background Saturation" else "Насыщенность фона", "${(theme.bgSaturation * 100).roundToInt()}%", theme.bgSaturation, 0f..2.0f, accent) { v -> ThemeStore.update { it.copy(bgSaturation = v) } }
                }
            }
            AnimatedVisibility(visible = theme.bgStyle == BgStyle.GRADIENT) {
                Column(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                    SliderRow(s.gradientTint, "${(theme.gradientTint * 100).toInt()}%", theme.gradientTint, 0f..1f, accent) { v -> ThemeStore.update { it.copy(gradientTint = v) } }
                    SliderRow(s.scrimDarkness, "${(theme.scrimDarkness * 100).toInt()}%", theme.scrimDarkness, 0.15f..0.85f, accent) { v -> ThemeStore.update { it.copy(scrimDarkness = v) } }
                    ToggleRow(s.angledGradTitle, s.angledGradSub, theme.gradientAngled, accent) { v -> ThemeStore.update { it.copy(gradientAngled = v) } }
                }
            }
        }

        SettingsCard(if (s.isEn) "Player & Controls" else "Плеер и управление") {
            SliderRow(if (s.isEn) "Bottom gradient" else "Нижний градиент", if (theme.bottomGradStrength == 0) (if (s.isEn) "Off" else "Выкл") else "${theme.bottomGradStrength}", theme.bottomGradStrength.toFloat(), 0f..10f, accent) { v -> ThemeStore.update { it.copy(bottomGradStrength = v.roundToInt().coerceIn(0, 10)) } }
            AnimatedVisibility(visible = theme.bottomGradStrength > 0) {
                Column(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
                    val previewCol = if (theme.bottomGradColor != 0) Color(theme.bottomGradColor) else accent
                    val colorLabel = if (theme.bottomGradColor == 0) (if (s.isEn) "Auto · Cover" else "Авто · Обложка") else String.format(Locale.US, "#%06X", theme.bottomGradColor and 0xFFFFFF)
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(12.dp))
                            .background(rc.ink.copy(alpha = 0.05f)).border(0.6.dp, rc.ink.copy(alpha = 0.10f), RoundedCornerShape(12.dp))
                            .clickable { onOpenColorPicker() }.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(if (s.isEn) "Bottom gradient color" else "Цвет нижнего градиента", color = rc.ink, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                            Text(colorLabel, color = rc.ink.copy(alpha = 0.56f), fontSize = 11.sp)
                        }
                        Box(Modifier.width(40.dp).height(22.dp).clip(RoundedCornerShape(50)).background(previewCol).border(0.8.dp, rc.ink.copy(alpha = 0.25f), RoundedCornerShape(50)))
                    }
                    ToggleRow(if (s.isEn) "Gradient for lists & EQ" else "Градиент в списках и EQ", if (s.isEn) "Apply to library, search & equalizer" else "Применять в библиотеке, поиске и EQ", theme.bottomGradForLists, accent) { v -> ThemeStore.update { it.copy(bottomGradForLists = v) } }
                }
            }
            SectionLabel(if (s.isEn) "Cover style" else "Стиль обложки")
            SegmentedChoice(listOf(CoverStyle.CARD to (if (s.isEn) "Card" else "Карточка"), CoverStyle.FULL_BLEED to (if (s.isEn) "Full-Bleed" else "На весь экран")), theme.coverStyle, accent) { cs -> ThemeStore.update { it.copy(coverStyle = cs) } }
            AnimatedVisibility(visible = theme.coverStyle == CoverStyle.CARD) {
                Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                    SliderRow(s.coverCorners, "${theme.coverCornerDp.toInt()} dp", theme.coverCornerDp, 8f..34f, accent) { v -> ThemeStore.update { it.copy(coverCornerDp = v) } }
                    ToggleRow(if (s.isEn) "Cover beat halo" else "Пульсирующий ореол обложки", if (s.isEn) "Soft glowing aura behind cover art pulsing to the bass" else "Мягкое свечение за обложкой, дышащее в такт басу и ритму", theme.coverPulseHalo, accent) { v -> ThemeStore.update { it.copy(coverPulseHalo = v) } }
                }
            }
            Spacer(Modifier.height(8.dp))
            SectionLabel(s.waveformStyle)
            SegmentedChoice(listOf(WaveformStyle.TAPE to s.waveTape, WaveformStyle.STATIC to (if (s.isEn) "Bars" else "Шкала"), WaveformStyle.SQUIGGLY to (if (s.isEn) "Squiggly" else "Змейка"), WaveformStyle.MINIMAL to (if (s.isEn) "Line" else "Линия")), theme.waveformStyle, accent) { w -> ThemeStore.update { it.copy(waveformStyle = w) } }
            Spacer(Modifier.height(6.dp))
            ToggleRow(s.showRemTitle, s.showRemSub, theme.showRemaining, accent) { v -> ThemeStore.update { it.copy(showRemaining = v) } }
            ToggleRow(
                if (en) "Scrolling track titles" else "Бегущая строка названий",
                if (en) "Smoothly scrolls long track titles instead of cutting off" else "Плавно прокручивает длинные названия треков вместо обрезки",
                theme.marqueeTrackTitle, accent
            ) { v -> ThemeStore.update { it.copy(marqueeTrackTitle = v) } }
            ToggleRow(
                if (s.isEn) "Custom volume bar" else "Кастомная панель громкости",
                if (s.isEn) "Replaces system volume popup inside Resona" else "Заменяет системную полоску внутри плеера на раскрывающуюся пилюлю",
                theme.customVolumeHud,
                accent
            ) { v ->
                ThemeStore.update { it.copy(customVolumeHud = v) }
                if (!v) VolumeHudController.dismiss()
            }
        }

        SettingsCard(if (en) "Font & Typography" else "Шрифт интерфейса") {
            ToggleRow(
                if (en) "Apply font to entire UI" else "Применять шрифт в интерфейсе",
                if (en) "Uses selected font across player, lists & Desk Mode" else "Применяет выбранный шрифт ко всему плееру и Desk Mode",
                theme.applyFontToUi, accent
            ) { v -> ThemeStore.update { it.copy(applyFontToUi = v) } }
            Spacer(Modifier.height(6.dp))
            SectionLabel(if (en) "Font family" else "Гарнитура шрифта")
            SegmentedChoice(
                listOf(
                    LyricsFontFamily.SYSTEM to (if (en) "Bold" else "Стандарт"),
                    LyricsFontFamily.AIRY to (if (en) "Light" else "Лёгкий"),
                    LyricsFontFamily.SERIF to "Serif",
                    LyricsFontFamily.MONO to (if (en) "Mono" else "Моно"),
                    LyricsFontFamily.CUSTOM to (if (en) "Custom" else "Свой")
                ),
                theme.lyricsFontFamily, accent
            ) { ff ->
                ThemeStore.update { it.copy(lyricsFontFamily = ff) }
                if (ff == LyricsFontFamily.CUSTOM && customFontName.isBlank()) fontPicker.launch(arrayOf("*/*"))
            }
            AnimatedVisibility(visible = theme.lyricsFontFamily == LyricsFontFamily.CUSTOM) {
                Row(
                    Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(12.dp))
                        .background(rc.ink.copy(alpha = 0.06f)).border(0.6.dp, accent.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
                        .clickable { Haptics.tick(ctx, view); fontPicker.launch(arrayOf("*/*")) }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(customFontName.ifBlank { if (en) "No font selected" else "Шрифт не выбран" }, color = rc.ink, fontSize = 12.5.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(if (en) "Tap to pick .ttf or .otf file" else "Нажми, чтобы выбрать .ttf или .otf", color = accent, fontSize = 11.sp)
                    }
                    if (customFontName.isNotBlank()) {
                        Box(
                            Modifier.size(28.dp).clip(CircleShape).background(rc.ink.copy(alpha = 0.09f))
                                .clickable { Haptics.tick(ctx, view); CustomLyricsFontStore.clear(ctx); ThemeStore.update { it.copy(lyricsFontFamily = LyricsFontFamily.SYSTEM) } },
                            contentAlignment = Alignment.Center
                        ) { IconClose(Color(0xFFF87171), 12.dp) }
                    }
                }
            }
        }

        PlayerActionsCustomizerCard(theme = theme, accent = accent)

        SettingsCard("Desk Mode") {
            SectionLabel(if (s.isEn) "Clock style" else "Стиль часов")
            SegmentedChoice(
                listOf(
                    DeskClockStyle.CLASSIC to (if (s.isEn) "Classic" else "Классика"),
                    DeskClockStyle.STACKED to (if (s.isEn) "Stacked" else "Двухстрочные"),
                    DeskClockStyle.MINIMAL to (if (s.isEn) "Minimal" else "Минимал")
                ),
                theme.deskClockStyle, accent
            ) { cs -> ThemeStore.update { it.copy(deskClockStyle = cs) } }

            Spacer(Modifier.height(6.dp))
            ToggleRow(
                if (s.isEn) "Show seconds" else "Показывать секунды",
                if (s.isEn) "Displays live seconds next to the clock" else "Показывает секунды рядом с часами",
                theme.deskShowSeconds, accent
            ) { v -> ThemeStore.update { it.copy(deskShowSeconds = v) } }
            ToggleRow(
                if (s.isEn) "Show date" else "Показывать дату",
                if (s.isEn) "Shows weekday and date in Desk Mode" else "Показывает день недели и дату в Desk Mode",
                theme.deskShowDate, accent
            ) { v -> ThemeStore.update { it.copy(deskShowDate = v) } }
        }

        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
            TextButton(onClick = { ThemeStore.reset() }) { Text(s.resetTheme, color = rc.ink.copy(alpha = 0.65f)) }
        }
    }
}

@Composable
private fun SettingsCard(title: String? = null, content: @Composable ColumnScope.() -> Unit) {
    val rc = LocalResonaColors.current
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
            .background(rc.cardBg)
            .border(0.6.dp, rc.cardBorder, RoundedCornerShape(14.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp)
    ) {
        if (!title.isNullOrBlank()) {
            Text(
                text = title.uppercase(Locale.getDefault()),
                color = rc.ink.copy(alpha = 0.46f),
                fontSize = 10.5.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.9.sp,
                modifier = Modifier.padding(bottom = 8.dp)
            )
        }
        content()
    }
}

@Composable
private fun AudioOutputSettingsContent(st: DjUiState, accent: Color) {
    val rc = LocalResonaColors.current
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    val view = LocalView.current
    val cfg by EqStore.config.collectAsState()
    val activeRoute by EqStore.activeRoute.collectAsState()
    val activeDev by EqStore.activeDeviceName.collectAsState()
    val profilesOn by EqStore.deviceProfilesEnabled.collectAsState()
    val dvcHeadroom by AudioProfileManager.dvcHeadroomDb.collectAsState()

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (st.activeOutputSpec.isNotBlank()) {
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                    .background(accent.copy(alpha = 0.12f))
                    .border(0.7.dp, accent.copy(alpha = 0.36f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(accent))
                Text(st.activeOutputSpec + if (cfg.dvcEnabled) " · DVC" else "", color = accent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }

        SettingsCard(if (en) "Driver & Buffer" else "Драйвер и буфер") {
            SectionLabel(if (en) "Audio Output Driver" else "Драйвер вывода звука")
            SegmentedChoice(listOf(AudioDriver.AAUDIO to "AAudio (32-bit)", AudioDriver.AUDIOTRACK to "AudioTrack"), cfg.driver, accent) { drv ->
                if (drv != cfg.driver) { Haptics.snap(ctx, view); EqStore.update { it.copy(driver = drv) }; DjEngine.recreateDecksForAudioConfig() }
            }
            if (cfg.driver == AudioDriver.AAUDIO) {
                Spacer(Modifier.height(6.dp))
                ToggleRow(if (en) "AAudio Exclusive (Direct)" else "AAudio Exclusive (Прямой)", if (en) "Bypasses Android mixer on wired/DAC" else "Обходит системный микшер Android (авто-откат для BT)", cfg.aaudioExclusive, accent) { on ->
                    Haptics.snap(ctx, view); EqStore.update { it.copy(aaudioExclusive = on) }; DjEngine.recreateDecksForAudioConfig()
                }
                Spacer(Modifier.height(4.dp))
                SectionLabel(if (en) "Resampler (Kaiser-Sinc)" else "Ресемплер (Kaiser-Sinc)")
                SegmentedChoice(listOf(ResamplerQuality.STANDARD to "Standard (32t)", ResamplerQuality.SOX_HIGH to "SoX High (64t)"), cfg.resamplerQuality, accent) { q ->
                    if (q != cfg.resamplerQuality) { Haptics.snap(ctx, view); EqStore.update { it.copy(resamplerQuality = q) }; DjEngine.recreateDecksForAudioConfig() }
                }
                Spacer(Modifier.height(8.dp))
                SectionLabel(if (en) "Output Sample Rate" else "Частота вывода")
                SegmentedChoice(listOf(OutputSampleRate.AUTO to (if (en) "Auto (Native)" else "Авто (Натив)"), OutputSampleRate.SR_48K to "48 kHz", OutputSampleRate.SR_96K to "96 kHz"), cfg.outputSampleRate, accent) { sr ->
                    if (sr != cfg.outputSampleRate) { Haptics.snap(ctx, view); EqStore.update { it.copy(outputSampleRate = sr) }; DjEngine.recreateDecksForAudioConfig() }
                }
                Spacer(Modifier.height(8.dp))
                SectionLabel(if (en) "AAudio Buffer Size" else "Буфер AAudio")
                SegmentedChoice(listOf(AAudioBufferPreset.FAST_120 to "120 ms", AAudioBufferPreset.STANDARD_240 to "240 ms", AAudioBufferPreset.SAFE_400 to "400 ms"), cfg.aaudioBuffer, accent) { b ->
                    if (b != cfg.aaudioBuffer) { Haptics.snap(ctx, view); EqStore.update { it.copy(aaudioBuffer = b) }; DjEngine.recreateDecksForAudioConfig() }
                }
            }
        }

        SettingsCard(if (en) "Direct Output (DVC)" else "Прямой вывод (DVC)") {
            ToggleRow(
                if (en) "Direct Output (DVC / FX Bypass)" else "Прямой вывод (DVC / Обход FX)",
                if (en) "Bypasses Android system FX & Dolby at clean 0 dBFS" else "Обходит системные эффекты Android и Dolby без перегруза",
                cfg.dvcEnabled, accent
            ) { on ->
                Haptics.snap(ctx, view); EqStore.update { it.copy(dvcEnabled = on) }; DjEngine.recreateDecksForAudioConfig()
            }
            AnimatedVisibility(visible = cfg.dvcEnabled) {
                val stCol = (if (rc.isLight) Color(0xFF059669) else Color(0xFF34D399))
                val modeTag = when {
                    cfg.driver == AudioDriver.AAUDIO && NativeAudioEngine.loaded && NativeAudioEngine.isExclusive() -> "AAudio Exclusive · Direct"
                    cfg.driver == AudioDriver.AAUDIO && NativeAudioEngine.loaded && NativeAudioEngine.isFloatOutput() -> "AAudio Float · Game Bypass"
                    cfg.driver == AudioDriver.AAUDIO -> "AAudio · Game Bypass"
                    else -> "AudioTrack · Game Bypass"
                }
                Column(Modifier.fillMaxWidth().padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                            .background(stCol.copy(alpha = 0.08f))
                            .border(0.6.dp, stCol.copy(alpha = 0.34f), RoundedCornerShape(10.dp))
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(modeTag, color = stCol, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                        Text(
                            if (dvcHeadroom > 0.1f) String.format(Locale.US, "+%.1f dB Headroom", dvcHeadroom) else "0 dBFS · No System FX",
                            color = if (dvcHeadroom > 0.1f) stCol else rc.ink.copy(alpha = 0.65f),
                            fontSize = 10.5.sp, fontWeight = if (dvcHeadroom > 0.1f) FontWeight.Bold else FontWeight.Normal
                        )
                    }
                    ToggleRow(
                        if (en) "Dynamic Float Headroom" else "Динамический DVC-запас (Float)",
                        if (en) "Uses volume headroom for EQ boost (requires BT Absolute Volume OFF)" else "Отдаёт запас громкости под буст EQ (нужен BT без абсолютной громкости)",
                        cfg.dvcFloatHeadroom, accent
                    ) { on ->
                        Haptics.tick(ctx, view)
                        EqStore.update { it.copy(dvcFloatHeadroom = on) }
                    }
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                            .background(rc.ink.copy(alpha = 0.05f))
                            .border(0.6.dp, if (activeRoute == AudioOutputRoute.BLUETOOTH) accent.copy(alpha = 0.42f) else rc.ink.copy(alpha = 0.11f), RoundedCornerShape(10.dp))
                            .clickable {
                                Haptics.tick(ctx, view)
                                val opened = runCatching {
                                    ctx.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
                                    true
                                }.getOrDefault(false)
                                if (!opened) {
                                    runCatching { ctx.startActivity(Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS)) }
                                    AppToast.show(
                                        if (en) "Enable Developer Options to disable BT Absolute Volume"
                                        else "Включи «Для разработчиков» и отключи «Абсолютную громкость»",
                                        durationMs = 3500L
                                    )
                                } else {
                                    AppToast.show(
                                        if (en) "Find «Disable absolute volume» and turn it ON"
                                        else "Найди «Отключить абсолютную громкость» и включи",
                                        durationMs = 3500L
                                    )
                                }
                            }
                            .padding(horizontal = 11.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(
                                if (en) "Bluetooth Absolute Volume" else "Абсолютная громкость Bluetooth",
                                color = rc.ink, fontSize = 12.sp, fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                if (en) "Open Developer Options → Disable absolute volume for max BT headroom"
                                else "Открыть «Для разработчиков» → отключить для макс. запаса на BT",
                                color = rc.ink.copy(alpha = 0.56f), fontSize = 10.5.sp, lineHeight = 14.sp
                            )
                        }
                        IconChevronRight(if (activeRoute == AudioOutputRoute.BLUETOOTH) accent else rc.ink.copy(alpha = 0.55f), 15.dp)
                    }
                }
            }
            ToggleRow(if (en) "External EQ Session" else "Сессия внешнего EQ", if (en) "Broadcasts audio session to Poweramp EQ / Dolby" else "Передаёт сессию во внешний EQ / Dolby", !cfg.dvcEnabled && cfg.allowExternalEq, accent) { on ->
                Haptics.tick(ctx, view); EqStore.update { it.copy(allowExternalEq = on, dvcEnabled = if (on) false else it.dvcEnabled) }; DjEngine.applyDvcSessionMode(); if (on) DjEngine.recreateDecksForAudioConfig()
            }
        }

        SettingsCard(if (en) "DSP & Profiles" else "DSP и профили") {
            SectionLabel(if (en) "EQ Filter Engine" else "Кривая фильтров EQ")
            SegmentedChoice(
                listOf(
                    EqFilterMode.CLASSIC_RBJ to (if (en) "Classic (Poweramp)" else "Классика (Poweramp)"),
                    EqFilterMode.MATCHED_VICANEK to (if (en) "Analog (Vicanek)" else "Аналог (Vicanek)")
                ),
                cfg.eqFilterMode, accent
            ) { m -> Haptics.tick(ctx, view); EqStore.update { it.copy(eqFilterMode = m) } }
            Spacer(Modifier.height(8.dp))
            SectionLabel(if (en) "Limiter Ceiling" else "Потолок лимитера")
            SegmentedChoice(listOf(LimiterCeiling.CLEAN to (if (en) "Clean (-0.5 dB)" else "Чистый (-0.5 дБ)"), LimiterCeiling.LOUD to (if (en) "Loud (-0.15 dB)" else "Громкий (-0.15 дБ)")), cfg.limiterCeiling, accent) { c -> Haptics.tick(ctx, view); EqStore.update { it.copy(limiterCeiling = c) } }
            Spacer(Modifier.height(6.dp))
            ToggleRow(if (en) "TPDF Dithering (16-bit)" else "TPDF-дизеринг (16-бит)", if (en) "Cleaner quiet tails & Bluetooth" else "Чище хвосты и Bluetooth", cfg.ditherEnabled, accent) { on -> Haptics.tick(ctx, view); EqStore.update { it.copy(ditherEnabled = on) } }
            ToggleRow(if (en) "Device Audio Profiles" else "Профили устройств", if (profilesOn) (if (en) "Active: " else "Активен: ") + settingsRouteLabel(activeRoute, activeDev, en) else (if (en) "Separate EQ, DVC & delay per output" else "Отдельные EQ, DVC и задержка по выходу"), profilesOn, accent) { on -> Haptics.snap(ctx, view); EqStore.setDeviceProfilesEnabled(on) }
            SliderRow(if (en) "Spectrum Delay (BT Sync)" else "Задержка спектра (BT)", if (cfg.spectrumDelayMs == 0) "0 ms" else String.format(Locale.US, "%+d ms", cfg.spectrumDelayMs), cfg.spectrumDelayMs.toFloat(), -300f..500f, accent) { v ->
                val snapped = if (abs(v) < 12f) 0 else (v / 5f).roundToInt() * 5
                EqStore.update { it.copy(spectrumDelayMs = snapped.coerceIn(-300, 500)) }
            }
        }
    }
}

@Composable
private fun MixerSettingsContent(st: DjUiState, accent: Color) {
    val rc = LocalResonaColors.current
    val s = LocalStrings.current
    val ctx = LocalContext.current
    val view = LocalView.current
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SettingsCard(if (s.isEn) "Auto-Mix & Selection" else "Сведение и подбор") {
            ToggleRow(s.autoMixTitle, s.autoMixSub, st.autoMix, accent) { DjEngine.setAutoMix(it) }
            AnimatedVisibility(visible = st.autoMix) {
                Column(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 6.dp)) {
                    SectionLabel(if (s.isEn) "Set mixing mode" else "Режим сведения треков")
                    SegmentedChoice(
                        options = listOf(
                            MixLengthMode.FULL to (if (s.isEn) "Full" else "Полные"),
                            MixLengthMode.CLUB_MID to (if (s.isEn) "Club Set" else "Клубный"),
                            MixLengthMode.DYNAMIC_AI to (if (s.isEn) "AI Set" else "AI Сет")
                        ),
                        selected = st.mixLengthMode,
                        accent = accent
                    ) { m -> Haptics.tick(ctx, view); DjEngine.setMixLengthMode(m) }
                    Text(
                        text = when (st.mixLengthMode) {
                            MixLengthMode.FULL -> if (s.isEn) "Plays full tracks and mixes cleanly in the outro" else "Доигрывает треки до конца и сводит в концовке"
                            MixLengthMode.CLUB_MID -> if (s.isEn) "Mixes mid-track on breakdowns (~45–65%) & skips long intros" else "Сводит в середине на яме (~45–65%) и пропускает долгие интро"
                            MixLengthMode.DYNAMIC_AI -> if (s.isEn) "Plays favorites in full, cuts other tracks mid-way (AI-directed when enabled)" else "Избранное и хиты доигрывает до конца, остальные перехватывает в середине"
                        },
                        color = rc.ink.copy(alpha = 0.52f),
                        fontSize = 11.sp,
                        modifier = Modifier.padding(top = 5.dp)
                    )
                    Spacer(Modifier.height(10.dp))
                    SectionLabel(if (s.isEn) "Transition character" else "Характер переходов")
                    SegmentedChoice(
                        options = listOf(
                            MixFxProfile.SMOOTH to (if (s.isEn) "Smooth" else "Плавный"),
                            MixFxProfile.CLUB_FX to (if (s.isEn) "Club FX" else "Клубный FX")
                        ),
                        selected = st.mixFxProfile,
                        accent = accent
                    ) { p -> Haptics.tick(ctx, view); DjEngine.setMixFxProfile(p) }
                    Text(
                        text = when (st.mixFxProfile) {
                            MixFxProfile.SMOOTH -> if (s.isEn) "Musical blends, soft filters & airy echo — no abrupt tape stops" else "Мягкие музыкальные стыки и лёгкое эхо — без резких тормозов пластинки"
                            MixFxProfile.CLUB_FX -> if (s.isEn) "Adds resonant sweeps, drop swaps & occasional tape stops" else "Добавляет резонансные фильтры, drop swap и редкий tape stop"
                        },
                        color = rc.ink.copy(alpha = 0.52f),
                        fontSize = 11.sp,
                        modifier = Modifier.padding(top = 5.dp)
                    )
                }
            }
            ToggleRow(s.bassSwapTitle, s.bassSwapSub, st.bassSwap, accent) { DjEngine.setBassSwap(it) }
            ToggleRow(
                if (s.isEn) "Duck outgoing vocals" else "Приглушать вокал на выходе",
                if (s.isEn) "Softens center vocals on the outgoing deck to prevent vocal clash" else "Убирает центральный голос уходящего трека, чтобы вокалы не спорили",
                st.vocalDuckMix, accent
            ) { DjEngine.setVocalDuckMix(it) }
            ToggleRow(s.smartDjTitle, s.smartDjSub, st.smartDj, accent) { DjEngine.toggleSmartDj() }
            Spacer(Modifier.height(4.dp))
            SectionLabel(if (s.isEn) "Track selection balance" else "Подбор треков (баланс)")
            SegmentedChoice(
                options = listOf(
                    DjDiscoveryMode.BALANCED to (if (s.isEn) "Balanced" else "Баланс"),
                    DjDiscoveryMode.FRESH to (if (s.isEn) "More Fresh" else "Свежее"),
                    DjDiscoveryMode.FAVORITES to (if (s.isEn) "Favorites" else "Любимые")
                ),
                selected = st.discoveryMode,
                accent = accent
            ) { m -> Haptics.tick(ctx, view); DjEngine.setDiscoveryMode(m) }
            Text(
                text = when (st.discoveryMode) {
                    DjDiscoveryMode.BALANCED -> if (s.isEn) "Balances Top-100 hits with forgotten & unplayed tracks" else "Баланс между Топ-100, забытыми и непрослушанными"
                    DjDiscoveryMode.FRESH -> if (s.isEn) "Pushes down overplayed hits, surfaces fresh & forgotten tracks" else "Прижимает заезженный Топ-100, поднимает новое и забытое"
                    DjDiscoveryMode.FAVORITES -> if (s.isEn) "Boosts loved & Top-100 tracks while keeping anti-repeat cooldowns" else "Приоритет избранному и Топ-100, но без повторов подряд"
                },
                color = rc.ink.copy(alpha = 0.52f),
                fontSize = 11.sp,
                modifier = Modifier.padding(top = 5.dp, bottom = 6.dp)
            )
            ToggleRow(s.tempoMatchTitle, s.tempoMatchSub, st.tempoMatch, accent) { DjEngine.setTempoMatch(it) }
            AnimatedVisibility(visible = !st.autoMix) {
                SliderRow(s.autoCrossfade, "${st.crossfadeSec.toInt()} ${s.secShort}", st.crossfadeSec, 4f..14f, accent) { DjEngine.setCrossfade(it) }
            }
        }
        SettingsCard(if (s.isEn) "Loudness & Controls" else "Громкость и управление") {
            ToggleRow(s.lufsNormTitle, s.lufsNormSub, st.lufsNorm, accent) { DjEngine.setLufsNorm(it) }
            AnimatedVisibility(visible = st.lufsNorm) {
                val tgtKey = when { st.lufsTarget >= -10f -> -9; st.lufsTarget >= -11.5f -> -11; st.lufsTarget >= -13f -> -12; else -> -14 }
                Column(Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
                    SegmentedChoice(listOf(-14 to "-14", -12 to "-12", -11 to "-11", -9 to "-9 LUFS"), tgtKey, accent) { DjEngine.setLufsTarget(it.toFloat()) }
                }
            }
            ToggleRow(s.prevRewindTitle, s.prevRewindSub, st.prevRewinds, accent) { DjEngine.setPrevRewinds(it) }
            SliderRow(
                if (s.isEn) "Play / Pause fade" else "Плавность Play / Pause",
                if (st.playPauseFadeMs <= 20) s.instant else "${st.playPauseFadeMs} ${s.msShort}",
                st.playPauseFadeMs.toFloat(), 0f..800f, accent
            ) { v -> DjEngine.setPlayPauseFade(((v / 25f).roundToInt() * 25).coerceIn(0, 800)) }
            SliderRow(s.quickSkip, if (st.quickFadeMs <= 20) s.instant else "${st.quickFadeMs} ${s.msShort}", st.quickFadeMs.toFloat(), 0f..500f, accent) { DjEngine.setQuickFade(it.toInt()) }
        }
    }
}

@Composable
private fun LibrarySettingsContent(
    st: DjUiState,
    theme: ThemeConfig,
    accent: Color,
    onOpenFolders: () -> Unit,
    onImportIndex: () -> Unit,
    onRescan: () -> Unit
) {
    val rc = LocalResonaColors.current
    val s = LocalStrings.current
    val ctx = LocalContext.current
    val folderLabel = remember(st.tracksCount, theme.appLanguage) { TrackRepository.folderSummary(ctx) }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                .background(rc.ink.copy(alpha = 0.05f))
                .border(0.6.dp, rc.ink.copy(alpha = 0.10f), RoundedCornerShape(14.dp))
                .clickable { onOpenFolders() }
                .padding(horizontal = 14.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(Modifier.weight(1f)) {
                Text(s.musicFolders, color = rc.ink, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
                Text(folderLabel, color = accent, fontSize = 11.5.sp, fontWeight = FontWeight.Medium)
            }
            Text(s.selectArrow, color = rc.ink.copy(alpha = 0.72f), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        }

        AudioAnalyzerCard(st, accent)

        LibraryAiSettingsCard(st, accent)

        SettingsCard {
            Text("BPM: ${st.indexedCount} / ${st.tracksCount} · EQ: ${if (st.eqSessionCount > 0) s.eqActive else s.eqWaiting}", color = rc.ink.copy(alpha = 0.65f), fontSize = 12.sp)
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onClick = onImportIndex, modifier = Modifier.weight(1f)) { Text(s.indexJsonBtn, color = rc.ink, fontSize = 12.5.sp) }
                Button(onClick = onRescan, modifier = Modifier.weight(1f), colors = ButtonDefaults.buttonColors(containerColor = accent)) { Text(s.refreshBtn, color = onAccentColor(accent), fontWeight = FontWeight.Bold, fontSize = 12.5.sp) }
            }
        }
    }
}

@Composable
private fun AppSystemSettingsContent(
    accent: Color,
    onExportBackup: (includeSecrets: Boolean) -> Unit,
    onImportBackup: () -> Unit,
    onOpenUpdateSheet: () -> Unit
) {
    val rc = LocalResonaColors.current
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    val view = LocalView.current
    val upd by AppUpdater.state.collectAsState()
    var showExportDialog by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // 1. GitHub Releases Updater
        SettingsCard {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                        if (en) "App Updates (GitHub)" else "Обновления (GitHub Releases)",
                        color = rc.ink, fontSize = 14.5.sp, fontWeight = FontWeight.Bold
                    )
                    Text(
                        when {
                            upd.isChecking -> if (en) "Checking..." else "Проверяю..."
                            upd.hasUpdate && upd.latest != null -> if (en) "New version: ${upd.latest!!.tagName}" else "Доступна версия: ${upd.latest!!.tagName}"
                            upd.lastError != null -> upd.lastError!!
                            else -> if (en) "Installed: v${upd.currentVersion}" else "Установлена: v${upd.currentVersion}"
                        },
                        color = when {
                            upd.hasUpdate -> accent
                            upd.lastError != null -> Color(0xFFF87171)
                            else -> rc.ink.copy(alpha = 0.58f)
                        },
                        fontSize = 11.5.sp
                    )
                }
                if (upd.isChecking) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = accent)
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = {
                        Haptics.tick(ctx, view)
                        if (upd.hasUpdate) onOpenUpdateSheet()
                        else {
                            AppUpdater.checkNow(ctx, silent = false)
                            onOpenUpdateSheet()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = accent),
                    modifier = Modifier.weight(1.25f)
                ) {
                    Text(
                        if (upd.hasUpdate && upd.latest != null) (if (en) "Update ${upd.latest!!.tagName}" else "Обновить ${upd.latest!!.tagName}")
                        else (if (en) "Check for updates" else "Проверить обновления"),
                        color = onAccentColor(accent), fontSize = 12.5.sp, fontWeight = FontWeight.Bold, maxLines = 1
                    )
                }
                OutlinedButton(
                    onClick = { Haptics.tick(ctx, view); AppUpdater.openReleasePage(ctx) },
                    modifier = Modifier.weight(0.75f)
                ) { Text("GitHub", color = rc.ink, fontSize = 12.5.sp) }
            }
            Spacer(Modifier.height(6.dp))
            ToggleRow(
                if (en) "Check on startup" else "Проверять при запуске",
                if (en) "Checks GitHub automatically & prompts once a day" else "Автоматически проверяет GitHub и предлагает обновиться раз в сутки",
                upd.autoCheck, accent
            ) { AppUpdater.setAutoCheck(it) }
        }

        // 2. One-file Backup & Restore
        SettingsCard {
            Text(
                if (en) "Full Backup & Restore (.resona)" else "Полный бэкап и восстановление (.resona)",
                color = rc.ink, fontSize = 14.5.sp, fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(4.dp))
            Text(
                if (en) "Packs settings, EQ, visualizers, playlists, stats, moods, genres, BPM index, covers, fonts & lyrics into one .resona archive. Legacy .json backups are still supported."
                else "Сохраняет настройки, EQ, визуализаторы, плейлисты, статистику, настроения, жанры, индекс BPM, обложки, шрифт и тексты в один архив .resona. Старые .json тоже поддерживаются.",
                color = rc.ink.copy(alpha = 0.58f), fontSize = 11.5.sp, lineHeight = 16.sp
            )
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { Haptics.snap(ctx, view); showExportDialog = true },
                    colors = ButtonDefaults.buttonColors(containerColor = accent),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(if (en) "Export..." else "Экспорт...", color = onAccentColor(accent), fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                }
                OutlinedButton(
                    onClick = { Haptics.tick(ctx, view); onImportBackup() },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(if (en) "Restore..." else "Восстановить...", color = rc.ink, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }

    if (showExportDialog) {
        BackupExportDialog(
            accent = accent,
            onConfirm = { opts ->
                showExportDialog = false
                BackupManager.pendingExportOptions = opts
                onExportBackup(opts.secrets)
            },
            onDismiss = { showExportDialog = false }
        )
    }
}

@Composable
private fun SettingsSocialLinksRow(accent: Color) {
    val rc = LocalResonaColors.current
    val ctx = LocalContext.current
    val view = LocalView.current

    fun openUrl(url: String) {
        Haptics.tick(ctx, view)
        runCatching {
            val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(intent)
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(rc.cardBg)
                .border(0.7.dp, rc.cardBorder, CircleShape)
                .clickable { openUrl("https://github.com/FixPlot/Resona") },
            contentAlignment = Alignment.Center
        ) {
            IconGitHubMark(rc.ink.copy(alpha = 0.86f), 20.dp)
        }
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(rc.cardBg)
                .border(0.7.dp, rc.cardBorder, CircleShape)
                .clickable { openUrl("https://t.me/resona_player") },
            contentAlignment = Alignment.Center
        ) {
            IconTelegramMark(accent, 19.dp)
        }
    }
}

@Composable
private fun IconGitHubMark(tint: Color, size: androidx.compose.ui.unit.Dp = 20.dp) {
    androidx.compose.foundation.Canvas(Modifier.size(size)) {
        val sx = this.size.width / 24f
        val sy = this.size.height / 24f
        val p = androidx.compose.ui.graphics.Path().apply {
            moveTo(12f * sx, 2f * sy)
            cubicTo(6.48f * sx, 2f * sy, 2f * sx, 6.48f * sy, 2f * sx, 12.02f * sy)
            cubicTo(2f * sx, 16.44f * sy, 4.86f * sx, 20.20f * sy, 8.84f * sx, 21.52f * sy)
            cubicTo(9.34f * sx, 21.61f * sy, 9.52f * sx, 21.30f * sy, 9.52f * sx, 21.04f * sy)
            cubicTo(9.52f * sx, 20.80f * sy, 9.51f * sx, 20.17f * sy, 9.51f * sx, 19.34f * sy)
            cubicTo(6.73f * sx, 19.94f * sy, 6.14f * sx, 17.99f * sy, 6.14f * sx, 17.99f * sy)
            cubicTo(5.68f * sx, 16.84f * sy, 5.03f * sx, 16.53f * sy, 5.03f * sx, 16.53f * sy)
            cubicTo(4.12f * sx, 15.91f * sy, 5.10f * sx, 15.92f * sy, 5.10f * sx, 15.92f * sy)
            cubicTo(6.10f * sx, 15.99f * sy, 6.63f * sx, 16.95f * sy, 6.63f * sx, 16.95f * sy)
            cubicTo(7.52f * sx, 18.48f * sy, 8.97f * sx, 18.04f * sy, 9.54f * sx, 17.78f * sy)
            cubicTo(9.63f * sx, 17.14f * sy, 9.89f * sx, 16.70f * sy, 10.18f * sx, 16.45f * sy)
            cubicTo(7.96f * sx, 16.19f * sy, 5.62f * sx, 15.33f * sy, 5.62f * sx, 11.49f * sy)
            cubicTo(5.62f * sx, 10.40f * sy, 6.01f * sx, 9.51f * sy, 6.65f * sx, 8.81f * sy)
            cubicTo(6.55f * sx, 8.55f * sy, 6.20f * sx, 7.53f * sy, 6.75f * sx, 6.16f * sy)
            cubicTo(6.75f * sx, 6.16f * sy, 7.59f * sx, 5.89f * sy, 9.50f * sx, 7.18f * sy)
            cubicTo(10.30f * sx, 6.96f * sy, 11.15f * sx, 6.84f * sy, 12.00f * sx, 6.84f * sy)
            cubicTo(12.85f * sx, 6.84f * sy, 13.70f * sx, 6.96f * sy, 14.50f * sx, 7.18f * sy)
            cubicTo(16.41f * sx, 5.89f * sy, 17.25f * sx, 6.15f * sy, 17.25f * sx, 6.15f * sy)
            cubicTo(17.80f * sx, 7.53f * sy, 17.45f * sx, 8.55f * sy, 17.35f * sx, 8.81f * sy)
            cubicTo(17.99f * sx, 9.51f * sy, 18.38f * sx, 10.40f * sy, 18.38f * sx, 11.49f * sy)
            cubicTo(18.38f * sx, 15.34f * sy, 16.04f * sx, 16.19f * sy, 13.81f * sx, 16.44f * sy)
            cubicTo(14.17f * sx, 16.75f * sy, 14.49f * sx, 17.36f * sy, 14.49f * sx, 18.29f * sy)
            cubicTo(14.49f * sx, 19.63f * sy, 14.48f * sx, 20.71f * sy, 14.48f * sx, 21.04f * sy)
            cubicTo(14.48f * sx, 21.31f * sy, 14.66f * sx, 21.62f * sy, 15.17f * sx, 21.52f * sy)
            cubicTo(19.14f * sx, 20.20f * sy, 22f * sx, 16.44f * sy, 22f * sx, 12.02f * sy)
            cubicTo(22f * sx, 6.48f * sy, 17.52f * sx, 2f * sy, 12f * sx, 2f * sy)
            close()
        }
        drawPath(p, color = tint)
    }
}

@Composable
private fun IconTelegramMark(tint: Color, size: androidx.compose.ui.unit.Dp = 19.dp) {
    androidx.compose.foundation.Canvas(Modifier.size(size)) {
        val sx = this.size.width / 24f
        val sy = this.size.height / 24f
        val p = androidx.compose.ui.graphics.Path().apply {
            moveTo(21.2f * sx, 4.4f * sy)
            lineTo(2.7f * sx, 11.5f * sy)
            cubicTo(1.7f * sx, 11.9f * sy, 1.7f * sx, 12.5f * sy, 2.6f * sx, 12.8f * sy)
            lineTo(7.3f * sx, 14.3f * sy)
            lineTo(18.2f * sx, 7.4f * sy)
            cubicTo(18.7f * sx, 7.1f * sy, 19.1f * sx, 7.3f * sy, 18.8f * sx, 7.6f * sy)
            lineTo(9.9f * sx, 15.6f * sy)
            lineTo(9.6f * sx, 20.2f * sy)
            cubicTo(10.1f * sx, 20.2f * sy, 10.3f * sx, 20.0f * sy, 10.6f * sx, 19.7f * sy)
            lineTo(12.9f * sx, 17.5f * sy)
            lineTo(17.6f * sx, 20.9f * sy)
            cubicTo(18.5f * sx, 21.4f * sy, 19.1f * sx, 21.1f * sy, 19.3f * sx, 20.1f * sy)
            lineTo(22.4f * sx, 5.7f * sy)
            cubicTo(22.7f * sx, 4.5f * sy, 22.0f * sx, 4.0f * sy, 21.2f * sx, 4.4f * sy)
            close()
        }
        drawPath(p, color = tint)
    }
}
