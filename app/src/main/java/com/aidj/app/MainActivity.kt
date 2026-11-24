package com.aidj.app

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

class MainActivity : ComponentActivity() {
    private val permLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        DjEngine.loadLibrary(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        DjEngine.init(this)
        val perms = buildList {
            if (Build.VERSION.SDK_INT >= 33) {
                add(Manifest.permission.READ_MEDIA_AUDIO)
                add(Manifest.permission.POST_NOTIFICATIONS)
            } else add(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        permLauncher.launch(perms.toTypedArray())

        setContent {
            MaterialTheme(colorScheme = darkColorScheme(background = Color(0xFF0B0E17), surface = Color(0xFF151B2B))) {
                DjScreen(
                    onToggle = { DjService.send(this, DjService.ACT_TOGGLE) },
                    onMix = { DjService.send(this, DjService.ACT_MIX) },
                    onVibe = { DjService.send(this, DjService.ACT_VIBE) },
                    onRescan = { DjEngine.loadLibrary(this) }
                )
            }
        }
    }
}

@Composable
private fun DjScreen(onToggle: () -> Unit, onMix: () -> Unit, onVibe: () -> Unit, onRescan: () -> Unit) {
    val st by DjEngine.state.collectAsState()
    val inf = rememberInfiniteTransition(label = "orb")
    val pulse by inf.animateFloat(
        initialValue = 0.94f, targetValue = if (st.isMixing) 1.12f else if (st.isPlaying) 1.04f else 0.97f,
        animationSpec = infiniteRepeatable(tween(if (st.isMixing) 550 else 1400), RepeatMode.Reverse), label = "p"
    )

    Column(
        modifier = Modifier.fillMaxSize().background(Color(0xFF0B0E17)).systemBarsPadding().padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Column {
                Text("AI DJ", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Color.White)
                Text("${st.tracksCount} треков · EQ: ${if (st.eqSessionCount > 0) "OK" else "ожидание"}", fontSize = 12.sp, color = Color(0xFF8B949E))
            }
            TextButton(onClick = onRescan) { Text("🔄 Обновить", color = Color(0xFF38BDF8)) }
        }

        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Color(0xFF151B2B)).padding(4.dp)) {
            listOf(OutputMode.MIXER to "🎛 Микшер", OutputMode.POWERAMP to "⚡ Poweramp").forEach { (m, lbl) ->
                val sel = st.mode == m
                Button(
                    onClick = { DjEngine.setMode(m) },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = if (sel) Color(0xFF2563EB) else Color.Transparent)
                ) { Text(lbl, color = if (sel) Color.White else Color(0xFF94A3B8)) }
            }
        }

        Box(
            modifier = Modifier.size(190.dp).scale(pulse).clip(CircleShape).background(
                Brush.radialGradient(
                    if (st.isMixing) listOf(Color(0xFFEC4899), Color(0xFF7C3AED), Color(0xFF1E1B4B))
                    else listOf(Color(0xFF22D3EE), Color(0xFF2563EB), Color(0xFF0F172A))
                )
            ),
            contentAlignment = Alignment.Center
        ) {
            Text(if (st.isMixing) "MIX" else if (st.isPlaying) "ON AIR" else "DJ", fontSize = 30.sp, fontWeight = FontWeight.ExtraBold, color = Color.White)
        }

        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(st.current?.title ?: "Готов к запуску", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(st.current?.artist ?: st.status, fontSize = 14.sp, color = Color(0xFF94A3B8), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(10.dp))
            val prog = if (st.durationMs > 0) (st.positionMs.toFloat() / st.durationMs).coerceIn(0f, 1f) else 0f
            LinearProgressIndicator(progress = { if (st.isMixing) st.mixProgress else prog }, modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape), color = if (st.isMixing) Color(0xFFEC4899) else Color(0xFF38BDF8))
            Spacer(Modifier.height(6.dp))
            Text("Далее: ${st.next?.let { "${it.artist} — ${it.title}" } ?: "—"}", fontSize = 12.sp, color = Color(0xFF64748B), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(onClick = onVibe, modifier = Modifier.weight(1f).height(52.dp), shape = RoundedCornerShape(14.dp), colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF7C3AED))) {
                Text("✨ Вайб", fontWeight = FontWeight.SemiBold)
            }
            Button(onClick = onToggle, modifier = Modifier.weight(1.2f).height(52.dp), shape = RoundedCornerShape(14.dp), colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF22D3EE))) {
                Text(if (st.isPlaying) "⏸ Пауза" else "▶️ Играть", color = Color(0xFF0B0E17), fontWeight = FontWeight.Bold)
            }
            Button(onClick = onMix, modifier = Modifier.weight(1f).height(52.dp), shape = RoundedCornerShape(14.dp), colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1E293B))) {
                Text("🔀 Свести")
            }
        }

        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Color(0xFF151B2B)).padding(14.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Bass Swap (150 Гц)", color = Color.White, fontSize = 14.sp)
                Switch(checked = st.bassSwap, onCheckedChange = { DjEngine.setBassSwap(it) })
            }
            Text("Кроссфейд: ${st.crossfadeSec.toInt()} сек · ${st.status}", color = Color(0xFF94A3B8), fontSize = 12.sp)
            Slider(value = st.crossfadeSec, onValueChange = { DjEngine.setCrossfade(it) }, valueRange = 4f..14f)
        }
    }
}
