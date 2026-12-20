package com.aidj.app

import android.content.Context
import android.media.AudioManager
import android.view.KeyEvent
import android.view.View
import android.view.Window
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.core.view.ViewCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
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
    private const val AUTO_HIDE_MS = 1900L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _state = MutableStateFlow(VolumeHudState())
    val state = _state.asStateFlow()

    private val _dialogHostCount = MutableStateFlow(0)
    val dialogHostCount = _dialogHostCount.asStateFlow()

    private var hideJob: Job? = null
    @Volatile private var isUserDragging = false
    @Volatile private var lastNonZeroStep = 5
    @Volatile private var lastNonZeroPcVol = 0.50f
    @Volatile private var lastPcSentMs = 0L
    @Volatile private var lastPcHapticBucket = -1

    fun registerDialogHost() {
        _dialogHostCount.update { it + 1 }
    }

    fun unregisterDialogHost() {
        _dialogHostCount.update { (it - 1).coerceAtLeast(0) }
    }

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
        if (PlaybackRouter.isPcRemote()) {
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

private class VolumeKeyWindowCallback(
    ctx: Context,
    val delegate: Window.Callback
) : Window.Callback by delegate {
    private val appCtx: Context = ctx.applicationContext
    override fun dispatchKeyEvent(event: KeyEvent?): Boolean {
        if (event != null && VolumeHudController.handleHardwareKey(appCtx, event.keyCode, event.action, event.repeatCount)) {
            return true
        }
        return delegate.dispatchKeyEvent(event)
    }
}

private fun findDialogWindow(view: View): Window? {
    var cur = view.parent
    while (cur != null) {
        if (cur is DialogWindowProvider) return cur.window
        cur = cur.parent
    }
    return null
}

/**
 * Intercepts hardware Volume Up/Down/Mute inside ModalBottomSheet, AlertDialog, and DropdownMenu windows
 * so HyperOS/Android never pops up the system volume bar while overlays are open.
 */
@Composable
fun BindWindowVolumeKeys(
    accent: Color,
    showHudPopup: Boolean = true
) {
    val ctx = LocalContext.current
    val view = LocalView.current

    DisposableEffect(view) {
        val win = findDialogWindow(view)
        var wrapped: VolumeKeyWindowCallback? = null
        var unhandledListener: ViewCompat.OnUnhandledKeyEventListenerCompat? = null

        if (win != null) {
            val orig = win.callback
            if (orig != null && orig !is VolumeKeyWindowCallback) {
                val cb = VolumeKeyWindowCallback(ctx, orig)
                win.callback = cb
                wrapped = cb
            }
        }
        if (wrapped == null) {
            val appCtx = ctx.applicationContext
            val listener = ViewCompat.OnUnhandledKeyEventListenerCompat { _, event ->
                VolumeHudController.handleHardwareKey(appCtx, event.keyCode, event.action, event.repeatCount)
            }
            ViewCompat.addOnUnhandledKeyEventListener(view.rootView, listener)
            unhandledListener = listener
        }

        onDispose {
            if (win != null && wrapped != null && win.callback === wrapped) {
                win.callback = wrapped.delegate
            }
            if (unhandledListener != null) {
                ViewCompat.removeOnUnhandledKeyEventListener(view.rootView, unhandledListener)
            }
        }
    }

    if (showHudPopup) {
        DisposableEffect(Unit) {
            VolumeHudController.registerDialogHost()
            onDispose { VolumeHudController.unregisterDialogHost() }
        }

        val hudVisible by remember { VolumeHudController.state.map { it.visible }.distinctUntilChanged() }
            .collectAsState(initial = VolumeHudController.state.value.visible)

        var keepPopup by remember { mutableStateOf(hudVisible) }
        LaunchedEffect(hudVisible) {
            if (hudVisible) {
                keepPopup = true
            } else {
                delay(220L)
                keepPopup = false
            }
        }

        if (keepPopup) {
            val density = LocalDensity.current
            val navBottomDp = with(density) { WindowInsets.navigationBars.getBottom(this).toDp() }
            Popup(
                alignment = Alignment.BottomCenter,
                properties = PopupProperties(focusable = false, clippingEnabled = false)
            ) {
                WindowVolumeHudPopupContent(accent = accent, navBottomDp = navBottomDp)
            }
        }
    }
}

@Composable
private fun WindowVolumeHudPopupContent(accent: Color, navBottomDp: Dp) {
    val hud by VolumeHudController.state.collectAsState()
    val outState by AudioProfileManager.state.collectAsState()
    val conn by PhoneConnectManager.state.collectAsState()
    val jam by JamManager.state.collectAsState()
    FloatingVolumeHudOverlay(
        visible = hud.visible,
        placeAtBottom = true,
        hud = hud,
        outState = outState,
        conn = conn,
        jam = jam,
        accent = accent,
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 420.dp)
            .padding(bottom = navBottomDp + 14.dp, start = 18.dp, end = 18.dp)
    )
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
 * Single continuous morphing pill on the Player screen:
 * - Left circular icon stays anchored in place (Mute/Unmute when expanded; Output sheet when collapsed).
 * - Single device title glides smoothly from vertical center up to the top row (aligned with track).
 * - Full 48.dp height of the center zone is draggable for effortless thumb volume control.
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
    val rc = LocalResonaColors.current
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    val view = LocalView.current

    val expanded = hud.visible
    val isPcActive = !jam.isActive && conn.controlPcMode && conn.pcConnected
    val isPcVol = hud.isPcMode && isPcActive
    val isHighlighted = jam.isActive || isPcActive || outState.activeRoute != AudioOutputRoute.SPEAKER

    val baseLabel = resolvePillDeviceLabel(if (expanded) isPcVol else isPcActive, outState, conn, en)
    val jamTag = if (jam.isActive) " · Jam (${jam.memberCount})" else ""

    val targetFrac = if (isPcVol) {
        if (hud.pcMuted) 0f else hud.pcVolume.coerceIn(0f, 1f)
    } else {
        (hud.step.toFloat() / hud.maxStep.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
    }
    var dragFrac by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(expanded) { if (!expanded) dragFrac = null }
    val animFrac by animateFloatAsState(
        targetValue = targetFrac,
        animationSpec = spring(dampingRatio = 0.84f, stiffness = 320f),
        label = "morphVolFrac"
    )
    val shownFrac = dragFrac ?: animFrac
    val isMutedNow = expanded && (shownFrac <= 0.005f || hud.isMuted)

    val iconPop = remember { Animatable(1f) }
    LaunchedEffect(hud.interactionNonce) {
        if (hud.interactionNonce != 0L && hud.visible) {
            iconPop.snapTo(1.14f)
            iconPop.animateTo(1f, spring(dampingRatio = 0.58f, stiffness = 420f))
        }
    }

    val progress by animateFloatAsState(
        targetValue = if (expanded) 1f else 0f,
        animationSpec = if (expanded) {
            spring(dampingRatio = 0.84f, stiffness = 235f)
        } else {
            spring(dampingRatio = 0.94f, stiffness = 260f)
        },
        label = "pillMorphProg"
    )
    val p = progress.coerceIn(0f, 1f)
    val showExpandedSlot = expanded || p > 0.01f

    val sliderAlpha = ((p - 0.14f) / 0.46f).coerceIn(0f, 1f)
    val pctAlpha = ((p - 0.38f) / 0.46f).coerceIn(0f, 1f)
    val collapsedExtrasAlpha = (1f - p * 3.0f).coerceIn(0f, 1f)
    val titleScale = 1f - 0.10f * p

    val mutedColor = Color(0xFFF87171)
    val baseFg = if (isHighlighted || expanded) accent else rc.ink.copy(alpha = 0.88f)
    val activeTint by animateColorAsState(
        if (isMutedNow) mutedColor else baseFg,
        tween(180), label = "morphTint"
    )
    val titleColor by animateColorAsState(
        if (expanded) rc.ink.copy(alpha = 0.88f) else baseFg,
        tween(220), label = "morphTitleCol"
    )
    val pillBg by animateColorAsState(
        rc.dialogBg.copy(alpha = if (expanded) 0.78f else 0.56f),
        tween(220), label = "morphBg"
    )
    val pillBorder by animateColorAsState(
        if (isMutedNow) mutedColor.copy(alpha = 0.56f)
        else if (isHighlighted || expanded) accent.copy(alpha = if (expanded) 0.54f else 0.42f)
        else rc.ink.copy(alpha = 0.18f),
        tween(220), label = "morphBrd"
    )

    BoxWithConstraints(
        modifier = modifier.fillMaxWidth().height(48.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        val maxFullW = maxWidth
        Box(
            modifier = Modifier
                .shadow(
                    elevation = (3f + 9f * p).dp,
                    shape = RoundedCornerShape(50),
                    ambientColor = Color.Black,
                    spotColor = Color.Black
                )
                .clip(RoundedCornerShape(50))
                .background(pillBg)
                .border(0.8.dp, pillBorder, RoundedCornerShape(50))
                .then(
                    if (!expanded) Modifier.clickable {
                        Haptics.tick(ctx, view)
                        onOpenOutputSheet()
                    } else Modifier
                )
        ) {
            Layout(
                content = {
                    // Child 0: Rock-solid anchored circular icon badge
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .graphicsLayer {
                                val s = iconPop.value
                                scaleX = s; scaleY = s
                            }
                            .clip(CircleShape)
                            .background(activeTint.copy(alpha = if (isMutedNow) 0.22f else 0.16f))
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

                    // Child 1: Single device title (glides smoothly from center to top, flush with track)
                    Row(
                        modifier = Modifier.graphicsLayer {
                            scaleX = titleScale
                            scaleY = titleScale
                            transformOrigin = TransformOrigin(0f, 0.5f)
                        },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = if (p < 0.25f && jamTag.isNotEmpty()) baseLabel + jamTag else baseLabel,
                            color = titleColor,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (!isPcActive && !jam.isActive && conn.pcConnected && collapsedExtrasAlpha > 0.02f) {
                            Box(
                                Modifier
                                    .size(6.dp)
                                    .graphicsLayer { alpha = collapsedExtrasAlpha }
                                    .clip(CircleShape)
                                    .background(Color(0xFF34D399))
                            )
                        }
                    }

                    // Child 2: Right-pinned animated percentage
                    Text(
                        text = "${(shownFrac * 100f).roundToInt()}%",
                        color = activeTint,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.ExtraBold,
                        textAlign = TextAlign.End,
                        maxLines = 1,
                        modifier = Modifier
                            .width(36.dp)
                            .graphicsLayer {
                                alpha = pctAlpha
                                translationX = (1f - pctAlpha) * 6.dp.toPx()
                            }
                    )

                    // Child 3: Full-height slider touch zone & track
                    if (showExpandedSlot) {
                        VolumeSliderCanvas(
                            isPc = isPcVol,
                            shownFrac = shownFrac,
                            isDragging = dragFrac != null,
                            barColor = activeTint,
                            interactive = expanded,
                            trackCenterYFraction = 0.69f,
                            onDragFracChange = { dragFrac = it },
                            modifier = Modifier.graphicsLayer {
                                alpha = sliderAlpha
                                translationY = (1f - sliderAlpha) * 4.dp.toPx()
                            }
                        )
                    }
                }
            ) { measurables, constraints ->
                val collapsedH = 40.dp.roundToPx()
                val expandedH = 48.dp.roundToPx()
                val curH = (collapsedH + (expandedH - collapsedH) * p).roundToInt()

                val startPad = 6.dp.roundToPx()
                val iconGap = 8.dp.roundToPx()
                val collapsedEndPad = 14.dp.roundToPx()
                val expandedEndPad = 13.dp.roundToPx()
                val trackInsetPx = 7.dp.toPx()

                val fullW = minOf(maxFullW.roundToPx(), constraints.maxWidth).coerceAtLeast(expandedH)
                val iconSz = 30.dp.roundToPx()
                val iconP = measurables[0].measure(Constraints.fixed(iconSz, iconSz))
                val contentX = startPad + iconP.width + iconGap

                val maxTitleW = (minOf(fullW, 250.dp.roundToPx()) - contentX - collapsedEndPad).coerceAtLeast(48.dp.roundToPx())
                val titleP = measurables[1].measure(
                    Constraints(minWidth = 0, maxWidth = maxTitleW, minHeight = 0, maxHeight = expandedH)
                )
                val collapsedTotalW = (contentX + titleP.width + collapsedEndPad).coerceIn(collapsedH, fullW)
                val curW = (collapsedTotalW + (fullW - collapsedTotalW) * p)
                    .roundToInt()
                    .coerceIn(collapsedTotalW, fullW)

                val pctP = measurables[2].measure(
                    Constraints(minWidth = 0, maxWidth = 44.dp.roundToPx(), minHeight = 0, maxHeight = curH)
                )

                val sliderGapToPct = 6.dp.roundToPx()
                val sliderW = (curW - contentX - pctP.width - sliderGapToPct - expandedEndPad).coerceAtLeast(0)
                val sliderP = measurables.getOrNull(3)?.measure(
                    Constraints.fixed(sliderW, curH)
                )

                val titleX = (contentX + trackInsetPx * p).roundToInt()
                val titleYCollapsed = (curH - titleP.height) / 2f
                val titleYExpanded = 6.dp.toPx()
                val titleY = (titleYCollapsed + (titleYExpanded - titleYCollapsed) * p).roundToInt()

                layout(curW, curH) {
                    iconP.placeRelative(startPad, (curH - iconP.height) / 2)
                    titleP.placeRelative(titleX, titleY)
                    if (pctAlpha > 0.01f) {
                        pctP.placeRelative(curW - expandedEndPad - pctP.width, (curH - pctP.height) / 2)
                    }
                    if (sliderP != null && sliderAlpha > 0.01f && sliderW > 20) {
                        sliderP.placeRelative(contentX, 0)
                    }
                }
            }
        }
    }
}

/**
 * Crisp standalone HUD when there is no output pill on screen (phone speaker,
 * non-player screens, bottom sheets, lyrics, landscape, desk mode).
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
    modifier: Modifier = Modifier
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(150, easing = FastOutSlowInEasing)) +
            slideInVertically(tween(200, easing = FastOutSlowInEasing)) { if (placeAtBottom) it / 2 else -it / 2 } +
            scaleIn(spring(dampingRatio = 0.84f, stiffness = 420f), initialScale = 0.94f),
        exit = fadeOut(tween(140)) +
            slideOutVertically(tween(170, easing = FastOutSlowInEasing)) { if (placeAtBottom) it / 2 else -it / 2 } +
            scaleOut(tween(140), targetScale = 0.95f),
        modifier = modifier
    ) {
        VolumeHudPill(
            hud = hud,
            outState = outState,
            conn = conn,
            jam = jam,
            accent = accent,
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
    modifier: Modifier = Modifier
) {
    val rc = LocalResonaColors.current
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current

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
        animationSpec = spring(dampingRatio = 0.84f, stiffness = 320f),
        label = "volFrac"
    )
    val shownFrac = dragFrac ?: animFrac
    val isMutedNow = shownFrac <= 0.005f || hud.isMuted
    val deviceTitle = resolvePillDeviceLabel(isPc, outState, conn, en)

    val iconPop = remember { Animatable(1f) }
    LaunchedEffect(hud.interactionNonce) {
        if (hud.interactionNonce != 0L && hud.visible) {
            iconPop.snapTo(1.14f)
            iconPop.animateTo(1f, spring(dampingRatio = 0.58f, stiffness = 420f))
        }
    }

    val mutedColor = Color(0xFFF87171)
    val barColor by animateColorAsState(if (isMutedNow) mutedColor else accent, tween(180), label = "volCol")

    Row(
        modifier = modifier
            .height(48.dp)
            .shadow(14.dp, RoundedCornerShape(50), ambientColor = Color.Black, spotColor = Color.Black)
            .clip(RoundedCornerShape(50))
            .background(rc.dialogBg.copy(alpha = 0.92f))
            .border(0.85.dp, barColor.copy(alpha = 0.54f), RoundedCornerShape(50))
            .padding(start = 6.dp, end = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .size(30.dp)
                .graphicsLayer {
                    val s = iconPop.value
                    scaleX = s; scaleY = s
                }
                .clip(CircleShape)
                .background(barColor.copy(alpha = if (isMutedNow) 0.22f else 0.16f))
                .clickable { VolumeHudController.toggleMute(ctx) },
            contentAlignment = Alignment.Center
        ) {
            when {
                isMutedNow -> IconVolumeMuted(mutedColor, 16.dp)
                isPc -> IconLaptop(accent, 16.dp)
                else -> DeviceKindIcon(outState.activeKind, accent, 16.dp)
            }
        }

        // Full 48.dp height interactive slider with flush title overlay
        Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
            Text(
                text = deviceTitle,
                color = rc.ink.copy(alpha = 0.88f),
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(start = 7.dp, top = 6.dp, end = 4.dp)
            )
            VolumeSliderCanvas(
                isPc = isPc,
                shownFrac = shownFrac,
                isDragging = dragFrac != null,
                barColor = barColor,
                interactive = true,
                trackCenterYFraction = 0.69f,
                onDragFracChange = { dragFrac = it },
                modifier = Modifier.fillMaxSize()
            )
        }

        Text(
            text = "${(shownFrac * 100f).roundToInt()}%",
            color = barColor,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.ExtraBold,
            textAlign = TextAlign.End,
            maxLines = 1,
            modifier = Modifier.width(36.dp)
        )
    }
}

@Composable
private fun VolumeSliderCanvas(
    isPc: Boolean,
    shownFrac: Float,
    isDragging: Boolean,
    barColor: Color,
    interactive: Boolean,
    trackCenterYFraction: Float = 0.5f,
    onDragFracChange: (Float?) -> Unit,
    modifier: Modifier = Modifier
) {
    val rc = LocalResonaColors.current
    val ctx = LocalContext.current
    val curIsPc by rememberUpdatedState(isPc)
    val curInteractive by rememberUpdatedState(interactive)
    val curOnDrag by rememberUpdatedState(onDragFracChange)

    val trackH by animateDpAsState(if (isDragging) 6.dp else 4.2.dp, spring(0.85f, 420f), label = "volTrH")
    val thumbR by animateDpAsState(if (isDragging) 7.dp else 5.2.dp, spring(0.82f, 420f), label = "volThR")

    Canvas(
        modifier = modifier.pointerInput(Unit) {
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
        val cy = size.height * trackCenterYFraction
        val th = trackH.toPx()
        val rad = CornerRadius(th / 2f, th / 2f)

        drawRoundRect(
            color = rc.ink.copy(alpha = if (isDragging) 0.22f else 0.14f),
            topLeft = Offset(padX, cy - th / 2f),
            size = Size(usableW, th),
            cornerRadius = rad
        )

        val fillW = usableW * shownFrac.coerceIn(0f, 1f)
        if (fillW > 0.5f) {
            drawRoundRect(
                brush = Brush.horizontalGradient(
                    colors = listOf(barColor.copy(alpha = 0.72f), barColor),
                    startX = padX,
                    endX = padX + fillW
                ),
                topLeft = Offset(padX, cy - th / 2f),
                size = Size(fillW, th),
                cornerRadius = rad
            )
        }

        val tr = thumbR.toPx()
        val tx = padX + fillW
        drawCircle(
            color = barColor.copy(alpha = if (isDragging) 0.30f else 0.16f),
            radius = tr * (if (isDragging) 1.72f else 1.42f),
            center = Offset(tx, cy)
        )
        drawCircle(barColor, tr, Offset(tx, cy))
        drawCircle(rc.ink, tr * 0.40f, Offset(tx, cy))
    }
}

@Composable
fun MiniPlayerInlineVolumeBar(
    hud: VolumeHudState,
    outState: AudioOutputUiState,
    conn: PhoneConnectUiState,
    jam: JamUiState,
    accent: Color,
    modifier: Modifier = Modifier
) {
    val rc = LocalResonaColors.current
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current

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
        animationSpec = spring(dampingRatio = 0.84f, stiffness = 320f),
        label = "miniVolFrac"
    )
    val shownFrac = dragFrac ?: animFrac
    val isMutedNow = shownFrac <= 0.005f || hud.isMuted
    val deviceTitle = resolvePillDeviceLabel(isPc, outState, conn, en)

    val iconPop = remember { Animatable(1f) }
    LaunchedEffect(hud.interactionNonce) {
        if (hud.interactionNonce != 0L && hud.visible) {
            iconPop.snapTo(1.14f)
            iconPop.animateTo(1f, spring(dampingRatio = 0.58f, stiffness = 420f))
        }
    }

    val mutedColor = Color(0xFFF87171)
    val barColor by animateColorAsState(
        if (isMutedNow) mutedColor else accent,
        tween(180),
        label = "miniVolCol"
    )

    Row(
        modifier = modifier.padding(start = 12.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .graphicsLayer {
                    val s = iconPop.value
                    scaleX = s; scaleY = s
                }
                .clip(CircleShape)
                .background(barColor.copy(alpha = if (isMutedNow) 0.22f else 0.16f))
                .clickable { VolumeHudController.toggleMute(ctx) },
            contentAlignment = Alignment.Center
        ) {
            when {
                isMutedNow -> IconVolumeMuted(mutedColor, 17.dp)
                isPc -> IconLaptop(accent, 17.dp)
                else -> DeviceKindIcon(outState.activeKind, accent, 17.dp)
            }
        }

        Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
            Text(
                text = deviceTitle,
                color = rc.ink.copy(alpha = 0.86f),
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(start = 7.dp, top = 11.dp, end = 4.dp)
            )
            VolumeSliderCanvas(
                isPc = isPc,
                shownFrac = shownFrac,
                isDragging = dragFrac != null,
                barColor = barColor,
                interactive = true,
                trackCenterYFraction = 0.67f,
                onDragFracChange = { dragFrac = it },
                modifier = Modifier.fillMaxSize()
            )
        }

        Text(
            text = "${(shownFrac * 100f).roundToInt()}%",
            color = barColor,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.ExtraBold,
            textAlign = TextAlign.End,
            maxLines = 1,
            modifier = Modifier.width(36.dp)
        )
    }
}
