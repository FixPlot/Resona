package com.aidj.app

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private enum class LyricsSettingsTab { TRANSLATION, PROVIDERS, INTERFACE, CACHE }

@Composable
internal fun LyricsSettingsPanel(st: DjUiState, theme: ThemeConfig, accent: Color) {
    val s = LocalStrings.current
    val en = s.isEn
    val ctx = LocalContext.current
    val view = LocalView.current
    val trCfg by LyricsTranslateStore.config.collectAsState()
    val resolvedSlot = remember(trCfg) { LyricsTranslateStore.resolveSlot(trCfg.provider) }
    var activeTab by remember { mutableStateOf(LyricsSettingsTab.PROVIDERS) }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // Master Translation banner (like Spicy Lyric Translator sidebar switch)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(if (trCfg.autoTranslate) accent.copy(alpha = 0.12f) else Color.White.copy(alpha = 0.045f))
                .border(
                    0.7.dp,
                    if (trCfg.autoTranslate) accent.copy(alpha = 0.45f) else Color.White.copy(alpha = 0.09f),
                    RoundedCornerShape(14.dp)
                )
                .padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f).padding(end = 8.dp)
            ) {
                Box(
                    Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(accent.copy(alpha = if (trCfg.autoTranslate) 0.22f else 0.12f)),
                    contentAlignment = Alignment.Center
                ) { IconTranslate(accent, 18.dp) }
                Column(Modifier.weight(1f)) {
                    Text(
                        if (trCfg.autoTranslate) (if (en) "Auto-translation on" else "Автоперевод включён")
                        else (if (en) "Auto-translation off" else "Автоперевод выключен"),
                        color = Color.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val langOpt = TranslateLangCatalog.byCode(trCfg.targetLang)
                    val sub = buildString {
                        append(trCfg.provider.title)
                        if (trCfg.provider.isAi) append(" · " + FetchedModelItem.formatModelId(resolvedSlot.model))
                        append(" · " + (if (en) langOpt.labelEn else langOpt.labelRu))
                    }
                    Text(
                        sub,
                        color = if (trCfg.autoTranslate) accent else Color.White.copy(alpha = 0.56f),
                        fontSize = 11.sp,
                        fontWeight = if (trCfg.autoTranslate) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Switch(
                checked = trCfg.autoTranslate,
                onCheckedChange = { on ->
                    Haptics.tick(ctx, view)
                    LyricsTranslateStore.update { it.copy(autoTranslate = on) }
                },
                colors = SwitchDefaults.colors(checkedTrackColor = accent, checkedThumbColor = Color(0xFF0A0B0F))
            )
        }

        // 4 Tabs matching Spicy Lyric Translator
        SegmentedChoice(
            options = listOf(
                LyricsSettingsTab.TRANSLATION to (if (en) "Translation" else "Перевод"),
                LyricsSettingsTab.PROVIDERS to (if (en) "Providers" else "Провайдеры"),
                LyricsSettingsTab.INTERFACE to (if (en) "Interface" else "Вид"),
                LyricsSettingsTab.CACHE to (if (en) "Cache" else "Кэш")
            ),
            selected = activeTab,
            accent = accent
        ) { t ->
            Haptics.tick(ctx, view)
            activeTab = t
        }

        AnimatedContent(
            targetState = activeTab,
            transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(110)) },
            label = "lyricsSettingsTab"
        ) { tab ->
            when (tab) {
                LyricsSettingsTab.TRANSLATION -> LyricsTranslationTab(trCfg, accent)
                LyricsSettingsTab.PROVIDERS -> LyricsProvidersTab(trCfg, accent)
                LyricsSettingsTab.INTERFACE -> LyricsInterfaceTab(theme, trCfg, accent)
                LyricsSettingsTab.CACHE -> LyricsCacheTab(st, accent)
            }
        }
    }
}

@Composable
private fun LyrCard(title: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Color.White.copy(alpha = 0.045f))
            .border(0.6.dp, Color.White.copy(alpha = 0.09f), RoundedCornerShape(14.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (!title.isNullOrBlank()) {
            Text(
                text = title.uppercase(Locale.getDefault()),
                color = Color.White.copy(alpha = 0.46f),
                fontSize = 10.5.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.9.sp
            )
        }
        content()
    }
}

@Composable
private fun LyricsTranslationTab(cfg: LyricsTranslateConfig, accent: Color) {
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    val view = LocalView.current
    var showCustomPrompt by remember { mutableStateOf(cfg.customPrompt.isNotBlank()) }

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = accent,
        unfocusedBorderColor = Color.White.copy(alpha = 0.18f),
        focusedTextColor = Color.White,
        unfocusedTextColor = Color.White,
        cursorColor = accent,
        focusedContainerColor = Color.White.copy(alpha = 0.05f),
        unfocusedContainerColor = Color.White.copy(alpha = 0.03f)
    )

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        LyrCard(if (en) "Language & Display" else "Язык и отображение") {
            SectionLabel(if (en) "Target language" else "Язык перевода")
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(TranslateLangCatalog.options, key = { it.code }) { opt ->
                    val sel = cfg.targetLang.equals(opt.code, true)
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(50))
                            .background(if (sel) accent else Color.White.copy(alpha = 0.08f))
                            .clickable {
                                Haptics.tick(ctx, view)
                                LyricsTranslateStore.update { it.copy(targetLang = opt.code) }
                            }
                            .padding(horizontal = 12.dp, vertical = 7.dp)
                    ) {
                        Text(
                            if (en) opt.labelEn else opt.labelRu,
                            color = if (sel) Color(0xFF0A0B0F) else Color.White.copy(alpha = 0.86f),
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            Spacer(Modifier.height(2.dp))
            SectionLabel(if (en) "Translation layout" else "Расположение перевода")
            SegmentedChoice(
                options = listOf(
                    TranslateDisplayMode.BELOW to (if (en) "Below original" else "Под оригиналом"),
                    TranslateDisplayMode.REPLACE to (if (en) "Replace original" else "Заменить оригинал")
                ),
                selected = cfg.displayMode,
                accent = accent
            ) { m ->
                Haptics.tick(ctx, view)
                LyricsTranslateStore.update { it.copy(displayMode = m) }
            }
            Text(
                if (cfg.displayMode == TranslateDisplayMode.BELOW) {
                    if (en) "Shows original lyrics with translation line underneath"
                    else "Показывает оригинал и строку перевода сразу под ним"
                } else {
                    if (en) "Replaces main lyric lines with translated text"
                    else "Показывает перевод вместо основных строк текста"
                },
                color = Color.White.copy(alpha = 0.52f),
                fontSize = 11.sp
            )
        }

        if (cfg.provider.isAi) {
            LyrCard(if (en) "AI Translation Options" else "Параметры AI-перевода") {
                SectionLabel(if (en) "Translation style" else "Стиль перевода")
                SegmentedChoice(
                    options = listOf(
                        TranslateStyle.NATURAL to (if (en) "Natural" else "Живой"),
                        TranslateStyle.POETIC to (if (en) "Poetic" else "Поэтичный"),
                        TranslateStyle.LITERAL to (if (en) "Literal" else "Точный")
                    ),
                    selected = cfg.style,
                    accent = accent
                ) { st ->
                    Haptics.tick(ctx, view)
                    LyricsTranslateStore.update { it.copy(style = st) }
                }

                SectionLabel(if (en) "Singer voice gender" else "Род / голос (AI)")
                SegmentedChoice(
                    options = listOf(
                        TranslateGender.AUTO to (if (en) "Auto" else "Авто"),
                        TranslateGender.FEMALE to (if (en) "Female" else "Женский"),
                        TranslateGender.MALE to (if (en) "Male" else "Мужской")
                    ),
                    selected = cfg.voiceGender,
                    accent = accent
                ) { g ->
                    Haptics.tick(ctx, view)
                    LyricsTranslateStore.update { it.copy(voiceGender = g) }
                }
                Text(
                    if (en) "Auto detects singer/character & duet gender from artist names and lore"
                    else "Авто определяет род исполнителя, персонажа и дуэта по артисту и контексту",
                    color = Color.White.copy(alpha = 0.50f),
                    fontSize = 10.5.sp
                )

                ToggleRow(
                    if (en) "Word-by-word breakdown" else "Пословный разбор под строкой",
                    if (en) "Phrase gloss cards under the active line" else "Карточки оригинал / перевод под активной строкой",
                    cfg.wordBreakdown,
                    accent
                ) { v ->
                    LyricsTranslateStore.update { it.copy(wordBreakdown = v) }
                    ThemeStore.update { it.copy(lyricsWordBreakdown = v) }
                }

                Text(
                    if (showCustomPrompt) (if (en) "▾ Hide custom prompt instruction" else "▾ Скрыть свою инструкцию")
                    else (if (en) "▸ Custom AI instruction (optional)" else "▸ Своя инструкция для AI (необяз.)"),
                    color = Color.White.copy(alpha = 0.60f),
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clickable { showCustomPrompt = !showCustomPrompt }
                        .padding(vertical = 2.dp)
                )
                AnimatedVisibility(visible = showCustomPrompt) {
                    OutlinedTextField(
                        value = cfg.customPrompt,
                        onValueChange = { v -> LyricsTranslateStore.update { it.copy(customPrompt = v) } },
                        label = { Text(if (en) "Extra translation rule" else "Дополнительное правило", fontSize = 12.sp) },
                        placeholder = {
                            Text(
                                if (en) "e.g. Keep slang and informal tone"
                                else "Напр.: Сохраняй сленг и разговорный стиль",
                                color = Color.White.copy(alpha = 0.36f),
                                fontSize = 11.5.sp
                            )
                        },
                        minLines = 2,
                        maxLines = 4,
                        shape = RoundedCornerShape(12.dp),
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        } else {
            LyrCard {
                Text(
                    if (en) "Using fast machine translator (" + cfg.provider.title + "). Switch to Gemini, OpenAI, Grok or Claude in Providers for poetic style and word-by-word breakdown."
                    else "Выбран быстрый переводчик (" + cfg.provider.title + "). Для поэтичного перевода и пословного разбора выбери Gemini, OpenAI, Grok или Claude во вкладке «Провайдеры».",
                    color = Color.White.copy(alpha = 0.62f),
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp
                )
            }
        }
    }
}

@Composable
private fun LyricsProvidersTab(cfg: LyricsTranslateConfig, accent: Color) {
    val s = LocalStrings.current
    val en = s.isEn
    val ctx = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()

    val fetchedModels by LyricsTranslateStore.fetchedModels.collectAsState()
    val slot = cfg.slot(cfg.provider)
    val resolved = remember(cfg) { LyricsTranslateStore.resolveSlot(cfg.provider) }

    var showProviderDialog by remember { mutableStateOf(false) }
    var showParallelDialog by remember { mutableStateOf(false) }
    var showModelPicker by remember { mutableStateOf(false) }
    var showKey by remember { mutableStateOf(false) }
    var showCustomBase by remember(cfg.provider) { mutableStateOf(slot.baseUrl.isNotBlank()) }
    var fetchingModels by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var statusText by remember(cfg.provider) { mutableStateOf<Pair<Boolean, String>?>(null) }

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = accent,
        unfocusedBorderColor = Color.White.copy(alpha = 0.18f),
        focusedTextColor = Color.White,
        unfocusedTextColor = Color.White,
        cursorColor = accent,
        focusedContainerColor = Color.White.copy(alpha = 0.05f),
        unfocusedContainerColor = Color.White.copy(alpha = 0.03f)
    )

    fun triggerFetchModels(openPicker: Boolean) {
        if (fetchingModels || !cfg.provider.isAi) return
        val eff = LyricsTranslateStore.resolveSlot(cfg.provider)
        fetchingModels = true
        statusText = null
        scope.launch {
            val res = LyricsTranslator.fetchModels(cfg.provider, eff)
            fetchingModels = false
            res.onSuccess { list ->
                statusText = true to (if (en) ("Loaded " + list.size + " models") else ("Загружено моделей: " + list.size))
                if (openPicker) showModelPicker = true
            }.onFailure { err ->
                statusText = false to (err.message?.take(120) ?: "Error")
            }
        }
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // PROVIDER card (Translation API + Parallel Translation Requests)
        LyrCard(if (en) "Provider" else "Провайдер") {
            Text(
                if (en) "Translation API" else "Сервис перевода (API)",
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.White.copy(alpha = 0.06f))
                    .border(0.7.dp, accent.copy(alpha = 0.36f), RoundedCornerShape(12.dp))
                    .clickable { Haptics.tick(ctx, view); showProviderDialog = true }
                    .padding(horizontal = 13.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(cfg.provider.title, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    val tag = when {
                        !cfg.provider.needsKey -> if (en) "FREE" else "БЕСПЛ."
                        cfg.provider.isAi -> "AI"
                        else -> "API"
                    }
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(accent.copy(alpha = 0.18f))
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text(tag, color = accent, fontSize = 9.5.sp, fontWeight = FontWeight.ExtraBold)
                    }
                }
                IconChevronDown(accent, 16.dp)
            }

            Spacer(Modifier.height(2.dp))
            Text(
                if (en) "Parallel Translation Requests" else "Параллельные запросы перевода",
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                if (en) "Splits long songs across concurrent requests for faster translation. Lower it (or set Off) if you hit rate limits on free tiers."
                else "Делит длинные песни на несколько одновременных запросов для ускорения. Понизь (или выключи), если ловишь лимиты бесплатного тарифа.",
                color = Color.White.copy(alpha = 0.54f),
                fontSize = 11.sp,
                lineHeight = 15.sp
            )
            val parLabel = if (cfg.parallelRequests <= 1) {
                if (en) "Off (one request)" else "Выкл (один запрос)"
            } else {
                cfg.parallelRequests.toString() + (if (en) " requests" else " запроса")
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.White.copy(alpha = 0.055f))
                    .border(0.6.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(12.dp))
                    .clickable { Haptics.tick(ctx, view); showParallelDialog = true }
                    .padding(horizontal = 13.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(parLabel, color = Color.White, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                IconChevronDown(Color.White.copy(alpha = 0.72f), 16.dp)
            }
        }

        // Provider-specific configuration card
        LyrCard(cfg.provider.title) {
            if (cfg.provider == LyricsTranslateProvider.GOOGLE_TRANSLATE) {
                Text(
                    if (en) "Free built-in Google Translate endpoint. No API key required — ready out of the box."
                    else "Бесплатный Google Translate без API-ключа — работает сразу из коробки.",
                    color = Color.White.copy(alpha = 0.68f),
                    fontSize = 12.sp,
                    lineHeight = 17.sp
                )
            } else {
                // API Key row
                val keyUrl = cfg.provider.keyPageUrl()
                if (keyUrl != null) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            cfg.provider.title + " API Key",
                            color = Color.White.copy(alpha = 0.70f),
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            if (en) "Get key →" else "Получить ключ →",
                            color = accent,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.clickable {
                                runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(keyUrl))) }
                            }
                        )
                    }
                }

                val fbHint = if (slot.apiKey.isBlank() && resolved.fallbackSource.isNotEmpty()) {
                    if (en) ("Empty = reusing " + resolved.fallbackSource + " key")
                    else ("Пусто = подхватит ключ из " + resolved.fallbackSource)
                } else cfg.provider.keyHint

                OutlinedTextField(
                    value = slot.apiKey,
                    onValueChange = { v ->
                        LyricsTranslateStore.updateSlot(cfg.provider) { it.copy(apiKey = v) }
                    },
                    label = {
                        Text(
                            if (cfg.provider == LyricsTranslateProvider.LIBRE_TRANSLATE) {
                                if (en) "API Key (optional)" else "API-ключ (необяз.)"
                            } else (cfg.provider.shortLabel + " API Key"),
                            fontSize = 12.sp
                        )
                    },
                    placeholder = { Text(fbHint, color = Color.White.copy(alpha = 0.36f), fontSize = 12.sp) },
                    singleLine = true,
                    visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (slot.apiKey.isNotEmpty()) {
                                Box(
                                    Modifier
                                        .size(26.dp)
                                        .clip(CircleShape)
                                        .clickable {
                                            LyricsTranslateStore.updateSlot(cfg.provider) { it.copy(apiKey = "") }
                                            statusText = null
                                        },
                                    contentAlignment = Alignment.Center
                                ) { IconClose(Color.White.copy(alpha = 0.55f), 12.dp) }
                            }
                            Text(
                                if (showKey) s.hide else s.show,
                                color = accent,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier
                                    .clickable { showKey = !showKey }
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    },
                    shape = RoundedCornerShape(12.dp),
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth()
                )

                if (cfg.provider == LyricsTranslateProvider.DEEPL) {
                    Text(
                        if (en) "Free keys ending in :fx and Pro keys are detected automatically."
                        else "Бесплатные ключи (:fx) и Pro-ключи определяются автоматически.",
                        color = Color.White.copy(alpha = 0.50f),
                        fontSize = 11.sp
                    )
                }

                // Base URL
                if (cfg.provider == LyricsTranslateProvider.CUSTOM || cfg.provider == LyricsTranslateProvider.LIBRE_TRANSLATE) {
                    OutlinedTextField(
                        value = slot.baseUrl,
                        onValueChange = { v -> LyricsTranslateStore.updateSlot(cfg.provider) { it.copy(baseUrl = v) } },
                        label = {
                            Text(
                                if (cfg.provider == LyricsTranslateProvider.LIBRE_TRANSLATE) "LibreTranslate URL"
                                else "API Base URL (OpenAI-compatible)",
                                fontSize = 12.sp
                            )
                        },
                        placeholder = { Text(cfg.provider.defaultBaseUrl(), color = Color.White.copy(alpha = 0.35f), fontSize = 11.sp) },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (cfg.provider == LyricsTranslateProvider.CUSTOM) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(LibraryAiPresets.compatProxies, key = { it.label }) { pr ->
                                val sel = resolved.baseUrl.equals(pr.baseUrl, true)
                                Box(
                                    Modifier
                                        .clip(RoundedCornerShape(50))
                                        .background(if (sel) accent else Color.White.copy(alpha = 0.08f))
                                        .clickable {
                                            Haptics.tick(ctx, view)
                                            LyricsTranslateStore.updateSlot(cfg.provider) {
                                                it.copy(baseUrl = pr.baseUrl, model = pr.sampleModel)
                                            }
                                            statusText = null
                                        }
                                        .padding(horizontal = 10.dp, vertical = 5.dp)
                                ) {
                                    Text(
                                        pr.label,
                                        color = if (sel) Color(0xFF0A0B0F) else Color.White.copy(alpha = 0.84f),
                                        fontSize = 10.5.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
                } else {
                    Text(
                        if (showCustomBase) (if (en) "▾ Hide custom Base URL / Proxy" else "▾ Скрыть свой Base URL / Прокси")
                        else (if (en) "▸ Custom Base URL / Proxy (optional)" else "▸ Свой Base URL / Прокси (необяз.)"),
                        color = Color.White.copy(alpha = 0.56f),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clickable { showCustomBase = !showCustomBase }
                            .padding(vertical = 2.dp)
                    )
                    AnimatedVisibility(visible = showCustomBase) {
                        OutlinedTextField(
                            value = slot.baseUrl,
                            onValueChange = { v -> LyricsTranslateStore.updateSlot(cfg.provider) { it.copy(baseUrl = v) } },
                            label = { Text("Base URL", fontSize = 12.sp) },
                            placeholder = { Text(cfg.provider.defaultBaseUrl(), color = Color.White.copy(alpha = 0.35f), fontSize = 11.sp) },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            colors = fieldColors,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                // Model selector + Temperature for AI providers
                if (cfg.provider.isAi) {
                    Spacer(Modifier.height(2.dp))
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            cfg.provider.shortLabel + (if (en) " Model" else " Модель"),
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(enabled = !fetchingModels) {
                                    Haptics.tick(ctx, view)
                                    triggerFetchModels(openPicker = true)
                                }
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            if (fetchingModels) {
                                CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 1.8.dp, color = accent)
                            } else {
                                IconRefresh(accent, 13.dp)
                            }
                            Text(
                                if (fetchingModels) (if (en) "Fetching..." else "Загрузка...")
                                else if (fetchedModels.isNotEmpty()) (if (en) ("Models (" + fetchedModels.size + ")") else ("Модели (" + fetchedModels.size + ")"))
                                else (if (en) "Fetch models" else "Загрузить модели"),
                                color = accent,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    val activeModelDisplay = remember(resolved.model, fetchedModels) {
                        fetchedModels.firstOrNull { it.id.equals(resolved.model, true) }?.prettyLabel
                            ?: FetchedModelItem.formatModelId(resolved.model)
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.White.copy(alpha = 0.055f))
                            .border(0.6.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(12.dp))
                            .clickable { Haptics.tick(ctx, view); showModelPicker = true }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(
                                activeModelDisplay,
                                color = Color.White,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                resolved.model,
                                color = Color.White.copy(alpha = 0.50f),
                                fontSize = 10.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        IconChevronDown(accent, 16.dp)
                    }

                    // Temperature slider (0.0 .. maxTemp)
                    val maxT = cfg.provider.maxTemp
                    val curT = slot.temperature.coerceIn(0f, maxT)
                    Column(Modifier.fillMaxWidth().padding(top = 2.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                cfg.provider.shortLabel + (if (en) " Temperature" else " Температура"),
                                color = Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                String.format(Locale.US, "%.1f", curT),
                                color = accent,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Text(
                            if (en) ("Controls output randomness (0.0 = deterministic, " + String.format(Locale.US, "%.1f", maxT) + " = highly creative)")
                            else ("Креативность перевода (0.0 = точнее и строже, " + String.format(Locale.US, "%.1f", maxT) + " = свободнее)"),
                            color = Color.White.copy(alpha = 0.50f),
                            fontSize = 10.5.sp
                        )
                        Slider(
                            value = curT,
                            onValueChange = { v ->
                                val rounded = ((v * 10f).roundToInt() / 10f).coerceIn(0f, maxT)
                                LyricsTranslateStore.updateSlot(cfg.provider) { it.copy(temperature = rounded) }
                            },
                            valueRange = 0f..maxT,
                            colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent)
                        )
                    }
                }
            }

            // Test status
            statusText?.let { (ok, msg) ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (ok) IconCheck(Color(0xFF34D399), 14.dp)
                    Text(
                        msg,
                        color = if (ok) Color(0xFF34D399) else Color(0xFFF87171),
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        lineHeight = 15.sp
                    )
                }
            }

            // Test translation button
            Button(
                onClick = {
                    Haptics.tick(ctx, view)
                    testing = true
                    statusText = null
                    scope.launch {
                        val r = LyricsTranslator.testProvider(cfg)
                        testing = false
                        r.onSuccess { preview -> statusText = true to preview }
                            .onFailure { err -> statusText = false to (err.message?.take(120) ?: "Failed") }
                    }
                },
                enabled = !testing && resolved.isReady,
                colors = ButtonDefaults.buttonColors(containerColor = accent),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth().height(42.dp)
            ) {
                if (testing) {
                    CircularProgressIndicator(Modifier.size(15.dp), strokeWidth = 2.dp, color = Color(0xFF0A0B0F))
                    Spacer(Modifier.width(8.dp))
                    Text(if (en) "Testing..." else "Проверка...", color = Color(0xFF0A0B0F), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                } else {
                    Text(if (en) "Test translation" else "Проверить перевод", color = Color(0xFF0A0B0F), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                }
            }
        }
    }

    if (showProviderDialog) {
        AlertDialog(
            onDismissRequest = { showProviderDialog = false },
            containerColor = Color(0xFF141824),
            titleContentColor = Color.White,
            textContentColor = Color.White,
            title = { Text(if (en) "Translation API" else "Сервис перевода", fontSize = 17.sp, fontWeight = FontWeight.Bold) },
            text = {
                LazyColumn(
                    Modifier.fillMaxWidth().heightIn(max = 390.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(LyricsTranslateProvider.entries, key = { it.name }) { pr ->
                        val sel = cfg.provider == pr
                        val sub = when (pr) {
                            LyricsTranslateProvider.GOOGLE_TRANSLATE -> if (en) "Free, fast, no API key needed" else "Бесплатно, быстро, без ключа"
                            LyricsTranslateProvider.LIBRE_TRANSLATE -> if (en) "Open-source / self-hosted server" else "Open-source / свой сервер"
                            LyricsTranslateProvider.DEEPL -> if (en) "High-precision neural translator" else "Точный нейронный переводчик"
                            LyricsTranslateProvider.OPENAI -> if (en) "GPT-4.1 / GPT-4o / GPT-5" else "Модели GPT от OpenAI"
                            LyricsTranslateProvider.GEMINI -> if (en) "Google AI Studio (AIza / AQ keys)" else "Google AI Studio (ключи AIza / AQ)"
                            LyricsTranslateProvider.GROK -> if (en) "xAI Grok models" else "Модели Grok от xAI"
                            LyricsTranslateProvider.CLAUDE -> if (en) "Anthropic Claude models" else "Модели Claude от Anthropic"
                            LyricsTranslateProvider.CUSTOM -> if (en) "OpenRouter, ProxyAPI, DeepSeek, Groq..." else "OpenRouter, ProxyAPI, DeepSeek, Groq..."
                        }
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(11.dp))
                                .background(if (sel) accent.copy(alpha = 0.18f) else Color.White.copy(alpha = 0.045f))
                                .border(0.7.dp, if (sel) accent.copy(alpha = 0.55f) else Color.White.copy(alpha = 0.08f), RoundedCornerShape(11.dp))
                                .clickable {
                                    Haptics.tick(ctx, view)
                                    LyricsTranslateStore.update { it.copy(provider = pr) }
                                    showProviderDialog = false
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                                Text(pr.title, color = if (sel) accent else Color.White, fontSize = 13.5.sp, fontWeight = FontWeight.Bold)
                                Text(sub, color = Color.White.copy(alpha = 0.55f), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (sel) IconCheck(accent, 15.dp)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showProviderDialog = false }) {
                    Text(if (en) "Close" else "Закрыть", color = Color.White.copy(alpha = 0.72f))
                }
            }
        )
    }

    if (showParallelDialog) {
        AlertDialog(
            onDismissRequest = { showParallelDialog = false },
            containerColor = Color(0xFF141824),
            titleContentColor = Color.White,
            textContentColor = Color.White,
            title = { Text(if (en) "Parallel Requests" else "Параллельные запросы", fontSize = 17.sp, fontWeight = FontWeight.Bold) },
            text = {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    (1..6).forEach { n ->
                        val sel = cfg.parallelRequests == n
                        val label = if (n == 1) (if (en) "Off (one request)" else "Выкл (один запрос)")
                        else (n.toString() + (if (en) " requests" else " запроса"))
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(11.dp))
                                .background(if (sel) accent.copy(alpha = 0.18f) else Color.White.copy(alpha = 0.045f))
                                .border(0.7.dp, if (sel) accent.copy(alpha = 0.55f) else Color.White.copy(alpha = 0.08f), RoundedCornerShape(11.dp))
                                .clickable {
                                    Haptics.tick(ctx, view)
                                    LyricsTranslateStore.update { it.copy(parallelRequests = n) }
                                    showParallelDialog = false
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(label, color = if (sel) accent else Color.White, fontSize = 13.5.sp, fontWeight = if (sel) FontWeight.Bold else FontWeight.Medium)
                            if (sel) IconCheck(accent, 15.dp)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showParallelDialog = false }) {
                    Text(if (en) "Close" else "Закрыть", color = Color.White.copy(alpha = 0.72f))
                }
            }
        )
    }

    if (showModelPicker) {
        TranslateModelPickerDialog(
            provider = cfg.provider,
            selectedModel = resolved.model,
            fetchedModels = fetchedModels,
            fetching = fetchingModels,
            accent = accent,
            onRefresh = { triggerFetchModels(openPicker = false) },
            onSelect = { chosen ->
                LyricsTranslateStore.updateSlot(cfg.provider) { it.copy(model = chosen) }
                showModelPicker = false
            },
            onDismiss = { showModelPicker = false }
        )
    }
}

@Composable
private fun TranslateModelPickerDialog(
    provider: LyricsTranslateProvider,
    selectedModel: String,
    fetchedModels: List<FetchedModelItem>,
    fetching: Boolean,
    accent: Color,
    onRefresh: () -> Unit,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    val view = LocalView.current
    var query by remember { mutableStateOf("") }

    val allModels = remember(provider, fetchedModels) {
        val presets = provider.presetModels.map { FetchedModelItem(it, "") }
        val merged = LinkedHashMap<String, FetchedModelItem>()
        fetchedModels.forEach { merged[it.id] = it }
        presets.forEach { merged.putIfAbsent(it.id, it) }
        merged.values.toList()
    }

    val filtered = remember(allModels, query) {
        val q = query.trim()
        if (q.isEmpty()) allModels
        else {
            val tokens = q.lowercase().split(' ').filter { it.isNotBlank() }
            allModels.filter { m ->
                val hay = (m.id + " " + m.prettyLabel).lowercase()
                tokens.all { hay.contains(it) }
            }
        }
    }

    val cleanQuery = query.trim()
    val exactInList = cleanQuery.isEmpty() || allModels.any { it.id.equals(cleanQuery, true) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF141824),
        titleContentColor = Color.White,
        textContentColor = Color.White,
        title = {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(Modifier.weight(1f)) {
                    Text(provider.shortLabel + (if (en) " Model" else " · Модели"), fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    Text(
                        if (fetchedModels.isNotEmpty()) (fetchedModels.size.toString() + (if (en) " available for your key" else " доступно по ключу"))
                        else (if (en) "Presets · tap Refresh to fetch from API" else "Пресеты · нажми обновить для списка API"),
                        color = accent,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Box(
                    Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.08f))
                        .clickable(enabled = !fetching) { Haptics.tick(ctx, view); onRefresh() },
                    contentAlignment = Alignment.Center
                ) {
                    if (fetching) CircularProgressIndicator(Modifier.size(15.dp), strokeWidth = 2.dp, color = accent)
                    else IconRefresh(accent, 16.dp)
                }
            }
        },
        text = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = {
                        Text(
                            if (en) "Search or enter custom model ID..." else "Поиск или свой ID модели...",
                            color = Color.White.copy(alpha = 0.40f),
                            fontSize = 12.5.sp
                        )
                    },
                    singleLine = true,
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            IconButton(onClick = { query = "" }) { IconClose(Color.White.copy(alpha = 0.65f), 14.dp) }
                        }
                    },
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = accent,
                        unfocusedBorderColor = Color.White.copy(alpha = 0.18f),
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        cursorColor = accent
                    ),
                    modifier = Modifier.fillMaxWidth()
                )

                if (!exactInList) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(accent.copy(alpha = 0.16f))
                            .border(0.7.dp, accent.copy(alpha = 0.50f), RoundedCornerShape(10.dp))
                            .clickable { Haptics.snap(ctx, view); onSelect(cleanQuery) }
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            (if (en) "Use custom: " else "Своя модель: ") + cleanQuery,
                            color = accent,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        IconCheck(accent, 15.dp)
                    }
                }

                LazyColumn(
                    Modifier.fillMaxWidth().heightIn(max = 330.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    items(filtered, key = { it.id }) { m ->
                        val sel = selectedModel.equals(m.id, true)
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (sel) accent.copy(alpha = 0.18f) else Color.White.copy(alpha = 0.045f))
                                .border(
                                    0.6.dp,
                                    if (sel) accent.copy(alpha = 0.55f) else Color.White.copy(alpha = 0.08f),
                                    RoundedCornerShape(10.dp)
                                )
                                .clickable { Haptics.tick(ctx, view); onSelect(m.id) }
                                .padding(horizontal = 11.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(Modifier.weight(1f).padding(end = 6.dp)) {
                                Text(
                                    m.prettyLabel,
                                    color = if (sel) accent else Color.White,
                                    fontSize = 13.sp,
                                    fontWeight = if (sel) FontWeight.Bold else FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    m.id,
                                    color = Color.White.copy(alpha = 0.48f),
                                    fontSize = 10.5.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (sel) IconCheck(accent, 14.dp)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(if (en) "Close" else "Закрыть", color = Color.White.copy(alpha = 0.72f))
            }
        }
    )
}

@Composable
private fun LyricsInterfaceTab(theme: ThemeConfig, trCfg: LyricsTranslateConfig, accent: Color) {
    val s = LocalStrings.current
    val en = s.isEn
    val ctx = LocalContext.current
    val view = LocalView.current
    var showSpicyKey by remember { mutableStateOf(false) }
    var showAlignWarning by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        LyrCard(if (en) "Lyrics Display & Sync" else "Отображение и синхронизация") {
            ToggleRow(if (en) "Online syllable sync" else "Авто-поиск послоговых текстов", if (en) "Auto-fetch syllable timings & cache offline" else "Подтягивает послоговый синк и кэширует офлайн", theme.lyricsOnlineRich, accent) { v -> ThemeStore.update { it.copy(lyricsOnlineRich = v) } }
            ToggleRow(
                if (en) "Forced Alignment (On-Device)" else "Forced Alignment (послоговый синк)",
                if (en) "Adds ✨ button in lyrics to align line-synced text to audio (heavy CPU)" else "Кнопка ✨ в тексте привязывает построчный текст по слогам к аудио (высокая нагрузка)",
                theme.lyricsForcedAlign,
                accent
            ) { v ->
                Haptics.tick(ctx, view)
                if (v) showAlignWarning = true
                else ThemeStore.update { it.copy(lyricsForcedAlign = false) }
            }
            AnimatedVisibility(visible = theme.lyricsForcedAlign) {
                OnnxCtcModelCard(accent = accent)
            }
            ToggleRow(if (en) "Blur inactive lines" else "Размытие неактивных строк", if (en) "Depth-of-field blur (clears when scrolling)" else "Глубина резкости (снимается при скролле)", theme.lyricsBlurInactive, accent) { v -> ThemeStore.update { it.copy(lyricsBlurInactive = v) } }
            ToggleRow(if (en) "Cascade scroll wave" else "Каскадная прокрутка (лесенкой)", if (en) "Poweramp-style elastic wave on transitions" else "Плавная волна строк как в Poweramp", theme.lyricsCascadeScroll, accent) { v -> ThemeStore.update { it.copy(lyricsCascadeScroll = v) } }
            ToggleRow(if (en) "Dynamic fluid background" else "Динамический фон текста", if (en) "Slowly rotating blurred artwork behind lyrics" else "Живой переливающийся фон из обложки", theme.lyricsFluidBg, accent) { v -> ThemeStore.update { it.copy(lyricsFluidBg = v) } }

            SectionLabel(if (en) "Lyrics font size" else "Размер шрифта текста")
            SegmentedChoice(
                listOf(
                    LyricsFontSize.COMPACT to (if (en) "Compact" else "Компакт"),
                    LyricsFontSize.STANDARD to (if (en) "Standard" else "Стандарт"),
                    LyricsFontSize.LARGE to (if (en) "Large" else "Крупный")
                ),
                theme.lyricsFontSize,
                accent
            ) { sz -> ThemeStore.update { it.copy(lyricsFontSize = sz) } }

            SliderRow(
                if (en) "Lyrics sync offset" else "Сдвиг синхронизации текста",
                if (theme.lyricsOffsetMs == 0) "0 ms" else String.format(Locale.US, "%+d ms", theme.lyricsOffsetMs),
                theme.lyricsOffsetMs.toFloat(),
                -400f..400f,
                accent
            ) { v ->
                val snapped = if (abs(v) < 16f) 0 else (v / 10f).roundToInt() * 10
                ThemeStore.update { it.copy(lyricsOffsetMs = snapped.coerceIn(-400, 400)) }
            }
        }

        LyrCard(if (en) "Translation Appearance" else "Вид перевода") {
            SliderRow(
                if (en) "Translation size" else "Размер шрифта перевода",
                (trCfg.fontScale * 100f).roundToInt().toString() + "%",
                trCfg.fontScale,
                0.80f..1.30f,
                accent
            ) { v ->
                val snapped = if (abs(v - 1f) < 0.03f) 1f else ((v * 20f).roundToInt() / 20f)
                LyricsTranslateStore.update { it.copy(fontScale = snapped.coerceIn(0.80f, 1.30f)) }
            }
            SliderRow(
                if (en) "Translation opacity" else "Прозрачность перевода",
                (trCfg.opacity * 100f).roundToInt().toString() + "%",
                trCfg.opacity,
                0.45f..1.0f,
                accent
            ) { v ->
                LyricsTranslateStore.update { it.copy(opacity = ((v * 20f).roundToInt() / 20f).coerceIn(0.45f, 1.0f)) }
            }
            ToggleRow(
                if (en) "Accent color tint" else "Подсвечивать акцентом обложки",
                if (en) "Colors translated lines with the track's accent" else "Окрашивает строки перевода в цвет обложки",
                trCfg.accentTint,
                accent
            ) { on -> LyricsTranslateStore.update { it.copy(accentTint = on) } }
        }

        LyrCard(if (en) "Spicy Lyrics Key" else "Ключ Spicy Lyrics") {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text(if (en) "Community API Key" else "Ключ Spicy Lyrics (Community)", color = Color.White.copy(alpha = 0.72f), fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    if (en) "Get free key →" else "Получить ключ →",
                    color = accent,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.clickable {
                        runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https" + "://developers." + "spicylyrics.org/"))) }
                    }
                )
            }
            OutlinedTextField(
                value = theme.spicyLyricsKey,
                onValueChange = { v ->
                    val clean = v.trim()
                    ThemeStore.update { it.copy(spicyLyricsKey = clean) }
                    if (clean.length >= 12) LyricsLoader.clearAllMisses(ctx)
                },
                placeholder = { Text("sl_sk_... / sl_pk_...", color = Color.White.copy(alpha = 0.35f), fontSize = 12.sp) },
                singleLine = true,
                visualTransformation = if (showSpicyKey) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    Text(
                        if (showSpicyKey) s.hide else s.show,
                        color = accent,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.clickable { showSpicyKey = !showSpicyKey }.padding(horizontal = 8.dp)
                    )
                },
                shape = RoundedCornerShape(12.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = accent,
                    unfocusedBorderColor = Color.White.copy(alpha = 0.18f),
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                    cursorColor = accent,
                    focusedContainerColor = Color.White.copy(alpha = 0.05f),
                    unfocusedContainerColor = Color.White.copy(alpha = 0.03f)
                ),
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
    if (showAlignWarning) {
        AlertDialog(
            onDismissRequest = { showAlignWarning = false },
            containerColor = Color(0xFF141824),
            titleContentColor = Color.White,
            textContentColor = Color.White.copy(alpha = 0.86f),
            title = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    IconSparkle(Color(0xFFF59E0B), 20.dp)
                    Text(
                        if (en) "Heavy device load" else "Высокая нагрузка на телефон",
                        fontSize = 16.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            },
            text = {
                Text(
                    if (en) "Forced Alignment decodes the entire audio track on-device and aligns every syllable to vocals.\n\nThis heavily loads the CPU, can warm up your phone and drain battery faster during analysis. Results are cached offline so each track is processed only once."
                    else "Forced Alignment декодирует аудио прямо на телефоне и привязывает каждый слог к вокалу (с нейросетью ONNX CTC — точность уровня Apple Music).\n\nВо время обработки это сильно нагружает процессор, может нагревать телефон и быстрее сажать батарею. Результат кэшируется офлайн, так что каждый трек считается один раз.",
                    fontSize = 12.5.sp,
                    lineHeight = 18.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        Haptics.snap(ctx, view)
                        showAlignWarning = false
                        ThemeStore.update { it.copy(lyricsForcedAlign = true) }
                        AppToast.show(if (en) "Forced Alignment enabled (tap ✨ in lyrics)" else "Forced Alignment включён (кнопка ✨ в тексте)")
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFF59E0B))
                ) {
                    Text(if (en) "Enable" else "Включить", color = Color(0xFF0A0B0F), fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { Haptics.tick(ctx, view); showAlignWarning = false }) {
                    Text(if (en) "Cancel" else "Отмена", color = Color.White.copy(alpha = 0.72f))
                }
            }
        )
    }
}

@Composable
private fun LyricsCacheTab(st: DjUiState, accent: Color) {
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    val view = LocalView.current

    var refreshNonce by remember { mutableIntStateOf(0) }
    var trEntries by remember { mutableStateOf<List<CachedTranslationInfo>>(emptyList()) }
    var trStats by remember { mutableStateOf(0 to 0L) }
    var lyrStats by remember { mutableStateOf(0 to 0L) }
    var alignStats by remember { mutableStateOf(0 to 0L) }
    val trackById = remember(st.allTracks) { st.allTracks.associateBy { it.id } }

    LaunchedEffect(refreshNonce) {
        val loaded = withContext(Dispatchers.IO) {
            Triple(
                LyricsTranslator.listCachedEntries(ctx),
                LyricsTranslator.cacheStats(ctx),
                LyricsLoader.onlineCacheStats(ctx)
            )
        }
        trEntries = loaded.first
        trStats = loaded.second
        lyrStats = loaded.third
        alignStats = withContext(Dispatchers.IO) { LyricsForcedAligner.cacheStats(ctx) }
    }

    fun fmtBytes(b: Long): String = when {
        b < 1024L -> b.toString() + " B"
        b < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", b / 1024.0)
        else -> String.format(Locale.US, "%.2f MB", b / (1024.0 * 1024.0))
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        LyrCard(if (en) "Translation Cache" else "Кэш переводов") {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Column(Modifier.weight(1f)) {
                    Text(
                        if (en) (trStats.first.toString() + " cached songs") else ("Кэшировано треков: " + trStats.first),
                        color = Color.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        fmtBytes(trStats.second) + (if (en) " on device" else " на устройстве"),
                        color = accent,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                OutlinedButton(
                    onClick = {
                        Haptics.snap(ctx, view)
                        val n = LyricsTranslator.clearAllCache(ctx)
                        refreshNonce++
                        AppToast.show(if (en) ("Cleared " + n + " translations") else ("Удалено переводов: " + n))
                    },
                    enabled = trStats.first > 0,
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text(if (en) "Clear all" else "Очистить", color = Color(0xFFF87171), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }

            if (trEntries.isNotEmpty()) {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    trEntries.take(25).forEach { entry ->
                        val localTr = trackById[entry.trackId]
                        val title = entry.title.ifBlank { localTr?.title ?: ("Track #" + entry.trackId) }
                        val artist = entry.artist.ifBlank { localTr?.artist.orEmpty() }
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color.White.copy(alpha = 0.04f))
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                                Text(title, color = Color.White, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                val meta = buildString {
                                    if (artist.isNotBlank()) append(artist + " · ")
                                    append(entry.targetLang.uppercase(Locale.ROOT))
                                    if (entry.providerLabel.isNotBlank()) append(" · " + entry.providerLabel)
                                    append(" · " + entry.lineCount + (if (en) " lines" else " стр."))
                                }
                                Text(meta, color = Color.White.copy(alpha = 0.54f), fontSize = 10.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Box(
                                Modifier
                                    .size(28.dp)
                                    .clip(CircleShape)
                                    .background(Color.White.copy(alpha = 0.07f))
                                    .clickable {
                                        Haptics.tick(ctx, view)
                                        LyricsTranslator.deleteCachedFile(ctx, entry.fileName)
                                        refreshNonce++
                                    },
                                contentAlignment = Alignment.Center
                            ) { IconClose(Color(0xFFF87171), 12.dp) }
                        }
                    }
                    if (trEntries.size > 25) {
                        Text(
                            if (en) ("+ " + (trEntries.size - 25) + " more cached entries") else ("+ ещё в кэше: " + (trEntries.size - 25)),
                            color = Color.White.copy(alpha = 0.48f),
                            fontSize = 11.sp
                        )
                    }
                }
            }
        }

        LyrCard(if (en) "Online Lyrics Cache" else "Кэш онлайн-текстов") {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Column(Modifier.weight(1f)) {
                    Text(
                        if (en) (lyrStats.first.toString() + " downloaded lyrics") else ("Скачано текстов: " + lyrStats.first),
                        color = Color.White,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        fmtBytes(lyrStats.second) + (if (en) " · Custom/Studio lyrics are kept safe" else " · Тексты из Студии и .lrc не удаляются"),
                        color = Color.White.copy(alpha = 0.54f),
                        fontSize = 11.sp
                    )
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        Haptics.tick(ctx, view)
                        LyricsLoader.clearAllMisses(ctx)
                        AppToast.show(if (en) "Missed searches cleared" else "Кэш пустых поисков очищен")
                    },
                    shape = RoundedCornerShape(11.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(if (en) "Retry misses" else "Сброс промахов", color = Color.White, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                }
                OutlinedButton(
                    onClick = {
                        Haptics.snap(ctx, view)
                        val n = LyricsLoader.clearOnlineCache(ctx)
                        refreshNonce++
                        AppToast.show(if (en) ("Cleared " + n + " files") else ("Очищено файлов: " + n))
                    },
                    enabled = lyrStats.first > 0,
                    shape = RoundedCornerShape(11.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(if (en) "Clear online" else "Очистить кэш", color = Color(0xFFF87171), fontSize = 11.5.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                }
            }
        }

        LyrCard(if (en) "Forced Alignment Cache" else "Кэш Forced Alignment") {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Column(Modifier.weight(1f)) {
                    Text(
                        if (en) (alignStats.first.toString() + " aligned tracks") else ("Выровнено треков: " + alignStats.first),
                        color = Color.White, fontSize = 13.5.sp, fontWeight = FontWeight.Bold
                    )
                    Text(fmtBytes(alignStats.second), color = accent, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                }
                OutlinedButton(
                    onClick = {
                        Haptics.snap(ctx, view)
                        val n = LyricsForcedAligner.clearAllCache(ctx)
                        refreshNonce++
                        AppToast.show(if (en) ("Cleared " + n + " files") else ("Очищено файлов: " + n))
                    },
                    enabled = alignStats.first > 0,
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text(if (en) "Clear" else "Очистить", color = Color(0xFFF87171), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
private fun OnnxCtcModelCard(accent: Color) {
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    val view = LocalView.current
    val mst by OnnxCtcAligner.modelState.collectAsState()
    var showCustomUrl by remember { mutableStateOf(mst.customUrl.isNotBlank()) }
    var confirmDel by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { OnnxCtcAligner.init(ctx) }

    fun fmtMb(b: Long): String = String.format(Locale.US, "%.1f MB", b / (1024.0 * 1024.0))

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp, bottom = 4.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (mst.isInstalled) accent.copy(alpha = 0.09f) else Color.White.copy(alpha = 0.04f))
            .border(
                0.7.dp,
                if (mst.isInstalled) accent.copy(alpha = 0.42f) else Color.White.copy(alpha = 0.12f),
                RoundedCornerShape(12.dp)
            )
            .padding(11.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f)
            ) {
                Box(
                    Modifier.size(8.dp).clip(CircleShape)
                        .background(if (mst.isInstalled) Color(0xFF34D399) else Color(0xFFF59E0B))
                )
                Column(Modifier.weight(1f)) {
                    Text(
                        if (en) "Neural CTC Model (ONNX)" else "Нейросеть CTC (ONNX)",
                        color = Color.White, fontSize = 12.5.sp, fontWeight = FontWeight.Bold
                    )
                    Text(
                        when {
                            mst.isDownloading -> if (en) "Downloading wav2vec2 INT8..." else "Скачиваю wav2vec2 INT8..."
                            mst.isInstalled -> "wav2vec2-base INT8 · " + fmtMb(mst.modelSizeBytes) + (if (en) " · Active" else " · Активна")
                            else -> if (en) "Not downloaded (~95 MB) · using DSP fallback" else "Не скачана (~95 МБ) · работает DSP-режим"
                        },
                        color = if (mst.isInstalled) accent else Color.White.copy(alpha = 0.58f),
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (mst.isInstalled && !mst.isDownloading) {
                Box(
                    Modifier.size(28.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.08f))
                        .clickable { Haptics.tick(ctx, view); confirmDel = true },
                    contentAlignment = Alignment.Center
                ) { IconClose(Color(0xFFF87171), 12.dp) }
            }
        }

        if (mst.isDownloading) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                LinearProgressIndicator(
                    progress = { mst.downloadProgress.coerceIn(0f, 1f) },
                    color = accent,
                    trackColor = Color.White.copy(alpha = 0.14f),
                    modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(50))
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(
                        if (mst.totalBytes > 0L) (fmtMb(mst.downloadedBytes) + " / " + fmtMb(mst.totalBytes))
                        else fmtMb(mst.downloadedBytes),
                        color = Color.White.copy(alpha = 0.72f), fontSize = 10.5.sp
                    )
                    Text("${(mst.downloadProgress * 100f).roundToInt()}%", color = accent, fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
                }
            }
            OutlinedButton(
                onClick = { Haptics.tick(ctx, view); OnnxCtcAligner.cancelDownload() },
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth().height(36.dp)
            ) { Text(if (en) "Cancel" else "Отменить", color = Color(0xFFF87171), fontSize = 12.sp, fontWeight = FontWeight.Bold) }
        } else if (!mst.isInstalled) {
            Text(
                if (en) "Recognizes real phonemes & stretched vowels offline (~30–50 ms accuracy)."
                else "Распознаёт реальные звуки и длинные распевы офлайн (точность ~30–50 мс).",
                color = Color.White.copy(alpha = 0.56f), fontSize = 11.sp, lineHeight = 15.sp
            )
            Button(
                onClick = { Haptics.snap(ctx, view); OnnxCtcAligner.downloadModel(ctx) },
                colors = ButtonDefaults.buttonColors(containerColor = accent),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth().height(38.dp)
            ) {
                Text(
                    if (en) "Download Model (~95 MB)" else "Скачать нейросеть (~95 МБ)",
                    color = Color(0xFF0A0B0F), fontSize = 12.5.sp, fontWeight = FontWeight.Bold
                )
            }
            Text(
                if (showCustomUrl) (if (en) "▾ Hide custom .onnx URL" else "▾ Скрыть свой URL .onnx")
                else (if (en) "▸ Custom .onnx model URL (optional)" else "▸ Своя ссылка на .onnx (необяз.)"),
                color = Color.White.copy(alpha = 0.52f),
                fontSize = 10.5.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clickable { showCustomUrl = !showCustomUrl }
            )
            AnimatedVisibility(visible = showCustomUrl) {
                OutlinedTextField(
                    value = mst.customUrl,
                    onValueChange = { OnnxCtcAligner.setCustomUrl(ctx, it) },
                    placeholder = { Text("https://.../model_quantized.onnx", color = Color.White.copy(alpha = 0.35f), fontSize = 11.sp) },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = accent, unfocusedBorderColor = Color.White.copy(alpha = 0.18f),
                        focusedTextColor = Color.White, unfocusedTextColor = Color.White, cursorColor = accent
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        mst.lastError?.let { err ->
            Text(err, color = Color(0xFFF87171), fontSize = 11.sp, lineHeight = 14.sp)
        }
    }

    if (confirmDel) {
        AlertDialog(
            onDismissRequest = { confirmDel = false },
            containerColor = Color(0xFF141824),
            titleContentColor = Color.White,
            textContentColor = Color.White.copy(alpha = 0.82f),
            title = { Text(if (en) "Delete Neural Model?" else "Удалить нейросеть?", fontSize = 16.sp, fontWeight = FontWeight.Bold) },
            text = { Text(if (en) "Frees ${fmtMb(mst.modelSizeBytes)}. Forced Alignment will fall back to DSP mode." else "Освободит ${fmtMb(mst.modelSizeBytes)}. Forced Alignment переключится на DSP-режим.") },
            confirmButton = {
                TextButton(onClick = {
                    Haptics.snap(ctx, view); confirmDel = false
                    OnnxCtcAligner.deleteModel(ctx)
                    AppToast.show(if (en) "Model deleted" else "Модель удалена")
                }) { Text(if (en) "Delete" else "Удалить", color = Color(0xFFF87171), fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDel = false }) { Text(if (en) "Cancel" else "Отмена", color = Color.White.copy(alpha = 0.7f)) }
            }
        )
    }
}
