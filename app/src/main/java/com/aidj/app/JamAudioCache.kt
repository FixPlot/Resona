package com.aidj.app

import android.content.Context
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.abs

object JamAudioCache {
    private const val MAX_CACHE_BYTES = 180L * 1024L * 1024L
    private const val MAX_CACHE_FILES = 18

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val dlGate = Semaphore(2)
    private val inFlight = ConcurrentHashMap<Long, CompletableDeferred<Result<File>>>()
    private val dlClient by lazy {
        PhoneConnectManager.lanClient.newBuilder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    private fun cacheDir(ctx: Context): File =
        File(ctx.applicationContext.cacheDir, "jam_cache").apply { mkdirs() }

    private fun safeExt(fileName: String): String =
        fileName.substringAfterLast('.', "")
            .lowercase(Locale.US)
            .filter { it in 'a'..'z' || it in '0'..'9' }
            .takeIf { it.length in 2..5 } ?: "audio"

    private fun fileFor(ctx: Context, trackId: Long, fileName: String): File {
        val safeAbs = if (trackId == Long.MIN_VALUE) 0L else abs(trackId)
        return File(cacheDir(ctx), "jam_${safeAbs}.${safeExt(fileName)}")
    }

    fun getCachedFile(ctx: Context, trackId: Long, fileName: String = ""): File? {
        val dir = cacheDir(ctx)
        if (fileName.isNotBlank()) {
            val exact = fileFor(ctx, trackId, fileName)
            if (exact.exists() && exact.length() > 256L) {
                exact.setLastModified(System.currentTimeMillis())
                return exact
            }
        }
        val safeAbs = if (trackId == Long.MIN_VALUE) 0L else abs(trackId)
        val prefix = "jam_${safeAbs}."
        val found = dir.listFiles { f ->
            f.isFile && !f.name.endsWith(".part") && f.name.startsWith(prefix) && f.length() > 256L
        }?.firstOrNull()
        found?.setLastModified(System.currentTimeMillis())
        return found
    }

    fun preload(ctx: Context, tracks: List<Track>, onReady: ((Long, File) -> Unit)? = null) {
        val app = ctx.applicationContext
        tracks.forEach { t ->
            if (!t.isRemoteJam) return@forEach
            if (t.uri.scheme == "file") return@forEach
            val existing = getCachedFile(app, t.id, t.fileName)
            if (existing != null) {
                onReady?.invoke(t.id, existing)
                return@forEach
            }
            if (inFlight.containsKey(t.id)) return@forEach
            scope.launch {
                val res = ensureDownloaded(app, t)
                res.getOrNull()?.let { f -> onReady?.invoke(t.id, f) }
            }
        }
    }

    suspend fun ensureDownloaded(ctx: Context, track: Track): Result<File> {
        val app = ctx.applicationContext
        if (track.uri.scheme == "file") {
            val p = track.uri.path
            if (!p.isNullOrBlank()) {
                val f = File(p)
                if (f.exists() && f.length() > 256L) return Result.success(f)
            }
        }
        getCachedFile(app, track.id, track.fileName)?.let { return Result.success(it) }

        val urlStr = track.uri.toString()
        if (!urlStr.startsWith("http://", ignoreCase = true) && !urlStr.startsWith("https://", ignoreCase = true)) {
            return Result.failure(IllegalArgumentException("Invalid Jam track URI"))
        }

        val mine = CompletableDeferred<Result<File>>()
        val existing = inFlight.putIfAbsent(track.id, mine)
        if (existing != null) return existing.await()

        scope.launch {
            var tmpFile: File? = null
            var result: Result<File> = Result.failure(IllegalStateException("Download aborted"))
            try {
                result = dlGate.withPermit {
                    getCachedFile(app, track.id, track.fileName)?.let { return@withPermit Result.success(it) }
                    val outFile = fileFor(app, track.id, track.fileName)
                    val tmp = File(outFile.parentFile, "${outFile.name}.part")
                    tmpFile = tmp
                    val pin = runCatching { track.uri.getQueryParameter("pin") }.getOrNull().orEmpty()
                    val req = Request.Builder()
                        .url(urlStr)
                        .apply { if (pin.isNotBlank()) header("X-Resona-Pin", pin) }
                        .get()
                        .build()

                    val call = dlClient.newCall(req)
                    val cancelHook = coroutineContext[Job]?.invokeOnCompletion {
                        if (it is CancellationException) call.cancel()
                    }
                    try {
                        call.execute().use { resp ->
                            if (!resp.isSuccessful) {
                                return@withPermit Result.failure(IllegalStateException("HTTP ${resp.code} (${track.title})"))
                            }
                            val body = resp.body ?: return@withPermit Result.failure(IllegalStateException("Empty audio stream"))
                            val expectedLen = body.contentLength()
                            if (expectedLen > MAX_CACHE_BYTES) {
                                return@withPermit Result.failure(IllegalStateException("Jam track too large ($expectedLen B)"))
                            }
                            var total = 0L
                            var tooLarge = false
                            val buf = ByteArray(32768)
                            body.byteStream().use { ins ->
                                FileOutputStream(tmp).use { fos ->
                                    while (true) {
                                        ensureActive()
                                        val n = ins.read(buf)
                                        if (n <= 0) break
                                        total += n
                                        if (total > MAX_CACHE_BYTES) { tooLarge = true; break }
                                        fos.write(buf, 0, n)
                                    }
                                }
                            }
                            if (tooLarge || total < 256L || (expectedLen > 0L && total < expectedLen)) {
                                runCatching { tmp.delete() }
                                val msg = when {
                                    tooLarge -> "Jam track exceeds cache limit"
                                    expectedLen > 0L && total < expectedLen -> "Truncated Jam track ($total/$expectedLen B)"
                                    else -> "Incomplete Jam track ($total B)"
                                }
                                return@withPermit Result.failure(IllegalStateException(msg))
                            }
                        }
                    } finally {
                        cancelHook?.dispose()
                    }

                    if (!tmp.renameTo(outFile)) {
                        tmp.copyTo(outFile, overwrite = true)
                        tmp.delete()
                    }
                    tmpFile = null
                    outFile.setLastModified(System.currentTimeMillis())
                    evictIfNeeded(app, keepFileName = outFile.name, maxBytes = MAX_CACHE_BYTES)
                    Result.success(outFile)
                }
            } catch (e: CancellationException) {
                runCatching { tmpFile?.delete() }
                result = Result.failure(e)
            } catch (e: Throwable) {
                runCatching { tmpFile?.delete() }
                result = Result.failure(e)
            } finally {
                inFlight.remove(track.id, mine)
                mine.complete(result)
            }
        }
        return mine.await()
    }

    fun trimCache(ctx: Context, maxBytes: Long = 100L * 1024L * 1024L) {
        val app = ctx.applicationContext
        scope.launch { evictIfNeeded(app, keepFileName = null, maxBytes = maxBytes) }
    }

    private fun evictIfNeeded(ctx: Context, keepFileName: String?, maxBytes: Long) {
        runCatching {
            val dir = cacheDir(ctx)
            val all = dir.listFiles() ?: return
            val now = System.currentTimeMillis()
            val files = ArrayList<File>()
            var totalBytes = 0L
            for (f in all) {
                if (!f.isFile) continue
                if (f.name.endsWith(".part")) {
                    if (now - f.lastModified() > 60_000L) f.delete()
                    continue
                }
                files.add(f)
                totalBytes += f.length()
            }
            if (totalBytes <= maxBytes && files.size <= MAX_CACHE_FILES) return
            files.sortBy { it.lastModified() }
            var count = files.size
            for (f in files) {
                if (totalBytes <= maxBytes && count <= MAX_CACHE_FILES) break
                if (f.name == keepFileName) continue
                val sz = f.length()
                if (f.delete()) {
                    totalBytes -= sz
                    count--
                }
            }
        }
    }
}
