package com.aidj.app

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.os.SystemClock
import android.view.WindowManager
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.absoluteValue
import kotlin.math.exp

@Composable
internal fun isLandscapeLayout(): Boolean {
    val cfg = LocalConfiguration.current
    return cfg.screenWidthDp > cfg.screenHeightDp && cfg.screenWidthDp >= 520
}

internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@Composable
internal fun SyncSystemBarsForMode(isLand: Boolean, isDeskMode: Boolean) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val activity = remember(ctx) { ctx.findActivity() }
    val windowFocused = LocalWindowInfo.current.isWindowFocused

    fun applyBars() {
        val win = activity?.window ?: return
        val controller = WindowCompat.getInsetsController(win, view)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        when {
            isDeskMode -> {
                controller.hide(WindowInsetsCompat.Type.systemBars())
            }
            isLand -> {
                controller.hide(WindowInsetsCompat.Type.statusBars())
                controller.show(WindowInsetsCompat.Type.navigationBars())
            }
            else -> {
                controller.show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    LaunchedEffect(isLand, isDeskMode, windowFocused) {
        applyBars()
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun SleepTimerActionButton(
    accent: Color,
    btnSize: Dp,
    iconSize: Dp,
    modifier: Modifier = Modifier,
    onOpenSleepTimer: () -> Unit
) {
    val s = LocalStrings.current
    val ctx = LocalContext.current
    val view = LocalView.current
    val sleepTimer by DjEngine.sleepTimer.collectAsState()

    Box(
        modifier = modifier
            .size(btnSize)
            .clip(CircleShape)
            .then(
                if (sleepTimer.isActive) Modifier
                    .background(accent.copy(alpha = 0.18f))
                    .border(0.8.dp, accent.copy(alpha = 0.52f), CircleShape)
                else Modifier
            )
            .combinedClickable(
                onClick = { Haptics.tick(ctx, view); onOpenSleepTimer() },
                onLongClick = {
                    if (sleepTimer.isActive) {
                        Haptics.snap(ctx, view)
                        DjEngine.cancelSleepTimer()
                        AppToast.show(if (s.isEn) "Sleep timer off" else "Таймер сна отключён")
                    } else {
                        Haptics.tick(ctx, view)
                        onOpenSleepTimer()
                    }
                }
            ),
        contentAlignment = Alignment.Center
    ) {
        if (sleepTimer.isActive) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                IconClock(accent, (iconSize - 6.dp).coerceAtLeast(13.dp))
                Text(
                    text = formatSleepBadge(sleepTimer),
                    color = accent,
                    fontSize = 8.sp,
                    fontWeight = FontWeight.ExtraBold,
                    lineHeight = 9.sp,
                    maxLines = 1
                )
            }
        } else {
            IconClock(Color.White.copy(alpha = 0.65f), iconSize)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun LandscapeNavigationRail(
    activeScreen: ActiveScreen,
    st: DjUiState,
    conn: PhoneConnectUiState = PhoneConnectManager.state.value,
    jam: JamUiState = JamManager.state.value,
    eqActive: Boolean,
    hasUpdate: Boolean,
    outState: AudioOutputUiState,
    pcConnected: Boolean,
    pcRemoteActive: Boolean,
    dockBg: Color,
    accent: Color,
    onSelectScreen: (ActiveScreen) -> Unit,
    onLongSettings: () -> Unit,
    onOpenPlayer: () -> Unit,
    onTogglePlay: () -> Unit,
    onOpenPcSettings: () -> Unit,
    onOpenJamHub: () -> Unit = onOpenPcSettings,
    visActive: Boolean = false,
    onOpenVisualizer: () -> Unit = {},
    onOpenDeskMode: () -> Unit
) {
    val ctx = LocalContext.current
    val view = LocalView.current
    var showOutputPopup by remember { mutableStateOf(false) }

    val isPcActive = !jam.isActive && pcRemoteActive
    val isExternalActive = jam.isActive || isPcActive || outState.activeRoute != AudioOutputRoute.SPEAKER

    Row(
        modifier = Modifier
            .fillMaxHeight()
            .background(dockBg)
            .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.End))
            .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.End + WindowInsetsSides.Bottom))
            .statusBarsPadding()
    ) {
        Box(Modifier.fillMaxHeight().width(0.6.dp).background(Color.White.copy(alpha = 0.09f)))
        Column(
            modifier = Modifier
                .width(60.dp)
                .fillMaxHeight()
                .padding(vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            RailNavButton(
                selected = activeScreen == ActiveScreen.LIBRARY,
                accent = accent,
                onClick = { Haptics.tick(ctx, view); onSelectScreen(ActiveScreen.LIBRARY) }
            ) { tint -> IconGrid(tint, 20.dp) }

            RailNavButton(
                selected = activeScreen == ActiveScreen.EQUALIZER,
                showDot = eqActive && activeScreen != ActiveScreen.EQUALIZER,
                accent = accent,
                onClick = { Haptics.tick(ctx, view); onSelectScreen(ActiveScreen.EQUALIZER) }
            ) { tint -> IconEqBars(tint, 20.dp) }

            RailNavButton(
                selected = activeScreen == ActiveScreen.SEARCH,
                accent = accent,
                onClick = { Haptics.tick(ctx, view); onSelectScreen(ActiveScreen.SEARCH) }
            ) { tint -> IconSearch(tint, 20.dp) }

            RailNavButton(
                selected = activeScreen == ActiveScreen.SETTINGS,
                showDot = hasUpdate && activeScreen != ActiveScreen.SETTINGS,
                accent = accent,
                onClick = { Haptics.tick(ctx, view); onSelectScreen(ActiveScreen.SETTINGS) },
                onLongClick = { Haptics.snap(ctx, view); onLongSettings() }
            ) { tint -> IconMenu(tint, 20.dp) }

            Spacer(Modifier.weight(1f))

            if (activeScreen != ActiveScreen.PLAYER && (isPcActive || st.current != null)) {
                val railPlaying = if (isPcActive) conn.pcState.isPlaying else st.isPlaying
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .border(1.dp, accent.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
                        .clickable { Haptics.tick(ctx, view); onOpenPlayer() },
                    contentAlignment = Alignment.Center
                ) {
                    if (isPcActive) {
                        val art = conn.pcState.art
                        if (art != null) Image(art, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                        else IconLaptop(accent, 18.dp)
                    } else {
                        st.current?.let { TrackThumb(it, accent, 36.dp) }
                    }
                }
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(accent.copy(alpha = if (railPlaying) 0.22f else 0.12f))
                        .border(0.7.dp, accent.copy(alpha = 0.48f), CircleShape)
                        .clickable { Haptics.tick(ctx, view); onTogglePlay() },
                    contentAlignment = Alignment.Center
                ) {
                    if (railPlaying) IconPause(accent, 16.dp) else IconPlay(accent, 16.dp)
                }
            }

            // Output device popup trigger (compact button right inside the rail)
            Box(contentAlignment = Alignment.Center) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (isExternalActive || showOutputPopup) accent.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.07f))
                        .border(
                            0.7.dp,
                            if (isExternalActive || showOutputPopup) accent.copy(alpha = 0.46f) else Color.White.copy(alpha = 0.12f),
                            RoundedCornerShape(12.dp)
                        )
                        .clickable { Haptics.tick(ctx, view); showOutputPopup = true },
                    contentAlignment = Alignment.Center
                ) {
                    val iconTint = if (isExternalActive || showOutputPopup) accent else Color.White.copy(alpha = 0.82f)
                    when {
                        jam.isActive -> IconRadio(iconTint, 18.dp)
                        isPcActive -> IconLaptop(iconTint, 18.dp)
                        else -> DeviceKindIcon(outState.activeKind, iconTint, 18.dp)
                    }
                    if (!isPcActive && !jam.isActive && pcConnected) {
                        Box(
                            Modifier
                                .align(Alignment.TopEnd)
                                .padding(5.dp)
                                .size(5.dp)
                                .clip(CircleShape)
                                .background(Color(0xFF34D399))
                        )
                    }
                }
                if (showOutputPopup) {
                    AudioOutputPopupMenu(
                        expanded = true,
                        st = st,
                        outState = outState,
                        conn = conn,
                        jam = jam,
                        accent = accent,
                        onOpenPcSettings = { showOutputPopup = false; onOpenPcSettings() },
                        onOpenJamHub = { showOutputPopup = false; onOpenJamHub() },
                        onDismiss = { showOutputPopup = false }
                    )
                }
            }

            if (activeScreen == ActiveScreen.PLAYER) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (visActive) accent.copy(alpha = 0.20f) else Color.White.copy(alpha = 0.07f))
                        .border(
                            0.7.dp,
                            if (visActive) accent.copy(alpha = 0.52f) else Color.White.copy(alpha = 0.12f),
                            RoundedCornerShape(12.dp)
                        )
                        .clickable { onOpenVisualizer() },
                    contentAlignment = Alignment.Center
                ) {
                    IconVisualizer(if (visActive) accent else Color.White.copy(alpha = 0.84f), 19.dp)
                }
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(accent.copy(alpha = 0.14f))
                        .border(0.7.dp, accent.copy(alpha = 0.42f), RoundedCornerShape(12.dp))
                        .clickable { onOpenDeskMode() },
                    contentAlignment = Alignment.Center
                ) {
                    IconDeskMode(accent, 19.dp)
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun RailNavButton(
    selected: Boolean,
    accent: Color,
    showDot: Boolean = false,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    icon: @Composable (Color) -> Unit
) {
    val pillBg by animateColorAsState(if (selected) accent.copy(alpha = 0.18f) else Color.Transparent, tween(180), label = "rbg")
    val tint by animateColorAsState(if (selected) accent else Color.White.copy(alpha = 0.82f), tween(180), label = "rtint")
    val clickMod = if (onLongClick != null) Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick)
    else Modifier.clickable(onClick = onClick)

    Box(
        modifier = Modifier
            .size(width = 44.dp, height = 38.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(pillBg)
            .then(clickMod),
        contentAlignment = Alignment.Center
    ) {
        icon(tint)
        if (showDot) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 6.dp, end = 7.dp)
                    .size(5.dp)
                    .clip(CircleShape)
                    .background(accent)
            )
        }
    }
}

@Composable
internal fun OrderOptionsDropdownMenu(
    expanded: Boolean,
    st: DjUiState,
    accent: Color,
    onDismiss: () -> Unit,
    onMix: () -> Unit,
    visActive: Boolean = false,
    onOpenVisualizer: () -> Unit = {},
    onOpenDeskMode: () -> Unit
) {
    val s = LocalStrings.current
    val ctx = LocalContext.current
    val view = LocalView.current

    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF151924),
        shape = RoundedCornerShape(16.dp)
    ) {
        val opts = listOf(
            Triple(DjOrderMode.SEQUENTIAL, if (s.isEn) "In order" else "По порядку", if (s.isEn) "Folder order" else "По очереди в папке"),
            Triple(DjOrderMode.SHUFFLE, if (s.isEn) "Standard Shuffle" else "Обычный шафл", if (s.isEn) "Random & classic fade" else "Рандом и обычный фейд"),
            Triple(DjOrderMode.SMART_SHUFFLE, if (s.isEn) "Smart Shuffle" else "Умный шафл", if (s.isEn) "BPM, key & Auto-Mix" else "BPM, ключ и Auto-Mix")
        )
        opts.forEach { (mode, title, sub) ->
            val sel = st.orderMode == mode
            DropdownMenuItem(
                text = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        when (mode) {
                            DjOrderMode.SEQUENTIAL -> IconOrderList(if (sel) accent else Color.White.copy(alpha = 0.78f), 19.dp)
                            DjOrderMode.SHUFFLE -> IconShuffle(if (sel) accent else Color.White.copy(alpha = 0.78f), 19.dp)
                            DjOrderMode.SMART_SHUFFLE -> IconSmartShuffle(if (sel) accent else Color.White.copy(alpha = 0.78f), 20.dp)
                        }
                        Column(Modifier.weight(1f)) {
                            Text(title, color = if (sel) accent else Color.White, fontSize = 13.5.sp, fontWeight = if (sel) FontWeight.Bold else FontWeight.SemiBold)
                            Text(sub, color = Color.White.copy(alpha = 0.55f), fontSize = 11.sp)
                        }
                        if (sel) IconCheck(accent, 14.dp)
                    }
                },
                onClick = { Haptics.tick(ctx, view); DjEngine.setOrderMode(mode); AppToast.show(title); onDismiss() }
            )
        }
        Box(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp)
                .height(0.6.dp)
                .background(Color.White.copy(alpha = 0.10f))
        )
        val repOn = st.repeatMode == DjRepeatMode.ONE
        DropdownMenuItem(
            text = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    IconRepeat(if (repOn) accent else Color.White.copy(alpha = 0.78f), one = repOn, size = 19.dp)
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (s.isEn) "Repeat track" else "Повтор трека",
                            color = if (repOn) accent else Color.White,
                            fontSize = 13.5.sp,
                            fontWeight = if (repOn) FontWeight.Bold else FontWeight.SemiBold
                        )
                        Text(
                            if (repOn) (if (s.isEn) "Looping current track" else "Зациклен текущий трек")
                            else (if (s.isEn) "Off" else "Выключен"),
                            color = Color.White.copy(alpha = 0.55f),
                            fontSize = 11.sp
                        )
                    }
                    if (repOn) IconCheck(accent, 14.dp)
                }
            },
            onClick = {
                Haptics.tick(ctx, view)
                val rm = DjEngine.toggleRepeat()
                AppToast.show(
                    if (rm == DjRepeatMode.ONE) (if (s.isEn) "Repeat track: On" else "Повтор трека: Вкл")
                    else (if (s.isEn) "Repeat: Off" else "Повтор: Выкл")
                )
                onDismiss()
            }
        )
        DropdownMenuItem(
            text = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    IconCrossfade(if (st.autoMix || st.isMixing) accent else Color.White.copy(alpha = 0.78f), 19.dp)
                    Column(Modifier.weight(1f)) {
                        Text(
                            "Auto-Mix",
                            color = if (st.autoMix) accent else Color.White,
                            fontSize = 13.5.sp,
                            fontWeight = if (st.autoMix) FontWeight.Bold else FontWeight.SemiBold
                        )
                        Text(
                            if (st.autoMix) (if (s.isEn) "Smart DJ transitions" else "Умные переходы")
                            else (if (s.isEn) "Classic fade" else "Обычный фейд"),
                            color = Color.White.copy(alpha = 0.55f),
                            fontSize = 11.sp
                        )
                    }
                    if (st.autoMix) IconCheck(accent, 14.dp)
                }
            },
            onClick = {
                Haptics.tick(ctx, view)
                val on = DjEngine.toggleAutoMix()
                AppToast.show(if (on) s.autoMixOnToast else s.autoMixOffToast)
                onDismiss()
            }
        )
        DropdownMenuItem(
            text = {
                val mlLabel = when (st.mixLengthMode) {
                    MixLengthMode.FULL -> if (s.isEn) "Mix mode: Full tracks" else "Режим: Полные треки"
                    MixLengthMode.CLUB_MID -> if (s.isEn) "Mix mode: Club Set" else "Режим: Клубный сет"
                    MixLengthMode.DYNAMIC_AI -> if (s.isEn) "Mix mode: AI DJ Set" else "Режим: AI DJ сет"
                }
                val mlSub = when (st.mixLengthMode) {
                    MixLengthMode.FULL -> if (s.isEn) "Full track to outro" else "Сведение в концовке"
                    MixLengthMode.CLUB_MID -> if (s.isEn) "Mid-track mix at breakdown" else "Перехват в середине на яме"
                    MixLengthMode.DYNAMIC_AI -> if (s.isEn) "Dynamic full & mid-track" else "Динамика: полные и перехват"
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    IconEqBars(if (st.mixLengthMode != MixLengthMode.FULL) accent else Color.White.copy(alpha = 0.78f), 19.dp)
                    Column(Modifier.weight(1f)) {
                        Text(mlLabel, color = if (st.mixLengthMode != MixLengthMode.FULL) accent else Color.White, fontSize = 13.5.sp, fontWeight = if (st.mixLengthMode != MixLengthMode.FULL) FontWeight.Bold else FontWeight.SemiBold)
                        Text(mlSub, color = Color.White.copy(alpha = 0.55f), fontSize = 11.sp)
                    }
                }
            },
            onClick = {
                Haptics.tick(ctx, view)
                val nxt = DjEngine.cycleMixLengthMode()
                val msg = when (nxt) {
                    MixLengthMode.FULL -> if (s.isEn) "Mix mode: Full tracks" else "Сведение: Полные треки"
                    MixLengthMode.CLUB_MID -> if (s.isEn) "Club Set: Mid-track mix" else "Клубный сет: сведение в середине"
                    MixLengthMode.DYNAMIC_AI -> if (s.isEn) "AI DJ Set: Dynamic mix" else "Динамический AI DJ сет"
                }
                AppToast.show(msg)
                onDismiss()
            }
        )
        DropdownMenuItem(
            text = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    IconSparkle(accent, 18.dp)
                    Column(Modifier.weight(1f)) {
                        Text(if (s.isEn) "Mix now" else "Свести сейчас", color = Color.White, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                        Text(if (s.isEn) "Transition to next track" else "Плавный переход к следующему", color = Color.White.copy(alpha = 0.55f), fontSize = 11.sp)
                    }
                }
            },
            onClick = { Haptics.snap(ctx, view); onMix(); onDismiss() }
        )
        DropdownMenuItem(
            text = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    IconVisualizer(if (visActive) accent else Color.White.copy(alpha = 0.82f), 18.dp)
                    Column(Modifier.weight(1f)) {
                        Text(if (s.isEn) "Visualizer Studio" else "Визуализатор (GPU)", color = if (visActive) accent else Color.White, fontSize = 13.5.sp, fontWeight = if (visActive) FontWeight.Bold else FontWeight.SemiBold)
                        Text(if (s.isEn) "OpenGL scenes, shaders & tuning" else "OpenGL сцены, .glsl и тюнинг", color = Color.White.copy(alpha = 0.55f), fontSize = 11.sp)
                    }
                }
            },
            onClick = { Haptics.tick(ctx, view); onDismiss(); onOpenVisualizer() }
        )
        DropdownMenuItem(
            text = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    IconDeskMode(accent, 18.dp)
                    Column(Modifier.weight(1f)) {
                        Text(if (s.isEn) "Desk Mode" else "Настольный режим", color = accent, fontSize = 13.5.sp, fontWeight = FontWeight.Bold)
                        Text(if (s.isEn) "Clock, spectrum & live lyrics stand" else "Часы, спектр и живой текст", color = Color.White.copy(alpha = 0.55f), fontSize = 11.sp)
                    }
                }
            },
            onClick = { Haptics.snap(ctx, view); onDismiss(); onOpenDeskMode() }
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun LandscapePlayerView(
    st: DjUiState,
    unified: UnifiedPlayerState,
    shownTrack: Track?,
    lyrics: TrackLyrics?,
    theme: ThemeConfig,
    favIds: Set<Long>,
    radioCfg: RadioConfig,
    radioLikedKeys: Set<String>,
    pagerState: PagerState,
    artRev: Int,
    bgTop: Color,
    accent: Color,
    showInlineLyrics: Boolean,
    isUiActive: Boolean = true,
    onToggleInlineLyrics: () -> Unit,
    onImportLrc: (Track) -> Unit,
    onRefreshLyrics: (Track, Boolean) -> Unit,
    onOpenLyricsEditor: () -> Unit,
    onToggle: () -> Unit,
    onPrev: () -> Unit,
    onNextQuick: () -> Unit,
    onMix: () -> Unit,
    onVibe: () -> Unit,
    onSeek: (Long) -> Unit,
    onOpenLibrary: () -> Unit,
    onOpenOutputSheet: () -> Unit,
    onOpenTrackMenu: (Track) -> Unit,
    onOpenDjRequest: () -> Unit,
    onOpenAddToPlaylist: (Track) -> Unit,
    onOpenQueue: () -> Unit,
    onOpenSleepTimer: () -> Unit,
    onOpenDeskMode: () -> Unit,
    visCfg: VisualizerConfig = VisualizerConfig(),
    visPreset: VisualizerPreset? = null,
    visKeepAlive: Boolean = false,
    onOpenVisualizer: () -> Unit = {}
) {
    val s = LocalStrings.current
    val ctx = LocalContext.current
    val view = LocalView.current
    var showOrderMenu by remember { mutableStateOf(false) }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .padding(start = 10.dp, end = 12.dp, top = 10.dp, bottom = 10.dp)
    ) {
        val coverSize = maxHeight.coerceAtMost(maxWidth * 0.46f).coerceAtLeast(150.dp)
        val compactH = maxHeight < 325.dp

        Row(
            modifier = Modifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Left: Square Swipable Cover Art (Local Pager or PC Remote Card)
            Box(
                modifier = Modifier
                    .size(coverSize)
                    .clipToBounds()
                    .pointerInput(Unit) {
                        var dy = 0f
                        detectVerticalDragGestures(
                            onDragStart = { dy = 0f },
                            onVerticalDrag = { _, a -> dy += a },
                            onDragEnd = { if (dy < -80f || dy > 80f) onOpenLibrary() }
                        )
                    },
                contentAlignment = Alignment.Center
            ) {
                if (unified.isPcRemote) {
                    val shape = RoundedCornerShape(theme.coverCornerDp.dp)
                    var pcDragX by remember { mutableFloatStateOf(0f) }
                    val pcShift by animateFloatAsState((pcDragX * 0.35f).coerceIn(-70f, 70f), tween(80), label = "pcLandDrag")
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer { translationX = pcShift }
                            .pointerInput(Unit) {
                                detectHorizontalDragGestures(
                                    onDragStart = { pcDragX = 0f },
                                    onHorizontalDrag = { _, dx -> pcDragX += dx },
                                    onDragEnd = {
                                        if (pcDragX < -75f) { Haptics.snap(ctx, view); onNextQuick() }
                                        else if (pcDragX > 75f) { Haptics.snap(ctx, view); onPrev() }
                                        pcDragX = 0f
                                    },
                                    onDragCancel = { pcDragX = 0f }
                                )
                            }
                            .shadow(14.dp, shape, ambientColor = Color.Black, spotColor = Color.Black)
                            .clip(shape)
                            .border(
                                if (unified.isMixing) 2.dp else 0.6.dp,
                                if (unified.isMixing) accent else Color.White.copy(alpha = 0.14f),
                                shape
                            )
                            .background(Color(0xFF161A25))
                    ) {
                        val img = unified.remoteArt
                        if (img != null) Image(img, "Cover", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                        else Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(bgTop, Color(0xFF10131C)))), contentAlignment = Alignment.Center) {
                            Text("RESONA PC", color = Color.White.copy(alpha = 0.28f), fontSize = 24.sp, fontWeight = FontWeight.Black, letterSpacing = 3.sp)
                        }
                        Row(
                            Modifier.align(Alignment.TopEnd).padding(10.dp).clip(RoundedCornerShape(50))
                                .background(Color.Black.copy(alpha = 0.68f))
                                .border(0.7.dp, accent.copy(alpha = 0.65f), RoundedCornerShape(50))
                                .clickable { Haptics.tick(ctx, view); onOpenOutputSheet() }
                                .padding(horizontal = 9.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            IconLaptop(accent, 11.dp)
                            Text("PC", color = accent, fontSize = 9.5.sp, fontWeight = FontWeight.Bold)
                        }
                        if (unified.isMixing) {
                            MixBadge(accent, unified.mixStyleLabel, Modifier.align(Alignment.BottomStart).padding(10.dp), showPercent = false)
                        }
                        Box(
                            modifier = Modifier.align(Alignment.BottomEnd).padding(9.dp).size(34.dp).clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.36f))
                                .clickable {
                                    Haptics.tick(ctx, view)
                                    val m = unified.matchedLocalTrack
                                    if (m != null) onOpenTrackMenu(m) else onOpenOutputSheet()
                                },
                            contentAlignment = Alignment.Center
                        ) { IconMoreVert(Color.White, 17.dp) }
                    }
                } else {
                    HorizontalPager(
                        state = pagerState,
                        pageSpacing = 12.dp,
                        beyondViewportPageCount = 1,
                        modifier = Modifier.fillMaxSize()
                    ) { page ->
                        val pageTrack = st.queue.getOrNull(page)
                        var pageVis by remember(pageTrack?.id, artRev) { mutableStateOf(pageTrack?.let { ArtworkLoader.getCached(it.id) } ?: TrackVisuals()) }
                        LaunchedEffect(pageTrack?.id, artRev) { if (pageTrack != null) pageVis = ArtworkLoader.load(ctx, pageTrack) }
                        val shape = RoundedCornerShape(theme.coverCornerDp.dp)

                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    val off = ((pagerState.currentPage - page) + pagerState.currentPageOffsetFraction).absoluteValue.coerceIn(0f, 1f)
                                    val sc = 1f - 0.05f * off
                                    scaleX = sc; scaleY = sc; alpha = 1f - 0.22f * off
                                }
                                .shadow(14.dp, shape, ambientColor = Color.Black, spotColor = Color.Black)
                                .clip(shape)
                                .border(
                                    if (st.isMixing && page == st.queueIndex) 2.dp else 0.5.dp,
                                    if (st.isMixing && page == st.queueIndex) accent else Color.White.copy(alpha = 0.14f),
                                    shape
                                )
                                .background(Color(0xFF161A25))
                        ) {
                            val img = pageVis.imageBitmap
                            if (img != null) Image(img, "Cover", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                            else Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(bgTop, Color(0xFF10131C)))), contentAlignment = Alignment.Center) {
                                Text("RESONA", color = Color.White.copy(alpha = 0.25f), fontSize = 28.sp, fontWeight = FontWeight.Black, letterSpacing = 4.sp)
                            }
                            if (page == pagerState.currentPage && visCfg.placement == VisualizerPlacement.COVER && visPreset != null) {
                                VisualizerSurfaceView(
                                    preset = visPreset,
                                    config = visCfg,
                                    accent = accent,
                                    secondary = bgTop,
                                    isPlaying = unified.isPlaying,
                                    isUiActive = isUiActive,
                                    keepAliveWhenPaused = visKeepAlive,
                                    modifier = Modifier.fillMaxSize().graphicsLayer { alpha = visCfg.opacity.coerceIn(0.35f, 1f) }
                                )
                            }

                            if (page == st.queueIndex) {
                                OnAirCoverOverlay(accent, st.isRequestBusy, Modifier.align(Alignment.TopStart))
                            }
                            if (pageTrack?.isRadio == true || pageTrack?.isRemoteJam == true) {
                                Row(
                                    Modifier.align(Alignment.TopEnd).padding(10.dp).clip(RoundedCornerShape(50))
                                        .background(Color.Black.copy(alpha = 0.68f))
                                        .border(0.7.dp, accent.copy(alpha = 0.65f), RoundedCornerShape(50))
                                        .padding(horizontal = 9.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    IconRadio(accent, 11.dp)
                                    Text(
                                        if (pageTrack.isRemoteJam) "JAM · ${pageTrack.jamOwnerName.take(12)}" else "RADIO",
                                        color = accent, fontSize = 9.5.sp, fontWeight = FontWeight.Bold, maxLines = 1
                                    )
                                }
                            }
                            if (st.isMixing && page == st.queueIndex) {
                                MixBadge(accent, st.activeMixStyleLabel, Modifier.align(Alignment.BottomStart).padding(10.dp))
                            }

                            Row(
                                modifier = Modifier.align(Alignment.BottomEnd).padding(9.dp),
                                horizontalArrangement = Arrangement.spacedBy(7.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                AnimatedVisibility(
                                    visible = page == pagerState.currentPage && (lyrics?.hasLyrics == true || showInlineLyrics),
                                    enter = fadeIn(tween(180)) + scaleIn(tween(180), initialScale = 0.85f),
                                    exit = fadeOut(tween(120)) + scaleOut(tween(120), targetScale = 0.85f)
                                ) {
                                    val lyrBg by animateColorAsState(
                                        if (showInlineLyrics) accent else Color.Black.copy(alpha = 0.36f),
                                        tween(180), label = "landLyrBtnBg"
                                    )
                                    val lyrTint by animateColorAsState(
                                        if (showInlineLyrics) Color(0xFF0A0B0F) else Color.White,
                                        tween(180), label = "landLyrBtnTint"
                                    )
                                    Box(
                                        modifier = Modifier.size(34.dp).clip(CircleShape)
                                            .background(lyrBg)
                                            .clickable { Haptics.tick(ctx, view); onToggleInlineLyrics() },
                                        contentAlignment = Alignment.Center
                                    ) { IconLyrics(lyrTint, 16.dp) }
                                }
                                Box(
                                    modifier = Modifier.size(34.dp).clip(CircleShape)
                                        .background(Color.Black.copy(alpha = 0.36f))
                                        .clickable { shownTrack?.let { Haptics.tick(ctx, view); onOpenTrackMenu(it) } },
                                    contentAlignment = Alignment.Center
                                ) { IconMoreVert(Color.White, 17.dp) }
                            }
                        }
                    }
                }
            }

            // Right: Track Meta + Controls + Wide Waveform OR Inline Lyrics
            AnimatedContent(
                targetState = showInlineLyrics && shownTrack != null,
                transitionSpec = {
                    (fadeIn(tween(220, easing = FastOutSlowInEasing)) +
                        slideInVertically(tween(220, easing = FastOutSlowInEasing)) { if (targetState) it / 16 else -it / 16 }) togetherWith
                        (fadeOut(tween(140, easing = FastOutSlowInEasing)) +
                            slideOutVertically(tween(150, easing = FastOutSlowInEasing)) { if (targetState) -it / 20 else it / 20 })
                },
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
                label = "landRightPanel"
            ) { lyricsOpen ->
                if (lyricsOpen && shownTrack != null) {
                    InlineLyricsPanel(
                        track = shownTrack,
                        lyrics = lyrics,
                        theme = theme,
                        isPlaying = st.isPlaying,
                        accent = accent,
                        isUiActive = isUiActive,
                        onSeek = onSeek,
                        onImportLrc = { onImportLrc(shownTrack) },
                        onRefresh = { onRefreshLyrics(shownTrack, false) },
                        onHardRefresh = { onRefreshLyrics(shownTrack, true) },
                        onOpenEditor = onOpenLyricsEditor,
                        onClose = onToggleInlineLyrics
                    )
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(top = 4.dp, bottom = 2.dp),
                        verticalArrangement = Arrangement.SpaceBetween
                    ) {
                        // Clean Top Track Meta (Output & Desk moved to right Navigation Rail)
                        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    unified.title,
                                    color = Color.White,
                                    fontSize = if (compactH) 21.sp else 24.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(Modifier.height(3.dp))
                                Text(
                                    buildString {
                                        append(unified.artist)
                                        if (unified.bpm > 0f) append(" · ${unified.bpm.toInt()} BPM")
                                        if (unified.key.isNotEmpty()) append(" · ${unified.key}")
                                    },
                                    color = Color.White.copy(alpha = 0.78f),
                                    fontSize = 14.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (shownTrack?.isRadio == true) {
                                val isLiked = RadioStore.normKey(shownTrack.artist, shownTrack.title) in radioLikedKeys
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 8.dp)) {
                                    Box(Modifier.size(36.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.09f)).clickable { Haptics.snap(ctx, view); RadioEngine.dislikeTrack(ctx, shownTrack); AppToast.show(if (s.isEn) "Skipped & hidden" else "Пропущено и скрыто") }, contentAlignment = Alignment.Center) { IconThumbDown(Color.White.copy(alpha = 0.84f), 16.dp) }
                                    Box(Modifier.size(36.dp).clip(CircleShape).background(if (isLiked) Color(0xFFF43F5E).copy(alpha = 0.22f) else Color.White.copy(alpha = 0.09f)).clickable { Haptics.snap(ctx, view); RadioEngine.likeTrack(ctx, shownTrack) }, contentAlignment = Alignment.Center) { IconHeart(if (isLiked) Color(0xFFF43F5E) else Color.White.copy(alpha = 0.90f), filled = isLiked, size = 17.dp) }
                                }
                            }
                        }

                        // Action Row
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            val moodActive = unified.activeMoodLabel.isNotEmpty() || (!unified.isPcRemote && radioCfg.mode != RadioMode.OFF)
                            Box(
                                modifier = Modifier.size(42.dp).clip(CircleShape)
                                    .then(if (moodActive) Modifier.background(accent.copy(alpha = 0.18f)).border(0.8.dp, accent.copy(alpha = 0.52f), CircleShape) else Modifier)
                                    .combinedClickable(
                                        onClick = onVibe,
                                        onLongClick = { if (!unified.isPcRemote) { Haptics.snap(ctx, view); onOpenDjRequest() } }
                                    ),
                                contentAlignment = Alignment.Center
                            ) { IconSparkle(accent, 21.dp) }

                            val likeTarget = unified.matchedLocalTrack
                            val isFavNow = when {
                                likeTarget == null -> false
                                likeTarget.isRadio -> RadioStore.normKey(likeTarget.artist, likeTarget.title) in radioLikedKeys
                                else -> likeTarget.id in favIds
                            }
                            Box(
                                modifier = Modifier.size(42.dp).clip(CircleShape).combinedClickable(
                                    enabled = likeTarget != null,
                                    onClick = {
                                        val tr = likeTarget ?: return@combinedClickable
                                        Haptics.snap(ctx, view)
                                        when {
                                            tr.isRemoteJam -> JamManager.saveRemoteTrackToDevice(ctx, tr)
                                            tr.isRadio -> RadioEngine.likeTrack(ctx, tr)
                                            else -> {
                                                val added = FavoritesStore.toggle(tr.id)
                                                AppToast.show(if (added) (if (s.isEn) "Added to Favorites" else "Добавлено в избранное") else (if (s.isEn) "Removed from Favorites" else "Убрано из избранного"))
                                            }
                                        }
                                    },
                                    onLongClick = { val tr = likeTarget ?: return@combinedClickable; if (!tr.isRadio && !tr.isRemoteJam) { Haptics.snap(ctx, view); onOpenAddToPlaylist(tr) } }
                                ),
                                contentAlignment = Alignment.Center
                            ) {
                                IconHeart(
                                    tint = when { likeTarget == null -> Color.White.copy(alpha = 0.28f); isFavNow -> Color(0xFFF43F5E); else -> Color.White.copy(alpha = 0.70f) },
                                    filled = isFavNow,
                                    size = 20.dp
                                )
                            }

                            Box(Modifier.clip(RoundedCornerShape(50)).clickable { onOpenQueue() }.padding(horizontal = 10.dp, vertical = 4.dp)) {
                                val cntText = when {
                                    unified.isPcRemote ->
                                        "${(unified.pcQueueIndex + 1).coerceAtMost(unified.pcQueue.size.coerceAtLeast(1))} / ${unified.pcQueue.size.coerceAtLeast(1)}"
                                    unified.isJamGuest -> {
                                        val tot = unified.jamQueueTotal.coerceAtLeast(st.queue.size).coerceAtLeast(1)
                                        val idx = if (unified.jamQueueTotal > 0) unified.jamQueueIndex else st.queueIndex
                                        "${(idx + 1).coerceIn(1, tot)} / $tot"
                                    }
                                    else -> {
                                        val ctxCnt = st.activeContextCount
                                        if (ctxCnt > 0) "${(st.queueIndex % ctxCnt) + 1} / $ctxCnt" else "${st.queueIndex + 1} / ${st.tracksCount}"
                                    }
                                }
                                Text(cntText, color = Color.White.copy(alpha = 0.9f), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }

                            SleepTimerActionButton(
                                accent = accent,
                                btnSize = 42.dp,
                                iconSize = 20.dp,
                                onOpenSleepTimer = {
                                    if (unified.isPcRemote) AppToast.show(if (s.isEn) "Sleep timer works on phone" else "Таймер сна работает на телефоне")
                                    else onOpenSleepTimer()
                                }
                            )

                            Box {
                                Box(
                                    modifier = Modifier.size(42.dp).clip(CircleShape).combinedClickable(
                                        onClick = {
                                            Haptics.tick(ctx, view)
                                            if (unified.isPcRemote) {
                                                PlaybackRouter.toggleAutoMix(s.isEn)
                                            } else {
                                                val m = DjEngine.cycleOrderMode()
                                                val lbl = when (m) {
                                                    DjOrderMode.SEQUENTIAL -> if (s.isEn) "Play in order" else "По порядку"
                                                    DjOrderMode.SHUFFLE -> if (s.isEn) "Standard Shuffle" else "Обычный шафл"
                                                    DjOrderMode.SMART_SHUFFLE -> if (s.isEn) "Smart Shuffle" else "Умный шафл"
                                                }
                                                AppToast.show(lbl)
                                            }
                                        },
                                        onLongClick = { if (!unified.isPcRemote) { Haptics.snap(ctx, view); showOrderMenu = true } }
                                    ),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (unified.isPcRemote) {
                                        IconCrossfade(if (unified.autoMix || unified.isMixing) accent else Color.White.copy(alpha = 0.50f), 20.dp)
                                    } else {
                                        when (st.orderMode) {
                                            DjOrderMode.SEQUENTIAL -> IconShuffle(Color.White.copy(alpha = 0.42f), 20.dp)
                                            DjOrderMode.SHUFFLE -> IconShuffle(accent, 20.dp)
                                            DjOrderMode.SMART_SHUFFLE -> IconSmartShuffle(accent, 21.dp)
                                        }
                                        if (st.repeatMode == DjRepeatMode.ONE) {
                                            Box(Modifier.align(Alignment.BottomEnd).padding(6.dp).size(7.dp).clip(CircleShape).background(accent))
                                        }
                                    }
                                }
                                OrderOptionsDropdownMenu(
                                    expanded = showOrderMenu,
                                    st = st,
                                    accent = accent,
                                    onDismiss = { showOrderMenu = false },
                                    onMix = onMix,
                                    visActive = visCfg.isActive,
                                    onOpenVisualizer = onOpenVisualizer,
                                    onOpenDeskMode = onOpenDeskMode
                                )
                            }
                        }

                        // Wide Waveform
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            if (theme.waveformStyle == WaveformStyle.TAPE) {
                                PowerampTapeWaveform(
                                    trackId = unified.trackId,
                                    peaks = unified.waveform,
                                    durationMs = unified.durMs,
                                    isPlaying = unified.isPlaying,
                                    isMixing = unified.isMixing,
                                    accent = accent,
                                    showRemaining = theme.showRemaining,
                                    mixMarkerMs = unified.mixMarkerMs,
                                    heightDp = if (compactH) 118.dp else 138.dp,
                                    isUiActive = isUiActive,
                                    externalPosMs = if (unified.isPcRemote) unified.posMs else null,
                                    externalSyncedAtMs = if (unified.isPcRemote) unified.syncedAtMs else 0L,
                                    onToggle = onToggle, onPrev = onPrev, onNext = onNextQuick, onSeek = onSeek
                                )
                            } else {
                                StaticWaveformControls(
                                    trackId = unified.trackId,
                                    peaks = unified.waveform,
                                    durationMs = unified.durMs,
                                    isPlaying = unified.isPlaying,
                                    isMixing = unified.isMixing,
                                    accent = accent,
                                    showRemaining = theme.showRemaining,
                                    mixMarkerMs = unified.mixMarkerMs,
                                    isUiActive = isUiActive,
                                    externalPosMs = if (unified.isPcRemote) unified.posMs else null,
                                    externalSyncedAtMs = if (unified.isPcRemote) unified.syncedAtMs else 0L,
                                    onToggle = onToggle, onPrev = onPrev, onNext = onNextQuick, onSeek = onSeek
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
