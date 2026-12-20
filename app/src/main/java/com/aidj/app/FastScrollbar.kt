package com.aidj.app

import android.os.SystemClock
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

@Composable
internal fun BoxScope.LazyListFastScrollbar(
    state: LazyListState,
    itemCount: Int,
    accent: Color,
    modifier: Modifier = Modifier,
    minItemsToShow: Int = 16,
    labelForIndex: ((Int) -> String)? = null
) {
    val rc = LocalResonaColors.current
    val canScroll by remember(state, itemCount, minItemsToShow) {
        derivedStateOf {
            itemCount >= minItemsToShow && (state.canScrollForward || state.canScrollBackward)
        }
    }

    var isDragging by remember { mutableStateOf(false) }
    if (!canScroll && !isDragging) return

    val ctx = LocalContext.current
    val view = LocalView.current
    val density = LocalDensity.current

    var showBar by remember { mutableStateOf(true) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    var activeLabel by remember { mutableStateOf("") }
    var trackTopInRoot by remember { mutableFloatStateOf(0f) }
    var trackHeightPx by remember { mutableFloatStateOf(1f) }
    var railCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var lastHapticLabel by remember { mutableStateOf("") }
    var lastHapticAt by remember { mutableLongStateOf(0L) }

    val scrollTargets = remember(state) { Channel<Pair<Int, Int>>(Channel.CONFLATED) }
    LaunchedEffect(state) {
        for ((idx, off) in scrollTargets) {
            state.scrollToItem(idx, off)
        }
    }

    LaunchedEffect(state.isScrollInProgress, isDragging) {
        if (state.isScrollInProgress || isDragging) {
            showBar = true
        } else {
            delay(1350L)
            showBar = false
        }
    }

    val barAlpha by animateFloatAsState(
        targetValue = if (showBar || isDragging) 1f else 0f,
        animationSpec = tween(if (showBar || isDragging) 140 else 320),
        label = "fastScrollAlpha"
    )
    val railTrackAlpha by animateFloatAsState(
        targetValue = if (isDragging) 1f else 0f,
        animationSpec = tween(150),
        label = "fastScrollRail"
    )
    val bubbleProgress by animateFloatAsState(
        targetValue = if (isDragging && activeLabel.isNotEmpty()) 1f else 0f,
        animationSpec = if (isDragging) {
            spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMediumLow)
        } else {
            tween(150)
        },
        label = "fastScrollBubble"
    )
    val thumbWidth by animateDpAsState(
        targetValue = if (isDragging) 5.5.dp else 3.5.dp,
        animationSpec = spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMedium),
        label = "fastScrollWidth"
    )
    val thumbHeight by animateDpAsState(
        targetValue = if (isDragging) 54.dp else 44.dp,
        animationSpec = spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMedium),
        label = "fastScrollHeight"
    )

    val scrollFraction by remember(state) {
        derivedStateOf {
            val info = state.layoutInfo
            val total = info.totalItemsCount
            val vis = info.visibleItemsInfo
            if (total <= vis.size || vis.isEmpty()) 0f
            else {
                val firstSz = vis.first().size.coerceAtLeast(1)
                val partial = (state.firstVisibleItemScrollOffset.toFloat() / firstSz).coerceIn(0f, 1f)
                val denom = (total - vis.size).coerceAtLeast(1).toFloat()
                ((state.firstVisibleItemIndex + partial) / denom).coerceIn(0f, 1f)
            }
        }
    }

    val shownFraction = if (isDragging) dragFraction else scrollFraction
    val padVPx = with(density) { 6.dp.toPx() }
    val thumbBoxHeightDp = 64.dp
    val thumbBoxHeightPx = with(density) { thumbBoxHeightDp.toPx() }
    val maxTravelPx = (trackHeightPx - padVPx * 2f - thumbBoxHeightPx).coerceAtLeast(1f)
    val offsetYPx = (padVPx + shownFraction * maxTravelPx).roundToInt()

    val curState by rememberUpdatedState(state)
    val curItemCount by rememberUpdatedState(itemCount)
    val curTrackTop by rememberUpdatedState(trackTopInRoot)
    val curMaxTravel by rememberUpdatedState(maxTravelPx)
    val curPadV by rememberUpdatedState(padVPx)
    val curOffsetY by rememberUpdatedState(offsetYPx)
    val curLabelFn by rememberUpdatedState(labelForIndex)

    Box(
        modifier = Modifier
            .matchParentSize()
            .then(modifier)
            .onGloballyPositioned { coords ->
                if (coords.isAttached) {
                    trackTopInRoot = coords.positionInRoot().y
                    trackHeightPx = coords.size.height.toFloat().coerceAtLeast(1f)
                }
            }
    ) {
        if (bubbleProgress > 0.01f && activeLabel.isNotEmpty()) {
            val isShortGlyph = activeLabel.length <= 2
            val bubbleH = with(density) { (if (isShortGlyph) 46.dp else 38.dp).toPx() }
            val bubbleY = (offsetYPx + (thumbBoxHeightPx - bubbleH) / 2f)
                .roundToInt()
                .coerceIn(0, (trackHeightPx - bubbleH).roundToInt().coerceAtLeast(0))
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset { IntOffset(0, bubbleY) }
                    .padding(end = 28.dp)
                    .graphicsLayer {
                        alpha = bubbleProgress.coerceIn(0f, 1f)
                        val sc = 0.80f + 0.20f * bubbleProgress
                        scaleX = sc
                        scaleY = sc
                        transformOrigin = TransformOrigin(1f, 0.5f)
                    }
                    .defaultMinSize(
                        minWidth = if (isShortGlyph) 46.dp else 54.dp,
                        minHeight = if (isShortGlyph) 46.dp else 38.dp
                    )
                    .clip(RoundedCornerShape(if (isShortGlyph) 14.dp else 12.dp))
                    .background(if (rc.isLight) rc.miniBg.copy(alpha = 0.96f) else Color(0xD612151E))
                    .border(
                        0.8.dp,
                        if (rc.isLight) accent.copy(alpha = 0.34f) else rc.ink.copy(alpha = 0.16f),
                        RoundedCornerShape(if (isShortGlyph) 14.dp else 12.dp)
                    )
                    .padding(horizontal = if (isShortGlyph) 10.dp else 13.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = activeLabel,
                    color = rc.ink,
                    fontSize = if (isShortGlyph) 19.sp else 13.5.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
            }
        }

        if (barAlpha > 0.02f) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight()
                    .width(22.dp)
                    .onGloballyPositioned { railCoords = it }
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            down.consume()
                            val localY = down.position.y
                            val curThumbTop = curOffsetY.toFloat()
                            val curThumbBot = curThumbTop + thumbBoxHeightPx
                            val grabOffset = if (localY in (curThumbTop - 12f)..(curThumbBot + 12f)) {
                                (localY - curThumbTop).coerceIn(0f, thumbBoxHeightPx)
                            } else {
                                thumbBoxHeightPx * 0.5f
                            }

                            isDragging = true
                            showBar = true
                            Haptics.tick(ctx, view)

                            fun applyRootY(rootY: Float) {
                                val top = (rootY - grabOffset - (curTrackTop + curPadV)).coerceIn(0f, curMaxTravel)
                                val frac = (top / curMaxTravel).coerceIn(0f, 1f)
                                dragFraction = frac
                                val info = curState.layoutInfo
                                val total = info.totalItemsCount.takeIf { it > 0 } ?: curItemCount
                                val vis = info.visibleItemsInfo
                                val avgItemPx = if (vis.isNotEmpty()) {
                                    (vis.sumOf { it.size }.toFloat() / vis.size).coerceAtLeast(1f)
                                } else 1f
                                val maxScrollPx = (total * avgItemPx - info.viewportSize.height).coerceAtLeast(0f)
                                val targetPx = frac * maxScrollPx
                                val targetIdx = if (frac >= 0.996f) (total - 1).coerceAtLeast(0)
                                else (targetPx / avgItemPx).toInt().coerceIn(0, (total - 1).coerceAtLeast(0))
                                val targetOff = if (frac >= 0.996f) 0
                                else (targetPx - targetIdx * avgItemPx).roundToInt().coerceAtLeast(0)

                                val labelIdx = (frac * (total - 1).coerceAtLeast(0)).roundToInt().coerceIn(0, (total - 1).coerceAtLeast(0))
                                val lbl = curLabelFn?.invoke(labelIdx).orEmpty()
                                activeLabel = lbl
                                if (lbl.isNotEmpty() && lbl != lastHapticLabel) {
                                    val now = SystemClock.uptimeMillis()
                                    if (now - lastHapticAt >= 36L) {
                                        lastHapticLabel = lbl
                                        lastHapticAt = now
                                        Haptics.tick(ctx, view)
                                    }
                                }
                                scrollTargets.trySend(targetIdx to targetOff)
                            }

                            railCoords?.takeIf { it.isAttached }?.let { c ->
                                applyRootY(c.localToRoot(down.position).y)
                            }

                            try {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                    if (!change.pressed) break
                                    change.consume()
                                    val coords = railCoords?.takeIf { it.isAttached } ?: continue
                                    applyRootY(coords.localToRoot(change.position).y)
                                }
                            } finally {
                                isDragging = false
                                lastHapticLabel = ""
                            }
                        }
                    }
            ) {
                if (railTrackAlpha > 0.01f) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .padding(end = 2.dp, top = 12.dp, bottom = 12.dp)
                            .width(2.dp)
                            .fillMaxHeight()
                            .graphicsLayer { alpha = railTrackAlpha }
                            .clip(RoundedCornerShape(50))
                            .background(rc.ink.copy(alpha = 0.08f))
                    )
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .offset { IntOffset(0, offsetYPx) }
                        .width(22.dp)
                        .height(thumbBoxHeightDp),
                    contentAlignment = Alignment.CenterEnd
                ) {
                    Box(
                        modifier = Modifier
                            .padding(end = 1.dp)
                            .width(thumbWidth)
                            .height(thumbHeight)
                            .graphicsLayer { alpha = barAlpha }
                            .clip(RoundedCornerShape(50))
                            .background(
                                if (isDragging) accent
                                else rc.ink.copy(alpha = 0.34f)
                            )
                            .border(
                                0.5.dp,
                                if (isDragging) rc.ink.copy(alpha = 0.35f) else rc.ink.copy(alpha = 0.16f),
                                RoundedCornerShape(50)
                            )
                    )
                }
            }
        }
    }
}
