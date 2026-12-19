package com.aidj.app

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class BackupPreview(
    val schemaVersion: Int,
    val appVersion: String,
    val exportedAtMs: Long,
    val hasTheme: Boolean,
    val hasEq: Boolean,
    val eqPresetCount: Int,
    val hasMixerFolders: Boolean,
    val playlistCount: Int,
    val favoriteCount: Int,
    val statsCount: Int,
    val hasAiRadio: Boolean,
    val hasSecrets: Boolean,
    val historyCount: Int = 0
)

data class BackupRestoreOptions(
    val theme: Boolean = true,
    val eqAudio: Boolean = true,
    val mixerFolders: Boolean = true,
    val playlists: Boolean = true,
    val favorites: Boolean = true,
    val stats: Boolean = true,
    val aiRadio: Boolean = true,
    val secrets: Boolean = false,
    val replaceLists: Boolean = false
)

data class BackupRestoreReport(
    val sectionsApplied: Int,
    val matchedFavorites: Int,
    val matchedStats: Int,
    val playlistsImported: Int,
    val playlistsTracksMatched: Int,
    val needDeckRecreate: Boolean,
    val needLibraryRescan: Boolean
)

object BackupManager {
    private const val SCHEMA_VERSION = 1

    private fun norm(s: String): String =
        s.lowercase(Locale.ROOT).replace('ё', 'е').filter { it.isLetterOrDigit() }

    private fun trackDescriptor(t: Track): JSONObject = JSONObject()
        .put("file", t.fileName)
        .put("folder", t.folderPath)
        .put("artist", t.artist)
        .put("title", t.title)

    private class TrackMatcher(allTracks: List<Track>) {
        private val byRel = HashMap<String, Track>(allTracks.size)
        private val byFile = HashMap<String, Track>(allTracks.size)
        private val byMeta = HashMap<String, Track>(allTracks.size)

        init {
            for (t in allTracks) {
                val fn = t.fileName.lowercase(Locale.ROOT)
                if (t.folderPath.isNotBlank() && fn.isNotEmpty()) {
                    byRel.putIfAbsent("${t.folderPath.lowercase(Locale.ROOT)}/$fn", t)
                }
                if (fn.isNotEmpty()) byFile.putIfAbsent(fn, t)
                norm("${t.artist}::${t.title}").takeIf { it.isNotEmpty() }?.let { byMeta.putIfAbsent(it, t) }
            }
        }

        fun find(o: JSONObject): Track? {
            val fn = o.optString("file", "").trim().lowercase(Locale.ROOT)
            val fp = o.optString("folder", "").trim().lowercase(Locale.ROOT)
            if (fp.isNotEmpty() && fn.isNotEmpty()) byRel["$fp/$fn"]?.let { return it }
            if (fn.isNotEmpty()) byFile[fn]?.let { return it }
            val art = o.optString("artist", "").trim()
            val tit = o.optString("title", "").trim()
            return norm("$art::$tit").takeIf { it.isNotEmpty() }?.let { byMeta[it] }
        }
    }

    fun buildBackupJson(ctx: Context, includeSecrets: Boolean): String {
        val app = ctx.applicationContext
        val allTracks = DjEngine.state.value.allTracks
        val byId = allTracks.associateBy { it.id }
        val appVer = runCatching {
            app.packageManager.getPackageInfo(app.packageName, 0).versionName ?: ""
        }.getOrDefault("")

        val th = ThemeStore.config.value
        val themeObj = JSONObject()
            .put("appLanguage", th.appLanguage.name)
            .put("colorMode", th.colorMode.name)
            .put("bgStyle", th.bgStyle.name)
            .put("gradientTint", th.gradientTint.toDouble())
            .put("scrimDarkness", th.scrimDarkness.toDouble())
            .put("gradientAngled", th.gradientAngled)
            .put("coverCornerDp", th.coverCornerDp.toDouble())
            .put("waveformStyle", th.waveformStyle.name)
            .put("showRemaining", th.showRemaining)
            .put("bottomGradStrength", th.bottomGradStrength)
            .put("bottomGradColor", th.bottomGradColor)
            .put("bottomGradForLists", th.bottomGradForLists)
            .put("bgBlurLevel", th.bgBlurLevel)
            .put("bgDetails", th.bgDetails)
            .put("bgIntensity", th.bgIntensity.toDouble())
            .put("bgSaturation", th.bgSaturation.toDouble())
            .put("lyricsOnlineRich", th.lyricsOnlineRich)
            .put("lyricsForcedAlign", th.lyricsForcedAlign)
            .put("lyricsBlurInactive", th.lyricsBlurInactive)
            .put("lyricsCascadeScroll", th.lyricsCascadeScroll)
            .put("lyricsFluidBg", th.lyricsFluidBg)
            .put("lyricsOffsetMs", th.lyricsOffsetMs)
            .put("lyricsFontSize", th.lyricsFontSize.name)
            .put("lyricsWordBreakdown", th.lyricsWordBreakdown)
            .put("lyricsTranslateLang", th.lyricsTranslateLang.name)
            .put("customVolumeHud", th.customVolumeHud)
            .put("coverPulseHalo", th.coverPulseHalo)
            .put("coverStyle", th.coverStyle.name)
            .put("playerActions", th.playerActions.joinToString(",") { it.name })
            .put("lyricsBlurLevel", th.lyricsBlurLevel.name)
            .put("lyricsAlignMode", th.lyricsAlignMode.name)
            .put("lyricsDuetSplit", th.lyricsDuetSplit)
            .put("lyricsFocusPos", th.lyricsFocusPos.name)
            .put("lyricsHighlightStyle", th.lyricsHighlightStyle.name)
            .put("lyricsGlowLevel", th.lyricsGlowLevel.name)
            .put("lyricsSyllableBounce", th.lyricsSyllableBounce)
            .put("lyricsFontFamily", th.lyricsFontFamily.name)
            .put("miniPlayerStyle", th.miniPlayerStyle.name)
            .put("miniProgressPos", th.miniProgressPos.name)
            .put("libraryDensity", th.libraryDensity.name)
            .put("startupScreen", th.startupScreen.name)
            .put("deskClockStyle", th.deskClockStyle.name)
            .put("deskShowSeconds", th.deskShowSeconds)
            .put("deskShowDate", th.deskShowDate)

        val foldersObj = JSONObject()
            .put("mode", TrackRepository.getFolderMode(app).name)
            .put("selected", JSONArray().apply { TrackRepository.getSelectedFolders(app).forEach { put(it) } })

        val favArr = JSONArray().apply {
            FavoritesStore.ids.value.forEach { id ->
                byId[id]?.let { put(trackDescriptor(it)) }
            }
        }

        val statsArr = JSONArray().apply {
            PlaybackStatsStore.stats.value.forEach { (id, st) ->
                if (st.playCount > 0 || st.lastPlayedMs > 0L) {
                    byId[id]?.let { tr ->
                        put(
                            trackDescriptor(tr)
                                .put("c", st.playCount)
                                .put("t", st.lastPlayedMs)
                        )
                    }
                }
            }
        }

        val ai = AiDjStore.config.value
        val aiObj = JSONObject()
            .put("enabled", ai.enabled)
            .put("textModel", ai.textModel.name)
            .put("ttsModel", ai.ttsModel.name)
            .put("customTextModel", ai.customTextModel)
            .put("customTtsModel", ai.customTtsModel)
            .put("economyMode", ai.economyMode)
            .put("economyTts", ai.economyTts.name)
            .put("edgeVoice", ai.edgeVoice.name)
            .put("voice", ai.voice.name)
            .put("language", ai.language.name)
            .put("persona", ai.persona.name)
            .put("customPrompt", ai.customPrompt)
            .put("speakOnVibe", ai.speakOnVibe)
            .put("showSubtitles", ai.showSubtitles)
            .put("radioVoiceFx", ai.radioVoiceFx)
            .put("frequencyMode", ai.frequencyMode.name)
            .put("freqEveryN", ai.freqEveryN)
            .put("freqMinTracks", ai.freqMinTracks)
            .put("freqMaxTracks", ai.freqMaxTracks)
            .put("transitionStyle", ai.transitionStyle.name)

        val libAi = LibraryAiStore.config.value
        val libAiObj = JSONObject()
            .put("provider", libAi.provider.name)
            .put("model", libAi.model)
            .put("baseUrl", libAi.baseUrl)

        val rad = RadioStore.config.value
        val radioObj = JSONObject()
            .put("mode", rad.mode.name)
            .put("mixEveryN", rad.mixEveryN)
            .put("likeToSpotify", rad.likeToSpotify)
            .put("cacheLimitMb", rad.cacheLimitMb)
            .put("lists", RadioStore.exportListsJson())

        val root = JSONObject()
            .put("format", "resona_backup")
            .put("schemaVersion", SCHEMA_VERSION)
            .put("appVersion", appVer)
            .put("exportedAtMs", System.currentTimeMillis())
            .put("theme", themeObj)
            .put("lyricsTranslator", LyricsTranslateStore.exportBackupJson())
            .put("eqAudio", EqStore.exportBackupJson())
            .put("mixer", DjEngine.exportMixerJson())
            .put("folders", foldersObj)
            .put("playlists", PlaylistStore.exportCustomPlaylistsJson(allTracks))
            .put("favorites", favArr)
            .put("stats", statsArr)
            .put("listeningHistory", LocalStatsStore.exportBackupJson())
            .put("aiDj", aiObj)
            .put("libraryAi", libAiObj)
            .put("radio", radioObj)
            .put("trackOverrides", TrackMetaStore.exportPortableBackupJson(allTracks))

        if (includeSecrets) {
            val lfm = LastFmStore.state.value
            val sec = JSONObject()
                .put("djApiKey", ai.djApiKey)
                .put("libraryAiKey", libAi.apiKey)
                .put("ttsApiKey", ai.ttsApiKey)
                .put("baseUrl", ai.baseUrl)
                .put("spicyLyricsKey", th.spicyLyricsKey)
                .put("lyricsTrKeys", LyricsTranslateStore.exportSecretsJson())
                .put("radioServerUrl", rad.serverUrl)
                .put("radioServerKey", rad.serverKey)
                .put("lfmUser", lfm.username)
                .put("lfmKey", lfm.apiKey)
                .put("lfmSecret", lfm.apiSecret)
                .put("lfmSession", lfm.sessionKey)
                .put("lfmScrobbleOn", lfm.scrobbleEnabled)
            root.put("secrets", sec)
        }
        return root.toString(2)
    }

    fun inspectBackupJson(raw: String): BackupPreview? = runCatching {
        val o = JSONObject(raw)
        if (o.optString("format") != "resona_backup" && !o.has("theme") && !o.has("eqAudio")) return null
        val eqObj = o.optJSONObject("eqAudio")
        BackupPreview(
            schemaVersion = o.optInt("schemaVersion", 1),
            appVersion = o.optString("appVersion", "?"),
            exportedAtMs = o.optLong("exportedAtMs", 0L),
            hasTheme = o.has("theme"),
            hasEq = eqObj != null,
            eqPresetCount = eqObj?.optJSONArray("customPresets")?.length() ?: 0,
            hasMixerFolders = o.has("mixer") || o.has("folders"),
            playlistCount = o.optJSONArray("playlists")?.length() ?: 0,
            favoriteCount = o.optJSONArray("favorites")?.length() ?: 0,
            statsCount = o.optJSONArray("stats")?.length() ?: 0,
            hasAiRadio = o.has("aiDj") || o.has("radio") || o.has("libraryAi"),
            hasSecrets = o.has("secrets"),
            historyCount = o.optJSONArray("listeningHistory")?.length() ?: 0
        )
    }.getOrNull()

    fun restoreBackup(ctx: Context, raw: String, opts: BackupRestoreOptions): BackupRestoreReport {
        val app = ctx.applicationContext
        val root = JSONObject(raw)

        var applied = 0
        var matchedFavs = 0
        var matchedStats = 0
        var plCount = 0
        var plTracksMatched = 0
        var needRecreate = false
        var needRescan = false

        if (opts.mixerFolders) {
            var did = false
            root.optJSONObject("mixer")?.let { m -> DjEngine.importMixerJson(m); did = true }
            root.optJSONObject("folders")?.let { f ->
                val mode = runCatching { FolderMode.valueOf(f.optString("mode", "AUTO")) }.getOrDefault(FolderMode.AUTO)
                val sel = LinkedHashSet<String>()
                f.optJSONArray("selected")?.let { arr ->
                    for (i in 0 until arr.length()) arr.optString(i).takeIf { it.isNotBlank() }?.let { sel.add(it) }
                }
                TrackRepository.setFolders(app, mode, sel)
                needRescan = true
                did = true
            }
            if (did) applied++
        }

        val needMatch = opts.playlists || opts.favorites || opts.stats || root.has("trackOverrides")
        val allTracks = if (needMatch && (needRescan || DjEngine.state.value.allTracks.isEmpty())) {
            runCatching { TrackRepository.scanTracks(app) }.getOrElse { DjEngine.state.value.allTracks }
        } else {
            DjEngine.state.value.allTracks
        }
        val matcher = TrackMatcher(allTracks)
        root.optJSONArray("trackOverrides")?.let { arr ->
            if (TrackMetaStore.importPortableBackupJson(app, arr, opts.replaceLists) { matcher.find(it)?.id } > 0) needRescan = true
        } ?: root.optJSONObject("trackOverrides")?.let { to ->
            TrackMetaStore.importBackupJson(app, to, replace = opts.replaceLists); needRescan = true
        }

        if (opts.theme) {
            root.optJSONObject("theme")?.let { t ->
                ThemeStore.update { cur ->
                    cur.copy(
                        appLanguage = runCatching { AppLanguage.valueOf(t.optString("appLanguage", cur.appLanguage.name)) }.getOrDefault(cur.appLanguage),
                        colorMode = runCatching { ThemeColorMode.valueOf(t.optString("colorMode", cur.colorMode.name)) }.getOrDefault(cur.colorMode),
                        bgStyle = runCatching { BgStyle.valueOf(t.optString("bgStyle", cur.bgStyle.name)) }.getOrDefault(cur.bgStyle),
                        gradientTint = t.optDouble("gradientTint", cur.gradientTint.toDouble()).toFloat().coerceIn(0f, 1f),
                        scrimDarkness = t.optDouble("scrimDarkness", cur.scrimDarkness.toDouble()).toFloat().coerceIn(0.15f, 0.85f),
                        gradientAngled = t.optBoolean("gradientAngled", cur.gradientAngled),
                        coverCornerDp = t.optDouble("coverCornerDp", cur.coverCornerDp.toDouble()).toFloat().coerceIn(8f, 34f),
                        waveformStyle = runCatching { WaveformStyle.valueOf(t.optString("waveformStyle", cur.waveformStyle.name)) }.getOrDefault(cur.waveformStyle),
                        showRemaining = t.optBoolean("showRemaining", cur.showRemaining),
                        bottomGradStrength = t.optInt("bottomGradStrength", cur.bottomGradStrength).coerceIn(0, 10),
                        bottomGradColor = t.optInt("bottomGradColor", cur.bottomGradColor),
                        bottomGradForLists = t.optBoolean("bottomGradForLists", cur.bottomGradForLists),
                        bgBlurLevel = t.optInt("bgBlurLevel", cur.bgBlurLevel).coerceIn(1, 10),
                        bgDetails = t.optInt("bgDetails", cur.bgDetails).coerceIn(1, 10),
                        bgIntensity = t.optDouble("bgIntensity", cur.bgIntensity.toDouble()).toFloat().coerceIn(0.25f, 1.25f),
                        bgSaturation = t.optDouble("bgSaturation", cur.bgSaturation.toDouble()).toFloat().coerceIn(0f, 2f),
                        lyricsOnlineRich = t.optBoolean("lyricsOnlineRich", cur.lyricsOnlineRich),
                        lyricsForcedAlign = t.optBoolean("lyricsForcedAlign", cur.lyricsForcedAlign),
                        lyricsBlurInactive = t.optBoolean("lyricsBlurInactive", cur.lyricsBlurInactive),
                        lyricsCascadeScroll = t.optBoolean("lyricsCascadeScroll", cur.lyricsCascadeScroll),
                        lyricsFluidBg = t.optBoolean("lyricsFluidBg", cur.lyricsFluidBg),
                        lyricsOffsetMs = t.optInt("lyricsOffsetMs", cur.lyricsOffsetMs).coerceIn(-400, 400),
                        lyricsFontSize = runCatching { LyricsFontSize.valueOf(t.optString("lyricsFontSize", cur.lyricsFontSize.name)) }.getOrDefault(cur.lyricsFontSize),
                        lyricsWordBreakdown = t.optBoolean("lyricsWordBreakdown", cur.lyricsWordBreakdown),
                        lyricsTranslateLang = runCatching { LyricsTranslateLang.valueOf(t.optString("lyricsTranslateLang", cur.lyricsTranslateLang.name)) }.getOrDefault(cur.lyricsTranslateLang),
                        customVolumeHud = t.optBoolean("customVolumeHud", cur.customVolumeHud),
                        coverPulseHalo = t.optBoolean("coverPulseHalo", cur.coverPulseHalo),
                        coverStyle = runCatching { CoverStyle.valueOf(t.optString("coverStyle", cur.coverStyle.name)) }.getOrDefault(cur.coverStyle),
                        playerActions = if (t.has("playerActions")) parsePlayerActions(t.optString("playerActions")) else cur.playerActions,
                        lyricsBlurLevel = if (t.has("lyricsBlurLevel")) runCatching { LyricsBlurLevel.valueOf(t.optString("lyricsBlurLevel")) }.getOrDefault(cur.lyricsBlurLevel) else if (t.optBoolean("lyricsBlurInactive", true)) LyricsBlurLevel.SOFT else LyricsBlurLevel.OFF,
                        lyricsAlignMode = runCatching { LyricsAlignMode.valueOf(t.optString("lyricsAlignMode", cur.lyricsAlignMode.name)) }.getOrDefault(cur.lyricsAlignMode),
                        lyricsDuetSplit = t.optBoolean("lyricsDuetSplit", cur.lyricsDuetSplit),
                        lyricsFocusPos = runCatching { LyricsFocusPos.valueOf(t.optString("lyricsFocusPos", cur.lyricsFocusPos.name)) }.getOrDefault(cur.lyricsFocusPos),
                        lyricsHighlightStyle = runCatching { LyricsHighlightStyle.valueOf(t.optString("lyricsHighlightStyle", cur.lyricsHighlightStyle.name)) }.getOrDefault(cur.lyricsHighlightStyle),
                        lyricsGlowLevel = runCatching { LyricsGlowLevel.valueOf(t.optString("lyricsGlowLevel", cur.lyricsGlowLevel.name)) }.getOrDefault(cur.lyricsGlowLevel),
                        lyricsSyllableBounce = t.optBoolean("lyricsSyllableBounce", cur.lyricsSyllableBounce),
                        lyricsFontFamily = runCatching { LyricsFontFamily.valueOf(t.optString("lyricsFontFamily", cur.lyricsFontFamily.name)) }.getOrDefault(cur.lyricsFontFamily),
                        miniPlayerStyle = runCatching { MiniPlayerStyle.valueOf(t.optString("miniPlayerStyle", cur.miniPlayerStyle.name)) }.getOrDefault(cur.miniPlayerStyle),
                        miniProgressPos = runCatching { MiniProgressPos.valueOf(t.optString("miniProgressPos", cur.miniProgressPos.name)) }.getOrDefault(cur.miniProgressPos),
                        libraryDensity = runCatching { LibraryDensity.valueOf(t.optString("libraryDensity", cur.libraryDensity.name)) }.getOrDefault(cur.libraryDensity),
                        startupScreen = runCatching { StartupScreen.valueOf(t.optString("startupScreen", cur.startupScreen.name)) }.getOrDefault(cur.startupScreen),
                        deskClockStyle = runCatching { DeskClockStyle.valueOf(t.optString("deskClockStyle", cur.deskClockStyle.name)) }.getOrDefault(cur.deskClockStyle),
                        deskShowSeconds = t.optBoolean("deskShowSeconds", cur.deskShowSeconds),
                        deskShowDate = t.optBoolean("deskShowDate", cur.deskShowDate)
                    )
                }
                applied++
            }
            root.optJSONObject("lyricsTranslator")?.let { lt ->
                LyricsTranslateStore.importBackupJson(lt)
            }
        }

        if (opts.eqAudio) {
            root.optJSONObject("eqAudio")?.let { eq ->
                if (EqStore.importBackupJson(app, eq, replacePresets = opts.replaceLists)) needRecreate = true
                applied++
            }
        }

        if (opts.playlists) {
            root.optJSONArray("playlists")?.let { arr ->
                val (pc, tm) = PlaylistStore.importCustomPlaylistsJson(app, arr, allTracks, replace = opts.replaceLists)
                plCount = pc; plTracksMatched = tm
                applied++
            }
        }

        if (opts.favorites) {
            root.optJSONArray("favorites")?.let { arr ->
                val ids = LinkedHashSet<Long>()
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { d -> matcher.find(d)?.let { ids.add(it.id) } }
                }
                FavoritesStore.replaceOrMerge(ids, replace = opts.replaceLists)
                matchedFavs = ids.size
                applied++
            }
        }

        if (opts.stats) {
            var didStats = false
            root.optJSONArray("stats")?.let { arr ->
                val map = HashMap<Long, TrackPlayStat>()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val tr = matcher.find(o) ?: continue
                    val c = o.optInt("c", 0).coerceAtLeast(0)
                    val t = o.optLong("t", 0L).coerceAtLeast(0L)
                    if (c > 0 || t > 0L) map[tr.id] = TrackPlayStat(c, t)
                }
                PlaybackStatsStore.importStats(map, replace = opts.replaceLists)
                matchedStats = map.size
                didStats = true
            }
            root.optJSONArray("listeningHistory")?.let { arr ->
                val imported = LocalStatsStore.importBackupJson(app, arr, replace = opts.replaceLists) { matcher.find(it)?.id }
                if (imported > 0 || opts.replaceLists) didStats = true
            }
            if (didStats) applied++
        }

        if (opts.aiRadio) {
            var did = false
            root.optJSONObject("aiDj")?.let { a ->
                AiDjStore.update { cur ->
                    cur.copy(
                        enabled = a.optBoolean("enabled", cur.enabled),
                        textModel = runCatching { GeminiTextModel.valueOf(a.optString("textModel", cur.textModel.name)) }.getOrDefault(cur.textModel),
                        ttsModel = runCatching { GeminiTtsModel.valueOf(a.optString("ttsModel", cur.ttsModel.name)) }.getOrDefault(cur.ttsModel),
                        customTextModel = a.optString("customTextModel", cur.customTextModel),
                        customTtsModel = a.optString("customTtsModel", cur.customTtsModel),
                        economyMode = a.optBoolean("economyMode", cur.economyMode),
                        economyTts = runCatching { EconomyTtsEngine.valueOf(a.optString("economyTts", cur.economyTts.name)) }.getOrDefault(cur.economyTts),
                        edgeVoice = runCatching { EdgeVoice.valueOf(a.optString("edgeVoice", cur.edgeVoice.name)) }.getOrDefault(cur.edgeVoice),
                        voice = runCatching { GeminiVoice.valueOf(a.optString("voice", cur.voice.name)) }.getOrDefault(cur.voice),
                        language = runCatching { DjLanguage.valueOf(a.optString("language", cur.language.name)) }.getOrDefault(cur.language),
                        persona = runCatching { DjPersona.valueOf(a.optString("persona", cur.persona.name)) }.getOrDefault(cur.persona),
                        customPrompt = a.optString("customPrompt", cur.customPrompt),
                        speakOnVibe = a.optBoolean("speakOnVibe", cur.speakOnVibe),
                        showSubtitles = a.optBoolean("showSubtitles", cur.showSubtitles),
                        radioVoiceFx = a.optBoolean("radioVoiceFx", cur.radioVoiceFx),
                        frequencyMode = runCatching { DjFrequencyMode.valueOf(a.optString("frequencyMode", cur.frequencyMode.name)) }.getOrDefault(cur.frequencyMode),
                        freqEveryN = a.optInt("freqEveryN", cur.freqEveryN).coerceIn(1, 20),
                        freqMinTracks = a.optInt("freqMinTracks", cur.freqMinTracks).coerceIn(1, 20),
                        freqMaxTracks = a.optInt("freqMaxTracks", cur.freqMaxTracks).coerceIn(a.optInt("freqMinTracks", cur.freqMinTracks).coerceIn(1, 20), 20),
                        transitionStyle = runCatching { DjTransitionStyle.valueOf(a.optString("transitionStyle", cur.transitionStyle.name)) }.getOrDefault(cur.transitionStyle)
                    )
                }
                did = true
            }
            root.optJSONObject("libraryAi")?.let { la ->
                LibraryAiStore.update { cur ->
                    cur.copy(
                        provider = runCatching { LibraryAiProvider.valueOf(la.optString("provider", cur.provider.name)) }.getOrDefault(cur.provider),
                        model = la.optString("model", cur.model),
                        baseUrl = la.optString("baseUrl", cur.baseUrl)
                    )
                }
                did = true
            }
            root.optJSONObject("radio")?.let { r ->
                RadioStore.update { cur ->
                    cur.copy(
                        mode = runCatching { RadioMode.valueOf(r.optString("mode", cur.mode.name)) }.getOrDefault(cur.mode),
                        mixEveryN = r.optInt("mixEveryN", cur.mixEveryN).coerceIn(1, 5),
                        likeToSpotify = r.optBoolean("likeToSpotify", cur.likeToSpotify),
                        cacheLimitMb = r.optInt("cacheLimitMb", cur.cacheLimitMb).coerceIn(60, 500)
                    )
                }
                r.optJSONObject("lists")?.let { l -> RadioStore.importListsJson(l, replace = opts.replaceLists) }
                did = true
            }
            if (did) applied++
        }

        if (opts.secrets) {
            root.optJSONObject("secrets")?.let { s ->
                AiDjStore.update { cur ->
                    cur.copy(
                        djApiKey = s.optString("djApiKey", cur.djApiKey),
                        ttsApiKey = s.optString("ttsApiKey", cur.ttsApiKey),
                        baseUrl = s.optString("baseUrl", cur.baseUrl)
                    )
                }
                LibraryAiStore.update { cur ->
                    cur.copy(apiKey = s.optString("libraryAiKey", cur.apiKey))
                }
                ThemeStore.update { cur ->
                    cur.copy(spicyLyricsKey = s.optString("spicyLyricsKey", cur.spicyLyricsKey))
                }
                s.optJSONObject("lyricsTrKeys")?.let { ltk ->
                    LyricsTranslateStore.importSecretsJson(ltk)
                }
                RadioStore.update { cur ->
                    cur.copy(
                        serverUrl = s.optString("radioServerUrl", cur.serverUrl),
                        serverKey = s.optString("radioServerKey", cur.serverKey)
                    )
                }
                val u = s.optString("lfmUser", "")
                val k = s.optString("lfmKey", "")
                val sec = s.optString("lfmSecret", "")
                val sk = s.optString("lfmSession", "")
                if (u.isNotBlank() || k.isNotBlank() || sk.isNotBlank()) {
                    LastFmStore.importCredentials(u, k, sec, sk, s.optBoolean("lfmScrobbleOn", true))
                }
                applied++
            }
        }

        return BackupRestoreReport(applied, matchedFavs, matchedStats, plCount, plTracksMatched, needRecreate, needRescan)
    }
}

@Composable
fun BackupImportDialog(
    preview: BackupPreview,
    accent: Color,
    onConfirm: (BackupRestoreOptions) -> Unit,
    onDismiss: () -> Unit
) {
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    val view = LocalView.current

    var opts by remember(preview) {
        mutableStateOf(
            BackupRestoreOptions(
                theme = preview.hasTheme,
                eqAudio = preview.hasEq,
                mixerFolders = preview.hasMixerFolders,
                playlists = preview.playlistCount > 0,
                favorites = preview.favoriteCount > 0,
                stats = preview.statsCount > 0 || preview.historyCount > 0,
                aiRadio = preview.hasAiRadio,
                secrets = false,
                replaceLists = false
            )
        )
    }

    val dateStr = remember(preview.exportedAtMs) {
        if (preview.exportedAtMs > 0L) SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()).format(Date(preview.exportedAtMs))
        else "—"
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF141824),
        titleContentColor = Color.White,
        textContentColor = Color.White,
        title = {
            Column {
                Text(if (en) "Restore Backup" else "Восстановить бэкап", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Text(
                    "Resona v${preview.appVersion} · $dateStr",
                    color = accent, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold
                )
            }
        },
        text = {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (preview.hasTheme) {
                    BackupCheckRow(
                        if (en) "Theme & Lyrics settings" else "Тема и настройки текстов",
                        null, opts.theme, accent
                    ) { opts = opts.copy(theme = it) }
                }
                if (preview.hasEq) {
                    BackupCheckRow(
                        if (en) "Equalizer, DSP & Device profiles" else "Эквалайзер, DSP и профили",
                        if (preview.eqPresetCount > 0) (if (en) "${preview.eqPresetCount} custom presets" else "Своих пресетов: ${preview.eqPresetCount}") else null,
                        opts.eqAudio, accent
                    ) { opts = opts.copy(eqAudio = it) }
                }
                if (preview.hasMixerFolders) {
                    BackupCheckRow(
                        if (en) "DJ Mixer & Music folders" else "DJ-микшер и папки музыки",
                        null, opts.mixerFolders, accent
                    ) { opts = opts.copy(mixerFolders = it) }
                }
                if (preview.playlistCount > 0) {
                    BackupCheckRow(
                        if (en) "Custom Playlists (${preview.playlistCount})" else "Свои плейлисты (${preview.playlistCount})",
                        null, opts.playlists, accent
                    ) { opts = opts.copy(playlists = it) }
                }
                if (preview.favoriteCount > 0) {
                    BackupCheckRow(
                        if (en) "Favorites (${preview.favoriteCount})" else "Избранное (${preview.favoriteCount})",
                        null, opts.favorites, accent
                    ) { opts = opts.copy(favorites = it) }
                }
                if (preview.statsCount > 0 || preview.historyCount > 0) {
                    BackupCheckRow(
                        if (en) "Listening stats (${preview.statsCount})" else "Статистика прослушиваний (${preview.statsCount})",
                        if (preview.historyCount > 0) (if (en) "History entries: ${preview.historyCount}" else "Записей в хронологии: ${preview.historyCount}") else null,
                        opts.stats, accent
                    ) { opts = opts.copy(stats = it) }
                }
                if (preview.hasAiRadio) {
                    BackupCheckRow(
                        if (en) "AI DJ & Radio preferences" else "Настройки AI DJ и Радио",
                        null, opts.aiRadio, accent
                    ) { opts = opts.copy(aiRadio = it) }
                }
                if (preview.hasSecrets) {
                    BackupCheckRow(
                        if (en) "API keys & ListenBrainz token" else "API-ключи и токен ListenBrainz",
                        if (en) "Included in this backup" else "Есть в этом файле бэкапа",
                        opts.secrets, Color(0xFFF59E0B)
                    ) { opts = opts.copy(secrets = it) }
                }

                Spacer(Modifier.height(4.dp))
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                        .background(Color.White.copy(alpha = 0.05f))
                        .clickable { Haptics.tick(ctx, view); opts = opts.copy(replaceLists = !opts.replaceLists) }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(
                            if (en) "Replace existing lists" else "Заменить текущие списки",
                            color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            if (opts.replaceLists) (if (en) "Overwrites favorites, playlists & presets" else "Перезапишет избранное, плейлисты и пресеты")
                            else (if (en) "Merges safely with current data" else "Аккуратно объединит с текущими"),
                            color = Color.White.copy(alpha = 0.54f), fontSize = 10.5.sp
                        )
                    }
                    Switch(
                        checked = opts.replaceLists,
                        onCheckedChange = { opts = opts.copy(replaceLists = it) },
                        colors = SwitchDefaults.colors(checkedTrackColor = accent, checkedThumbColor = Color(0xFF0A0B0F))
                    )
                }
            }
        },
        confirmButton = {
            val anySelected = opts.theme || opts.eqAudio || opts.mixerFolders || opts.playlists || opts.favorites || opts.stats || opts.aiRadio || opts.secrets
            Button(
                onClick = { Haptics.snap(ctx, view); onConfirm(opts) },
                enabled = anySelected,
                colors = ButtonDefaults.buttonColors(containerColor = accent)
            ) {
                Text(if (en) "Restore" else "Восстановить", color = Color(0xFF0A0B0F), fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(if (en) "Cancel" else "Отмена", color = Color.White.copy(alpha = 0.7f))
            }
        }
    )
}

@Composable
private fun BackupCheckRow(
    title: String,
    sub: String?,
    checked: Boolean,
    accent: Color,
    onToggle: (Boolean) -> Unit
) {
    val ctx = LocalContext.current
    val view = LocalView.current
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
            .background(if (checked) accent.copy(alpha = 0.12f) else Color.White.copy(alpha = 0.04f))
            .border(0.6.dp, if (checked) accent.copy(alpha = 0.38f) else Color.White.copy(alpha = 0.08f), RoundedCornerShape(10.dp))
            .clickable { Haptics.tick(ctx, view); onToggle(!checked) }
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(
            checked = checked,
            onCheckedChange = null,
            colors = CheckboxDefaults.colors(checkedColor = accent, checkmarkColor = Color(0xFF0A0B0F), uncheckedColor = Color.White.copy(alpha = 0.45f))
        )
        Spacer(Modifier.width(6.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = Color.White, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
            if (!sub.isNullOrBlank()) {
                Text(sub, color = Color.White.copy(alpha = 0.56f), fontSize = 10.5.sp)
            }
        }
    }
}
