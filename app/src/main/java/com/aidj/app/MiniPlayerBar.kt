package com.aidj.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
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

    var dragOffsetY by remember { mutableFloatStateOf(0f) }
    val animDragY by animateFloatAsState(
        targetValue = dragOffsetY,
        animationSpec = spring(dampingRatio = 0.74f, stiffness = 520f),
        label = "miniDragY"
    )
    val liftFrac = (-animDragY / 44f).coerceIn(0f, 1f)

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

    val playingNow = if (isPc) conn.pcState.isPlaying else st.isPlaying
    val isMixingNow = if (isPc) conn.pcState.isMixing else st.isMixing
    val isDocked = th.miniPlayerStyle == MiniPlayerStyle.DOCKED
    val isPill = th.miniPlayerStyle == MiniPlayerStyle.PILL
    val cardShape = when (th.miniPlayerStyle) {
        MiniPlayerStyle.FLOATING -> RoundedCornerShape(16.dp)
        MiniPlayerStyle.PILL -> RoundedCornerShape(50)
        MiniPlayerStyle.DOCKED -> RectangleShape
    }
    val cardBg = Color(0xFF121622).copy(
        alpha = if (isDocked) 0.95f else if (th.bottomGradStrength > 0 && th.bottomGradForLists) 0.86f else 0.94f
    )
    val borderCol by animateColorAsState(
        targetValue = when {
            showInlineVolume || isMixingNow -> accent.copy(alpha = 0.48f)
            else -> Color.White.copy(alpha = 0.13f)
        },
        animationSpec = tween(220),
        label = "miniBorderCol"
    )

    val playBtnInteraction = remember { MutableInteractionSource() }
    val playBtnPressed by playBtnInteraction.collectIsPressedAsState()
    val playBtnScale by animateFloatAsState(
        targetValue = if (playBtnPressed) 0.88f else 1f,
        animationSpec = spring(dampingRatio = 0.62f, stiffness = 600f),
        label = "miniPlayScale"
    )

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = when (th.miniPlayerStyle) { MiniPlayerStyle.DOCKED -> 0.dp; MiniPlayerStyle.PILL -> 14.dp; MiniPlayerStyle.FLOATING -> 10.dp })
            .padding(top = if (isDocked) 0.dp else 4.dp, bottom = if (isDocked) 0.dp else 8.dp)
            .graphicsLayer {
                translationY = animDragY
                val sc = 1f + 0.018f * liftFrac
                scaleX = sc
                scaleY = sc
            }
            .pointerInput(Unit) {
                detectVerticalDragGestures(
                    onDragStart = { dragOffsetY = 0f },
                    onVerticalDrag = { _, dy ->
                        dragOffsetY = (dragOffsetY + dy * 0.58f).coerceIn(-46f, 10f)
                    },
                    onDragEnd = {
                        val open = dragOffsetY < -22f
                        dragOffsetY = 0f
                        if (open) {
                            Haptics.tick(ctx, view)
                            curExpand()
                        }
                    },
                    onDragCancel = { dragOffsetY = 0f }
                )
            }
    ) {
        val progressBar: @Composable () -> Unit = {
            MiniProgressLine(
                trackId = if (isPc) conn.pcState.trackId else (st.current?.id ?: 0L),
                durationMs = if (isPc) conn.pcState.durMs else st.durationMs,
                isPlaying = playingNow,
                externalPosMs = if (isPc) conn.pcState.posMs else null,
                externalSyncedAtMs = if (isPc) conn.pcState.syncedAtMs else 0L,
                accent = accent,
                modifier = if (isPill) Modifier.padding(horizontal = 24.dp) else Modifier
            )
        }
        val cardMod = if (isDocked) Modifier.fillMaxWidth().background(cardBg)
        else Modifier.fillMaxWidth().shadow(14.dp, cardShape, ambientColor = Color.Black, spotColor = Color.Black).clip(cardShape).background(cardBg).border(0.75.dp, borderCol, cardShape)

        Column(modifier = cardMod) {
            if (isDocked && th.miniProgressPos != MiniProgressPos.TOP) {
                Box(Modifier.fillMaxWidth().height(0.6.dp).background(borderCol))
            }
            if (th.miniProgressPos == MiniProgressPos.TOP) progressBar()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(if (isDocked) 56.dp else 58.dp)
                    .padding(end = if (isPill) 12.dp else 10.dp),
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
                                    .padding(start = 10.dp, end = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    Modifier.size(42.dp).clip(RoundedCornerShape(10.dp)).background(accent.copy(alpha = 0.16f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    val art = pc.art
                                    if (art != null) Image(art, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                                    else IconLaptop(accent, 19.dp)
                                }
                                Spacer(Modifier.width(11.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = pc.title.ifBlank { "Resona Desktop" },
                                        color = Color.White,
                                        fontSize = 13.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "PC · ${pc.artist.ifBlank { pc.deviceName }}",
                                        color = accent,
                                        fontSize = 11.5.sp,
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
                                            .padding(start = 10.dp, end = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        TrackThumb(tr, accent, 42.dp)
                                        Spacer(Modifier.width(11.dp))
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
                                                    fontSize = 13.5.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            Text(
                                                text = if (page == st.queueIndex && st.isMixing) "MIX · ${tr.artist}" else tr.artist,
                                                color = if (page == st.queueIndex && st.isMixing) accent else Color.White.copy(alpha = 0.64f),
                                                fontSize = 11.5.sp,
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

                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .graphicsLayer {
                            scaleX = playBtnScale
                            scaleY = playBtnScale
                        }
                        .clip(CircleShape)
                        .clickable(
                            interactionSource = playBtnInteraction,
                            indication = null
                        ) {
                            Haptics.tick(ctx, view)
                            onToggle()
                        },
                    contentAlignment = Alignment.Center
                ) {
                    MorphingPlayPauseIcon(
                        isPlaying = playingNow,
                        tint = Color.White,
                        size = 22.dp
                    )
                }
            }

            if (th.miniProgressPos == MiniProgressPos.BOTTOM) progressBar()
        }
    }
}

@Composable
private fun MiniProgressLine(
    trackId: Long,
    durationMs: Long,
    isPlaying: Boolean,
    externalPosMs: Long? = null,
    externalSyncedAtMs: Long = 0L,
    accent: Color,
    modifier: Modifier = Modifier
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

    Canvas(modifier.fillMaxWidth().height(2.5.dp)) {
        val frac = if (curDur > 0L) (smooth.longValue.toFloat() / curDur).coerceIn(0f, 1f) else 0f
        drawRect(Color.White.copy(alpha = 0.08f), Offset.Zero, size)
        if (frac > 0f) {
            drawRect(accent, Offset.Zero, Size(size.width * frac, size.height))
        }
    }
}
