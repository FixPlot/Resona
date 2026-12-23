package com.aidj.app

import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.Locale

internal data class ScriptWithDirective(val script: String, val directive: AiMixDirective?)

internal fun AiDjController.generateAutoVibePlan(
    cfg: AiDjConfig,
    current: Track,
    allTracks: List<Track>,
    prevMoodLabel: String,
    discoveryMode: DjDiscoveryMode = DjDiscoveryMode.BALANCED,
    recentArtists: List<String> = emptyList(),
    mixLengthMode: MixLengthMode = MixLengthMode.FULL,
    willMidCut: Boolean = false
): DjMoodPlan? {
    val isRu = cfg.language == DjLanguage.RU; val uiRu = !AppStrings.current().isEn
    val cal = Calendar.getInstance(); val hr = cal.get(Calendar.HOUR_OF_DAY)
    val angles = arrayOf(
        "Shift to a fresh tempo/energy mood fitting this time of day ($hr:00).",
        "Spotlight one of the user's top or recent ListenBrainz/local artists from the library with 4-10 matching artists.",
        "Take a smooth contrast from the current track — pick a distinct artist lane from the catalog.",
        "Build a tight 4-10 track mini-set around a standout artist or energy pocket in the library.",
        "Dig up fresh unplayed or forgotten tracks from the local library stats (you may set listFilter to unplayed or forgotten if relevant).",
        "Spotlight a distinct genre or standout album from the library catalog (you may fill 'genres' or 'albums')."
    )
    val angle = angles[kotlin.random.Random.nextInt(angles.size)]
    val personaLine = when (cfg.persona) {
        DjPersona.NIGHT_FM -> if (isRu) "Спокойный ведущий ночного FM-радио." else "Warm late-night FM radio host."
        DjPersona.SPOTIFY_DJ -> if (isRu) "Персональный AI DJ в стиле Spotify DJ X — свойский, уверенный, живой." else "Spotify DJ X — effortless, warm, conversational."
        DjPersona.BRO -> if (isRu) "Диджей-кореш с лёгким сухим юмором." else "Chill friend running the aux with subtle dry humor."
        DjPersona.CUSTOM -> cfg.customPrompt.trim().ifEmpty { "Personal AI DJ." }
    }
    val sysText = buildString {
        appendLine("You are an autonomous Spotify DJ X curator and voice host ($personaLine).")
        appendLine("Return ONLY a valid raw JSON object (no markdown fences):")
        appendLine("""{"label":"2-3 word vibe badge in ${if (uiRu) "Russian" else "English"}","speech":"10-18 word natural DJ pivot in ${if (isRu) "Russian" else "English"} announcing the vibe shift and naming the lead artist first (no emojis, no quotes, no BPM numbers)","mixStyle":"BASS_SWAP_LONG|FILTER_WASH|ECHO_DROP|VINYL_BRAKE|DROP_SWAP|QUICK_CUT","exitPoint":"MID_BREAKDOWN|OUTRO","entryPoint":"INTRO|PRE_DROP","bars":6,"bpmMin":null,"bpmMax":null,"energyMin":null,"energyMax":null,"valenceMin":null,"valenceMax":null,"moods":[],"excludeMoods":[],"artists":["4 to 14 exact artist names from catalog, lead artist FIRST"],"excludeArtists":[],"genres":[],"excludeGenres":[],"albums":[],"keywords":[],"pickIds":[],"preferLastFmTop":false,"listFilter":""}""")
        appendLine("Keep the wave sonically coherent: every artist in 'artists' must genuinely fit the chosen genre/vibe (use 'genres' and 'excludeGenres' when spotlighting a specific style).")
        appendLine("You also direct the DJ mixer console: pick mixStyle, bars (2-12), entryPoint (INTRO or PRE_DROP), and exitPoint (MID_BREAKDOWN to catch the track mid-way at the breakdown, or OUTRO).")
        if (mixLengthMode == MixLengthMode.CLUB_MID || willMidCut) {
            appendLine("This transition cuts mid-track at the breakdown — your speech should casually reflect catching the track mid-way for pace (e.g. 'catching this one right at the break into...').")
        }
        appendLine("""Optional listFilter: "", "recent", "top", "unplayed", "forgotten", "new", "favorites".""")
        appendLine("Pick a genuinely fresh mood/artist set — do not repeat the previous vibe or recent lines.")
    }
    val (waveLabelsSnap, waveArtsSnap) = synchronized(recentWaveLabels) { recentWaveLabels.toList() to recentWaveArtists.toList() }
    val avoidSet = buildSet {
        waveArtsSnap.forEach { add(it.lowercase(Locale.ROOT)) }
        recentArtists.forEach { add(it.lowercase(Locale.ROOT)) }
        splitTrackArtists(current.artist).forEach { add(it.lowercase(Locale.ROOT)) }
    }
    val catalog = DjRequestEngine.buildLibraryPromptContext(allTracks, "", avoidSet, discoveryMode)
    val lfmCtx = LastFmStore.buildAiContextPrompt(current, null)
    val localCtx = PlaybackStatsStore.buildAiContextPrompt(allTracks, current, null)
    val userText = buildString {
        appendLine("Direction: $angle")
        when (discoveryMode) {
            DjDiscoveryMode.FRESH -> appendLine("Listener preference: prioritize fresh, unplayed, or forgotten tracks and avoid overplayed Top-100 hits.")
            DjDiscoveryMode.FAVORITES -> appendLine("Listener preference: lean into loved tracks and Top-100 favorites.")
            DjDiscoveryMode.BALANCED -> appendLine("Listener preference: balanced mix of favorites and fresh tracks.")
        }
        appendLine("Current track: ${current.artist} — ${current.title} (${fmtTrackMeta(current)}, mixMode=${mixLengthMode.name}${if (current.midOutMs > 0L) ", midBreakdown=${current.midOutMs / 1000}s" else ""}).")
        val allWaves = (listOfNotNull(prevMoodLabel.takeIf { it.isNotBlank() }) + waveLabelsSnap).distinct()
        if (allWaves.isNotEmpty()) appendLine("Recent waves to move away from (DO NOT repeat): ${allWaves.joinToString(", ")}.")
        if (avoidSet.isNotEmpty()) appendLine("Recently played artists (DO NOT pick as lead artist): ${avoidSet.take(14).joinToString(", ")}.")
        if (catalog.isNotEmpty()) appendLine(catalog)
        if (localCtx.isNotEmpty()) appendLine(localCtx.take(900))
        if (lfmCtx.isNotEmpty()) appendLine(lfmCtx.take(900))
        val prev = synchronized(recentScripts) { recentScripts.toList() }
        if (prev.isNotEmpty()) appendLine("Avoid repeating lines: ${prev.joinToString(" | ")}")
    }
    val payload = JSONObject()
        .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", sysText))))
        .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", userText)))))
        .put("generationConfig", JSONObject().put("temperature", 0.92).put("maxOutputTokens", 420))
    val resp = postJson("${cfg.effectiveBaseUrl}/v1beta/models/${cfg.effectiveTextModelId}:generateContent", payload, 24_000, "DJ", cfg.effectiveDjKey)
    val raw = resp.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
        ?.let { parts -> buildString { for (i in 0 until parts.length()) parts.optJSONObject(i)?.optString("text")?.let { append(it) } } }?.trim().orEmpty()
    return if (raw.isNotBlank()) DjRequestEngine.parseGeminiJson(raw, "Auto vibe", allTracks) else null
}

internal fun AiDjController.generateDjRequestPlan(cfg: AiDjConfig, prompt: String, allTracks: List<Track>, current: Track?): DjMoodPlan? {
    val isRu = cfg.language == DjLanguage.RU; val uiRu = !AppStrings.current().isEn
    val personaLine = when (cfg.persona) {
        DjPersona.NIGHT_FM -> if (isRu) "Спокойный ведущий ночного FM-радио." else "Warm late-night FM radio host."
        DjPersona.SPOTIFY_DJ -> if (isRu) "Персональный AI DJ в стиле Spotify DJ X — свойский, уверенный, живой." else "Spotify DJ X — effortless, warm, conversational."
        DjPersona.BRO -> if (isRu) "Диджей-кореш с лёгким сухим юмором." else "Chill friend running the aux with subtle dry humor."
        DjPersona.CUSTOM -> cfg.customPrompt.trim().ifEmpty { "Personal AI DJ." }
    }
    val sysText = buildString {
        appendLine("You are a music curator for the user's local library AND their voice DJ ($personaLine).")
        appendLine("Return ONLY a valid raw JSON object (no markdown fences) with keys:")
        appendLine("""{"label":"2-3 word badge in ${if (uiRu) "Russian" else "English"}","speech":"10-18 word spoken DJ intro in ${if (isRu) "natural Russian" else "natural English"} acknowledging the request and naming the lead artist or vibe (no emojis, no quotes, no BPM numbers)","bpmMin":null,"bpmMax":null,"energyMin":null,"energyMax":null,"valenceMin":null,"valenceMax":null,"moods":["exact tags from Library emotional moods if mood requested"],"excludeMoods":["clashing mood tags to block"],"artists":["exact artist names from catalog, best FIRST"],"excludeArtists":[],"genres":["exact genre names from catalog if requested"],"excludeGenres":["exact genre names to block if they clash with the request"],"albums":["exact album names from catalog if requested"],"keywords":[],"pickIds":[],"preferLastFmTop":false,"listFilter":""}""")
        appendLine("EMOTIONAL ACCURACY: valence is 0.0 (bleak/sad/crying) to 1.0 (happy/euphoric). For emotional requests (e.g. sad/cry/nostalgic/dark/happy/romantic), ALWAYS set valenceMin/valenceMax and moods/excludeMoods (e.g. for crying/sad: valenceMax=0.35, moods=['sad','melancholic','heartbreak','lonely'], excludeMoods=['happy','hype']). Do NOT cap BPM/energy overly low for sad music unless tempo was requested — sad post-punk, rock or DnB can be fast!")
        appendLine("""If user asks for recent, top/most-played, unplayed/not-yet-played, forgotten, newly added, or favorited tracks, set listFilter to: "recent", "top", "unplayed", "forgotten", "new", or "favorites" (otherwise "").""")
        appendLine("STRICT FIDELITY: When the user asks for a specific genre or style (e.g. Phonk, Drum & Bass, Indie, Lo-Fi), ALWAYS fill 'genres' with the exact matching name(s) from Library genres, and ONLY put artists in 'artists' who genuinely belong to that style. NEVER pad 'artists' with unrelated genres just to reach a bigger count — 2-6 accurate artists is far better than mixing in wrong styles.")
    }
    val discMode = DjEngine.state.value.discoveryMode
    val catalog = DjRequestEngine.buildLibraryPromptContext(allTracks, prompt, emptySet(), discMode)
    val lfmCtx = LastFmStore.buildAiContextPrompt(current, null)
    val localCtx = PlaybackStatsStore.buildAiContextPrompt(allTracks, current, null)
    val userText = buildString {
        appendLine("User request: $prompt")
        current?.let { appendLine("Currently playing: ${it.artist} — ${it.title}") }
        if (catalog.isNotEmpty()) appendLine(catalog)
        if (localCtx.isNotEmpty()) appendLine(localCtx.take(900))
        if (lfmCtx.isNotEmpty()) appendLine(lfmCtx.take(900))
    }
    val payload = JSONObject()
        .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", sysText))))
        .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", userText)))))
        .put("generationConfig", JSONObject().put("temperature", 0.55).put("maxOutputTokens", 520))
    val resp = postJson("${cfg.effectiveBaseUrl}/v1beta/models/${cfg.effectiveTextModelId}:generateContent", payload, 26_000, "DJ", cfg.effectiveDjKey)
    val raw = resp.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
        ?.let { parts -> buildString { for (i in 0 until parts.length()) parts.optJSONObject(i)?.optString("text")?.let { append(it) } } }?.trim().orEmpty()
    return if (raw.isNotBlank()) DjRequestEngine.parseGeminiJson(raw, prompt, allTracks) else null
}

internal fun AiDjController.generateMixDirectiveOnly(
    cfg: AiDjConfig,
    current: Track,
    next: Track,
    mixLengthMode: MixLengthMode
): AiMixDirective? {
    val sysText = buildString {
        appendLine("You are a pro club DJ mixer controller. Choose the best transition technique for the track pair.")
        appendLine("Return ONLY raw JSON (no markdown):")
        appendLine("""{"mixStyle":"BASS_SWAP_LONG|FILTER_WASH|ECHO_DROP|VINYL_BRAKE|DROP_SWAP|QUICK_CUT","exitPoint":"MID_BREAKDOWN|OUTRO","entryPoint":"INTRO|PRE_DROP","bars":6}""")
        appendLine("Guidelines (prioritize smooth, musical everyday listening — avoid jarring gimmicks!):")
        appendLine("- FILTER_WASH (4-6 bars): default go-to — warm gentle filter & light echo blend for smooth pop/indie/alt/electronic flow.")
        appendLine("- BASS_SWAP_LONG (4-8 bars): clean rhythmic bass-swap blend whenever BPMs are close (within ~6%).")
        appendLine("- ECHO_DROP: soft airy echo tail + smooth entry. Best when BPMs or genres differ noticeably.")
        appendLine("- QUICK_CUT: short clean crossfade for tidy phrase switches.")
        appendLine("- DROP_SWAP / VINYL_BRAKE: RARE novelty FX — almost never pick these unless there is a dramatic EDM/genre shock.")
        appendLine("- exitPoint: MID_BREAKDOWN cuts at 45-65% breakdown for pace; OUTRO plays full track. Respect mixMode (FULL -> OUTRO, CLUB_MID -> MID_BREAKDOWN, DYNAMIC_AI -> your call).")
    }
    val favCur = FavoritesStore.isFavorite(current.id)
    val playsCur = PlaybackStatsStore.stats.value[current.id]?.playCount ?: 0
    val userText = buildString {
        appendLine("mixMode: ${mixLengthMode.name}")
        appendLine("Current: ${current.artist} — ${current.title} (${fmtTrackMeta(current)}, dur=${current.durationMs / 1000}s, midBreak=${current.midOutMs / 1000}s, fav=$favCur, plays=$playsCur)")
        appendLine("Next: ${next.artist} — ${next.title} (${fmtTrackMeta(next)}, dur=${next.durationMs / 1000}s, earlyIn=${next.earlyInMs / 1000}s)")
    }
    val payload = JSONObject()
        .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", sysText))))
        .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", userText)))))
        .put("generationConfig", JSONObject().put("temperature", 0.65).put("maxOutputTokens", 120))
    val url = "${cfg.effectiveBaseUrl}/v1beta/models/${cfg.effectiveTextModelId}:generateContent"
    val resp = postJson(url, payload, timeoutMs = 15_000, stage = "MixDir", apiKey = cfg.effectiveDjKey)
    val raw = resp.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
        ?.let { parts -> buildString { for (i in 0 until parts.length()) parts.optJSONObject(i)?.optString("text")?.let { append(it) } } }?.trim().orEmpty()
    return if (raw.isNotBlank()) DjRequestEngine.parseMixDirectiveJson(raw, current.id, next.id) else null
}

internal fun AiDjController.generateDjScript(
    cfg: AiDjConfig,
    current: Track?,
    next: Track?,
    isVibeShift: Boolean,
    isStandalone: Boolean,
    mixLengthMode: MixLengthMode = MixLengthMode.FULL,
    willMidCut: Boolean = false
): ScriptWithDirective {
    val cal = Calendar.getInstance()
    val hour = cal.get(Calendar.HOUR_OF_DAY)
    val dow = cal.get(Calendar.DAY_OF_WEEK)
    val isRu = cfg.language == DjLanguage.RU

    val dayName = if (isRu) when (dow) {
        Calendar.MONDAY -> "понедельник"; Calendar.TUESDAY -> "вторник"; Calendar.WEDNESDAY -> "среда"
        Calendar.THURSDAY -> "четверг"; Calendar.FRIDAY -> "пятница"; Calendar.SATURDAY -> "суббота"; else -> "воскресенье"
    } else when (dow) {
        Calendar.MONDAY -> "Monday"; Calendar.TUESDAY -> "Tuesday"; Calendar.WEDNESDAY -> "Wednesday"
        Calendar.THURSDAY -> "Thursday"; Calendar.FRIDAY -> "Friday"; Calendar.SATURDAY -> "Saturday"; else -> "Sunday"
    }

    val timeHint = when (hour) {
        in 0..4 -> if (isRu) "$dayName, глубокая ночь ($hour:00)" else "$dayName late night ($hour:00)"
        in 5..11 -> if (isRu) "$dayName, утро ($hour:00)" else "$dayName morning ($hour:00)"
        in 12..17 -> if (isRu) "$dayName, день ($hour:00)" else "$dayName afternoon ($hour:00)"
        else -> if (isRu) "$dayName, вечер ($hour:00)" else "$dayName evening ($hour:00)"
    }

    val wantDirectiveJson = !isStandalone && !isVibeShift && current != null && next != null
    val sysText = if (isRu) {
        val persona = when (cfg.persona) {
            DjPersona.NIGHT_FM -> "Ты спокойный ведущий ночного FM-радио. Тёплый, неторопливый, без пафоса."
            DjPersona.SPOTIFY_DJ -> buildString {
                appendLine("Ты персональный AI DJ в точности в стиле Spotify DJ X — спокойный, уверенный, свойский.")
                appendLine("Примеры твоей идеальной подачи:")
                appendLine("- Ладно, сменим волну. Дальше в твоём духе — начнём с Rival.")
                appendLine("- Окей, поехали дальше. Сегодня четверг, самое время поставить Clarx.")
                appendLine("- Хорошо, переключимся. Собрал пару треков в одной связке — первым идёт Geoxor.")
            }
            DjPersona.BRO -> "Ты диджей-кореш с лёгким сухим юмором. Говоришь просто и коротко, без клоунады."
            DjPersona.CUSTOM -> cfg.customPrompt.trim().ifEmpty { "Ты живой персональный AI DJ." }
        }
        buildString {
            appendLine(persona)
            appendLine("Отвечай строго на естественном живом русском (имена артистов и треков оставляй в оригинале).")
            appendLine("Жёсткие правила:")
            appendLine("- Строго 10–18 слов, максимум два коротких предложения: короткий заход + плавный вывод на артиста/трек.")
            appendLine("- Без пафоса, без «улетаем в космос», без перечисления BPM и сухих отчётов из ListenBrainz.")
            appendLine("- Никаких звёздочек, эмодзи, кавычек и ремарок. Не здоровайся заново, если эфир уже идёт.")
            if (wantDirectiveJson) {
                appendLine("ДОПОЛНИТЕЛЬНО: ты управляешь DJ-пультом. Верни СТРОГО валидный JSON без markdown:")
                appendLine("""{"mixStyle":"BASS_SWAP_LONG|FILTER_WASH|ECHO_DROP|VINYL_BRAKE|DROP_SWAP|QUICK_CUT","exitPoint":"MID_BREAKDOWN|OUTRO","entryPoint":"INTRO|PRE_DROP","bars":6,"speech":"твоя реплика 10-18 слов"}""")
                appendLine("Если exitPoint = MID_BREAKDOWN (или режим CLUB_MID), скажи реплику в тему перехвата в середине («не будем затягивать, перехвачу прямо здесь и залетим в…»).")
            }
        }
    } else {
        val persona = when (cfg.persona) {
            DjPersona.NIGHT_FM -> "You are a warm, laid-back late-night FM radio host. Smooth, effortless, unhurried."
            DjPersona.SPOTIFY_DJ -> buildString {
                appendLine("You are Spotify DJ X — effortless, warm, grounded, and conversational.")
                appendLine("Match this exact concise two-beat rhythm:")
                appendLine("- Okay, let's change it up. Up next, it's Wednesday, gotta put on some Rival.")
                appendLine("- Alright, on to something else. Next up, more in your zone — Clarx first.")
                appendLine("- Okay, let's move on. Coming up, a few tracks in the same lane — Geoxor up first.")
            }
            DjPersona.BRO -> "You are a chill friend running the aux with subtle dry humor. Short and natural."
            DjPersona.CUSTOM -> cfg.customPrompt.trim().ifEmpty { "You are a natural personal music DJ." }
        }
        buildString {
            appendLine(persona)
            appendLine("Speak strictly in natural, conversational English.")
            appendLine("Strict rules:")
            appendLine("- Keep it ultra-tight: 10 to 18 words max, in 2 short beats (casual pivot + artist/vibe lead-in).")
            appendLine("- Zero hype clichés, never recite BPM numbers, mention ListenBrainz taste only casually if relevant.")
            appendLine("- No asterisks, emojis, quotes, or stage directions. Don't repeat recent lines.")
            if (wantDirectiveJson) {
                appendLine("ALSO: you control the DJ mixer console. Return ONLY raw JSON (no markdown):")
                appendLine("""{"mixStyle":"BASS_SWAP_LONG|FILTER_WASH|ECHO_DROP|VINYL_BRAKE|DROP_SWAP|QUICK_CUT","exitPoint":"MID_BREAKDOWN|OUTRO","entryPoint":"INTRO|PRE_DROP","bars":6,"speech":"your 10-18 word line"}""")
                appendLine("If exitPoint = MID_BREAKDOWN (or mode is CLUB_MID), tailor the speech to catching the track mid-way at the breakdown ('not gonna drag this one out, catching it right at the break into...').")
            }
        }
    }

    val lastFmCtx = LastFmStore.buildAiContextPrompt(current, next)
    val localCtx = PlaybackStatsStore.buildAiContextPrompt(DjEngine.state.value.allTracks, current, next)
    val activeMood = DjEngine.activeMoodPrompt()
    val userText = buildString {
        if (activeMood.isNotEmpty()) appendLine(if (isRu) "Текущая волна слушателя: $activeMood." else "Active listener vibe wave: $activeMood.")
        appendLine(if (isRu) "Сейчас: $timeHint." else "Now: $timeHint.")
        if (isStandalone) {
            appendLine(if (isRu) "Ситуация: короткий выход в эфир поверх текущего трека." else "Context: brief drop-in over the current track.")
            current?.let { appendLine("Playing: ${it.artist} — ${it.title} (${fmtTrackMeta(it)}).") }
        } else if (isVibeShift) {
            appendLine(if (isRu) "Ситуация: слушатель переключил вайб. Сначала короткая фраза-переключение (3–4 слова), затем сразу подводка к новому артисту/треку." else "Context: listener hit vibe shift. Start with a 3-4 word pivot ('Okay, let's change it up.' / 'Alright, on to something else.') then introduce the next artist/vibe.")
            current?.let { appendLine("Previous: ${it.artist} — ${it.title}.") }
            next?.let { appendLine("Up next: ${it.artist} — ${it.title} (${fmtTrackMeta(it)}).") }
        } else {
            val midHint = when {
                mixLengthMode == MixLengthMode.CLUB_MID || willMidCut ->
                    if (isRu) " (Клубный сет: перехватываем текущий трек в середине на яме!)" else " (Club Set: catching current track mid-way at the breakdown!)"
                mixLengthMode == MixLengthMode.DYNAMIC_AI ->
                    if (isRu) " (Динамический сет: выбери exitPoint MID_BREAKDOWN или OUTRO)" else " (Dynamic AI Set: choose exitPoint MID_BREAKDOWN or OUTRO)"
                else -> ""
            }
            appendLine((if (isRu) "Ситуация: короткая подводка при сведении к следующему треку." else "Context: quick lead-in during a DJ mix to the next track.") + midHint)
            current?.let { appendLine("Current: ${it.artist} — ${it.title} (${fmtTrackMeta(it)}, dur=${it.durationMs / 1000}s${if (it.midOutMs > 0L) ", midBreak=${it.midOutMs / 1000}s" else ""}).") }
            next?.let { appendLine("Up next: ${it.artist} — ${it.title} (${fmtTrackMeta(it)}${if (it.earlyInMs > 0L) ", earlyIn=${it.earlyInMs / 1000}s" else ""}).") }
        }
        val radioTarget = if (isStandalone) current else next
        if (radioTarget?.isRadio == true) {
            appendLine(if (isRu) "ВАЖНО: Этот трек — свежая находка из Радио (его ещё нет в библиотеке слушателя). Представь его естественно как новинку." else "NOTE: This track is a fresh Radio discovery not in the library yet. Introduce it casually as a new find.")
        }
        if (localCtx.isNotEmpty()) {
            appendLine()
            appendLine(localCtx)
        }
        if (lastFmCtx.isNotEmpty()) {
            appendLine()
            appendLine(lastFmCtx)
        }
        val prev = synchronized(recentScripts) { recentScripts.toList() }
        if (prev.isNotEmpty()) {
            appendLine()
            appendLine("Avoid repeating: ${prev.joinToString(" | ")}")
        }
    }

    val genCfg = JSONObject()
        .put("temperature", 0.92)
        .put("maxOutputTokens", if (wantDirectiveJson) 280 else 180)

    val payload = JSONObject()
        .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", sysText))))
        .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", userText)))))
        .put("generationConfig", genCfg)

    val url = "${cfg.effectiveBaseUrl}/v1beta/models/${cfg.effectiveTextModelId}:generateContent"
    val resp = postJson(url, payload, timeoutMs = 30_000, stage = "DJ", apiKey = cfg.effectiveDjKey)
    val raw = resp.optJSONArray("candidates")
        ?.optJSONObject(0)
        ?.optJSONObject("content")
        ?.optJSONArray("parts")
        ?.let { parts ->
            buildString {
                for (i in 0 until parts.length()) {
                    parts.optJSONObject(i)?.optString("text")?.let { append(it) }
                }
            }
        }?.trim().orEmpty()

    if (raw.isBlank()) throw IllegalStateException(AppStrings.current().errEmptyScript)
    if (wantDirectiveJson && current != null && next != null) {
        val dir = DjRequestEngine.parseMixDirectiveJson(raw, current.id, next.id)
        if (dir != null && dir.speech.isNotBlank()) {
            return ScriptWithDirective(dir.speech, dir)
        }
    }
    val clean = raw.replace(Regex("""[*_`#]"""), "").replace("\n", " ").replace(Regex("""\s+"""), " ").trim()
    return ScriptWithDirective(clean, null)
}
