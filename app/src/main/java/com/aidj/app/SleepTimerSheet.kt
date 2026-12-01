package com.aidj.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

fun formatSleepBadge(timer: SleepTimerState): String {
    if (timer.mode == SleepTimerMode.END_OF_TRACK && timer.remainingMs <= 0L) return "END"
    val totalSec = ((timer.remainingMs + 999L) / 1000L).coerceAtLeast(0L)
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    return if (mins >= 60L) "${mins}m" else "$mins:${secs.toString().padStart(2, '0')}"
}

private fun formatSleepClock(ms: Long): String {
    val totalSec = ((ms + 999L) / 1000L).coerceAtLeast(0L)
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0L) "$h:${m.toString().padStart(2, '0')}:${s.toString().padStart(2, '0')}"
    else "$m:${s.toString().padStart(2, '0')}"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SleepTimerModalSheet(
    timer: SleepTimerState,
    hasCurrentTrack: Boolean,
    accent: Color,
    onSetMinutes: (Int) -> Unit,
    onAddMinutes: (Int) -> Unit,
    onSetEndOfTrack: () -> Unit,
    onCancel: () -> Unit,
    onDismiss: () -> Unit
) {
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    val view = LocalView.current

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Color(0xFF11141D),
        contentColor = Color.White
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 22.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(accent.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center
                ) { IconClock(accent, 18.dp) }
                Column(Modifier.weight(1f)) {
                    Text(
                        if (en) "Sleep Timer" else "Таймер сна",
                        color = Color.White,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        if (en) "Smooth 10s fade-out before pausing"
                        else "Плавное затухание за последние 10 сек",
                        color = Color.White.copy(alpha = 0.56f),
                        fontSize = 11.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            AnimatedVisibility(visible = timer.isActive) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(accent.copy(alpha = 0.12f))
                        .border(0.8.dp, accent.copy(alpha = 0.44f), RoundedCornerShape(14.dp))
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                when {
                                    timer.isFadingOut -> if (en) "Fading out..." else "Плавно затухает..."
                                    timer.mode == SleepTimerMode.END_OF_TRACK -> if (en) "Stops at end of track" else "Остановка в конце трека"
                                    else -> if (en) "Time remaining" else "Осталось до паузы"
                                },
                                color = Color.White.copy(alpha = 0.72f),
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                if (timer.remainingMs > 0L) formatSleepClock(timer.remainingMs)
                                else if (en) "End of track" else "Конец трека",
                                color = accent,
                                fontSize = 24.sp,
                                fontWeight = FontWeight.ExtraBold
                            )
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(Color(0xFFF87171).copy(alpha = 0.16f))
                                .border(0.7.dp, Color(0xFFF87171).copy(alpha = 0.45f), RoundedCornerShape(50))
                                .clickable {
                                    Haptics.snap(ctx, view)
                                    onCancel()
                                    onDismiss()
                                }
                                .padding(horizontal = 14.dp, vertical = 8.dp)
                        ) {
                            Text(
                                if (en) "Turn off" else "Отключить",
                                color = Color(0xFFF87171),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    if (timer.mode == SleepTimerMode.COUNTDOWN) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(5, 15).forEach { delta ->
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(Color.White.copy(alpha = 0.08f))
                                        .clickable {
                                            Haptics.tick(ctx, view)
                                            onAddMinutes(delta)
                                        }
                                        .padding(vertical = 7.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        if (en) "+$delta min" else "+$delta мин",
                                        color = Color.White.copy(alpha = 0.92f),
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                listOf(15, 30, 60).forEach { mins ->
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color.White.copy(alpha = 0.06f))
                            .border(0.7.dp, Color.White.copy(alpha = 0.11f), RoundedCornerShape(14.dp))
                            .clickable {
                                Haptics.snap(ctx, view)
                                onSetMinutes(mins)
                                onDismiss()
                            }
                            .padding(vertical = 14.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text("$mins", color = accent, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold)
                        Text(
                            if (en) "min" else "мин",
                            color = Color.White.copy(alpha = 0.70f),
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(5, 10, 45, 90).forEach { mins ->
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color.White.copy(alpha = 0.045f))
                            .border(0.5.dp, Color.White.copy(alpha = 0.09f), RoundedCornerShape(10.dp))
                            .clickable {
                                Haptics.snap(ctx, view)
                                onSetMinutes(mins)
                                onDismiss()
                            }
                            .padding(vertical = 9.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            if (en) "${mins}m" else "$mins м",
                            color = Color.White.copy(alpha = 0.84f),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }

            val endSel = timer.mode == SleepTimerMode.END_OF_TRACK
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (endSel) accent.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.055f))
                    .border(
                        0.8.dp,
                        if (endSel) accent.copy(alpha = 0.55f) else Color.White.copy(alpha = 0.11f),
                        RoundedCornerShape(14.dp)
                    )
                    .clickable(enabled = hasCurrentTrack) {
                        Haptics.snap(ctx, view)
                        onSetEndOfTrack()
                        onDismiss()
                    }
                    .padding(horizontal = 14.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(accent.copy(alpha = 0.15f)),
                    contentAlignment = Alignment.Center
                ) { IconMusicNote(accent, 17.dp) }
                Column(Modifier.weight(1f)) {
                    Text(
                        if (en) "End of current track" else "До конца трека",
                        color = if (hasCurrentTrack) Color.White else Color.White.copy(alpha = 0.42f),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        if (en) "Fades out smoothly on the last 10s, no auto-mix"
                        else "Мягко затухнет в конце без перехода на следующий",
                        color = Color.White.copy(alpha = 0.56f),
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (endSel) IconCheck(accent, 16.dp)
            }
        }
    }
}
