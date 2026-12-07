package com.aidj.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

fun formatSleepBadge(timer: SleepTimerState): String = when (timer.mode) {
    SleepTimerMode.AT_TIME -> {
        if (timer.remainingMs in 1L..300_000L) {
            val sec = ((timer.remainingMs + 999L) / 1000L).coerceAtLeast(0L)
            "${sec / 60}:${(sec % 60).toString().padStart(2, '0')}"
        } else if (timer.targetClockMs > 0L) {
            SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(timer.targetClockMs))
        } else "TIME"
    }
    SleepTimerMode.END_OF_PLAYLIST, SleepTimerMode.END_OF_QUEUE -> {
        if (timer.tracksLeft > 1) "${timer.tracksLeft}t"
        else {
            val sec = ((timer.remainingMs + 999L) / 1000L).coerceAtLeast(0L)
            if (sec > 0L) "${sec / 60}:${(sec % 60).toString().padStart(2, '0')}" else "END"
        }
    }
    SleepTimerMode.END_OF_TRACK -> {
        if (timer.remainingMs <= 0L) "END"
        else {
            val sec = ((timer.remainingMs + 999L) / 1000L).coerceAtLeast(0L)
            "${sec / 60}:${(sec % 60).toString().padStart(2, '0')}"
        }
    }
    else -> {
        val totalSec = ((timer.remainingMs + 999L) / 1000L).coerceAtLeast(0L)
        val mins = totalSec / 60L
        val secs = totalSec % 60L
        if (mins >= 60L) "${mins / 60}h${(mins % 60).toString().padStart(2, '0')}" else "$mins:${secs.toString().padStart(2, '0')}"
    }
}

private fun formatSleepClock(ms: Long): String {
    val totalSec = ((ms + 999L) / 1000L).coerceAtLeast(0L)
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0L) "$h:${m.toString().padStart(2, '0')}:${s.toString().padStart(2, '0')}"
    else "$m:${s.toString().padStart(2, '0')}"
}

private fun formatShortDuration(ms: Long, en: Boolean): String {
    val mins = ((ms + 30_000L) / 60_000L).coerceAtLeast(1L)
    val h = mins / 60L
    val m = mins % 60L
    return when {
        h > 0L && m > 0L -> if (en) "${h}h ${m}m" else "${h} ч ${m} мин"
        h > 0L -> if (en) "${h}h" else "${h} ч"
        else -> if (en) "${m}m" else "${m} мин"
    }
}

@Composable
private fun IconElapsedPie(tint: Color, size: Dp = 19.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val h = this.size.height; val sw = w * 0.095f
        drawCircle(tint, w * 0.37f, Offset(w * 0.5f, h * 0.5f), style = Stroke(sw))
        drawArc(
            color = tint,
            startAngle = -90f,
            sweepAngle = 145f,
            useCenter = true,
            topLeft = Offset(w * 0.21f, h * 0.21f),
            size = Size(w * 0.58f, h * 0.58f)
        )
    }
}

@Composable
private fun IconQueueEnd(tint: Color, size: Dp = 19.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val h = this.size.height; val sw = w * 0.10f
        drawLine(tint, Offset(w * 0.18f, h * 0.24f), Offset(w * 0.82f, h * 0.24f), sw, StrokeCap.Round)
        drawLine(tint, Offset(w * 0.18f, h * 0.46f), Offset(w * 0.82f, h * 0.46f), sw, StrokeCap.Round)
        drawLine(tint, Offset(w * 0.18f, h * 0.68f), Offset(w * 0.56f, h * 0.68f), sw, StrokeCap.Round)
        drawCircle(tint, w * 0.11f, Offset(w * 0.76f, h * 0.72f))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SleepTimerModalSheet(
    timer: SleepTimerState,
    hasCurrentTrack: Boolean,
    playlistLabel: String,
    playlistTracksLeft: Int,
    queueTracksLeft: Int,
    accent: Color,
    onSetAtTime: (hour: Int, minute: Int) -> Unit,
    onSetMinutes: (Int) -> Unit,
    onAddMinutes: (Int) -> Unit,
    onSetEndOfTrack: () -> Unit,
    onSetEndOfPlaylist: () -> Unit,
    onSetEndOfQueue: () -> Unit,
    onCancel: () -> Unit,
    onDismiss: () -> Unit
) {
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    val view = LocalView.current
    val keyboard = LocalSoftwareKeyboardController.current

    var selectedMode by remember(timer.mode) {
        mutableStateOf(if (timer.isActive) timer.mode else SleepTimerMode.COUNTDOWN)
    }

    val initClock = remember(timer.targetClockMs) {
        val cal = Calendar.getInstance()
        if (timer.mode == SleepTimerMode.AT_TIME && timer.targetClockMs > 0L) {
            cal.timeInMillis = timer.targetClockMs
        } else {
            cal.add(Calendar.MINUTE, 30)
            val m = cal.get(Calendar.MINUTE)
            val rounded = ((m + 4) / 5) * 5
            if (rounded >= 60) {
                cal.add(Calendar.HOUR_OF_DAY, 1)
                cal.set(Calendar.MINUTE, 0)
            } else {
                cal.set(Calendar.MINUTE, rounded)
            }
        }
        cal.get(Calendar.HOUR_OF_DAY) to cal.get(Calendar.MINUTE)
    }
    var targetHourText by remember { mutableStateOf(String.format(Locale.US, "%02d", initClock.first)) }
    var targetMinText by remember { mutableStateOf(String.format(Locale.US, "%02d", initClock.second)) }
    val parsedTargetHour = (targetHourText.toIntOrNull() ?: 0).coerceIn(0, 23)
    val parsedTargetMin = (targetMinText.toIntOrNull() ?: 0).coerceIn(0, 59)

    val initElapsedMins = remember(timer.mode, timer.remainingMs) {
        if (timer.mode == SleepTimerMode.COUNTDOWN && timer.remainingMs > 0L) {
            ((timer.remainingMs + 59_999L) / 60_000L).toInt().coerceIn(1, 1440)
        } else 30
    }
    var durHourText by remember { mutableStateOf((initElapsedMins / 60).toString()) }
    var durMinText by remember { mutableStateOf(String.format(Locale.US, "%02d", initElapsedMins % 60)) }
    val totalDurMins = ((durHourText.toIntOrNull() ?: 0) * 60 + (durMinText.toIntOrNull() ?: 0)).coerceIn(0, 1440)

    val clockHourFocus = remember { FocusRequester() }
    val clockMinFocus = remember { FocusRequester() }
    val durHourFocus = remember { FocusRequester() }
    val durMinFocus = remember { FocusRequester() }

    fun startSelected() {
        keyboard?.hide()
        when (selectedMode) {
            SleepTimerMode.AT_TIME -> onSetAtTime(parsedTargetHour, parsedTargetMin)
            SleepTimerMode.COUNTDOWN -> onSetMinutes(totalDurMins.coerceAtLeast(1))
            SleepTimerMode.END_OF_TRACK -> onSetEndOfTrack()
            SleepTimerMode.END_OF_PLAYLIST -> onSetEndOfPlaylist()
            SleepTimerMode.END_OF_QUEUE -> onSetEndOfQueue()
            SleepTimerMode.OFF -> onCancel()
        }
        onDismiss()
    }

    ModalBottomSheet(
        onDismissRequest = { keyboard?.hide(); onDismiss() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Color(0xFF11141D),
        contentColor = Color.White
    ) {
        BindWindowVolumeKeys(accent = accent)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    Modifier.size(34.dp).clip(CircleShape).background(accent.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center
                ) { IconClock(accent, 18.dp) }
                Column(Modifier.weight(1f)) {
                    Text(
                        if (en) "Suspend playback:" else "Остановить воспроизведение:",
                        color = accent,
                        fontSize = 17.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        if (en) "Smooth 10s fade-out before pausing" else "Плавное 10-сек затухание перед паузой",
                        color = Color.White.copy(alpha = 0.54f),
                        fontSize = 11.5.sp
                    )
                }
            }

            // Active status banner if timer is currently running
            AnimatedVisibility(visible = timer.isActive) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(accent.copy(alpha = 0.12f))
                        .border(0.8.dp, accent.copy(alpha = 0.44f), RoundedCornerShape(14.dp))
                        .padding(horizontal = 14.dp, vertical = 11.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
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
                                    timer.mode == SleepTimerMode.AT_TIME -> {
                                        val hhmm = if (timer.targetClockMs > 0L) SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(timer.targetClockMs)) else ""
                                        if (en) "Stops at $hhmm" else "Пауза в $hhmm"
                                    }
                                    timer.mode == SleepTimerMode.END_OF_TRACK -> if (en) "At end of track" else "В конце трека"
                                    timer.mode == SleepTimerMode.END_OF_PLAYLIST -> if (en) "End of playlist (${timer.tracksLeft} left)" else "Конец плейлиста (ост. ${timer.tracksLeft})"
                                    timer.mode == SleepTimerMode.END_OF_QUEUE -> if (en) "End of queue (${timer.tracksLeft} left)" else "Конец очереди (ост. ${timer.tracksLeft})"
                                    else -> if (en) "Time remaining" else "Осталось до паузы"
                                },
                                color = Color.White.copy(alpha = 0.72f),
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                if (timer.remainingMs > 0L) formatSleepClock(timer.remainingMs)
                                else if (en) "Active" else "Активен",
                                color = accent,
                                fontSize = 22.sp,
                                fontWeight = FontWeight.ExtraBold
                            )
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(Color(0xFFF87171).copy(alpha = 0.16f))
                                .border(0.7.dp, Color(0xFFF87171).copy(alpha = 0.45f), RoundedCornerShape(50))
                                .clickable { Haptics.snap(ctx, view); keyboard?.hide(); onCancel(); onDismiss() }
                                .padding(horizontal = 14.dp, vertical = 7.dp)
                        ) {
                            Text(if (en) "Turn off" else "Выключить", color = Color(0xFFF87171), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }

                    if (timer.mode == SleepTimerMode.COUNTDOWN || timer.mode == SleepTimerMode.AT_TIME) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(5, 15, 30).forEach { delta ->
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(Color.White.copy(alpha = 0.08f))
                                        .clickable { Haptics.tick(ctx, view); onAddMinutes(delta) }
                                        .padding(vertical = 6.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(if (en) "+$delta min" else "+$delta мин", color = Color.White.copy(alpha = 0.92f), fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
            }

            // 1. At chosen time (HH:MM via keyboard)
            val chosenTimeStr = String.format(Locale.US, "%02d:%02d", parsedTargetHour, parsedTargetMin)
            SleepRadioOptionCard(
                title = if (en) "At chosen time" else "В заданное время",
                subtitle = chosenTimeStr,
                selected = selectedMode == SleepTimerMode.AT_TIME,
                accent = accent,
                icon = { IconClock(if (selectedMode == SleepTimerMode.AT_TIME) accent else Color.White.copy(alpha = 0.78f), 19.dp) },
                onSelect = { Haptics.tick(ctx, view); selectedMode = SleepTimerMode.AT_TIME }
            ) {
                Column(Modifier.fillMaxWidth().padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        TimeNumberInput(
                            label = if (en) "Hour (0–23)" else "Часы (0–23)",
                            value = targetHourText,
                            placeholder = "00",
                            maxDigits = 2,
                            accent = accent,
                            imeAction = ImeAction.Next,
                            focusRequester = clockHourFocus,
                            onImeAction = { runCatching { clockMinFocus.requestFocus() } }
                        ) { raw ->
                            targetHourText = raw.toIntOrNull()?.let { if (it > 23) "23" else raw } ?: raw
                        }
                        Text(
                            ":",
                            color = accent,
                            fontSize = 26.sp,
                            fontWeight = FontWeight.Black,
                            modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 16.dp)
                        )
                        TimeNumberInput(
                            label = if (en) "Min (0–59)" else "Минуты (0–59)",
                            value = targetMinText,
                            placeholder = "00",
                            maxDigits = 2,
                            accent = accent,
                            imeAction = ImeAction.Done,
                            focusRequester = clockMinFocus,
                            onImeAction = { Haptics.snap(ctx, view); startSelected() }
                        ) { raw ->
                            targetMinText = raw.toIntOrNull()?.let { if (it > 59) "59" else raw } ?: raw
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(
                            0 to 0 to "00:00",
                            1 to 0 to "01:00",
                            2 to 0 to "02:00",
                            3 to 0 to "03:00"
                        ).forEach { (hm, lbl) ->
                            val sel = parsedTargetHour == hm.first && parsedTargetMin == hm.second && targetHourText.isNotEmpty()
                            Box(
                                Modifier.weight(1f).clip(RoundedCornerShape(9.dp))
                                    .background(if (sel) accent else Color.White.copy(alpha = 0.07f))
                                    .clickable {
                                        Haptics.tick(ctx, view)
                                        keyboard?.hide()
                                        targetHourText = String.format(Locale.US, "%02d", hm.first)
                                        targetMinText = String.format(Locale.US, "%02d", hm.second)
                                    }
                                    .padding(vertical = 6.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(lbl, color = if (sel) Color(0xFF0A0B0F) else Color.White.copy(alpha = 0.85f), fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }

            // 2. At elapsed time (custom H + M via keyboard)
            val elapsedStr = if (totalDurMins > 0) formatShortDuration(totalDurMins * 60_000L, en) else "—"
            SleepRadioOptionCard(
                title = if (en) "At elapsed time" else "По истечении времени",
                subtitle = elapsedStr,
                selected = selectedMode == SleepTimerMode.COUNTDOWN,
                accent = accent,
                icon = { IconElapsedPie(if (selectedMode == SleepTimerMode.COUNTDOWN) accent else Color.White.copy(alpha = 0.78f), 19.dp) },
                onSelect = { Haptics.tick(ctx, view); selectedMode = SleepTimerMode.COUNTDOWN }
            ) {
                Column(Modifier.fillMaxWidth().padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        TimeNumberInput(
                            label = if (en) "Hours" else "Часы",
                            value = durHourText,
                            placeholder = "0",
                            maxDigits = 2,
                            accent = accent,
                            imeAction = ImeAction.Next,
                            focusRequester = durHourFocus,
                            onImeAction = { runCatching { durMinFocus.requestFocus() } }
                        ) { raw ->
                            durHourText = raw.toIntOrNull()?.let { if (it > 24) "24" else raw } ?: raw
                        }
                        Text(
                            ":",
                            color = accent,
                            fontSize = 26.sp,
                            fontWeight = FontWeight.Black,
                            modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 16.dp)
                        )
                        TimeNumberInput(
                            label = if (en) "Minutes" else "Минуты",
                            value = durMinText,
                            placeholder = "30",
                            maxDigits = 3,
                            accent = accent,
                            imeAction = ImeAction.Done,
                            focusRequester = durMinFocus,
                            onImeAction = {
                                if (totalDurMins >= 1) {
                                    Haptics.snap(ctx, view)
                                    startSelected()
                                } else {
                                    keyboard?.hide()
                                }
                            }
                        ) { raw ->
                            durMinText = raw
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(15, 30, 45, 60, 90, 120).forEach { mins ->
                            val sel = totalDurMins == mins
                            val lbl = when {
                                mins == 60 -> if (en) "1h" else "1ч"
                                mins == 90 -> if (en) "1.5h" else "1.5ч"
                                mins == 120 -> if (en) "2h" else "2ч"
                                else -> if (en) "${mins}m" else "${mins}м"
                            }
                            Box(
                                Modifier.weight(1f).clip(RoundedCornerShape(9.dp))
                                    .background(if (sel) accent else Color.White.copy(alpha = 0.07f))
                                    .clickable {
                                        Haptics.tick(ctx, view)
                                        keyboard?.hide()
                                        durHourText = (mins / 60).toString()
                                        durMinText = String.format(Locale.US, "%02d", mins % 60)
                                    }
                                    .padding(vertical = 6.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(lbl, color = if (sel) Color(0xFF0A0B0F) else Color.White.copy(alpha = 0.85f), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }

            // 3. At end of track
            SleepRadioOptionCard(
                title = if (en) "At end of track" else "По окончании трека",
                subtitle = if (hasCurrentTrack) (if (en) "Stops after current song" else "Остановит после текущего трека")
                else (if (en) "No active track" else "Нет активного трека"),
                selected = selectedMode == SleepTimerMode.END_OF_TRACK,
                enabled = hasCurrentTrack,
                accent = accent,
                icon = { IconMusicNote(if (selectedMode == SleepTimerMode.END_OF_TRACK) accent else Color.White.copy(alpha = 0.78f), 19.dp) },
                onSelect = { Haptics.tick(ctx, view); keyboard?.hide(); selectedMode = SleepTimerMode.END_OF_TRACK }
            )

            // 4. At end of playlist
            val plSub = when {
                !hasCurrentTrack -> if (en) "No active list" else "Нет активного списка"
                playlistLabel.isNotBlank() -> if (en) "«$playlistLabel» · $playlistTracksLeft tracks left" else "«$playlistLabel» · ост. треков: $playlistTracksLeft"
                else -> if (en) "Current list · $playlistTracksLeft tracks left" else "Текущий список · ост. треков: $playlistTracksLeft"
            }
            SleepRadioOptionCard(
                title = if (en) "At end of playlist" else "По окончании плейлиста",
                subtitle = plSub,
                selected = selectedMode == SleepTimerMode.END_OF_PLAYLIST,
                enabled = hasCurrentTrack,
                accent = accent,
                icon = { IconOrderList(if (selectedMode == SleepTimerMode.END_OF_PLAYLIST) accent else Color.White.copy(alpha = 0.78f), 19.dp) },
                onSelect = { Haptics.tick(ctx, view); keyboard?.hide(); selectedMode = SleepTimerMode.END_OF_PLAYLIST }
            )

            // 5. At end of queue
            SleepRadioOptionCard(
                title = if (en) "At end of queue" else "По окончании очереди",
                subtitle = if (hasCurrentTrack) (if (en) "$queueTracksLeft tracks remaining in queue" else "Осталось треков в очереди: $queueTracksLeft")
                else (if (en) "Queue is empty" else "Очередь пуста"),
                selected = selectedMode == SleepTimerMode.END_OF_QUEUE,
                enabled = hasCurrentTrack,
                accent = accent,
                icon = { IconQueueEnd(if (selectedMode == SleepTimerMode.END_OF_QUEUE) accent else Color.White.copy(alpha = 0.78f), 19.dp) },
                onSelect = { Haptics.tick(ctx, view); keyboard?.hide(); selectedMode = SleepTimerMode.END_OF_QUEUE }
            )

            Text(
                text = if (!timer.isActive) {
                    if (en) "Sleep timer is switched off" else "Таймер сна выключен"
                } else {
                    if (en) "Timer is active · tap Update to apply" else "Таймер активен · нажми «Обновить» для изменений"
                },
                color = Color.White.copy(alpha = 0.56f),
                fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
            )

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    onClick = { Haptics.tick(ctx, view); keyboard?.hide(); onDismiss() },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(0.9f).height(46.dp)
                ) { Text(if (en) "Cancel" else "Отмена", color = Color.White.copy(alpha = 0.85f), fontWeight = FontWeight.SemiBold) }

                val canStart = when (selectedMode) {
                    SleepTimerMode.COUNTDOWN -> totalDurMins >= 1
                    SleepTimerMode.AT_TIME -> targetHourText.isNotEmpty() || targetMinText.isNotEmpty()
                    else -> hasCurrentTrack
                }
                Button(
                    onClick = { Haptics.snap(ctx, view); startSelected() },
                    enabled = canStart,
                    colors = ButtonDefaults.buttonColors(containerColor = accent),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1.25f).height(46.dp)
                ) {
                    Text(
                        if (timer.isActive) (if (en) "Update" else "Обновить") else (if (en) "Start" else "Старт"),
                        color = Color(0xFF0A0B0F),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

@Composable
private fun SleepRadioOptionCard(
    title: String,
    subtitle: String,
    selected: Boolean,
    accent: Color,
    enabled: Boolean = true,
    icon: @Composable () -> Unit,
    onSelect: () -> Unit,
    expandedContent: (@Composable () -> Unit)? = null
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) accent.copy(alpha = 0.11f) else Color.White.copy(alpha = 0.042f))
            .border(
                width = if (selected) 0.9.dp else 0.6.dp,
                color = if (selected) accent.copy(alpha = 0.50f) else Color.White.copy(alpha = 0.09f),
                shape = RoundedCornerShape(14.dp)
            )
            .clickable(enabled = enabled) { onSelect() }
            .padding(horizontal = 13.dp, vertical = 11.dp)
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) { icon() }
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    color = if (enabled) Color.White else Color.White.copy(alpha = 0.38f),
                    fontSize = 14.sp,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    subtitle,
                    color = if (selected) accent else Color.White.copy(alpha = if (enabled) 0.54f else 0.30f),
                    fontSize = 11.5.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Box(
                modifier = Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .border(
                        width = 2.dp,
                        color = if (selected) accent else Color.White.copy(alpha = if (enabled) 0.36f else 0.18f),
                        shape = CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                if (selected) {
                    Box(Modifier.size(11.dp).clip(CircleShape).background(accent))
                }
            }
        }

        if (expandedContent != null) {
            AnimatedVisibility(
                visible = selected,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                expandedContent()
            }
        }
    }
}

@Composable
private fun TimeNumberInput(
    label: String,
    value: String,
    placeholder: String,
    maxDigits: Int,
    accent: Color,
    imeAction: ImeAction,
    focusRequester: FocusRequester,
    onImeAction: () -> Unit,
    onValueChange: (String) -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    var tfv by remember { mutableStateOf(TextFieldValue(value, TextRange(value.length))) }

    LaunchedEffect(value) {
        if (value != tfv.text) {
            tfv = TextFieldValue(value, TextRange(value.length))
        }
    }

    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(label, color = Color.White.copy(alpha = 0.54f), fontSize = 10.5.sp, fontWeight = FontWeight.Medium)
        Box(
            modifier = Modifier
                .width(96.dp)
                .height(48.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(if (focused) accent.copy(alpha = 0.14f) else Color.White.copy(alpha = 0.06f))
                .border(
                    width = if (focused) 1.3.dp else 0.7.dp,
                    color = if (focused) accent else Color.White.copy(alpha = 0.15f),
                    shape = RoundedCornerShape(12.dp)
                ),
            contentAlignment = Alignment.Center
        ) {
            BasicTextField(
                value = tfv,
                onValueChange = { next ->
                    val digits = next.text.filter(Char::isDigit).take(maxDigits)
                    tfv = if (digits != next.text) TextFieldValue(digits, TextRange(digits.length)) else next
                    onValueChange(digits)
                },
                singleLine = true,
                textStyle = TextStyle(
                    color = accent,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.ExtraBold,
                    textAlign = TextAlign.Center
                ),
                cursorBrush = SolidColor(accent),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Number,
                    imeAction = imeAction
                ),
                keyboardActions = KeyboardActions(
                    onNext = { onImeAction() },
                    onDone = { onImeAction() }
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester)
                    .onFocusChanged { st ->
                        focused = st.isFocused
                        if (st.isFocused && tfv.text.isNotEmpty()) {
                            tfv = tfv.copy(selection = TextRange(0, tfv.text.length))
                        }
                    },
                decorationBox = { inner ->
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        if (tfv.text.isEmpty()) {
                            Text(
                                placeholder,
                                color = Color.White.copy(alpha = 0.25f),
                                fontSize = 22.sp,
                                fontWeight = FontWeight.ExtraBold,
                                textAlign = TextAlign.Center
                            )
                        }
                        inner()
                    }
                }
            )
        }
    }
}
