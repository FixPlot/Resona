package com.aidj.app

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit

@Immutable
data class ReleaseUpdateInfo(
    val tagName: String,
    val title: String,
    val changelog: String,
    val apkUrl: String,
    val apkName: String,
    val apkSizeBytes: Long,
    val htmlUrl: String,
    val apkSha256: String = ""
)

@Immutable
data class UpdateUiState(
    val currentVersion: String = "",
    val autoCheck: Boolean = true,
    val isChecking: Boolean = false,
    val latest: ReleaseUpdateInfo? = null,
    val isNewerAvailable: Boolean = false,
    val skippedTag: String = "",
    val isDownloading: Boolean = false,
    val downloadProgress: Float = 0f,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val downloadedApkPath: String? = null,
    val lastCheckedMs: Long = 0L,
    val lastError: String? = null
) {
    val hasUpdate: Boolean get() = isNewerAvailable && latest != null && latest.tagName != skippedTag
}

object AppUpdater {
    const val REPO_URL = "https://github.com/FixPlot/Resona"
    private const val LATEST_RELEASE_API = "https://api.github.com/repos/FixPlot/Resona/releases/latest"
    private const val CHECK_COOLDOWN_MS = 12L * 60L * 60L * 1000L

    private val _state = MutableStateFlow(UpdateUiState())
    val state = _state.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var prefs: SharedPreferences? = null
    private var appCtx: Context? = null
    private var checkJob: Job? = null
    private var downloadJob: Job? = null

    private val client by lazy { AppHttp.withTimeouts(12, 40, 15) }

    fun init(ctx: Context) {
        if (prefs != null) return
        val app = ctx.applicationContext
        appCtx = app
        val p = app.getSharedPreferences("ai_dj_updater", Context.MODE_PRIVATE)
        prefs = p
        val ver = runCatching {
            app.packageManager.getPackageInfo(app.packageName, 0).versionName ?: "1.0.0"
        }.getOrDefault("1.0.0")
        _state.value = UpdateUiState(
            currentVersion = ver,
            autoCheck = p.getBoolean("auto_check", true),
            skippedTag = p.getString("skipped_tag", "") ?: "",
            lastCheckedMs = p.getLong("last_checked_ms", 0L)
        )
        scope.launch { cleanOldApks(app) }
    }

    fun setAutoCheck(enabled: Boolean) {
        prefs?.edit()?.putBoolean("auto_check", enabled)?.apply()
        _state.update { it.copy(autoCheck = enabled) }
    }

    fun skipVersion(tag: String) {
        prefs?.edit()?.putString("skipped_tag", tag)?.apply()
        _state.update { it.copy(skippedTag = tag) }
    }

    fun checkIfDue(ctx: Context) {
        init(ctx)
        val st = _state.value
        if (!st.autoCheck) return
        if (System.currentTimeMillis() - st.lastCheckedMs < CHECK_COOLDOWN_MS) return
        checkNow(ctx, silent = true)
    }

    fun checkNow(ctx: Context, silent: Boolean = false) {
        init(ctx)
        if (_state.value.isChecking) return
        _state.update { it.copy(isChecking = true, lastError = if (silent) it.lastError else null) }

        checkJob?.cancel()
        checkJob = scope.launch {
            try {
                val result = fetchLatestRelease()

                val now = System.currentTimeMillis()
                prefs?.edit()?.putLong("last_checked_ms", now)?.apply()

                result.onSuccess { info ->
                    val newer = isRemoteNewer(_state.value.currentVersion, info.tagName)
                    val cached = appCtx?.let { existingApk(it, info) }
                    _state.update {
                        it.copy(
                            isChecking = false,
                            latest = info,
                            isNewerAvailable = newer,
                            downloadedApkPath = cached?.absolutePath,
                            lastCheckedMs = now,
                            lastError = null
                        )
                    }
                    if (!silent) {
                        val en = AppStrings.current().isEn
                        AppToast.show(
                            if (newer) (if (en) "Update available: ${info.tagName}" else "Доступно обновление: ${info.tagName}")
                            else (if (en) "You're on the latest version" else "Установлена последняя версия")
                        )
                    }
                }.onFailure { err ->
                    _state.update {
                        it.copy(
                            isChecking = false,
                            lastCheckedMs = now,
                            lastError = if (silent) null else (err.message ?: "Update check failed")
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        isChecking = false,
                        lastError = if (silent) null else (e.message?.take(120) ?: "Network error")
                    )
                }
            }
        }
    }

    fun downloadAndInstall(ctx: Context, info: ReleaseUpdateInfo) {
        val app = ctx.applicationContext
        appCtx = app
        if (!info.apkUrl.startsWith("$REPO_URL/releases/download/", ignoreCase = true)) {
            openReleasePage(ctx, info.htmlUrl)
            return
        }
        if (_state.value.isDownloading) return

        downloadJob?.cancel()
        _state.update {
            it.copy(
                isDownloading = true,
                downloadProgress = 0f,
                downloadedBytes = 0L,
                totalBytes = info.apkSizeBytes,
                lastError = null
            )
        }
        downloadJob = scope.launch {
            existingApk(app, info)?.let { readyFile ->
                _state.update {
                    it.copy(
                        downloadedApkPath = readyFile.absolutePath,
                        isDownloading = false,
                        downloadProgress = 1f,
                        downloadedBytes = readyFile.length(),
                        totalBytes = readyFile.length()
                    )
                }
                withContext(Dispatchers.Main) { triggerInstall(app, readyFile) }
                return@launch
            }
            val dir = File(app.cacheDir, "updates").apply { mkdirs() }
            val safeName = info.apkName.ifBlank { "Resona-${info.tagName.filter { it.isLetterOrDigit() || it == '.' || it == '-' }}.apk" }
            val outFile = File(dir, safeName)
            val tmpFile = File(dir, "$safeName.part")
            var cancelHook: DisposableHandle? = null
            try {
                val req = Request.Builder()
                    .url(info.apkUrl)
                    .header("User-Agent", "Resona-Android/${_state.value.currentVersion}")
                    .build()
                val call = client.newCall(req)
                cancelHook = coroutineContext[Job]?.invokeOnCompletion {
                    if (it is CancellationException) call.cancel()
                }
                call.execute().use { resp ->
                    if (!resp.isSuccessful) error("Download HTTP ${resp.code}")
                    val body = resp.body ?: error("Empty APK body")
                    val total = body.contentLength().takeIf { it > 0L } ?: info.apkSizeBytes
                    val md = java.security.MessageDigest.getInstance("SHA-256")
                    val buf = ByteArray(32768)
                    var readTotal = 0L
                    var lastUiMs = 0L
                    body.byteStream().use { ins ->
                        FileOutputStream(tmpFile).use { fos ->
                            while (true) {
                                ensureActive()
                                val n = ins.read(buf)
                                if (n <= 0) break
                                fos.write(buf, 0, n)
                                md.update(buf, 0, n)
                                readTotal += n
                                val now = System.currentTimeMillis()
                                if (now - lastUiMs >= 90L) {
                                    lastUiMs = now
                                    val prog = if (total > 0L) (readTotal.toFloat() / total).coerceIn(0f, 1f) else 0f
                                    _state.update { it.copy(downloadedBytes = readTotal, totalBytes = total, downloadProgress = prog) }
                                }
                            }
                        }
                    }
                    if (readTotal < 500_000L) error("Incomplete APK download")
                    if (info.apkSizeBytes > 0L && readTotal != info.apkSizeBytes) error("APK size mismatch")
                    if (info.apkSha256.length == 64) {
                        val got = md.digest().joinToString("") { "%02x".format(it) }
                        if (!got.equals(info.apkSha256, ignoreCase = true)) error("APK SHA-256 mismatch")
                    }
                }
                if (!tmpFile.renameTo(outFile)) {
                    tmpFile.copyTo(outFile, overwrite = true)
                    tmpFile.delete()
                }
                _state.update {
                    it.copy(
                        isDownloading = false,
                        downloadProgress = 1f,
                        downloadedBytes = outFile.length(),
                        totalBytes = outFile.length(),
                        downloadedApkPath = outFile.absolutePath,
                        lastError = null
                    )
                }
                withContext(Dispatchers.Main) { triggerInstall(app, outFile) }
            } catch (e: CancellationException) {
                runCatching { tmpFile.delete() }
                _state.update { it.copy(isDownloading = false, downloadProgress = 0f) }
                throw e
            } catch (e: Exception) {
                runCatching { tmpFile.delete() }
                _state.update {
                    it.copy(isDownloading = false, downloadProgress = 0f, lastError = e.message?.take(120) ?: "Download failed")
                }
            } finally {
                cancelHook?.dispose()
            }
        }
    }

    fun cancelDownload() {
        downloadJob?.cancel()
        downloadJob = null
        _state.update { it.copy(isDownloading = false, downloadProgress = 0f) }
    }

    fun triggerInstall(ctx: Context, file: File) {
        val en = AppStrings.current().isEn
        if (!file.exists()) return
        if (!ctx.packageManager.canRequestPackageInstalls()) {
            AppToast.show(
                if (en) "Allow «Install unknown apps» for Resona, then tap Install again"
                else "Разреши установку для Resona и нажми «Установить» ещё раз",
                durationMs = 3800L
            )
            runCatching {
                ctx.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
            return
        }
        runCatching {
            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            ctx.startActivity(intent)
        }.onFailure {
            AppToast.show(if (en) "Couldn't open installer" else "Не удалось запустить установщик", isError = true)
        }
    }

    fun openReleasePage(ctx: Context, url: String = "$REPO_URL/releases") {
        runCatching {
            ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    private fun existingApk(ctx: Context, info: ReleaseUpdateInfo): File? {
        val dir = File(ctx.cacheDir, "updates")
        if (!dir.exists()) return null
        val safeName = info.apkName.ifBlank { "Resona-${info.tagName.filter { it.isLetterOrDigit() || it == '.' || it == '-' }}.apk" }
        val f = File(dir, safeName)
        if (!f.exists() || f.length() < 500_000L) return null
        if (info.apkSizeBytes > 0L && f.length() != info.apkSizeBytes) return null
        if (info.apkSha256.length == 64) {
            val got = computeFileSha256(f)
            if (!got.equals(info.apkSha256, ignoreCase = true)) {
                runCatching { f.delete() }
                return null
            }
        }
        return f
    }

    private fun computeFileSha256(f: File): String = runCatching {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(32768)
        f.inputStream().use { ins ->
            while (true) {
                val n = ins.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        md.digest().joinToString("") { "%02x".format(it) }
    }.getOrDefault("")

    private val sha256Rx = Regex("(?i)(?:sha-?256[:\\s=]+)?\\b([0-9a-f]{64})\\b")

    private fun extractApkSha256(rawDigest: String, changelog: String): String {
        val d = rawDigest.trim().removePrefix("sha256:").removePrefix("SHA256:").trim()
        if (d.length == 64 && d.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return d.lowercase(Locale.US)
        return sha256Rx.find(changelog)?.groupValues?.get(1)?.lowercase(Locale.US).orEmpty()
    }

    private fun cleanOldApks(ctx: Context) {
        runCatching {
            val dir = File(ctx.cacheDir, "updates")
            if (!dir.exists()) return
            val cutoff = System.currentTimeMillis() - 2L * 24L * 60L * 60L * 1000L
            dir.listFiles()?.forEach { f ->
                if (f.name.endsWith(".part") || f.lastModified() < cutoff) f.delete()
            }
        }
    }

    private fun saveCachedRelease(info: ReleaseUpdateInfo, etag: String?) {
        val j = JSONObject()
            .put("tag", info.tagName)
            .put("title", info.title)
            .put("body", info.changelog)
            .put("apkUrl", info.apkUrl)
            .put("apkName", info.apkName)
            .put("apkSize", info.apkSizeBytes)
            .put("htmlUrl", info.htmlUrl)
            .put("apkSha256", info.apkSha256)
        prefs?.edit()?.apply {
            putString("cached_release", j.toString())
            if (!etag.isNullOrBlank()) putString("cached_etag", etag)
        }?.apply()
    }

    private fun loadCachedRelease(): ReleaseUpdateInfo? = runCatching {
        val raw = prefs?.getString("cached_release", null) ?: return null
        val o = JSONObject(raw)
        val tag = o.optString("tag", "").trim()
        if (tag.isEmpty()) return null
        ReleaseUpdateInfo(
            tagName = tag,
            title = o.optString("title", tag),
            changelog = o.optString("body", ""),
            apkUrl = o.optString("apkUrl", ""),
            apkName = o.optString("apkName", ""),
            apkSizeBytes = o.optLong("apkSize", 0L),
            htmlUrl = o.optString("htmlUrl", "$REPO_URL/releases"),
            apkSha256 = o.optString("apkSha256", "")
        )
    }.getOrNull()

    private fun fetchLatestRelease(): Result<ReleaseUpdateInfo> {
        val cachedInfo = loadCachedRelease()
        val cachedEtag = prefs?.getString("cached_etag", null)?.takeIf { it.isNotBlank() && cachedInfo != null }

        val apiReq = Request.Builder()
            .url(LATEST_RELEASE_API)
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", "Resona-Android/${_state.value.currentVersion}")
            .apply { if (cachedEtag != null) header("If-None-Match", cachedEtag) }
            .build()

        var apiStatus = 0
        val apiParsed = runCatching {
            client.newCall(apiReq).execute().use { resp ->
                apiStatus = resp.code
                if (apiStatus == 304 && cachedInfo != null) {
                    return@use Result.success(cachedInfo)
                }
                val body = resp.body?.string().orEmpty()
                if (apiStatus == 404) {
                    val en = AppStrings.current().isEn
                    return@use Result.failure<ReleaseUpdateInfo>(
                        IllegalStateException(
                            if (en) "No public GitHub releases found (check if repo is public)"
                            else "Публичные релизы не найдены (возможно, репо приватный)"
                        )
                    )
                }
                if (!resp.isSuccessful) {
                    return@use Result.failure(IllegalStateException("GitHub HTTP $apiStatus"))
                }
                val o = JSONObject(body)
                val rawTag = o.optString("tag_name", "").trim()
                val name = o.optString("name", rawTag).trim().ifEmpty { rawTag }
                val changelog = o.optString("body", "").trim()
                val htmlUrl = o.optString("html_url", "$REPO_URL/releases").trim()

                var apkUrl = ""
                var apkName = ""
                var apkSize = 0L
                var apkDigest = "" 
                val assets = o.optJSONArray("assets")
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val ao = assets.optJSONObject(i) ?: continue
                        val an = ao.optString("name", "")
                        if (!an.endsWith(".apk", ignoreCase = true)) continue
                        val url = ao.optString("browser_download_url", "")
                        if (!url.startsWith("$REPO_URL/releases/download/", ignoreCase = true)) continue
                        val sz = ao.optLong("size", 0L)
                        val isBetter = apkUrl.isEmpty() ||
                            compareSemver(an, apkName) > 0 ||
                            (compareSemver(an, apkName) == 0 && an.startsWith("Resona", true) && !apkName.startsWith("Resona", true))
                        if (isBetter) {
                            apkUrl = url; apkName = an; apkSize = sz; apkDigest = ao.optString("digest", "")
                        }
                    }
                }
                val resolvedTag = extractVersionTag(rawTag, apkName, name).ifEmpty { rawTag }
                val info = ReleaseUpdateInfo(resolvedTag, name, changelog, apkUrl, apkName, apkSize, htmlUrl, extractApkSha256(apkDigest, changelog))
                saveCachedRelease(info, resp.header("ETag"))
                Result.success(info)
            }
        }.getOrElse { Result.failure(it) }

        if (apiParsed.isSuccess || apiStatus == 404) return apiParsed

        // Fallback to un-rate-limited github.com web endpoints (bypasses api.github.com 403/429 limits)
        fetchLatestViaWebFallback()?.let { webInfo ->
            saveCachedRelease(webInfo, null)
            return Result.success(webInfo)
        }

        if (apiStatus == 403 || apiStatus == 429) {
            val en = AppStrings.current().isEn
            return Result.failure(
                IllegalStateException(
                    if (en) "GitHub rate limit (HTTP $apiStatus) — try again later or open GitHub"
                    else "Лимит запросов GitHub (HTTP $apiStatus) — попробуй позже или открой GitHub"
                )
            )
        }
        return apiParsed
    }

    private fun fetchLatestViaWebFallback(): ReleaseUpdateInfo? = runCatching {
        val webUa = "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/133.0.0.0 Mobile Safari/537.36"
        val req = Request.Builder()
            .url("$REPO_URL/releases/latest")
            .header("User-Agent", webUa)
            .header("Accept", "text/html,application/xhtml+xml")
            .build()
        val (finalUrl, html) = client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            resp.request.url.toString() to resp.body?.string().orEmpty()
        }
        if (!finalUrl.contains("/releases/tag/", ignoreCase = true)) return null
        val encodedTag = finalUrl.substringAfter("/releases/tag/").substringBefore('?').substringBefore('#').trim()
        if (encodedTag.isEmpty()) return null
        val rawTag = runCatching { URLDecoder.decode(encodedTag, "UTF-8") }.getOrDefault(encodedTag)

        val title = Regex("""<h1[^>]*class="[^"]*d-inline[^"]*"[^>]*>(.*?)</h1>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(html)?.groupValues?.get(1)?.let { htmlToPlain(it) }?.takeIf { it.isNotBlank() } ?: rawTag
        val changelog = extractMarkdownBody(html)

        var apkUrl = ""
        var apkName = ""
        val assetsReq = Request.Builder()
            .url("$REPO_URL/releases/expanded_assets/${URLEncoder.encode(rawTag, "UTF-8").replace("+", "%20")}")
            .header("User-Agent", webUa)
            .header("Accept", "text/html")
            .header("X-Requested-With", "XMLHttpRequest")
            .build()
        val assetsHtml = runCatching {
            client.newCall(assetsReq).execute().use { r -> if (r.isSuccessful) r.body?.string().orEmpty() else "" }
        }.getOrDefault("")

        val apkRx = Regex("href=\"(/FixPlot/Resona/releases/download/[^\"]+\\.apk)\"", RegexOption.IGNORE_CASE)
        for (m in apkRx.findAll(assetsHtml + "\n" + html)) {
            val relHref = m.groupValues[1]
            val an = runCatching { URLDecoder.decode(relHref.substringAfterLast('/'), "UTF-8") }
                .getOrDefault(relHref.substringAfterLast('/'))
            val url = "https://github.com$relHref"
            val isBetter = apkUrl.isEmpty() ||
                compareSemver(an, apkName) > 0 ||
                (compareSemver(an, apkName) == 0 && an.startsWith("Resona", true) && !apkName.startsWith("Resona", true))
            if (isBetter) {
                apkUrl = url; apkName = an
            }
        }

        val resolvedTag = extractVersionTag(rawTag, apkName, title).ifEmpty { rawTag }
        if (apkUrl.isEmpty() && resolvedTag.startsWith("v", ignoreCase = true)) {
            val guessedName = "Resona-$resolvedTag.apk"
            val guessedUrl = "$REPO_URL/releases/download/$encodedTag/$guessedName"
            val okHead = runCatching {
                val hReq = Request.Builder().url(guessedUrl).head().header("User-Agent", webUa).build()
                client.newCall(hReq).execute().use { it.isSuccessful }
            }.getOrDefault(false)
            if (okHead) {
                apkUrl = guessedUrl
                apkName = guessedName
            }
        }
        ReleaseUpdateInfo(resolvedTag, title, changelog, apkUrl, apkName, 0L, finalUrl, extractApkSha256("", changelog))
    }.getOrNull()

    private fun extractMarkdownBody(html: String): String {
        val m = Regex("""<div[^>]*class="[^"]*markdown-body[^"]*"[^>]*>""", RegexOption.IGNORE_CASE).find(html) ?: return ""
        var pos = m.range.last + 1
        var depth = 1
        val divRx = Regex("""<(/?)div\b[^>]*>""", RegexOption.IGNORE_CASE)
        var endPos = -1
        for (dm in divRx.findAll(html, pos)) {
            if (dm.groupValues[1] == "/") depth-- else depth++
            if (depth == 0) { endPos = dm.range.first; break }
        }
        if (endPos <= pos) return ""
        return htmlToPlain(html.substring(pos, endPos))
    }

    private fun htmlToPlain(raw: String): String {
        var s = raw
            .replace(Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE), "\n")
            .replace(Regex("""</p>|</li>|</h[1-6]>""", RegexOption.IGNORE_CASE), "\n")
            .replace(Regex("""<li[^>]*>""", RegexOption.IGNORE_CASE), "• ")
            .replace(Regex("""<[^>]+>"""), "")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&nbsp;", " ")
        s = s.lines().map { it.trimEnd() }.joinToString("\n")
        return s.replace(Regex("""\n{3,}"""), "\n\n").trim()
    }

    private val verRx = Regex("""v?(\d+(?:\.\d+){1,3})""", RegexOption.IGNORE_CASE)

    private fun extractVersionTag(vararg candidates: String): String {
        for (c in candidates) {
            val m = verRx.find(c.trim())
            if (m != null) return "v${m.groupValues[1]}"
        }
        return ""
    }

    private fun compareSemver(a: String, b: String): Int {
        val pa = parseSemver(a)
        val pb = parseSemver(b)
        if (pa.isEmpty() && pb.isEmpty()) return 0
        if (pa.isEmpty()) return -1
        if (pb.isEmpty()) return 1
        val n = maxOf(pa.size, pb.size)
        for (i in 0 until n) {
            val va = pa.getOrElse(i) { 0 }
            val vb = pb.getOrElse(i) { 0 }
            if (va != vb) return va.compareTo(vb)
        }
        return 0
    }

    fun isRemoteNewer(current: String, remote: String): Boolean =
        parseSemver(remote).isNotEmpty() && compareSemver(remote, current) > 0

    private fun parseSemver(raw: String): List<Int> {
        val hit = verRx.find(raw.trim())?.groupValues?.get(1) ?: return emptyList()
        return hit.split('.').mapNotNull { it.toIntOrNull() }
    }
}

private fun fmtMb(bytes: Long): String =
    String.format(Locale.US, "%.1f MB", bytes.toDouble() / (1024.0 * 1024.0))

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UpdateModalSheet(
    accent: Color,
    onDismiss: () -> Unit
) {
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    val view = LocalView.current
    val st by AppUpdater.state.collectAsState()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Color(0xFF11141D),
        contentColor = Color.White
    ) {
        BindWindowVolumeKeys(accent = accent)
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
                    Modifier.size(36.dp).clip(CircleShape).background(accent.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center
                ) { IconRefresh(accent, 18.dp) }
                Column(Modifier.weight(1f)) {
                    Text(
                        if (en) "App Updates" else "Обновления Resona",
                        color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold
                    )
                    Text(
                        if (en) "Installed: v${st.currentVersion} · GitHub Releases"
                        else "Установлена: v${st.currentVersion} · GitHub Releases",
                        color = Color.White.copy(alpha = 0.56f), fontSize = 11.5.sp
                    )
                }
            }

            if (st.isChecking) {
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                        .background(Color.White.copy(alpha = 0.05f))
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.2.dp, color = accent)
                    Text(
                        if (en) "Checking GitHub Releases..." else "Проверяю GitHub Releases...",
                        color = Color.White.copy(alpha = 0.85f), fontSize = 13.5.sp
                    )
                }
            } else if (st.latest != null && st.isNewerAvailable) {
                val info = st.latest!!
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                        .background(accent.copy(alpha = 0.10f))
                        .border(0.8.dp, accent.copy(alpha = 0.44f), RoundedCornerShape(14.dp))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(
                            "v${st.currentVersion} → ${info.tagName}",
                            color = accent, fontSize = 15.sp, fontWeight = FontWeight.ExtraBold
                        )
                        if (info.apkSizeBytes > 0L) {
                            Text(fmtMb(info.apkSizeBytes), color = Color.White.copy(alpha = 0.65f), fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    if (info.title.isNotBlank() && info.title != info.tagName) {
                        Text(info.title, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    }
                    val notes = info.changelog.ifBlank {
                        if (en) "Bug fixes and improvements." else "Исправления и улучшения."
                    }
                    Box(
                        Modifier.fillMaxWidth().heightIn(max = 210.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color.Black.copy(alpha = 0.28f))
                            .verticalScroll(rememberScrollState())
                            .padding(10.dp)
                    ) {
                        Text(notes, color = Color.White.copy(alpha = 0.86f), fontSize = 12.sp, lineHeight = 17.sp)
                    }

                    AnimatedVisibility(visible = st.isDownloading) {
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            LinearProgressIndicator(
                                progress = { st.downloadProgress.coerceIn(0f, 1f) },
                                color = accent,
                                trackColor = Color.White.copy(alpha = 0.14f),
                                modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(50))
                            )
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(
                                    if (st.totalBytes > 0L) "${fmtMb(st.downloadedBytes)} / ${fmtMb(st.totalBytes)}"
                                    else fmtMb(st.downloadedBytes),
                                    color = Color.White.copy(alpha = 0.72f), fontSize = 11.sp
                                )
                                Text("${(st.downloadProgress * 100).toInt()}%", color = accent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }

                val hasReadyApk = st.downloadedApkPath?.let { File(it).exists() } == true
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (st.isDownloading) {
                        OutlinedButton(
                            onClick = { Haptics.tick(ctx, view); AppUpdater.cancelDownload() },
                            modifier = Modifier.fillMaxWidth().height(46.dp),
                            shape = RoundedCornerShape(12.dp)
                        ) { Text(if (en) "Cancel download" else "Отменить загрузку", color = Color(0xFFF87171), fontWeight = FontWeight.Bold) }
                    } else {
                        Button(
                            onClick = { Haptics.snap(ctx, view); AppUpdater.downloadAndInstall(ctx, info) },
                            colors = ButtonDefaults.buttonColors(containerColor = accent),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1.35f).height(46.dp)
                        ) {
                            Text(
                                when {
                                    hasReadyApk -> if (en) "Install APK" else "Установить APK"
                                    info.apkUrl.isNotBlank() -> if (en) "Download & Install" else "Скачать и установить"
                                    else -> if (en) "Open GitHub" else "Открыть на GitHub"
                                },
                                color = Color(0xFF0A0B0F), fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                        }
                        OutlinedButton(
                            onClick = { Haptics.tick(ctx, view); AppUpdater.openReleasePage(ctx, info.htmlUrl) },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(0.75f).height(46.dp)
                        ) { Text("GitHub", color = Color.White, fontSize = 12.5.sp) }
                    }
                }

                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = { Haptics.tick(ctx, view); AppUpdater.skipVersion(info.tagName); onDismiss() }) {
                        Text(if (en) "Skip this version" else "Пропустить эту версию", color = Color.White.copy(alpha = 0.56f), fontSize = 12.sp)
                    }
                    TextButton(onClick = { Haptics.tick(ctx, view); AppUpdater.checkNow(ctx, silent = false) }) {
                        Text(if (en) "Recheck" else "Проверить снова", color = accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            } else {
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                        .background(Color.White.copy(alpha = 0.045f))
                        .border(0.6.dp, Color.White.copy(alpha = 0.09f), RoundedCornerShape(14.dp))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (st.lastError != null) {
                        Text(st.lastError!!, color = Color(0xFFF87171), fontSize = 12.5.sp)
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            IconCheck(Color(0xFF34D399), 16.dp)
                            Text(
                                if (en) "Resona v${st.currentVersion} is up to date"
                                else "Установлена актуальная версия v${st.currentVersion}",
                                color = Color.White, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = { Haptics.tick(ctx, view); AppUpdater.checkNow(ctx, silent = false) },
                        colors = ButtonDefaults.buttonColors(containerColor = accent),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f).height(44.dp)
                    ) { Text(if (en) "Check again" else "Проверить", color = Color(0xFF0A0B0F), fontWeight = FontWeight.Bold) }
                    OutlinedButton(
                        onClick = { Haptics.tick(ctx, view); AppUpdater.openReleasePage(ctx) },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(0.9f).height(44.dp)
                    ) { Text("GitHub", color = Color.White) }
                }
            }
        }
    }
}
