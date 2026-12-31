package com.aidj.app

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

object ResonaPluginContract {
    const val API_VERSION = 1
    const val ACTION_PLUGIN_SERVICE = "com.aidj.app.PLUGIN_SERVICE"
    const val META_ID = "com.aidj.plugin.id"
    const val META_NAME = "com.aidj.plugin.name"
    const val META_DESC = "com.aidj.plugin.description"
    const val META_CAPABILITIES = "com.aidj.plugin.capabilities"
    const val META_API_VERSION = "com.aidj.plugin.api_version"

    const val CAP_LYRICS_ALIGN = "lyrics_align"
    const val CAP_DUET_SPLIT = "duet_split"
    const val CAP_STEM_SPLIT = "stem_separation"
    const val CAP_RADIO_RESOLVER = "radio_resolver"
    const val CAP_RADIO_ENGINE = "radio_engine"
    const val CAP_MEDIA_IMPORTER = "media_importer"
    const val ACTION_MEDIA_IMPORTER = "com.aidj.app.ACTION_MEDIA_IMPORTER"
    const val ACTION_IMPORT_RESULT = "com.aidj.app.ACTION_IMPORT_RESULT"

    const val MSG_PING = 1
    const val MSG_ALIGN_LYRICS = 10
    const val MSG_PROGRESS = 11
    const val MSG_RESULT = 12
    const val MSG_SEPARATE_STEMS = 20
    const val MSG_CLEAR_STEM_CACHE = 21
    const val MSG_RESOLVE_RADIO_AUDIO = 30
    const val MSG_RADIO_NEXT_TRACK = 31
    const val MSG_RADIO_FEEDBACK = 32
    const val MSG_RADIO_GET_LIKES = 33
    const val MSG_RADIO_CLEAR_CACHE = 34
}

@Immutable
data class InstalledPlugin(
    val id: String,
    val packageName: String,
    val serviceClass: String,
    val name: String,
    val description: String,
    val versionName: String,
    val apiVersion: Int,
    val capabilities: Set<String>,
    val enabled: Boolean
)

@Immutable
data class CatalogPlugin(
    val id: String,
    val packageName: String,
    val name: String,
    val descRu: String,
    val descEn: String,
    val capabilities: List<String>,
    val sizeLabel: String,
    val apkUrl: String = "",
    val pageUrl: String = "${AppUpdater.REPO_URL}/releases",
    val sha256: String = "",
    val version: String = ""
)

@Immutable
data class PluginsUiState(
    val installed: List<InstalledPlugin> = emptyList(),
    val catalog: List<CatalogPlugin> = PluginManager.defaultCatalog,
    val isRefreshing: Boolean = false,
    val downloadingId: String? = null,
    val downloadProgress: Float = 0f,
    val lastError: String? = null,
    val stemModel: String = "fast",
    val useStemsForLyrics: Boolean = false,
    val useStemsForDj: Boolean = true
)

data class StemSeparationResult(
    val vocalsUri: Uri?,
    val instUri: Uri?,
    val model: String,
    val cached: Boolean,
    val elapsedMs: Long
)

@Immutable
data class PluginRadioTrackResult(
    val artist: String,
    val title: String,
    val album: String,
    val durationMs: Long,
    val videoId: String,
    val artworkUrl: String,
    val sourceLabel: String,
    val audioUri: Uri,
    val audioExt: String,
    val artUri: Uri?,
    val lrcText: String
)

@Immutable
data class PluginRadioSavedLike(
    val id: String,
    val artist: String,
    val title: String,
    val album: String,
    val durationMs: Long,
    val videoId: String,
    val artworkUrl: String,
    val likedAtMs: Long
)

data class PluginRadioLikesSnapshot(
    val likes: List<PluginRadioSavedLike>,
    val dislikedCount: Int,
    val cacheBytes: Long,
    val cacheFiles: Int
)

object PluginManager {
    private const val CATALOG_URL = "https://raw.githubusercontent.com/FixPlot/Resona/main/plugins/catalog.json"

    val defaultCatalog: List<CatalogPlugin> = listOf(
        CatalogPlugin(
            id = "neural_lyrics",
            packageName = "com.aidj.plugin.neurallyrics",
            name = "Resona Neural Lyrics",
            descRu = "Нейросетевой послоговый/побуквенный синк текстов (CTC) и разделение дуэтов Лево/Право.",
            descEn = "On-device neural CTC syllable/word alignment and automatic Left/Right duet vocal split.",
            capabilities = listOf(ResonaPluginContract.CAP_LYRICS_ALIGN, ResonaPluginContract.CAP_DUET_SPLIT),
            sizeLabel = "~65 MB",
            apkUrl = "",
            pageUrl = "${AppUpdater.REPO_URL}/releases"
        ),
        CatalogPlugin(
            id = "stem_engine",
            packageName = "com.aidj.plugin.stems",
            name = "Resona Stem Engine",
            descRu = "Локальное отделение вокала и инструментов для караоке и чистых DJ-переходов.",
            descEn = "Local vocal & instrument separation module for karaoke and clean DJ transitions.",
            capabilities = listOf(ResonaPluginContract.CAP_STEM_SPLIT),
            sizeLabel = "~45 MB",
            apkUrl = "",
            pageUrl = "${AppUpdater.REPO_URL}/releases"
        ),
        CatalogPlugin(
            id = "discovery_radio",
            packageName = "com.aidj.plugin.radio",
            name = "Resona Discovery Radio",
            descRu = "Умная волна новых треков (YT Music, Deezer, SoundCloud, Audius), фильтр студийных записей и список лайков.",
            descEn = "Smart music discovery wave (YT Music, Deezer, SoundCloud, Audius), studio filter & saved likes.",
            capabilities = listOf(ResonaPluginContract.CAP_RADIO_ENGINE, ResonaPluginContract.CAP_RADIO_RESOLVER),
            sizeLabel = "~11 MB",
            apkUrl = "https://github.com/FixPlot/Resona-Plugins/releases/download/discovery-radio-v1.1.0/Resona-DiscoveryRadio-v1.1.0.apk",
            pageUrl = "https://github.com/FixPlot/Resona-Plugins/releases",
            version = "1.1.0"
        ),
        CatalogPlugin(
            id = "media_importer",
            packageName = "com.aidj.plugin.importer",
            name = "Resona Library Importer",
            descRu = "Перенос плейлистов по ссылке (Spotify, YT Music, Deezer, SoundCloud, Яндекс), .csv/.m3u8 и лайков из Радио.",
            descEn = "Import playlists by link (Spotify, YT Music, Deezer, SoundCloud, Yandex), .csv/.m3u8 & Radio likes.",
            capabilities = listOf(ResonaPluginContract.CAP_MEDIA_IMPORTER),
            sizeLabel = "~13 MB",
            apkUrl = "https://github.com/FixPlot/Resona-Plugins/releases/download/media-importer-v1.0.0/Resona-LibraryImporter-v1.0.0.apk",
            pageUrl = "https://github.com/FixPlot/Resona-Plugins/releases",
            version = "1.0.0"
        )
    )

    private val _state = MutableStateFlow(PluginsUiState())
    val state = _state.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val client by lazy { AppHttp.withTimeouts(12, 45, 15) }
    private var prefs: SharedPreferences? = null
    private var appCtx: Context? = null
    private var downloadJob: Job? = null

    private val apkVerRx = Regex("""-v(\d+(?:\.\d+)+)""")

    fun resolveCatalogVersion(item: CatalogPlugin): String {
        val explicit = item.version.trim().removePrefix("v").removePrefix("V")
        if (explicit.isNotBlank()) return explicit
        return apkVerRx.find(item.apkUrl)?.groupValues?.getOrNull(1).orEmpty()
    }

    fun isNewerVersion(installedVer: String, catalogVer: String): Boolean {
        val c = catalogVer.trim().removePrefix("v").removePrefix("V")
        val i = installedVer.trim().removePrefix("v").removePrefix("V")
        if (c.isBlank()) return false
        if (i.isBlank()) return true
        val cp = Regex("\\d+").findAll(c).mapNotNull { it.value.toIntOrNull() }.toList()
        val ip = Regex("\\d+").findAll(i).mapNotNull { it.value.toIntOrNull() }.toList()
        if (cp.isEmpty()) return c != i
        val n = maxOf(cp.size, ip.size)
        for (k in 0 until n) {
            val cv = cp.getOrElse(k) { 0 }
            val iv = ip.getOrElse(k) { 0 }
            if (cv != iv) return cv > iv
        }
        return false
    }

    fun init(ctx: Context) {
        val app = ctx.applicationContext
        if (appCtx == null) appCtx = app
        if (prefs == null) {
            val sp = app.getSharedPreferences("ai_dj_plugins", Context.MODE_PRIVATE)
            prefs = sp
            val sm = sp.getString("stem_model", "fast") ?: "fast"
            val ul = sp.getBoolean("use_stems_lyrics", false)
            val ud = sp.getBoolean("use_stems_dj", true)
            _state.update { it.copy(stemModel = sm, useStemsForLyrics = ul, useStemsForDj = ud) }
            refreshInstalled(app)
        }
    }

    fun refreshInstalled(ctx: Context) {
        val app = ctx.applicationContext
        appCtx = app
        val p = prefs ?: app.getSharedPreferences("ai_dj_plugins", Context.MODE_PRIVATE).also { prefs = it }
        val disabled = p.getStringSet("disabled_ids", emptySet()) ?: emptySet()
        val pm = app.packageManager
        val intent = Intent(ResonaPluginContract.ACTION_PLUGIN_SERVICE)
        val services = runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                pm.queryIntentServices(intent, PackageManager.ResolveInfoFlags.of(PackageManager.GET_META_DATA.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentServices(intent, PackageManager.GET_META_DATA)
            }
        }.getOrDefault(emptyList())

        val found = services.mapNotNull { ri ->
            val si = ri.serviceInfo ?: return@mapNotNull null
            if (!si.exported) return@mapNotNull null
            val meta = si.metaData
            val id = meta?.getString(ResonaPluginContract.META_ID)?.trim().orEmpty().ifEmpty { si.packageName }
            val name = meta?.getString(ResonaPluginContract.META_NAME)?.trim().orEmpty()
                .ifEmpty { ri.loadLabel(pm)?.toString()?.trim().orEmpty().ifEmpty { si.packageName } }
            val desc = meta?.getString(ResonaPluginContract.META_DESC)?.trim().orEmpty()
            val caps = meta?.getString(ResonaPluginContract.META_CAPABILITIES).orEmpty()
                .split(',', ';', ' ').map { it.trim().lowercase(Locale.ROOT) }.filter { it.isNotEmpty() }.toSet()
            val apiVer = meta?.getInt(ResonaPluginContract.META_API_VERSION, ResonaPluginContract.API_VERSION)
                ?: ResonaPluginContract.API_VERSION
            val verName = runCatching {
                val pi = if (Build.VERSION.SDK_INT >= 33) pm.getPackageInfo(si.packageName, PackageManager.PackageInfoFlags.of(0L))
                else @Suppress("DEPRECATION") pm.getPackageInfo(si.packageName, 0)
                pi.versionName ?: "1.0"
            }.getOrDefault("1.0")
            InstalledPlugin(id, si.packageName, si.name, name, desc, verName, apiVer, caps, id !in disabled)
        }.distinctBy { "${it.packageName}/${it.serviceClass}" }

        _state.update { it.copy(installed = found) }
    }

    fun setPluginEnabled(pluginId: String, enabled: Boolean) {
        val p = prefs ?: return
        val cur = HashSet(p.getStringSet("disabled_ids", emptySet()) ?: emptySet())
        if (enabled) cur.remove(pluginId) else cur.add(pluginId)
        p.edit().putStringSet("disabled_ids", cur).apply()
        _state.update { st ->
            st.copy(installed = st.installed.map { if (it.id == pluginId) it.copy(enabled = enabled) else it })
        }
    }

    fun getStemModel(): String = _state.value.stemModel

    fun setStemModel(ctx: Context, model: String) {
        init(ctx)
        val norm = if (model == "hq") "hq" else "fast"
        prefs?.edit()?.putString("stem_model", norm)?.apply()
        _state.update { it.copy(stemModel = norm) }
    }

    fun isUseStemsForLyrics(): Boolean = _state.value.useStemsForLyrics

    fun setUseStemsForLyrics(ctx: Context, enabled: Boolean) {
        init(ctx)
        prefs?.edit()?.putBoolean("use_stems_lyrics", enabled)?.apply()
        _state.update { it.copy(useStemsForLyrics = enabled) }
    }

    fun isUseStemsForDj(): Boolean = _state.value.useStemsForDj

    fun setUseStemsForDj(ctx: Context, enabled: Boolean) {
        init(ctx)
        prefs?.edit()?.putBoolean("use_stems_dj", enabled)?.apply()
        _state.update { it.copy(useStemsForDj = enabled) }
        if (!enabled) StemPlaybackController.clearDjWindow()
    }

    fun isHeavyWarningAccepted(ctx: Context): Boolean {
        init(ctx)
        return prefs?.getBoolean("heavy_warn_ack", false) == true
    }

    fun acceptHeavyWarning(ctx: Context) {
        init(ctx)
        prefs?.edit()?.putBoolean("heavy_warn_ack", true)?.apply()
    }

    fun refreshCatalog(ctx: Context) {
        init(ctx)
        refreshInstalled(ctx)
        if (_state.value.isRefreshing) return
        _state.update { it.copy(isRefreshing = true, lastError = null) }
        scope.launch {
            try {
                val req = Request.Builder().url(CATALOG_URL).header("User-Agent", "Resona-Android").get().build()
                val remote = client.newCall(req).execute().use { r ->
                    if (!r.isSuccessful) return@use null
                    val body = r.body?.string().orEmpty().trim()
                    if (body.isEmpty()) return@use null
                    parseCatalogJson(body)
                }
                _state.update { it.copy(isRefreshing = false, catalog = remote?.takeIf { l -> l.isNotEmpty() } ?: defaultCatalog) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _state.update { it.copy(isRefreshing = false) }
            }
        }
    }

    private fun parseCatalogJson(raw: String): List<CatalogPlugin> = runCatching {
        val arr = if (raw.startsWith("[")) JSONArray(raw) else JSONObject(raw).optJSONArray("plugins") ?: return emptyList()
        List(arr.length()) { i ->
            val o = arr.optJSONObject(i) ?: return@List null
            val id = o.optString("id").trim(); val name = o.optString("name").trim()
            if (id.isEmpty() || name.isEmpty()) return@List null
            val capsArr = o.optJSONArray("capabilities")
            val caps = if (capsArr != null) List(capsArr.length()) { capsArr.optString(it).trim() }.filter { it.isNotEmpty() } else emptyList()
            CatalogPlugin(
                id = id,
                packageName = o.optString("packageName", "").trim(),
                name = name,
                descRu = o.optString("descRu", o.optString("descEn", "")).trim(),
                descEn = o.optString("descEn", o.optString("descRu", "")).trim(),
                capabilities = caps,
                sizeLabel = o.optString("size", "").trim(),
                apkUrl = o.optString("apkUrl", "").trim(),
                pageUrl = o.optString("pageUrl", "${AppUpdater.REPO_URL}/releases").trim(),
                sha256 = o.optString("sha256", ""),
                            version = o.optString("version", "").trim()
            )
        }.filterNotNull()
    }.getOrDefault(emptyList())

    fun downloadAndInstallApk(ctx: Context, downloadId: String, rawUrl: String, fileHint: String, expectedSha256: String = "") {
        val app = ctx.applicationContext
        appCtx = app
        val url = rawUrl.trim()
        val en = AppStrings.current().isEn
        if (!url.startsWith("https://", true) && !url.startsWith("http://", true)) {
            AppToast.show(if (en) "Enter a valid http(s) APK link" else "Укажи корректную http(s)-ссылку на APK", isError = true)
            return
        }
        downloadJob?.cancel()
        _state.update { it.copy(downloadingId = downloadId, downloadProgress = 0f, lastError = null) }
        downloadJob = scope.launch {
            val dir = File(app.cacheDir, "updates").apply { mkdirs() }
            val safe = fileHint.filter { it.isLetterOrDigit() || it == '.' || it == '-' || it == '_' }.ifBlank { "plugin" }
            val name = if (safe.endsWith(".apk", true)) safe else "ResonaPlugin-$safe.apk"
            val outFile = File(dir, name)
            val tmpFile = File(dir, "$name.part")
            var cancelHook: DisposableHandle? = null
            try {
                val req = Request.Builder().url(url).header("User-Agent", "Resona-Android").build()
                val call = client.newCall(req)
                cancelHook = coroutineContext[Job]?.invokeOnCompletion { if (it is CancellationException) call.cancel() }
                call.execute().use { resp ->
                    if (!resp.isSuccessful) error("HTTP ${resp.code}")
                    val body = resp.body ?: error("Empty APK body")
                    val total = body.contentLength()
                    val md = java.security.MessageDigest.getInstance("SHA-256")
                    val buf = ByteArray(32768)
                    var got = 0L; var lastUi = 0L
                    body.byteStream().use { ins ->
                        FileOutputStream(tmpFile).use { fos ->
                            while (true) {
                                ensureActive()
                                val n = ins.read(buf)
                                if (n <= 0) break
                                fos.write(buf, 0, n)
                                md.update(buf, 0, n)
                                got += n
                                val now = System.currentTimeMillis()
                                if (now - lastUi >= 90L) {
                                    lastUi = now
                                    val prog = if (total > 0L) (got.toFloat() / total).coerceIn(0f, 1f) else 0f
                                    _state.update { it.copy(downloadProgress = prog) }
                                }
                            }
                        }
                    }
                    if (got < 65_536L || (total > 0L && got < total)) error("Incomplete APK download")
                    if (expectedSha256.length == 64) {
                        val hex = md.digest().joinToString("") { "%02x".format(it) }
                        if (!hex.equals(expectedSha256, true)) error("APK SHA-256 mismatch")
                    }
                }
                if (!tmpFile.renameTo(outFile)) { tmpFile.copyTo(outFile, overwrite = true); tmpFile.delete() }
                _state.update { it.copy(downloadingId = null, downloadProgress = 1f, lastError = null) }
                withContext(Dispatchers.Main) { AppUpdater.triggerInstall(app, outFile) }
            } catch (e: CancellationException) {
                runCatching { tmpFile.delete() }
                _state.update { it.copy(downloadingId = null, downloadProgress = 0f) }
                throw e
            } catch (e: Exception) {
                runCatching { tmpFile.delete() }
                val msg = e.message?.take(120) ?: "Download failed"
                _state.update { it.copy(downloadingId = null, downloadProgress = 0f, lastError = msg) }
                AppToast.show(msg, isError = true)
            } finally {
                cancelHook?.dispose()
            }
        }
    }

    fun cancelDownload() {
        downloadJob?.cancel(); downloadJob = null
        _state.update { it.copy(downloadingId = null, downloadProgress = 0f) }
    }

    fun openExternalUrl(ctx: Context, url: String) {
        runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    fun findActivePlugin(capability: String): InstalledPlugin? =
        _state.value.installed.firstOrNull { it.enabled && capability in it.capabilities }

    suspend fun pingPlugin(ctx: Context, plugin: InstalledPlugin): Result<String> = withContext(Dispatchers.IO) {
        val app = ctx.applicationContext
        val done = CompletableDeferred<Result<String>>()
        val reply = Messenger(object : Handler(Looper.getMainLooper()) {
            override fun handleMessage(msg: Message) {
                if (msg.what == ResonaPluginContract.MSG_RESULT && !done.isCompleted) {
                    val ok = msg.data.getBoolean("ok", true)
                    val info = msg.data.getString("info").orEmpty().ifBlank { "OK (API v${plugin.apiVersion})" }
                    done.complete(if (ok) Result.success(info) else Result.failure(IllegalStateException(msg.data.getString("error") ?: "Plugin error")))
                }
            }
        })
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                runCatching {
                    val m = Message.obtain(null, ResonaPluginContract.MSG_PING).apply { replyTo = reply }
                    Messenger(service).send(m)
                }.onFailure { if (!done.isCompleted) done.complete(Result.failure(it)) }
            }
            override fun onServiceDisconnected(name: ComponentName?) {
                if (!done.isCompleted) done.complete(Result.failure(IllegalStateException("Disconnected")))
            }
        }
        val intent = Intent(ResonaPluginContract.ACTION_PLUGIN_SERVICE).setClassName(plugin.packageName, plugin.serviceClass)
        val bound = runCatching { app.bindService(intent, conn, Context.BIND_AUTO_CREATE) }.getOrDefault(false)
        if (!bound) return@withContext Result.failure(IllegalStateException("Bind failed"))
        try {
            withTimeoutOrNull(4_000L) { done.await() } ?: Result.failure(IllegalStateException("Ping timeout"))
        } finally {
            runCatching { app.unbindService(conn) }
        }
    }

    suspend fun requestLyricsAlignment(
        ctx: Context,
        track: Track,
        baseLyrics: TrackLyrics,
        audioUriOverride: Uri? = null,
        isIsolatedVocal: Boolean = false,
        onProgress: (Float) -> Unit
    ): Result<TrackLyrics>? {
        init(ctx)
        val plugin = findActivePlugin(ResonaPluginContract.CAP_LYRICS_ALIGN) ?: return null
        val app = ctx.applicationContext
        val done = CompletableDeferred<Result<TrackLyrics>>()
        val reply = Messenger(object : Handler(Looper.getMainLooper()) {
            override fun handleMessage(msg: Message) {
                when (msg.what) {
                    ResonaPluginContract.MSG_PROGRESS -> onProgress(msg.data.getFloat("progress", 0f).coerceIn(0f, 1f))
                    ResonaPluginContract.MSG_RESULT -> if (!done.isCompleted) {
                        val ok = msg.data.getBoolean("ok", false)
                        val json = msg.data.getString("alignedJson").orEmpty()
                        val parsed = if (ok && json.isNotBlank()) TrackLyrics.fromJson(json)?.takeIf { it.hasLyrics && it.isRichSynced } else null
                        if (parsed != null) done.complete(Result.success(parsed))
                        else done.complete(Result.failure(IllegalStateException(msg.data.getString("error") ?: "Plugin returned no alignment")))
                    }
                }
            }
        })
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                runCatching {
                    val reqData = Bundle().apply {
                        putInt("apiVersion", ResonaPluginContract.API_VERSION)
                        val targetUri = audioUriOverride ?: track.uri
                        putString("audioUri", targetUri.toString())
                        putString("title", track.title)
                        putString("artist", track.artist)
                        putLong("durationMs", track.durationMs)
                        putString("lyricsJson", baseLyrics.toJson().toString())
                        putBoolean("isIsolatedVocal", isIsolatedVocal)
                    }
                    val m = Message.obtain(null, ResonaPluginContract.MSG_ALIGN_LYRICS).apply {
                        data = reqData
                        replyTo = reply
                    }
                    Messenger(service).send(m)
                }.onFailure { if (!done.isCompleted) done.complete(Result.failure(it)) }
            }
            override fun onServiceDisconnected(name: ComponentName?) {
                if (!done.isCompleted) done.complete(Result.failure(IllegalStateException("Plugin service crashed")))
            }
        }
        val targetUri = audioUriOverride ?: track.uri
        val needGrant = targetUri.scheme == "content" && targetUri.authority != "com.aidj.plugin.stems.files"
        val granted = needGrant && runCatching {
            app.grantUriPermission(plugin.packageName, targetUri, Intent.FLAG_GRANT_READ_URI_PERMISSION); true
        }.getOrDefault(false)
        val intent = Intent(ResonaPluginContract.ACTION_PLUGIN_SERVICE).setClassName(plugin.packageName, plugin.serviceClass)
        val bound = runCatching { app.bindService(intent, conn, Context.BIND_AUTO_CREATE) }.getOrDefault(false)
        if (!bound) {
            if (granted) runCatching { app.revokeUriPermission(plugin.packageName, targetUri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            return Result.failure(IllegalStateException("Failed to bind ${plugin.name}"))
        }
        return try {
            withTimeoutOrNull(180_000L) { done.await() } ?: Result.failure(IllegalStateException("Plugin timeout"))
        } finally {
            runCatching { app.unbindService(conn) }
            if (granted) runCatching { app.revokeUriPermission(plugin.packageName, targetUri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        }
    }

    suspend fun requestStemSeparation(
        ctx: Context,
        track: Track,
        model: String = getStemModel(),
        startMs: Long = -1L,
        endMs: Long = -1L,
        wantVocals: Boolean = true,
        wantInst: Boolean = true,
        vocalsOnly16k: Boolean = false,
        onProgress: (Float) -> Unit = {}
    ): Result<StemSeparationResult>? {
        init(ctx)
        val plugin = findActivePlugin(ResonaPluginContract.CAP_STEM_SPLIT) ?: return null
        val app = ctx.applicationContext
        val done = CompletableDeferred<Result<StemSeparationResult>>()
        val reply = Messenger(object : Handler(Looper.getMainLooper()) {
            override fun handleMessage(msg: Message) {
                when (msg.what) {
                    ResonaPluginContract.MSG_PROGRESS -> onProgress(msg.data.getFloat("progress", 0f).coerceIn(0f, 1f))
                    ResonaPluginContract.MSG_RESULT -> if (!done.isCompleted) {
                        val ok = msg.data.getBoolean("ok", false)
                        if (ok) {
                            val voc = msg.data.getString("vocalsUri")?.takeIf { it.isNotBlank() }?.let { Uri.parse(it) }
                            val inst = msg.data.getString("instUri")?.takeIf { it.isNotBlank() }?.let { Uri.parse(it) }
                            done.complete(Result.success(StemSeparationResult(
                                vocalsUri = voc, instUri = inst,
                                model = msg.data.getString("model", model),
                                cached = msg.data.getBoolean("cached", false),
                                elapsedMs = msg.data.getLong("elapsedMs", 0L)
                            )))
                        } else {
                            done.complete(Result.failure(IllegalStateException(msg.data.getString("error") ?: "Stem separation failed")))
                        }
                    }
                }
            }
        })
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                runCatching {
                    val req = Bundle().apply {
                        putInt("apiVersion", ResonaPluginContract.API_VERSION)
                        putString("audioUri", track.uri.toString())
                        putString("model", model)
                        putLong("startMs", startMs)
                        putLong("endMs", endMs)
                        putBoolean("wantVocals", wantVocals)
                        putBoolean("wantInst", wantInst)
                        putBoolean("vocalsOnly16k", vocalsOnly16k)
                        putString("cacheKey", "${track.id}_${track.durationMs}")
                        putString("callerPackage", app.packageName)
                    }
                    val m = Message.obtain(null, ResonaPluginContract.MSG_SEPARATE_STEMS).apply {
                        data = req
                        replyTo = reply
                    }
                    Messenger(service).send(m)
                }.onFailure { if (!done.isCompleted) done.complete(Result.failure(it)) }
            }
            override fun onServiceDisconnected(name: ComponentName?) {
                if (!done.isCompleted) done.complete(Result.failure(IllegalStateException("Stem service crashed")))
            }
        }
        val granted = track.uri.scheme == "content" && runCatching {
            app.grantUriPermission(plugin.packageName, track.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION); true
        }.getOrDefault(false)
        val intent = Intent(ResonaPluginContract.ACTION_PLUGIN_SERVICE).setClassName(plugin.packageName, plugin.serviceClass)
        val bound = runCatching { app.bindService(intent, conn, Context.BIND_AUTO_CREATE) }.getOrDefault(false)
        if (!bound) {
            if (granted) runCatching { app.revokeUriPermission(plugin.packageName, track.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            return Result.failure(IllegalStateException("Failed to bind ${plugin.name}"))
        }
        return try {
            withTimeoutOrNull(300_000L) { done.await() } ?: Result.failure(IllegalStateException("Stem Engine timeout"))
        } finally {
            runCatching { app.unbindService(conn) }
            if (granted) runCatching { app.revokeUriPermission(plugin.packageName, track.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        }
    }

    fun isRadioPluginActive(): Boolean = findActivePlugin(ResonaPluginContract.CAP_RADIO_ENGINE) != null

    private suspend fun sendRadioIpc(
        ctx: Context,
        what: Int,
        payload: Bundle,
        timeoutMs: Long,
        onStatus: ((String) -> Unit)? = null
    ): Result<Bundle>? {
        init(ctx)
        val plugin = findActivePlugin(ResonaPluginContract.CAP_RADIO_ENGINE) ?: return null
        val app = ctx.applicationContext
        val done = CompletableDeferred<Result<Bundle>>()
        val reply = Messenger(object : Handler(Looper.getMainLooper()) {
            override fun handleMessage(msg: Message) {
                when (msg.what) {
                    ResonaPluginContract.MSG_PROGRESS -> {
                        val note = msg.data.getString("note").orEmpty()
                        if (note.isNotBlank()) onStatus?.invoke(note)
                    }
                    ResonaPluginContract.MSG_RESULT -> if (!done.isCompleted) {
                        val b = Bundle(msg.data)
                        if (b.getBoolean("ok", false)) done.complete(Result.success(b))
                        else done.complete(Result.failure(IllegalStateException(b.getString("error") ?: "Radio plugin error")))
                    }
                }
            }
        })
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                runCatching {
                    payload.putInt("apiVersion", ResonaPluginContract.API_VERSION)
                    payload.putString("callerPackage", app.packageName)
                    val m = Message.obtain(null, what).apply { data = payload; replyTo = reply }
                    Messenger(service).send(m)
                }.onFailure { if (!done.isCompleted) done.complete(Result.failure(it)) }
            }
            override fun onServiceDisconnected(name: ComponentName?) {
                if (!done.isCompleted) done.complete(Result.failure(IllegalStateException("Radio plugin disconnected")))
            }
        }
        val intent = Intent(ResonaPluginContract.ACTION_PLUGIN_SERVICE).setClassName(plugin.packageName, plugin.serviceClass)
        val bound = runCatching { app.bindService(intent, conn, Context.BIND_AUTO_CREATE) }.getOrDefault(false)
        if (!bound) return Result.failure(IllegalStateException("Failed to bind ${plugin.name}"))
        return try {
            withTimeoutOrNull(timeoutMs) { done.await() } ?: Result.failure(IllegalStateException("Radio plugin timeout"))
        } finally {
            runCatching { app.unbindService(conn) }
        }
    }

    suspend fun requestRadioNextTrack(
        ctx: Context,
        seedArtist: String,
        seedTitle: String,
        seedBpm: Float,
        seedGenre: String,
        moodPrompt: String,
        extraSeedsJson: String,
        aiCandidatesJson: String,
        excludeKeysJson: String,
        audioQuality: String,
        clearQueue: Boolean,
        onStatus: (String) -> Unit
    ): Result<PluginRadioTrackResult>? {
        val req = Bundle().apply {
            putString("seedArtist", seedArtist)
            putString("seedTitle", seedTitle)
            putFloat("seedBpm", seedBpm)
            putString("seedGenre", seedGenre)
            putString("moodPrompt", moodPrompt)
            putString("extraSeedsJson", extraSeedsJson)
            putString("aiCandidatesJson", aiCandidatesJson)
            putString("excludeKeysJson", excludeKeysJson)
            putString("audioQuality", audioQuality)
            putBoolean("clearQueue", clearQueue)
            putBoolean("isEn", AppStrings.current().isEn)
        }
        val res = sendRadioIpc(ctx, ResonaPluginContract.MSG_RADIO_NEXT_TRACK, req, 55_000L, onStatus) ?: return null
        return res.mapCatching { b ->
            val audioStr = b.getString("audioUri").orEmpty()
            if (audioStr.isBlank()) error("Plugin returned empty audioUri")
            PluginRadioTrackResult(
                artist = b.getString("artist").orEmpty(),
                title = b.getString("title").orEmpty(),
                album = b.getString("album").orEmpty(),
                durationMs = b.getLong("durationMs", 0L),
                videoId = b.getString("videoId").orEmpty(),
                artworkUrl = b.getString("artworkUrl").orEmpty(),
                sourceLabel = b.getString("sourceLabel").orEmpty(),
                audioUri = Uri.parse(audioStr),
                audioExt = b.getString("audioExt").orEmpty().ifBlank { "m4a" },
                artUri = b.getString("artUri")?.takeIf { it.isNotBlank() }?.let { Uri.parse(it) },
                lrcText = b.getString("lrcText").orEmpty()
            )
        }
    }

    suspend fun sendRadioFeedback(
        ctx: Context,
        action: String,
        artist: String = "",
        title: String = "",
        album: String = "",
        artworkUrl: String = "",
        videoId: String = "",
        durationMs: Long = 0L
    ): Result<Pair<Int, Int>>? {
        val req = Bundle().apply {
            putString("action", action)
            putString("artist", artist)
            putString("title", title)
            putString("album", album)
            putString("artworkUrl", artworkUrl)
            putString("videoId", videoId)
            putLong("durationMs", durationMs)
        }
        return sendRadioIpc(ctx, ResonaPluginContract.MSG_RADIO_FEEDBACK, req, 8_000L)?.map { b ->
            b.getInt("likedCount", 0) to b.getInt("dislikedCount", 0)
        }
    }

    suspend fun fetchRadioLikesSnapshot(ctx: Context): Result<PluginRadioLikesSnapshot>? {
        val res = sendRadioIpc(ctx, ResonaPluginContract.MSG_RADIO_GET_LIKES, Bundle(), 8_000L) ?: return null
        return res.map { b ->
            val raw = b.getString("likesJson").orEmpty()
            val list = runCatching {
                val arr = JSONArray(raw)
                List(arr.length()) { i ->
                    val o = arr.getJSONObject(i)
                    PluginRadioSavedLike(
                        id = o.optString("id"),
                        artist = o.optString("artist"),
                        title = o.optString("title"),
                        album = o.optString("album"),
                        durationMs = o.optLong("durationMs", 0L),
                        videoId = o.optString("videoId"),
                        artworkUrl = o.optString("artworkUrl"),
                        likedAtMs = o.optLong("ts", 0L)
                    )
                }.filter { it.artist.isNotBlank() && it.title.isNotBlank() }
            }.getOrDefault(emptyList())
            PluginRadioLikesSnapshot(
                likes = list,
                dislikedCount = b.getInt("dislikedCount", 0),
                cacheBytes = b.getLong("cacheBytes", 0L),
                cacheFiles = b.getInt("cacheFiles", 0)
            )
        }
    }

    suspend fun clearPluginRadioCache(ctx: Context): Boolean =
        sendRadioIpc(ctx, ResonaPluginContract.MSG_RADIO_CLEAR_CACHE, Bundle(), 8_000L)?.isSuccess == true

    fun isMediaImporterInstalled(): Boolean = findActivePlugin(ResonaPluginContract.CAP_MEDIA_IMPORTER) != null

    fun launchMediaImporter(
        ctx: Context,
        accentArgb: Int,
        isLight: Boolean,
        isEn: Boolean,
        initialUrl: String = "",
        initialPlaylistName: String = "",
        initialTracksJson: String = ""
    ): Boolean {
        init(ctx)
        val app = ctx.applicationContext
        val plugin = findActivePlugin(ResonaPluginContract.CAP_MEDIA_IMPORTER)
        if (plugin == null) {
            AppToast.show(
                if (isEn) "Install «Resona Library Importer» in Settings → Plugins"
                else "Установи плагин «Resona Library Importer» в Настройки → Плагины",
                isError = true
            )
            return false
        }
        scope.launch {
            val ipcDir = File(app.cacheDir, "plugin_ipc").apply { mkdirs() }
            val knownFile = File(ipcDir, "known_tracks.json")
            runCatching {
                val arr = JSONArray()
                DjEngine.state.value.allTracks.forEach { tr ->
                    if (tr.isRadio || tr.isRemoteJam) return@forEach
                    arr.put(
                        JSONObject()
                            .put("k", RadioStore.normKey(tr.artist, tr.title))
                            .put("a", tr.artist)
                            .put("t", tr.title)
                            .put("fn", tr.fileName)
                    )
                }
                knownFile.writeText(arr.toString(), Charsets.UTF_8)
            }
            val knownUri = runCatching {
                androidx.core.content.FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", knownFile)
            }.getOrNull()

            var tracksUri: Uri? = null
            if (initialTracksJson.length > 2) {
                val trFile = File(ipcDir, "import_tracks.json")
                runCatching { trFile.writeText(initialTracksJson, Charsets.UTF_8) }
                tracksUri = runCatching {
                    androidx.core.content.FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", trFile)
                }.getOrNull()
            }

            val folderHint = if (TrackRepository.getFolderMode(app) == FolderMode.CUSTOM) {
                TrackRepository.getSelectedFolders(app).firstOrNull().orEmpty()
            } else "Music/Resona"

            val intent = Intent(ResonaPluginContract.ACTION_MEDIA_IMPORTER).apply {
                setPackage(plugin.packageName)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                putExtra("callerPackage", app.packageName)
                putExtra("isEn", isEn)
                putExtra("isLight", isLight)
                putExtra("accentArgb", accentArgb)
                putExtra("targetFolder", folderHint)
                if (initialUrl.isNotBlank()) putExtra("initialUrl", initialUrl)
                if (initialPlaylistName.isNotBlank()) putExtra("initialPlaylistName", initialPlaylistName)
                if (knownUri != null) {
                    putExtra("knownTracksUri", knownUri.toString())
                    app.grantUriPermission(plugin.packageName, knownUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    clipData = android.content.ClipData.newRawUri("ipc", knownUri)
                }
                if (tracksUri != null) {
                    putExtra("initialTracksUri", tracksUri.toString())
                    app.grantUriPermission(plugin.packageName, tracksUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            }
            withContext(Dispatchers.Main) {
                runCatching { app.startActivity(intent) }.onFailure {
                    AppToast.show(
                        if (isEn) "Failed to open Importer plugin" else "Не удалось открыть плагин импорта",
                        isError = true
                    )
                }
            }
        }
        return true
    }
}
