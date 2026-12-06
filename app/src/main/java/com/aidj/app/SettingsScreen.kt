package com.aidj.app

import android.content.Intent
import android.net.Uri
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
    AUDIO_OUTPUT, MIXER, LIBRARY, APPEARANCE, APP_ICON, LYRICS, AI_DJ, RADIO, LOCAL_STATS, LASTFM, PC_CONNECT, APP_SYSTEM
}

private fun sectionTitle(sec: SettingsSection, en: Boolean): String = when (sec) {
    SettingsSection.AUDIO_OUTPUT -> if (en) "Audio & Output" else "Аудио и вывод"
    SettingsSection.MIXER -> if (en) "DJ Mixer & Playback" else "DJ-микшер и плеер"
    SettingsSection.LIBRARY -> if (en) "Library & Analysis" else "Библиотека и анализ"
    SettingsSection.APPEARANCE -> if (en) "Look & Theme" else "Интерфейс и тема"
    SettingsSection.APP_ICON -> if (en) "App Icon & Name" else "Иконка и название"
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
    onPickIconImage: ((Uri) -> Unit) -> Unit = {}
) {
    val s = LocalStrings.current
    val en = s.isEn
    val ctx = LocalContext.current
    val view = LocalView.current
    var showGradColorPicker by remember { mutableStateOf(false) }

    val isLand = isLandscapeLayout()
    val sectionBody: @Composable (SettingsSection) -> Unit = { cur ->
        Column(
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
                SettingsSection.APPEARANCE -> AppearanceSettingsContent(theme, accent) { showGradColorPicker = true }
                SettingsSection.APP_ICON -> AppIconSettingsContent(accent = accent, onPickGalleryImage = onPickIconImage)
                SettingsSection.LYRICS -> LyricsSettingsContent(theme, accent)
                SettingsSection.AI_DJ -> AiDjSettingsTab(st, accent)
                SettingsSection.RADIO -> RadioSettingsCard(st, accent)
                SettingsSection.LOCAL_STATS -> LocalStatsScreenContent(
                    st = st,
                    accent = accent,
                    scrollable = false,
                    onPlayTrack = { tr -> DjEngine.playTrackFromLibrary(tr); AppToast.show("▶ ${tr.title}") }
                )
                SettingsSection.LASTFM -> ListenBrainzSettingsTab(accent)
                SettingsSection.PC_CONNECT -> ConnectSettingsTab(st, accent)
                SettingsSection.APP_SYSTEM -> AppSystemSettingsContent(
                    accent = accent,
                    onExportBackup = onExportBackup,
                    onImportBackup = onImportBackup,
                    onOpenUpdateSheet = onOpenUpdateSheet
                )
            }
            Spacer(Modifier.height(14.dp))
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color(0xFF0A0D14).copy(alpha = if (theme.bottomGradStrength > 0 && theme.bottomGradForLists) 0.50f else 0.84f))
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
                        onOpenUpdateSheet = { Haptics.tick(ctx, view); onOpenUpdateSheet() }
                    ) { target ->
                        Haptics.tick(ctx, view)
                        onSelectSection(target)
                    }
                }
                Box(Modifier.fillMaxHeight().width(0.6.dp).background(Color.White.copy(alpha = 0.09f)))
                Column(Modifier.weight(0.59f).fillMaxHeight()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(sectionTitle(activeSec, en), color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Box(Modifier.fillMaxWidth().height(0.6.dp).background(Color.White.copy(alpha = 0.08f)))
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
                    val dir = if (forward) 1 else -1
                    (slideInHorizontally(tween(230, easing = FastOutSlowInEasing)) { dir * it / 6 } + fadeIn(tween(200))) togetherWith
                        (slideOutHorizontally(tween(180, easing = FastOutSlowInEasing)) { -dir * it / 6 } + fadeOut(tween(140)))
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
                        onOpenUpdateSheet = { Haptics.tick(ctx, view); onOpenUpdateSheet() }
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
                                    .background(Color.White.copy(alpha = 0.08f))
                                    .clickable { Haptics.tick(ctx, view); onSelectSection(null) },
                                contentAlignment = Alignment.Center
                            ) { IconBack(Color.White, 19.dp) }
                            Text(sectionTitle(cur, en), color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Box(Modifier.fillMaxWidth().height(0.6.dp).background(Color.White.copy(alpha = 0.08f)))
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
    onOpen: (SettingsSection) -> Unit
) {
    val s = LocalStrings.current
    val en = s.isEn
    val ctx = LocalContext.current
    val eq by EqStore.config.collectAsState()
    val ai by AiDjStore.config.collectAsState()
    val libAi by LibraryAiStore.config.collectAsState()
    val radio by RadioStore.config.collectAsState()
    val lfm by LastFmStore.state.collectAsState()
    val localHist by LocalStatsStore.events.collectAsState()
    val conn by PhoneConnectManager.state.collectAsState()
    val ana by TrackAnalyzer.state.collectAsState()
    val upd by AppUpdater.state.collectAsState()
    val appId by AppIconManager.state.collectAsState()
    val versionName = upd.currentVersion.ifBlank {
        remember(ctx) { runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "" }.getOrDefault("") }
    }

    val audioSub = buildString {
        append(if (eq.driver == AudioDriver.AAUDIO) "AAudio 32-bit" else "AudioTrack")
        if (eq.dvcEnabled) append(" · DVC")
        if (eq.aaudioExclusive && eq.driver == AudioDriver.AAUDIO) append(" · Exclusive")
    }
    val mixerSub = buildString {
        append(if (st.autoMix) "Auto-Mix" else "${st.crossfadeSec.toInt()}s Fade")
        when (st.mixLengthMode) {
            MixLengthMode.CLUB_MID -> append(if (en) " · Club Set" else " · Клубный")
            MixLengthMode.DYNAMIC_AI -> append(if (en) " · AI Set" else " · AI Сет")
            else -> {}
        }
        if (st.lufsNorm) append(" · LUFS ${st.lufsTarget.toInt()}")
    }
    val libSub = when {
        ana.isRunning && ana.isBatch -> if (en) "Analyzing ${ana.done}/${ana.total}..." else "Анализ ${ana.done}/${ana.total}..."
        else -> (if (en) "${st.tracksCount} tracks · BPM: ${st.indexedCount}" else "${st.tracksCount} треков · BPM: ${st.indexedCount}") +
            if (libAi.hasOwnKey) " · ${libAi.provider.shortLabel}" else ""
    }
    val lookSub = buildString {
        append(when (theme.colorMode) { ThemeColorMode.COVER -> s.paletteCover; ThemeColorMode.MATERIAL_YOU -> "Material You"; ThemeColorMode.AMOLED -> "AMOLED" })
        append(" · ")
        append(when (theme.bgStyle) { BgStyle.BLUR_COVER -> s.bgBlur; BgStyle.GRADIENT -> s.bgGradient; BgStyle.SOLID -> s.bgSolid })
        append(" · ")
        append(if (theme.waveformStyle == WaveformStyle.TAPE) s.waveTape else s.waveStatic)
    }
    val lyricsSub = buildString {
        append(if (theme.lyricsOnlineRich) "Spicy Lyrics" else if (en) "Local only" else "Только локальные")
        append(" · ")
        append(when (theme.lyricsFontSize) {
            LyricsFontSize.COMPACT -> if (en) "Compact" else "Компакт"
            LyricsFontSize.STANDARD -> if (en) "Standard" else "Стандарт"
            LyricsFontSize.LARGE -> if (en) "Large" else "Крупный"
        })
        if (theme.lyricsOffsetMs != 0) append(String.format(Locale.US, " · %+dms", theme.lyricsOffsetMs))
    }
    val aiSub = if (ai.enabled) {
        (if (en) "On · " else "Вкл · ") + s.personaLabel(ai.persona)
    } else (if (en) "Off · Optional AI voice host" else "Выкл · Голосовой ведущий (Deck C)")
    val radioSub = when (radio.mode) {
        RadioMode.MIX -> if (en) "Mix 1:${radio.mixEveryN}" else "Микс 1:${radio.mixEveryN}"
        RadioMode.ONLY -> if (en) "Radio Only" else "Только радио"
        RadioMode.OFF -> if (en) "Off · Similar tracks stream" else "Выкл · Поток похожих треков"
    }
    val lfmSub = if (lfm.profile != null) {
        "@${lfm.profile!!.username}" + if (lfm.isScrobbleAuthorized && lfm.scrobbleEnabled) (if (en) " · Scrobbling" else " · Скробблинг") else ""
    } else (if (en) "Not connected" else "Не подключено")
    val pcSub = when {
        conn.pcConnected -> conn.pcState.deviceName
        conn.serverRunning -> "${conn.localIp}:${PhoneConnectManager.PHONE_HTTP_PORT}"
        else -> if (en) "Off · Wi-Fi sync & remote" else "Выкл · Стриминг и пульт ПК"
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberSessionScrollState("settings_root"))
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Text(if (en) "Settings" else "Настройки", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            if (versionName.isNotBlank()) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(if (upd.hasUpdate) accent.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.08f))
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
                        color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold
                    )
                    Text(
                        if (en) "Tap to see changelog and install APK" else "Нажми, чтобы посмотреть изменения и скачать APK",
                        color = accent, fontSize = 11.5.sp, fontWeight = FontWeight.Medium
                    )
                }
                IconChevronRight(accent, 17.dp)
            }
        }

        SettingsGroupHeader(if (en) "GENERAL" else "ОСНОВНЫЕ")
        SettingsCategoryGroup {
            SettingsMenuRow(sectionTitle(SettingsSection.AUDIO_OUTPUT, en), audioSub, accent, active = eq.dvcEnabled, selected = selectedSection == SettingsSection.AUDIO_OUTPUT, icon = { IconSpeaker(accent, 19.dp) }) { onOpen(SettingsSection.AUDIO_OUTPUT) }
            SettingsDivider()
            SettingsMenuRow(sectionTitle(SettingsSection.MIXER, en), mixerSub, accent, active = st.autoMix, selected = selectedSection == SettingsSection.MIXER, icon = { IconCrossfade(accent, 19.dp) }) { onOpen(SettingsSection.MIXER) }
            SettingsDivider()
            SettingsMenuRow(sectionTitle(SettingsSection.LIBRARY, en), libSub, accent, active = ana.isRunning, selected = selectedSection == SettingsSection.LIBRARY, icon = { IconFolder(accent, 19.dp) }) { onOpen(SettingsSection.LIBRARY) }
            SettingsDivider()
            SettingsMenuRow(sectionTitle(SettingsSection.APPEARANCE, en), lookSub, accent, selected = selectedSection == SettingsSection.APPEARANCE, icon = { IconPalette(accent, 19.dp) }) { onOpen(SettingsSection.APPEARANCE) }
            SettingsDivider()
            SettingsMenuRow(sectionTitle(SettingsSection.LYRICS, en), lyricsSub, accent, active = theme.lyricsOnlineRich, selected = selectedSection == SettingsSection.LYRICS, icon = { IconLyrics(accent, 18.dp) }) { onOpen(SettingsSection.LYRICS) }
        }

        Spacer(Modifier.height(2.dp))
        SettingsGroupHeader(if (en) "INTEGRATIONS & ONLINE" else "ИНТЕГРАЦИИ И ОНЛАЙН")
        SettingsCategoryGroup {
            SettingsMenuRow(sectionTitle(SettingsSection.AI_DJ, en), aiSub, accent, active = ai.enabled, selected = selectedSection == SettingsSection.AI_DJ, icon = { IconSparkle(accent, 19.dp) }) { onOpen(SettingsSection.AI_DJ) }
            SettingsDivider()
            SettingsMenuRow(sectionTitle(SettingsSection.RADIO, en), radioSub, accent, active = radio.mode != RadioMode.OFF, selected = selectedSection == SettingsSection.RADIO, icon = { IconRadio(accent, 19.dp) }) { onOpen(SettingsSection.RADIO) }
            SettingsDivider()
            val localStatsSub = if (localHist.isNotEmpty()) {
                if (en) "${localHist.size} plays · charts & history" else "${localHist.size} просл. · графики и хронология"
            } else (if (en) "Offline history, charts & BPM stats" else "Офлайн-история, графики и итоги месяца")
            SettingsMenuRow(sectionTitle(SettingsSection.LOCAL_STATS, en), localStatsSub, accent, active = localHist.isNotEmpty(), selected = selectedSection == SettingsSection.LOCAL_STATS, icon = { IconEqBars(accent, 19.dp) }) { onOpen(SettingsSection.LOCAL_STATS) }
            SettingsDivider()
            SettingsMenuRow(sectionTitle(SettingsSection.LASTFM, en), lfmSub, accent, active = lfm.profile != null, selected = selectedSection == SettingsSection.LASTFM, icon = { IconMusicNote(accent, 19.dp) }) { onOpen(SettingsSection.LASTFM) }
            SettingsDivider()
            SettingsMenuRow(sectionTitle(SettingsSection.PC_CONNECT, en), pcSub, accent, active = conn.pcConnected || conn.serverRunning, selected = selectedSection == SettingsSection.PC_CONNECT, icon = { IconLaptop(accent, 19.dp) }) { onOpen(SettingsSection.PC_CONNECT) }
        }

        Spacer(Modifier.height(2.dp))
        SettingsGroupHeader(if (en) "APP & BACKUP" else "ПРИЛОЖЕНИЕ И БЭКАП")
        SettingsCategoryGroup {
            val sysSub = when {
                upd.hasUpdate && upd.latest != null -> if (en) "New version ${upd.latest!!.tagName} · Backup .json" else "Новое обновление ${upd.latest!!.tagName} · Бэкап"
                else -> if (en) "Export/import .json & GitHub updates" else "Бэкап в один файл и обновления с GitHub"
            }
            SettingsMenuRow(
                title = sectionTitle(SettingsSection.APP_SYSTEM, en),
                subtitle = sysSub,
                accent = accent,
                active = upd.hasUpdate,
                selected = selectedSection == SettingsSection.APP_SYSTEM,
                icon = { IconRefresh(accent, 18.dp) }
            ) { onOpen(SettingsSection.APP_SYSTEM) }
            SettingsDivider()
            SettingsMenuRow(
                title = sectionTitle(SettingsSection.APP_ICON, en),
                subtitle = "${appId.name.label} · ${if (en) appId.icon.en else appId.icon.ru}",
                accent = accent,
                active = appId.icon != AppIconStyle.CLASSIC || appId.name != AppLauncherName.RESONA,
                selected = selectedSection == SettingsSection.APP_ICON,
                icon = { IconPhoneDevice(accent, 19.dp) }
            ) { onOpen(SettingsSection.APP_ICON) }
        }

        Spacer(Modifier.height(6.dp))
        Text(
            text = "C++ Engine v2 · 64-bit DSP · Lookahead Limiter" + if (st.activeOutputSpec.isNotBlank()) "\n${st.activeOutputSpec}" else "",
            color = Color.White.copy(alpha = 0.36f),
            fontSize = 11.sp,
            lineHeight = 16.sp,
            modifier = Modifier.padding(horizontal = 6.dp)
        )
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun SettingsGroupHeader(title: String) {
    Text(
        text = title,
        color = Color.White.copy(alpha = 0.48f),
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 1.0.sp,
        modifier = Modifier.padding(start = 6.dp, top = 4.dp)
    )
}

@Composable
private fun SettingsCategoryGroup(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
            .background(Color.White.copy(alpha = 0.045f))
            .border(0.6.dp, Color.White.copy(alpha = 0.09f), RoundedCornerShape(16.dp)),
        content = content
    )
}

@Composable
private fun SettingsDivider() {
    Box(Modifier.fillMaxWidth().padding(start = 60.dp).height(0.6.dp).background(Color.White.copy(alpha = 0.07f)))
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
                Text(title, color = Color.White, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (active) Box(Modifier.size(6.dp).clip(CircleShape).background(accent))
            }
            Text(subtitle, color = Color.White.copy(alpha = 0.56f), fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        IconChevronRight(Color.White.copy(alpha = 0.42f), 16.dp)
    }
}

@Composable
private fun AppearanceSettingsContent(theme: ThemeConfig, accent: Color, onOpenColorPicker: () -> Unit) {
    val s = LocalStrings.current

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SettingsCard(if (s.isEn) "Theme & Background" else "Тема и фон") {
            SectionLabel(s.appLanguage)
            SegmentedChoice(listOf(AppLanguage.RU to "Русский", AppLanguage.EN to "English"), theme.appLanguage, accent) { lang -> ThemeStore.update { it.copy(appLanguage = lang) } }
            Spacer(Modifier.height(10.dp))
            SectionLabel(s.colorPalette)
            SegmentedChoice(listOf(ThemeColorMode.COVER to s.paletteCover, ThemeColorMode.MATERIAL_YOU to "Material You", ThemeColorMode.AMOLED to "AMOLED"), theme.colorMode, accent) { m -> ThemeStore.update { it.copy(colorMode = m) } }
            Spacer(Modifier.height(10.dp))
            SectionLabel(s.bgStyle)
            SegmentedChoice(listOf(BgStyle.BLUR_COVER to s.bgBlur, BgStyle.GRADIENT to s.bgGradient, BgStyle.SOLID to s.bgSolid), theme.bgStyle, accent) { b -> ThemeStore.update { it.copy(bgStyle = b) } }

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
                            .background(Color.White.copy(alpha = 0.05f)).border(0.6.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(12.dp))
                            .clickable { onOpenColorPicker() }.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(if (s.isEn) "Bottom gradient color" else "Цвет нижнего градиента", color = Color.White, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                            Text(colorLabel, color = Color.White.copy(alpha = 0.56f), fontSize = 11.sp)
                        }
                        Box(Modifier.width(40.dp).height(22.dp).clip(RoundedCornerShape(50)).background(previewCol).border(0.8.dp, Color.White.copy(alpha = 0.25f), RoundedCornerShape(50)))
                    }
                    ToggleRow(if (s.isEn) "Gradient for lists & EQ" else "Градиент в списках и EQ", if (s.isEn) "Apply to library, search & equalizer" else "Применять в библиотеке, поиске и EQ", theme.bottomGradForLists, accent) { v -> ThemeStore.update { it.copy(bottomGradForLists = v) } }
                }
            }
            SliderRow(s.coverCorners, "${theme.coverCornerDp.toInt()} dp", theme.coverCornerDp, 8f..34f, accent) { v -> ThemeStore.update { it.copy(coverCornerDp = v) } }
            SectionLabel(s.waveformStyle)
            SegmentedChoice(listOf(WaveformStyle.TAPE to s.waveTape, WaveformStyle.STATIC to s.waveStatic), theme.waveformStyle, accent) { w -> ThemeStore.update { it.copy(waveformStyle = w) } }
            Spacer(Modifier.height(6.dp))
            ToggleRow(s.showRemTitle, s.showRemSub, theme.showRemaining, accent) { v -> ThemeStore.update { it.copy(showRemaining = v) } }
        }

        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
            TextButton(onClick = { ThemeStore.reset() }) { Text(s.resetTheme, color = Color.White.copy(alpha = 0.65f)) }
        }
    }
}

@Composable
private fun LyricsSettingsContent(theme: ThemeConfig, accent: Color) {
    val s = LocalStrings.current
    val en = s.isEn
    val ctx = LocalContext.current
    val view = LocalView.current
    var showSpicyKey by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SettingsCard(if (en) "Display & Sync" else "Отображение и синхронизация") {
            ToggleRow(if (en) "Online syllable sync" else "Авто-поиск послоговых текстов", if (en) "Auto-fetch syllable timings & cache offline" else "Подтягивает послоговый синк и кэширует офлайн", theme.lyricsOnlineRich, accent) { v -> ThemeStore.update { it.copy(lyricsOnlineRich = v) } }
            ToggleRow(if (en) "Blur inactive lines" else "Размытие неактивных строк", if (en) "Depth-of-field blur (clears when scrolling)" else "Глубина резкости (снимается при скролле)", theme.lyricsBlurInactive, accent) { v -> ThemeStore.update { it.copy(lyricsBlurInactive = v) } }
            ToggleRow(if (en) "Cascade scroll wave" else "Каскадная прокрутка (лесенкой)", if (en) "Poweramp-style elastic wave on transitions" else "Плавная волна строк как в Poweramp", theme.lyricsCascadeScroll, accent) { v -> ThemeStore.update { it.copy(lyricsCascadeScroll = v) } }
            ToggleRow(if (en) "Dynamic fluid background" else "Динамический фон текста", if (en) "Slowly rotating blurred artwork behind lyrics" else "Живой переливающийся фон из обложки", theme.lyricsFluidBg, accent) { v -> ThemeStore.update { it.copy(lyricsFluidBg = v) } }
            Spacer(Modifier.height(4.dp))
            SectionLabel(if (en) "Lyrics font size" else "Размер шрифта текста")
            SegmentedChoice(listOf(LyricsFontSize.COMPACT to (if (en) "Compact" else "Компакт"), LyricsFontSize.STANDARD to (if (en) "Standard" else "Стандарт"), LyricsFontSize.LARGE to (if (en) "Large" else "Крупный")), theme.lyricsFontSize, accent) { sz -> ThemeStore.update { it.copy(lyricsFontSize = sz) } }
            Spacer(Modifier.height(6.dp))
            SliderRow(if (en) "Lyrics sync offset" else "Сдвиг синхронизации текста", if (theme.lyricsOffsetMs == 0) "0 ms" else String.format(Locale.US, "%+d ms", theme.lyricsOffsetMs), theme.lyricsOffsetMs.toFloat(), -400f..400f, accent) { v ->
                val snapped = if (abs(v) < 16f) 0 else (v / 10f).roundToInt() * 10
                ThemeStore.update { it.copy(lyricsOffsetMs = snapped.coerceIn(-400, 400)) }
            }
        }

        SettingsCard(if (en) "AI Translation" else "AI-перевод") {
            ToggleRow(if (en) "Word-by-word breakdown" else "Пословный разбор при переводе", if (en) "Phrase gloss cards under the active line" else "Карточки оригинал/перевод под активной строкой", theme.lyricsWordBreakdown, accent) { v -> ThemeStore.update { it.copy(lyricsWordBreakdown = v) } }
            Spacer(Modifier.height(4.dp))
            SectionLabel(if (en) "AI translation language" else "Язык AI-перевода")
            SegmentedChoice(listOf(LyricsTranslateLang.AUTO to (if (en) "Auto" else "Авто"), LyricsTranslateLang.RU to "Русский", LyricsTranslateLang.EN to "English"), theme.lyricsTranslateLang, accent) { lg -> ThemeStore.update { it.copy(lyricsTranslateLang = lg) } }
        }

        SettingsCard(if (en) "Sources & Cache" else "Источники и кэш") {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text(if (en) "Spicy Lyrics Key (Community)" else "Ключ Spicy Lyrics (Community)", color = Color.White.copy(alpha = 0.72f), fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                Text(if (en) "Get free key →" else "Получить ключ →", color = accent, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.clickable { runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://developers.spicylyrics.org/"))) } })
            }
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = theme.spicyLyricsKey,
                onValueChange = { v -> val clean = v.trim(); ThemeStore.update { it.copy(spicyLyricsKey = clean) }; if (clean.length >= 12) LyricsLoader.clearAllMisses(ctx) },
                placeholder = { Text("sl_sk_... / sl_pk_...", color = Color.White.copy(alpha = 0.35f), fontSize = 12.sp) },
                singleLine = true,
                visualTransformation = if (showSpicyKey) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = { Text(if (showSpicyKey) s.hide else s.show, color = accent, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.clickable { showSpicyKey = !showSpicyKey }.padding(horizontal = 8.dp)) },
                shape = RoundedCornerShape(12.dp),
                colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = accent, unfocusedBorderColor = Color.White.copy(alpha = 0.18f), focusedTextColor = Color.White, unfocusedTextColor = Color.White, cursorColor = accent, focusedContainerColor = Color.White.copy(alpha = 0.05f), unfocusedContainerColor = Color.White.copy(alpha = 0.03f)),
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(10.dp))
            OutlinedButton(
                onClick = {
                    Haptics.tick(ctx, view)
                    LyricsLoader.clearAllMisses(ctx)
                    AppToast.show(if (en) "Search cache cleared" else "Кэш пустых поисков очищен")
                },
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(if (en) "Retry missed lyrics searches" else "Сбросить кэш ненайденных текстов", color = Color.White.copy(alpha = 0.88f), fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun SettingsCard(title: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
            .background(Color.White.copy(alpha = 0.045f))
            .border(0.6.dp, Color.White.copy(alpha = 0.09f), RoundedCornerShape(14.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp)
    ) {
        if (!title.isNullOrBlank()) {
            Text(
                text = title.uppercase(Locale.getDefault()),
                color = Color.White.copy(alpha = 0.46f),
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
                val stCol = Color(0xFF34D399)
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
                            color = if (dvcHeadroom > 0.1f) stCol else Color.White.copy(alpha = 0.65f),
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
                            .background(Color.White.copy(alpha = 0.05f))
                            .border(0.6.dp, if (activeRoute == AudioOutputRoute.BLUETOOTH) accent.copy(alpha = 0.42f) else Color.White.copy(alpha = 0.11f), RoundedCornerShape(10.dp))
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
                                color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                if (en) "Open Developer Options → Disable absolute volume for max BT headroom"
                                else "Открыть «Для разработчиков» → отключить для макс. запаса на BT",
                                color = Color.White.copy(alpha = 0.56f), fontSize = 10.5.sp, lineHeight = 14.sp
                            )
                        }
                        IconChevronRight(if (activeRoute == AudioOutputRoute.BLUETOOTH) accent else Color.White.copy(alpha = 0.55f), 15.dp)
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
                        color = Color.White.copy(alpha = 0.52f),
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
                        color = Color.White.copy(alpha = 0.52f),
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
                color = Color.White.copy(alpha = 0.52f),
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
    val s = LocalStrings.current
    val ctx = LocalContext.current
    val folderLabel = remember(st.tracksCount, theme.appLanguage) { TrackRepository.folderSummary(ctx) }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                .background(Color.White.copy(alpha = 0.05f))
                .border(0.6.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(14.dp))
                .clickable { onOpenFolders() }
                .padding(horizontal = 14.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(Modifier.weight(1f)) {
                Text(s.musicFolders, color = Color.White, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
                Text(folderLabel, color = accent, fontSize = 11.5.sp, fontWeight = FontWeight.Medium)
            }
            Text(s.selectArrow, color = Color.White.copy(alpha = 0.72f), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        }

        AudioAnalyzerCard(st, accent)

        LibraryAiSettingsCard(st, accent)

        SettingsCard {
            Text("BPM: ${st.indexedCount} / ${st.tracksCount} · EQ: ${if (st.eqSessionCount > 0) s.eqActive else s.eqWaiting}", color = Color.White.copy(alpha = 0.65f), fontSize = 12.sp)
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onClick = onImportIndex, modifier = Modifier.weight(1f)) { Text(s.indexJsonBtn, color = Color.White, fontSize = 12.5.sp) }
                Button(onClick = onRescan, modifier = Modifier.weight(1f), colors = ButtonDefaults.buttonColors(containerColor = accent)) { Text(s.refreshBtn, color = Color(0xFF0A0B0F), fontWeight = FontWeight.Bold, fontSize = 12.5.sp) }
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
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    val view = LocalView.current
    val upd by AppUpdater.state.collectAsState()
    var includeSecrets by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // 1. GitHub Releases Updater
        SettingsCard {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                        if (en) "App Updates (GitHub)" else "Обновления (GitHub Releases)",
                        color = Color.White, fontSize = 14.5.sp, fontWeight = FontWeight.Bold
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
                            else -> Color.White.copy(alpha = 0.58f)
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
                        color = Color(0xFF0A0B0F), fontSize = 12.5.sp, fontWeight = FontWeight.Bold, maxLines = 1
                    )
                }
                OutlinedButton(
                    onClick = { Haptics.tick(ctx, view); AppUpdater.openReleasePage(ctx) },
                    modifier = Modifier.weight(0.75f)
                ) { Text("GitHub", color = Color.White, fontSize = 12.5.sp) }
            }
            Spacer(Modifier.height(6.dp))
            ToggleRow(
                if (en) "Check on startup" else "Проверять при запуске",
                if (en) "Quietly checks GitHub once every 12 hours" else "Тихая проверка новых релизов раз в 12 часов",
                upd.autoCheck, accent
            ) { AppUpdater.setAutoCheck(it) }
        }

        // 2. One-file Backup & Restore
        SettingsCard {
            Text(
                if (en) "One-file Backup & Restore" else "Бэкап и восстановление в один файл",
                color = Color.White, fontSize = 14.5.sp, fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(4.dp))
            Text(
                if (en) "Saves theme, EQ/DSP & device profiles, presets, mixer, folders, custom playlists, favorites, listening stats, AI DJ & Radio into a single portable .json file."
                else "Сохраняет тему, EQ/DSP и профили устройств, пресеты, микшер, папки, свои плейлисты, избранное, статистику, AI DJ и Радио в один портативный .json файл.",
                color = Color.White.copy(alpha = 0.60f), fontSize = 11.5.sp, lineHeight = 16.sp
            )
            Spacer(Modifier.height(6.dp))
            ToggleRow(
                if (en) "Include API keys & tokens" else "Включить API-ключи и токены",
                if (includeSecrets) (if (en) "Personal migration: includes Gemini, Spicy, ListenBrainz & Radio keys" else "Для переезда на новый телефон: включит ключи Gemini, ListenBrainz и сервера")
                else (if (en) "Safe to share: strips private keys and tokens" else "Безопасно делиться: личные ключи не попадут в файл"),
                includeSecrets, if (includeSecrets) Color(0xFFF59E0B) else accent
            ) { includeSecrets = it }

            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = { Haptics.snap(ctx, view); onExportBackup(includeSecrets) },
                    colors = ButtonDefaults.buttonColors(containerColor = accent),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(if (en) "Export .json" else "Экспорт .json", color = Color(0xFF0A0B0F), fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                }
                OutlinedButton(
                    onClick = { Haptics.tick(ctx, view); onImportBackup() },
                    modifier = Modifier.weight(1f)
                ) {
                    Text(if (en) "Import .json" else "Импорт .json", color = Color.White, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}
