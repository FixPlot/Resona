package com.aidj.app

import android.app.Activity
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private data class QuickMoodChip(
    val icon: MoodIcon,
    val labelRu: String,
    val labelEn: String,
    val promptRu: String,
    val promptEn: String
)

private val QUICK_MOODS = listOf(
    QuickMoodChip(MoodIcon.MOON, "Ночной чилл", "Night Chill", "Спокойная ночная атмосфера, мягкий чилловый вайб", "Calm late-night atmosphere, smooth chill vibe"),
    QuickMoodChip(MoodIcon.BOLT, "DnB / 170+", "DnB / 170+", "Быстрый энергичный драм-н-бэйс и басовый драйв 170+ BPM", "Fast energetic drum and bass and bass drive 170+ BPM"),
    QuickMoodChip(MoodIcon.CODE, "Фокус и код", "Focus Flow", "Ровный ритмичный фон для кодинга и фокуса без перегруза", "Steady rhythmic flow for coding and deep focus"),
    QuickMoodChip(MoodIcon.STAR, "Мои топы", "My Top Hits", "Мои любимые треки и главные артисты из ListenBrainz", "My favorite tracks and top artists from ListenBrainz"),
    QuickMoodChip(MoodIcon.PULSE, "Драйв и бас", "High Energy", "Мощные энергичные треки с качающим басом", "High-energy bangers with punchy bass and drive"),
    QuickMoodChip(MoodIcon.DICE, "Удиви меня", "Surprise Me", "Неожиданная смена стиля, удиви меня чем-то свежим из библиотеки", "Unexpected genre shift, surprise me with something fresh from my library")
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DjRequestModalSheet(
    st: DjUiState,
    accent: Color,
    onSubmit: (String) -> Unit,
    onClearMood: () -> Unit,
    onSummonDj: () -> Unit,
    onOpenAiSettings: () -> Unit,
    onOpenRadioSettings: () -> Unit = onOpenAiSettings,
    onDismiss: () -> Unit
) {
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    val view = LocalView.current
    val aiCfg by AiDjStore.config.collectAsState()
    var input by remember { mutableStateOf("") }
    val history = remember { DjRequestEngine.loadHistory(ctx) }

    fun send(text: String) {
        val clean = text.trim(); if (clean.isEmpty()) return
        Haptics.snap(ctx, view); onSubmit(clean)
    }

    val voiceLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            val spoken = res.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.trim().orEmpty()
            if (spoken.isNotEmpty()) { input = spoken; send(spoken) }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Color(0xFF11141D),
        contentColor = Color.White
    ) {
        BindWindowVolumeKeys(accent = accent)
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).imePadding().navigationBarsPadding()
                .padding(horizontal = 20.dp).padding(bottom = 18.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                Box(Modifier.size(32.dp).clip(CircleShape).background(accent.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
                    IconSparkle(accent, 18.dp)
                }
                Column(Modifier.weight(1f)) {
                    Text(if (en) "Ask AI DJ" else "Запрос для AI DJ", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Text(
                        if (aiCfg.effectiveDjKey.isNotBlank()) {
                            if (en) "Curates from your ${st.tracksCount} tracks & introduces the set"
                            else "Соберёт волну из твоих ${st.tracksCount} треков и объявит в эфире"
                        } else {
                            if (en) "Offline smart filter (add Gemini key for AI curation & voice)"
                            else "Локальный фильтр (добавь ключ Gemini для AI-подбора и голоса)"
                        },
                        color = Color.White.copy(alpha = 0.56f), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
            }

            if (st.activeMoodLabel.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                        .background(accent.copy(alpha = 0.14f))
                        .border(0.7.dp, accent.copy(alpha = 0.42f), RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        (if (en) "Active wave: " else "Активная волна: ") + st.activeMoodLabel,
                        color = accent, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(end = 8.dp)
                    )
                    Text(
                        if (en) "Reset" else "Сбросить",
                        color = Color.White.copy(alpha = 0.88f), fontSize = 11.5.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(Color.White.copy(alpha = 0.10f))
                            .clickable { Haptics.tick(ctx, view); onClearMood(); onDismiss() }
                            .padding(horizontal = 9.dp, vertical = 4.dp)
                    )
                }
            }

            Spacer(Modifier.height(10.dp))
            RadioSheetCard(st = st, accent = accent, onOpenRadioSettings = onOpenRadioSettings, onCloseSheet = onDismiss)
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = input, onValueChange = { input = it },
                    placeholder = { Text(if (en) "Mood, artist, BPM or activity..." else "Вайб, артист, BPM или занятие...", color = Color.White.copy(alpha = 0.42f), fontSize = 13.5.sp) },
                    singleLine = true, shape = RoundedCornerShape(14.dp),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { send(input) }),
                    trailingIcon = { if (input.isNotEmpty()) IconButton(onClick = { input = "" }) { IconClose(Color.White.copy(alpha = 0.65f), 15.dp) } },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = accent, unfocusedBorderColor = Color.White.copy(alpha = 0.18f),
                        focusedTextColor = Color.White, unfocusedTextColor = Color.White, cursorColor = accent,
                        focusedContainerColor = Color.White.copy(alpha = 0.06f), unfocusedContainerColor = Color.White.copy(alpha = 0.04f)
                    ),
                    modifier = Modifier.weight(1f)
                )
                Box(
                    Modifier.size(50.dp).clip(RoundedCornerShape(14.dp))
                        .background(accent.copy(alpha = 0.16f))
                        .border(0.7.dp, accent.copy(alpha = 0.42f), RoundedCornerShape(14.dp))
                        .clickable {
                            Haptics.tick(ctx, view)
                            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                putExtra(RecognizerIntent.EXTRA_LANGUAGE, if (aiCfg.language == DjLanguage.RU) "ru-RU" else "en-US")
                                putExtra(RecognizerIntent.EXTRA_PROMPT, if (en) "Tell AI DJ what to play..." else "Скажи диджею, что поставить...")
                            }
                            runCatching { voiceLauncher.launch(intent) }.onFailure {
                                AppToast.show(if (en) "Voice input unavailable" else "Голосовой ввод недоступен", isError = true)
                            }
                        },
                    contentAlignment = Alignment.Center
                ) { IconMic(accent, 21.dp) }
            }

            Spacer(Modifier.height(12.dp))
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                QUICK_MOODS.forEach { chip ->
                    Row(
                        modifier = Modifier.clip(RoundedCornerShape(50))
                            .background(Color.White.copy(alpha = 0.07f))
                            .border(0.6.dp, Color.White.copy(alpha = 0.11f), RoundedCornerShape(50))
                            .clickable { send(if (en) chip.promptEn else chip.promptRu) }
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        IconMood(chip.icon, accent, 14.dp)
                        Text(if (en) chip.labelEn else chip.labelRu, color = Color.White.copy(alpha = 0.90f), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }

            if (history.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                Text(if (en) "Recent requests" else "Недавние запросы", color = Color.White.copy(alpha = 0.50f), fontSize = 11.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(6.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(7.dp), modifier = Modifier.fillMaxWidth()) {
                    items(history, key = { it }) { item ->
                        Box(
                            Modifier.clip(RoundedCornerShape(10.dp)).background(Color.White.copy(alpha = 0.045f))
                                .border(0.5.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(10.dp))
                                .clickable { send(item) }.padding(horizontal = 10.dp, vertical = 6.dp)
                        ) { Text(item, color = Color.White.copy(alpha = 0.78f), fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    onClick = {
                        Haptics.tick(ctx, view)
                        if (aiCfg.enabled && aiCfg.effectiveDjKey.isNotBlank()) onSummonDj() else onOpenAiSettings()
                    },
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp)
                ) {
                    Text(
                        if (aiCfg.enabled && aiCfg.effectiveDjKey.isNotBlank()) (if (en) "Drop in now" else "Слово в эфир") else (if (en) "AI DJ setup" else "Настроить DJ"),
                        color = Color.White.copy(alpha = 0.88f), fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1
                    )
                }
                Button(
                    onClick = { send(input) }, enabled = input.isNotBlank(),
                    modifier = Modifier.weight(1.25f),
                    colors = ButtonDefaults.buttonColors(containerColor = accent),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)
                ) {
                    Text(if (en) "Launch wave" else "Запустить волну", color = Color(0xFF0A0B0F), fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                }
            }
        }
    }
}
