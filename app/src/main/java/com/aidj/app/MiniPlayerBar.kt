package com.aidj.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.abs
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.ui.graphics.graphicsLayer

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MiniPlayerBar(
    st: DjUiState,
    conn: PhoneConnectUiState = PhoneConnectManager.state.value,
    jam: JamUiState = JamManager.state.value,
    outState: AudioOutputUiState = AudioProfileManager.state.value,
    volumeHud: VolumeHudState = VolumeHudController.state.value,
    showInlineVolume: Boolean = false,
    accent: Color,
    onToggle: () -> Unit,
    onExpand: () -> Unit
) {
    val aiUi by AiDjController.uiState.collectAsState()
    val th by ThemeStore.config.collectAsState()
    val ctx = LocalContext.current
    val view = LocalView.current
    val isPc = !jam.isActive && conn.controlPcMode && conn.pcConnected
    val pageCount = st.queue.size.coerceAtLeast(1)
    val pagerState = rememberPagerState(
        initialPage = st.queueIndex.coerceIn(0, pageCount - 1),
        pageCount = { pageCount }
    )
    var syncing by remember { mutableStateOf(false) }
    var userSwiped by remember { mutableStateOf(false) }
    val hasQueue = st.queue.isNotEmpty()
    val curExpand by rememberUpdatedState(onExpand)

    LaunchedEffect(pagerState.interactionSource) {
        pagerState.interactionSource.interactions.collect { inter ->
            if (inter is androidx.compose.foundation.interaction.DragInteraction.Start) {
                userSwiped = true
            }
        }
    }

    LaunchedEffect(st.queueIndex, hasQueue, isPc) {
        if (!isPc && hasQueue && st.queueIndex in st.queue.indices &&
            (pagerState.currentPage != st.queueIndex || abs(pagerState.currentPageOffsetFraction) > 0.001f)
        ) {
            syncing = true
            userSwiped = false
            try {
                if (abs(pagerState.currentPage - st.queueIndex) > 2) pagerState.scrollToPage(st.queueIndex)
                else pagerState.animateScrollToPage(st.queueIndex)
            } finally {
                syncing = false
            }
        }
    }

    LaunchedEffect(pagerState, isPc) {
        snapshotFlow { pagerState.isScrollInProgress to pagerState.settledPage }.collect { (scrolling, page) ->
            if (!isPc && !scrolling && userSwiped) {
                userSwiped = false
                if (!syncing) {
                    val cur = DjEngine.state.value
                    if (cur.queue.isNotEmpty() && page in cur.queue.indices && page != cur.queueIndex) {
                        Haptics.snap(ctx, view)
                        PlaybackRouter.jumpQueue(page)
                    }
                }
            }
        }
    }

    val trackAlpha by animateFloatAsState(
        targetValue = if (showInlineVolume) 0f else 1f,
        animationSpec = tween(150, easing = FastOutSlowInEasing),
        label = "miniTrackAlpha"
    )
    val trackShiftY by animateFloatAsState(
        targetValue = if (showInlineVolume) -10f else 0f,
        animationSpec = tween(170, easing = FastOutSlowInEasing),
        label = "miniTrackShift"
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xFF0E111A).copy(alpha = if (th.bottomGradStrength > 0 && th.bottomGradForLists) 0.56f else 0.94f))
            .pointerInput(Unit) {
                var dy = 0f
                detectVerticalDragGestures(
                    onDragStart = { dy = 0f },
                    onVerticalDrag = { _, a -> dy += a },
                    onDragEnd = { if (dy < -55f) curExpand() }
                )
            }
    ) {
        Box(Modifier.fillMaxWidth().height(0.6.dp).background(if (showInlineVolume) accent.copy(alpha = 0.42f) else Color.White.copy(alpha = 0.10f)))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(62.dp)
                .padding(end = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            alpha = trackAlpha
                            translationY = trackShiftY
                        }
                ) {
        if (isPc) {
                        val pc = conn.pcState
                        Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .clickable(enabled = !showInlineVolume) { onExpand() }
                                .padding(start = 12.dp, end = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                Modifier.size(44.dp).clip(RoundedCornerShape(10.dp)).background(accent.copy(alpha = 0.16f)),
                                contentAlignment = Alignment.Center
                            ) {
                                val art = pc.art
                                if (art != null) Image(art, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                                else IconLaptop(accent, 20.dp)
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = pc.title.ifBlank { "Resona Desktop" },
                                    color = Color.White,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "PC · ${pc.artist.ifBlank { pc.deviceName }}",
                                    color = accent,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    } else {
                        HorizontalPager(
                            state = pagerState,
                            userScrollEnabled = !showInlineVolume,
                            beyondViewportPageCount = 1,
                            modifier = Modifier.fillMaxSize()
                        ) { page ->
                            val tr = st.queue.getOrNull(page) ?: st.current
                            if (tr != null) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .clickable(enabled = !showInlineVolume) { onExpand() }
                                        .padding(start = 12.dp, end = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    TrackThumb(tr, accent, 44.dp)
                                    Spacer(Modifier.width(12.dp))
                                    Column(Modifier.weight(1f)) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            if (page == st.queueIndex && aiUi.isSpeaking) {
                                                Box(Modifier.size(7.dp).clip(CircleShape).background(Color(0xFFEF4444)))
                                            }
                                            Text(
                                                text = tr.title,
                                                color = Color.White,
                                                fontSize = 14.sp,
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        Text(
                                            text = if (page == st.queueIndex && st.isMixing) "MIX · ${tr.artist}" else tr.artist,
                                            color = if (page == st.queueIndex && st.isMixing) accent else Color.White.copy(alpha = 0.64f),
                                            fontSize = 12.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                androidx.compose.animation.AnimatedVisibility(
                    visible = showInlineVolume,
                    enter = fadeIn(tween(160, easing = FastOutSlowInEasing)) +
                        slideInVertically(tween(190, easing = FastOutSlowInEasing)) { it / 3 },
                    exit = fadeOut(tween(130)) +
                        slideOutVertically(tween(160, easing = FastOutSlowInEasing)) { it / 3 },
                    modifier = Modifier.fillMaxSize()
                ) {
                    MiniPlayerInlineVolumeBar(
                        hud = volumeHud,
                        outState = outState,
                        conn = conn,
                        jam = jam,
                        accent = accent,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }

            val playingNow = if (isPc) conn.pcState.isPlaying else st.isPlaying
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .clickable { onToggle() },
                contentAlignment = Alignment.Center
            ) {
                if (playingNow) IconPause(Color.White, 22.dp) else IconPlay(Color.White, 22.dp)
            }
        }

        MiniProgressLine(
            trackId = if (isPc) conn.pcState.trackId else (st.current?.id ?: 0L),
            durationMs = if (isPc) conn.pcState.durMs else st.durationMs,
            isPlaying = if (isPc) conn.pcState.isPlaying else st.isPlaying,
            externalPosMs = if (isPc) conn.pcState.posMs else null,
            externalSyncedAtMs = if (isPc) conn.pcState.syncedAtMs else 0L,
            accent = accent
        )
    }
}

@Composable
private fun MiniProgressLine(
    trackId: Long,
    durationMs: Long,
    isPlaying: Boolean,
    externalPosMs: Long? = null,
    externalSyncedAtMs: Long = 0L,
    accent: Color
) {
    val initPos = externalPosMs ?: DjEngine.currentPositionMs()
    val smooth = remember { mutableLongStateOf(initPos) }
    val anchor = remember { longArrayOf(initPos, System.nanoTime()) }
    val lastExtTrack = remember { longArrayOf(Long.MIN_VALUE) }
    val playingState = rememberUpdatedState(isPlaying)
    val curDur by rememberUpdatedState(durationMs)
    val isExternalMode = externalPosMs != null
    val curExternal by rememberUpdatedState(isExternalMode)

    LaunchedEffect(trackId, isExternalMode) {
        if (!isExternalMode) {
            lastExtTrack[0] = Long.MIN_VALUE
            val cur = DjEngine.currentPositionMs()
            smooth.longValue = cur
            anchor[0] = cur
            anchor[1] = System.nanoTime()
        }
    }

    LaunchedEffect(trackId, externalPosMs, externalSyncedAtMs, isPlaying, durationMs) {
        if (externalPosMs != null) {
            val elapsed = if (isPlaying && externalSyncedAtMs > 0L) {
                (System.currentTimeMillis() - externalSyncedAtMs).coerceIn(0L, 4000L)
            } else 0L
            val est = if (durationMs > 0L) (externalPosMs + elapsed).coerceIn(0L, durationMs) else (externalPosMs + elapsed)
            val diff = est - smooth.longValue
            val trackChanged = lastExtTrack[0] != trackId
            lastExtTrack[0] = trackId
            if (!isPlaying || trackChanged || abs(diff) > 350L) {
                smooth.longValue = est
                anchor[0] = est
                anchor[1] = System.nanoTime()
            } else if (abs(diff) > 25L) {
                anchor[0] = smooth.longValue + (diff * 0.35f).toLong()
                anchor[1] = System.nanoTime()
            }
        }
    }

    LaunchedEffect(Unit) {
        DjEngine.playbackPosMs.collect { enginePos ->
            if (curExternal) return@collect
            val diff = enginePos - smooth.longValue
            if (!playingState.value || abs(diff) > 260L) {
                smooth.longValue = enginePos
                anchor[0] = enginePos
                anchor[1] = System.nanoTime()
            } else if (abs(diff) > 20L) {
                anchor[0] = smooth.longValue + (diff * 0.35f).toLong()
                anchor[1] = System.nanoTime()
            }
        }
    }

    val isForeground = LocalAppForeground.current
    LaunchedEffect(isPlaying, trackId, durationMs, isForeground, isExternalMode) {
        if (!isPlaying || !isForeground) return@LaunchedEffect
        anchor[0] = smooth.longValue
        anchor[1] = System.nanoTime()
        while (isActive) {
            delay(120L)
            val elapsed = ((System.nanoTime() - anchor[1]) / 1_000_000L).coerceAtLeast(0L)
            val next = anchor[0] + elapsed
            smooth.longValue = if (durationMs > 0L) next.coerceAtMost(durationMs) else next
        }
    }

    Canvas(Modifier.fillMaxWidth().height(2.dp)) {
        val frac = if (curDur > 0L) (smooth.longValue.toFloat() / curDur).coerceIn(0f, 1f) else 0f
        drawRect(Color.White.copy(alpha = 0.08f), Offset.Zero, size)
        if (frac > 0f) {
            drawRect(accent, Offset.Zero, Size(size.width * frac, size.height))
        }
    }
}
