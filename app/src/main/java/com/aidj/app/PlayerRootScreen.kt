package com.aidj.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.audiofx.AudioEffect
import android.os.Build
import android.os.Bundle
import androidx.compose.ui.platform.LocalView
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.absoluteValue
import kotlin.math.roundToInt


internal enum class ActiveScreen { PLAYER, LIBRARY, EQUALIZER, SEARCH, LYRICS, SETTINGS }
private fun ActiveScreen.tabIndex(): Int = when (this) {
    ActiveScreen.LIBRARY -> 0
    ActiveScreen.EQUALIZER -> 1
    ActiveScreen.SEARCH -> 2
    ActiveScreen.SETTINGS -> 3
    else -> -1
}
internal val LocalAppForeground = staticCompositionLocalOf { true }
internal val LocalMiniPlayerBottomInset = compositionLocalOf { 0.dp }

@Composable
internal fun PlayerBackground(
    trackId: Long, bgBitmap: Bitmap?, defaultBlurBg: ImageBitmap?,
    theme: ThemeConfig, bgTop: Color, bgMid: Color, accent: Color,
    isPlayerScreen: Boolean = true
) {
    val blurLvl = theme.bgBlurLevel
    val detLvl = theme.bgDetails
    val blurred by produceState(initialValue = defaultBlurBg, keys = arrayOf(trackId, bgBitmap, blurLvl, detLvl)) {
        val src = bgBitmap ?: run { value = null; return@produceState }
        val cached = ArtworkLoader.getCachedBlur(trackId, blurLvl, detLvl)
        if (cached != null) value = cached
        else value = withContext(Dispatchers.Default) { ArtworkLoader.getBlurredBg(trackId, src, blurLvl, detLvl) }
    }
    val rc = LocalResonaColors.current
    val isLight = rc.isLight
    val isMono = theme.colorMode == ThemeColorMode.MONOCHROME
    val blurColorFilter = remember(theme.bgSaturation, theme.bgIntensity, isMono, isLight) {
        val sat = if (isMono) 0f else if (isLight) (theme.bgSaturation * 0.72f).coerceIn(0f, 1.6f) else theme.bgSaturation.coerceIn(0f, 2f)
        val satM = ColorMatrix().apply { setToSaturation(sat) }
        val k = if (isLight) (0.75f + theme.bgIntensity * 0.28f).coerceIn(0.65f, 1.25f) else (theme.bgIntensity * 0.88f).coerceIn(0.15f, 1.25f)
        satM.timesAssign(ColorMatrix(floatArrayOf(k,0f,0f,0f,0f, 0f,k,0f,0f,0f, 0f,0f,k,0f,0f, 0f,0f,0f,1f,0f)))
        ColorFilter.colorMatrix(satM)
    }

    val baseBg by animateColorAsState(
        when {
            isLight && (theme.colorMode == ThemeColorMode.AMOLED || isMono) -> Color.White
            isLight -> rc.bgBase
            theme.colorMode == ThemeColorMode.AMOLED || isMono -> Color.Black
            else -> Color(0xFF0A0B0F)
        },
        tween(380), label = "basebg"
    )
    val showBlur = theme.bgStyle == BgStyle.BLUR_COVER && blurred != null
    val showGrad = theme.bgStyle == BgStyle.GRADIENT || (theme.bgStyle == BgStyle.BLUR_COVER && blurred == null)
    val showSolid = theme.bgStyle == BgStyle.SOLID && theme.colorMode != ThemeColorMode.AMOLED && !isMono

    val blurAlpha by animateFloatAsState(if (showBlur) 1f else 0f, tween(380), label = "ba")
    val gradAlpha by animateFloatAsState(if (showGrad) 1f else 0f, tween(380), label = "ga")
    val solidAlpha by animateFloatAsState(if (showSolid) 1f else 0f, tween(380), label = "sa")

    Box(Modifier.fillMaxSize().background(baseBg)) {
        if (blurAlpha > 0.01f && blurred != null) {
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = blurAlpha }) {
                Crossfade(targetState = blurred, animationSpec = tween(420), label = "bgblur") { img ->
                    if (img != null) {
                        Image(
                            bitmap = img, contentDescription = null, contentScale = ContentScale.Crop,
                            filterQuality = FilterQuality.Low,
                            colorFilter = blurColorFilter,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
                Box(
                    Modifier.fillMaxSize().background(
                        if (isLight) Brush.verticalGradient(
                            0f to Color(0xFFF7F8FC).copy(alpha = 0.68f),
                            0.36f to Color(0xFFF5F6FA).copy(alpha = 0.62f),
                            0.74f to Color(0xFFF3F5FA).copy(alpha = 0.78f),
                            1f to Color(0xFFF1F3F9).copy(alpha = 0.88f)
                        ) else Brush.verticalGradient(
                            0f to Color.Black.copy(alpha = 0.24f),
                            0.28f to Color.Transparent,
                            0.68f to Color.Black.copy(alpha = 0.08f),
                            1f to Color.Black.copy(alpha = 0.44f)
                        )
                    )
                )
            }
        }
        if (gradAlpha > 0.01f) {
            val topC = if (isLight) lerp(rc.bgBase, accent, (0.10f + theme.gradientTint * 0.22f).coerceIn(0.06f, 0.34f)) else lerp(bgTop, accent, (theme.gradientTint * 0.35f).coerceIn(0f, 0.45f))
            val midC = if (isLight) lerp(rc.bgBase, bgTop, 0.22f) else bgMid
            val botC = if (isLight) rc.bgBase else Color.Black.copy(alpha = (0.35f + theme.scrimDarkness * 0.65f).coerceIn(0.3f, 1f))
            val grad = if (theme.gradientAngled) Brush.linearGradient(listOf(topC, midC, botC), Offset.Zero, Offset(1100f, 2200f))
            else Brush.verticalGradient(0f to topC, 0.55f to midC, 1f to botC)
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = gradAlpha }.background(grad))
        }
        if (solidAlpha > 0.01f) {
            Box(
                Modifier.fillMaxSize().graphicsLayer { alpha = solidAlpha }
                    .background(if (isLight) Brush.verticalGradient(0f to lerp(rc.bgBase, accent, 0.12f), 0.45f to rc.bgBase) else Brush.verticalGradient(0f to bgTop.copy(alpha = 0.28f), 0.45f to Color(0xFF0A0B0F)))
            )
        }
        val showBotGrad = theme.bottomGradStrength > 0 && (isPlayerScreen || theme.bottomGradForLists)
        val botTarget = remember(theme.bottomGradColor, bgTop, accent, isLight) {
            val raw = if (theme.bottomGradColor != 0) Color(theme.bottomGradColor) else lerp(bgTop, accent, 0.22f)
            if (isLight) lerp(rc.bgBase, raw, 0.26f) else raw
        }
        val botColor by animateColorAsState(botTarget, tween(380), label = "botgcol")
        val botFrac by animateFloatAsState(if (showBotGrad) theme.bottomGradStrength / 10f else 0f, tween(320), label = "botgfrac")
        if (botFrac > 0.005f) {
            val startY = (0.74f - botFrac * 0.68f).coerceIn(0.02f, 0.74f)
            val maxA = (0.84f + botFrac * 0.16f).coerceIn(0.84f, 1.0f)
            val span = 1f - startY
            Box(
                Modifier.fillMaxSize().background(
                    Brush.verticalGradient(
                        startY to Color.Transparent,
                        (startY + span * 0.28f) to botColor.copy(alpha = maxA * 0.18f),
                        (startY + span * 0.56f) to botColor.copy(alpha = maxA * 0.56f),
                        (startY + span * 0.82f) to botColor.copy(alpha = maxA * 0.88f),
                        1f to botColor.copy(alpha = maxA)
                    )
                )
            )
        }
    }
}

@Composable
internal fun OnAirCoverOverlay(accent: Color, isRequestBusy: Boolean = false, modifier: Modifier = Modifier) {
    val s = LocalStrings.current
    val aiUi by AiDjController.uiState.collectAsState()
    val aiCfg by AiDjStore.config.collectAsState()

    Column(
        modifier = modifier.fillMaxWidth().padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        AnimatedVisibility(
            visible = aiUi.isSpeaking || aiUi.isLiveLoading || isRequestBusy,
            enter = fadeIn(tween(220)) + scaleIn(tween(220), initialScale = 0.88f),
            exit = fadeOut(tween(180)) + scaleOut(tween(180), targetScale = 0.88f)
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(Color.Black.copy(alpha = 0.76f))
                    .border(0.8.dp, accent.copy(alpha = 0.65f), RoundedCornerShape(50))
                    .clickable { DjEngine.cancelDjRequest(); AiDjController.stopSpeaking(startPendingTrack = true) }
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(if (aiUi.isSpeaking) Color(0xFFEF4444) else accent))
                Text(
                    if (aiUi.isSpeaking) s.onAirTapMute else if (isRequestBusy) (if (s.isEn) "AI DJ is curating wave..." else "AI DJ собирает волну...") else s.aiDjPrepping,
                    color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold
                )
            }
        }

        AnimatedVisibility(
            visible = aiUi.isSpeaking && aiCfg.showSubtitles && aiUi.currentScript.isNotBlank(),
            enter = fadeIn(tween(240)) + slideInVertically(tween(240)) { -it / 6 },
            exit = fadeOut(tween(180))
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color.Black.copy(alpha = 0.68f))
                    .border(0.6.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(14.dp))
                    .clickable { AiDjController.stopSpeaking(startPendingTrack = true) }
                    .padding(horizontal = 12.dp, vertical = 9.dp)
            ) {
                Text(
                    text = aiUi.currentScript,
                    color = Color.White.copy(alpha = 0.96f),
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
internal fun MixBadge(accent: Color, styleLabel: String = "", modifier: Modifier = Modifier, showPercent: Boolean = true) {
    val progress by DjEngine.mixProgress.collectAsState()
    val pct = (progress * 100).toInt()
    val lbl = when {
        !showPercent && styleLabel.isNotBlank() -> "MIX · $styleLabel"
        !showPercent -> "MIX"
        styleLabel.isNotBlank() -> "MIX · $styleLabel · $pct%"
        else -> "MIX · $pct%"
    }
    Box(
        modifier.clip(RoundedCornerShape(50))
            .background(Color.Black.copy(alpha = 0.74f))
            .border(0.6.dp, accent.copy(alpha = 0.45f), RoundedCornerShape(50))
            .padding(horizontal = 12.dp, vertical = 5.dp)
    ) {
        Text(lbl, color = accent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun DjScreen(
    hasAudioPerm: Boolean = true,
    isForeground: Boolean = true,
    initialOnboarding: Boolean = false,
    onRequestAudioPerm: () -> Unit = {},
    onExportBackup: (Boolean) -> Unit = {},
    onImportBackup: () -> Unit = {},
    pendingBackupImport: Pair<String, BackupPreview>? = null,
    onClearPendingBackup: () -> Unit = {},
    onToggle: () -> Unit, onPrev: () -> Unit, onNextQuick: () -> Unit,
    onMix: () -> Unit, onVibe: () -> Unit, onSeek: (Long) -> Unit,
    onRescan: () -> Unit, onImportIndex: () -> Unit, onImportLrc: (Track) -> Unit, onImportEqPreset: () -> Unit,
    onAddPlaylistFolder: () -> Unit, onAddPlaylistFile: () -> Unit,
    onRequestFileWrite: (Uri, (Boolean) -> Unit) -> Unit = { _, cb -> cb(false) },
    onRequestFileDelete: (Uri, (Boolean) -> Unit) -> Unit = { _, cb -> cb(false) },
    onPickCoverImage: ((Uri) -> Unit) -> Unit = {},
    onExportLyricsFile: (String, String) -> Unit = { _, _ -> },
    onImportVisualizerPreset: () -> Unit = {},
    onExportVisualizerPreset: (String, String) -> Unit = { _, _ -> }
) {
    val st by DjEngine.state.collectAsState()
    val updState by AppUpdater.state.collectAsState()
    val favIds by FavoritesStore.ids.collectAsState()
    val theme by ThemeStore.config.collectAsState()
    val rc = LocalResonaColors.current
    val eqActive by remember { EqStore.config.map { it.anyDspActive }.distinctUntilChanged() }
        .collectAsState(initial = EqStore.config.value.anyDspActive)
    val pcConnected by remember { PhoneConnectManager.state.map { it.pcConnected }.distinctUntilChanged() }
        .collectAsState(initial = PhoneConnectManager.state.value.pcConnected)
    val pcRemoteActive by remember { PhoneConnectManager.state.map { it.controlPcMode && it.pcConnected }.distinctUntilChanged() }
        .collectAsState(initial = PhoneConnectManager.state.value.let { it.controlPcMode && it.pcConnected })
    val outState by AudioProfileManager.state.collectAsState()
    val radioCfg by RadioStore.config.collectAsState()
    val radioLikedKeys by remember { RadioEngine.uiState.map { it.likedKeys }.distinctUntilChanged() }
        .collectAsState(initial = RadioEngine.uiState.value.likedKeys)
    val s = remember(theme.appLanguage) { stringsFor(theme.appLanguage) }
    val ctx = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()

    var activeScreen by remember { mutableStateOf(ActiveScreen.PLAYER) }
    var libraryTab by remember { mutableIntStateOf(1) }
    var settingsSection by UiSessionState.settingsSectionState
    var trackModal by remember { mutableStateOf<Triple<Track, TrackModalKind, UserPlaylist?>?>(null) }
    var showLyricsEditor by remember { mutableStateOf(false) }
    var showFolders by remember { mutableStateOf(false) }
    var showDjRequest by remember { mutableStateOf(false) }
    var showQueueSheet by remember { mutableStateOf(false) }
    var showSleepTimer by remember { mutableStateOf(false) }
    var showOutputSheet by remember { mutableStateOf(false) }
    var showOnboarding by remember { mutableStateOf(initialOnboarding) }
    var showSpotlightTour by remember { mutableStateOf(false) }
    var showUpdateSheet by remember { mutableStateOf(false) }
    var showDeskMode by remember { mutableStateOf(false) }
    var autoUpdatePromptTag by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(updState.hasUpdate, updState.latest?.tagName, showOnboarding, showDeskMode, showLyricsEditor, showUpdateSheet) {
        val tag = updState.latest?.tagName?.trim().orEmpty()
        if (!updState.hasUpdate || tag.isEmpty() || showOnboarding || showDeskMode || showLyricsEditor || showUpdateSheet) return@LaunchedEffect
        val pr = ctx.applicationContext.getSharedPreferences("ai_dj_theme", Context.MODE_PRIVATE)
        if (pr.getString("upd_prompt_skip_tag", "") == tag) return@LaunchedEffect
        val lastTag = pr.getString("upd_prompt_last_tag", "") ?: ""
        val lastMs = pr.getLong("upd_prompt_last_ms", 0L)
        val now = System.currentTimeMillis()
        if (tag != lastTag || (now - lastMs) >= 24L * 3600_000L) {
            pr.edit().putLong("upd_prompt_last_ms", now).putString("upd_prompt_last_tag", tag).apply()
            autoUpdatePromptTag = tag
        }
    }
    var showInlineLyrics by remember { mutableStateOf(false) }
    var showVisualizerSheet by remember { mutableStateOf(false) }
    var addToPlaylistTrack by remember { mutableStateOf<Track?>(null) }
    val visCfg by VisualizerStore.config.collectAsState()
    val visPresets by VisualizerStore.presets.collectAsState()
    val activeVisPreset = remember(visCfg.activePresetId, visPresets) { VisualizerStore.activePreset(visCfg, visPresets) }
    val isVisStageOpen = visCfg.placement == VisualizerPlacement.IMMERSIVE && activeScreen == ActiveScreen.PLAYER && !showDeskMode && !showLyricsEditor && !showOnboarding
    val isLand = isLandscapeLayout()
    val playerUiActive = isForeground && !showDeskMode && !showLyricsEditor && !showOnboarding

    val darkImmersiveNow = activeScreen == ActiveScreen.LYRICS || showDeskMode || isVisStageOpen || showLyricsEditor
    val fullBleedTopDark = !isLand && activeScreen == ActiveScreen.PLAYER && theme.coverStyle == CoverStyle.FULL_BLEED
    SyncSystemBarsForMode(isLand = isLand, isDeskMode = showDeskMode || isVisStageOpen, isLightBars = rc.isLight && !darkImmersiveNow && !fullBleedTopDark, isLightNav = rc.isLight && !showDeskMode && !isVisStageOpen && !showLyricsEditor)
    LaunchedEffect(isLand) {
        if (isLand && activeScreen == ActiveScreen.LYRICS) {
            activeScreen = ActiveScreen.PLAYER
            showInlineLyrics = true
        } else if (!isLand && showInlineLyrics) {
            showInlineLyrics = false
            if (activeScreen == ActiveScreen.PLAYER) activeScreen = ActiveScreen.LYRICS
        }
    }

    var lastBackExitMs by remember { mutableLongStateOf(0L) }

    fun navigateTo(
        target: ActiveScreen,
        libCat: LibCategory? = null,
        libDrill: LibDrillDown? = null,
        clearLibDrill: Boolean = false,
        settingsSec: SettingsSection? = null,
        clearSettingsSec: Boolean = false,
        recordHistory: Boolean = true
    ) {
        val fromScreen = activeScreen

        if (target == ActiveScreen.LIBRARY) {
            if (libDrill != null && fromScreen != ActiveScreen.LIBRARY) {
                UiSessionState.libSavedBeforeReturn = LibNavEntry(
                    UiSessionState.libCategoryState.value,
                    UiSessionState.libDrillState.value
                )
                UiSessionState.libReturnScreen = fromScreen
                UiSessionState.libReturnDrill = libDrill
                if (libCat != null) UiSessionState.libCategoryState.value = libCat
                UiSessionState.libDrillState.value = libDrill
            } else if (libDrill != null && fromScreen == ActiveScreen.LIBRARY) {
                if (recordHistory && (UiSessionState.libCategoryState.value != (libCat ?: UiSessionState.libCategoryState.value) || UiSessionState.libDrillState.value != libDrill)) {
                    UiSessionState.pushLibNav(UiSessionState.libCategoryState.value, UiSessionState.libDrillState.value)
                }
                UiSessionState.clearLibReturn()
                if (libCat != null) UiSessionState.libCategoryState.value = libCat
                UiSessionState.libDrillState.value = libDrill
            } else {
                if (fromScreen != ActiveScreen.LIBRARY) UiSessionState.clearLibReturn()
                if (libCat != null) UiSessionState.libCategoryState.value = libCat
                if (clearLibDrill) UiSessionState.libDrillState.value = null
            }
        }

        if (target == ActiveScreen.SETTINGS) {
            if (settingsSec != null && fromScreen != ActiveScreen.SETTINGS) {
                UiSessionState.settingsReturnScreen = fromScreen
                UiSessionState.settingsReturnSection = settingsSec
                settingsSection = settingsSec
            } else {
                if (fromScreen != ActiveScreen.SETTINGS) UiSessionState.clearSettingsReturn()
                if (clearSettingsSec) settingsSection = null
                else if (settingsSec != null) settingsSection = settingsSec
            }
        }

        activeScreen = target
    }

    fun popBack(): Boolean = when (activeScreen) {
        ActiveScreen.LYRICS -> {
            activeScreen = ActiveScreen.PLAYER
            true
        }
        ActiveScreen.LIBRARY -> {
            val retScreen = UiSessionState.libReturnScreen
            val retDrill = UiSessionState.libReturnDrill
            if (retScreen != null && UiSessionState.libDrillState.value == retDrill) {
                val saved = UiSessionState.libSavedBeforeReturn
                UiSessionState.clearLibReturn()
                if (saved != null) {
                    UiSessionState.libCategoryState.value = saved.cat
                    UiSessionState.libDrillState.value = saved.drill
                } else {
                    UiSessionState.libDrillState.value = null
                }
                activeScreen = retScreen
                true
            } else {
                val cur = LibNavEntry(UiSessionState.libCategoryState.value, UiSessionState.libDrillState.value)
                var popped = false
                while (UiSessionState.libBackStack.isNotEmpty()) {
                    val prev = UiSessionState.libBackStack.removeLast()
                    if (prev != cur) {
                        UiSessionState.libCategoryState.value = prev.cat
                        UiSessionState.libDrillState.value = prev.drill
                        popped = true
                        break
                    }
                }
                when {
                    popped -> true
                    UiSessionState.libDrillState.value != null -> {
                        UiSessionState.libDrillState.value = null
                        true
                    }
                    UiSessionState.libCategoryState.value != LibCategory.HOME -> {
                        UiSessionState.libCategoryState.value = LibCategory.HOME
                        true
                    }
                    else -> {
                        activeScreen = ActiveScreen.PLAYER
                        true
                    }
                }
            }
        }
        ActiveScreen.SETTINGS -> {
            val retScreen = UiSessionState.settingsReturnScreen
            val retSec = UiSessionState.settingsReturnSection
            if (retScreen != null && settingsSection == retSec) {
                UiSessionState.clearSettingsReturn()
                settingsSection = null
                activeScreen = retScreen
                true
            } else if (!isLand && settingsSection != null) {
                var popped = false
                while (UiSessionState.settingsBackStack.isNotEmpty()) {
                    val prev = UiSessionState.settingsBackStack.removeLast()
                    if (prev != settingsSection) {
                        settingsSection = prev
                        popped = true
                        break
                    }
                }
                if (!popped) settingsSection = null
                true
            } else {
                UiSessionState.settingsBackStack.clear()
                activeScreen = ActiveScreen.PLAYER
                true
            }
        }
        ActiveScreen.EQUALIZER -> {
            if (UiSessionState.eqPage != 0) {
                UiSessionState.eqPage = 0
                true
            } else {
                activeScreen = ActiveScreen.PLAYER
                true
            }
        }
        ActiveScreen.SEARCH -> {
            if (UiSessionState.searchQueryState.value.isNotEmpty() || UiSessionState.searchFilterState.value != null) {
                UiSessionState.searchQueryState.value = ""
                UiSessionState.searchFilterState.value = null
                true
            } else {
                activeScreen = ActiveScreen.PLAYER
                true
            }
        }
        ActiveScreen.PLAYER -> false
    }

    fun openSettings(sec: SettingsSection? = null) {
        navigateTo(ActiveScreen.SETTINGS, settingsSec = sec, clearSettingsSec = (sec == null))
    }

    BackHandler(enabled = !showOnboarding) {
        when {
            showDeskMode -> showDeskMode = false
            isVisStageOpen -> VisualizerStore.exitImmersive()
            showLyricsEditor -> showLyricsEditor = false
            showSpotlightTour -> { showSpotlightTour = false; activeScreen = ActiveScreen.PLAYER }
            activeScreen == ActiveScreen.PLAYER && showInlineLyrics -> showInlineLyrics = false
            else -> {
                if (!popBack()) {
                    val now = System.currentTimeMillis()
                    if (now - lastBackExitMs <= 2200L) {
                        lastBackExitMs = 0L
                        var c = ctx
                        while (c is android.content.ContextWrapper && c !is android.app.Activity) c = c.baseContext
                        val act = c as? android.app.Activity
                        if (act != null && !act.moveTaskToBack(true)) act.finish()
                    } else {
                        lastBackExitMs = now
                        Haptics.tick(ctx, view)
                        AppToast.show(if (s.isEn) "Press back again to exit" else "Нажми ещё раз для выхода")
                    }
                }
            }
        }
    }

    val pageCount = st.queue.size.coerceAtLeast(1)
    val pagerState = rememberPagerState(initialPage = st.queueIndex.coerceIn(0, pageCount - 1), pageCount = { pageCount })
    var syncing by remember { mutableStateOf(false) }
    var userSwiped by remember { mutableStateOf(false) }
    LaunchedEffect(st.libraryRev) { if (st.allTracks.isNotEmpty()) { PlaylistStore.refresh(ctx, st.allTracks); GenreStore.ensureResolved(ctx, st.allTracks) } }
    var lastVisTrackId by remember { mutableLongStateOf(Long.MIN_VALUE) }
    LaunchedEffect(st.current?.id, visCfg.placement, visCfg.autoCycle) {
        val cid = st.current?.id ?: return@LaunchedEffect
        val prev = lastVisTrackId
        lastVisTrackId = cid
        if (prev != Long.MIN_VALUE && prev != cid && visCfg.isActive && visCfg.autoCycle == VisualizerAutoCycle.PER_TRACK) {
            VisualizerStore.nextPreset()
        }
    }
    LaunchedEffect(visCfg.placement, visCfg.autoCycle, st.isPlaying, isForeground) {
        val sec = visCfg.autoCycle.sec
        if (!visCfg.isActive || sec <= 0 || !st.isPlaying || !isForeground) return@LaunchedEffect
        while (true) {
            kotlinx.coroutines.delay(sec * 1000L)
            VisualizerStore.nextPreset()
        }
    }
    val hasQueue = st.queue.isNotEmpty()
    val curScreenState by rememberUpdatedState(activeScreen)

    LaunchedEffect(pagerState.interactionSource) {
        pagerState.interactionSource.interactions.collect { inter ->
            if (inter is androidx.compose.foundation.interaction.DragInteraction.Start) {
                userSwiped = true
            }
        }
    }

    LaunchedEffect(st.queueIndex, hasQueue, activeScreen, showDeskMode) {
        if (hasQueue && st.queueIndex in st.queue.indices &&
            (pagerState.currentPage != st.queueIndex || abs(pagerState.currentPageOffsetFraction) > 0.001f)
        ) {
            syncing = true
            userSwiped = false
            try {
                if (activeScreen != ActiveScreen.PLAYER || showDeskMode || abs(pagerState.currentPage - st.queueIndex) > 2) {
                    pagerState.scrollToPage(st.queueIndex)
                } else {
                    pagerState.animateScrollToPage(st.queueIndex)
                }
            } finally {
                syncing = false
            }
        }
    }

    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.isScrollInProgress to pagerState.settledPage }.collect { (scrolling, page) ->
            if (!scrolling && userSwiped) {
                userSwiped = false
                if (!syncing && curScreenState == ActiveScreen.PLAYER) {
                    val cur = DjEngine.state.value
                    if (cur.queue.isNotEmpty() && page in cur.queue.indices && page != cur.queueIndex) {
                        Haptics.snap(ctx, view)
                        PlaybackRouter.jumpQueue(page)
                    }
                }
            }
        }
    }

    val conn by PhoneConnectManager.state.collectAsState()
    val jam by JamManager.state.collectAsState()
    val effPcRemote = pcRemoteActive && !jam.isActive
    val volumeHudVisible by remember { VolumeHudController.state.map { it.visible }.distinctUntilChanged() }
        .collectAsState(initial = VolumeHudController.state.value.visible)
    val dialogHostCount by VolumeHudController.dialogHostCount.collectAsState()
    val hasOutputPill = outState.hasExternalDevices ||
        outState.activeRoute != AudioOutputRoute.SPEAKER ||
        conn.pcConnected ||
        jam.isActive
    val hudDensity = androidx.compose.ui.platform.LocalDensity.current
    val hudImeOpen = WindowInsets.ime.getBottom(hudDensity) > 0
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    val kbController = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    LaunchedEffect(activeScreen) {
        if (activeScreen != ActiveScreen.SEARCH) {
            kbController?.hide()
            focusManager.clearFocus(force = true)
        }
    }
    val miniPlayerVisible = !isLand && activeScreen != ActiveScreen.PLAYER && (effPcRemote || st.current != null)
    val miniPlayerBottomInset = if (!isLand && (effPcRemote || st.current != null)) 76.dp else 0.dp
    val inlineVolumeInPlayer = !isLand && activeScreen == ActiveScreen.PLAYER &&
        hasOutputPill && dialogHostCount == 0 && !showDeskMode && !isVisStageOpen && !showOnboarding && !showLyricsEditor
    val inlineVolumeInMiniPlayer = miniPlayerVisible && !hudImeOpen &&
        dialogHostCount == 0 && !showDeskMode && !isVisStageOpen && !showOnboarding && !showLyricsEditor
    val floatingVolumeAtBottom = !isLand
    val shownTrack = if (activeScreen == ActiveScreen.PLAYER && !showDeskMode && !effPcRemote) {
        st.queue.getOrNull(pagerState.currentPage) ?: st.current
    } else {
        st.current
    }
    val unified = rememberUnifiedPlayerState(st, conn, jam, shownTrack)
    val lyricsTrack = remember(unified.isPcRemote, unified.matchedLocalTrack, unified.trackId, unified.title, unified.artist, unified.durMs, shownTrack) {
        if (!unified.isPcRemote) shownTrack
        else unified.matchedLocalTrack ?: if (unified.title.isNotBlank()) {
            val keyHash = "${unified.artist.trim().lowercase()}::${unified.title.trim().lowercase()}".hashCode().toLong()
            val rawId = if (unified.trackId != 0L) unified.trackId else keyHash
            val safeId = -1_000_000L - abs(if (rawId == Long.MIN_VALUE) 1L else rawId)
            Track(
                id = safeId,
                uri = Uri.EMPTY,
                title = unified.title,
                artist = unified.artist,
                durationMs = unified.durMs,
                fileName = ""
            )
        } else null
    }
    val lyricsRev by LyricsLoader.revision.collectAsState()
    val artRev by TrackMetaStore.artworkRevision.collectAsState()
    var localVisuals by remember(shownTrack?.id, artRev) { mutableStateOf(shownTrack?.let { ArtworkLoader.getCached(it.id) } ?: TrackVisuals()) }
    var lyrics by remember(lyricsTrack?.id, lyricsRev) { mutableStateOf(lyricsTrack?.let { LyricsLoader.getCached(it.id) }) }

    LaunchedEffect(shownTrack?.id, artRev, unified.isPcRemote) {
        if (!unified.isPcRemote && shownTrack != null) {
            localVisuals = ArtworkLoader.load(ctx, shownTrack)
        }
    }
    LaunchedEffect(lyricsTrack?.id, lyricsRev, theme.lyricsOnlineRich, unified.isPcRemote) {
        val lt = lyricsTrack
        if (lt != null) {
            val localLyr = LyricsLoader.load(ctx, lt, allowOnline = false)
            lyrics = localLyr
            val allowOnlineNow = theme.lyricsOnlineRich || (unified.isPcRemote && unified.matchedLocalTrack == null)
            if (allowOnlineNow && !localLyr.isRichSynced) {
                if (!unified.isPcRemote && lt.id != st.current?.id) kotlinx.coroutines.delay(450L)
                lyrics = LyricsLoader.load(ctx, lt, allowOnline = true)
            }
        } else {
            lyrics = TrackLyrics()
            showInlineLyrics = false
            if (activeScreen == ActiveScreen.LYRICS) activeScreen = ActiveScreen.PLAYER
        }
    }
    val visuals = if (unified.isPcRemote) unified.toTrackVisuals() else localVisuals

    val palette = remember(rc.isLight, theme.colorMode, theme.customAccentColor, visuals.bgTop, visuals.bgMid, visuals.accent) {
        if (rc.isLight) {
            when (theme.colorMode) {
                ThemeColorMode.COVER -> {
                    val acc = adaptAccentForLight(visuals.accent)
                    Triple(lerp(rc.bgBase, acc, 0.22f), rc.bgBase, acc)
                }
                ThemeColorMode.AMOLED -> Triple(Color.White, Color.White, adaptAccentForLight(visuals.accent))
                ThemeColorMode.MATERIAL_YOU -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val dyn = dynamicLightColorScheme(ctx)
                    Triple(dyn.primaryContainer, dyn.background, dyn.primary)
                } else Triple(Color(0xFFE7E0FF), rc.bgBase, Color(0xFF5A44A6))
                ThemeColorMode.CUSTOM -> {
                    val acc = adaptAccentForLight(Color(if (theme.customAccentColor != 0) theme.customAccentColor else 0xFF6366F1.toInt()), preserveCustom = true)
                    Triple(lerp(rc.bgBase, acc, 0.18f), rc.bgBase, acc)
                }
                ThemeColorMode.MONOCHROME -> Triple(Color(0xFFE9ECF2), rc.bgBase, Color(0xFF1A1D26))
            }
        } else {
            when (theme.colorMode) {
                ThemeColorMode.COVER -> Triple(visuals.bgTop, visuals.bgMid, visuals.accent)
                ThemeColorMode.AMOLED -> Triple(Color.Black, Color.Black, visuals.accent)
                ThemeColorMode.MATERIAL_YOU -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val dyn = dynamicDarkColorScheme(ctx)
                    Triple(dyn.primaryContainer, dyn.secondaryContainer, dyn.primary)
                } else Triple(Color(0xFF2B2340), Color(0xFF171324), Color(0xFFD0BCFF))
                ThemeColorMode.CUSTOM -> {
                    val acc = Color(if (theme.customAccentColor != 0) theme.customAccentColor else 0xFF6366F1.toInt())
                    Triple(lerp(acc, Color(0xFF0E1119), 0.72f), lerp(acc, Color(0xFF0A0B0F), 0.86f), acc)
                }
                ThemeColorMode.MONOCHROME -> Triple(Color(0xFF1C1E24), Color(0xFF0A0B0F), Color(0xFFE5E7EB))
            }
        }
    }
    val bgTop by animateColorAsState(palette.first, tween(420), label = "top")
    val bgMid by animateColorAsState(palette.second, tween(420), label = "mid")
    val accent by animateColorAsState(palette.third, tween(420), label = "acc")
    val dockBg by animateColorAsState(
        when {
            rc.isLight && activeScreen == ActiveScreen.PLAYER -> rc.dockSolid.copy(alpha = 0.76f)
            rc.isLight -> rc.dockSolid.copy(alpha = 0.95f)
            activeScreen == ActiveScreen.PLAYER && theme.bottomGradStrength > 0 -> Color.Black.copy(alpha = 0.20f)
            activeScreen == ActiveScreen.PLAYER -> Color.Black.copy(alpha = 0.28f)
            theme.bottomGradStrength > 0 && theme.bottomGradForLists -> Color(0xFF0A0D14).copy(alpha = 0.52f)
            else -> Color(0xFF0A0D14).copy(alpha = 0.96f)
        },
        tween(220), label = "dockbg"
    )

    CompositionLocalProvider(LocalStrings provides s, LocalAppForeground provides isForeground, LocalMiniPlayerBottomInset provides miniPlayerBottomInset) {
        Box(Modifier.fillMaxSize().background(bgMid)) {
            if (!(activeScreen == ActiveScreen.LYRICS && theme.lyricsFluidBg)) {
                PlayerBackground(visuals.trackId, visuals.bgBitmap, visuals.defaultBlurBg, theme, bgTop, bgMid, accent, activeScreen == ActiveScreen.PLAYER)
            }
            if (visCfg.placement == VisualizerPlacement.BACKGROUND && activeScreen == ActiveScreen.PLAYER && !showDeskMode && !showLyricsEditor && !showOnboarding) {
                VisualizerSurfaceView(
                    preset = activeVisPreset,
                    config = visCfg,
                    accent = accent,
                    secondary = bgTop,
                    isPlaying = unified.isPlaying,
                    isUiActive = playerUiActive,
                    keepAliveWhenPaused = showVisualizerSheet,
                    modifier = Modifier.fillMaxSize().graphicsLayer { alpha = visCfg.opacity.coerceIn(0.25f, 1f) }
                )
                Box(
                    Modifier.fillMaxSize().background(
                        Brush.verticalGradient(
                            0f to Color.Black.copy(alpha = 0.22f),
                            0.45f to Color.Black.copy(alpha = 0.12f),
                            1f to Color.Black.copy(alpha = 0.54f)
                        )
                    )
                )
            }

            val mainScreenContent: @Composable () -> Unit = {
                    AnimatedContent(
                        targetState = activeScreen,
                        transitionSpec = {
                            val fromIdx = initialState.tabIndex()
                            val toIdx = targetState.tabIndex()
                            when {
                                targetState == ActiveScreen.LYRICS -> {
                                    (fadeIn(tween(230, easing = FastOutSlowInEasing)) +
                                        slideInVertically(tween(250, easing = FastOutSlowInEasing)) { it / 20 } +
                                        scaleIn(tween(250, easing = FastOutSlowInEasing), initialScale = 0.97f)) togetherWith
                                        (fadeOut(tween(140, easing = FastOutSlowInEasing)) +
                                            scaleOut(tween(180, easing = FastOutSlowInEasing), targetScale = 0.95f))
                                }
                                initialState == ActiveScreen.LYRICS -> {
                                    (fadeIn(tween(220, delayMillis = 35, easing = FastOutSlowInEasing)) +
                                        scaleIn(tween(240, easing = FastOutSlowInEasing), initialScale = 0.96f)) togetherWith
                                        (fadeOut(tween(130, easing = FastOutSlowInEasing)) +
                                            slideOutVertically(tween(180, easing = FastOutSlowInEasing)) { it / 20 })
                                }
                                initialState == ActiveScreen.PLAYER && toIdx >= 0 -> {
                                    (fadeIn(tween(220, delayMillis = 35, easing = FastOutSlowInEasing)) +
                                        slideInVertically(tween(250, easing = FastOutSlowInEasing)) { it / 16 }) togetherWith
                                        (fadeOut(tween(115, easing = FastOutSlowInEasing)) +
                                            scaleOut(tween(170, easing = FastOutSlowInEasing), targetScale = 0.94f))
                                }
                                targetState == ActiveScreen.PLAYER && fromIdx >= 0 -> {
                                    (fadeIn(tween(220, delayMillis = 35, easing = FastOutSlowInEasing)) +
                                        scaleIn(tween(250, easing = FastOutSlowInEasing), initialScale = 0.94f)) togetherWith
                                        (fadeOut(tween(110, easing = FastOutSlowInEasing)) +
                                            slideOutVertically(tween(160, easing = FastOutSlowInEasing)) { it / 16 })
                                }
                                fromIdx >= 0 && toIdx >= 0 -> {
                                    val forward = toIdx > fromIdx
                                    (fadeIn(tween(200, delayMillis = 25, easing = FastOutSlowInEasing)) +
                                        slideInHorizontally(tween(230, easing = FastOutSlowInEasing)) { if (forward) it / 12 else -it / 12 }) togetherWith
                                        (fadeOut(tween(105, easing = FastOutSlowInEasing)) +
                                            slideOutHorizontally(tween(160, easing = FastOutSlowInEasing)) { if (forward) -it / 18 else it / 18 })
                                }
                                else -> {
                                    fadeIn(tween(200, easing = FastOutSlowInEasing)) togetherWith
                                        fadeOut(tween(120, easing = FastOutSlowInEasing))
                                }
                            }
                        },
                        label = "mainScreen"
                    ) { screen ->
                        when (screen) {
                            ActiveScreen.PLAYER -> if (isLand) {
                                LandscapePlayerView(
                                    st = st,
                                    unified = unified,
                                    shownTrack = if (unified.isPcRemote) lyricsTrack else shownTrack,
                                    lyrics = lyrics,
                                    theme = theme,
                                    favIds = favIds,
                                    radioCfg = radioCfg,
                                    radioLikedKeys = radioLikedKeys,
                                    pagerState = pagerState,
                                    artRev = artRev,
                                    bgTop = bgTop,
                                    accent = accent,
                                    showInlineLyrics = showInlineLyrics,
                                    isUiActive = playerUiActive,
                                    onToggleInlineLyrics = { showInlineLyrics = !showInlineLyrics },
                                    onImportLrc = onImportLrc,
                                    onRefreshLyrics = { tr, hard -> LyricsLoader.invalidateForRefresh(ctx, tr.id, hardClear = hard) },
                                    onOpenLyricsEditor = { showLyricsEditor = true },
                                    onToggle = { PlaybackRouter.togglePlay(ctx) },
                                    onPrev = { PlaybackRouter.prev(ctx) },
                                    onNextQuick = { PlaybackRouter.next(ctx) },
                                    onMix = { PlaybackRouter.mixNow(ctx) },
                                    onVibe = { PlaybackRouter.vibe(ctx) },
                                    onSeek = { PlaybackRouter.seekTo(it) },
                                    onOpenLibrary = { libraryTab = 1; navigateTo(ActiveScreen.LIBRARY) },
                                    onOpenOutputSheet = { Haptics.tick(ctx, view); showOutputSheet = true },
                                    onOpenTrackMenu = { tr -> trackModal = Triple(tr, TrackModalKind.MENU, null) },
                                    onOpenDjRequest = { showDjRequest = true },
                                    onOpenAddToPlaylist = { tr -> addToPlaylistTrack = tr },
                                    onOpenQueue = { showQueueSheet = true },
                                    onOpenSleepTimer = { showSleepTimer = true },
                                    onOpenDeskMode = { showDeskMode = true },
                                    eqActive = eqActive,
                                    pcConnected = pcConnected,
                                    onOpenEqualizer = { navigateTo(ActiveScreen.EQUALIZER) },
                                    onOpenPcSettings = { openSettings(SettingsSection.PC_CONNECT) },
                                    visCfg = visCfg,
                                    visPreset = activeVisPreset,
                                    visKeepAlive = showVisualizerSheet
                                )
                            } else {
                                val isFullBleed = theme.coverStyle == CoverStyle.FULL_BLEED
                                val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
                                BoxWithConstraints(
                                    Modifier.fillMaxSize().then(if (isFullBleed) Modifier else Modifier.statusBarsPadding()).padding(top = 0.dp, bottom = 6.dp)
                                ) {
                                    val cardCoverSize = (maxWidth - 24.dp).coerceAtMost(maxHeight * 0.54f)
                                    val coverSize = if (isFullBleed) (maxWidth + statusTop * 0.45f).coerceAtMost(maxHeight * 0.57f).coerceAtLeast(cardCoverSize) else cardCoverSize
                                    val horizPad = if (isFullBleed) 0.dp else ((maxWidth - coverSize) / 2f).coerceAtLeast(12.dp)
                                    val coverBoxH = if (isFullBleed) coverSize else coverSize + 12.dp
                                    val coverPlayScaleState = animateFloatAsState(
                                        targetValue = if (unified.isPlaying || isFullBleed) 1.0f else 0.955f,
                                        animationSpec = spring(if (unified.isPlaying) 0.60f else 0.80f, if (unified.isPlaying) 340f else 380f),
                                        label = "portCoverScale"
                                    )
                                    val coverShadowDpState = animateDpAsState(
                                        targetValue = if (isFullBleed) 0.dp else if (unified.isPlaying) 16.dp else 9.dp,
                                        animationSpec = spring(dampingRatio = 0.78f, stiffness = 360f),
                                        label = "portCoverShadow"
                                    )
                                    val fullBleedArtMod = if (isFullBleed) Modifier.graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen).drawWithContent {
                                        drawContent()
                                        drawRect(Brush.verticalGradient(0f to Color.Black, 0.66f to Color.Black, 0.86f to Color.Black.copy(alpha = 0.42f), 1f to Color.Transparent), blendMode = BlendMode.DstIn)
                                    } else Modifier

                                    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                                        Box(
                                            modifier = Modifier.fillMaxWidth().height(coverBoxH),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            CoverPulseHalo(
                                                enabled = theme.coverPulseHalo && !isFullBleed,
                                                isPlaying = unified.isPlaying,
                                                isUiActive = playerUiActive && activeScreen == ActiveScreen.PLAYER,
                                                isPcRemote = unified.isPcRemote,
                                                accent = accent,
                                                secondary = bgTop,
                                                cornerDp = theme.coverCornerDp,
                                                coverScaleProvider = { coverPlayScaleState.value },
                                                isScrollingProvider = { !unified.isPcRemote && pagerState.isScrollInProgress },
                                                pageOffsetProvider = { if (unified.isPcRemote) 0f else pagerState.currentPageOffsetFraction.absoluteValue },
                                                modifier = Modifier.size(coverSize)
                                            )
                                        if (unified.isPcRemote) {
                                            val shape = if (isFullBleed) RectangleShape else RoundedCornerShape(theme.coverCornerDp.dp)
                                            var pcDragX by remember { mutableFloatStateOf(0f) }
                                            val pcShift by animateFloatAsState((pcDragX * 0.35f).coerceIn(-90f, 90f), tween(80), label = "pcPortDrag")
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .height(coverBoxH)
                                                    .padding(horizontal = horizPad)
                                                    .pointerInput(Unit) {
                                                        var dy = 0f
                                                        detectVerticalDragGestures(
                                                            onDragStart = { dy = 0f },
                                                            onVerticalDrag = { _, a -> dy += a },
                                                            onDragEnd = {
                                                                if (dy < -100f) {
                                                                    libraryTab = 1
                                                                    navigateTo(ActiveScreen.LIBRARY)
                                                                } else if (dy > 100f) {
                                                                    Haptics.tick(ctx, view)
                                                                    navigateTo(ActiveScreen.LYRICS)
                                                                }
                                                            }
                                                        )
                                                    }
                                                    .pointerInput(Unit) {
                                                        detectHorizontalDragGestures(
                                                            onDragStart = { pcDragX = 0f },
                                                            onHorizontalDrag = { _, dx -> pcDragX += dx },
                                                            onDragEnd = {
                                                                if (pcDragX < -85f) { Haptics.snap(ctx, view); PlaybackRouter.next(ctx) }
                                                                else if (pcDragX > 85f) { Haptics.snap(ctx, view); PlaybackRouter.prev(ctx) }
                                                                pcDragX = 0f
                                                            },
                                                            onDragCancel = { pcDragX = 0f }
                                                        )
                                                    },
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Box(
                                                    modifier = Modifier
                                                        .fillMaxSize()
                                                        .padding(vertical = if (isFullBleed) 0.dp else 6.dp)
                                                        .graphicsLayer {
                                                            translationX = pcShift
                                                            val psc = coverPlayScaleState.value
                                                            scaleX = psc
                                                            scaleY = psc
                                                        }
                                                        .tourTarget("cover")
                                                        .graphicsLayer {
                                                            shadowElevation = coverShadowDpState.value.toPx()
                                                            this.shape = shape
                                                            clip = true
                                                            ambientShadowColor = Color.Black
                                                            spotShadowColor = Color.Black
                                                        }
                                                        .border(
                                                            if (isFullBleed) 0.dp else if (unified.isMixing) 2.dp else 0.5.dp,
                                                            if (unified.isMixing) accent else Color.White.copy(alpha = 0.14f),
                                                            shape
                                                        )
                                                        .background(if (isFullBleed) Color.Transparent else Color(0xFF161A25))
                                                ) {
                                                    Box(Modifier.fillMaxSize().then(fullBleedArtMod)) {
                                                        val img = unified.remoteArt
                                                        if (img != null) Image(img, "Cover", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                                                        else Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(bgTop, Color(0xFF10131C)))), contentAlignment = Alignment.Center) {
                                                            Text("RESONA PC", color = Color.White.copy(alpha = 0.28f), fontSize = 28.sp, fontWeight = FontWeight.Black, letterSpacing = 4.sp)
                                                        }
                                                        if (visCfg.placement == VisualizerPlacement.COVER) {
                                                            VisualizerSurfaceView(activeVisPreset, visCfg, accent, bgTop, unified.isPlaying, playerUiActive, showVisualizerSheet, Modifier.fillMaxSize().graphicsLayer { alpha = visCfg.opacity.coerceIn(0.35f, 1f) })
                                                        }
                                                        if (isFullBleed) Box(Modifier.fillMaxWidth().height(92.dp).background(Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.45f), 1f to Color.Transparent)))
                                                    }

                                                    Row(
                                                        Modifier.align(Alignment.TopEnd).then(if (isFullBleed) Modifier.statusBarsPadding() else Modifier).padding(12.dp).clip(RoundedCornerShape(50))
                                                            .background(Color.Black.copy(alpha = 0.68f))
                                                            .border(0.7.dp, accent.copy(alpha = 0.65f), RoundedCornerShape(50))
                                                            .clickable { Haptics.tick(ctx, view); showOutputSheet = true }
                                                            .padding(horizontal = 10.dp, vertical = 4.dp),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                                                    ) {
                                                        IconLaptop(accent, 12.dp)
                                                        Text("PC", color = accent, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp)
                                                    }
                                                    if (unified.isMixing) {
                                                        MixBadge(accent, unified.mixStyleLabel, Modifier.align(Alignment.BottomStart).padding(12.dp), showPercent = false)
                                                    }
                                                    Row(
                                                        modifier = Modifier.align(Alignment.BottomEnd).padding(10.dp),
                                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                        verticalAlignment = Alignment.CenterVertically
                                                    ) {
                                                        AnimatedVisibility(
                                                            visible = lyrics?.hasLyrics == true,
                                                            enter = fadeIn(tween(200)) + scaleIn(tween(200), initialScale = 0.85f),
                                                            exit = fadeOut(tween(140)) + scaleOut(tween(140), targetScale = 0.85f)
                                                        ) {
                                                            Box(
                                                                modifier = Modifier.size(34.dp).clip(CircleShape)
                                                                    .background(Color.Black.copy(alpha = 0.30f))
                                                                    .clickable { Haptics.tick(ctx, view); navigateTo(ActiveScreen.LYRICS) },
                                                                contentAlignment = Alignment.Center
                                                            ) { IconLyrics(Color.White, 17.dp) }
                                                        }
                                                        Box(
                                                            modifier = Modifier.size(34.dp).clip(CircleShape)
                                                                .background(Color.Black.copy(alpha = 0.30f))
                                                                .clickable {
                                                                    Haptics.tick(ctx, view)
                                                                    val m = unified.matchedLocalTrack
                                                                    if (m != null) trackModal = Triple(m, TrackModalKind.MENU, null)
                                                                    else showOutputSheet = true
                                                                },
                                                            contentAlignment = Alignment.Center
                                                        ) { IconMoreVert(Color.White, 18.dp) }
                                                    }
                                                }
                                            }
                                        } else {
                                            HorizontalPager(
                                                state = pagerState,
                                                contentPadding = PaddingValues(horizontal = horizPad),
                                                pageSpacing = if (isFullBleed) 0.dp else 12.dp,
                                                beyondViewportPageCount = 1,
                                                modifier = Modifier.fillMaxWidth().height(coverBoxH).pointerInput(Unit) {
                                                    var dy = 0f
                                                    detectVerticalDragGestures(
                                                        onDragStart = { dy = 0f },
                                                        onVerticalDrag = { _, a -> dy += a },
                                                        onDragEnd = {
                                                            if (dy < -100f) {
                                                                libraryTab = 1
                                                                navigateTo(ActiveScreen.LIBRARY)
                                                            } else if (dy > 100f) {
                                                                Haptics.tick(ctx, view)
                                                                navigateTo(ActiveScreen.LYRICS)
                                                            }
                                                        }
                                                    )
                                                }
                                            ) { page ->
                                                val pageTrack = st.queue.getOrNull(page)
                                                var pageVis by remember(pageTrack?.id, artRev) { mutableStateOf(pageTrack?.let { ArtworkLoader.getCached(it.id) } ?: TrackVisuals()) }
                                                LaunchedEffect(pageTrack?.id, artRev) { if (pageTrack != null) pageVis = ArtworkLoader.load(ctx, pageTrack) }
                                                val shape = if (isFullBleed) RectangleShape else RoundedCornerShape(theme.coverCornerDp.dp)
                                                Box(
                                                    Modifier.fillMaxSize().padding(vertical = if (isFullBleed) 0.dp else 6.dp).graphicsLayer {
                                                        val off = ((pagerState.currentPage - page) + pagerState.currentPageOffsetFraction).absoluteValue.coerceIn(0f, 1f)
                                                        if (isFullBleed) { alpha = 1f - 0.14f * off } else { val playSc = 1f - (1f - coverPlayScaleState.value) * (1f - off); val sc = (1f - 0.05f * off) * playSc; scaleX = sc; scaleY = sc; alpha = 1f - 0.22f * off }
                                                    },
                                                    contentAlignment = Alignment.Center
                                                ) {
                                                    Box(
                                                        modifier = Modifier.fillMaxSize()
                                                            .then(if (page == pagerState.currentPage) Modifier.tourTarget("cover") else Modifier)
                                                                                                                        .graphicsLayer {
                                                                shadowElevation = (if (isFullBleed) 0.dp else if (page == pagerState.currentPage) coverShadowDpState.value else 10.dp).toPx()
                                                                this.shape = shape
                                                                clip = true
                                                                ambientShadowColor = Color.Black
                                                                spotShadowColor = Color.Black
                                                            }
                                                            .border(
                                                                if (isFullBleed) 0.dp else if (st.isMixing && page == st.queueIndex) 2.dp else 0.5.dp,
                                                                if (st.isMixing && page == st.queueIndex) accent else Color.White.copy(alpha = 0.14f),
                                                                shape
                                                            )
                                                            .background(if (isFullBleed) Color.Transparent else Color(0xFF161A25))
                                                    ) {
                                                        Box(Modifier.fillMaxSize().then(fullBleedArtMod)) {
                                                            val img = pageVis.imageBitmap
                                                            if (img != null) Image(img, "Cover", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                                                            else Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(bgTop, Color(0xFF10131C)))), contentAlignment = Alignment.Center) {
                                                                Text("RESONA", color = Color.White.copy(alpha = 0.25f), fontSize = 34.sp, fontWeight = FontWeight.Black, letterSpacing = 5.sp)
                                                            }
                                                            if (page == pagerState.currentPage && visCfg.placement == VisualizerPlacement.COVER) {
                                                                VisualizerSurfaceView(activeVisPreset, visCfg, accent, bgTop, unified.isPlaying, playerUiActive, showVisualizerSheet, Modifier.fillMaxSize().graphicsLayer { alpha = visCfg.opacity.coerceIn(0.35f, 1f) })
                                                            }
                                                            if (isFullBleed) Box(Modifier.fillMaxWidth().height(92.dp).background(Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.45f), 1f to Color.Transparent)))
                                                        }

                                                        if (page == st.queueIndex) {
                                                            OnAirCoverOverlay(accent, st.isRequestBusy, Modifier.align(Alignment.TopStart).then(if (isFullBleed) Modifier.statusBarsPadding() else Modifier))
                                                        }
                                                        if (pageTrack?.isRadio == true || pageTrack?.isRemoteJam == true) {
                                                            Row(Modifier.align(Alignment.TopEnd).then(if (isFullBleed) Modifier.statusBarsPadding() else Modifier).padding(12.dp).clip(RoundedCornerShape(50)).background(Color.Black.copy(alpha = 0.68f)).border(0.7.dp, accent.copy(alpha = 0.65f), RoundedCornerShape(50)).padding(horizontal = 10.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                                                IconRadio(accent, 12.dp)
                                                                Text(
                                                                    if (pageTrack.isRemoteJam) "JAM · ${pageTrack.jamOwnerName.take(12)}" else "RADIO",
                                                                    color = accent, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.6.sp, maxLines = 1
                                                                )
                                                            }
                                                        }
                                                        if (st.isMixing && page == st.queueIndex) {
                                                            MixBadge(accent, st.activeMixStyleLabel, Modifier.align(Alignment.BottomStart).padding(12.dp))
                                                        }

                                                        Row(
                                                            modifier = Modifier.align(Alignment.BottomEnd).padding(10.dp),
                                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                            verticalAlignment = Alignment.CenterVertically
                                                        ) {
                                                            AnimatedVisibility(
                                                                visible = page == pagerState.currentPage && lyrics?.hasLyrics == true,
                                                                enter = fadeIn(tween(200)) + scaleIn(tween(200), initialScale = 0.85f),
                                                                exit = fadeOut(tween(140)) + scaleOut(tween(140), targetScale = 0.85f)
                                                            ) {
                                                                Box(
                                                                    modifier = Modifier.size(34.dp).clip(CircleShape)
                                                                        .background(Color.Black.copy(alpha = 0.30f))
                                                                        .clickable { navigateTo(ActiveScreen.LYRICS) },
                                                                    contentAlignment = Alignment.Center
                                                                ) { IconLyrics(Color.White, 17.dp) }
                                                            }
                                                            Box(
                                                                modifier = Modifier.size(34.dp).clip(CircleShape)
                                                                    .background(Color.Black.copy(alpha = 0.30f))
                                                                    .clickable { shownTrack?.let { Haptics.tick(ctx, view); trackModal = Triple(it, TrackModalKind.MENU, null) } },
                                                                contentAlignment = Alignment.Center
                                                            ) { IconMoreVert(Color.White, 18.dp) }
                                                        }
                                                    }
                                                }
                                            }
                                        }

                                        }

                                        Spacer(Modifier.height(if (isFullBleed) 2.dp else 8.dp))

                                        Row(Modifier.fillMaxWidth().padding(horizontal = 22.dp), verticalAlignment = Alignment.CenterVertically) {
                                            Column(Modifier.weight(1f)) {
                                                val titleMarq = if (theme.marqueeTrackTitle) Modifier.basicMarquee(iterations = Int.MAX_VALUE) else Modifier
                                                val titleOvf = if (theme.marqueeTrackTitle) TextOverflow.Clip else TextOverflow.Ellipsis
                                                Text(unified.title, color = rc.ink, fontSize = 21.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = titleOvf, modifier = titleMarq)
                                                Spacer(Modifier.height(2.dp))
                                                val subLine = if (unified.isPcRemote) {
                                                    buildString {
                                                        append(unified.artist)
                                                        if (unified.bpm > 0f) append(" · ${unified.bpm.toInt()} BPM")
                                                        if (unified.key.isNotBlank()) append(" · ${unified.key}")
                                                    }
                                                } else unified.artist
                                                Text(subLine, color = rc.inkAlpha(if (rc.isLight) 0.66f else 0.78f), fontSize = 14.sp, maxLines = 1, overflow = titleOvf, modifier = titleMarq)
                                            }
                                            if (!unified.isPcRemote && shownTrack?.isRadio == true) {
                                                val isLiked = RadioStore.normKey(shownTrack.artist, shownTrack.title) in radioLikedKeys
                                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 8.dp)) {
                                                    Box(Modifier.size(38.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.09f)).border(0.6.dp, Color.White.copy(alpha = 0.14f), CircleShape).clickable { Haptics.snap(ctx, view); RadioEngine.dislikeTrack(ctx, shownTrack); AppToast.show(if (s.isEn) "Skipped & hidden" else "Пропущено и скрыто") }, contentAlignment = Alignment.Center) { IconThumbDown(Color.White.copy(alpha = 0.84f), 17.dp) }
                                                    Box(Modifier.size(38.dp).clip(CircleShape).background(if (isLiked) Color(0xFFF43F5E).copy(alpha = 0.22f) else Color.White.copy(alpha = 0.09f)).border(0.7.dp, if (isLiked) Color(0xFFF43F5E).copy(alpha = 0.65f) else Color.White.copy(alpha = 0.14f), CircleShape).clickable { Haptics.snap(ctx, view); RadioEngine.likeTrack(ctx, shownTrack) }, contentAlignment = Alignment.Center) { IconHeart(if (isLiked) Color(0xFFF43F5E) else Color.White.copy(alpha = 0.90f), filled = isLiked, size = 18.dp) }
                                                }
                                            }
                                        }

                                        Spacer(Modifier.height(10.dp))

                                        PlayerActionRow(
                                            actions = theme.playerActions, st = st, unified = unified, lyrics = lyrics,
                                            favIds = favIds, radioCfg = radioCfg, radioLikedKeys = radioLikedKeys,
                                            eqActive = eqActive, pcConnected = pcConnected, accent = accent,
                                            btnSize = 44.dp, iconSize = 21.dp, enableTourTargets = true,
                                            onVibe = { PlaybackRouter.vibe(ctx) }, onOpenDjRequest = { showDjRequest = true },
                                            onOpenAddToPlaylist = { addToPlaylistTrack = it }, onOpenQueue = { showQueueSheet = true },
                                            onOpenSleepTimer = { showSleepTimer = true }, onMix = { PlaybackRouter.mixNow(ctx) },
                                            onOpenDeskMode = { showDeskMode = true }, onOpenLyrics = { navigateTo(ActiveScreen.LYRICS) },
                                            onOpenEqualizer = { navigateTo(ActiveScreen.EQUALIZER) },
                                            onOpenOutputSheet = { showOutputSheet = true }, onOpenPcSettings = { openSettings(SettingsSection.PC_CONNECT) },
                                            modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp)
                                        )

                                        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                                            Box(Modifier.fillMaxWidth().tourTarget("wave")) {
                                                PlayerWaveformSlot(
                                                    style = theme.waveformStyle, trackId = unified.trackId, peaks = unified.waveform,
                                                    durationMs = unified.durMs, isPlaying = unified.isPlaying, isMixing = unified.isMixing,
                                                    accent = accent, showRemaining = theme.showRemaining, mixMarkerMs = unified.mixMarkerMs,
                                                    isUiActive = playerUiActive, externalPosMs = if (unified.isPcRemote) unified.posMs else null,
                                                    externalSyncedAtMs = if (unified.isPcRemote) unified.syncedAtMs else 0L,
                                                    onToggle = { PlaybackRouter.togglePlay(ctx) }, onPrev = { PlaybackRouter.prev(ctx) },
                                                    onNext = { PlaybackRouter.next(ctx) }, onSeek = { PlaybackRouter.seekTo(it) }
                                                )
                                            }
                                        }

                                        if (hasOutputPill) {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .height(48.dp)
                                                    .padding(horizontal = 18.dp),
                                                contentAlignment = Alignment.CenterStart
                                            ) {
                                                PlayerOutputVolumeSlot(
                                                    dialogHostCount = dialogHostCount,
                                                    outState = outState,
                                                    conn = conn,
                                                    jam = jam,
                                                    accent = accent,
                                                    onOpenOutputSheet = { Haptics.tick(ctx, view); showOutputSheet = true }
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            ActiveScreen.LIBRARY -> {
                                LibraryScreenContent(
                                    st = st,
                                    accent = accent,
                                    tab = libraryTab,
                                    onTabChange = { libraryTab = it },
                                    onJumpQueue = { DjEngine.skipToIndex(it, autoPlayIfPaused = true) },
                                    onRemoveQueue = { DjEngine.removeFromQueue(it) },
                                    onPlayTrack = { PlaybackRouter.playTrackFromLibrary(it) },
                                    onPlayFromList = { list, idx, label -> PlaybackRouter.playTrackInContext(list, idx, label) },
                                    onEnqueueNext = { tr ->
                                        if (PlaybackRouter.enqueueNext(tr)) {
                                            AppToast.show("${s.upNextPrefix}${tr.title}")
                                        }
                                    },
                                    onVibe = onVibe,
                                    onRegenQueue = { DjEngine.regenerateQueue() },
                                    onAddPlaylistFolder = onAddPlaylistFolder,
                                    onAddPlaylistFile = onAddPlaylistFile,
                                    onOpenPlayer = { navigateTo(ActiveScreen.PLAYER) },
                                    onBackToSearch = { popBack() },
                                    onNavigateBack = { popBack() },
                                    onOpenTrackModal = { tr, kind -> trackModal = Triple(tr, kind, null) },
                                    onOpenTrackMenu = { tr, pl -> trackModal = Triple(tr, TrackModalKind.MENU, pl) }
                                )
                            }

                            ActiveScreen.EQUALIZER -> {
                                EqualizerScreenContent(
                                    accent = accent,
                                    isPlaying = unified.isPlaying,
                                    onOpenExternalEq = { openEqualizer(ctx) },
                                    onImportPreset = onImportEqPreset,
                                    onOpenAudioSettings = { openSettings(SettingsSection.AUDIO_OUTPUT) }
                                )
                            }

                            ActiveScreen.SEARCH -> {
                                SearchScreenContent(
                                    allTracks = st.allTracks,
                                    currentId = st.current?.id,
                                    accent = accent,
                                    onPlayTrack = { PlaybackRouter.playTrackFromLibrary(it) },
                                    onEnqueueNext = { tr ->
                                        if (PlaybackRouter.enqueueNext(tr)) {
                                            AppToast.show("${s.upNextPrefix}${tr.title}")
                                        }
                                    },
                                    onOpenPlayer = { navigateTo(ActiveScreen.PLAYER) },
                                    onOpenArtist = { artName ->
                                        navigateTo(ActiveScreen.LIBRARY, libCat = LibCategory.ARTISTS, libDrill = LibDrillDown.ArtistView(artName))
                                    },
                                    onOpenAlbum = { albName, albSub ->
                                        navigateTo(ActiveScreen.LIBRARY, libCat = LibCategory.ALBUMS, libDrill = LibDrillDown.AlbumView(albName, albSub))
                                    },
                                    onOpenTrackMenu = { tr -> trackModal = Triple(tr, TrackModalKind.MENU, null) }
                                )
                            }

                            ActiveScreen.LYRICS -> {
                                val tr = lyricsTrack ?: shownTrack ?: st.current
                                if (tr != null) {
                                    LyricsOverlay(
                                        track = tr,
                                        visuals = visuals,
                                        lyrics = lyrics,
                                        theme = theme,
                                        isPlaying = unified.isPlaying,
                                        bgTop = bgTop,
                                        bgMid = bgMid,
                                        accent = accent,
                                        isUiActive = playerUiActive,
                                        onSeek = { PlaybackRouter.seekTo(it) },
                                        onImportLrc = {
                                            if (unified.isPcRemote && unified.matchedLocalTrack == null) {
                                                AppToast.show(if (s.isEn) "Import requires local track" else "Импорт доступен для локальных треков")
                                            } else onImportLrc(tr)
                                        },
                                        onRefresh = { LyricsLoader.invalidateForRefresh(ctx, tr.id, hardClear = false) },
                                        onHardRefresh = { LyricsLoader.invalidateForRefresh(ctx, tr.id, hardClear = true) },
                                        onOpenEditor = {
                                            if (unified.isPcRemote && unified.matchedLocalTrack == null) {
                                                AppToast.show(if (s.isEn) "Editor requires local track" else "Редактор доступен для локальных треков")
                                            } else showLyricsEditor = true
                                        },
                                        onClose = { popBack() }
                                    )
                                }
                            }

                            ActiveScreen.SETTINGS -> {
                                SettingsScreenContent(
                                    st = st,
                                    theme = theme,
                                    accent = accent,
                                    section = settingsSection,
                                    onSelectSection = { sec ->
                                        UiSessionState.clearSettingsReturn()
                                        if (sec == null) {
                                            UiSessionState.settingsBackStack.clear()
                                            settingsSection = null
                                        } else if (settingsSection != sec) {
                                            UiSessionState.pushSettingsNav(settingsSection)
                                            settingsSection = sec
                                        }
                                    },
                                    onRescan = onRescan,
                                    onImportIndex = onImportIndex,
                                    onOpenFolders = { showFolders = true },
                                    onOpenGuide = { activeScreen = ActiveScreen.PLAYER; showSpotlightTour = true },
                                    onOpenOnboarding = { showOnboarding = true },
                                    onExportBackup = onExportBackup,
                                    onImportBackup = onImportBackup,
                                    onOpenUpdateSheet = { showUpdateSheet = true },
                                    onPickIconImage = onPickCoverImage,
                                    onOpenVisualizer = { showVisualizerSheet = true },
                                    onOpenPlayer = { navigateTo(ActiveScreen.PLAYER) }
                                )
                            }
                        }
                    }
                }

            if (isLand) {
                Row(Modifier.fillMaxSize()) {
                    val contentInsetMod = if (activeScreen == ActiveScreen.LYRICS) Modifier
                    else Modifier.windowInsetsPadding(
                        WindowInsets.displayCutout.union(WindowInsets.navigationBars)
                            .only(WindowInsetsSides.Start)
                    ).then(
                        if (activeScreen != ActiveScreen.PLAYER) {
                            Modifier.windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom))
                        } else Modifier
                    )
                    Box(Modifier.weight(1f).fillMaxHeight().then(contentInsetMod)) {
                        mainScreenContent()
                    }
                    if (activeScreen != ActiveScreen.LYRICS) {
                        LandscapeNavigationRail(
                            activeScreen = activeScreen,
                            st = st,
                            conn = conn,
                            jam = jam,
                            eqActive = eqActive,
                            hasUpdate = updState.hasUpdate,
                            outState = outState,
                            pcConnected = pcConnected,
                            pcRemoteActive = effPcRemote,
                            dockBg = dockBg,
                            accent = accent,
                            onSelectScreen = { target ->
                                UiSessionState.libReturnToSearch = false
                                if (activeScreen == target) {
                                    navigateTo(ActiveScreen.PLAYER)
                                } else {
                                    if (target == ActiveScreen.LIBRARY) libraryTab = 1
                                    navigateTo(target)
                                }
                            },
                            onLongSettings = { openSettings(SettingsSection.APPEARANCE) },
                            onOpenPlayer = { navigateTo(ActiveScreen.PLAYER) },
                            onTogglePlay = { PlaybackRouter.togglePlay(ctx) },
                            onOpenPcSettings = { openSettings(SettingsSection.PC_CONNECT) },
                            onOpenJamHub = { showOutputSheet = true },
                            onOpenDeskMode = { Haptics.snap(ctx, view); showDeskMode = true }
                        )
                    }
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        mainScreenContent()

                        androidx.compose.animation.AnimatedVisibility(
                            visible = miniPlayerVisible,
                            enter = fadeIn(tween(200)),
                            exit = fadeOut(tween(140)),
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .height(92.dp)
                        ) {
                            Box(
                                Modifier.fillMaxSize().background(
                                    Brush.verticalGradient(
                                        0f to Color.Transparent,
                                        0.52f to rc.surface.copy(alpha = 0.56f),
                                        1f to rc.surface.copy(alpha = 0.90f)
                                    )
                                )
                            )
                        }

                        // Floating frosted-glass Mini-Player overlaid cleanly without resizing Player
                        androidx.compose.animation.AnimatedVisibility(
                            visible = miniPlayerVisible,
                            enter = slideInVertically(
                                animationSpec = spring(dampingRatio = 0.78f, stiffness = 420f),
                                initialOffsetY = { it + 32 }
                            ) + fadeIn(tween(180)) + scaleIn(
                                animationSpec = spring(dampingRatio = 0.80f, stiffness = 440f),
                                initialScale = 0.95f
                            ),
                            exit = slideOutVertically(
                                animationSpec = tween(160, easing = FastOutSlowInEasing),
                                targetOffsetY = { it + 32 }
                            ) + fadeOut(tween(115)) + scaleOut(
                                animationSpec = tween(140),
                                targetScale = 0.96f
                            ),
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                        ) {
                            MiniPlayerOverlaySlot(
                                st = st,
                                conn = conn,
                                jam = jam,
                                outState = outState,
                                allowInlineVolume = inlineVolumeInMiniPlayer,
                                accent = accent,
                                onToggle = { PlaybackRouter.togglePlay(ctx) },
                                onExpand = { navigateTo(ActiveScreen.PLAYER) }
                            )
                        }
                    }

                    // Full-width permanent Poweramp-style Bottom Navigation Bar
val dockResonaColors = rc
CompositionLocalProvider(LocalResonaColors provides dockResonaColors) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(dockBg)
                            .navigationBarsPadding()
                    ) {
                        Box(Modifier.fillMaxWidth().height(0.6.dp).background(rc.divider))
                        Row(
                            modifier = Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 8.dp).tourTarget("nav"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceEvenly
                        ) {
                            BottomNavItem(
                                selected = activeScreen == ActiveScreen.LIBRARY,
                                accent = accent,
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    UiSessionState.libReturnToSearch = false
                                    if (activeScreen == ActiveScreen.LIBRARY) {
                                        navigateTo(ActiveScreen.PLAYER)
                                    } else {
                                        libraryTab = 1
                                        navigateTo(ActiveScreen.LIBRARY)
                                    }
                                }
                            ) { tint -> IconGrid(tint, 22.dp) }

                            BottomNavItem(
                                selected = activeScreen == ActiveScreen.EQUALIZER,
                                showDot = eqActive && activeScreen != ActiveScreen.EQUALIZER,
                                accent = accent,
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    navigateTo(if (activeScreen == ActiveScreen.EQUALIZER) ActiveScreen.PLAYER else ActiveScreen.EQUALIZER)
                                }
                            ) { tint -> IconEqBars(tint, 22.dp) }

                            BottomNavItem(
                                selected = activeScreen == ActiveScreen.SEARCH,
                                accent = accent,
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    navigateTo(if (activeScreen == ActiveScreen.SEARCH) ActiveScreen.PLAYER else ActiveScreen.SEARCH)
                                }
                            ) { tint -> IconSearch(tint, 22.dp) }

                            BottomNavItem(
                                selected = activeScreen == ActiveScreen.SETTINGS,
                                showDot = updState.hasUpdate && activeScreen != ActiveScreen.SETTINGS,
                                accent = accent,
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    navigateTo(if (activeScreen == ActiveScreen.SETTINGS) ActiveScreen.PLAYER else ActiveScreen.SETTINGS)
                                },
                                onLongClick = { openSettings(SettingsSection.APPEARANCE) }
                            ) { tint -> IconMenu(tint, 22.dp) }
                        }
                    }
}
                }
            }

            val toastBottomPad by animateDpAsState(
                targetValue = when {
                    isLand -> 16.dp
                    activeScreen != ActiveScreen.PLAYER && (effPcRemote || st.current != null) -> 144.dp
                    activeScreen == ActiveScreen.PLAYER && (hasOutputPill || volumeHudVisible) && !showDeskMode && !isVisStageOpen -> 118.dp
                    else -> 72.dp
                },
                animationSpec = tween(220, easing = FastOutSlowInEasing),
                label = "toastBottomPad"
            )
            AnimatedVisibility(
                visible = showSpotlightTour && !showOnboarding,
                enter = fadeIn(tween(220)),
                exit = fadeOut(tween(180))
            ) {
                SpotlightTourOverlay(
                    accent = accent,
                    coverCornerDp = theme.coverCornerDp,
                    onSwitchScreen = { target ->
                        when (target) {
                            TourTargetScreen.PLAYER -> activeScreen = ActiveScreen.PLAYER
                            TourTargetScreen.LIBRARY_HOME -> {
                                UiSessionState.libDrillState.value = null
                                UiSessionState.libCategoryState.value = LibCategory.HOME
                                activeScreen = ActiveScreen.LIBRARY
                            }
                            TourTargetScreen.LIBRARY_TRACKS -> {
                                UiSessionState.libDrillState.value = null
                                UiSessionState.libCategoryState.value = LibCategory.TRACKS
                                activeScreen = ActiveScreen.LIBRARY
                            }
                            TourTargetScreen.EQUALIZER -> activeScreen = ActiveScreen.EQUALIZER
                        }
                    },
                    onClose = {
                        showSpotlightTour = false
                        activeScreen = ActiveScreen.PLAYER
                    }
                )
            }

            AnimatedVisibility(
                visible = showOnboarding,
                enter = fadeIn(tween(240)),
                exit = fadeOut(tween(200))
            ) {
                OnboardingOverlay(
                    hasAudioPerm = hasAudioPerm,
                    accent = accent,
                    onRequestAudioPerm = onRequestAudioPerm,
                    onLoadLibrary = { reset -> DjEngine.loadLibrary(ctx, resetQueue = reset) },
                    onFinish = { startTour ->
                        showOnboarding = false
                        activeScreen = ActiveScreen.PLAYER
                        if (startTour) showSpotlightTour = true
                    }
                )
            }

            AnimatedVisibility(
                visible = showDeskMode && !showOnboarding,
                enter = fadeIn(tween(240)),
                exit = fadeOut(tween(180))
            ) {
                DeskModeOverlay(
                    st = st,
                    unified = unified,
                    track = st.current,
                    visuals = visuals,
                    lyrics = lyrics,
                    theme = theme,
                    favIds = favIds,
                    bgTop = bgTop,
                    bgMid = bgMid,
                    accent = accent,
                    onToggle = { PlaybackRouter.togglePlay(ctx) },
                    onPrev = { PlaybackRouter.prev(ctx) },
                    onNextQuick = { PlaybackRouter.next(ctx) },
                    onVibe = { PlaybackRouter.vibe(ctx) },
                    onSeek = { PlaybackRouter.seekTo(it) },
                    onClose = { showDeskMode = false }
                )
            }

            AnimatedVisibility(
                visible = isVisStageOpen,
                enter = fadeIn(tween(240)),
                exit = fadeOut(tween(180))
            ) {
                VisualizerStageOverlay(
                    unified = unified,
                    cfg = visCfg,
                    preset = activeVisPreset,
                    accent = accent,
                    secondary = bgTop,
                    isUiActive = playerUiActive,
                    keepAliveWhenPaused = true,
                    onTogglePlay = { PlaybackRouter.togglePlay(ctx) },
                    onPrev = { PlaybackRouter.prev(ctx) },
                    onNext = { PlaybackRouter.next(ctx) },
                    onOpenStudio = { showVisualizerSheet = true },
                    onClose = { VisualizerStore.exitImmersive() }
                )
            }

            AppToastHost(
                accent = accent,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = toastBottomPad, start = 20.dp, end = 20.dp)
            )

            val hudBottomPad = when {
                hudImeOpen -> 10.dp
                showDeskMode || isVisStageOpen -> 18.dp
                activeScreen != ActiveScreen.PLAYER -> 63.dp
                else -> 62.dp
            }
            FloatingVolumeHudSlot(
                canShow = !inlineVolumeInPlayer && !inlineVolumeInMiniPlayer && dialogHostCount == 0 && !showOnboarding && !showLyricsEditor,
                placeAtBottom = floatingVolumeAtBottom,
                outState = outState,
                conn = conn,
                jam = jam,
                accent = accent,
                modifier = if (floatingVolumeAtBottom) {
                    Modifier
                        .align(Alignment.BottomCenter)
                        .then(if (hudImeOpen) Modifier.imePadding() else Modifier.navigationBarsPadding())
                        .padding(bottom = hudBottomPad, start = 18.dp, end = 18.dp)
                        .widthIn(max = 420.dp)
                } else {
                    Modifier
                        .align(Alignment.TopCenter)
                        .statusBarsPadding()
                        .padding(top = 10.dp, start = 18.dp, end = 74.dp)
                        .widthIn(max = 380.dp)
                }
            )
        }

        if (showOutputSheet) {
            AudioOutputModalSheet(
                st = st,
                outState = outState,
                conn = conn,
                jam = jam,
                accent = accent,
                onOpenPcSettings = { showOutputSheet = false; openSettings(SettingsSection.PC_CONNECT) },
                onDismiss = { showOutputSheet = false }
            )
        }
        if (showQueueSheet) {
            QueueModalSheet(
                st = st, conn = conn, jam = jam, accent = accent,
                onJumpQueue = { PlaybackRouter.jumpQueue(it) },
                onMoveQueue = { f, t -> DjEngine.moveQueueItem(f, t) },
                onRemoveQueue = { DjEngine.removeFromQueue(it) },
                onRegenQueue = { DjEngine.regenerateQueue() },
                onVibe = { PlaybackRouter.vibe(ctx) },
                onDismiss = { showQueueSheet = false }
            )
        }
        if (showSleepTimer) {
            val sleepTimer by DjEngine.sleepTimer.collectAsState()
            val plLeft = remember(st.queueIndex, st.queue.size, st.activeContextCount) { DjEngine.sleepPlaylistRemainingTracks() }
            val qLeft = remember(st.queueIndex, st.queue.size) { DjEngine.sleepQueueRemainingTracks() }
            SleepTimerModalSheet(
                timer = sleepTimer,
                hasCurrentTrack = st.current != null,
                playlistLabel = st.activeContextLabel.ifBlank { st.activeMoodLabel },
                playlistTracksLeft = plLeft,
                queueTracksLeft = qLeft,
                accent = accent,
                onSetAtTime = { h, m ->
                    DjEngine.setSleepTimerAtTime(h, m)
                    val hhmm = String.format(java.util.Locale.US, "%02d:%02d", h, m)
                    AppToast.show(if (s.isEn) "Sleep timer set for $hhmm" else "Таймер сна на $hhmm")
                },
                onSetMinutes = { mins ->
                    DjEngine.setSleepTimerMinutes(mins)
                    AppToast.show(if (s.isEn) "Sleep timer: $mins min" else "Таймер сна: $mins мин")
                },
                onAddMinutes = { delta ->
                    DjEngine.addSleepTimerMinutes(delta)
                    AppToast.show(if (s.isEn) "+$delta min added" else "+$delta мин к таймеру")
                },
                onSetEndOfTrack = {
                    DjEngine.setSleepTimerEndOfTrack()
                    AppToast.show(if (s.isEn) "Sleep timer: end of track" else "Таймер сна: до конца трека")
                },
                onSetEndOfPlaylist = {
                    DjEngine.setSleepTimerEndOfPlaylist()
                    AppToast.show(if (s.isEn) "Sleep timer: end of playlist" else "Таймер сна: до конца плейлиста")
                },
                onSetEndOfQueue = {
                    DjEngine.setSleepTimerEndOfQueue()
                    AppToast.show(if (s.isEn) "Sleep timer: end of queue" else "Таймер сна: до конца очереди")
                },
                onCancel = {
                    DjEngine.cancelSleepTimer()
                    AppToast.show(if (s.isEn) "Sleep timer off" else "Таймер сна отключён")
                },
                onDismiss = { showSleepTimer = false }
            )
        }
        if (showFolders) {
            FoldersModalSheet(accent = accent, onApplied = { DjEngine.loadLibrary(ctx, resetQueue = true) }) { showFolders = false }
        }
        if (showDjRequest) {
            DjRequestModalSheet(
                st = st, accent = accent,
                onSubmit = { req -> showDjRequest = false; DjEngine.applyDjRequest(ctx, req) },
                onClearMood = { DjEngine.clearActiveMood() },
                onSummonDj = { showDjRequest = false; DjEngine.summonDjNow(); AppToast.show(s.summoningDj) },
                onOpenAiSettings = { showDjRequest = false; openSettings(SettingsSection.AI_DJ) },
                onOpenRadioSettings = { showDjRequest = false; openSettings(SettingsSection.RADIO) },
                onDismiss = { showDjRequest = false }
            )
        }
        if (showLyricsEditor) {
            val edTr = shownTrack ?: st.current
            if (edTr != null) {
                LyricsEditorScreen(
                    track = edTr,
                    visuals = visuals,
                    initialLyrics = lyrics,
                    theme = theme,
                    bgTop = bgTop,
                    bgMid = bgMid,
                    accent = accent,
                    onExportFile = onExportLyricsFile,
                    onClose = { showLyricsEditor = false }
                )
            } else { showLyricsEditor = false }
        }

        trackModal?.let { (rawTr, modalKind, fromPl) ->
            val liveTr = st.allTracks.firstOrNull { it.id == rawTr.id } ?: rawTr
            fun openLibDrill(cat: LibCategory, drill: LibDrillDown) {
                trackModal = null
                UiSessionState.libReturnToSearch = false
                navigateTo(ActiveScreen.LIBRARY, libCat = cat, libDrill = drill)
            }
            when (modalKind) {
                TrackModalKind.MENU -> TrackActionMenuSheet(
                    track = liveTr, spec = visuals.audioSpec, accent = accent,
                    onAddToPlaylist = { trackModal = null; addToPlaylistTrack = liveTr },
                    onOpenCoverPicker = { trackModal = Triple(liveTr, TrackModalKind.COVER_PICKER, fromPl) },
                    onOpenInfo = { trackModal = Triple(liveTr, TrackModalKind.INFO, fromPl) },
                    onOpenEditTags = { trackModal = Triple(liveTr, TrackModalKind.EDIT_TAGS, fromPl) },
                    onOpenLyrics = {
                        trackModal = null
                        if (liveTr.id != st.current?.id) PlaybackRouter.playTrackFromLibrary(liveTr)
                        if (isLand) {
                            navigateTo(ActiveScreen.PLAYER)
                            showInlineLyrics = true
                        } else {
                            navigateTo(ActiveScreen.LYRICS)
                        }
                    },
                    onGoArtist = { a -> openLibDrill(LibCategory.ARTISTS, LibDrillDown.ArtistView(a)) },
                    onGoAlbum = { al -> openLibDrill(LibCategory.ALBUMS, LibDrillDown.AlbumView(al, "")) },
                    onGoFolder = { fp -> openLibDrill(LibCategory.FOLDERS, LibDrillDown.FolderView(fp)) },
                    onGoGenre = { g -> openLibDrill(LibCategory.GENRES, LibDrillDown.GenreView(g)) },
                    onDeleteTrack = {
                        trackModal = null
                        onRequestFileDelete(liveTr.uri) { ok ->
                            if (ok) {
                                DjEngine.removeDeletedTrack(ctx, liveTr.id)
                                AppToast.show(if (s.isEn) "File deleted" else "Файл удалён")
                            }
                        }
                    },
                    onPlayNext = if (liveTr.id != st.current?.id) {
                        {
                            if (PlaybackRouter.enqueueNext(liveTr)) {
                                AppToast.show("${s.upNextPrefix}${liveTr.title}")
                            }
                            trackModal = null
                        }
                    } else null,
                    onSaveJamTrack = {
                        JamManager.saveRemoteTrackToDevice(ctx, liveTr)
                        trackModal = null
                    },
                    removeFromPlaylistName = fromPl?.name,
                    onRemoveFromPlaylist = fromPl?.let { pl ->
                        {
                            PlaylistStore.removeTrackFromCustomPlaylist(ctx, pl.id, liveTr.id, st.allTracks)
                            AppToast.show(if (s.isEn) "Removed from playlist" else "Убрано из плейлиста")
                            trackModal = null
                        }
                    },
                    onDismiss = { trackModal = null }
                )
                TrackModalKind.INFO -> TrackInfoDetailsSheet(
                    track = liveTr, accent = accent,
                    onOpenEditTags = { trackModal = Triple(liveTr, TrackModalKind.EDIT_TAGS, fromPl) },
                    onOpenCoverPicker = { trackModal = Triple(liveTr, TrackModalKind.COVER_PICKER, fromPl) },
                    onGoArtist = { a -> openLibDrill(LibCategory.ARTISTS, LibDrillDown.ArtistView(a)) },
                    onGoAlbum = { al -> openLibDrill(LibCategory.ALBUMS, LibDrillDown.AlbumView(al, "")) },
                    onGoGenre = { g -> openLibDrill(LibCategory.GENRES, LibDrillDown.GenreView(g)) },
                    onRequestFileWrite = onRequestFileWrite,
                    onTrackUpdated = { upd -> trackModal = Triple(upd, TrackModalKind.INFO, fromPl) },
                    onDismiss = { trackModal = null }
                )
                TrackModalKind.EDIT_TAGS -> TrackTagEditorSheet(
                    track = liveTr, accent = accent,
                    onRequestFileWrite = onRequestFileWrite,
                    onSaved = { _ -> },
                    onDismiss = { trackModal = null }
                )
                TrackModalKind.COVER_PICKER -> CoverArtPickerSheet(
                    track = liveTr, accent = accent,
                    onRequestFileWrite = onRequestFileWrite,
                    onPickGalleryImage = onPickCoverImage,
                    onDismiss = { trackModal = null }
                )
            }
        }
        addToPlaylistTrack?.let { tr ->
            AddToPlaylistSheet(track = tr, allTracks = st.allTracks, accent = accent, onDismiss = { addToPlaylistTrack = null })
        }
        pendingBackupImport?.let { (rawJson, preview) ->
            BackupImportDialog(
                preview = preview,
                accent = accent,
                onConfirm = { opts ->
                    onClearPendingBackup()
                    scope.launch {
                        val rep = withContext(Dispatchers.IO) {
                            runCatching { BackupManager.restoreBackup(ctx, rawJson, opts) }.getOrNull()
                        }
                        if (rep == null) {
                            AppToast.show(if (s.isEn) "Failed to restore backup" else "Ошибка восстановления бэкапа", isError = true)
                            return@launch
                        }
                        if (rep.needDeckRecreate) DjEngine.recreateDecksForAudioConfig()
                        if (rep.needLibraryRescan) DjEngine.loadLibrary(ctx, resetQueue = true)
                        runCatching { val f = java.io.File(rawJson); if (f.exists() && f.parentFile == ctx.cacheDir) f.delete() }
                        val msg = buildString {
                            append(if (s.isEn) "Restored (${rep.sectionsApplied})" else "Восстановлено (${rep.sectionsApplied})")
                            if (rep.matchedFavorites > 0) append(" · ♥ ${rep.matchedFavorites}")
                            if (rep.playlistsImported > 0) append(if (s.isEn) " · PL ${rep.playlistsImported}" else " · ПЛ ${rep.playlistsImported}")
                            if (rep.filesRestored > 0) append(if (s.isEn) " · ${rep.filesRestored} files" else " · файлов: ${rep.filesRestored}")
                        }
                        AppToast.show(msg)
                    }
                },
                onDismiss = onClearPendingBackup
            )
        }
        if (showVisualizerSheet) {
            VisualizerStudioSheet(
                accent = accent,
                secondary = bgTop,
                isPlaying = unified.isPlaying,
                onImportFile = onImportVisualizerPreset,
                onExportRvis = onExportVisualizerPreset,
                onEnterStage = { activeScreen = ActiveScreen.PLAYER },
                onDismiss = { showVisualizerSheet = false }
            )
        }
        autoUpdatePromptTag?.let { tag ->
            AlertDialog(
                onDismissRequest = { autoUpdatePromptTag = null },
                containerColor = rc.dialogBg,
                titleContentColor = rc.ink,
                textContentColor = rc.inkAlpha(0.82f),
                title = {
                    Column {
                        Text(if (s.isEn) "Update available" else "Доступно обновление", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                        Text("Resona $tag", color = accent, fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                    }
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            if (s.isEn) "A new version of Resona is ready on GitHub. Open changelog and install?"
                            else "На GitHub вышла новая версия Resona. Посмотреть изменения и обновиться?",
                            fontSize = 13.sp, lineHeight = 18.sp
                        )
                        Text(
                            if (s.isEn) "Skip this version" else "Пропустить эту версию",
                            color = rc.inkAlpha(0.52f), fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.clickable {
                                Haptics.tick(ctx, view)
                                ctx.applicationContext.getSharedPreferences("ai_dj_theme", Context.MODE_PRIVATE)
                                    .edit().putString("upd_prompt_skip_tag", tag).apply()
                                autoUpdatePromptTag = null
                            }.padding(vertical = 2.dp)
                        )
                    }
                },
                confirmButton = {
                    Button(
                        onClick = { Haptics.snap(ctx, view); autoUpdatePromptTag = null; showUpdateSheet = true },
                        colors = ButtonDefaults.buttonColors(containerColor = accent)
                    ) { Text(if (s.isEn) "Update" else "Обновить", color = onAccentColor(accent), fontWeight = FontWeight.Bold) }
                },
                dismissButton = {
                    TextButton(onClick = { autoUpdatePromptTag = null }) {
                        Text(if (s.isEn) "Later" else "Позже", color = rc.inkAlpha(0.72f))
                    }
                }
            )
        }
        if (showUpdateSheet) {
            UpdateModalSheet(
                accent = accent,
                onDismiss = { showUpdateSheet = false }
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun BottomNavItem(
    selected: Boolean,
    accent: Color,
    modifier: Modifier = Modifier,
    showDot: Boolean = false,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    icon: @Composable (Color) -> Unit
) {
    val rc = LocalResonaColors.current
    val pillBg by animateColorAsState(
        if (selected) accent.copy(alpha = 0.16f) else Color.Transparent,
        tween(180), label = "navpill"
    )
    val tint by animateColorAsState(
        if (selected) accent else rc.inkAlpha(if (rc.isLight) 0.74f else 0.84f),
        tween(180), label = "navtint"
    )
    val navScale by animateFloatAsState(
        targetValue = if (selected) 1.07f else 1.0f,
        animationSpec = spring(dampingRatio = 0.60f, stiffness = 460f),
        label = "navscale"
    )
    val clickMod = if (onLongClick != null) {
        Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick)
    } else {
        Modifier.clickable(onClick = onClick)
    }
    Box(
        modifier = modifier
            .fillMaxHeight()
            .padding(horizontal = 6.dp, vertical = 7.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(pillBg)
            .then(clickMod),
        contentAlignment = Alignment.Center
    ) {
        Column(Modifier.graphicsLayer { scaleX = navScale; scaleY = navScale }, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            icon(tint)
            if (showDot) {
                Spacer(Modifier.height(3.dp))
                Box(Modifier.size(4.dp).clip(CircleShape).background(accent))
            }
        }
    }
}

internal fun openEqualizer(ctx: Context) {
    val pm = ctx.packageManager
    val launched = pm.getLaunchIntentForPackage("com.maxmpz.equalizer")?.let {
        runCatching { ctx.startActivity(it); true }.getOrDefault(false)
    } ?: false
    if (launched) return
    val sys = Intent(AudioEffect.ACTION_DISPLAY_AUDIO_EFFECT_CONTROL_PANEL).apply {
        putExtra(AudioEffect.EXTRA_PACKAGE_NAME, ctx.packageName); putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC)
        val sid = DjEngine.activeAudioSessionId(); if (sid > 0) putExtra(AudioEffect.EXTRA_AUDIO_SESSION, sid)
    }
    val sysOk = sys.resolveActivity(pm) != null && runCatching { ctx.startActivity(sys); true }.getOrDefault(false)
    if (!sysOk) AppToast.show(AppStrings.current().eqNotFound, isError = true)
}

@Composable
private fun PlayerOutputVolumeSlot(
    dialogHostCount: Int,
    outState: AudioOutputUiState,
    conn: PhoneConnectUiState,
    jam: JamUiState,
    accent: Color,
    onOpenOutputSheet: () -> Unit
) {
    val volumeHud by VolumeHudController.state.collectAsState()
    MorphingOutputVolumePill(
        hud = if (dialogHostCount > 0) volumeHud.copy(visible = false) else volumeHud,
        outState = outState,
        conn = conn,
        jam = jam,
        accent = accent,
        onOpenOutputSheet = onOpenOutputSheet
    )
}

@Composable
private fun MiniPlayerOverlaySlot(
    st: DjUiState,
    conn: PhoneConnectUiState,
    jam: JamUiState,
    outState: AudioOutputUiState,
    allowInlineVolume: Boolean,
    accent: Color,
    onToggle: () -> Unit,
    onExpand: () -> Unit
) {
    val volumeHud by VolumeHudController.state.collectAsState()
    MiniPlayerBar(
        st = st,
        conn = conn,
        jam = jam,
        outState = outState,
        volumeHud = volumeHud,
        showInlineVolume = volumeHud.visible && allowInlineVolume,
        accent = accent,
        onToggle = onToggle,
        onExpand = onExpand
    )
}

@Composable
private fun FloatingVolumeHudSlot(
    canShow: Boolean,
    placeAtBottom: Boolean,
    outState: AudioOutputUiState,
    conn: PhoneConnectUiState,
    jam: JamUiState,
    accent: Color,
    modifier: Modifier = Modifier
) {
    val volumeHud by VolumeHudController.state.collectAsState()
    FloatingVolumeHudOverlay(
        visible = volumeHud.visible && canShow,
        placeAtBottom = placeAtBottom,
        hud = volumeHud,
        outState = outState,
        conn = conn,
        jam = jam,
        accent = accent,
        modifier = modifier
    )
}
