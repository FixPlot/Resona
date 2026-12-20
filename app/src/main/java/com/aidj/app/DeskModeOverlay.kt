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

internal enum class DeskPanelMode(val ru: String, val en: String) {
    CLOCK("Часы", "Clock"),
    LYRICS("Текст", "Lyrics"),
    VISUAL("Спектр", "Spectrum")
}

@Composable
internal fun DeskModeOverlay(
    st: DjUiState,
    unified: UnifiedPlayerState? = null,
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

    val isPcRemote = unified?.isPcRemote == true
    val effTrack = if (isPcRemote) unified?.matchedLocalTrack else track
    val effTrackId = unified?.trackId ?: track?.id ?: 0L
    val effTitle = unified?.title ?: track?.title ?: "Resona"
    val effArtist = unified?.artist ?: track?.artist ?: st.status
    val effBpm = unified?.bpm ?: track?.bpm ?: 0f
    val effKey = unified?.key ?: track?.key.orEmpty()
    val effPlaying = unified?.isPlaying ?: st.isPlaying
    val effMixing = unified?.isMixing ?: st.isMixing
    val effMixStyle = unified?.mixStyleLabel ?: st.activeMixStyleLabel
    val effDurMs = (unified?.durMs ?: st.durationMs).coerceAtLeast(0L)
    val curUnified by rememberUpdatedState(unified)

    // Smooth playback position for progress bar & live lyrics
    val playPosMs = remember { mutableLongStateOf(if (isPcRemote) (unified?.posMs ?: 0L) else DjEngine.currentPositionMs()) }
    LaunchedEffect(effTrackId, effPlaying, isPcRemote, isForeground) {
        if (!isForeground) return@LaunchedEffect
        while (isActive) {
            val u = curUnified
            if (u != null && u.isPcRemote) {
                val el = if (u.isPlaying && u.syncedAtMs > 0L) (System.currentTimeMillis() - u.syncedAtMs).coerceIn(0L, 6000L) else 0L
                val raw = u.posMs + el
                playPosMs.longValue = if (u.durMs > 0L) raw.coerceIn(0L, u.durMs) else raw.coerceAtLeast(0L)
            } else {
                playPosMs.longValue = DjEngine.currentPositionMs()
            }
            delay(if (effPlaying) 60L else 300L)
        }
    }

    // Live 48-bar spectrum state
    val displayBars = remember { FloatArray(AudioSpectrumBus.BARS) }
    val peakBars = remember { FloatArray(AudioSpectrumBus.BARS) }
    val targetBars = remember { FloatArray(AudioSpectrumBus.BARS) }
    val specFrame = remember { mutableIntStateOf(0) }
    val playingState by rememberUpdatedState(effPlaying)

    LaunchedEffect(effPlaying, needSpectrum) {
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

    val tid = effTrackId
    val matchedVisuals = remember(tid, isPcRemote, visuals) {
        when {
            isPcRemote -> visuals
            tid != 0L && visuals.trackId == tid -> visuals
            tid != 0L -> ArtworkLoader.getCached(tid) ?: TrackVisuals(trackId = tid)
            else -> TrackVisuals()
        }
    }
    val visKeyId = matchedVisuals.trackId
    val srcBg = matchedVisuals.bgBitmap
    val blurBg by produceState(
        initialValue = if (visKeyId != 0L) (ArtworkLoader.getCachedFluidBg(visKeyId) ?: matchedVisuals.defaultBlurBg) else null,
        keys = arrayOf(visKeyId, srcBg)
    ) {
        if (visKeyId == 0L || srcBg == null) {
            value = null
            return@produceState
        }
        value = ArtworkLoader.getCachedFluidBg(visKeyId) ?: withContext(Dispatchers.Default) {
            ArtworkLoader.getFluidLyricsBg(visKeyId, srcBg)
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
                            colorFilter = if (theme.colorMode == ThemeColorMode.MONOCHROME) ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) }) else null,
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
                val deskScaleState = animateFloatAsState(
                    targetValue = if (effPlaying) 1.0f else 0.955f,
                    animationSpec = spring(
                        dampingRatio = if (effPlaying) 0.60f else 0.80f,
                        stiffness = if (effPlaying) 340f else 380f
                    ),
                    label = "deskCoverScale"
                )
                val deskShadowState = animateDpAsState(
                    targetValue = if (effPlaying) 18.dp else 10.dp,
                    animationSpec = spring(dampingRatio = 0.78f, stiffness = 360f),
                    label = "deskCoverShadow"
                )
                Box(
                    modifier = Modifier
                        .size(coverSide)
                        .graphicsLayer {
                            val sc = deskScaleState.value
                            scaleX = sc; scaleY = sc
                            shadowElevation = deskShadowState.value.toPx()
                            this.shape = shape
                            clip = true
                            ambientShadowColor = Color.Black
                            spotShadowColor = Color.Black
                        }
                        .border(1.dp, if (effMixing) accent else Color.White.copy(alpha = 0.16f), shape)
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
                    if (effMixing) {
                        MixBadge(accent, effMixStyle, Modifier.align(Alignment.BottomStart).padding(10.dp), showPercent = !isPcRemote)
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
                                        when (theme.deskClockStyle) {
                                            DeskClockStyle.CLASSIC -> {
                                                Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                    Text(timeStr, color = Color.White, fontSize = if (isLand) 58.sp else 50.sp, fontWeight = FontWeight.Black, letterSpacing = (-1.5).sp, lineHeight = if (isLand) 60.sp else 52.sp)
                                                    if (theme.deskShowSeconds) {
                                                        Text(secStr, color = accent, fontSize = 20.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, modifier = Modifier.padding(bottom = 10.dp))
                                                    }
                                                    Spacer(Modifier.weight(1f))
                                                    if (theme.deskShowDate) {
                                                        Text(dateStr, color = Color.White.copy(alpha = 0.62f), fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = 12.dp))
                                                    }
                                                }
                                            }
                                            DeskClockStyle.STACKED -> {
                                                val hh = timeStr.substringBefore(':')
                                                val mm = timeStr.substringAfter(':', "00")
                                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                                                    Column {
                                                        Text(hh, color = Color.White, fontSize = if (isLand) 54.sp else 48.sp, fontWeight = FontWeight.Black, letterSpacing = (-2).sp, lineHeight = if (isLand) 50.sp else 44.sp)
                                                        Text(mm, color = accent, fontSize = if (isLand) 54.sp else 48.sp, fontWeight = FontWeight.Black, letterSpacing = (-2).sp, lineHeight = if (isLand) 50.sp else 44.sp)
                                                    }
                                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                                        if (theme.deskShowSeconds) {
                                                            Box(Modifier.clip(RoundedCornerShape(8.dp)).background(accent.copy(alpha = 0.16f)).padding(horizontal = 8.dp, vertical = 3.dp)) {
                                                                Text(":$secStr", color = accent, fontSize = 15.sp, fontWeight = FontWeight.ExtraBold, fontFamily = FontFamily.Monospace)
                                                            }
                                                        }
                                                        if (theme.deskShowDate) {
                                                            Text(dateStr, color = Color.White.copy(alpha = 0.70f), fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                                        }
                                                    }
                                                }
                                            }
                                            DeskClockStyle.MINIMAL -> {
                                                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                                    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                        Text(timeStr, color = Color.White, fontSize = if (isLand) 56.sp else 48.sp, fontWeight = FontWeight.Light, letterSpacing = 2.sp, lineHeight = if (isLand) 58.sp else 50.sp)
                                                        if (theme.deskShowSeconds) {
                                                            Text(secStr, color = accent.copy(alpha = 0.85f), fontSize = 16.sp, fontWeight = FontWeight.Normal, fontFamily = FontFamily.Monospace, modifier = Modifier.padding(bottom = 10.dp))
                                                        }
                                                    }
                                                    if (theme.deskShowDate) {
                                                        Text(dateStr, color = Color.White.copy(alpha = 0.56f), fontSize = 12.5.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.4.sp)
                                                    }
                                                }
                                            }
                                        }
                                        val specH = when {
                                            theme.deskClockStyle == DeskClockStyle.STACKED -> if (isLand) 46.dp else 54.dp
                                            else -> if (isLand) 68.dp else 76.dp
                                        }
                                        DeskSpectrumCanvas(bars = displayBars, peaks = peakBars, frameTickState = specFrame, accent = accent, mirrored = true, modifier = Modifier.fillMaxWidth().height(specH))
                                        Column {
                                            Text(effTitle, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = if (theme.marqueeTrackTitle) TextOverflow.Clip else TextOverflow.Ellipsis, modifier = if (theme.marqueeTrackTitle) Modifier.basicMarquee(iterations = Int.MAX_VALUE) else Modifier)
                                            Text(effArtist, color = Color.White.copy(alpha = 0.68f), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                    }
                                }

                                DeskPanelMode.LYRICS -> {
                                    DeskLiveLyricsPane(
                                        lyrics = if (isPcRemote) null else lyrics,
                                        track = effTrack,
                                        theme = theme,
                                        isPlaying = effPlaying && isForeground,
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
                                                Text(effTitle, color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = if (theme.marqueeTrackTitle) TextOverflow.Clip else TextOverflow.Ellipsis, modifier = if (theme.marqueeTrackTitle) Modifier.basicMarquee(iterations = Int.MAX_VALUE) else Modifier)
                                                Text(effArtist, color = Color.White.copy(alpha = 0.70f), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
                                                if (effBpm > 0f) add("${effBpm.toInt()} BPM")
                                                if (effKey.isNotEmpty()) add(effKey)
                                                val specLbl = if (isPcRemote) unified?.deviceLabel.orEmpty() else st.activeOutputSpec
                                                if (specLbl.isNotBlank()) add(specLbl)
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
                            durationMs = effDurMs,
                            isMixing = effMixing,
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
                            val isFav = effTrack != null && !effTrack.isRemoteJam && !effTrack.isRadio && effTrack.id in favIds
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceEvenly
                            ) {
                                Box(Modifier.size(40.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.08f)).clickable { Haptics.snap(ctx, view); onVibe() }, contentAlignment = Alignment.Center) { IconSparkle(accent, 19.dp) }
                                Box(Modifier.size(40.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.08f)).clickable { Haptics.tick(ctx, view); onPrev() }, contentAlignment = Alignment.Center) { IconPrev(Color.White, 19.dp) }
                                Box(Modifier.size(48.dp).clip(CircleShape).background(accent).clickable { Haptics.snap(ctx, view); onToggle() }, contentAlignment = Alignment.Center) {
                                    MorphingPlayPauseIcon(isPlaying = effPlaying, tint = Color(0xFF0A0B0F), size = 22.dp)
                                }
                                Box(Modifier.size(40.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.08f)).clickable { Haptics.tick(ctx, view); onNextQuick() }, contentAlignment = Alignment.Center) { IconNext(Color.White, 19.dp) }
                                Box(Modifier.size(40.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.08f)).clickable(enabled = effTrack != null) {
                                    effTrack?.let { tr ->
                                        Haptics.snap(ctx, view)
                                        when {
                                            tr.isRemoteJam -> JamManager.saveRemoteTrackToDevice(ctx, tr)
                                            tr.isRadio -> RadioEngine.likeTrack(ctx, tr)
                                            else -> FavoritesStore.toggle(tr.id)
                                        }
                                    }
                                }, contentAlignment = Alignment.Center) {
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
internal fun DeskLiveLyricsPane(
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
internal fun DeskSpectrumCanvas(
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
internal fun DeskSeekBar(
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
