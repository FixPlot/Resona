package com.aidj.app

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.*
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@Immutable
data class DiscoveredPc(
    val name: String,
    val host: String,
    val port: Int
) {
    val address: String get() = "$host:$port"
}

@Immutable
data class PcQueueItem(
    val index: Int,
    val title: String,
    val artist: String,
    val isCurrent: Boolean
)

@Immutable
data class PcRemoteState(
    val deviceName: String = "AI DJ PC",
    val isPlaying: Boolean = false,
    val isMixing: Boolean = false,
    val posMs: Long = 0L,
    val durMs: Long = 0L,
    val syncedAtMs: Long = 0L,
    val volume: Float = 0.85f,
    val muted: Boolean = false,
    val autoMix: Boolean = true,
    val activeMood: String = "",
    val trackId: Long = 0L,
    val title: String = "",
    val artist: String = "",
    val fileName: String = "",
    val matchKey: String = "",
    val bpm: Float = 0f,
    val key: String = "",
    val art: ImageBitmap? = null,
    val queue: List<PcQueueItem> = emptyList()
)

@Immutable
data class PhoneConnectUiState(
    val serverEnabled: Boolean = true,
    val serverRunning: Boolean = false,
    val localIp: String = "127.0.0.1",
    val pcAddress: String = "",
    val pcConnected: Boolean = false,
    val controlPcMode: Boolean = false,
    val isScanningPc: Boolean = false,
    val discoveredPcs: List<DiscoveredPc> = emptyList(),
    val pcState: PcRemoteState = PcRemoteState(),
    val lastError: String? = null
)

object PhoneConnectManager {
    const val PHONE_HTTP_PORT = 17480
    const val PC_DEFAULT_PORT = 17474
    const val DISCOVERY_PORT = 17475

    private val _state = MutableStateFlow(PhoneConnectUiState())
    val state = _state.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val serverRunning = AtomicBoolean(false)
    private var appCtx: Context? = null
    private var serverSocket: ServerSocket? = null
    private var udpSocket: DatagramSocket? = null
    private var pollJob: Job? = null
    private val pool = Executors.newCachedThreadPool()

    private val lanClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .proxy(Proxy.NO_PROXY)
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(6, TimeUnit.SECONDS)
            .build()
    }

    fun init(ctx: Context) {
        val c = ctx.applicationContext
        if (appCtx != null) return
        appCtx = c
        val p = c.getSharedPreferences("ai_dj_connect", Context.MODE_PRIVATE)
        val srvOn = p.getBoolean("srv_on", true)
        val pcAddr = p.getString("pc_addr", "") ?: ""
        _state.update { it.copy(serverEnabled = srvOn, localIp = detectLanIp(), pcAddress = pcAddr) }
        if (srvOn) startLibraryServer()
        if (pcAddr.isNotBlank()) connectPc(pcAddr, silent = true)
    }

    fun setServerEnabled(enabled: Boolean) {
        appCtx?.getSharedPreferences("ai_dj_connect", Context.MODE_PRIVATE)?.edit()?.putBoolean("srv_on", enabled)?.apply()
        _state.update { it.copy(serverEnabled = enabled) }
        if (enabled) startLibraryServer() else stopLibraryServer()
    }

    fun setControlPcMode(enabled: Boolean) {
        if (enabled && !_state.value.pcConnected) return
        _state.update { it.copy(controlPcMode = enabled) }
    }

    fun normalizePcAddr(raw: String): String {
        val clean = raw.trim().removePrefix("http://").removePrefix("https://").substringBefore('/')
        if (clean.isEmpty()) return ""
        return if (clean.contains(':')) clean else "$clean:$PC_DEFAULT_PORT"
    }

    fun connectPc(rawAddr: String, silent: Boolean = false) {
        val norm = normalizePcAddr(rawAddr)
        if (norm.isBlank()) return
        appCtx?.getSharedPreferences("ai_dj_connect", Context.MODE_PRIVATE)?.edit()?.putString("pc_addr", norm)?.apply()
        _state.update { it.copy(pcAddress = norm, lastError = null) }
        startPollingPc(norm, silent)
    }

    fun disconnectPc() {
        pollJob?.cancel(); pollJob = null
        appCtx?.getSharedPreferences("ai_dj_connect", Context.MODE_PRIVATE)?.edit()?.remove("pc_addr")?.apply()
        _state.update { it.copy(pcAddress = "", pcConnected = false, controlPcMode = false, lastError = null) }
    }

    fun scanForPcs() {
        if (_state.value.isScanningPc) return
        _state.update { it.copy(isScanningPc = true, discoveredPcs = emptyList(), lastError = null) }
        scope.launch {
            try {
                DatagramSocket().use { ds ->
                    ds.broadcast = true
                    ds.soTimeout = 700
                    val msg = "AIDJ_FIND_PC".toByteArray(Charsets.UTF_8)
                    val bcast = InetAddress.getByName("255.255.255.255")
                    val found = LinkedHashMap<String, DiscoveredPc>()
                    val buf = ByteArray(512)
                    repeat(3) {
                        runCatching { ds.send(DatagramPacket(msg, msg.size, bcast, DISCOVERY_PORT)) }
                        val end = System.currentTimeMillis() + 750L
                        while (System.currentTimeMillis() < end) {
                            try {
                                val pkt = DatagramPacket(buf, buf.size)
                                ds.receive(pkt)
                                val txt = String(pkt.data, 0, pkt.length, Charsets.UTF_8).trim()
                                if (txt.startsWith("AIDJ_PC|")) {
                                    val parts = txt.split('|')
                                    val name = parts.getOrNull(1)?.ifBlank { "AI DJ PC" } ?: "AI DJ PC"
                                    val port = parts.getOrNull(2)?.toIntOrNull() ?: PC_DEFAULT_PORT
                                    val host = pkt.address.hostAddress ?: continue
                                    val pc = DiscoveredPc(name, host, port)
                                    found[pc.address] = pc
                                    _state.update { it.copy(discoveredPcs = found.values.toList()) }
                                }
                            } catch (_: SocketTimeoutException) { break }
                        }
                    }
                }
            } finally {
                _state.update { it.copy(isScanningPc = false) }
            }
        }
    }

    private fun startPollingPc(addr: String, silent: Boolean) {
        pollJob?.cancel()
        pollJob = scope.launch {
            var lastArtId = -1L
            var failCount = 0
            while (isActive) {
                try {
                    val req = Request.Builder().url("http://$addr/api/state").get().build()
                    val body = lanClient.newCall(req).execute().use { r ->
                        if (!r.isSuccessful) error("HTTP ${r.code}")
                        r.body?.string().orEmpty()
                    }
                    val o = JSONObject(body)
                    val tr = o.optJSONObject("track")
                    val tid = tr?.optLong("id", 0L) ?: 0L
                    var artImg = _state.value.pcState.art
                    if (tid != 0L && tid != lastArtId) {
                        lastArtId = tid
                        artImg = fetchPcArt(addr, tid)
                    } else if (tid == 0L) {
                        lastArtId = -1L
                        artImg = null
                    }
                    val qArr = o.optJSONArray("queue")
                    val qList = if (qArr != null) List(qArr.length()) { i ->
                        val q = qArr.getJSONObject(i)
                        PcQueueItem(q.optInt("idx", i), q.optString("title"), q.optString("artist"), q.optBoolean("cur", false))
                    } else emptyList()

                    val nextPc = PcRemoteState(
                        deviceName = o.optString("deviceName", "AI DJ PC"),
                        isPlaying = o.optBoolean("isPlaying", false),
                        isMixing = o.optBoolean("isMixing", false),
                        posMs = o.optLong("posMs", 0L),
                        durMs = o.optLong("durMs", 0L),
                        syncedAtMs = System.currentTimeMillis(),
                        volume = o.optDouble("volume", 0.85).toFloat().coerceIn(0f, 1f),
                        muted = o.optBoolean("muted", false),
                        autoMix = o.optBoolean("autoMix", true),
                        activeMood = o.optString("activeMood", ""),
                        trackId = tid,
                        title = tr?.optString("title", "") ?: "",
                        artist = tr?.optString("artist", "") ?: "",
                        fileName = tr?.optString("fileName", "") ?: "",
                        matchKey = tr?.optString("matchKey", "") ?: "",
                        bpm = tr?.optDouble("bpm", 0.0)?.toFloat() ?: 0f,
                        key = tr?.optString("key", "") ?: "",
                        art = artImg,
                        queue = qList
                    )
                    failCount = 0
                    _state.update { it.copy(pcConnected = true, pcState = nextPc, lastError = null) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failCount++
                    if (failCount >= 3) {
                        _state.update {
                            it.copy(
                                pcConnected = false,
                                controlPcMode = false,
                                lastError = if (silent) null else (e.message ?: "PC unreachable")
                            )
                        }
                    }
                }
                delay(if (_state.value.controlPcMode) 650L else 2200L)
            }
        }
    }

    private fun fetchPcArt(addr: String, trackId: Long): ImageBitmap? = runCatching {
        val req = Request.Builder().url("http://$addr/api/art?t=$trackId").get().build()
        lanClient.newCall(req).execute().use { r ->
            if (!r.isSuccessful) return@runCatching null
            val bytes = r.body?.bytes() ?: return@runCatching null
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
        }
    }.getOrNull()

    fun sendPcCommand(cmd: String, value: Any? = null, text: String? = null) {
        val addr = _state.value.pcAddress.ifBlank { return }
        scope.launch {
            runCatching {
                val j = JSONObject().put("cmd", cmd)
                if (value != null) j.put("value", value)
                if (text != null) j.put("text", text)
                val req = Request.Builder()
                    .url("http://$addr/api/cmd")
                    .post(j.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()
                lanClient.newCall(req).execute().close()
            }
        }
    }

    fun sendHandoffToPc() {
        val addr = _state.value.pcAddress.ifBlank { return }
        val dj = DjEngine.state.value
        val cur = dj.current ?: return
        val wasPlaying = dj.isPlaying
        val pos = DjEngine.playbackPosMs.value
        if (wasPlaying) DjEngine.pause()

        val matchKey = "${cur.artist.trim().lowercase(Locale.ROOT)}::${cur.title.trim().lowercase(Locale.ROOT)}"
        scope.launch {
            val ok = runCatching {
                val j = JSONObject()
                    .put("fileName", cur.fileName)
                    .put("matchKey", matchKey)
                    .put("positionMs", pos)
                    .put("isPlaying", wasPlaying)
                val req = Request.Builder()
                    .url("http://$addr/api/handoff")
                    .post(j.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()
                lanClient.newCall(req).execute().use { it.isSuccessful }
            }.getOrDefault(false)
            withContext(Dispatchers.Main) {
                val en = AppStrings.current().isEn
                if (ok) {
                    _state.update { it.copy(controlPcMode = true) }
                    appCtx?.let { Toast.makeText(it, if (en) "Playing on PC" else "Передано на ПК", Toast.LENGTH_SHORT).show() }
                } else {
                    appCtx?.let { Toast.makeText(it, if (en) "PC handoff failed" else "ПК не принял перехват", Toast.LENGTH_SHORT).show() }
                }
            }
        }
    }

    fun pullHandoffFromPc() {
        val pc = _state.value.pcState
        val wasPlaying = pc.isPlaying
        val elapsed = if (wasPlaying && pc.syncedAtMs > 0L) (System.currentTimeMillis() - pc.syncedAtMs).coerceIn(0L, 2500L) else 0L
        val pos = (pc.posMs + elapsed).coerceAtLeast(0L)
        sendPcCommand("pause")
        _state.update { it.copy(controlPcMode = false) }
        if (pc.fileName.isNotBlank() || pc.matchKey.isNotBlank()) {
            DjEngine.receiveHandoff(pc.fileName, pc.matchKey, pos, wasPlaying)
        }
    }

    // --- Phone Library HTTP Server (:17480) & UDP Discovery (:17475) ---

    private fun startLibraryServer() {
        if (serverRunning.getAndSet(true)) return
        val ctx = appCtx ?: run { serverRunning.set(false); return }
        _state.update { it.copy(serverRunning = true, localIp = detectLanIp()) }

        pool.execute {
            runCatching {
                val ss = ServerSocket(PHONE_HTTP_PORT)
                serverSocket = ss
                while (serverRunning.get() && !ss.isClosed) {
                    val sock = ss.accept()
                    pool.execute { handleHttpClient(ctx, sock) }
                }
            }.onFailure {
                serverRunning.set(false)
                _state.update { st -> st.copy(serverRunning = false) }
            }
        }

        pool.execute {
            runCatching {
                val ds = DatagramSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    bind(InetSocketAddress(DISCOVERY_PORT))
                }
                udpSocket = ds
                val buf = ByteArray(256)
                while (serverRunning.get() && !ds.isClosed) {
                    val pkt = DatagramPacket(buf, buf.size)
                    ds.receive(pkt)
                    val msg = String(pkt.data, 0, pkt.length, Charsets.UTF_8).trim()
                    if (msg == "AIDJ_DISCOVER") {
                        val name = Build.MODEL.ifBlank { "Android Phone" }
                        val cnt = DjEngine.state.value.allTracks.size
                        val reply = "AIDJ_PHONE|$name|$PHONE_HTTP_PORT|$cnt".toByteArray(Charsets.UTF_8)
                        ds.send(DatagramPacket(reply, reply.size, pkt.address, DISCOVERY_PORT))
                    }
                }
            }
        }
    }

    fun stopLibraryServer() {
        if (!serverRunning.getAndSet(false)) return
        runCatching { serverSocket?.close() }; serverSocket = null
        runCatching { udpSocket?.close() }; udpSocket = null
        _state.update { it.copy(serverRunning = false) }
    }

    private fun handleHttpClient(ctx: Context, sock: Socket) {
        sock.use { s ->
            s.soTimeout = 15_000
            val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
            val out = s.getOutputStream()
            val reqLine = reader.readLine() ?: return
            val parts = reqLine.split(' ')
            if (parts.size < 2) return
            val method = parts[0]
            val path = parts[1].substringBefore('?')

            var contentLength = 0
            while (true) {
                val h = reader.readLine() ?: break
                if (h.isEmpty()) break
                if (h.startsWith("Content-Length:", ignoreCase = true)) {
                    contentLength = h.substringAfter(':').trim().toIntOrNull() ?: 0
                }
            }

            val allTracks = DjEngine.state.value.allTracks
            when {
                method == "GET" && path == "/ping" -> {
                    val j = JSONObject().put("name", Build.MODEL.ifBlank { "Android Phone" }).put("tracks", allTracks.size)
                    writeJson(out, 200, j.toString())
                }
                method == "GET" && path == "/library" -> {
                    val arr = JSONArray()
                    allTracks.forEach { t ->
                        arr.put(
                            JSONObject()
                                .put("id", t.id.toString())
                                .put("title", t.title)
                                .put("artist", t.artist)
                                .put("album", t.album)
                                .put("durationMs", t.durationMs)
                                .put("fileName", t.fileName)
                                .put("bpm", t.bpm.toDouble())
                                .put("key", t.key)
                                .put("energy", t.energy.toDouble())
                                .put("lufs", t.lufs.toDouble())
                                .put("cueInMs", t.cueInMs)
                                .put("cueOutMs", t.cueOutMs)
                                .put("waveform", t.waveform)
                                .put("beatMs", t.beatMs)
                                .put("introBass", t.introBass.toDouble())
                                .put("outroBass", t.outroBass.toDouble())
                                .put("peak", t.peak.toDouble())
                        )
                    }
                    writeJson(out, 200, arr.toString())
                }
                method == "GET" && path.startsWith("/track/") -> {
                    val id = path.removePrefix("/track/").toLongOrNull()
                    val tr = allTracks.firstOrNull { it.id == id }
                    if (tr == null) { writeStatus(out, 404); return }
                    val len = runCatching { ctx.contentResolver.openAssetFileDescriptor(tr.uri, "r")?.use { it.length } ?: -1L }.getOrDefault(-1L)
                    ctx.contentResolver.openInputStream(tr.uri)?.use { ins ->
                        val hdr = buildString {
                            append("HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nConnection: close\r\n")
                            if (len > 0L) append("Content-Length: $len\r\n")
                            append("\r\n")
                        }
                        out.write(hdr.toByteArray(Charsets.US_ASCII))
                        ins.copyTo(out, 65536)
                        out.flush()
                    } ?: writeStatus(out, 404)
                }
                method == "GET" && path.startsWith("/art/") -> {
                    val id = path.removePrefix("/art/").toLongOrNull()
                    val tr = allTracks.firstOrNull { it.id == id }
                    val bytes = tr?.let { ArtworkLoader.extractRawArtworkBytes(ctx, it) }
                    if (bytes == null || bytes.isEmpty()) { writeStatus(out, 404); return }
                    val hdr = "HTTP/1.1 200 OK\r\nContent-Type: image/jpeg\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                    out.write(hdr.toByteArray(Charsets.US_ASCII))
                    out.write(bytes); out.flush()
                }
                method == "GET" && path.startsWith("/lyrics/") -> {
                    val id = path.removePrefix("/lyrics/").toLongOrNull()
                    val tr = allTracks.firstOrNull { it.id == id }
                    val txt = tr?.let { LyricsLoader.loadRawText(ctx, it) }
                    if (txt.isNullOrBlank()) { writeStatus(out, 404); return }
                    val bytes = txt.toByteArray(Charsets.UTF_8)
                    val hdr = "HTTP/1.1 200 OK\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                    out.write(hdr.toByteArray(Charsets.US_ASCII))
                    out.write(bytes); out.flush()
                }
                method == "POST" && path == "/handoff" -> {
                    val bodyChars = CharArray(contentLength.coerceIn(0, 16384))
                    var read = 0
                    while (read < bodyChars.size) {
                        val n = reader.read(bodyChars, read, bodyChars.size - read)
                        if (n <= 0) break; read += n
                    }
                    val o = runCatching { JSONObject(String(bodyChars, 0, read)) }.getOrNull()
                    if (o != null) {
                        _state.update { it.copy(controlPcMode = false) }
                        DjEngine.receiveHandoff(
                            o.optString("fileName", ""),
                            o.optString("matchKey", ""),
                            o.optLong("positionMs", 0L),
                            o.optBoolean("isPlaying", true)
                        )
                    }
                    writeJson(out, 200, """{"ok":true}""")
                }
                else -> writeStatus(out, 404)
            }
        }
    }

    private fun writeJson(out: OutputStream, code: Int, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val hdr = "HTTP/1.1 $code OK\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
        out.write(hdr.toByteArray(Charsets.US_ASCII))
        out.write(bytes); out.flush()
    }

    private fun writeStatus(out: OutputStream, code: Int) {
        out.write("HTTP/1.1 $code Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
        out.flush()
    }

    private fun detectLanIp(): String = runCatching {
        val addrs = (NetworkInterface.getNetworkInterfaces()?.let { java.util.Collections.list(it) } ?: emptyList())
            .filter { it.isUp && !it.isLoopback && !it.isVirtual }
            .flatMap { java.util.Collections.list(it.inetAddresses) }
            .filterIsInstance<Inet4Address>()
            .map { it.hostAddress ?: "" }
            .filter { it.isNotBlank() }
        addrs.firstOrNull { it.startsWith("192.168.") }
            ?: addrs.firstOrNull { it.startsWith("10.") }
            ?: addrs.firstOrNull()
            ?: "127.0.0.1"
    }.getOrDefault("127.0.0.1")
}