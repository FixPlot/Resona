package com.aidj.app

import android.content.Context
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import okhttp3.*
import okio.ByteString
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.TimeUnit

object EdgeTtsClient {
    private const val TOKEN = "6A5AA1D4EAFF4E9FB37E23D68491D6F4"
    private const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 Safari/537.36 Edg/143.0.0.0"
    private val client by lazy { OkHttpClient.Builder().connectTimeout(12, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build() }

    suspend fun synthesize(ctx: Context, cfg: AiDjConfig, script: String, stamp: Long): File {
        val mp3 = try {
            fetchMp3(cfg, script, "2-143.0.3650.75")
        } catch (e: Exception) {
            if (e.message?.contains("403") == true) fetchMp3(cfg, script, "1-143.0.3650.75") else throw e
        }
        return File(ctx.cacheDir, "dj_speech_edge_$stamp.mp3").apply { writeBytes(mp3) }
    }

    private suspend fun fetchMp3(cfg: AiDjConfig, script: String, gecVer: String): ByteArray {
        val voice = cfg.effectiveEdgeVoice
        val cid = UUID.randomUUID().toString().replace("-", "")
        val rid = UUID.randomUUID().toString().replace("-", "")
        val fileTime = (System.currentTimeMillis() + 11_644_473_600_000L) * 10_000L
        val gec = EdgeGec.generateToken(fileTime)
        val url = "wss://speech.platform.bing.com/consumer/speech/synthesize/readaloud/edge/v1?TrustedClientToken=$TOKEN&Sec-MS-GEC=$gec&Sec-MS-GEC-Version=$gecVer&ConnectionId=$cid"
        val (rate, pitch) = when (cfg.persona) {
            DjPersona.NIGHT_FM -> "-4%" to "-2Hz"
            DjPersona.SPOTIFY_DJ -> "+6%" to "+0Hz"
            DjPersona.BRO -> "+4%" to "+0Hz"
            DjPersona.CUSTOM -> "+2%" to "+0Hz"
        }
        val req = Request.Builder().url(url).header("Origin", "chrome-extension://jdiccldimpdaibmpdkjnbmckianbfold").header("User-Agent", UA).header("Pragma", "no-cache").header("Cache-Control", "no-cache").build()
        val done = CompletableDeferred<ByteArray>()
        val out = ByteArrayOutputStream(32_768)
        val ts = SimpleDateFormat("EEE MMM dd yyyy HH:mm:ss 'GMT+0000 (Coordinated Universal Time)'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date())

        val ws = client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(w: WebSocket, r: Response) {
                w.send("X-Timestamp:$ts\r\nContent-Type:application/json; charset=utf-8\r\nPath:speech.config\r\n\r\n{\"context\":{\"synthesis\":{\"audio\":{\"metadataoptions\":{\"sentenceBoundaryEnabled\":\"false\",\"wordBoundaryEnabled\":\"false\"},\"outputFormat\":\"audio-24khz-48kbitrate-mono-mp3\"}}}}")
                val lang = if (voice.shortName.startsWith("ru-")) "ru-RU" else "en-US"
                val esc = script.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&apos;")
                w.send("X-RequestId:$rid\r\nContent-Type:application/ssml+xml\r\nX-Timestamp:$ts\r\nPath:ssml\r\n\r\n<speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis' xml:lang='$lang'><voice name='${voice.shortName}'><prosody pitch='$pitch' rate='$rate' volume='+0%'>$esc</prosody></voice></speak>")
            }
            override fun onMessage(w: WebSocket, b: ByteString) {
                val a = b.toByteArray(); if (a.size <= 2) return
                val hl = ((a[0].toInt() and 0xFF) shl 8) or (a[1].toInt() and 0xFF)
                if (2 + hl < a.size && String(a, 2, hl, Charsets.UTF_8).contains("Path:audio")) synchronized(out) { out.write(a, 2 + hl, a.size - 2 - hl) }
            }
            override fun onMessage(w: WebSocket, t: String) {
                if (t.contains("Path:turn.end")) { if (!done.isCompleted) done.complete(synchronized(out) { out.toByteArray() }); w.close(1000, "ok") }
            }
            override fun onFailure(w: WebSocket, t: Throwable, r: Response?) {
                if (!done.isCompleted) done.completeExceptionally(IllegalStateException(r?.let { "HTTP ${it.code}" } ?: (t.message ?: "ws err")))
            }
            override fun onClosed(w: WebSocket, c: Int, r: String) {
                if (!done.isCompleted) { val b = synchronized(out) { out.toByteArray() }; if (b.size > 200) done.complete(b) else done.completeExceptionally(IllegalStateException("Closed $c")) }
            }
        })
        val mp3 = try { withTimeout(18_000L) { done.await() } } finally { runCatching { ws.cancel() } }
        if (mp3.size < 200) throw IllegalStateException("Empty Edge audio")
        return mp3
    }
}
