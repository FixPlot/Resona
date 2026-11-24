package com.aidj.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.media.audiofx.AudioEffect
import android.widget.Toast
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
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
                add(Manifest.permission.READ_MEDIA_AUDIO)
                add(Manifest.permission.POST_NOTIFICATIONS)
            } else add(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        permLauncher.launch(perms.toTypedArray())

        setContent {
            MaterialTheme(colorScheme = darkColorScheme(background = Color(0xFF0A0B0F), surface = Color(0xFF141720))) {
                DjScreen(
                    onToggle = { DjService.send(this, DjService.ACT_TOGGLE) },
                    onPrev = { DjService.send(this, DjService.ACT_PREV) },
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
    onToggle: () -> Unit, onPrev: () -> Unit, onMix: () -> Unit,
    onVibe: () -> Unit, onSeek: (Long) -> Unit, onRescan: () -> Unit
) {
    val st by DjEngine.state.collectAsState()
    val ctx = LocalContext.current
    var visuals by remember { mutableStateOf(TrackVisuals()) }
    var showSheet by remember { mutableStateOf(false) }

    val displayTrack = st.current ?: st.next
    LaunchedEffect(displayTrack?.id) {
        visuals = if (displayTrack != null) ArtworkLoader.load(ctx, displayTrack) else TrackVisuals()
    }

    val bgTop by animateColorAsState(visuals.bgTop, tween(700), label = "top")
    val bgMid by animateColorAsState(visuals.bgMid, tween(700), label = "mid")
    val accent by animateColorAsState(visuals.accent, tween(700), label = "acc")

    Box(
        modifier = Modifier.fillMaxSize()
            .background(Brush.verticalGradient(0f to bgTop, 0.56f to bgMid, 1f to Color(0xFF0A0B0F)))
    ) {
        Column(
            modifier = Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = 22.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(
                Modifier.fillMaxWidth().padding(bottom = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Box(
                    modifier = Modifier.clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = 0.12f))
                        .clickable { DjEngine.setMode(if (st.mode == OutputMode.MIXER) OutputMode.POWERAMP else OutputMode.MIXER) }.padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text(if (st.mode == OutputMode.MIXER) "MIXER" else "POWERAMP", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(if (st.isMixing) "DJ MIXING" else "AI DJ · SPOTIFYFLAC", color = if (st.isMixing) accent else Color.White.copy(alpha = 0.65f), fontSize = 10.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.4.sp)
                    Text("${st.tracksCount} треков", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
                IconButton(onClick = { showSheet = true }) { IconSliders(Color.White.copy(alpha = 0.9f), 22.dp) }
            }

            Box(Modifier.weight(1f).fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                val shape = RoundedCornerShape(22.dp)
                Box(
                    modifier = Modifier.fillMaxHeight(0.94f).aspectRatio(1f)
                        .shadow(26.dp, shape, ambientColor = Color.Black, spotColor = Color.Black)
                        .clip(shape)
                        .border(if (st.isMixing) 2.dp else 0.7.dp, if (st.isMixing) accent else Color.White.copy(alpha = 0.14f), shape)
                        .background(Color(0xFF161A25))
                ) {
                    Crossfade(targetState = visuals.bitmap, animationSpec = tween(450), label = "art") { bmp ->
                        if (bmp != null) {
                            Image(bmp.asImageBitmap(), "Cover", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                        } else {
                            Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(bgTop, Color(0xFF10131C)))), contentAlignment = Alignment.Center) {
                                Text("AI DJ", color = Color.White.copy(alpha = 0.25f), fontSize = 36.sp, fontWeight = FontWeight.Black, letterSpacing = 4.sp)
                            }
                        }
                    }
                    if (st.isMixing) {
                        Box(
                            modifier = Modifier.align(Alignment.BottomStart).padding(12.dp)
                                .clip(RoundedCornerShape(50)).background(Color.Black.copy(alpha = 0.72f))
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text("СВЕДЕНИЕ · ${(st.mixProgress * 100).toInt()}%", color = accent, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                        }
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(st.current?.title ?: "Готов к запуску", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(2.dp))
                    Text(st.current?.artist ?: st.status, color = Color.White.copy(alpha = 0.70f), fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (st.eqSessionCount > 0) {
                    Box(
                        modifier = Modifier.clip(RoundedCornerShape(50)).background(accent.copy(alpha = 0.20f))
                            .border(1.dp, accent.copy(alpha = 0.5f), RoundedCornerShape(50)).padding(horizontal = 10.dp, vertical = 4.dp)
                    ) { Text("EQ", color = accent, fontSize = 11.sp, fontWeight = FontWeight.Bold) }
                }
            }

            Spacer(Modifier.height(16.dp))
            WaveformSeekBar(st.current?.id ?: 0L, st.positionMs, st.durationMs, st.isMixing, st.mixProgress, accent, onSeek)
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

                IconButton(onClick = onMix, modifier = Modifier.size(50.dp)) { IconNext(Color.White, 28.dp) }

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
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(Modifier.weight(1f).padding(end = 10.dp)) {
                    Text("ДАЛЕЕ В МИКСЕ", color = accent, fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
                    Text(st.next?.let { "${it.artist} — ${it.title}" } ?: "Подбираю трек...", color = Color.White.copy(alpha = 0.9f), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Text("Свести →", color = Color.White.copy(alpha = 0.7f), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }

    if (showSheet) {
        ModalBottomSheet(
            onDismissRequest = { showSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = Color(0xFF12151E), contentColor = Color.White
        ) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 22.dp).padding(bottom = 28.dp)) {
                Text("Настройки микшера", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Color.White)
                Spacer(Modifier.height(16.dp))
                Text("Вывод звука", fontSize = 12.sp, color = Color.White.copy(alpha = 0.6f))
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Color.White.copy(alpha = 0.06f)).padding(4.dp)) {
                    listOf(OutputMode.MIXER to "Встроенный микшер", OutputMode.POWERAMP to "Poweramp").forEach { (m, lbl) ->
                        val sel = st.mode == m
                        Box(
                            modifier = Modifier.weight(1f).clip(RoundedCornerShape(10.dp))
                                .background(if (sel) accent else Color.Transparent)
                                .clickable { DjEngine.setMode(m) }.padding(vertical = 10.dp),
                            contentAlignment = Alignment.Center
                        ) { Text(lbl, color = if (sel) Color(0xFF0A0B0F) else Color.White.copy(alpha = 0.75f), fontSize = 13.sp, fontWeight = FontWeight.Bold) }
                    }
                }
                Spacer(Modifier.height(18.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Column(Modifier.weight(1f)) {
                        Text("Bass Swap (150 Гц)", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        Text("Плавная подмена басов на стыке треков", color = Color.White.copy(alpha = 0.55f), fontSize = 12.sp)
                    }
                    Switch(checked = st.bassSwap, onCheckedChange = { DjEngine.setBassSwap(it) }, colors = SwitchDefaults.colors(checkedTrackColor = accent, checkedThumbColor = Color(0xFF0A0B0F)))
                }
                Spacer(Modifier.height(14.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Длительность сведения", color = Color.White, fontSize = 14.sp)
                    Text("${st.crossfadeSec.toInt()} сек", color = accent, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                }
                Slider(value = st.crossfadeSec, onValueChange = { DjEngine.setCrossfade(it) }, valueRange = 4f..14f, colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent))
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Poweramp EQ: ${if (st.eqSessionCount > 0) "активен" else "ожидание"}", color = Color.White.copy(alpha = 0.6f), fontSize = 12.sp)
                    TextButton(onClick = { onRescan(); showSheet = false }) { Text("Обновить треки", color = accent, fontWeight = FontWeight.SemiBold) }
                }
            }
        }
    }
}

@Composable
private fun WaveformSeekBar(
    trackId: Long, positionMs: Long, durationMs: Long,
    isMixing: Boolean, mixProgress: Float, accent: Color, onSeek: (Long) -> Unit
) {
    val bars = remember(trackId) {
        val n = 54
        var s = (trackId xor 0x5DEECE66DL).coerceAtLeast(1L)
        FloatArray(n) { i ->
            s = (s * 1103515245L + 12345L) and 0x7fffffffL
            val r = (s % 1000L) / 1000f
            val env = 0.35f + 0.65f * sin(i.toFloat() / (n - 1) * Math.PI).toFloat()
            val wave = 0.32f + 0.68f * abs(sin(i * 0.45f + r * 2.5f))
            (env * wave).coerceIn(0.16f, 1.0f)
        }
    }
    var widthPx by remember { mutableFloatStateOf(1f) }
    var dragFrac by remember { mutableStateOf<Float?>(null) }
    val curDur by rememberUpdatedState(durationMs)
    val curOnSeek by rememberUpdatedState(onSeek)
    val liveFrac = if (isMixing) mixProgress else if (durationMs > 0L) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    val shownFrac = dragFrac ?: liveFrac
    val shownMs = if (dragFrac != null && durationMs > 0L) (dragFrac!! * durationMs).toLong() else positionMs

    Column(Modifier.fillMaxWidth()) {
        Canvas(
            modifier = Modifier.fillMaxWidth().height(48.dp)
                .onSizeChanged { widthPx = it.width.toFloat().coerceAtLeast(1f) }
                .pointerInput(Unit) {
                    detectTapGestures { off -> if (curDur > 0L) curOnSeek(((off.x / widthPx).coerceIn(0f, 1f) * curDur).toLong()) }
                }
                .pointerInput(Unit) {
                    detectHorizontalDragGestures(
                        onDragStart = { off -> dragFrac = (off.x / widthPx).coerceIn(0f, 1f) },
                        onHorizontalDrag = { ch, _ -> ch.consume(); dragFrac = (ch.position.x / widthPx).coerceIn(0f, 1f) },
                        onDragEnd = { dragFrac?.let { if (curDur > 0L) curOnSeek((it * curDur).toLong()) }; dragFrac = null },
                        onDragCancel = { dragFrac = null }
                    )
                }
        ) {
            val n = bars.size
            val slot = size.width / n
            val barW = (slot * 0.56f).coerceAtLeast(2f)
            val cy = size.height / 2f
            val actCol = if (isMixing) accent else Color.White
            val inactCol = Color.White.copy(alpha = 0.26f)
            for (i in 0 until n) {
                val frac = (i + 0.5f) / n
                val h = size.height * bars[i]
                val x = i * slot + (slot - barW) / 2f
                drawRoundRect(if (frac <= shownFrac) actCol else inactCol, Offset(x, cy - h / 2f), Size(barW, h), CornerRadius(barW / 2f, barW / 2f))
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(fmtTime(shownMs), color = Color.White.copy(alpha = 0.7f), fontSize = 11.sp, fontWeight = FontWeight.Medium)
            val rem = (durationMs - shownMs).coerceAtLeast(0L)
            Text(if (durationMs > 0L) "-${fmtTime(rem)}" else "0:00", color = Color.White.copy(alpha = 0.55f), fontSize = 11.sp, fontWeight = FontWeight.Medium)
        }
    }
}

private fun fmtTime(ms: Long): String {
    val total = (ms / 1000L).coerceAtLeast(0L)
    return "${total / 60}:${(total % 60).toString().padStart(2, '0')}"
}

private fun openEqualizer(ctx: Context) {
    val pm = ctx.packageManager
    val launch = pm.getLaunchIntentForPackage("com.maxmpz.equalizer")
    if (launch != null) { ctx.startActivity(launch); return }
    val sys = Intent(AudioEffect.ACTION_DISPLAY_AUDIO_EFFECT_CONTROL_PANEL).apply {
        putExtra(AudioEffect.EXTRA_PACKAGE_NAME, ctx.packageName)
        putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC)
        val sid = DjEngine.activeAudioSessionId()
        if (sid > 0) putExtra(AudioEffect.EXTRA_AUDIO_SESSION, sid)
    }
    if (sys.resolveActivity(pm) != null) ctx.startActivity(sys)
    else Toast.makeText(ctx, "Poweramp Equalizer не найден", Toast.LENGTH_SHORT).show()
}
