package com.aidj.app

import android.content.Context
import android.media.AudioManager
import android.view.KeyEvent
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

@Immutable
data class VolumeHudState(
    val visible: Boolean = false,
    val isPcMode: Boolean = false,
    val step: Int = 0,
    val maxStep: Int = 15,
    val pcVolume: Float = 0.85f,
    val pcMuted: Boolean = false,
    val isMuted: Boolean = false,
    val interactionNonce: Long = 0L
)

object VolumeHudController {
    private const val AUTO_HIDE_MS = 2200L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _state = MutableStateFlow(VolumeHudState())
    val state = _state.asStateFlow()

    private var hideJob: Job? = null
    @Volatile private var isUserDragging = false
    @Volatile private var lastNonZeroStep = 5
    @Volatile private var lastNonZeroPcVol = 0.50f
    @Volatile private var lastPcSentMs = 0L
    @Volatile private var lastPcHapticBucket = -1

    fun handleHardwareKey(ctx: Context, keyCode: Int, action: Int, repeatCount: Int = 0): Boolean {
        if (!ThemeStore.config.value.customVolumeHud) return false
        if (keyCode != KeyEvent.KEYCODE_VOLUME_UP &&
            keyCode != KeyEvent.KEYCODE_VOLUME_DOWN &&
            keyCode != KeyEvent.KEYCODE_VOLUME_MUTE
        ) return false

        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        if (DjAudioFocusController.isCallActive(am)) return false

        if (action == KeyEvent.ACTION_UP) return true
        if (action != KeyEvent.ACTION_DOWN) return false

        if (PlaybackRouter.isPcRemote()) {
            val curSt = _state.value
            val pc = PhoneConnectManager.state.value.pcState
            val baseVol = if (curSt.visible && curSt.isPcMode) {
                if (curSt.pcMuted) 0f else curSt.pcVolume
            } else {
                if (pc.muted) 0f else pc.volume
            }
            if (baseVol > 0.01f) lastNonZeroPcVol = baseVol

            if (keyCode == KeyEvent.KEYCODE_VOLUME_MUTE) {
                if (repeatCount == 0) toggleMute(ctx)
                return true
            }
            val delta = if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) 0.05f else -0.05f
            val next = (((baseVol + delta) * 20f).roundToInt() / 20f).coerceIn(0f, 1f)
            val hitEdge = next <= 0.001f || next >= 0.999f
            val changed = abs(next - baseVol) > 0.004f
            if (changed || repeatCount == 0) {
                if (hitEdge) Haptics.snap(ctx) else Haptics.tick(ctx)
            }
            if (next > 0.01f) lastNonZeroPcVol = next
            PhoneConnectManager.sendPcCommand("volume", next.toDouble())
            _state.update {
                it.copy(
                    visible = true,
                    isPcMode = true,
                    pcVolume = next,
                    pcMuted = next <= 0.001f,
                    isMuted = next <= 0.001f,
                    interactionNonce = System.nanoTime()
                )
            }
            scheduleHide()
            return true
        }

        val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val beforeVol = am.getStreamVolume(AudioManager.STREAM_MUSIC).coerceIn(0, maxVol)
        if (beforeVol > 0) lastNonZeroStep = beforeVol

        if (keyCode == KeyEvent.KEYCODE_VOLUME_MUTE) {
            if (repeatCount == 0) toggleMute(ctx)
            return true
        }

        val dir = if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
        runCatching { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, 0) }
        val afterVol = am.getStreamVolume(AudioManager.STREAM_MUSIC).coerceIn(0, maxVol)
        if (afterVol > 0) lastNonZeroStep = afterVol

        val hitEdge = afterVol == 0 || afterVol == maxVol
        if (afterVol != beforeVol || repeatCount == 0) {
            if (hitEdge) Haptics.snap(ctx) else Haptics.tick(ctx)
        }
        AudioProfileManager.refreshDvcHeadroom()
        _state.update {
            it.copy(
                visible = true,
                isPcMode = false,
                step = afterVol,
                maxStep = maxVol,
                isMuted = afterVol == 0,
                interactionNonce = System.nanoTime()
            )
        }
        scheduleHide()
        return true
    }

    fun syncExternalVolume(ctx: Context) {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val curVol = am.getStreamVolume(AudioManager.STREAM_MUSIC).coerceIn(0, maxVol)
        if (curVol > 0) lastNonZeroStep = curVol
        val cur = _state.value
        if (cur.visible && !cur.isPcMode && !isUserDragging) {
            _state.update {
                it.copy(step = curVol, maxStep = maxVol, isMuted = curVol == 0)
            }
        }
    }

    fun setLocalVolumeFraction(ctx: Context, fraction: Float) {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val curVol = am.getStreamVolume(AudioManager.STREAM_MUSIC).coerceIn(0, maxVol)
        val target = (fraction.coerceIn(0f, 1f) * maxVol).roundToInt().coerceIn(0, maxVol)
        if (target != curVol) {
            runCatching { am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0) }
            if (target > 0) lastNonZeroStep = target
            if (target == 0 || target == maxVol) Haptics.snap(ctx) else Haptics.tick(ctx)
            AudioProfileManager.refreshDvcHeadroom()
        }
        _state.update {
            it.copy(
                visible = true,
                isPcMode = false,
                step = target,
                maxStep = maxVol,
                isMuted = target == 0,
                interactionNonce = System.nanoTime()
            )
        }
    }

    fun setPcVolumeFraction(ctx: Context, fraction: Float, commit: Boolean) {
        val clamped = fraction.coerceIn(0f, 1f)
        if (clamped > 0.01f) lastNonZeroPcVol = clamped
        val bucket = (clamped * 20f).roundToInt()
        if (bucket != lastPcHapticBucket) {
            lastPcHapticBucket = bucket
            if (bucket == 0 || bucket == 20) Haptics.snap(ctx) else Haptics.tick(ctx)
        }
        val now = System.currentTimeMillis()
        if (commit || now - lastPcSentMs >= 95L) {
            lastPcSentMs = now
            PhoneConnectManager.sendPcCommand("volume", clamped.toDouble())
        }
        _state.update {
            it.copy(
                visible = true,
                isPcMode = true,
                pcVolume = clamped,
                pcMuted = clamped <= 0.001f,
                isMuted = clamped <= 0.001f,
                interactionNonce = System.nanoTime()
            )
        }
    }

    fun toggleMute(ctx: Context) {
        if (PlaybackRouter.isPcRemote() || _state.value.isPcMode) {
            val cur = _state.value
            val curVol = if (cur.pcMuted) 0f else cur.pcVolume
            val next = if (curVol > 0.005f) {
                lastNonZeroPcVol = curVol
                0f
            } else {
                lastNonZeroPcVol.coerceIn(0.10f, 1f)
            }
            Haptics.snap(ctx)
            PhoneConnectManager.sendPcCommand("volume", next.toDouble())
            _state.update {
                it.copy(
                    visible = true,
                    isPcMode = true,
                    pcVolume = next,
                    pcMuted = next <= 0.001f,
                    isMuted = next <= 0.001f,
                    interactionNonce = System.nanoTime()
                )
            }
            scheduleHide()
            return
        }

        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val curVol = am.getStreamVolume(AudioManager.STREAM_MUSIC).coerceIn(0, maxVol)
        val nextVol = if (curVol > 0) {
            lastNonZeroStep = curVol
            0
        } else {
            lastNonZeroStep.coerceIn(1, maxVol)
        }
        runCatching { am.setStreamVolume(AudioManager.STREAM_MUSIC, nextVol, 0) }
        Haptics.snap(ctx)
        AudioProfileManager.refreshDvcHeadroom()
        _state.update {
            it.copy(
                visible = true,
                isPcMode = false,
                step = nextVol,
                maxStep = maxVol,
                isMuted = nextVol == 0,
                interactionNonce = System.nanoTime()
            )
        }
        scheduleHide()
    }

    fun setDragging(dragging: Boolean) {
        isUserDragging = dragging
        if (dragging) {
            hideJob?.cancel()
            lastPcHapticBucket = -1
        } else {
            scheduleHide()
        }
    }

    fun dismiss() {
        isUserDragging = false
        hideJob?.cancel()
        _state.update { it.copy(visible = false) }
    }

    private fun scheduleHide() {
        hideJob?.cancel()
        if (isUserDragging) return
        hideJob = scope.launch {
            delay(AUTO_HIDE_MS)
            if (!isUserDragging) {
                _state.update { it.copy(visible = false) }
            }
        }
    }
}

@Composable
private fun IconVolumeMuted(tint: Color, size: Dp = 16.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val h = this.size.height
        val sw = w * 0.10f
        val st = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val body = Path().apply {
            moveTo(w * 0.12f, h * 0.38f)
            lineTo(w * 0.30f, h * 0.38f)
            lineTo(w * 0.52f, h * 0.18f)
            lineTo(w * 0.52f, h * 0.82f)
            lineTo(w * 0.30f, h * 0.62f)
            lineTo(w * 0.12f, h * 0.62f)
            close()
        }
        drawPath(body, tint, style = st)
        drawLine(tint, Offset(w * 0.66f, h * 0.36f), Offset(w * 0.90f, h * 0.64f), sw, StrokeCap.Round)
        drawLine(tint, Offset(w * 0.90f, h * 0.36f), Offset(w * 0.66f, h * 0.64f), sw, StrokeCap.Round)
    }
}

private fun resolvePillDeviceLabel(
    isPc: Boolean,
    outState: AudioOutputUiState,
    conn: PhoneConnectUiState,
    en: Boolean
): String = when {
    isPc -> conn.pcState.deviceName.ifBlank { "Resona PC" }
    outState.activeKind == AudioDeviceKind.BLUETOOTH -> outState.activeDeviceName.ifBlank { "Bluetooth" }
    outState.activeKind == AudioDeviceKind.USB -> outState.activeDeviceName.ifBlank { "USB DAC" }
    outState.activeKind == AudioDeviceKind.WIRED -> outState.activeDeviceName.ifBlank { if (en) "Headphones" else "Наушники" }
    outState.activeKind == AudioDeviceKind.HDMI -> outState.activeDeviceName.ifBlank { "HDMI" }
    else -> if (en) "Speaker" else "Динамик"
}

/**
 * Single continuous pill on the Player screen:
 * Collapsed: [ (icon) SY-BT1632 ]
 * Expanded:  same pill smoothly stretches right to reveal slider, DVC badge & %
 */
@Composable
fun MorphingOutputVolumePill(
    hud: VolumeHudState,
    outState: AudioOutputUiState,
    conn: PhoneConnectUiState,
    jam: JamUiState,
    accent: Color,
    onOpenOutputSheet: () -> Unit,
    modifier: Modifier = Modifier
) {
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    val view = LocalView.current
    val eqCfg by EqStore.config.collectAsState()
    val dvcHeadroom by AudioProfileManager.dvcHeadroomDb.collectAsState()

    val expanded = hud.visible
    val isPcActive = !jam.isActive && conn.controlPcMode && conn.pcConnected
    val isPcVol = hud.isPcMode && isPcActive
    val isHighlighted = jam.isActive || isPcActive || outState.activeRoute != AudioOutputRoute.SPEAKER

    val baseLabel = resolvePillDeviceLabel(isPcActive, outState, conn, en)
    val collapsedLabel = if (jam.isActive) "$baseLabel · Jam (${jam.memberCount})" else baseLabel
    val expandedDeviceTitle = resolvePillDeviceLabel(isPcVol, outState, conn, en)

    val targetFrac = if (isPcVol) {
        if (hud.pcMuted) 0f else hud.pcVolume.coerceIn(0f, 1f)
    } else {
        (hud.step.toFloat() / hud.maxStep.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
    }
    var dragFrac by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(expanded) { if (!expanded) dragFrac = null }
    val animFrac by animateFloatAsState(
        targetValue = targetFrac,
        animationSpec = spring(dampingRatio = 0.86f, stiffness = 560f),
        label = "morphVolFrac"
    )
    val shownFrac = dragFrac ?: animFrac
    val isMutedNow = expanded && (shownFrac <= 0.005f || hud.isMuted)
    val showDvcBadge = !isPcVol && eqCfg.dvcEnabled && eqCfg.dvcFloatHeadroom && dvcHeadroom > 0.1f

    val progress by animateFloatAsState(
        targetValue = if (expanded) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.88f, stiffness = 440f),
        label = "pillMorphProg"
    )
    val pClamped = progress.coerceIn(0f, 1f)
    val showExpandedSlot = expanded || pClamped > 0.01f

    val mutedColor = Color(0xFFF87171)
    val baseFg = if (isHighlighted || expanded) accent else Color.White.copy(alpha = 0.88f)
    val activeTint by animateColorAsState(
        if (isMutedNow) mutedColor else baseFg,
        tween(160), label = "morphTint"
    )
    val pillBg by animateColorAsState(
        Color(0xFF0E121D).copy(alpha = if (expanded) 0.72f else 0.56f),
        tween(180), label = "morphBg"
    )
    val pillBorder by animateColorAsState(
        if (isMutedNow) mutedColor.copy(alpha = 0.55f)
        else if (isHighlighted || expanded) accent.copy(alpha = if (expanded) 0.52f else 0.42f)
        else Color.White.copy(alpha = 0.18f),
        tween(180), label = "morphBrd"
    )

    BoxWithConstraints(
        modifier = modifier.fillMaxWidth().height(42.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        val maxFullW = maxWidth
        Box(
            modifier = Modifier
                .height(42.dp)
                .shadow(
                    elevation = (3f + 9f * pClamped).dp,
                    shape = RoundedCornerShape(50),
                    ambientColor = Color.Black,
                    spotColor = Color.Black
                )
                .clip(RoundedCornerShape(50))
                .background(pillBg)
                .border(0.8.dp, pillBorder, RoundedCornerShape(50))
        ) {
            Layout(
                content = {
                    // Child 0: Fixed left 30.dp circular icon badge (never shifts!)
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(CircleShape)
                            .background(activeTint.copy(alpha = if (isMutedNow) 0.20f else 0.16f))
                            .clickable {
                                if (expanded) {
                                    VolumeHudController.toggleMute(ctx)
                                } else {
                                    Haptics.tick(ctx, view)
                                    onOpenOutputSheet()
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        when {
                            isMutedNow -> IconVolumeMuted(mutedColor, 16.dp)
                            !expanded && jam.isActive -> IconRadio(activeTint, 16.dp)
                            if (expanded) isPcVol else isPcActive -> IconLaptop(activeTint, 16.dp)
                            else -> DeviceKindIcon(outState.activeKind, activeTint, 16.dp)
                        }
                    }

                    // Child 1: Collapsed output label
                    Row(
                        modifier = Modifier
                            .fillMaxHeight()
                            .graphicsLayer { alpha = (1f - pClamped * 2.4f).coerceIn(0f, 1f) }
                            .then(
                                if (!expanded) Modifier.clickable {
                                    Haptics.tick(ctx, view)
                                    onOpenOutputSheet()
                                } else Modifier
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        Text(
                            text = collapsedLabel,
                            color = activeTint,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (!isPcActive && !jam.isActive && conn.pcConnected) {
                            Box(Modifier.size(6.dp).clip(CircleShape).background(Color(0xFF34D399)))
                        }
                    }

                    // Child 2: Expanded volume slider + device header + %
                    if (showExpandedSlot) {
                        VolumeHudSliderBody(
                            deviceTitle = expandedDeviceTitle,
                            isPc = isPcVol,
                            shownFrac = shownFrac,
                            isDragging = dragFrac != null,
                            barColor = activeTint,
                            showDvcBadge = showDvcBadge,
                            dvcHeadroom = dvcHeadroom,
                            interactive = expanded,
                            onDragFracChange = { dragFrac = it },
                            onOpenOutputSheet = onOpenOutputSheet,
                            modifier = Modifier
                                .fillMaxHeight()
                                .graphicsLayer { alpha = ((pClamped - 0.12f) / 0.55f).coerceIn(0f, 1f) }
                        )
                    }
                }
            ) { measurables, constraints ->
                val hPx = 42.dp.roundToPx()
                val startPad = 6.dp.roundToPx()
                val iconGap = 8.dp.roundToPx()
                val collapsedEndPad = 14.dp.roundToPx()
                val expandedEndPad = 12.dp.roundToPx()

                val fullW = minOf(maxFullW.roundToPx(), constraints.maxWidth).coerceAtLeast(hPx)
                val iconSz = 30.dp.roundToPx()
                val iconP = measurables[0].measure(Constraints.fixed(iconSz, iconSz))
                val contentX = startPad + iconP.width + iconGap

                val maxCollapsedContentW = (minOf(fullW, 250.dp.roundToPx()) - contentX - collapsedEndPad).coerceAtLeast(0)
                val collapsedP = measurables[1].measure(
                    Constraints(minWidth = 0, maxWidth = maxCollapsedContentW, minHeight = hPx, maxHeight = hPx)
                )
                val collapsedTotalW = (contentX + collapsedP.width + collapsedEndPad).coerceIn(hPx, fullW)

                val expandedContentW = (fullW - contentX - expandedEndPad).coerceAtLeast(0)
                val expandedP = measurables.getOrNull(2)?.measure(
                    Constraints.fixed(expandedContentW, hPx)
                )

                val curW = (collapsedTotalW + (fullW - collapsedTotalW) * pClamped)
                    .roundToInt()
                    .coerceIn(collapsedTotalW, fullW)

                layout(curW, hPx) {
                    iconP.placeRelative(startPad, (hPx - iconP.height) / 2)
                    if (pClamped < 0.99f) {
                        collapsedP.placeRelative(contentX, 0)
                    }
                    if (expandedP != null && pClamped > 0.01f) {
                        expandedP.placeRelative(contentX, 0)
                    }
                }
            }
        }
    }
}

/**
 * Crisp standalone HUD when there is no output pill on screen (phone speaker,
 * or non-player screens / landscape / lyrics / desk mode).
 */
@Composable
fun FloatingVolumeHudOverlay(
    visible: Boolean,
    placeAtBottom: Boolean,
    hud: VolumeHudState,
    outState: AudioOutputUiState,
    conn: PhoneConnectUiState,
    jam: JamUiState,
    accent: Color,
    onOpenOutputSheet: () -> Unit,
    modifier: Modifier = Modifier
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(130, easing = FastOutSlowInEasing)) +
            slideInVertically(tween(170, easing = FastOutSlowInEasing)) { if (placeAtBottom) it / 3 else -it / 3 } +
            scaleIn(tween(150, easing = FastOutSlowInEasing), initialScale = 0.94f),
        exit = fadeOut(tween(130)) +
            slideOutVertically(tween(150, easing = FastOutSlowInEasing)) { if (placeAtBottom) it / 3 else -it / 3 } +
            scaleOut(tween(130), targetScale = 0.95f),
        modifier = modifier
    ) {
        VolumeHudPill(
            hud = hud,
            outState = outState,
            conn = conn,
            jam = jam,
            accent = accent,
            glassOnPlayer = placeAtBottom,
            onOpenOutputSheet = onOpenOutputSheet,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
fun VolumeHudPill(
    hud: VolumeHudState,
    outState: AudioOutputUiState,
    conn: PhoneConnectUiState,
    jam: JamUiState,
    accent: Color,
    glassOnPlayer: Boolean = false,
    onOpenOutputSheet: () -> Unit,
    modifier: Modifier = Modifier
) {
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    val eqCfg by EqStore.config.collectAsState()
    val dvcHeadroom by AudioProfileManager.dvcHeadroomDb.collectAsState()

    val isPc = hud.isPcMode && !jam.isActive && conn.controlPcMode && conn.pcConnected
    val targetFrac = if (isPc) {
        if (hud.pcMuted) 0f else hud.pcVolume.coerceIn(0f, 1f)
    } else {
        (hud.step.toFloat() / hud.maxStep.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
    }

    var dragFrac by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(hud.visible) { if (!hud.visible) dragFrac = null }
    val animFrac by animateFloatAsState(
        targetValue = targetFrac,
        animationSpec = spring(dampingRatio = 0.86f, stiffness = 560f),
        label = "volFrac"
    )
    val shownFrac = dragFrac ?: animFrac
    val isMutedNow = shownFrac <= 0.005f || hud.isMuted
    val deviceTitle = resolvePillDeviceLabel(isPc, outState, conn, en)
    val showDvcBadge = !isPc && eqCfg.dvcEnabled && eqCfg.dvcFloatHeadroom && dvcHeadroom > 0.1f

    val mutedColor = Color(0xFFF87171)
    val barColor by animateColorAsState(if (isMutedNow) mutedColor else accent, tween(160), label = "volCol")
    val pillBg = if (glassOnPlayer) Color(0xFF0E121D).copy(alpha = 0.72f) else Color(0xFF121622).copy(alpha = 0.92f)

    Row(
        modifier = modifier
            .height(42.dp)
            .shadow(12.dp, RoundedCornerShape(50), ambientColor = Color.Black, spotColor = Color.Black)
            .clip(RoundedCornerShape(50))
            .background(pillBg)
            .border(0.8.dp, barColor.copy(alpha = 0.52f), RoundedCornerShape(50))
            .padding(start = 6.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .size(30.dp)
                .clip(CircleShape)
                .background(barColor.copy(alpha = if (isMutedNow) 0.20f else 0.16f))
                .clickable { VolumeHudController.toggleMute(ctx) },
            contentAlignment = Alignment.Center
        ) {
            when {
                isMutedNow -> IconVolumeMuted(mutedColor, 16.dp)
                isPc -> IconLaptop(accent, 16.dp)
                else -> DeviceKindIcon(outState.activeKind, accent, 16.dp)
            }
        }

        VolumeHudSliderBody(
            deviceTitle = deviceTitle,
            isPc = isPc,
            shownFrac = shownFrac,
            isDragging = dragFrac != null,
            barColor = barColor,
            showDvcBadge = showDvcBadge,
            dvcHeadroom = dvcHeadroom,
            interactive = true,
            onDragFracChange = { dragFrac = it },
            onOpenOutputSheet = onOpenOutputSheet,
            modifier = Modifier.weight(1f).fillMaxHeight()
        )
    }
}

@Composable
private fun VolumeHudSliderBody(
    deviceTitle: String,
    isPc: Boolean,
    shownFrac: Float,
    isDragging: Boolean,
    barColor: Color,
    showDvcBadge: Boolean,
    dvcHeadroom: Float,
    interactive: Boolean,
    onDragFracChange: (Float?) -> Unit,
    onOpenOutputSheet: () -> Unit,
    modifier: Modifier = Modifier
) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val curIsPc by rememberUpdatedState(isPc)
    val curInteractive by rememberUpdatedState(interactive)
    val curOnDrag by rememberUpdatedState(onDragFracChange)

    val trackH by animateDpAsState(if (isDragging) 6.dp else 4.2.dp, tween(120), label = "volTrH")
    val thumbR by animateDpAsState(if (isDragging) 7.dp else 5.2.dp, tween(120), label = "volThR")

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.Center
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(6.dp))
                    .then(
                        if (interactive) Modifier.clickable {
                            Haptics.tick(ctx, view)
                            VolumeHudController.dismiss()
                            onOpenOutputSheet()
                        } else Modifier
                    )
                    .padding(horizontal = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = deviceTitle,
                    color = Color.White.copy(alpha = 0.88f),
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                IconChevronDown(Color.White.copy(alpha = 0.45f), 11.dp)
                Spacer(Modifier.weight(1f))
                if (showDvcBadge) {
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(50))
                            .background(Color(0xFF34D399).copy(alpha = 0.16f))
                            .border(0.5.dp, Color(0xFF34D399).copy(alpha = 0.45f), RoundedCornerShape(50))
                            .padding(horizontal = 5.dp, vertical = 0.5.dp)
                    ) {
                        Text(
                            text = String.format(Locale.US, "DVC +%.1f dB", dvcHeadroom),
                            color = Color(0xFF34D399),
                            fontSize = 8.5.sp,
                            fontWeight = FontWeight.ExtraBold,
                            lineHeight = 11.sp,
                            maxLines = 1
                        )
                    }
                }
            }

            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(18.dp)
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            if (!curInteractive) return@awaitEachGesture
                            down.consume()
                            VolumeHudController.setDragging(true)
                            try {
                                val padX = 7.dp.toPx()
                                val usableW = (size.width - padX * 2f).coerceAtLeast(1f)
                                fun fracForX(x: Float): Float = ((x - padX) / usableW).coerceIn(0f, 1f)

                                var lastF = fracForX(down.position.x)
                                curOnDrag(lastF)
                                if (curIsPc) VolumeHudController.setPcVolumeFraction(ctx, lastF, commit = false)
                                else VolumeHudController.setLocalVolumeFraction(ctx, lastF)

                                while (true) {
                                    val ev = awaitPointerEvent()
                                    val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                                    if (!ch.pressed) {
                                        ch.consume()
                                        if (curIsPc) VolumeHudController.setPcVolumeFraction(ctx, lastF, commit = true)
                                        break
                                    }
                                    ch.consume()
                                    lastF = fracForX(ch.position.x)
                                    curOnDrag(lastF)
                                    if (curIsPc) VolumeHudController.setPcVolumeFraction(ctx, lastF, commit = false)
                                    else VolumeHudController.setLocalVolumeFraction(ctx, lastF)
                                }
                            } finally {
                                curOnDrag(null)
                                VolumeHudController.setDragging(false)
                            }
                        }
                    }
            ) {
                val padX = 7.dp.toPx()
                val usableW = (size.width - padX * 2f).coerceAtLeast(1f)
                val cy = size.height / 2f
                val th = trackH.toPx()
                val rad = CornerRadius(th / 2f, th / 2f)

                drawRoundRect(
                    color = Color.White.copy(alpha = if (isDragging) 0.24f else 0.16f),
                    topLeft = Offset(padX, cy - th / 2f),
                    size = Size(usableW, th),
                    cornerRadius = rad
                )

                val fillW = usableW * shownFrac.coerceIn(0f, 1f)
                if (fillW > 0.5f) {
                    drawRoundRect(
                        color = barColor,
                        topLeft = Offset(padX, cy - th / 2f),
                        size = Size(fillW, th),
                        cornerRadius = rad
                    )
                }

                val tr = thumbR.toPx()
                val tx = padX + fillW
                if (isDragging) {
                    drawCircle(barColor.copy(alpha = 0.26f), tr * 1.65f, Offset(tx, cy))
                }
                drawCircle(barColor, tr, Offset(tx, cy))
                drawCircle(Color.White, tr * 0.40f, Offset(tx, cy))
            }
        }

        Text(
            text = "${(shownFrac * 100f).roundToInt()}%",
            color = barColor,
            fontSize = 12.sp,
            fontWeight = FontWeight.ExtraBold,
            textAlign = TextAlign.End,
            maxLines = 1,
            modifier = Modifier.widthIn(min = 34.dp)
        )
    }
}
