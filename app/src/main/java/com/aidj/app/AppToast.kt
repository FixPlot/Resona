package com.aidj.app

import androidx.compose.animation.*
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicLong

@Immutable
data class AppToastData(
    val id: Long,
    val message: String,
    val isError: Boolean = false
)

object AppToast {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val idGen = AtomicLong(0L)
    private val _current = MutableStateFlow<AppToastData?>(null)
    val current = _current.asStateFlow()
    private var dismissJob: Job? = null

    fun show(message: String, isError: Boolean = false, durationMs: Long = 2200L) {
        val clean = message.trim()
        if (clean.isEmpty()) return
        scope.launch {
            val id = idGen.incrementAndGet()
            dismissJob?.cancel()
            _current.value = AppToastData(id, clean, isError)
            dismissJob = scope.launch {
                delay(durationMs)
                if (_current.value?.id == id) _current.value = null
            }
        }
    }

    fun dismiss() {
        scope.launch {
            dismissJob?.cancel()
            _current.value = null
        }
    }
}

@Composable
fun AppToastHost(accent: Color, modifier: Modifier = Modifier) {
    val toast by AppToast.current.collectAsState()
    var lastShown by remember { mutableStateOf<AppToastData?>(null) }
    if (toast != null) lastShown = toast

    AnimatedVisibility(
        visible = toast != null,
        enter = fadeIn(tween(180, easing = FastOutSlowInEasing)) +
            slideInVertically(tween(220, easing = FastOutSlowInEasing)) { -it / 2 } +
            scaleIn(tween(200, easing = FastOutSlowInEasing), initialScale = 0.94f),
        exit = fadeOut(tween(160)) +
            slideOutVertically(tween(180)) { -it / 2 } +
            scaleOut(tween(160), targetScale = 0.95f),
        modifier = modifier
    ) {
        val data = toast ?: lastShown ?: return@AnimatedVisibility
        val dotColor = if (data.isError) Color(0xFFF87171) else accent
        val borderColor = if (data.isError) Color(0xFFF87171).copy(alpha = 0.55f) else accent.copy(alpha = 0.48f)
        Row(
            modifier = Modifier
                .widthIn(max = 340.dp)
                .shadow(14.dp, RoundedCornerShape(50), ambientColor = Color.Black, spotColor = Color.Black)
                .clip(RoundedCornerShape(50))
                .background(Color(0xFF141824).copy(alpha = 0.95f))
                .border(0.8.dp, borderColor, RoundedCornerShape(50))
                .clickable { AppToast.dismiss() }
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            Box(Modifier.size(7.dp).clip(CircleShape).background(dotColor))
            Text(
                text = data.message,
                color = Color.White,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
