package com.aidj.app

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import kotlinx.coroutines.*
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request as NpRequest
import org.schabi.newpipe.extractor.downloader.Response as NpResponse
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.io.File
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.math.abs

data class RadioTrackQuery(
    val artist: String,
    val title: String,
    val album: String = "",
    val durationMs: Long = 0L,
    val ytVideoId: String = ""
)

data class ResolvedRadioAudio(
    val url: String = "",
    val mime: String = "audio/mp4",
    val ua: String = RadioAudioResolver.BROWSER_UA,
    val videoId: String = "",
    val sourceLabel: String = "",
    val localFile: File? = null
)

interface RadioAudioProvider {
    val name: String
    suspend fun resolve(ctx: Context, q: RadioTrackQuery): ResolvedRadioAudio?
}

object RadioAudioResolver {
    const val BROWSER_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/133.0.0.0 Safari/537.36"

    private val BAD_YT_WORDS = listOf(
        "live", "concert", "karaoke", "cover", "sped up", "slowed",
        "nightcore", "1 hour", "10 hours", "full album", "reaction",
        "tutorial", "piano cover", "guitar cover", "8d audio", "bass boosted"
    )

    private val npInited = AtomicBoolean(false)
    private val npInitLock = Any()
    private val http by lazy { AppHttp.withTimeouts(10, 22, 15) }
    @Volatile var lastFailureSummary: String = ""
        private set

    private val providers: List<RadioAudioProvider> = listOf(
        PluginRadioProvider(),
        NewPipeYouTubeProvider(),
        NewPipeSoundCloudProvider(),
        AudiusRadioProvider()
    )

    fun ensureNewPipeInit() {
        if (npInited.get()) return
        synchronized(npInitLock) {
            if (npInited.get()) return
            NewPipe.init(OkHttpNewPipeDownloader(http))
            npInited.set(true)
        }
    }

    suspend fun resolve(ctx: Context, q: RadioTrackQuery): ResolvedRadioAudio? {
        val errs = ArrayList<String>(4)
        for (p in providers) {
            currentCoroutineContext().ensureActive()
            val hit = try {
                p.resolve(ctx, q)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                errs.add("${p.name}:${e.message?.take(36) ?: e.javaClass.simpleName}")
                null
            }
            if (hit != null) {
                lastFailureSummary = ""
                return hit
            }
        }
        lastFailureSummary = errs.joinToString("; ").ifBlank { "no stream found" }
        return null
    }

    internal fun isAcceptableItem(itemTitle: String, lenSec: Long, q: RadioTrackQuery): Boolean {
        if (lenSec in 1..55 || lenSec > 620) return false
        val wantSec = q.durationMs / 1000L
        if (wantSec > 60 && lenSec > 0 && abs(lenSec - wantSec) > 65) return false
        val lowFound = itemTitle.lowercase(Locale.ROOT)
        val lowWant = (q.title + " " + q.album).lowercase(Locale.ROOT)
        return BAD_YT_WORDS.none { bw -> bw in lowFound && bw !in lowWant }
    }

    internal fun titleLooksRelated(itemTitle: String, uploader: String, q: RadioTrackQuery): Boolean {
        val found = RadioStore.normKey(uploader, itemTitle)
        val wantTitle = RadioStore.normKey("", q.title)
        val wantArt = RadioStore.normKey(q.artist.substringBefore(',').trim(), "")
        if (wantTitle.length >= 4 && wantTitle in found) return true
        val titleWords = q.title.lowercase(Locale.ROOT).split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= 3 }
        val hitWords = titleWords.count { it in itemTitle.lowercase(Locale.ROOT) }
        val artHit = wantArt.length >= 3 && wantArt in found
        return (titleWords.isNotEmpty() && hitWords * 2 >= titleWords.size) && (artHit || hitWords >= 2)
    }

    internal fun pickBestNewPipeAudio(streams: List<AudioStream>, sourceLabel: String, videoId: String = ""): ResolvedRadioAudio? {
        var bestM4a: Pair<Int, ResolvedRadioAudio>? = null
        var bestWebm: Pair<Int, ResolvedRadioAudio>? = null
        var bestOther: Pair<Int, ResolvedRadioAudio>? = null
        for (st in streams) {
            if (!st.isUrl) continue
            val url = st.content?.trim().orEmpty()
            if (url.isEmpty() || ".m3u8" in url.lowercase(Locale.US)) continue
            val mime = st.format?.mimeType?.lowercase(Locale.US).orEmpty().ifBlank { "audio/mp4" }
            val br = st.averageBitrate.coerceAtLeast(0)
            val cand = ResolvedRadioAudio(url = url, mime = mime, ua = BROWSER_UA, videoId = videoId, sourceLabel = sourceLabel)
            when {
                mime.startsWith("audio/mp4") || st.format?.suffix == "m4a" -> {
                    if (bestM4a == null || (br in 64..260 && br > bestM4a.first)) bestM4a = br to cand
                }
                mime.startsWith("audio/webm") || st.format?.suffix == "webm" -> {
                    if (bestWebm == null || (br in 64..260 && br > bestWebm.first)) bestWebm = br to cand
                }
                else -> {
                    if (bestOther == null || br > bestOther.first) bestOther = br to cand
                }
            }
        }
        return bestM4a?.second ?: bestWebm?.second ?: bestOther?.second
    }

    private class OkHttpNewPipeDownloader(private val client: okhttp3.OkHttpClient) : Downloader() {
        override fun execute(request: NpRequest): NpResponse {
            val method = request.httpMethod()
            val url = request.url()
            val headers = request.headers()
            val data = request.dataToSend()

            val ct = headers.entries.firstOrNull { it.key.equals("Content-Type", true) }?.value?.firstOrNull()
            val body = when {
                data != null -> data.toRequestBody(ct?.toMediaTypeOrNull())
                method.equals("POST", true) || method.equals("PUT", true) || method.equals("PATCH", true) ->
                    ByteArray(0).toRequestBody(ct?.toMediaTypeOrNull())
                else -> null
            }

            val rb = Request.Builder().url(url).method(method, body)
            var hasUa = false
            for ((k, vals) in headers) {
                if (k.equals("User-Agent", true)) hasUa = true
                rb.removeHeader(k)
                for (v in vals) rb.addHeader(k, v)
            }
            if (!hasUa) rb.header("User-Agent", BROWSER_UA)

            client.newCall(rb.build()).execute().use { resp ->
                if (resp.code == 429) {
                    throw ReCaptchaException("reCaptcha Challenge requested", url)
                }
                val respBody = resp.body?.string().orEmpty()
                return NpResponse(
                    resp.code,
                    resp.message,
                    resp.headers.toMultimap(),
                    respBody,
                    resp.request.url.toString()
                )
            }
        }
    }

    /** Optional future companion APK plugin (e.g., Resona Radio yt-dlp) */
    private class PluginRadioProvider : RadioAudioProvider {
        override val name = "plugin"

        override suspend fun resolve(ctx: Context, q: RadioTrackQuery): ResolvedRadioAudio? {
            val pl = PluginManager.state.value.installed.firstOrNull {
                it.enabled && ResonaPluginContract.CAP_RADIO_RESOLVER in it.capabilities
            } ?: return null

            return withTimeoutOrNull(28_000L) {
                suspendCancellableCoroutine { cont ->
                    val app = ctx.applicationContext
                    var connRef: ServiceConnection? = null
                    val done = AtomicBoolean(false)

                    fun finish(res: ResolvedRadioAudio?) {
                        if (!done.compareAndSet(false, true)) return
                        connRef?.let { runCatching { app.unbindService(it) } }
                        if (cont.isActive) cont.resume(res)
                    }

                    val replyMessenger = Messenger(object : Handler(Looper.getMainLooper()) {
                        override fun handleMessage(msg: Message) {
                            if (msg.what == ResonaPluginContract.MSG_RESULT) {
                                val b = msg.data
                                val ok = b.getBoolean("ok", false)
                                if (!ok) { finish(null); return }
                                val localPath = b.getString("localPath").orEmpty()
                                val localF = localPath.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.exists() && it.length() > 64_000L }
                                val streamUrl = b.getString("streamUrl").orEmpty()
                                val mime = b.getString("mime").orEmpty().ifBlank { "audio/mp4" }
                                val ua = b.getString("ua").orEmpty().ifBlank { BROWSER_UA }
                                val vid = b.getString("videoId").orEmpty().ifBlank { q.ytVideoId }
                                if (localF != null || streamUrl.isNotBlank()) {
                                    finish(ResolvedRadioAudio(streamUrl, mime, ua, vid, "plugin:${pl.id}", localF))
                                } else {
                                    finish(null)
                                }
                            }
                        }
                    })

                    val sc = object : ServiceConnection {
                        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                            runCatching {
                                val msg = Message.obtain(null, ResonaPluginContract.MSG_RESOLVE_RADIO_AUDIO).apply {
                                    replyTo = replyMessenger
                                    data = Bundle().apply {
                                        putString("artist", q.artist)
                                        putString("title", q.title)
                                        putString("album", q.album)
                                        putString("videoId", q.ytVideoId)
                                        putLong("durationMs", q.durationMs)
                                    }
                                }
                                Messenger(service).send(msg)
                            }.onFailure { finish(null) }
                        }
                        override fun onServiceDisconnected(name: ComponentName?) { finish(null) }
                    }
                    connRef = sc
                    cont.invokeOnCancellation {
                        done.set(true)
                        runCatching { app.unbindService(sc) }
                    }
                    val intent = Intent(ResonaPluginContract.ACTION_PLUGIN_SERVICE).apply {
                        component = ComponentName(pl.packageName, pl.serviceClass)
                    }
                    val bound = runCatching { app.bindService(intent, sc, Context.BIND_AUTO_CREATE) }.getOrDefault(false)
                    if (!bound) finish(null)
                }
            }
        }
    }

    private class NewPipeYouTubeProvider : RadioAudioProvider {
        override val name = "yt"

        override suspend fun resolve(ctx: Context, q: RadioTrackQuery): ResolvedRadioAudio? {
            ensureNewPipeInit()
            val yt = ServiceList.YouTube

            if (q.ytVideoId.length == 11) {
                runCatching {
                    val ext = yt.getStreamExtractor("https://www.youtube.com/watch?v=${q.ytVideoId}")
                    ext.fetchPage()
                    if (isAcceptableItem(ext.name.orEmpty(), ext.length, q)) {
                        pickBestNewPipeAudio(ext.audioStreams, "yt-direct", q.ytVideoId)?.let { return it }
                    }
                }
            }

            val qText = "${q.artist.substringBefore(',').trim()} -${q.title}"
            val candidates = LinkedHashMap<String, StreamInfoItem>()

            // 1. YouTube Music songs search (clean studio tracks)
            runCatching {
                val se = yt.getSearchExtractor(qText, listOf("music_songs"), "")
                se.fetchPage()
                for (item in se.initialPage.items) {
                    if (item is StreamInfoItem && item.url.isNotBlank()) {
                        candidates.putIfAbsent(item.url, item)
                        if (candidates.size >= 4) break
                    }
                }
            }

            // 2. Fallback to general YouTube search if YT Music returned too few
            if (candidates.size < 2) {
                runCatching {
                    val se = yt.getSearchExtractor("$qText audio")
                    se.fetchPage()
                    for (item in se.initialPage.items) {
                        if (item is StreamInfoItem && item.url.isNotBlank()) {
                            candidates.putIfAbsent(item.url, item)
                            if (candidates.size >= 6) break
                        }
                    }
                }
            }

            var tried = 0
            for (item in candidates.values) {
                currentCoroutineContext().ensureActive()
                if (!isAcceptableItem(item.name.orEmpty(), item.duration, q)) continue
                if (!titleLooksRelated(item.name.orEmpty(), item.uploaderName.orEmpty(), q)) continue
                tried++
                val res = runCatching {
                    val ext = yt.getStreamExtractor(item.url)
                    ext.fetchPage()
                    if (!isAcceptableItem(ext.name.orEmpty(), ext.length, q)) return@runCatching null
                    pickBestNewPipeAudio(ext.audioStreams, "yt-npe", ext.id.orEmpty())
                }.getOrNull()
                if (res != null) return res
                if (tried >= 3) break
            }
            return null
        }
    }

    private class NewPipeSoundCloudProvider : RadioAudioProvider {
        override val name = "sc"

        override suspend fun resolve(ctx: Context, q: RadioTrackQuery): ResolvedRadioAudio? {
            ensureNewPipeInit()
            val sc = ServiceList.SoundCloud
            val qText = "${q.artist.substringBefore(',').trim()}${q.title}"
            val se = sc.getSearchExtractor(qText)
            se.fetchPage()
            var tried = 0
            for (item in se.initialPage.items) {
                currentCoroutineContext().ensureActive()
                if (item !is StreamInfoItem || item.url.isBlank()) continue
                if (!isAcceptableItem(item.name.orEmpty(), item.duration, q)) continue
                if (!titleLooksRelated(item.name.orEmpty(), item.uploaderName.orEmpty(), q)) continue
                tried++
                val res = runCatching {
                    val ext = sc.getStreamExtractor(item.url)
                    ext.fetchPage()
                    pickBestNewPipeAudio(ext.audioStreams, "sc-npe")
                }.getOrNull()
                if (res != null) return res
                if (tried >= 3) break
            }
            return null
        }
    }

    private class AudiusRadioProvider : RadioAudioProvider {
        override val name = "audius"

        override suspend fun resolve(ctx: Context, q: RadioTrackQuery): ResolvedRadioAudio? {
            val qText = "${q.artist.substringBefore(',').trim()}${q.title}"
            val url = "https://api.audius.co/v1/tracks/search?query=${URLEncoder.encode(qText, "UTF-8")}&app_name=Resona"
            val req = Request.Builder().url(url).header("User-Agent", "Resona/6.2").build()
            val body = http.newCall(req).execute().use { r -> if (r.isSuccessful) r.body?.string() else null } ?: return null
            val arr = JSONObject(body).optJSONArray("data") ?: return null
            val wantT = RadioStore.normKey("", q.title)
            for (i in 0 until minOf(5, arr.length())) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id")
                val dur = o.optLong("duration", 0L)
                if (id.isBlank() || dur !in 65..540) continue
                val nt = RadioStore.normKey("", o.optString("title"))
                if (nt.contains(wantT) || wantT.contains(nt)) {
                    return ResolvedRadioAudio(
                        url = "https://api.audius.co/v1/tracks/$id/stream?app_name=Resona",
                        mime = "audio/mpeg",
                        ua = "Resona/6.2",
                        sourceLabel = "audius"
                    )
                }
            }
            return null
        }
    }
}
