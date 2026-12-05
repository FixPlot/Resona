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

private tailrec fun Context.findActivity(): Activity? = when (this) {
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
    onOpenDeskMode: () -> Unit
) {
    val ctx = LocalContext.current
    val view = LocalView.current
    var showOutputPopup by remember { mutableStateOf(false) }

    val isPcActive = pcRemoteActive
    val isExternalActive = isPcActive || outState.activeRoute != AudioOutputRoute.SPEAKER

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

            if (activeScreen != ActiveScreen.PLAYER && st.current != null) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .border(1.dp, accent.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
                        .clickable { Haptics.tick(ctx, view); onOpenPlayer() },
                    contentAlignment = Alignment.Center
                ) {
                    TrackThumb(st.current, accent, 36.dp)
                }
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(accent.copy(alpha = if (st.isPlaying) 0.22f else 0.12f))
                        .border(0.7.dp, accent.copy(alpha = 0.48f), CircleShape)
                        .clickable { Haptics.tick(ctx, view); onTogglePlay() },
                    contentAlignment = Alignment.Center
                ) {
                    if (st.isPlaying) IconPause(accent, 16.dp) else IconPlay(accent, 16.dp)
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
                    if (isPcActive) IconLaptop(iconTint, 18.dp)
                    else DeviceKindIcon(outState.activeKind, iconTint, 18.dp)
                    if (!isPcActive && pcConnected) {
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
                    val conn by PhoneConnectManager.state.collectAsState()
                    AudioOutputPopupMenu(
                        expanded = true,
                        st = st,
                        outState = outState,
                        conn = conn,
                        accent = accent,
                        onOpenPcSettings = { showOutputPopup = false; onOpenPcSettings() },
                        onDismiss = { showOutputPopup = false }
                    )
                }
            }

            if (activeScreen == ActiveScreen.PLAYER) {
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
private fun RailNavButton(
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
    onOpenTrackMenu: (Track) -> Unit,
    onOpenDjRequest: () -> Unit,
    onOpenAddToPlaylist: (Track) -> Unit,
    onOpenQueue: () -> Unit,
    onOpenSleepTimer: () -> Unit,
    onOpenDeskMode: () -> Unit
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
            // Left: Square Swipable Cover Art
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

                        if (page == st.queueIndex) {
                            OnAirCoverOverlay(accent, st.isRequestBusy, Modifier.align(Alignment.TopStart))
                        }
                        if (pageTrack?.isRadio == true) {
                            Row(
                                Modifier.align(Alignment.TopEnd).padding(10.dp).clip(RoundedCornerShape(50))
                                    .background(Color.Black.copy(alpha = 0.68f))
                                    .border(0.7.dp, accent.copy(alpha = 0.65f), RoundedCornerShape(50))
                                    .padding(horizontal = 9.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                IconRadio(accent, 11.dp)
                                Text("RADIO", color = accent, fontSize = 9.5.sp, fontWeight = FontWeight.Bold)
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
                                    shownTrack?.title ?: s.readyToPlay,
                                    color = Color.White,
                                    fontSize = if (compactH) 21.sp else 24.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(Modifier.height(3.dp))
                                Text(
                                    buildString {
                                        append(shownTrack?.artist ?: st.status)
                                        if (shownTrack != null && shownTrack.bpm > 0f) append(" · ${shownTrack.bpm.toInt()} BPM")
                                        if (shownTrack != null && shownTrack.key.isNotEmpty()) append(" · ${shownTrack.key}")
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
                            val moodActive = st.activeMoodLabel.isNotEmpty() || radioCfg.mode != RadioMode.OFF
                            Box(
                                modifier = Modifier.size(42.dp).clip(CircleShape)
                                    .then(if (moodActive) Modifier.background(accent.copy(alpha = 0.18f)).border(0.8.dp, accent.copy(alpha = 0.52f), CircleShape) else Modifier)
                                    .combinedClickable(onClick = onVibe, onLongClick = { Haptics.snap(ctx, view); onOpenDjRequest() }),
                                contentAlignment = Alignment.Center
                            ) { IconSparkle(accent, 21.dp) }

                            val likeTarget = shownTrack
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
                                        if (tr.isRadio) RadioEngine.likeTrack(ctx, tr)
                                        else {
                                            val added = FavoritesStore.toggle(tr.id)
                                            AppToast.show(if (added) (if (s.isEn) "Added to Favorites" else "Добавлено в избранное") else (if (s.isEn) "Removed from Favorites" else "Убрано из избранного"))
                                        }
                                    },
                                    onLongClick = { val tr = likeTarget ?: return@combinedClickable; if (!tr.isRadio) { Haptics.snap(ctx, view); onOpenAddToPlaylist(tr) } }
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
                                val ctxCnt = st.activeContextCount
                                val cntText = if (ctxCnt > 0) "${(st.queueIndex % ctxCnt) + 1} / $ctxCnt" else "${st.queueIndex + 1} / ${st.tracksCount}"
                                Text(cntText, color = Color.White.copy(alpha = 0.9f), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }

                            SleepTimerActionButton(
                                accent = accent,
                                btnSize = 42.dp,
                                iconSize = 20.dp,
                                onOpenSleepTimer = onOpenSleepTimer
                            )

                            Box {
                                Box(
                                    modifier = Modifier.size(42.dp).clip(CircleShape).combinedClickable(
                                        onClick = {
                                            Haptics.tick(ctx, view)
                                            val m = DjEngine.cycleOrderMode()
                                            val lbl = when (m) {
                                                DjOrderMode.SEQUENTIAL -> if (s.isEn) "Play in order" else "По порядку"
                                                DjOrderMode.SHUFFLE -> if (s.isEn) "Standard Shuffle" else "Обычный шафл"
                                                DjOrderMode.SMART_SHUFFLE -> if (s.isEn) "Smart Shuffle" else "Умный шафл"
                                            }
                                            AppToast.show(lbl)
                                        },
                                        onLongClick = { Haptics.snap(ctx, view); showOrderMenu = true }
                                    ),
                                    contentAlignment = Alignment.Center
                                ) {
                                    when (st.orderMode) {
                                        DjOrderMode.SEQUENTIAL -> IconShuffle(Color.White.copy(alpha = 0.42f), 20.dp)
                                        DjOrderMode.SHUFFLE -> IconShuffle(accent, 20.dp)
                                        DjOrderMode.SMART_SHUFFLE -> IconSmartShuffle(accent, 21.dp)
                                    }
                                    if (st.repeatMode == DjRepeatMode.ONE) {
                                        Box(Modifier.align(Alignment.BottomEnd).padding(6.dp).size(7.dp).clip(CircleShape).background(accent))
                                    }
                                }
                                OrderOptionsDropdownMenu(
                                    expanded = showOrderMenu,
                                    st = st,
                                    accent = accent,
                                    onDismiss = { showOrderMenu = false },
                                    onMix = onMix,
                                    onOpenDeskMode = onOpenDeskMode
                                )
                            }
                        }

                        // Wide Waveform
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            if (theme.waveformStyle == WaveformStyle.TAPE) {
                                PowerampTapeWaveform(
                                    trackId = st.current?.id ?: 0L,
                                    peaks = st.current?.waveform ?: "",
                                    durationMs = st.durationMs,
                                    isPlaying = st.isPlaying,
                                    isMixing = st.isMixing,
                                    accent = accent,
                                    showRemaining = theme.showRemaining,
                                    mixMarkerMs = st.activeMidOutMs,
                                    heightDp = if (compactH) 118.dp else 138.dp,
                                    isUiActive = isUiActive,
                                    onToggle = onToggle, onPrev = onPrev, onNext = onNextQuick, onSeek = onSeek
                                )
                            } else {
                                StaticWaveformControls(
                                    trackId = st.current?.id ?: 0L,
                                    peaks = st.current?.waveform ?: "",
                                    durationMs = st.durationMs,
                                    isPlaying = st.isPlaying,
                                    isMixing = st.isMixing,
                                    accent = accent,
                                    showRemaining = theme.showRemaining,
                                    mixMarkerMs = st.activeMidOutMs,
                                    isUiActive = isUiActive,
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

private enum class DeskPanelMode(val ru: String, val en: String) {
    CLOCK("Часы", "Clock"),
    LYRICS("Текст", "Lyrics"),
    VISUAL("Спектр", "Spectrum")
}

@Composable
internal fun DeskModeOverlay(
    st: DjUiState,
    track: Track?,
    visuals: TrackVisuals,
    lyrics: TrackLyrics?,
    theme: ThemeConfig,
    favIds: Set<Long>,
    bgTop: Color,
    bgMid: Color,
    accent: Color,
    onToggle: () -> Unit,
    onPrev: () -> Unit,
    onNextQuick: () -> Unit,
    onVibe: () -> Unit,
    onSeek: (Long) -> Unit = { DjEngine.seekTo(it) },
    onClose: () -> Unit
) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val en = LocalStrings.current.isEn
    val isLand = isLandscapeLayout()
    val prefs = remember(ctx) { ctx.applicationContext.getSharedPreferences("ai_dj_theme", Context.MODE_PRIVATE) }

    var panelMode by remember {
        val saved = prefs.getString("desk_panel_mode", "CLOCK") ?: "CLOCK"
        mutableStateOf(runCatching { DeskPanelMode.valueOf(saved) }.getOrDefault(DeskPanelMode.CLOCK))
    }
    var nightDim by remember { mutableStateOf(false) }
    var hudVisible by remember { mutableStateOf(true) }

    // Keep screen awake while in Desk Mode (system bars are managed by SyncSystemBarsForMode)
    val activity = remember(ctx) { ctx.findActivity() }
    DisposableEffect(activity) {
        val win = activity?.window
        win?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            win?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }
    val isForeground = LocalAppForeground.current
    val needSpectrum = isForeground && (panelMode != DeskPanelMode.LYRICS || lyrics?.hasLyrics != true)
    DisposableEffect(needSpectrum) {
        if (needSpectrum) AudioSpectrumBus.registerObserver()
        onDispose {
            if (needSpectrum) AudioSpectrumBus.unregisterObserver()
        }
    }

    // Live wall-clock tick every second
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(isForeground) {
        if (!isForeground) return@LaunchedEffect
        while (isActive) {
            nowMs = System.currentTimeMillis()
            delay(1000L - (nowMs % 1000L) + 20L)
        }
    }
    val loc = remember(en) { if (en) Locale.US else Locale("ru") }
    val hhmmFmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    val secFmt = remember { SimpleDateFormat("ss", Locale.getDefault()) }
    val dateFmt = remember(loc) { SimpleDateFormat("EEEE, d MMM", loc) }
    val timeStr = remember(nowMs) { hhmmFmt.format(Date(nowMs)) }
    val secStr = remember(nowMs) { secFmt.format(Date(nowMs)) }
    val dateStr = remember(nowMs, dateFmt) { dateFmt.format(Date(nowMs)).replaceFirstChar { it.uppercase(loc) } }

    // Smooth playback position for progress bar & live lyrics
    val playPosMs = remember { mutableLongStateOf(DjEngine.currentPositionMs()) }
    LaunchedEffect(track?.id, st.isPlaying, isForeground) {
        if (!isForeground) return@LaunchedEffect
        playPosMs.longValue = DjEngine.currentPositionMs()
        while (isActive) {
            playPosMs.longValue = DjEngine.currentPositionMs()
            delay(if (st.isPlaying) 60L else 300L)
        }
    }

    // Live 48-bar spectrum state
    val displayBars = remember { FloatArray(AudioSpectrumBus.BARS) }
    val peakBars = remember { FloatArray(AudioSpectrumBus.BARS) }
    val targetBars = remember { FloatArray(AudioSpectrumBus.BARS) }
    val specFrame = remember { mutableIntStateOf(0) }
    val playingState by rememberUpdatedState(st.isPlaying)

    LaunchedEffect(st.isPlaying, needSpectrum) {
        if (!needSpectrum) return@LaunchedEffect
        var lastNs = 0L
        while (isActive) {
            var keep = false
            withFrameNanos { now ->
                val dt = if (lastNs == 0L) 0.016f else ((now - lastNs) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
                lastNs = now
                var anyVis = false
                if (playingState && AudioSpectrumBus.sampleAt(SystemClock.elapsedRealtime(), targetBars)) {
                    val att = 1f - exp(-dt / 0.018f)
                    val rel = 1f - exp(-dt / 0.095f)
                    for (i in 0 until AudioSpectrumBus.BARS) {
                        val t = targetBars[i]
                        val cur = displayBars[i]
                        val next = cur + (t - cur) * (if (t > cur) att else rel)
                        displayBars[i] = if (next < 0.003f) 0f else next
                        peakBars[i] = if (displayBars[i] >= peakBars[i]) displayBars[i] else (peakBars[i] - dt * 0.42f).coerceAtLeast(0f)
                        if (displayBars[i] > 0f || peakBars[i] > 0f) anyVis = true
                    }
                } else {
                    val dec = exp(-dt / 0.09f)
                    for (i in 0 until AudioSpectrumBus.BARS) {
                        val next = displayBars[i] * dec
                        displayBars[i] = if (next < 0.003f) 0f else next
                        peakBars[i] = (peakBars[i] - dt * 0.55f).coerceAtLeast(0f)
                        if (displayBars[i] > 0f || peakBars[i] > 0f) anyVis = true
                    }
                }
                if (playingState || anyVis) {
                    specFrame.intValue = specFrame.intValue + 1
                    keep = true
                }
            }
            if (!keep) break
        }
    }

    val tid = track?.id ?: 0L
    val matchedVisuals = remember(tid, visuals) {
        when {
            tid != 0L && visuals.trackId == tid -> visuals
            tid != 0L -> ArtworkLoader.getCached(tid) ?: TrackVisuals(trackId = tid)
            else -> TrackVisuals()
        }
    }
    val srcBg = matchedVisuals.bgBitmap
    val blurBg by produceState(
        initialValue = if (tid != 0L) (ArtworkLoader.getCachedFluidBg(tid) ?: matchedVisuals.defaultBlurBg) else null,
        keys = arrayOf(tid, srcBg)
    ) {
        if (tid == 0L || srcBg == null) {
            value = null
            return@produceState
        }
        value = ArtworkLoader.getCachedFluidBg(tid) ?: withContext(Dispatchers.Default) {
            ArtworkLoader.getFluidLyricsBg(tid, srcBg)
        }
    }

    val dimOverlayAlpha by animateFloatAsState(if (nightDim) 0.58f else 0.0f, tween(350), label = "deskDim")
    val contentDimAlpha by animateFloatAsState(if (nightDim) 0.76f else 1.0f, tween(350), label = "deskContentDim")

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(if (theme.colorMode == ThemeColorMode.AMOLED) Color.Black else bgMid)
            .pointerInput(Unit) {
                detectTapGestures { hudVisible = !hudVisible }
            }
    ) {
        // Blurred ambient artwork background
        if (theme.colorMode != ThemeColorMode.AMOLED) {
            Crossfade(
                targetState = blurBg,
                animationSpec = tween(380),
                label = "deskBgFade"
            ) { img ->
                if (img != null) {
                    Box(Modifier.fillMaxSize()) {
                        Image(
                            bitmap = img,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            filterQuality = FilterQuality.Low,
                            modifier = Modifier.fillMaxSize()
                        )
                        Box(
                            Modifier.fillMaxSize().background(
                                Brush.verticalGradient(
                                    0f to Color.Black.copy(alpha = 0.54f),
                                    0.5f to Color.Black.copy(alpha = 0.44f),
                                    1f to Color.Black.copy(alpha = 0.72f)
                                )
                            )
                        )
                    }
                } else {
                    Box(
                        Modifier.fillMaxSize().background(
                            Brush.radialGradient(listOf(accent.copy(alpha = 0.16f), Color.Black), radius = 1100f)
                        )
                    )
                }
            }
        } else {
            Box(
                Modifier.fillMaxSize().background(
                    Brush.radialGradient(listOf(accent.copy(alpha = 0.16f), Color.Black), radius = 1100f)
                )
            )
        }

        if (dimOverlayAlpha > 0.01f) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = dimOverlayAlpha)))
        }

        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.displayCutout)
                .padding(horizontal = 24.dp, vertical = 16.dp)
                .graphicsLayer { alpha = contentDimAlpha }
        ) {
            val coverSide = if (isLand) {
                (maxHeight - 28.dp).coerceAtMost(maxWidth * 0.38f).coerceAtLeast(140.dp)
            } else {
                (maxWidth * 0.62f).coerceAtMost(maxHeight * 0.34f).coerceAtLeast(150.dp)
            }

            val coverBlock: @Composable () -> Unit = {
                val shape = RoundedCornerShape((theme.coverCornerDp + 2f).dp)
                var dragSum by remember { mutableFloatStateOf(0f) }
                Box(
                    modifier = Modifier
                        .size(coverSide)
                        .shadow(18.dp, shape, ambientColor = Color.Black, spotColor = Color.Black)
                        .clip(shape)
                        .border(1.dp, if (st.isMixing) accent else Color.White.copy(alpha = 0.16f), shape)
                        .background(Color(0xFF141824))
                        .pointerInput(Unit) {
                            detectHorizontalDragGestures(
                                onDragStart = { dragSum = 0f },
                                onHorizontalDrag = { _, dx -> dragSum += dx },
                                onDragEnd = {
                                    if (dragSum < -75f) { Haptics.snap(ctx, view); onNextQuick() }
                                    else if (dragSum > 75f) { Haptics.snap(ctx, view); onPrev() }
                                }
                            )
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Crossfade(
                        targetState = matchedVisuals.imageBitmap,
                        animationSpec = tween(220),
                        label = "deskCoverFade"
                    ) { img ->
                        if (img != null) Image(img, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                        else Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(bgTop, Color(0xFF0E1119)))), contentAlignment = Alignment.Center) {
                            Text("RESONA", color = Color.White.copy(alpha = 0.25f), fontSize = 26.sp, fontWeight = FontWeight.Black, letterSpacing = 4.sp)
                        }
                    }
                    if (st.isMixing) {
                        MixBadge(accent, st.activeMixStyleLabel, Modifier.align(Alignment.BottomStart).padding(10.dp))
                    }
                }
            }

            val rightPanel: @Composable (Modifier) -> Unit = { mod ->
                Column(
                    modifier = mod,
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    // Top HUD bar (mode tabs + dim + close)
                    AnimatedVisibility(
                        visible = hudVisible,
                        enter = fadeIn(tween(180)),
                        exit = fadeOut(tween(180))
                    ) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(Color.White.copy(alpha = 0.08f))
                                    .border(0.6.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(50))
                                    .padding(3.dp),
                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                DeskPanelMode.entries.forEach { m ->
                                    val sel = panelMode == m
                                    Box(
                                        Modifier
                                            .clip(RoundedCornerShape(50))
                                            .background(if (sel) accent else Color.Transparent)
                                            .clickable {
                                                Haptics.tick(ctx, view)
                                                panelMode = m
                                                prefs.edit().putString("desk_panel_mode", m.name).apply()
                                            }
                                            .padding(horizontal = 11.dp, vertical = 5.dp)
                                    ) {
                                        Text(
                                            if (en) m.en else m.ru,
                                            color = if (sel) Color(0xFF0A0B0F) else Color.White.copy(alpha = 0.80f),
                                            fontSize = 11.sp, fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.weight(1f))
                            Box(
                                Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .background(if (nightDim) accent.copy(alpha = 0.24f) else Color.White.copy(alpha = 0.09f))
                                    .border(0.6.dp, if (nightDim) accent else Color.White.copy(alpha = 0.14f), CircleShape)
                                    .clickable { Haptics.tick(ctx, view); nightDim = !nightDim },
                                contentAlignment = Alignment.Center
                            ) { IconMoonDim(if (nightDim) accent else Color.White.copy(alpha = 0.85f), 16.dp) }
                            Box(
                                Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .background(Color.White.copy(alpha = 0.09f))
                                    .border(0.6.dp, Color.White.copy(alpha = 0.14f), CircleShape)
                                    .clickable { Haptics.tick(ctx, view); onClose() },
                                contentAlignment = Alignment.Center
                            ) { IconClose(Color.White.copy(alpha = 0.90f), 14.dp) }
                        }
                    }

                    // Center Stage
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
                        AnimatedContent(
                            targetState = panelMode,
                            transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(150)) },
                            label = "deskPanel"
                        ) { mode ->
                            when (mode) {
                                DeskPanelMode.CLOCK -> {
                                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Text(
                                                timeStr,
                                                color = Color.White,
                                                fontSize = if (isLand) 58.sp else 50.sp,
                                                fontWeight = FontWeight.Black,
                                                letterSpacing = (-1.5).sp,
                                                lineHeight = if (isLand) 60.sp else 52.sp
                                            )
                                            Text(
                                                secStr,
                                                color = accent,
                                                fontSize = 20.sp,
                                                fontWeight = FontWeight.Bold,
                                                fontFamily = FontFamily.Monospace,
                                                modifier = Modifier.padding(bottom = 10.dp)
                                            )
                                            Spacer(Modifier.weight(1f))
                                            Text(
                                                dateStr,
                                                color = Color.White.copy(alpha = 0.62f),
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                modifier = Modifier.padding(bottom = 12.dp)
                                            )
                                        }
                                        DeskSpectrumCanvas(
                                            bars = displayBars,
                                            peaks = peakBars,
                                            frameTickState = specFrame,
                                            accent = accent,
                                            mirrored = true,
                                            modifier = Modifier.fillMaxWidth().height(if (isLand) 68.dp else 76.dp)
                                        )
                                        Column {
                                            Text(track?.title ?: "Resona", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text(track?.artist ?: st.status, color = Color.White.copy(alpha = 0.68f), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                    }
                                }

                                DeskPanelMode.LYRICS -> {
                                    DeskLiveLyricsPane(
                                        lyrics = lyrics,
                                        track = track,
                                        theme = theme,
                                        isPlaying = st.isPlaying && isForeground,
                                        timeStr = timeStr,
                                        bars = displayBars,
                                        peaks = peakBars,
                                        frameTickState = specFrame,
                                        accent = accent,
                                        onSeek = onSeek
                                    )
                                }

                                DeskPanelMode.VISUAL -> {
                                    Column(Modifier.fillMaxWidth().fillMaxHeight(), verticalArrangement = Arrangement.SpaceBetween) {
                                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                                            Column(Modifier.weight(1f)) {
                                                Text(track?.title ?: "Resona", color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                Text(track?.artist ?: st.status, color = Color.White.copy(alpha = 0.70f), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            }
                                            Text(timeStr, color = Color.White.copy(alpha = 0.72f), fontSize = 16.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                                        }
                                        DeskSpectrumCanvas(
                                            bars = displayBars,
                                            peaks = peakBars,
                                            frameTickState = specFrame,
                                            accent = accent,
                                            mirrored = false,
                                            modifier = Modifier.fillMaxWidth().weight(1f).padding(vertical = 10.dp)
                                        )
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                            val metaBadges = buildList {
                                                if (track != null && track.bpm > 0f) add("${track.bpm.toInt()} BPM")
                                                if (track != null && track.key.isNotEmpty()) add(track.key)
                                                if (st.activeOutputSpec.isNotBlank()) add(st.activeOutputSpec)
                                            }
                                            metaBadges.forEach { b ->
                                                Box(
                                                    Modifier.clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = 0.08f))
                                                        .padding(horizontal = 9.dp, vertical = 3.dp)
                                                ) { Text(b, color = accent, fontSize = 10.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Bottom Progress (interactive seek bar) + Floating Controls
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        DeskSeekBar(
                            trackId = tid,
                            posState = playPosMs,
                            durationMs = st.durationMs,
                            isMixing = st.isMixing,
                            hudVisible = hudVisible,
                            showRemaining = theme.showRemaining,
                            accent = accent,
                            onSeek = { target ->
                                playPosMs.longValue = target
                                onSeek(target)
                            }
                        )

                        AnimatedVisibility(
                            visible = hudVisible,
                            enter = fadeIn(tween(180)) + expandVertically(tween(180)),
                            exit = fadeOut(tween(180)) + shrinkVertically(tween(180))
                        ) {
                            val isFav = track != null && track.id in favIds
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceEvenly
                            ) {
                                Box(Modifier.size(40.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.08f)).clickable { Haptics.snap(ctx, view); onVibe() }, contentAlignment = Alignment.Center) { IconSparkle(accent, 19.dp) }
                                Box(Modifier.size(40.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.08f)).clickable { Haptics.tick(ctx, view); onPrev() }, contentAlignment = Alignment.Center) { IconPrev(Color.White, 19.dp) }
                                Box(Modifier.size(48.dp).clip(CircleShape).background(accent).clickable { Haptics.snap(ctx, view); onToggle() }, contentAlignment = Alignment.Center) {
                                    if (st.isPlaying) IconPause(Color(0xFF0A0B0F), 22.dp) else IconPlay(Color(0xFF0A0B0F), 22.dp)
                                }
                                Box(Modifier.size(40.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.08f)).clickable { Haptics.tick(ctx, view); onNextQuick() }, contentAlignment = Alignment.Center) { IconNext(Color.White, 19.dp) }
                                Box(Modifier.size(40.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.08f)).clickable(enabled = track != null) { track?.let { Haptics.snap(ctx, view); FavoritesStore.toggle(it.id) } }, contentAlignment = Alignment.Center) {
                                    IconHeart(if (isFav) Color(0xFFF43F5E) else Color.White.copy(alpha = 0.78f), filled = isFav, size = 18.dp)
                                }
                            }
                        }
                    }
                }
            }

            if (isLand) {
                Row(
                    Modifier.fillMaxSize(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(26.dp)
                ) {
                    coverBlock()
                    rightPanel(Modifier.weight(1f).fillMaxHeight())
                }
            } else {
                Column(
                    Modifier.fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(18.dp)
                ) {
                    Spacer(Modifier.height(6.dp))
                    coverBlock()
                    rightPanel(Modifier.weight(1f).fillMaxWidth())
                }
            }
        }
    }
}

@Composable
private fun DeskLiveLyricsPane(
    lyrics: TrackLyrics?,
    track: Track?,
    theme: ThemeConfig,
    isPlaying: Boolean,
    timeStr: String,
    bars: FloatArray,
    peaks: FloatArray,
    frameTickState: IntState,
    accent: Color,
    onSeek: (Long) -> Unit
) {
    val en = LocalStrings.current.isEn
    Column(Modifier.fillMaxWidth().fillMaxHeight(), verticalArrangement = Arrangement.SpaceBetween) {
        Row(
            Modifier.fillMaxWidth().padding(bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                "${track?.title.orEmpty()} · ${track?.artist.orEmpty()}",
                color = Color.White.copy(alpha = 0.64f),
                fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(end = 10.dp)
            )
            Text(timeStr, color = accent, fontSize = 15.sp, fontWeight = FontWeight.ExtraBold, fontFamily = FontFamily.Monospace)
        }

        if (lyrics != null && lyrics.hasLyrics && track != null) {
            Box(Modifier.fillMaxWidth().weight(1f)) {
                SpicyLyricsLinesView(
                    trackId = track.id,
                    lyrics = lyrics,
                    theme = theme,
                    translation = null,
                    isTranslating = false,
                    isPlaying = isPlaying,
                    accent = accent,
                    onSeek = onSeek,
                    horizontalPadding = 2.dp,
                    topPadding = 18.dp,
                    bottomPadding = 76.dp,
                    activeViewportFraction = 0.34f,
                    showFooter = false
                )
            }
        } else {
            Column(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.Start) {
                DeskSpectrumCanvas(bars, peaks, frameTickState, accent, mirrored = true, modifier = Modifier.fillMaxWidth().height(72.dp))
                Spacer(Modifier.height(10.dp))
                Text(
                    if (en) "No lyrics for this track" else "Нет текста для этого трека",
                    color = Color.White.copy(alpha = 0.46f), fontSize = 13.sp, fontWeight = FontWeight.Medium
                )
            }
        }
    }
}

@Composable
private fun DeskSpectrumCanvas(
    bars: FloatArray,
    peaks: FloatArray,
    frameTickState: IntState,
    accent: Color,
    mirrored: Boolean,
    modifier: Modifier = Modifier
) {
    val barBrush = remember(accent, mirrored) {
        if (mirrored) {
            Brush.verticalGradient(
                0f to accent,
                0.5f to Color.White,
                1f to accent
            )
        } else {
            Brush.verticalGradient(
                0f to Color.White,
                0.45f to accent,
                1f to accent.copy(alpha = 0.42f)
            )
        }
    }
    Canvas(modifier) {
        @Suppress("UNUSED_VARIABLE") val t = frameTickState.intValue
        val n = bars.size.coerceAtLeast(1)
        val slot = size.width / n
        val bw = (slot * 0.58f).coerceAtLeast(2.dp.toPx())
        val rad = CornerRadius(bw / 2f, bw / 2f)
        val midY = size.height / 2f

        for (i in 0 until n) {
            val v = bars[i].coerceIn(0f, 1f)
            val x = i * slot + (slot - bw) / 2f
            if (mirrored) {
                val halfH = (v * size.height * 0.46f).coerceAtLeast(bw * 0.45f)
                val alpha = (0.20f + v * 0.76f).coerceIn(0.20f, 0.96f)
                drawRoundRect(
                    brush = barBrush,
                    topLeft = Offset(x, midY - halfH),
                    size = Size(bw, halfH * 2f),
                    cornerRadius = rad,
                    alpha = alpha
                )
            } else {
                val h = (v * size.height * 0.90f).coerceAtLeast(bw * 0.45f)
                val topY = size.height - h
                val alpha = (0.22f + v * 0.74f).coerceIn(0.22f, 0.96f)
                drawRoundRect(
                    brush = barBrush,
                    topLeft = Offset(x, topY),
                    size = Size(bw, h),
                    cornerRadius = rad,
                    alpha = alpha
                )
                val pk = peaks[i].coerceIn(0f, 1f)
                if (pk > 0.04f) {
                    val py = (size.height - pk * size.height * 0.90f - 3.dp.toPx()).coerceAtLeast(2.dp.toPx())
                    drawRoundRect(Color.White.copy(alpha = 0.85f), Offset(x, py), Size(bw, 2.2.dp.toPx()), rad)
                }
            }
        }
    }
}


@Composable
private fun DeskSeekBar(
    trackId: Long,
    posState: LongState,
    durationMs: Long,
    isMixing: Boolean,
    hudVisible: Boolean,
    showRemaining: Boolean,
    accent: Color,
    onSeek: (Long) -> Unit
) {
    val ctx = LocalContext.current
    val view = LocalView.current
    var dragPosMs by remember(trackId) { mutableStateOf<Long?>(null) }
    val curDur by rememberUpdatedState(durationMs)
    val curMixing by rememberUpdatedState(isMixing)
    val curOnSeek by rememberUpdatedState(onSeek)

    val isScrubbing = dragPosMs != null
    val leftTimeText by remember(posState, durationMs) {
        derivedStateOf {
            val p = (dragPosMs ?: posState.longValue).coerceIn(0L, durationMs.coerceAtLeast(1L))
            fmtTime((p / 1000L) * 1000L)
        }
    }
    val rightTimeText by remember(posState, durationMs, showRemaining) {
        derivedStateOf {
            if (showRemaining && durationMs > 0L) {
                val p = (dragPosMs ?: posState.longValue).coerceIn(0L, durationMs)
                "-${fmtTime((durationMs - (p / 1000L) * 1000L).coerceAtLeast(0L))}"
            } else {
                fmtTime(durationMs)
            }
        }
    }

    val trackH by animateDpAsState(
        targetValue = when {
            isScrubbing -> 6.dp
            hudVisible -> 4.dp
            else -> 3.dp
        },
        animationSpec = tween(140),
        label = "deskSeekTrackH"
    )
    val thumbR by animateDpAsState(
        targetValue = when {
            isScrubbing -> 7.dp
            hudVisible -> 4.8.dp
            else -> 0.dp
        },
        animationSpec = tween(150),
        label = "deskSeekThumbR"
    )

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = leftTimeText,
            color = if (isScrubbing) accent else Color.White.copy(alpha = 0.60f),
            fontSize = 10.5.sp,
            fontWeight = if (isScrubbing) FontWeight.Bold else FontWeight.Normal,
            fontFamily = FontFamily.Monospace
        )

        Canvas(
            modifier = Modifier
                .weight(1f)
                .height(28.dp)
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        if (curMixing || curDur <= 0L) return@awaitEachGesture
                        down.consume()
                        val padX = 7.dp.toPx()
                        val usableW = (size.width - padX * 2f).coerceAtLeast(1f)
                        fun posForX(x: Float): Long =
                            (((x - padX) / usableW).coerceIn(0f, 1f) * curDur).toLong()

                        var lastTarget = posForX(down.position.x)
                        dragPosMs = lastTarget
                        Haptics.tick(ctx, view)

                        while (true) {
                            val ev = awaitPointerEvent()
                            val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                            if (!ch.pressed) {
                                ch.consume()
                                dragPosMs = null
                                curOnSeek(lastTarget)
                                break
                            }
                            ch.consume()
                            lastTarget = posForX(ch.position.x)
                            dragPosMs = lastTarget
                        }
                    }
                }
        ) {
            val d = curDur
            val shownPos = (dragPosMs ?: posState.longValue).coerceIn(0L, d.coerceAtLeast(1L))
            val frac = if (d > 0L) (shownPos.toFloat() / d.toFloat()).coerceIn(0f, 1f) else 0f
            val padX = 7.dp.toPx()
            val usableW = (size.width - padX * 2f).coerceAtLeast(1f)
            val cy = size.height / 2f
            val th = trackH.toPx()
            val rad = CornerRadius(th / 2f, th / 2f)

            drawRoundRect(
                color = Color.White.copy(alpha = if (isScrubbing) 0.24f else 0.14f),
                topLeft = Offset(padX, cy - th / 2f),
                size = Size(usableW, th),
                cornerRadius = rad
            )

            val fillW = usableW * frac
            if (fillW > 0.5f) {
                drawRoundRect(
                    color = accent,
                    topLeft = Offset(padX, cy - th / 2f),
                    size = Size(fillW, th),
                    cornerRadius = rad
                )
            }

            val tr = thumbR.toPx()
            if (tr > 0.5f) {
                val tx = padX + fillW
                if (isScrubbing) {
                    drawCircle(accent.copy(alpha = 0.28f), tr * 1.75f, Offset(tx, cy))
                }
                drawCircle(accent, tr, Offset(tx, cy))
                drawCircle(Color.White, tr * 0.42f, Offset(tx, cy))
            }
        }

        Text(
            text = rightTimeText,
            color = Color.White.copy(alpha = 0.60f),
            fontSize = 10.5.sp,
            fontFamily = FontFamily.Monospace
        )
    }
}
