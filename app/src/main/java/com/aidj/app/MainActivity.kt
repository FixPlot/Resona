package com.aidj.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.media.audiofx.AudioEffect
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.absoluteValue
import kotlin.math.sin

class MainActivity : ComponentActivity() {
    private val permLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        DjEngine.loadLibrary(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        DjEngine.init(this)
        val perms = buildList {
            if (Build.VERSION.SDK_INT >= 33) {
                add(Manifest.permission.READ_MEDIA_AUDIO); add(Manifest.permission.POST_NOTIFICATIONS)
            } else add(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        permLauncher.launch(perms.toTypedArray())

        setContent {
            MaterialTheme(colorScheme = darkColorScheme(background = Color(0xFF0A0B0F), surface = Color(0xFF141720))) {
                DjScreen(
                    onToggle = { DjService.send(this, DjService.ACT_TOGGLE) },
                    onPrev = { DjService.send(this, DjService.ACT_PREV) },
                    onNextQuick = { DjService.send(this, DjService.ACT_NEXT) },
                    onMix = { DjService.send(this, DjService.ACT_MIX) },
                    onVibe = { DjService.send(this, DjService.ACT_VIBE) },
                    onSeek = { DjEngine.seekTo(it) },
                    onRescan = { DjEngine.loadLibrary(this) }
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DjScreen(
    onToggle: () -> Unit, onPrev: () -> Unit, onNextQuick: () -> Unit,
    onMix: () -> Unit, onVibe: () -> Unit, onSeek: (Long) -> Unit, onRescan: () -> Unit
) {
    val st by DjEngine.state.collectAsState()
    val ctx = LocalContext.current
    var showSheet by remember { mutableStateOf(false) }

    val pageCount = st.queue.size.coerceAtLeast(1)
    val pagerState = rememberPagerState(initialPage = st.queueIndex.coerceIn(0, pageCount - 1), pageCount = { pageCount })
    var syncing by remember { mutableStateOf(false) }

    LaunchedEffect(st.queueIndex, st.queue.size) {
        if (st.queue.isNotEmpty() && st.queueIndex in st.queue.indices && pagerState.currentPage != st.queueIndex) {
            syncing = true
            try { pagerState.animateScrollToPage(st.queueIndex) } finally { syncing = false }
        }
    }
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.settledPage }.collect { page ->
            if (!syncing) {
                val cur = DjEngine.state.value
                if (cur.queue.isNotEmpty() && page in cur.queue.indices && page != cur.queueIndex) {
                    DjEngine.skipToIndex(page)
                }
            }
        }
    }

    val shownTrack = st.queue.getOrNull(pagerState.currentPage) ?: st.current
    var visuals by remember(shownTrack?.id) { mutableStateOf(shownTrack?.let { ArtworkLoader.getCached(it.id) } ?: TrackVisuals()) }
    LaunchedEffect(shownTrack?.id) {
        if (shownTrack != null) visuals = ArtworkLoader.load(ctx, shownTrack)
    }

    val bgTop by animateColorAsState(visuals.bgTop, tween(550), label = "top")
    val bgMid by animateColorAsState(visuals.bgMid, tween(550), label = "mid")
    val accent by animateColorAsState(visuals.accent, tween(550), label = "acc")

    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to bgTop, 0.56f to bgMid, 1f to Color(0xFF0A0B0F)))) {
        Column(Modifier.fillMaxSize().systemBarsPadding().padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Box(
                    modifier = Modifier.clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = 0.12f))
                        .clickable { DjEngine.setMode(if (st.mode == OutputMode.MIXER) OutputMode.POWERAMP else OutputMode.MIXER) }
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) { Text(if (st.mode == OutputMode.MIXER) "MIXER" else "POWERAMP", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp) }

                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(if (st.isMixing) "DJ MIXING" else "AI DJ · SPOTIFYFLAC", color = if (st.isMixing) accent else Color.White.copy(alpha = 0.65f), fontSize = 10.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.4.sp)
                    Text("${st.queueIndex + 1} / ${st.tracksCount}", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
                IconButton(onClick = { showSheet = true }) { IconSliders(Color.White.copy(alpha = 0.9f), 22.dp) }
            }

            HorizontalPager(
                state = pagerState,
                contentPadding = PaddingValues(horizontal = 26.dp),
                pageSpacing = 14.dp,
                beyondViewportPageCount = 1,
                modifier = Modifier.weight(1f).fillMaxWidth().padding(vertical = 8.dp)
            ) { page ->
                val pageTrack = st.queue.getOrNull(page)
                var pageVis by remember(pageTrack?.id) { mutableStateOf(pageTrack?.let { ArtworkLoader.getCached(it.id) } ?: TrackVisuals()) }
                LaunchedEffect(pageTrack?.id) { if (pageTrack != null) pageVis = ArtworkLoader.load(ctx, pageTrack) }
                val off = ((pagerState.currentPage - page) + pagerState.currentPageOffsetFraction).absoluteValue.coerceIn(0f, 1f)
                val shape = RoundedCornerShape(22.dp)
                Box(
                    modifier = Modifier.fillMaxSize().graphicsLayer { scaleX = 1f - 0.07f * off; scaleY = 1f - 0.07f * off; alpha = 1f - 0.35f * off },
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier.fillMaxHeight(0.94f).aspectRatio(1f)
                            .shadow(24.dp, shape, ambientColor = Color.Black, spotColor = Color.Black).clip(shape)
                            .border(if (st.isMixing && page == st.queueIndex) 2.dp else 0.7.dp, if (st.isMixing && page == st.queueIndex) accent else Color.White.copy(alpha = 0.14f), shape)
                            .background(Color(0xFF161A25))
                    ) {
                        val bmp = pageVis.bitmap
                        if (bmp != null) {
                            Image(bmp.asImageBitmap(), "Cover", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                        } else {
                            Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(bgTop, Color(0xFF10131C)))), contentAlignment = Alignment.Center) {
                                Text("AI DJ", color = Color.White.copy(alpha = 0.25f), fontSize = 36.sp, fontWeight = FontWeight.Black, letterSpacing = 4.sp)
                            }
                        }
                        if (st.isMixing && page == st.queueIndex) {
                            Box(
                                modifier = Modifier.align(Alignment.BottomStart).padding(12.dp)
                                    .clip(RoundedCornerShape(50)).background(Color.Black.copy(alpha = 0.72f))
                                    .padding(horizontal = 12.dp, vertical = 6.dp)
                            ) { Text("СВЕДЕНИЕ · ${(st.mixProgress * 100).toInt()}%", color = accent, fontSize = 11.sp, fontWeight = FontWeight.Bold) }
                        }
                    }
                }
            }

            Column(Modifier.fillMaxWidth().padding(horizontal = 22.dp)) {
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Column(Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(shownTrack?.title ?: "Готов к запуску", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Spacer(Modifier.height(2.dp))
                        Text(shownTrack?.artist ?: st.status, color = Color.White.copy(alpha = 0.70f), fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (st.eqSessionCount > 0) {
                        Box(
                            modifier = Modifier.clip(RoundedCornerShape(50)).background(accent.copy(alpha = 0.20f))
                                .border(1.dp, accent.copy(alpha = 0.5f), RoundedCornerShape(50)).padding(horizontal = 10.dp, vertical = 4.dp)
                        ) { Text("EQ", color = accent, fontSize = 11.sp, fontWeight = FontWeight.Bold) }
                    }
                }
                Spacer(Modifier.height(14.dp))
                WaveformSeekBar(st.current?.id ?: 0L, st.positionMs, st.durationMs, st.isMixing, accent, onSeek)
                Spacer(Modifier.height(14.dp))

                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Box(
                        modifier = Modifier.size(46.dp).clip(CircleShape).background(accent.copy(alpha = 0.16f))
                            .border(1.dp, accent.copy(alpha = 0.45f), CircleShape).clickable { onVibe() },
                        contentAlignment = Alignment.Center
                    ) { IconSparkle(accent, 22.dp) }
                    IconButton(onClick = onPrev, modifier = Modifier.size(50.dp)) { IconPrev(Color.White, 28.dp) }
                    Box(
                        modifier = Modifier.size(68.dp).shadow(12.dp, CircleShape).clip(CircleShape)
                            .background(Color.White).clickable { onToggle() },
                        contentAlignment = Alignment.Center
                    ) { if (st.isPlaying) IconPause(Color(0xFF0A0B0F), 30.dp) else IconPlay(Color(0xFF0A0B0F), 30.dp) }
                    IconButton(onClick = onNextQuick, modifier = Modifier.size(50.dp)) { IconNext(Color.White, 28.dp) }
                    Box(
                        modifier = Modifier.size(46.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.08f))
                            .clickable { openEqualizer(ctx) },
                        contentAlignment = Alignment.Center
                    ) { IconEqBars(Color.White.copy(alpha = 0.9f), 22.dp) }
                }
                Spacer(Modifier.height(14.dp))
                val specLine = buildString {
                    if (visuals.audioSpec.isNotEmpty()) append(visuals.audioSpec) else append("32-BIT FLOAT · MEDIA3")
                    if (st.bassSwap && st.mode == OutputMode.MIXER) append(" · BASS SWAP")
                }
                Text(specLine, color = Color.White.copy(alpha = 0.50f), fontSize = 10.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.4.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Color.White.copy(alpha = 0.08f))
                        .border(0.6.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(20.dp))
                        .clickable { onMix() }.padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(Modifier.weight(1f).padding(end = 10.dp)) {
                        Text("ДАЛЕЕ В МИКСЕ", color = accent, fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
                        Text(st.next?.let { "${it.artist} — ${it.title}" } ?: "Подбираю трек...", color = Color.White.copy(alpha = 0.9f), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Text("Свести →", color = Color.White.copy(alpha = 0.7f), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }

    if (showSheet) {
        ModalBottomSheet(onDismissRequest = { showSheet = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Color(0xFF12151E), contentColor = Color.White) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 22.dp).padding(bottom = 28.dp)) {
                Text("Настройки микшера", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(14.dp))
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Color.White.copy(alpha = 0.06f)).padding(4.dp)) {
                    listOf(OutputMode.MIXER to "Встроенный микшер", OutputMode.POWERAMP to "Poweramp").forEach { (m, lbl) ->
                        val sel = st.mode == m
                        Box(modifier = Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).background(if (sel) accent else Color.Transparent).clickable { DjEngine.setMode(m) }.padding(vertical = 10.dp), contentAlignment = Alignment.Center) {
                            Text(lbl, color = if (sel) Color(0xFF0A0B0F) else Color.White.copy(alpha = 0.75f), fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Column(Modifier.weight(1f)) {
                        Text("Bass Swap (150 Гц)", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        Text("Подмена баса при автосведении", color = Color.White.copy(alpha = 0.55f), fontSize = 12.sp)
                    }
                    Switch(checked = st.bassSwap, onCheckedChange = { DjEngine.setBassSwap(it) }, colors = SwitchDefaults.colors(checkedTrackColor = accent, checkedThumbColor = Color(0xFF0A0B0F)))
                }
                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Авто-сведение", fontSize = 14.sp); Text("${st.crossfadeSec.toInt()} сек", color = accent, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                }
                Slider(value = st.crossfadeSec, onValueChange = { DjEngine.setCrossfade(it) }, valueRange = 4f..14f, colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Быстрый скип (микро-фейд)", fontSize = 14.sp)
                    Text(if (st.quickFadeMs <= 20) "Мгновенно" else "${st.quickFadeMs} мс", color = accent, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                }
                Slider(value = st.quickFadeMs.toFloat(), onValueChange = { DjEngine.setQuickFade(it.toInt()) }, valueRange = 0f..500f, colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Poweramp EQ: ${if (st.eqSessionCount > 0) "активен" else "ожидание"}", color = Color.White.copy(alpha = 0.6f), fontSize = 12.sp)
                    TextButton(onClick = { onRescan(); showSheet = false }) { Text("Обновить треки", color = accent, fontWeight = FontWeight.SemiBold) }
                }
            }
        }
    }
}

@Composable
private fun WaveformSeekBar(trackId: Long, positionMs: Long, durationMs: Long, isMixing: Boolean, accent: Color, onSeek: (Long) -> Unit) {
    val bars = remember(trackId) {
        val n = 54; var s = (trackId xor 0x5DEECE66DL).coerceAtLeast(1L)
        FloatArray(n) { i ->
            s = (s * 1103515245L + 12345L) and 0x7fffffffL
            val r = (s % 1000L) / 1000f
            ((0.35f + 0.65f * sin(i.toFloat() / (n - 1) * Math.PI).toFloat()) * (0.32f + 0.68f * abs(sin(i * 0.45f + r * 2.5f)))).coerceIn(0.16f, 1.0f)
        }
    }
    var widthPx by remember { mutableFloatStateOf(1f) }
    var dragFrac by remember { mutableStateOf<Float?>(null) }
    val curDur by rememberUpdatedState(durationMs); val curSeek by rememberUpdatedState(onSeek)
    val shownFrac = dragFrac ?: if (durationMs > 0L) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    val shownMs = if (dragFrac != null && durationMs > 0L) (dragFrac!! * durationMs).toLong() else positionMs

    Column(Modifier.fillMaxWidth()) {
        Canvas(
            modifier = Modifier.fillMaxWidth().height(48.dp).onSizeChanged { widthPx = it.width.toFloat().coerceAtLeast(1f) }
                .pointerInput(Unit) { detectTapGestures { off -> if (curDur > 0L) curSeek(((off.x / widthPx).coerceIn(0f, 1f) * curDur).toLong()) } }
                .pointerInput(Unit) {
                    detectHorizontalDragGestures(
                        onDragStart = { off -> dragFrac = (off.x / widthPx).coerceIn(0f, 1f) },
                        onHorizontalDrag = { ch, _ -> ch.consume(); dragFrac = (ch.position.x / widthPx).coerceIn(0f, 1f) },
                        onDragEnd = { dragFrac?.let { if (curDur > 0L) curSeek((it * curDur).toLong()) }; dragFrac = null },
                        onDragCancel = { dragFrac = null }
                    )
                }
        ) {
            val slot = size.width / bars.size; val barW = (slot * 0.56f).coerceAtLeast(2f); val cy = size.height / 2f
            val actCol = if (isMixing) accent else Color.White; val inactCol = Color.White.copy(alpha = 0.26f)
            for (i in bars.indices) {
                val h = size.height * bars[i]; val x = i * slot + (slot - barW) / 2f
                drawRoundRect(if ((i + 0.5f) / bars.size <= shownFrac) actCol else inactCol, Offset(x, cy - h / 2f), Size(barW, h), CornerRadius(barW / 2f, barW / 2f))
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(fmtTime(shownMs), color = Color.White.copy(alpha = 0.7f), fontSize = 11.sp)
            Text(if (durationMs > 0L) "-${fmtTime((durationMs - shownMs).coerceAtLeast(0L))}" else "0:00", color = Color.White.copy(alpha = 0.55f), fontSize = 11.sp)
        }
    }
}

private fun fmtTime(ms: Long): String { val t = (ms / 1000L).coerceAtLeast(0L); return "${t / 60}:${(t % 60).toString().padStart(2, '0')}" }

private fun openEqualizer(ctx: Context) {
    val pm = ctx.packageManager
    pm.getLaunchIntentForPackage("com.maxmpz.equalizer")?.let { ctx.startActivity(it); return }
    val sys = Intent(AudioEffect.ACTION_DISPLAY_AUDIO_EFFECT_CONTROL_PANEL).apply {
        putExtra(AudioEffect.EXTRA_PACKAGE_NAME, ctx.packageName); putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC)
        val sid = DjEngine.activeAudioSessionId(); if (sid > 0) putExtra(AudioEffect.EXTRA_AUDIO_SESSION, sid)
    }
    if (sys.resolveActivity(pm) != null) ctx.startActivity(sys)
    else Toast.makeText(ctx, "Poweramp Equalizer не найден", Toast.LENGTH_SHORT).show()
}
