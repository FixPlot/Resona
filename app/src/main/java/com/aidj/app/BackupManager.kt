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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

data class BackupExportOptions(
    val themeUi: Boolean = true,
    val eqAudio: Boolean = true,
    val libraryLists: Boolean = true,
    val statsMeta: Boolean = true,
    val lyricsData: Boolean = true,
    val aiRadio: Boolean = true,
    val secrets: Boolean = false
)

data class BackupExportStats(
    val visPresets: Int = 0,
    val hasCustomFont: Boolean = false,
    val eqPresets: Int = 0,
    val playlists: Int = 0,
    val favorites: Int = 0,
    val covers: Int = 0,
    val stats: Int = 0,
    val history: Int = 0,
    val moods: Int = 0,
    val genres: Int = 0,
    val hasAudioIndex: Boolean = false,
    val lyricsFiles: Int = 0
)

data class BackupPreview(
    val schemaVersion: Int,
    val appVersion: String,
    val exportedAtMs: Long,
    val isArchive: Boolean = false,
    val hasTheme: Boolean = false,
    val hasVisualizer: Boolean = false,
    val visPresetCount: Int = 0,
    val hasCustomFont: Boolean = false,
    val hasEq: Boolean = false,
    val eqPresetCount: Int = 0,
    val hasMixerFolders: Boolean = false,
    val playlistCount: Int = 0,
    val favoriteCount: Int = 0,
    val coverCount: Int = 0,
    val statsCount: Int = 0,
    val historyCount: Int = 0,
    val moodCount: Int = 0,
    val genreCount: Int = 0,
    val hasAudioIndex: Boolean = false,
    val hasTasteGraph: Boolean = false,
    val lyricsFileCount: Int = 0,
    val hasAiRadio: Boolean = false,
    val hasSecrets: Boolean = false
)

data class BackupRestoreOptions(
    val themeUi: Boolean = true,
    val eqAudio: Boolean = true,
    val libraryLists: Boolean = true,
    val statsMeta: Boolean = true,
    val lyricsData: Boolean = true,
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
    val filesRestored: Int = 0,
    val needDeckRecreate: Boolean = false,
    val needLibraryRescan: Boolean = false
)

object BackupManager {
    private const val SCHEMA_VERSION = 2
    private const val MANIFEST_NAME = "manifest.json"

    @Volatile var pendingExportOptions: BackupExportOptions = BackupExportOptions()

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

    private fun exportPrefsJson(ctx: Context, name: String, excludeKeys: Set<String> = emptySet()): JSONObject {
        val sp = ctx.applicationContext.getSharedPreferences(name, Context.MODE_PRIVATE)
        val out = JSONObject()
        sp.all.forEach { (k, v) ->
            if (k in excludeKeys || v == null) return@forEach
            val item = JSONObject()
            when (v) {
                is Boolean -> item.put("t", "b").put("v", v)
                is Int -> item.put("t", "i").put("v", v)
                is Long -> item.put("t", "l").put("v", v)
                is Float -> item.put("t", "f").put("v", v.toDouble())
                is String -> item.put("t", "s").put("v", v)
                is Set<*> -> item.put("t", "ss").put("v", JSONArray().apply { v.forEach { if (it is String) put(it) } })
                else -> return@forEach
            }
            out.put(k, item)
        }
        return out
    }

    private fun importPrefsJson(ctx: Context, name: String, obj: JSONObject, replace: Boolean, excludeKeys: Set<String> = emptySet()) {
        val sp = ctx.applicationContext.getSharedPreferences(name, Context.MODE_PRIVATE)
        val ed = sp.edit()
        if (replace) {
            sp.all.keys.forEach { k -> if (k !in excludeKeys) ed.remove(k) }
        }
        val it = obj.keys()
        while (it.hasNext()) {
            val k = it.next()
            if (k in excludeKeys) continue
            val item = obj.optJSONObject(k) ?: continue
            when (item.optString("t")) {
                "b" -> ed.putBoolean(k, item.optBoolean("v"))
                "i" -> ed.putInt(k, item.optInt("v"))
                "l" -> ed.putLong(k, item.optLong("v"))
                "f" -> ed.putFloat(k, item.optDouble("v").toFloat())
                "s" -> ed.putString(k, item.optString("v"))
                "ss" -> {
                    val arr = item.optJSONArray("v")
                    val set = LinkedHashSet<String>()
                    if (arr != null) for (i in 0 until arr.length()) arr.optString(i).let { set.add(it) }
                    ed.putStringSet(k, set)
                }
            }
        }
        ed.apply()
    }

    fun collectExportStats(ctx: Context): BackupExportStats {
        val app = ctx.applicationContext
        val allTracks = DjEngine.state.value.allTracks
        val lyrCnt = listOf("lyrics", "lyrics_rich", "lyrics_aligned", "lyrics_tr").sumOf { dirName ->
            val d = File(app.filesDir, dirName)
            d.listFiles { f -> f.isFile && !f.name.endsWith(".tmp") && !f.name.contains(".miss_") }?.size ?: 0
        }
        return BackupExportStats(
            visPresets = VisualizerStore.presets.value.count { it.isCustom },
            hasCustomFont = File(app.filesDir, "custom_lyrics_font.ttf").let { it.exists() && it.length() > 1024L },
            eqPresets = EqStore.customPresets.value.size,
            playlists = PlaylistStore.exportCustomPlaylistsJson(allTracks).length(),
            favorites = FavoritesStore.ids.value.size,
            covers = TrackMetaStore.coversDir(app).listFiles { f -> f.isFile && f.name.endsWith(".jpg") }?.size ?: 0,
            stats = PlaybackStatsStore.stats.value.size,
            history = LocalStatsStore.events.value.size,
            moods = TrackMoodStore.trackMoods.value.size,
            genres = GenreStore.artistGenres.value.size,
            hasAudioIndex = File(app.filesDir, "dj_index.json").let { it.exists() && it.length() > 4L },
            lyricsFiles = lyrCnt
        )
    }

    private fun extractLeadingTrackId(fileName: String): Long? {
        val base = fileName.substringBeforeLast('.')
        val head = base.substringBefore('_')
        return head.toLongOrNull()
    }

    private fun writeZipFileEntry(zos: ZipOutputStream, entryName: String, file: File) {
        if (!file.exists() || !file.isFile || file.length() <= 0L) return
        zos.putNextEntry(ZipEntry(entryName))
        FileInputStream(file).use { ins -> ins.copyTo(zos, 32768) }
        zos.closeEntry()
    }

    private fun writeZipBytesEntry(zos: ZipOutputStream, entryName: String, bytes: ByteArray) {
        zos.putNextEntry(ZipEntry(entryName))
        zos.write(bytes)
        zos.closeEntry()
    }

    fun exportBackupToStream(ctx: Context, out: OutputStream, opts: BackupExportOptions): Boolean {
        val app = ctx.applicationContext
        val allTracks = DjEngine.state.value.allTracks
        val byId = allTracks.associateBy { it.id }
        val referencedIds = LinkedHashSet<Long>()
        val filesToPack = ArrayList<Pair<String, File>>()

        fun registerFile(zipPath: String, file: File, idFromName: Boolean = false) {
            if (!file.exists() || !file.isFile || file.length() <= 0L) return
            filesToPack.add(zipPath to file)
            if (idFromName) extractLeadingTrackId(file.name)?.let { referencedIds.add(it) }
        }

        val appVer = runCatching {
            app.packageManager.getPackageInfo(app.packageName, 0).versionName ?: ""
        }.getOrDefault("")

        val root = JSONObject()
            .put("format", "resona_backup")
            .put("schemaVersion", SCHEMA_VERSION)
            .put("appVersion", appVer)
            .put("exportedAtMs", System.currentTimeMillis())

        val th = ThemeStore.config.value
        if (opts.themeUi) {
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
                .put("deskClockStyle", th.deskClockStyle.name)
                .put("deskShowSeconds", th.deskShowSeconds)
                .put("deskShowDate", th.deskShowDate)
                .put("customAccentColor", th.customAccentColor)
                .put("applyFontToUi", th.applyFontToUi)
                .put("marqueeTrackTitle", th.marqueeTrackTitle)
                .put("themeMode", th.themeMode.name)
                .put("customLyricsFontName", app.getSharedPreferences("ai_dj_theme", Context.MODE_PRIVATE).getString("customLyricsFontName", "") ?: "")
            root.put("theme", themeObj)
            root.put("lyricsTranslator", LyricsTranslateStore.exportBackupJson())
            root.put("visualizerPrefs", exportPrefsJson(app, "ai_dj_visualizer"))
            root.put("uiPrefs", exportPrefsJson(app, "ai_dj_ui"))
            root.put("connectPrefs", exportPrefsJson(app, "ai_dj_connect", excludeKeys = setOf("lan_pin")))
            root.put("jamPrefs", exportPrefsJson(app, "ai_dj_jam"))
            root.put("updaterPrefs", exportPrefsJson(app, "ai_dj_updater"))
            registerFile("files/visualizer_presets.json", File(app.filesDir, "visualizer_presets.json"))
            registerFile("files/custom_lyrics_font.ttf", File(app.filesDir, "custom_lyrics_font.ttf"))
        }

        if (opts.eqAudio) {
            root.put("eqAudio", EqStore.exportBackupJson())
        }

        if (opts.libraryLists) {
            val foldersObj = JSONObject()
                .put("mode", TrackRepository.getFolderMode(app).name)
                .put("selected", JSONArray().apply { TrackRepository.getSelectedFolders(app).forEach { put(it) } })
            val favArr = JSONArray().apply {
                FavoritesStore.ids.value.forEach { id -> byId[id]?.let { put(trackDescriptor(it)) } }
            }
            root.put("mixer", DjEngine.exportMixerJson())
            root.put("folders", foldersObj)
            root.put("playlists", PlaylistStore.exportCustomPlaylistsJson(allTracks))
            root.put("favorites", favArr)
            root.put("trackOverrides", TrackMetaStore.exportPortableBackupJson(allTracks))
            TrackMetaStore.coversDir(app).listFiles { f -> f.isFile && f.name.endsWith(".jpg") && f.length() > 128L }?.forEach { f ->
                registerFile("files/custom_covers/${f.name}", f, idFromName = true)
            }
        }

        if (opts.statsMeta) {
            val statsArr = JSONArray().apply {
                PlaybackStatsStore.stats.value.forEach { (id, st) ->
                    if (st.playCount > 0 || st.lastPlayedMs > 0L) {
                        byId[id]?.let { tr -> put(trackDescriptor(tr).put("c", st.playCount).put("t", st.lastPlayedMs)) }
                    }
                }
            }
            root.put("stats", statsArr)
            root.put("listeningHistory", LocalStatsStore.exportBackupJson())
            registerFile("files/track_moods_v1.json", File(app.filesDir, "track_moods_v1.json"))
            registerFile("files/artist_genres_v4.json", File(app.filesDir, "artist_genres_v4.json"))
            registerFile("files/dj_index.json", File(app.filesDir, "dj_index.json"))

            val tgFile = File(app.filesDir, "taste_graph_manual.json")
            if (tgFile.exists() && tgFile.length() > 4L) {
                runCatching {
                    val tgRoot = JSONObject(tgFile.readText(Charsets.UTF_8))
                    tgRoot.optJSONArray("t")?.let { arr ->
                        for (i in 0 until arr.length()) {
                            arr.optJSONObject(i)?.let { o ->
                                o.optLong("a", 0L).takeIf { it > 0L }?.let { referencedIds.add(it) }
                                o.optLong("b", 0L).takeIf { it > 0L }?.let { referencedIds.add(it) }
                            }
                        }
                    }
                }
                registerFile("files/taste_graph_manual.json", tgFile)
            }
            val dlFile = File(app.filesDir, "daylist_cache_v1.json")
            if (dlFile.exists() && dlFile.length() > 8L) {
                runCatching {
                    JSONObject(dlFile.readText(Charsets.UTF_8)).optJSONArray("ids")?.let { arr ->
                        for (i in 0 until arr.length()) arr.optLong(i, -1L).takeIf { it > 0L }?.let { referencedIds.add(it) }
                    }
                }
                registerFile("files/daylist_cache_v1.json", dlFile)
            }
            registerFile("files/lb_pending.json", File(app.filesDir, "lb_pending.json"))
        }

        if (opts.lyricsData) {
            listOf("lyrics", "lyrics_rich", "lyrics_aligned", "lyrics_tr").forEach { dirName ->
                val d = File(app.filesDir, dirName)
                d.listFiles { f -> f.isFile && !f.name.endsWith(".tmp") && !f.name.contains(".miss_") }?.forEach { f ->
                    registerFile("files/$dirName/${f.name}", f, idFromName = true)
                }
            }
        }

        val ai = AiDjStore.config.value
        val libAi = LibraryAiStore.config.value
        val rad = RadioStore.config.value
        if (opts.aiRadio) {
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
                .put("djReqHistory", app.getSharedPreferences("ai_dj_voice", Context.MODE_PRIVATE).getString("dj_req_history", "") ?: "")
            val libAiObj = JSONObject()
                .put("provider", libAi.provider.name)
                .put("model", libAi.model)
                .put("baseUrl", libAi.baseUrl)
            val radioObj = JSONObject()
                .put("mode", rad.mode.name)
                .put("mixEveryN", rad.mixEveryN)
                .put("audioQuality", rad.audioQuality.name)
                .put("cacheLimitMb", rad.cacheLimitMb)
                .put("lists", RadioStore.exportListsJson())
            root.put("aiDj", aiObj)
            root.put("libraryAi", libAiObj)
            root.put("radio", radioObj)
        }

        if (opts.secrets) {
            val lfm = LastFmStore.state.value
            val lanPin = app.getSharedPreferences("ai_dj_connect", Context.MODE_PRIVATE).getString("lan_pin", "") ?: ""
            val sec = JSONObject()
                .put("djApiKey", ai.djApiKey)
                .put("libraryAiKey", libAi.apiKey)
                .put("ttsApiKey", ai.ttsApiKey)
                .put("baseUrl", ai.baseUrl)
                .put("spicyLyricsKey", th.spicyLyricsKey)
                .put("lyricsTrKeys", LyricsTranslateStore.exportSecretsJson())
                .put("lfmUser", lfm.username)
                .put("lfmKey", lfm.apiKey)
                .put("lfmSecret", lfm.apiSecret)
                .put("lfmSession", lfm.sessionKey)
                .put("lfmScrobbleOn", lfm.scrobbleEnabled)
                .put("lanPin", lanPin)
            root.put("secrets", sec)
        }

        if (referencedIds.isNotEmpty()) {
            val tMap = JSONObject()
            referencedIds.forEach { id -> byId[id]?.let { tMap.put(id.toString(), trackDescriptor(it)) } }
            root.put("trackMap", tMap)
        }

        ZipOutputStream(BufferedOutputStream(out, 65536)).use { zos ->
            writeZipBytesEntry(zos, MANIFEST_NAME, root.toString(2).toByteArray(Charsets.UTF_8))
            for ((entryName, file) in filesToPack) {
                writeZipFileEntry(zos, entryName, file)
            }
            zos.finish()
        }
        return true
    }

    private fun isZipFile(file: File): Boolean {
        if (!file.exists() || file.length() < 4L) return false
        val head = ByteArray(4)
        val n = runCatching { FileInputStream(file).use { it.read(head) } }.getOrDefault(0)
        return n == 4 && head[0] == 0x50.toByte() && head[1] == 0x4B.toByte()
    }

    private fun countJsonObjKeys(raw: String?): Int =
        if (raw.isNullOrBlank()) 0 else runCatching { JSONObject(raw).length() }.getOrDefault(0)

    private fun countJsonArrLen(raw: String?): Int =
        if (raw.isNullOrBlank()) 0 else runCatching { JSONArray(raw).length() }.getOrDefault(0)

    private fun readZipText(zf: ZipFile?, entryName: String): String? =
        zf?.getEntry(entryName)?.let { e -> zf.getInputStream(e).bufferedReader(Charsets.UTF_8).use { it.readText() } }

    private fun copyZipEntry(zf: ZipFile?, entry: ZipEntry, dst: File, overwrite: Boolean): Boolean {
        if (!overwrite && dst.exists() && dst.length() > 0L) return false
        dst.parentFile?.mkdirs()
        val tmp = File(dst.parentFile, "${dst.name}.tmp")
        zf?.getInputStream(entry)?.use { ins -> tmp.outputStream().use { ins.copyTo(it, 32768) } } ?: return false
        if (!tmp.renameTo(dst)) { tmp.copyTo(dst, overwrite = true); tmp.delete() }
        return true
    }

    fun inspectBackupFile(file: File): BackupPreview? = runCatching {
        if (!file.exists() || file.length() < 4L) return null
        if (!isZipFile(file)) return inspectBackupJson(file.readText(Charsets.UTF_8))

        ZipFile(file).use { zf ->
            val manifestEntry = zf.getEntry(MANIFEST_NAME) ?: return null
            val manifestRaw = zf.getInputStream(manifestEntry).bufferedReader(Charsets.UTF_8).use { it.readText() }
            val o = JSONObject(manifestRaw)
            if (o.optString("format") != "resona_backup" && !o.has("theme") && !o.has("eqAudio")) return null

            var coverCnt = 0; var lyrCnt = 0; var hasFont = false
            var hasIdx = false; var hasTg = false; var visCnt = 0
            var moodCnt = 0; var genreCnt = 0

            val entries = zf.entries()
            while (entries.hasMoreElements()) {
                val e = entries.nextElement()
                if (e.isDirectory) continue
                val n = e.name
                when {
                    n == "files/custom_lyrics_font.ttf" -> hasFont = e.size > 1024L
                    n == "files/dj_index.json" -> hasIdx = e.size > 4L
                    n == "files/taste_graph_manual.json" -> hasTg = e.size > 4L
                    n == "files/visualizer_presets.json" -> visCnt = countJsonArrLen(zf.getInputStream(e).bufferedReader(Charsets.UTF_8).use { it.readText() })
                    n == "files/track_moods_v1.json" -> moodCnt = countJsonObjKeys(zf.getInputStream(e).bufferedReader(Charsets.UTF_8).use { it.readText() })
                    n == "files/artist_genres_v4.json" -> genreCnt = countJsonObjKeys(zf.getInputStream(e).bufferedReader(Charsets.UTF_8).use { it.readText() })
                    n.startsWith("files/custom_covers/") -> coverCnt++
                    n.startsWith("files/lyrics/") || n.startsWith("files/lyrics_rich/") ||
                        n.startsWith("files/lyrics_aligned/") || n.startsWith("files/lyrics_tr/") -> lyrCnt++
                }
            }
            val eqObj = o.optJSONObject("eqAudio")
            BackupPreview(
                schemaVersion = o.optInt("schemaVersion", 2),
                appVersion = o.optString("appVersion", "?"),
                exportedAtMs = o.optLong("exportedAtMs", 0L),
                isArchive = true,
                hasTheme = o.has("theme") || o.has("visualizerPrefs") || o.has("uiPrefs") || hasFont || visCnt > 0,
                hasVisualizer = o.has("visualizerPrefs") || visCnt > 0,
                visPresetCount = visCnt,
                hasCustomFont = hasFont,
                hasEq = eqObj != null,
                eqPresetCount = eqObj?.optJSONArray("customPresets")?.length() ?: 0,
                hasMixerFolders = o.has("mixer") || o.has("folders") || o.has("trackOverrides"),
                playlistCount = o.optJSONArray("playlists")?.length() ?: 0,
                favoriteCount = o.optJSONArray("favorites")?.length() ?: 0,
                coverCount = coverCnt,
                statsCount = o.optJSONArray("stats")?.length() ?: 0,
                historyCount = o.optJSONArray("listeningHistory")?.length() ?: 0,
                moodCount = moodCnt,
                genreCount = genreCnt,
                hasAudioIndex = hasIdx,
                hasTasteGraph = hasTg,
                lyricsFileCount = lyrCnt,
                hasAiRadio = o.has("aiDj") || o.has("radio") || o.has("libraryAi"),
                hasSecrets = o.has("secrets")
            )
        }
    }.getOrNull()

    fun inspectBackupJson(raw: String): BackupPreview? = runCatching {
        val o = JSONObject(raw)
        if (o.optString("format") != "resona_backup" && !o.has("theme") && !o.has("eqAudio")) return null
        val eqObj = o.optJSONObject("eqAudio")
        BackupPreview(
            schemaVersion = o.optInt("schemaVersion", 1),
            appVersion = o.optString("appVersion", "?"),
            exportedAtMs = o.optLong("exportedAtMs", 0L),
            isArchive = false,
            hasTheme = o.has("theme"),
            hasEq = eqObj != null,
            eqPresetCount = eqObj?.optJSONArray("customPresets")?.length() ?: 0,
            hasMixerFolders = o.has("mixer") || o.has("folders") || o.has("trackOverrides"),
            playlistCount = o.optJSONArray("playlists")?.length() ?: 0,
            favoriteCount = o.optJSONArray("favorites")?.length() ?: 0,
            statsCount = o.optJSONArray("stats")?.length() ?: 0,
            historyCount = o.optJSONArray("listeningHistory")?.length() ?: 0,
            hasAiRadio = o.has("aiDj") || o.has("radio") || o.has("libraryAi"),
            hasSecrets = o.has("secrets")
        )
    }.getOrNull()

    private fun mergeJsonObjectFile(target: File, incomingRaw: String, replace: Boolean, preserveLocked: Boolean = false) {
        val inc = JSONObject(incomingRaw)
        val finalObj = if (replace || !target.exists() || target.length() < 4L) {
            inc
        } else {
            val cur = runCatching { JSONObject(target.readText(Charsets.UTF_8)) }.getOrElse { JSONObject() }
            val it = inc.keys()
            while (it.hasNext()) {
                val k = it.next()
                val keepExisting = preserveLocked && cur.optJSONObject(k)?.optBoolean("lock", false) == true
                if (!keepExisting && !cur.has(k)) cur.put(k, inc.get(k))
            }
            cur
        }
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeText(finalObj.toString(), Charsets.UTF_8)
        if (!tmp.renameTo(target)) { tmp.copyTo(target, overwrite = true); tmp.delete() }
    }

    private fun mergeVisualizerPresets(target: File, incomingRaw: String, replace: Boolean) {
        val inc = JSONArray(incomingRaw)
        val out = if (replace || !target.exists() || target.length() < 4L) {
            inc
        } else {
            val cur = runCatching { JSONArray(target.readText(Charsets.UTF_8)) }.getOrElse { JSONArray() }
            val seen = HashSet<String>()
            for (i in 0 until cur.length()) cur.optJSONObject(i)?.optString("id")?.let { seen.add(it) }
            for (i in 0 until inc.length()) {
                val o = inc.optJSONObject(i) ?: continue
                if (seen.add(o.optString("id"))) cur.put(o)
            }
            cur
        }
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeText(out.toString(), Charsets.UTF_8)
        if (!tmp.renameTo(target)) { tmp.copyTo(target, overwrite = true); tmp.delete() }
    }

    fun restoreBackup(ctx: Context, sourcePathOrJson: String, opts: BackupRestoreOptions): BackupRestoreReport {
        val f = File(sourcePathOrJson)
        return if (f.exists() && f.isFile) {
            if (isZipFile(f)) ZipFile(f).use { zf ->
                val raw = zf.getInputStream(zf.getEntry(MANIFEST_NAME)).bufferedReader(Charsets.UTF_8).use { it.readText() }
                restoreInternal(ctx, JSONObject(raw), zf, opts)
            } else {
                restoreInternal(ctx, JSONObject(f.readText(Charsets.UTF_8)), null, opts)
            }
        } else {
            restoreInternal(ctx, JSONObject(sourcePathOrJson), null, opts)
        }
    }

    private fun restoreThemeUi(app: Context, root: JSONObject, zf: ZipFile?, opts: BackupRestoreOptions): Pair<Boolean, Int> {
        var didUi = false
        var restored = 0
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
                    deskClockStyle = runCatching { DeskClockStyle.valueOf(t.optString("deskClockStyle", cur.deskClockStyle.name)) }.getOrDefault(cur.deskClockStyle),
                    deskShowSeconds = t.optBoolean("deskShowSeconds", cur.deskShowSeconds),
                    deskShowDate = t.optBoolean("deskShowDate", cur.deskShowDate),
                    customAccentColor = t.optInt("customAccentColor", cur.customAccentColor),
                    applyFontToUi = t.optBoolean("applyFontToUi", cur.applyFontToUi),
                    marqueeTrackTitle = t.optBoolean("marqueeTrackTitle", cur.marqueeTrackTitle),
                    themeMode = runCatching { AppThemeMode.valueOf(t.optString("themeMode", cur.themeMode.name)) }.getOrDefault(cur.themeMode)
                )
            }
            val fn = t.optString("customLyricsFontName", "")
            if (fn.isNotBlank()) app.getSharedPreferences("ai_dj_theme", Context.MODE_PRIVATE).edit().putString("customLyricsFontName", fn).apply()
            didUi = true
        }
        root.optJSONObject("lyricsTranslator")?.let { LyricsTranslateStore.importBackupJson(it); didUi = true }
        root.optJSONObject("visualizerPrefs")?.let { importPrefsJson(app, "ai_dj_visualizer", it, replace = true); didUi = true }
        readZipText(zf, "files/visualizer_presets.json")?.let { raw ->
            mergeVisualizerPresets(File(app.filesDir, "visualizer_presets.json"), raw, opts.replaceLists)
            restored++; didUi = true
        }
        if (root.has("visualizerPrefs") || zf?.getEntry("files/visualizer_presets.json") != null) {
            VisualizerStore.reloadFromDisk(app)
        }
        zf?.getEntry("files/custom_lyrics_font.ttf")?.let { fe ->
            if (copyZipEntry(zf, fe, File(app.filesDir, "custom_lyrics_font.ttf"), overwrite = true)) {
                CustomLyricsFontStore.init(app); restored++; didUi = true
            }
        }
        root.optJSONObject("uiPrefs")?.let {
            importPrefsJson(app, "ai_dj_ui", it, replace = false)
            val lvl = app.getSharedPreferences("ai_dj_ui", Context.MODE_PRIVATE).getInt("lib_track_zoom", 2)
            TrackZoomStore.setLevel(app, lvl); didUi = true
        }
        root.optJSONObject("connectPrefs")?.let {
            importPrefsJson(app, "ai_dj_connect", it, replace = false, excludeKeys = setOf("lan_pin"))
            val cp = app.getSharedPreferences("ai_dj_connect", Context.MODE_PRIVATE)
            PhoneConnectManager.setRequireLanPin(cp.getBoolean("req_pin", true))
            PhoneConnectManager.setServerEnabled(cp.getBoolean("srv_on", false))
            didUi = true
        }
        root.optJSONObject("jamPrefs")?.let { importPrefsJson(app, "ai_dj_jam", it, replace = false); didUi = true }
        root.optJSONObject("updaterPrefs")?.let { importPrefsJson(app, "ai_dj_updater", it, replace = false); didUi = true }
        return didUi to restored
    }

    private fun restoreAiAndSecrets(app: Context, root: JSONObject, opts: BackupRestoreOptions): Int {
        var sections = 0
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
                a.optString("djReqHistory", "").takeIf { it.isNotBlank() }?.let { h ->
                    app.getSharedPreferences("ai_dj_voice", Context.MODE_PRIVATE).edit().putString("dj_req_history", h).apply()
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
                        audioQuality = runCatching { RadioAudioQuality.valueOf(r.optString("audioQuality", cur.audioQuality.name)) }.getOrDefault(cur.audioQuality),
                        cacheLimitMb = r.optInt("cacheLimitMb", cur.cacheLimitMb).coerceIn(60, 500)
                    )
                }
                r.optJSONObject("lists")?.let { RadioStore.importListsJson(it, replace = opts.replaceLists) }
                did = true
            }
            if (did) sections++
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
                LibraryAiStore.update { cur -> cur.copy(apiKey = s.optString("libraryAiKey", cur.apiKey)) }
                ThemeStore.update { cur -> cur.copy(spicyLyricsKey = s.optString("spicyLyricsKey", cur.spicyLyricsKey)) }
                s.optJSONObject("lyricsTrKeys")?.let { LyricsTranslateStore.importSecretsJson(it) }
                RadioStore.update { cur ->
                    cur.copy(serverUrl = s.optString("radioServerUrl", cur.serverUrl), serverKey = s.optString("radioServerKey", cur.serverKey))
                }
                val u = s.optString("lfmUser", ""); val k = s.optString("lfmKey", "")
                val sec = s.optString("lfmSecret", ""); val sk = s.optString("lfmSession", "")
                if (u.isNotBlank() || k.isNotBlank() || sk.isNotBlank()) {
                    LastFmStore.importCredentials(u, k, sec, sk, s.optBoolean("lfmScrobbleOn", true))
                }
                s.optString("lanPin", "").takeIf { it.length in 4..12 }?.let { pin ->
                    app.getSharedPreferences("ai_dj_connect", Context.MODE_PRIVATE).edit().putString("lan_pin", pin).apply()
                }
                sections++
            }
        }
        return sections
    }

    private fun restoreInternal(ctx: Context, root: JSONObject, zf: ZipFile?, opts: BackupRestoreOptions): BackupRestoreReport {
        val app = ctx.applicationContext
        var applied = 0; var matchedFavs = 0; var matchedStats = 0
        var plCount = 0; var plTracksMatched = 0; var filesRestored = 0
        var needRecreate = false; var needRescan = false

        if (opts.libraryLists) {
            root.optJSONObject("mixer")?.let { DjEngine.importMixerJson(it) }
            root.optJSONObject("folders")?.let { f ->
                val mode = runCatching { FolderMode.valueOf(f.optString("mode", "AUTO")) }.getOrDefault(FolderMode.AUTO)
                val sel = LinkedHashSet<String>()
                f.optJSONArray("selected")?.let { arr ->
                    for (i in 0 until arr.length()) arr.optString(i).takeIf { it.isNotBlank() }?.let { sel.add(it) }
                }
                TrackRepository.setFolders(app, mode, sel)
                needRescan = true
            }
        }

        val needMatch = opts.libraryLists || opts.statsMeta || opts.lyricsData
        val allTracks = if (needMatch && (needRescan || DjEngine.state.value.allTracks.isEmpty())) {
            runCatching { TrackRepository.scanTracks(app) }.getOrElse { DjEngine.state.value.allTracks }
        } else DjEngine.state.value.allTracks
        val matcher = TrackMatcher(allTracks)

        val idRemap = HashMap<Long, Long>()
        root.optJSONObject("trackMap")?.let { tm ->
            val it = tm.keys()
            while (it.hasNext()) {
                val k = it.next()
                val oldId = k.toLongOrNull() ?: continue
                tm.optJSONObject(k)?.let { d -> matcher.find(d)?.let { tr -> idRemap[oldId] = tr.id } }
            }
        }
        fun mapId(oldId: Long): Long = idRemap[oldId] ?: oldId

        if (opts.themeUi) {
            val (didUi, rf) = restoreThemeUi(app, root, zf, opts)
            if (didUi) applied++
            filesRestored += rf
        }

        if (opts.eqAudio) {
            root.optJSONObject("eqAudio")?.let { eq ->
                if (EqStore.importBackupJson(app, eq, replacePresets = opts.replaceLists)) needRecreate = true
                applied++
            }
        }

        if (opts.libraryLists) {
            var didLib = root.has("mixer") || root.has("folders")
            root.optJSONArray("trackOverrides")?.let { arr ->
                if (TrackMetaStore.importPortableBackupJson(app, arr, opts.replaceLists) { matcher.find(it)?.id } > 0) needRescan = true
                didLib = true
            } ?: root.optJSONObject("trackOverrides")?.let { to ->
                TrackMetaStore.importBackupJson(app, to, replace = opts.replaceLists); needRescan = true; didLib = true
            }
            root.optJSONArray("playlists")?.let { arr ->
                val (pc, tm) = PlaylistStore.importCustomPlaylistsJson(app, arr, allTracks, replace = opts.replaceLists)
                plCount = pc; plTracksMatched = tm; didLib = true
            }
            root.optJSONArray("favorites")?.let { arr ->
                val ids = LinkedHashSet<Long>()
                for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { d -> matcher.find(d)?.let { ids.add(it.id) } }
                FavoritesStore.replaceOrMerge(ids, replace = opts.replaceLists)
                matchedFavs = ids.size; didLib = true
            }
            if (zf != null) {
                val coversDir = TrackMetaStore.coversDir(app)
                var covCount = 0
                val entries = zf.entries()
                while (entries.hasMoreElements()) {
                    val e = entries.nextElement()
                    if (e.isDirectory || !e.name.startsWith("files/custom_covers/")) continue
                    val fn = e.name.substringAfterLast('/')
                    if (fn.isBlank() || ".." in fn) continue
                    val oldId = extractLeadingTrackId(fn) ?: continue
                    val dst = File(coversDir, "${mapId(oldId)}.jpg")
                    if (copyZipEntry(zf, e, dst, overwrite = opts.replaceLists)) { covCount++; filesRestored++ }
                }
                if (covCount > 0) { TrackMetaStore.bumpArtworkRevision(); didLib = true }
            }
            if (didLib) applied++
        }

        if (opts.statsMeta) {
            var didStats = false
            root.optJSONArray("stats")?.let { arr ->
                val map = HashMap<Long, TrackPlayStat>()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val tr = matcher.find(o) ?: continue
                    val c = o.optInt("c", 0).coerceAtLeast(0)
                    val ts = o.optLong("t", 0L).coerceAtLeast(0L)
                    if (c > 0 || ts > 0L) map[tr.id] = TrackPlayStat(c, ts)
                }
                PlaybackStatsStore.importStats(map, replace = opts.replaceLists)
                matchedStats = map.size; didStats = true
            }
            root.optJSONArray("listeningHistory")?.let { arr ->
                val imported = LocalStatsStore.importBackupJson(app, arr, replace = opts.replaceLists) { matcher.find(it)?.id }
                if (imported > 0 || opts.replaceLists) didStats = true
            }
            readZipText(zf, "files/track_moods_v1.json")?.let { raw ->
                mergeJsonObjectFile(File(app.filesDir, "track_moods_v1.json"), raw, opts.replaceLists, preserveLocked = true)
                TrackMoodStore.reloadFromDisk(app); filesRestored++; didStats = true
            }
            readZipText(zf, "files/artist_genres_v4.json")?.let { raw ->
                mergeJsonObjectFile(File(app.filesDir, "artist_genres_v4.json"), raw, opts.replaceLists)
                GenreStore.reloadFromDisk(app); filesRestored++; didStats = true
            }
            readZipText(zf, "files/dj_index.json")?.let { raw ->
                mergeJsonObjectFile(File(app.filesDir, "dj_index.json"), raw, opts.replaceLists)
                TrackRepository.clearIndexCache(); needRescan = true; filesRestored++; didStats = true
            }
            readZipText(zf, "files/taste_graph_manual.json")?.let { raw ->
                runCatching {
                    val tg = JSONObject(raw)
                    tg.optJSONArray("t")?.let { arr ->
                        for (i in 0 until arr.length()) {
                            arr.optJSONObject(i)?.let { o ->
                                o.optLong("a", 0L).takeIf { it > 0L }?.let { o.put("a", mapId(it)) }
                                o.optLong("b", 0L).takeIf { it > 0L }?.let { o.put("b", mapId(it)) }
                            }
                        }
                    }
                    File(app.filesDir, "taste_graph_manual.json").writeText(tg.toString(), Charsets.UTF_8)
                    TasteGraph.reloadFromDisk(app, clearFirst = opts.replaceLists)
                    filesRestored++; didStats = true
                }
            }
            readZipText(zf, "files/daylist_cache_v1.json")?.let { raw ->
                runCatching {
                    val dl = JSONObject(raw)
                    dl.optJSONArray("ids")?.let { arr ->
                        val remapped = JSONArray()
                        for (i in 0 until arr.length()) arr.optLong(i, -1L).takeIf { it > 0L }?.let { remapped.put(mapId(it)) }
                        dl.put("ids", remapped)
                    }
                    File(app.filesDir, "daylist_cache_v1.json").writeText(dl.toString(), Charsets.UTF_8)
                    DaylistEngine.clearMemoryCache(); filesRestored++; didStats = true
                }
            }
            zf?.getEntry("files/lb_pending.json")?.let { e ->
                if (copyZipEntry(zf, e, File(app.filesDir, "lb_pending.json"), overwrite = opts.replaceLists)) filesRestored++
            }
            if (didStats) applied++
        }

        if (opts.lyricsData && zf != null) {
            var lyrRestored = 0
            val entries = zf.entries()
            while (entries.hasMoreElements()) {
                val e = entries.nextElement()
                if (e.isDirectory || ".." in e.name) continue
                val sub = when {
                    e.name.startsWith("files/lyrics/") -> "lyrics"
                    e.name.startsWith("files/lyrics_rich/") -> "lyrics_rich"
                    e.name.startsWith("files/lyrics_aligned/") -> "lyrics_aligned"
                    e.name.startsWith("files/lyrics_tr/") -> "lyrics_tr"
                    else -> null
                } ?: continue
                val fn = e.name.substringAfterLast('/')
                val oldId = extractLeadingTrackId(fn) ?: continue
                val newId = mapId(oldId)
                val newFn = if (newId == oldId) fn else {
                    if ('_' in fn) "${newId}_${fn.substringAfter('_')}" else "${newId}.${fn.substringAfterLast('.')}"
                }
                val dst = File(File(app.filesDir, sub).apply { mkdirs() }, newFn)
                if (sub == "lyrics_tr" && newId != oldId) {
                    if (opts.replaceLists || !dst.exists()) {
                        runCatching {
                            val j = JSONObject(zf.getInputStream(e).bufferedReader(Charsets.UTF_8).use { it.readText() })
                            j.put("trackId", newId)
                            dst.writeText(j.toString(), Charsets.UTF_8)
                            lyrRestored++; filesRestored++
                        }
                    }
                } else if (copyZipEntry(zf, e, dst, overwrite = opts.replaceLists)) {
                    lyrRestored++; filesRestored++
                }
            }
            if (lyrRestored > 0) {
                LyricsLoader.clearMemoryCache()
                LyricsForcedAligner.clearMemoryCache()
                LyricsTranslator.trimMemory(true)
                applied++
            }
        }

        applied += restoreAiAndSecrets(app, root, opts)
        return BackupRestoreReport(applied, matchedFavs, matchedStats, plCount, plTracksMatched, filesRestored, needRecreate, needRescan)
    }
}

@Composable
private fun BackupCheckRow(
    title: String,
    sub: String?,
    checked: Boolean,
    accent: Color,
    onToggle: (Boolean) -> Unit
) {
    val rc = LocalResonaColors.current
    val ctx = LocalContext.current
    val view = LocalView.current
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
            .background(if (checked) accent.copy(alpha = 0.12f) else rc.ink.copy(alpha = 0.04f))
            .border(0.6.dp, if (checked) accent.copy(alpha = 0.38f) else rc.ink.copy(alpha = 0.08f), RoundedCornerShape(10.dp))
            .clickable { Haptics.tick(ctx, view); onToggle(!checked) }
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(
            checked = checked,
            onCheckedChange = null,
            colors = CheckboxDefaults.colors(checkedColor = accent, checkmarkColor = onAccentColor(accent), uncheckedColor = rc.ink.copy(alpha = 0.45f))
        )
        Spacer(Modifier.width(6.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = rc.ink, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
            if (!sub.isNullOrBlank()) Text(sub, color = rc.ink.copy(alpha = 0.56f), fontSize = 10.5.sp)
        }
    }
}

@Composable
fun BackupExportDialog(
    accent: Color,
    onConfirm: (BackupExportOptions) -> Unit,
    onDismiss: () -> Unit
) {
    val rc = LocalResonaColors.current
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    val view = LocalView.current

    var opts by remember { mutableStateOf(BackupExportOptions()) }
    var stats by remember { mutableStateOf<BackupExportStats?>(null) }
    LaunchedEffect(Unit) { stats = withContext(Dispatchers.IO) { BackupManager.collectExportStats(ctx) } }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = rc.dialogBg,
        titleContentColor = rc.ink,
        textContentColor = rc.ink,
        title = {
            Column {
                Text(if (en) "Export Full Backup" else "Экспорт бэкапа (.resona)", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Text(if (en) "Pick what to include in the archive" else "Выбери, какие данные включить в архив", color = accent, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
            }
        },
        text = {
            val st = stats
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                BackupCheckRow(
                    if (en) "Theme, UI, Visualizer & Font" else "Тема, интерфейс, визуализатор и шрифт",
                    st?.let { buildList { if (it.visPresets > 0) add(if (en) "${it.visPresets} scenes" else "сцен: ${it.visPresets}"); if (it.hasCustomFont) add(if (en) "custom font" else "свой шрифт"); add("PC Connect / Jam") }.joinToString(" · ") },
                    opts.themeUi, accent
                ) { opts = opts.copy(themeUi = it) }
                BackupCheckRow(
                    if (en) "Equalizer, DSP & Device profiles" else "Эквалайзер, DSP и профили",
                    st?.takeIf { it.eqPresets > 0 }?.let { if (en) "${it.eqPresets} custom presets" else "Своих пресетов: ${it.eqPresets}" },
                    opts.eqAudio, accent
                ) { opts = opts.copy(eqAudio = it) }
                BackupCheckRow(
                    if (en) "Library, Playlists, Favorites & Covers" else "Плейлисты, избранное, микшер и обложки",
                    st?.let { buildList { add("♥ ${it.favorites}"); if (it.playlists > 0) add(if (en) "${it.playlists} playlists" else "ПЛ: ${it.playlists}"); if (it.covers > 0) add(if (en) "${it.covers} covers" else "обложек: ${it.covers}") }.joinToString(" · ") },
                    opts.libraryLists, accent
                ) { opts = opts.copy(libraryLists = it) }
                BackupCheckRow(
                    if (en) "Stats, Moods, Genres & Audio Index" else "Статистика, настроения, жанры и индекс",
                    st?.let { buildList { if (it.history > 0) add(if (en) "${it.history} plays" else "история: ${it.history}"); if (it.moods > 0) add(if (en) "${it.moods} moods" else "настр.: ${it.moods}"); if (it.genres > 0) add(if (en) "${it.genres} genres" else "жанры: ${it.genres}"); if (it.hasAudioIndex) add("BPM/LUFS") }.joinToString(" · ").ifBlank { null } },
                    opts.statsMeta, accent
                ) { opts = opts.copy(statsMeta = it) }
                BackupCheckRow(
                    if (en) "Lyrics, Syllable Sync & Translations" else "Тексты, послоговая синхр. и переводы",
                    st?.let { if (it.lyricsFiles > 0) (if (en) "${it.lyricsFiles} cached & edited files" else "Файлов текстов и переводов: ${it.lyricsFiles}") else (if (en) "No local lyrics files yet" else "Локальных файлов пока нет") },
                    opts.lyricsData, accent
                ) { opts = opts.copy(lyricsData = it) }
                BackupCheckRow(if (en) "AI DJ & Radio preferences" else "Настройки AI DJ и Радио", null, opts.aiRadio, accent) { opts = opts.copy(aiRadio = it) }
                BackupCheckRow(
                    if (en) "API keys, tokens & LAN PIN" else "API-ключи, токены и LAN PIN",
                    if (en) "Off by default — keep private if sharing" else "Выкл. по умолчанию — не включай, если делишься файлом",
                    opts.secrets, Color(0xFFF59E0B)
                ) { opts = opts.copy(secrets = it) }
            }
        },
        confirmButton = {
            val anySel = opts.themeUi || opts.eqAudio || opts.libraryLists || opts.statsMeta || opts.lyricsData || opts.aiRadio || opts.secrets
            Button(onClick = { Haptics.snap(ctx, view); onConfirm(opts) }, enabled = anySel, colors = ButtonDefaults.buttonColors(containerColor = accent)) {
                Text(if (en) "Export" else "Сохранить", color = onAccentColor(accent), fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(if (en) "Cancel" else "Отмена", color = rc.ink.copy(alpha = 0.7f)) } }
    )
}

@Composable
fun BackupImportDialog(
    preview: BackupPreview,
    accent: Color,
    onConfirm: (BackupRestoreOptions) -> Unit,
    onDismiss: () -> Unit
) {
    val rc = LocalResonaColors.current
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    val view = LocalView.current

    val hasLib = preview.hasMixerFolders || preview.playlistCount > 0 || preview.favoriteCount > 0 || preview.coverCount > 0
    val hasStats = preview.statsCount > 0 || preview.historyCount > 0 || preview.moodCount > 0 || preview.genreCount > 0 || preview.hasAudioIndex || preview.hasTasteGraph

    var opts by remember(preview) {
        mutableStateOf(
            BackupRestoreOptions(
                themeUi = preview.hasTheme, eqAudio = preview.hasEq, libraryLists = hasLib,
                statsMeta = hasStats, lyricsData = preview.lyricsFileCount > 0,
                aiRadio = preview.hasAiRadio, secrets = false, replaceLists = false
            )
        )
    }
    val dateStr = remember(preview.exportedAtMs) {
        if (preview.exportedAtMs > 0L) SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()).format(Date(preview.exportedAtMs)) else "—"
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = rc.dialogBg,
        titleContentColor = rc.ink,
        textContentColor = rc.ink,
        title = {
            Column {
                Text(if (en) "Restore Backup" else "Восстановить бэкап", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Text("Resona v${preview.appVersion} · ${if (preview.isArchive) ".resona" else ".json"} · $dateStr", color = accent, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
            }
        },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (preview.hasTheme) {
                    val sub = buildList { if (preview.visPresetCount > 0) add(if (en) "${preview.visPresetCount} scenes" else "сцен: ${preview.visPresetCount}"); if (preview.hasCustomFont) add(if (en) "custom font" else "свой шрифт") }.joinToString(" · ").ifBlank { null }
                    BackupCheckRow(if (en) "Theme, UI & Visualizer" else "Тема, интерфейс и визуализатор", sub, opts.themeUi, accent) { opts = opts.copy(themeUi = it) }
                }
                if (preview.hasEq) {
                    BackupCheckRow(if (en) "Equalizer, DSP & Device profiles" else "Эквалайзер, DSP и профили", if (preview.eqPresetCount > 0) (if (en) "${preview.eqPresetCount} custom presets" else "Своих пресетов: ${preview.eqPresetCount}") else null, opts.eqAudio, accent) { opts = opts.copy(eqAudio = it) }
                }
                if (hasLib) {
                    val sub = buildList { if (preview.favoriteCount > 0) add("♥ ${preview.favoriteCount}"); if (preview.playlistCount > 0) add(if (en) "${preview.playlistCount} playlists" else "ПЛ: ${preview.playlistCount}"); if (preview.coverCount > 0) add(if (en) "${preview.coverCount} covers" else "обложек: ${preview.coverCount}") }.joinToString(" · ").ifBlank { null }
                    BackupCheckRow(if (en) "Library, Playlists, Favorites & Covers" else "Плейлисты, избранное, микшер и обложки", sub, opts.libraryLists, accent) { opts = opts.copy(libraryLists = it) }
                }
                if (hasStats) {
                    val sub = buildList { if (preview.historyCount > 0) add(if (en) "${preview.historyCount} plays" else "история: ${preview.historyCount}"); if (preview.moodCount > 0) add(if (en) "${preview.moodCount} moods" else "настр.: ${preview.moodCount}"); if (preview.genreCount > 0) add(if (en) "${preview.genreCount} genres" else "жанры: ${preview.genreCount}"); if (preview.hasAudioIndex) add("BPM/LUFS") }.joinToString(" · ").ifBlank { null }
                    BackupCheckRow(if (en) "Stats, Moods, Genres & Index" else "Статистика, настроения, жанры и индекс", sub, opts.statsMeta, accent) { opts = opts.copy(statsMeta = it) }
                }
                if (preview.lyricsFileCount > 0) {
                    BackupCheckRow(if (en) "Lyrics & Translations (${preview.lyricsFileCount})" else "Тексты и переводы (${preview.lyricsFileCount})", null, opts.lyricsData, accent) { opts = opts.copy(lyricsData = it) }
                }
                if (preview.hasAiRadio) {
                    BackupCheckRow(if (en) "AI DJ & Radio preferences" else "Настройки AI DJ и Радио", null, opts.aiRadio, accent) { opts = opts.copy(aiRadio = it) }
                }
                if (preview.hasSecrets) {
                    BackupCheckRow(if (en) "API keys, tokens & LAN PIN" else "API-ключи, токены и LAN PIN", if (en) "Included in this backup" else "Есть в этом файле бэкапа", opts.secrets, Color(0xFFF59E0B)) { opts = opts.copy(secrets = it) }
                }
                Spacer(Modifier.height(4.dp))
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(rc.cardBg)
                        .clickable { Haptics.tick(ctx, view); opts = opts.copy(replaceLists = !opts.replaceLists) }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(if (en) "Replace existing data" else "Заменить текущие данные", color = rc.ink, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        Text(if (opts.replaceLists) (if (en) "Overwrites lists, covers & cached files" else "Перезапишет списки, обложки и файлы") else (if (en) "Merges safely with current data" else "Аккуратно объединит с текущими"), color = rc.ink.copy(alpha = 0.54f), fontSize = 10.5.sp)
                    }
                    Switch(checked = opts.replaceLists, onCheckedChange = { opts = opts.copy(replaceLists = it) }, colors = SwitchDefaults.colors(checkedTrackColor = accent, checkedThumbColor = onAccentColor(accent), uncheckedTrackColor = rc.chipBg, uncheckedThumbColor = rc.inkAlpha(0.55f), uncheckedBorderColor = rc.cardBorder))
                }
            }
        },
        confirmButton = {
            val anySelected = opts.themeUi || opts.eqAudio || opts.libraryLists || opts.statsMeta || opts.lyricsData || opts.aiRadio || opts.secrets
            Button(onClick = { Haptics.snap(ctx, view); onConfirm(opts) }, enabled = anySelected, colors = ButtonDefaults.buttonColors(containerColor = accent)) {
                Text(if (en) "Restore" else "Восстановить", color = onAccentColor(accent), fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(if (en) "Cancel" else "Отмена", color = rc.ink.copy(alpha = 0.7f)) } }
    )
}
