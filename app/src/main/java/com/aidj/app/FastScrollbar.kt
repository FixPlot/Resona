package com.aidj.app

import android.os.SystemClock
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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
    val scope = rememberCoroutineScope()

    var showBar by remember { mutableStateOf(true) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    var activeLabel by remember { mutableStateOf("") }
    var trackTopInRoot by remember { mutableFloatStateOf(0f) }
    var trackHeightPx by remember { mutableFloatStateOf(1f) }
    var thumbCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var scrollJob by remember { mutableStateOf<Job?>(null) }
    var lastHapticLabel by remember { mutableStateOf("") }
    var lastHapticAt by remember { mutableLongStateOf(0L) }

    LaunchedEffect(state.isScrollInProgress, isDragging) {
        if (state.isScrollInProgress || isDragging) {
            showBar = true
        } else {
            delay(1500L)
            showBar = false
        }
    }

    val barAlpha by animateFloatAsState(
        targetValue = if (showBar || isDragging) 1f else 0f,
        animationSpec = tween(if (showBar || isDragging) 120 else 280),
        label = "fastScrollAlpha"
    )
    val bubbleAlpha by animateFloatAsState(
        targetValue = if (isDragging && activeLabel.isNotEmpty()) 1f else 0f,
        animationSpec = tween(120),
        label = "fastScrollBubble"
    )
    val thumbWidth by animateDpAsState(
        targetValue = if (isDragging) 6.dp else 4.dp,
        animationSpec = tween(120),
        label = "fastScrollWidth"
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
    val padVPx = with(density) { 8.dp.toPx() }
    val thumbTouchHeightDp = 72.dp
    val thumbTouchHeightPx = with(density) { thumbTouchHeightDp.toPx() }
    val maxTravelPx = (trackHeightPx - padVPx * 2f - thumbTouchHeightPx).coerceAtLeast(1f)
    val offsetYPx = (padVPx + shownFraction * maxTravelPx).roundToInt()

    val curState by rememberUpdatedState(state)
    val curItemCount by rememberUpdatedState(itemCount)
    val curTrackTop by rememberUpdatedState(trackTopInRoot)
    val curMaxTravel by rememberUpdatedState(maxTravelPx)
    val curPadV by rememberUpdatedState(padVPx)
    val curLabelFn by rememberUpdatedState(labelForIndex)

    Box(
        modifier = modifier
            .matchParentSize()
            .onGloballyPositioned { coords ->
                if (coords.isAttached) {
                    trackTopInRoot = coords.positionInRoot().y
                    trackHeightPx = coords.size.height.toFloat().coerceAtLeast(1f)
                }
            }
    ) {
        if (bubbleAlpha > 0.01f && activeLabel.isNotEmpty()) {
            val bubbleH = with(density) { 36.dp.toPx() }
            val bubbleY = (offsetYPx + (thumbTouchHeightPx - bubbleH) / 2f)
                .roundToInt()
                .coerceIn(0, (trackHeightPx - bubbleH).roundToInt().coerceAtLeast(0))
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset { IntOffset(0, bubbleY) }
                    .padding(end = 36.dp)
                    .graphicsLayer { alpha = bubbleAlpha }
                    .defaultMinSize(minWidth = 38.dp, minHeight = 36.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xEB141824))
                    .border(1.dp, accent.copy(alpha = 0.7f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 11.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = activeLabel,
                    color = accent,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
            }
        }

        if (barAlpha > 0.02f) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset { IntOffset(0, offsetYPx) }
                    .width(28.dp)
                    .height(thumbTouchHeightDp)
                    .onGloballyPositioned { thumbCoords = it }
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            down.consume()
                            val grabY = down.position.y
                            isDragging = true
                            showBar = true
                            Haptics.tick(ctx, view)

                            fun applyRootY(rootY: Float) {
                                val top = (rootY - grabY - (curTrackTop + curPadV)).coerceIn(0f, curMaxTravel)
                                val frac = (top / curMaxTravel).coerceIn(0f, 1f)
                                dragFraction = frac
                                val total = curState.layoutInfo.totalItemsCount.takeIf { it > 0 } ?: curItemCount
                                val visCount = curState.layoutInfo.visibleItemsInfo.size
                                val maxScrollIdx = (total - visCount).coerceAtLeast(0)
                                val targetIdx = if (frac >= 0.995f) (total - 1).coerceAtLeast(0)
                                else (frac * maxScrollIdx).roundToInt().coerceIn(0, (total - 1).coerceAtLeast(0))
                                val labelIdx = (frac * (total - 1).coerceAtLeast(0)).roundToInt().coerceIn(0, (total - 1).coerceAtLeast(0))
                                val lbl = curLabelFn?.invoke(labelIdx).orEmpty()
                                activeLabel = lbl
                                if (lbl.isNotEmpty() && lbl != lastHapticLabel) {
                                    val now = SystemClock.uptimeMillis()
                                    if (now - lastHapticAt >= 40L) {
                                        lastHapticLabel = lbl
                                        lastHapticAt = now
                                        Haptics.tick(ctx, view)
                                    }
                                }
                                scrollJob?.cancel()
                                scrollJob = scope.launch {
                                    curState.scrollToItem(targetIdx, 0)
                                }
                            }

                            thumbCoords?.takeIf { it.isAttached }?.let { c ->
                                applyRootY(c.localToRoot(down.position).y)
                            }

                            try {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                    if (!change.pressed) break
                                    change.consume()
                                    val coords = thumbCoords?.takeIf { it.isAttached } ?: continue
                                    applyRootY(coords.localToRoot(change.position).y)
                                }
                            } finally {
                                isDragging = false
                                lastHapticLabel = ""
                            }
                        }
                    },
                contentAlignment = Alignment.CenterEnd
            ) {
                Box(
                    modifier = Modifier
                        .padding(end = 1.dp)
                        .width(thumbWidth)
                        .height(52.dp)
                        .graphicsLayer { alpha = barAlpha }
                        .clip(RoundedCornerShape(50))
                        .background(if (isDragging) accent else accent.copy(alpha = 0.80f))
                )
            }
        }
    }
}
