package com.aidj.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.core.content.ContextCompat
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.wifi.WifiManager
import android.os.Build
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.coroutines.channels.Channel
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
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
    val port: Int,
    val isUsb: Boolean = false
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
data class PcClockSnapshot(
    val trackId: Long = 0L,
    val posMs: Long = 0L,
    val durMs: Long = 0L,
    val isPlaying: Boolean = false,
    val isMixing: Boolean = false,
    val hwLatencyMs: Int = 0,
    val syncedAtMs: Long = 0L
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
    val aiOffload: Boolean = false,
    val aiWhisperReady: Boolean = false,
    val activeMood: String = "",
    val trackId: Long = 0L,
    val title: String = "",
    val artist: String = "",
    val fileName: String = "",
    val matchKey: String = "",
    val bpm: Float = 0f,
    val key: String = "",
    val art: ImageBitmap? = null,
    val artBitmap: Bitmap? = null,
    val bgBitmap: Bitmap? = null,
    val bgTop: Color = Color(0xFF1F2A44),
    val bgMid: Color = Color(0xFF101522),
    val accent: Color = Color(0xFF38BDF8),
    val queue: List<PcQueueItem> = emptyList(),
    val hwLatencyMs: Int = 0
)

private data class PcArtBundle(
    val art: ImageBitmap,
    val artBitmap: Bitmap?,
    val bgBitmap: Bitmap?,
    val bgTop: Color,
    val bgMid: Color,
    val accent: Color
)

@Immutable
data class PhoneConnectUiState(
    val serverEnabled: Boolean = false,
    val serverRunning: Boolean = false,
    val localIp: String = "127.0.0.1",
    val usbIp: String = "",
    val usbCablePlugged: Boolean = false,
    val lanPin: String = "",
    val requireLanPin: Boolean = true,
    val pcAddress: String = "",
    val pcConnected: Boolean = false,
    val isUsbConnection: Boolean = false,
    val controlPcMode: Boolean = false,
    val isScanningPc: Boolean = false,
    val isConnectingUsb: Boolean = false,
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
    private val serverEpoch = java.util.concurrent.atomic.AtomicLong(0L)
    private val jamServerNeeded = AtomicBoolean(false)
    private val usbServerNeeded = AtomicBoolean(false)
    private var usbWatcherJob: Job? = null
    private var usbReceiverRegistered = false
    @Volatile private var usbCablePlugged = false
    @Volatile private var usbAutoSuppressed = false
    @Volatile private var savedWifiPcAddr = "" 
    private var appCtx: Context? = null
    private var serverSocket: ServerSocket? = null
    private var udpSocket: DatagramSocket? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var pollJob: Job? = null
    private var streamJob: Job? = null
    private var artFetchJob: Job? = null
    val liveClock = MutableStateFlow(PcClockSnapshot())
    @Volatile var pcSupportsStream: Boolean = false
    @Volatile var isStreamActive: Boolean = false
    @Volatile private var cachedArtId: Long = -1L
    @Volatile private var cachedArtBundle: PcArtBundle? = null
    private val pollWake = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var appForeground = true
    @Volatile private var lastVolumeCmdAtMs = 0L
    private val pinFailures = java.util.concurrent.ConcurrentHashMap<String, Pair<Int, Long>>()

    fun setAppForeground(fg: Boolean) {
        if (appForeground == fg) return
        appForeground = fg
        if (!fg) {
            stopStreamLoop()
            if (!_state.value.controlPcMode) {
                pollJob?.cancel()
                pollJob = null
            }
        } else {
            refreshUsbPluggedState()
            val addr = _state.value.pcAddress
            if (addr.isNotBlank() && pollJob?.isActive != true) {
                startPollingPc(addr, silent = true)
            } else if (pollJob?.isActive == true) {
                if (_state.value.controlPcMode && pcSupportsStream) ensureStreamLoop(addr)
                pollWake.trySend(Unit)
            }
        }
    }
    private val pool = Executors.newFixedThreadPool(16) { r ->
        Thread(r, "resona-lan").apply { isDaemon = true }
    }

    internal val lanClient: OkHttpClient by lazy { AppHttp.withTimeouts(4, 12, 8, noProxy = true) }
    private val offloadClient: OkHttpClient by lazy { AppHttp.withTimeouts(6, 30, 90, noProxy = true) }

    fun init(ctx: Context) {
        val c = ctx.applicationContext
        if (appCtx != null) {
            _state.update { it.copy(localIp = detectLanIp(), usbIp = detectUsbIp()) }
            if (_state.value.serverEnabled && !serverRunning.get()) startLibraryServer()
            refreshUsbPluggedState()
            return
        }
        appCtx = c
        val p = c.getSharedPreferences("ai_dj_connect", Context.MODE_PRIVATE)
        val srvOn = p.getBoolean("srv_on", false)
        val pcAddr = p.getString("pc_addr", "") ?: ""
        if (pcAddr.isNotBlank() && !isUsbAddr(pcAddr)) savedWifiPcAddr = pcAddr
        val pin = p.getString("lan_pin", null)?.takeIf { it.length in 4..12 }
            ?: (100000 + java.security.SecureRandom().nextInt(900000)).toString().also {
                p.edit().putString("lan_pin", it).apply()
            }
        val reqPin = p.getBoolean("req_pin", true)
        _state.update { it.copy(serverEnabled = srvOn, localIp = detectLanIp(), usbIp = detectUsbIp(), lanPin = pin, requireLanPin = reqPin, pcAddress = pcAddr, isUsbConnection = isUsbAddr(pcAddr)) }
        if (srvOn) startLibraryServer()
        if (pcAddr.isNotBlank()) connectPc(pcAddr, silent = true)
        registerUsbReceiver(c)
        refreshUsbPluggedState()
    }

    fun setRequireLanPin(enabled: Boolean) {
        appCtx?.getSharedPreferences("ai_dj_connect", Context.MODE_PRIVATE)?.edit()?.putBoolean("req_pin", enabled)?.apply()
        _state.update { it.copy(requireLanPin = enabled) }
    }

    fun regenerateLanPin() {
        val pin = (100000 + java.security.SecureRandom().nextInt(900000)).toString()
        pinFailures.clear()
        appCtx?.getSharedPreferences("ai_dj_connect", Context.MODE_PRIVATE)?.edit()?.putString("lan_pin", pin)?.apply()
        _state.update { it.copy(lanPin = pin) }
    }

    fun setServerEnabled(enabled: Boolean) {
        appCtx?.getSharedPreferences("ai_dj_connect", Context.MODE_PRIVATE)?.edit()?.putBoolean("srv_on", enabled)?.apply()
        _state.update { it.copy(serverEnabled = enabled) }
        if (enabled) startLibraryServer() else if (!jamServerNeeded.get() && !usbServerNeeded.get()) stopLibraryServer()
    }

    fun ensureServerForJam(): String {
        jamServerNeeded.set(true)
        if (!serverRunning.get()) startLibraryServer()
        val ip = detectLanIp()
        _state.update { it.copy(localIp = ip) }
        return ip
    }

    fun releaseServerForJam() {
        jamServerNeeded.set(false)
        if (!_state.value.serverEnabled && !usbServerNeeded.get()) stopLibraryServer()
    }

    internal fun detectLanIpPublic(): String = detectLanIp()
    internal fun refreshLocalIpPublic(): String { val ip = detectLanIp(); _state.update { it.copy(localIp = ip) }; return ip }
    internal fun collectLanBroadcastsPublic(): Set<InetAddress> = collectLanBroadcasts()
    internal fun acquireTempMulticastPublic(ctx: Context): WifiManager.MulticastLock? = acquireTempMulticast(ctx)

    fun setControlPcMode(enabled: Boolean) {
        if (enabled && !_state.value.pcConnected) return
        _state.update { it.copy(controlPcMode = enabled) }
        if (enabled) {
            val addr = _state.value.pcAddress
            if (addr.isNotBlank() && pollJob?.isActive != true) startPollingPc(addr, silent = true)
            if (addr.isNotBlank() && pcSupportsStream) ensureStreamLoop(addr)
            pollWake.trySend(Unit)
            appCtx?.let { DjService.send(it, DjService.ACT_CONNECT_KEEPALIVE) }
        } else {
            stopStreamLoop()
            if (!appForeground) {
                pollJob?.cancel(); pollJob = null
            }
            appCtx?.let { DjService.send(it, DjService.ACT_SYNC) }
        }
    }

    fun normalizePcAddr(raw: String): String {
        val clean = raw.trim().removePrefix("http://").removePrefix("https://").substringBefore('/')
        if (clean.isEmpty()) return ""
        return if (clean.contains(':')) clean else "$clean:$PC_DEFAULT_PORT"
    }

    fun connectPc(rawAddr: String, silent: Boolean = false) {
        val norm = normalizePcAddr(rawAddr)
        if (norm.isBlank()) return
        val usb = isUsbAddr(norm)
        if (usb) usbAutoSuppressed = false
        connectPcInternal(norm, persist = !usb, silent = silent)
    }

    private fun connectPcInternal(norm: String, persist: Boolean, silent: Boolean) {
        val usb = isUsbAddr(norm)
        if (persist && !usb) {
            savedWifiPcAddr = norm
            appCtx?.getSharedPreferences("ai_dj_connect", Context.MODE_PRIVATE)?.edit()?.putString("pc_addr", norm)?.apply()
        }
        _state.update { it.copy(pcAddress = norm, isUsbConnection = usb, usbIp = detectUsbIp(), lastError = null) }
        startPollingPc(norm, silent)
    }

    fun connectUsb() {
        if (_state.value.isConnectingUsb) return
        _state.update { it.copy(isConnectingUsb = true, lastError = null, usbIp = detectUsbIp()) }
        scope.launch {
            try {
                if (!_state.value.serverEnabled) setServerEnabled(true)
                else if (!serverRunning.get()) startLibraryServer()

                // 1. ADB USB tunnel (127.0.0.1) — полностью в обход любого VPN
                val adbPc = probePcDirect("127.0.0.1", PC_DEFAULT_PORT, isUsb = true)
                if (adbPc != null) {
                    connectPc(adbPc.address, silent = false)
                    withContext(Dispatchers.Main) {
                        val en = AppStrings.current().isEn
                        AppToast.show(if (en) "Connected via USB" else "Подключено по USB")
                    }
                    return@launch
                }

                // 2. USB Tethering (RNDIS / NCM) fallback
                val usbBcasts = collectUsbBroadcasts()
                val found = discoverPcsOnTargets(usbBcasts, markUsb = true)
                val tetherPc = found.firstOrNull()
                if (tetherPc != null) {
                    connectPc(tetherPc.address, silent = false)
                    withContext(Dispatchers.Main) {
                        val en = AppStrings.current().isEn
                        AppToast.show(if (en) "Connected via USB Tethering" else "Подключено через USB-модем")
                    }
                    return@launch
                }

                val en = AppStrings.current().isEn
                _state.update {
                    it.copy(
                        lastError = if (en) "PC not found over USB. Connect cable and enable USB Bridge in Resona Desktop (or USB Tethering)."
                        else "ПК по USB не найден. Подключи кабель и включи USB-режим в Resona Desktop (или USB-модем)."
                    )
                }
            } finally {
                _state.update { it.copy(isConnectingUsb = false, usbIp = detectUsbIp()) }
            }
        }
    }

    fun connectPcAndHandoff(rawAddr: String) {
        val norm = normalizePcAddr(rawAddr)
        if (norm.isBlank()) return
        connectPc(norm, silent = false)
        scope.launch {
            val deadline = System.currentTimeMillis() + 5_000L
            while (System.currentTimeMillis() < deadline) {
                val st = _state.value
                if (st.pcConnected && st.pcAddress == norm) {
                    withContext(Dispatchers.Main) {
                        if (DjEngine.state.value.current != null) sendHandoffToPc()
                        else setControlPcMode(true)
                    }
                    return@launch
                }
                delay(180L)
            }
        }
    }

    fun disconnectPc() {
        val wasUsb = _state.value.isUsbConnection
        if (wasUsb) usbAutoSuppressed = true else savedWifiPcAddr = ""
        stopStreamLoop(); artFetchJob?.cancel(); pcSupportsStream = false
        pollJob?.cancel(); pollJob = null
        if (!wasUsb) {
            appCtx?.getSharedPreferences("ai_dj_connect", Context.MODE_PRIVATE)?.edit()?.remove("pc_addr")?.apply()
        }
        _state.update { it.copy(pcAddress = "", pcConnected = false, isUsbConnection = false, controlPcMode = false, lastError = null) }
        appCtx?.let { DjService.send(it, DjService.ACT_SYNC) }
    }

    fun scanForPcs() {
        if (_state.value.isScanningPc) return
        _state.update { it.copy(isScanningPc = true, discoveredPcs = emptyList(), lastError = null) }
        scope.launch {
            val ctx = appCtx
            val tempLock = ctx?.let { acquireTempMulticast(it) }
            try {
                val found = LinkedHashMap<String, DiscoveredPc>()
                probePcDirect("127.0.0.1", PC_DEFAULT_PORT, isUsb = true)?.let { usbPc ->
                    found[usbPc.address] = usbPc
                    _state.update { it.copy(discoveredPcs = found.values.toList()) }
                }
                val targets = collectLanBroadcasts()
                val usbPref = detectUsbIp().substringBeforeLast('.', "")
                discoverPcsOnTargets(targets, markUsb = false).forEach { pc ->
                    val isUsbHost = usbPref.isNotEmpty() && pc.host.startsWith("$usbPref.")
                    val item = if (isUsbHost) pc.copy(isUsb = true) else pc
                    found[item.address] = item
                }
                _state.update { it.copy(discoveredPcs = found.values.toList(), usbIp = detectUsbIp()) }
            } finally {
                runCatching { if (tempLock?.isHeld == true) tempLock.release() }
                _state.update { it.copy(isScanningPc = false) }
            }
        }
    }

    private fun stopStreamLoop() {
        streamJob?.cancel()
        streamJob = null
        isStreamActive = false
    }

    private fun readFullyBytes(ins: java.io.InputStream, buf: ByteArray, offset: Int, len: Int): Boolean {
        var got = 0
        while (got < len) {
            val n = ins.read(buf, offset + got, len - got)
            if (n <= 0) return false
            got += n
        }
        return true
    }

    private fun ensureStreamLoop(addr: String) {
        if (!appForeground || !_state.value.controlPcMode || !pcSupportsStream) return
        if (streamJob?.isActive == true) return
        streamJob = scope.launch {
            val streamClient = lanClient.newBuilder().readTimeout(5, TimeUnit.SECONDS).build()
            val frame = ByteArray(148)
            val bb = java.nio.ByteBuffer.wrap(frame).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            val bars = FloatArray(AudioSpectrumBus.BARS)
            val wave = FloatArray(AudioSpectrumBus.WAVE_POINTS)
            var backoffMs = 600L
            while (isActive && appForeground && _state.value.controlPcMode && _state.value.pcConnected && _state.value.pcAddress == addr) {
                try {
                    val rb = Request.Builder().url("http://$addr/api/stream").get()
                    if (isUsbAddr(addr)) rb.header("X-Resona-Transport", "usb")
                    streamClient.newCall(rb.build()).execute().use { resp ->
                        if (!resp.isSuccessful) {
                            if (resp.code == 404) { pcSupportsStream = false; return@launch }
                            error("Stream HTTP ${resp.code}")
                        }
                        val ins = resp.body?.byteStream() ?: error("Empty stream")
                        isStreamActive = true
                        backoffMs = 600L
                        var lastTid = Long.MIN_VALUE
                        var lastPlaying = false
                        var lastMixing = false
                        while (isActive && appForeground && _state.value.controlPcMode && _state.value.pcConnected && _state.value.pcAddress == addr) {
                            if (!readFullyBytes(ins, frame, 0, 2)) break
                            if (frame[0] != 0x52.toByte() || frame[1] != 0x53.toByte()) break
                            if (!readFullyBytes(ins, frame, 2, frame.size - 2)) break
                            if (frame[3] != 1.toByte()) break
                            val flags = frame[2].toInt() and 0xFF
                            val playing = (flags and 1) != 0
                            val mixing = (flags and 2) != 0
                            val tid = bb.getLong(8)
                            val posMs = bb.getLong(16)
                            val durMs = bb.getLong(24)
                            val hwLat = bb.getShort(32).toInt() and 0xFFFF
                            for (i in 0 until AudioSpectrumBus.BARS) {
                                bars[i] = (frame[36 + i].toInt() and 0xFF) / 255f
                            }
                            for (w in 0 until AudioSpectrumBus.WAVE_POINTS) {
                                wave[w] = ((frame[84 + w].toInt() and 0xFF) - 128) / 100f
                            }
                            AudioSpectrumBus.pushRemoteBars(bars, wave)
                            liveClock.value = PcClockSnapshot(tid, posMs, durMs, playing, mixing, hwLat, System.currentTimeMillis())
                            if (tid != lastTid || playing != lastPlaying || mixing != lastMixing) {
                                lastTid = tid; lastPlaying = playing; lastMixing = mixing
                                pollWake.trySend(Unit)
                            }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                } finally {
                    isStreamActive = false
                }
                if (!isActive || !pcSupportsStream || !appForeground || !_state.value.controlPcMode) break
                delay(backoffMs)
                backoffMs = (backoffMs * 2L).coerceAtMost(2500L)
            }
        }
    }

    private fun startPollingPc(addr: String, silent: Boolean) {
        pollJob?.cancel()
        if (!appForeground && !_state.value.controlPcMode) return
        pollJob = scope.launch {
            val prevPc = _state.value.pcState
            if (prevPc.art != null && prevPc.trackId != 0L) {
                cachedArtId = prevPc.trackId
                cachedArtBundle = PcArtBundle(prevPc.art!!, prevPc.artBitmap, prevPc.bgBitmap, prevPc.bgTop, prevPc.bgMid, prevPc.accent)
            }
            var failCount = 0
            while (isActive) {
                if (!appForeground && !_state.value.controlPcMode) break
                try {
                    val rb = Request.Builder().url("http://$addr/api/state").get()
                    if (isUsbAddr(addr)) rb.header("X-Resona-Transport", "usb")
                    if (serverRunning.get()) {
                        rb.header("X-AIDJ-Phone-Port", PHONE_HTTP_PORT.toString())
                        rb.header("X-AIDJ-Phone-Name", Build.MODEL.ifBlank { "Android Phone" })
                        val stNow = _state.value
                        if (stNow.requireLanPin && stNow.lanPin.isNotBlank()) {
                            rb.header("X-Resona-Pin", stNow.lanPin)
                        }
                    }
                    val reqStartMs = System.currentTimeMillis()
                    val body = lanClient.newCall(rb.build()).execute().use { r ->
                        if (!r.isSuccessful) error("HTTP ${r.code}")
                        r.body?.string().orEmpty()
                    }
                    val stateMidMs = (reqStartMs + System.currentTimeMillis()) / 2L
                    val o = JSONObject(body)
                    if (!isStreamActive) {
                        o.optJSONArray("spectrum")?.takeIf { it.length() >= 8 }?.let { sArr ->
                            val sBars = FloatArray(sArr.length()) { i -> sArr.optDouble(i, 0.0).toFloat() }
                            AudioSpectrumBus.pushRemoteBars(sBars)
                        }
                    }
                    val hasStream = o.optBoolean("stream", false)
                    val hwLat = o.optInt("hwLatencyMs", 0).coerceIn(0, 1000)
                    pcSupportsStream = hasStream

                    val tr = o.optJSONObject("track")
                    val tid = tr?.optLong("id", 0L) ?: 0L
                    if (tid == 0L) {
                        artFetchJob?.cancel(); cachedArtId = -1L; cachedArtBundle = null
                    } else if (tid != cachedArtId) {
                        cachedArtId = tid
                        cachedArtBundle = null
                        artFetchJob?.cancel()
                        artFetchJob = scope.launch {
                            val fetched = fetchPcArt(addr, tid)
                            if (isActive && cachedArtId == tid && fetched != null) {
                                cachedArtBundle = fetched
                                _state.update { stCur ->
                                    if (stCur.pcState.trackId != tid) stCur
                                    else stCur.copy(
                                        pcState = stCur.pcState.copy(
                                            art = fetched.art, artBitmap = fetched.artBitmap, bgBitmap = fetched.bgBitmap,
                                            bgTop = fetched.bgTop, bgMid = fetched.bgMid, accent = fetched.accent
                                        )
                                    )
                                }
                            }
                        }
                    }
                    val artNow = if (cachedArtId == tid) cachedArtBundle else null
                    val qArr = o.optJSONArray("queue")
                    val qList = if (qArr != null) List(qArr.length()) { i ->
                        val q = qArr.getJSONObject(i)
                        PcQueueItem(q.optInt("idx", i), q.optString("title"), q.optString("artist"), q.optBoolean("cur", false))
                    } else emptyList()

                    val playing = o.optBoolean("isPlaying", false)
                    val mixing = o.optBoolean("isMixing", false)
                    val posMs = o.optLong("posMs", 0L)
                    val durMs = o.optLong("durMs", 0L)

                    val nextPc = PcRemoteState(
                        deviceName = o.optString("deviceName", "AI DJ PC"),
                        isPlaying = playing, isMixing = mixing, posMs = posMs, durMs = durMs,
                        syncedAtMs = stateMidMs,
                        volume = if (System.currentTimeMillis() - lastVolumeCmdAtMs < 900L) _state.value.pcState.volume else o.optDouble("volume", 0.85).toFloat().coerceIn(0f, 1f),
                        muted = if (System.currentTimeMillis() - lastVolumeCmdAtMs < 900L) _state.value.pcState.muted else o.optBoolean("muted", false),
                        autoMix = o.optBoolean("autoMix", true),
                        aiOffload = o.optBoolean("aiOffload", false),
                        aiWhisperReady = o.optBoolean("aiWhisperReady", false),
                        activeMood = o.optString("activeMood", ""),
                        trackId = tid,
                        title = tr?.optString("title", "") ?: "",
                        artist = tr?.optString("artist", "") ?: "",
                        fileName = tr?.optString("fileName", "") ?: "",
                        matchKey = tr?.optString("matchKey", "") ?: "",
                        bpm = tr?.optDouble("bpm", 0.0)?.toFloat() ?: 0f,
                        key = tr?.optString("key", "") ?: "",
                        art = artNow?.art, artBitmap = artNow?.artBitmap, bgBitmap = artNow?.bgBitmap,
                        bgTop = artNow?.bgTop ?: Color(0xFF1F2A44), bgMid = artNow?.bgMid ?: Color(0xFF101522),
                        accent = artNow?.accent ?: Color(0xFF38BDF8), queue = qList, hwLatencyMs = hwLat
                    )
                    failCount = 0
                    val prevSt = _state.value
                    val changed = !prevSt.pcConnected || prevSt.lastError != null || nextPc.isPlaying ||
                        nextPc.copy(syncedAtMs = prevSt.pcState.syncedAtMs) != prevSt.pcState
                    if (changed) _state.update { it.copy(pcConnected = true, pcState = nextPc, lastError = null) }
                    if (!isStreamActive) {
                        liveClock.value = PcClockSnapshot(tid, posMs, durMs, playing, mixing, hwLat, stateMidMs)
                    }
                    if (hasStream && appForeground && _state.value.controlPcMode) ensureStreamLoop(addr)
                    else stopStreamLoop()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failCount++
                    if (failCount >= 3) {
                        stopStreamLoop()
                        val wasControl = _state.value.controlPcMode
                        _state.update {
                            it.copy(pcConnected = false, controlPcMode = false, lastError = if (silent) null else (e.message ?: "PC unreachable"))
                        }
                        if (wasControl) appCtx?.let { DjService.send(it, DjService.ACT_SYNC) }
                    }
                }
                if (!appForeground && !_state.value.controlPcMode) break
                val waitMs = when {
                    failCount >= 8 -> 30_000L
                    failCount >= 5 -> 15_000L
                    failCount >= 3 -> 5_000L
                    _state.value.controlPcMode && appForeground && isStreamActive -> 2_000L
                    _state.value.controlPcMode && appForeground -> 550L
                    _state.value.controlPcMode -> 1_600L
                    else -> 2_200L
                }
                withTimeoutOrNull(waitMs) { pollWake.receive() }
            }
        }
    }

    private fun fetchPcArt(addr: String, trackId: Long): PcArtBundle? = runCatching {
        val req = Request.Builder().url("http://$addr/api/art?t=$trackId").get().build()
        lanClient.newCall(req).execute().use { r ->
            if (!r.isSuccessful) return@runCatching null
            val bytes = r.body?.bytes() ?: return@runCatching null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            var s = 1
            val maxSide = maxOf(bounds.outWidth, bounds.outHeight)
            while (maxSide / (s * 2) >= 640) s *= 2
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = s })
                ?: return@runCatching null
            val (top, mid, acc) = ArtworkLoader.extractPalette(bmp)
            val bgSmall = runCatching {
                val scaled = Bitmap.createScaledBitmap(bmp, 192, 192, true)
                if (scaled.config == Bitmap.Config.ARGB_8888) scaled
                else scaled.copy(Bitmap.Config.ARGB_8888, false).also { c -> if (scaled !== bmp) scaled.recycle(); c }
            }.getOrNull()
            PcArtBundle(bmp.asImageBitmap(), bmp, bgSmall, top, mid, acc)
        }
    }.getOrNull()

    fun sendPcCommand(cmd: String, value: Any? = null, text: String? = null) {
        val addr = _state.value.pcAddress.ifBlank { return }
        val now = System.currentTimeMillis()
        _state.update { st ->
            val pc = st.pcState
            val upd = when (cmd) {
                "toggle", "play", "pause" -> {
                    val el = if (pc.isPlaying && pc.syncedAtMs > 0L) (now - pc.syncedAtMs).coerceIn(0L, 4000L) else 0L
                    val curPos = if (pc.durMs > 0L) (pc.posMs + el).coerceIn(0L, pc.durMs) else (pc.posMs + el)
                    val nextPlaying = when (cmd) { "play" -> true; "pause" -> false; else -> !pc.isPlaying }
                    pc.copy(isPlaying = nextPlaying, posMs = curPos, syncedAtMs = now)
                }
                "seek" -> {
                    val target = (value as? Number)?.toLong()?.coerceAtLeast(0L) ?: pc.posMs
                    pc.copy(posMs = if (pc.durMs > 0L) target.coerceIn(0L, pc.durMs) else target, syncedAtMs = now)
                }
                "mix" -> pc.copy(autoMix = !pc.autoMix)
                "volume" -> {
                    lastVolumeCmdAtMs = now
                    val v = (value as? Number)?.toFloat()?.coerceIn(0f, 1f) ?: pc.volume
                    pc.copy(volume = v, muted = v <= 0.001f)
                }
                else -> pc
            }
            if (upd !== pc && (cmd == "play" || cmd == "pause" || cmd == "toggle" || cmd == "seek")) {
                liveClock.value = PcClockSnapshot(upd.trackId, upd.posMs, upd.durMs, upd.isPlaying, upd.isMixing, upd.hwLatencyMs, now)
            }
            if (upd === pc) st else st.copy(pcState = upd)
        }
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
            delay(120L)
            pollWake.trySend(Unit)
        }
    }

    fun isPcOffloadAvailable(): Boolean {
        val st = _state.value
        return st.pcConnected && st.pcState.aiOffload && st.pcAddress.isNotBlank()
    }

    suspend fun requestPcTranscribe(
        ctx: Context,
        track: Track,
        onStage: (String) -> Unit = {},
        onProgress: (Float) -> Unit
    ): Result<TrackLyrics> = requestPcLyricsAlign(
        ctx = ctx,
        track = track,
        baseLyrics = TrackLyrics(),
        useStems = true,
        stemModel = "hq",
        mode = "transcribe",
        onStage = onStage,
        onProgress = onProgress
    )

    suspend fun requestPcLyricsAlign(
        ctx: Context,
        track: Track,
        baseLyrics: TrackLyrics,
        useStems: Boolean,
        stemModel: String,
        mode: String = "align",
        onStage: (String) -> Unit = {},
        onProgress: (Float) -> Unit
    ): Result<TrackLyrics> = withContext(Dispatchers.IO) {
        val st = _state.value
        val addr = st.pcAddress.trim()
        if (!st.pcConnected || !st.pcState.aiOffload || addr.isBlank()) {
            return@withContext Result.failure(IllegalStateException("PC offload unavailable"))
        }
        val matchKey = "${track.artist.trim().lowercase(Locale.ROOT)}::${track.title.trim().lowercase(Locale.ROOT)}"
        val lyricsStr = if (mode == "transcribe") "" else baseLyrics.toJson().toString()
        val jsonMedia = "application/json; charset=utf-8".toMediaType()
        val binMedia = "application/octet-stream".toMediaType()

        fun buildAlignPayload(uploadId: String = ""): String = JSONObject()
            .put("mode", mode)
            .put("trackId", track.id)
            .put("fileName", track.fileName)
            .put("matchKey", matchKey)
            .put("title", track.title)
            .put("artist", track.artist)
            .put("durationMs", track.durationMs)
            .put("lyricsJson", lyricsStr)
            .put("useStems", useStems)
            .put("stemModel", stemModel)
            .put("preferHq", stemModel.equals("hq", true))
            .put("uploadId", uploadId)
            .put("phonePort", if (serverRunning.get()) PHONE_HTTP_PORT else 0)
            .put("phonePin", if (serverRunning.get() && st.requireLanPin) st.lanPin else "")
            .toString()

        fun postAlign(uploadId: String = ""): Pair<Int, JSONObject?> {
            val req = Request.Builder()
                .url("http://$addr/api/offload/align")
                .post(buildAlignPayload(uploadId).toRequestBody(jsonMedia))
                .build()
            return offloadClient.newCall(req).execute().use { r ->
                r.code to runCatching { JSONObject(r.body?.string().orEmpty()) }.getOrNull()
            }
        }

        var jobId = ""
        try {
            onStage("connecting")
            var (code, obj) = postAlign("")
            if (code == 409 || obj?.optBoolean("needUpload", false) == true) {
                onStage("uploading")
                onProgress(0.04f)
                val ext = track.fileName.substringAfterLast('.', "bin").filter { it.isLetterOrDigit() }.ifBlank { "bin" }
                val contentLen = runCatching {
                    ctx.contentResolver.openAssetFileDescriptor(track.uri, "r")?.use { it.length } ?: -1L
                }.getOrDefault(-1L)
                val streamBody = object : RequestBody() {
                    override fun contentType() = binMedia
                    override fun contentLength(): Long = contentLen
                    override fun writeTo(sink: BufferedSink) {
                        val ins = ctx.contentResolver.openInputStream(track.uri) ?: error("Cannot open audio stream")
                        ins.use { stream ->
                            val buf = ByteArray(65536)
                            var sent = 0L
                            while (true) {
                                val n = stream.read(buf)
                                if (n <= 0) break
                                sink.write(buf, 0, n)
                                sent += n
                                if (contentLen > 0L) onProgress((0.04f + 0.06f * (sent.toFloat() / contentLen)).coerceIn(0.04f, 0.10f))
                            }
                        }
                    }
                }
                val upReq = Request.Builder()
                    .url("http://$addr/api/offload/upload")
                    .header("X-Resona-Ext", ext)
                    .post(streamBody)
                    .build()
                val uploadId = offloadClient.newCall(upReq).execute().use { r ->
                    val b = runCatching { JSONObject(r.body?.string().orEmpty()) }.getOrNull()
                    if (!r.isSuccessful || b?.optBoolean("ok") != true) {
                        error(b?.optString("error")?.takeIf { it.isNotBlank() } ?: "Upload HTTP ${r.code}")
                    }
                    b.optString("uploadId", "")
                }
                if (uploadId.isBlank()) error("Empty uploadId")
                val pair = postAlign(uploadId)
                code = pair.first; obj = pair.second
            }

            if (code !in 200..299 || obj?.optBoolean("ok") != true) {
                error(obj?.optString("error")?.takeIf { it.isNotBlank() } ?: "PC offload HTTP $code")
            }
            jobId = obj.optString("jobId", "")
            if (jobId.isBlank()) error("Missing PC jobId")

            val deadline = System.currentTimeMillis() + (if (mode == "transcribe") 480_000L else 360_000L)
            var lastStage = ""
            while (System.currentTimeMillis() < deadline) {
                currentCoroutineContext().ensureActive()
                delay(240L)
                val sReq = Request.Builder().url("http://$addr/api/offload/status?job=$jobId").get().build()
                val sObj = offloadClient.newCall(sReq).execute().use { r ->
                    val raw = r.body?.string().orEmpty()
                    val jo = runCatching { JSONObject(raw) }.getOrNull()
                    if (!r.isSuccessful && jo == null) error("Status HTTP ${r.code}")
                    jo ?: error("Invalid status JSON")
                }
                val stateStr = sObj.optString("state", "running")
                val stageStr = sObj.optString("stage", "")
                if (stageStr.isNotBlank() && stageStr != lastStage) {
                    lastStage = stageStr
                    onStage(stageStr)
                }
                val prog = sObj.optDouble("progress", 0.0).toFloat().coerceIn(0f, 1f)
                onProgress((0.10f + prog * 0.88f).coerceIn(0.10f, 0.98f))
                when (stateStr) {
                    "done" -> {
                        val alignedRaw = sObj.optString("alignedJson", "")
                        val parsed = TrackLyrics.fromJson(alignedRaw)?.takeIf { it.hasLyrics && it.isRichSynced }
                            ?: error("Invalid aligned lyrics from PC")
                        return@withContext Result.success(parsed)
                    }
                    "error", "cancelled" -> {
                        error(sObj.optString("error", "PC offload failed"))
                    }
                }
            }
            error("PC offload timeout")
        } catch (e: CancellationException) {
            if (jobId.isNotBlank()) {
                scope.launch {
                    runCatching {
                        val cReq = Request.Builder()
                            .url("http://$addr/api/offload/cancel?job=$jobId")
                            .post(ByteArray(0).toRequestBody(null))
                            .build()
                        lanClient.newCall(cReq).execute().close()
                    }
                }
            }
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun sendHandoffToPc(onSuccess: (() -> Unit)? = null) {
        val addr = _state.value.pcAddress.ifBlank { return }
        val dj = DjEngine.state.value
        val cur = dj.current ?: return
        val wasPlaying = dj.isPlaying
        val pos = DjEngine.currentPositionMs()

        val matchKey = "${cur.artist.trim().lowercase(Locale.ROOT)}::${cur.title.trim().lowercase(Locale.ROOT)}"
        scope.launch {
            val ok = runCatching {
                val j = JSONObject()
                    .put("remoteId", cur.id.toString())
                    .put("fileName", cur.fileName)
                    .put("matchKey", matchKey)
                    .put("title", cur.title)
                    .put("artist", cur.artist)
                    .put("album", cur.album)
                    .put("durationMs", cur.durationMs)
                    .put("bpm", cur.bpm.toDouble())
                    .put("key", cur.key)
                    .put("energy", cur.energy.toDouble())
                    .put("lufs", cur.lufs.toDouble())
                    .put("cueInMs", cur.cueInMs)
                    .put("cueOutMs", cur.cueOutMs)
                    .put("waveform", cur.waveform)
                    .put("beatMs", cur.beatMs)
                    .put("introBass", cur.introBass.toDouble())
                    .put("outroBass", cur.outroBass.toDouble())
                    .put("peak", cur.peak.toDouble())
                    .put("positionMs", pos)
                    .put("isPlaying", wasPlaying)
                    .put("phonePort", if (serverRunning.get()) PHONE_HTTP_PORT else 0)
                    .put("phonePin", if (serverRunning.get() && _state.value.requireLanPin) _state.value.lanPin else "")
                val req = Request.Builder()
                    .url("http://$addr/api/handoff")
                    .post(j.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()
                lanClient.newCall(req).execute().use { r ->
                    if (!r.isSuccessful) false
                    else runCatching { JSONObject(r.body?.string().orEmpty()).optBoolean("ok", true) }.getOrDefault(true)
                }
            }.getOrDefault(false)
            withContext(Dispatchers.Main) {
                val en = AppStrings.current().isEn
                if (ok) {
                    if (wasPlaying && DjEngine.state.value.isPlaying) DjEngine.pause(smooth = false)
                    _state.update { it.copy(controlPcMode = true) }
                    pollWake.trySend(Unit)
                    appCtx?.let { DjService.send(it, DjService.ACT_CONNECT_KEEPALIVE) }
                    AppToast.show(if (en) "Playing on PC" else "Передано на ПК")
                    onSuccess?.invoke()
                } else {
                    AppToast.show(if (en) "Track not found on PC" else "Трек не найден на ПК", isError = true)
                }
            }
        }
    }

    fun pullHandoffFromPc() {
        val pc = _state.value.pcState
        val allTracks = DjEngine.state.value.allTracks
        val hasQuery = pc.fileName.isNotBlank() || pc.matchKey.isNotBlank()
        val foundLocal = hasQuery && (
            allTracks.any { pc.fileName.isNotBlank() && it.fileName.equals(pc.fileName, ignoreCase = true) } ||
            allTracks.any { pc.matchKey.isNotBlank() && "${it.artist.trim().lowercase(Locale.ROOT)}::${it.title.trim().lowercase(Locale.ROOT)}" == pc.matchKey }
        )
        if (hasQuery && !foundLocal) {
            val en = AppStrings.current().isEn
            AppToast.show(if (en) "Track not found on phone" else "Трек не найден на телефоне", isError = true)
            return
        }
        val wasPlaying = pc.isPlaying
        val elapsed = if (wasPlaying && pc.syncedAtMs > 0L) (System.currentTimeMillis() - pc.syncedAtMs).coerceIn(0L, 2500L) else 0L
        val pos = (pc.posMs + elapsed).coerceAtLeast(0L)
        sendPcCommand("pause")
        _state.update { it.copy(controlPcMode = false) }
        appCtx?.let { DjService.send(it, DjService.ACT_SYNC) }
        if (foundLocal) {
            DjEngine.receiveHandoff(pc.fileName, pc.matchKey, pos, wasPlaying)
        }
    }

    private fun startLibraryServer() {
        if (serverRunning.getAndSet(true)) return
        val ctx = appCtx ?: run { serverRunning.set(false); return }
        val myEpoch = serverEpoch.incrementAndGet()
        acquireWifiLocks(ctx)
        _state.update { it.copy(serverRunning = true, localIp = detectLanIp()) }
        DjService.send(ctx, DjService.ACT_CONNECT_KEEPALIVE)

        Thread({
            runCatching {
                val ss = ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(PHONE_HTTP_PORT))
                }
                if (serverEpoch.get() != myEpoch) {
                    runCatching { ss.close() }
                    return@runCatching
                }
                serverSocket = ss
                while (serverRunning.get() && serverEpoch.get() == myEpoch && !ss.isClosed) {
                    val sock = ss.accept()
                    pool.execute {
                        runCatching { handleHttpClient(ctx, sock) }.onFailure { runCatching { sock.close() } }
                    }
                }
            }.onFailure {
                if (serverEpoch.get() == myEpoch && serverRunning.compareAndSet(true, false)) {
                    runCatching { udpSocket?.close() }; udpSocket = null
                    releaseWifiLocks()
                    _state.update { st -> st.copy(serverRunning = false) }
                }
            }
        }, "resona-lan-accept").apply { isDaemon = true; start() }

        Thread({
            runCatching {
                val ds = DatagramSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    bind(InetSocketAddress(DISCOVERY_PORT))
                }
                if (serverEpoch.get() != myEpoch) {
                    runCatching { ds.close() }
                    return@runCatching
                }
                udpSocket = ds
                val buf = ByteArray(256)
                while (serverRunning.get() && serverEpoch.get() == myEpoch && !ds.isClosed) {
                    val pkt = DatagramPacket(buf, buf.size)
                    ds.receive(pkt)
                    val msg = String(pkt.data, 0, pkt.length, Charsets.UTF_8).trim()
                    if (msg == "AIDJ_DISCOVER") {
                        val name = Build.MODEL.ifBlank { "Android Phone" }
                        val cnt = DjEngine.state.value.allTracks.size
                        val reply = "AIDJ_PHONE|$name|$PHONE_HTTP_PORT|$cnt".toByteArray(Charsets.UTF_8)
                        runCatching { ds.send(DatagramPacket(reply, reply.size, pkt.address, DISCOVERY_PORT)) }
                        if (pkt.port != DISCOVERY_PORT) {
                            runCatching { ds.send(DatagramPacket(reply, reply.size, pkt.address, pkt.port)) }
                        }
                    } else if (msg == "RESONA_JAM_FIND" && JamManager.state.value.isHost) {
                        val name = Build.MODEL.ifBlank { "Resona Host" }
                        val jSt = JamManager.state.value
                        val pinReq = if (_state.value.requireLanPin) 1 else 0
                        val reply = "RESONA_JAM|$name|$PHONE_HTTP_PORT|${jSt.memberCount}|$pinReq".toByteArray(Charsets.UTF_8)
                        runCatching { ds.send(DatagramPacket(reply, reply.size, pkt.address, DISCOVERY_PORT)) }
                        if (pkt.port != DISCOVERY_PORT) {
                            runCatching { ds.send(DatagramPacket(reply, reply.size, pkt.address, pkt.port)) }
                        }
                    }
                }
            }
        }, "resona-lan-udp").apply { isDaemon = true; start() }
    }

    fun stopLibraryServer(fromServiceStop: Boolean = false) {
        if (!serverRunning.getAndSet(false)) return
        serverEpoch.incrementAndGet()
        runCatching { serverSocket?.close() }; serverSocket = null
        runCatching { udpSocket?.close() }; udpSocket = null
        releaseWifiLocks()
        _state.update { it.copy(serverRunning = false) }
        if (!fromServiceStop) {
            appCtx?.let { ctx -> DjService.send(ctx, DjService.ACT_SYNC) }
        }
    }

    private fun acquireWifiLocks(ctx: Context) {
        runCatching {
            val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
            if (multicastLock == null) {
                multicastLock = wm.createMulticastLock("aidj_mcast").apply { setReferenceCounted(false) }
            }
            if (multicastLock?.isHeld == false) multicastLock?.acquire()
            if (wifiLock == null) {
                val mode = if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                else @Suppress("DEPRECATION") WifiManager.WIFI_MODE_FULL_HIGH_PERF
                wifiLock = wm.createWifiLock(mode, "aidj_http_srv").apply { setReferenceCounted(false) }
            }
            if (wifiLock?.isHeld == false) wifiLock?.acquire()
        }
    }

    private fun releaseWifiLocks() {
        runCatching { if (multicastLock?.isHeld == true) multicastLock?.release() }
        runCatching { if (wifiLock?.isHeld == true) wifiLock?.release() }
    }

    private fun acquireTempMulticast(ctx: Context): WifiManager.MulticastLock? = runCatching {
        val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return null
        wm.createMulticastLock("aidj_scan_mcast").apply { setReferenceCounted(false); acquire() }
    }.getOrNull()

    private fun readHttpHeaders(ins: BufferedInputStream): String? {
        val buf = ByteArrayOutputStream(512)
        var p3 = -1; var p2 = -1; var p1 = -1
        while (buf.size() < 16384) {
            val b = ins.read()
            if (b == -1) break
            buf.write(b)
            if (p3 == '\r'.code && p2 == '\n'.code && p1 == '\r'.code && b == '\n'.code) {
                return buf.toString("ISO-8859-1")
            }
            if (p1 == '\n'.code && b == '\n'.code) {
                return buf.toString("ISO-8859-1")
            }
            p3 = p2; p2 = p1; p1 = b
        }
        return if (buf.size() > 0) buf.toString("ISO-8859-1") else null
    }

    private fun readExactBytes(ins: BufferedInputStream, len: Int): ByteArray {
        if (len <= 0) return ByteArray(0)
        val data = ByteArray(len)
        var off = 0
        while (off < len) {
            val n = ins.read(data, off, len - off)
            if (n <= 0) break
            off += n
        }
        return if (off == len) data else data.copyOf(off)
    }

    private fun handleHttpClient(ctx: Context, sock: Socket) {
        sock.use { s ->
            s.soTimeout = 15_000
            val ins = BufferedInputStream(s.getInputStream(), 8192)
            val out = s.getOutputStream()
            val headerBlock = readHttpHeaders(ins) ?: return
            val lines = headerBlock.split("\r\n", "\n")
            val reqLine = lines.firstOrNull()?.trim() ?: return
            val parts = reqLine.split(' ')
            if (parts.size < 2) return
            val method = parts[0]
            val rawTarget = parts[1]
            val path = rawTarget.substringBefore('?')
            val queryStr = rawTarget.substringAfter('?', "")

            var contentLength = 0; var rangeHeader: String? = null; var providedPin = ""
            for (i in 1 until lines.size) {
                val h = lines[i]; if (h.isEmpty()) break
                when {
                    h.startsWith("Content-Length:", ignoreCase = true) ->
                        contentLength = h.substringAfter(':').trim().toIntOrNull() ?: 0
                    h.startsWith("Range:", ignoreCase = true) ->
                        rangeHeader = h.substringAfter(':').trim()
                    h.startsWith("X-Resona-Pin:", ignoreCase = true) || h.startsWith("X-AIDJ-Pin:", ignoreCase = true) ->
                        providedPin = h.substringAfter(':').trim()
                    h.startsWith("Authorization:", ignoreCase = true) -> {
                        val v = h.substringAfter(':').trim()
                        if (v.startsWith("Bearer ", ignoreCase = true) && providedPin.isEmpty()) {
                            providedPin = v.substring(7).trim()
                        }
                    }
                }
            }
            if (providedPin.isEmpty() && queryStr.isNotEmpty()) {
                queryStr.split('&').forEach { kv ->
                    if (kv.startsWith("pin=", ignoreCase = true)) providedPin = kv.substringAfter('=').trim()
                }
            }

            val stSnap = _state.value
            val remoteIp = s.inetAddress?.hostAddress ?: "unknown"
            val isUsbLoopback = s.inetAddress?.isLoopbackAddress == true
            val pinRequired = stSnap.requireLanPin && stSnap.lanPin.isNotBlank()
            val nowMs = System.currentTimeMillis()
            if (path != "/ping" && pinRequired && !isUsbLoopback) {
                val blockedUntil = pinFailures[remoteIp]?.second ?: 0L
                if (nowMs < blockedUntil) {
                    val waitSec = ((blockedUntil - nowMs + 999L) / 1000L).coerceAtLeast(1L)
                    writeJson(out, 429, """{"ok":false,"error":"Too many failed PIN attempts","retryAfterSec":$waitSec}""")
                    return
                }
            }
            val pinMatches = !pinRequired || java.security.MessageDigest.isEqual(
                providedPin.toByteArray(Charsets.UTF_8),
                stSnap.lanPin.toByteArray(Charsets.UTF_8)
            )
            val isJamScopedPath = path.startsWith("/track/") || path.startsWith("/art/") ||
                path.startsWith("/lyrics/") || (path.startsWith("/jam/") && path != "/jam/join")
            val isAuthorized = isUsbLoopback || pinMatches || (isJamScopedPath && JamManager.isValidSessionToken(providedPin))
            if (path != "/ping" && !isAuthorized) {
                val prev = pinFailures[remoteIp]
                val fails = (if (prev != null && nowMs >= prev.second) prev.first else 0) + 1
                val lockUntil = if (fails >= 5) nowMs + 60_000L else 0L
                pinFailures[remoteIp] = (if (fails >= 5) 0 else fails) to lockUntil
                runCatching { Thread.sleep(300L) }
                writeJson(out, 401, """{"ok":false,"error":"PIN required (X-Resona-Pin)"}""")
                return
            }
            if (path != "/ping" && pinRequired) pinFailures.remove(remoteIp)

            val allTracks = DjEngine.state.value.allTracks
            when {
                method == "GET" && path == "/ping" -> {
                    val j = JSONObject()
                        .put("name", Build.MODEL.ifBlank { "Android Phone" })
                        .put("tracks", if (isAuthorized) allTracks.size else 0)
                        .put("port", PHONE_HTTP_PORT)
                        .put("usb", s.inetAddress?.isLoopbackAddress == true)
                        .put("authRequired", stSnap.requireLanPin)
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
                                .put("folderPath", t.folderPath)
                                .put("dateAddedSec", t.dateAddedSec)
                        )
                    }
                    writeJson(out, 200, arr.toString())
                }
                method == "GET" && path.startsWith("/track/") -> {
                    val id = path.removePrefix("/track/").toLongOrNull()
                    val tr = allTracks.firstOrNull { it.id == id } ?: run { writeStatus(out, 404); return }
                    val len = runCatching { ctx.contentResolver.openAssetFileDescriptor(tr.uri, "r")?.use { it.length } ?: -1L }.getOrDefault(-1L)
                    val rSpec = rangeHeader?.takeIf { len > 0L && it.startsWith("bytes=", true) }?.substringAfter('=')?.substringBefore(',')?.trim()
                    if (rSpec != null && '-' in rSpec) {
                        val sP = rSpec.substringBefore('-').trim(); val eP = rSpec.substringAfter('-').trim()
                        val st = if (sP.isEmpty()) (len - (eP.toLongOrNull() ?: 0L)).coerceAtLeast(0L) else (sP.toLongOrNull() ?: 0L)
                        val en = if (sP.isEmpty() || eP.isEmpty()) len - 1L else (eP.toLongOrNull() ?: (len - 1L)).coerceAtMost(len - 1L)
                        if (st in 0L..en && en < len) {
                            val pLen = en - st + 1L
                            ctx.contentResolver.openInputStream(tr.uri)?.use { stream ->
                                var skip = st; val sb = ByteArray(16384)
                                while (skip > 0L) { val sk = stream.skip(skip); if (sk > 0L) skip -= sk else { val n = stream.read(sb, 0, minOf(skip, sb.size.toLong()).toInt()); if (n <= 0) break; skip -= n } }
                                out.write("HTTP/1.1 206 Partial Content\r\nContent-Type: application/octet-stream\r\nAccept-Ranges: bytes\r\nContent-Range: bytes $st-$en/$len\r\nContent-Length: $pLen\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
                                val buf = ByteArray(65536); var left = pLen
                                while (left > 0L) { val n = stream.read(buf, 0, minOf(left, buf.size.toLong()).toInt()); if (n <= 0) break; out.write(buf, 0, n); left -= n }
                                out.flush()
                            } ?: writeStatus(out, 404)
                            return
                        } else {
                            out.write("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */$len\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII)); out.flush(); return
                        }
                    }
                    ctx.contentResolver.openInputStream(tr.uri)?.use { stream ->
                        val hdr = buildString {
                            append("HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nAccept-Ranges: bytes\r\nConnection: close\r\n")
                            if (len > 0L) append("Content-Length: $len\r\n")
                            append("\r\n")
                        }
                        out.write(hdr.toByteArray(Charsets.US_ASCII)); stream.copyTo(out, 65536); out.flush()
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
                path.startsWith("/jam/") -> {
                    val bodyBytes = if (method == "POST") readExactBytes(ins, contentLength.coerceIn(0, 8 * 1024 * 1024)) else ByteArray(0)
                    val (code, respJson) = JamManager.handleHttp(ctx, method, path, queryStr, remoteIp, bodyBytes)
                    writeJson(out, code, respJson)
                }
                method == "POST" && path == "/handoff" -> {
                    val bodyBytes = readExactBytes(ins, contentLength.coerceIn(0, 65536))
                    val o = runCatching { JSONObject(String(bodyBytes, Charsets.UTF_8)) }.getOrNull()
                    if (o == null) { writeJson(out, 400, """{"ok":false}"""); return }
                    val fn = o.optString("fileName", "")
                    val mk = o.optString("matchKey", "")
                    val match = allTracks.firstOrNull { fn.isNotBlank() && it.fileName.equals(fn, ignoreCase = true) }
                        ?: allTracks.firstOrNull { mk.isNotBlank() && "${it.artist.trim().lowercase(Locale.ROOT)}::${it.title.trim().lowercase(Locale.ROOT)}" == mk }
                    if (match == null) { writeJson(out, 404, """{"ok":false,"error":"Track not found"}"""); return }
                    _state.update { it.copy(controlPcMode = false) }
                    appCtx?.let { DjService.send(it, DjService.ACT_SYNC) }
                    DjEngine.receiveHandoff(fn, mk, o.optLong("positionMs", 0L), o.optBoolean("isPlaying", true))
                    writeJson(out, 200, """{"ok":true}""")
                }
                else -> writeStatus(out, 404)
            }
        }
    }

    private fun writeJson(out: OutputStream, code: Int, body: String) {
        val statusText = when (code) { 200 -> "OK"; 400 -> "Bad Request"; 401 -> "Unauthorized"; 403 -> "Forbidden"; 404 -> "Not Found"; 429 -> "Too Many Requests"; else -> "Error" }
        val bytes = body.toByteArray(Charsets.UTF_8)
        val hdr = "HTTP/1.1 $code $statusText\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
        out.write(hdr.toByteArray(Charsets.US_ASCII))
        out.write(bytes); out.flush()
    }

    private fun writeStatus(out: OutputStream, code: Int) {
        val statusText = when (code) { 400 -> "Bad Request"; 401 -> "Unauthorized"; 403 -> "Forbidden"; 404 -> "Not Found"; 416 -> "Range Not Satisfiable"; else -> "Error" }
        out.write("HTTP/1.1 $code $statusText\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
        out.flush()
    }

    private fun isLanInterface(ni: NetworkInterface): Boolean {
        if (!ni.isUp || ni.isLoopback || ni.isVirtual) return false
        val n = ni.name.lowercase(Locale.ROOT)
        val bad = listOf("tun", "tap", "wg", "ppp", "rmnet", "ccmni", "pdp", "dummy", "v4-", "clat", "utun", "tailscale", "zt")
        return bad.none { n.startsWith(it) }
    }

    private fun collectLanBroadcasts(): Set<InetAddress> {
        val targets = LinkedHashSet<InetAddress>()
        runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces()?.toList() ?: emptyList()
            for (ni in ifaces) {
                if (!isLanInterface(ni)) continue
                for (ia in ni.interfaceAddresses) {
                    if (ia.address is Inet4Address) ia.broadcast?.let { targets.add(it) }
                }
            }
        }
        runCatching { targets.add(InetAddress.getByName("255.255.255.255")) }
        return targets
    }

    private fun registerUsbReceiver(c: Context) {
        if (usbReceiverRegistered) return
        usbReceiverRegistered = true
        val filter = IntentFilter().apply {
            addAction("android.hardware.usb.action.USB_STATE")
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
        }
        val rec = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                val act = intent?.action ?: return
                when (act) {
                    "android.hardware.usb.action.USB_STATE" -> {
                        val conn = intent.getBooleanExtra("connected", false)
                        onUsbStateChanged(conn || detectUsbIp().isNotEmpty())
                    }
                    Intent.ACTION_POWER_DISCONNECTED -> {
                        onUsbStateChanged(detectUsbIp().isNotEmpty())
                    }
                    else -> {
                        scope.launch {
                            delay(250L)
                            onUsbStateChanged(isUsbConnectedNow(c))
                        }
                    }
                }
            }
        }
        runCatching { ContextCompat.registerReceiver(c, rec, filter, ContextCompat.RECEIVER_EXPORTED) }
    }

    private fun isUsbConnectedNow(ctx: Context): Boolean {
        val usbSt = runCatching { ctx.registerReceiver(null, IntentFilter("android.hardware.usb.action.USB_STATE")) }.getOrNull()
        if (usbSt?.getBooleanExtra("connected", false) == true) return true
        val bat = runCatching { ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) }.getOrNull()
        val plugged = bat?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        if ((plugged and BatteryManager.BATTERY_PLUGGED_USB) != 0) return true
        return detectUsbIp().isNotEmpty()
    }

    private fun refreshUsbPluggedState() {
        val c = appCtx ?: return
        onUsbStateChanged(isUsbConnectedNow(c))
    }

    private fun onUsbStateChanged(plugged: Boolean) {
        val prev = usbCablePlugged
        usbCablePlugged = plugged
        if (plugged && !prev) usbAutoSuppressed = false
        _state.update { it.copy(usbCablePlugged = plugged, usbIp = detectUsbIp()) }
        if (plugged) {
            usbServerNeeded.set(true)
            if (!serverRunning.get()) startLibraryServer()
            ensureUsbWatcher()
        } else {
            usbAutoSuppressed = false
            usbWatcherJob?.cancel(); usbWatcherJob = null
            usbServerNeeded.set(false)
            if (!_state.value.serverEnabled && !jamServerNeeded.get()) stopLibraryServer()
            if (_state.value.isUsbConnection) {
                stopStreamLoop()
                pollJob?.cancel(); pollJob = null
                val fallbackWifi = savedWifiPcAddr
                _state.update {
                    it.copy(pcAddress = fallbackWifi, pcConnected = false, isUsbConnection = false, controlPcMode = false, lastError = null)
                }
                appCtx?.let { DjService.send(it, DjService.ACT_SYNC) }
                if (fallbackWifi.isNotBlank()) startPollingPc(fallbackWifi, silent = true)
            }
        }
    }

    private fun ensureUsbWatcher() {
        if (usbWatcherJob?.isActive == true) return
        usbWatcherJob = scope.launch {
            while (isActive && usbCablePlugged) {
                val st = _state.value
                if (!usbAutoSuppressed && (!st.pcConnected || (!st.isUsbConnection && !st.controlPcMode))) {
                    val adbPc = probePcDirect("127.0.0.1", PC_DEFAULT_PORT, isUsb = true)
                    val target = adbPc ?: run {
                        val usbBcasts = collectUsbBroadcasts()
                        if (usbBcasts.isNotEmpty()) discoverPcsOnTargets(usbBcasts, markUsb = true).firstOrNull() else null
                    }
                    if (target != null && usbCablePlugged && !usbAutoSuppressed) {
                        val cur = _state.value
                        val alreadySame = cur.isUsbConnection && cur.pcAddress == target.address && pollJob?.isActive == true
                        if (!alreadySame) {
                            connectPcInternal(target.address, persist = false, silent = true)
                            if (appForeground) {
                                withContext(Dispatchers.Main) {
                                    val en = AppStrings.current().isEn
                                    AppToast.show(if (en) "PC connected via USB" else "ПК подключён по USB")
                                }
                            }
                            delay(3_000L)
                            continue
                        }
                    }
                }
                delay(if (appForeground) 2_000L else 5_000L)
            }
        }
    }

    private fun isUsbInterface(ni: NetworkInterface): Boolean {
        if (!ni.isUp || ni.isLoopback || ni.isVirtual) return false
        val n = ni.name.lowercase(Locale.ROOT)
        return n.startsWith("rndis") || n.startsWith("usb") || n.startsWith("ncm")
    }

    private fun detectUsbIp(): String = runCatching {
        (NetworkInterface.getNetworkInterfaces()?.toList() ?: emptyList())
            .filter { isUsbInterface(it) }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .mapNotNull { it.hostAddress }
            .firstOrNull { it.isNotBlank() && !it.startsWith("127.") }
            .orEmpty()
    }.getOrDefault("")

    private fun isUsbAddr(addr: String): Boolean {
        val h = addr.substringBefore(':').trim()
        if (h == "127.0.0.1" || h.equals("localhost", ignoreCase = true)) return true
        val u = detectUsbIp()
        return u.isNotEmpty() && h.substringBeforeLast('.', "") == u.substringBeforeLast('.', "")
    }

    private fun collectUsbBroadcasts(): Set<InetAddress> {
        val targets = LinkedHashSet<InetAddress>()
        runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces()?.toList() ?: emptyList()
            for (ni in ifaces) {
                if (!isUsbInterface(ni)) continue
                for (ia in ni.interfaceAddresses) {
                    if (ia.address is Inet4Address) ia.broadcast?.let { targets.add(it) }
                }
            }
        }
        return targets
    }

    private fun probePcDirect(host: String, port: Int, isUsb: Boolean): DiscoveredPc? = runCatching {
        val cli = lanClient.newBuilder()
            .connectTimeout(900, TimeUnit.MILLISECONDS)
            .readTimeout(1200, TimeUnit.MILLISECONDS)
            .build()
        val req = Request.Builder().url("http://$host:$port/api/state").get().build()
        cli.newCall(req).execute().use { r ->
            if (!r.isSuccessful) return@runCatching null
            val o = JSONObject(r.body?.string().orEmpty())
            val name = o.optString("deviceName", "").ifBlank { if (isUsb) "Resona PC (USB)" else "AI DJ PC" }
            DiscoveredPc(name, host, port, isUsb = isUsb)
        }
    }.getOrNull()

    private fun discoverPcsOnTargets(targets: Set<InetAddress>, markUsb: Boolean): List<DiscoveredPc> {
        if (targets.isEmpty()) return emptyList()
        val found = LinkedHashMap<String, DiscoveredPc>()
        runCatching {
            DatagramSocket().use { ds ->
                ds.broadcast = true
                ds.soTimeout = 700
                val msg = "AIDJ_FIND_PC".toByteArray(Charsets.UTF_8)
                val buf = ByteArray(512)
                repeat(3) {
                    for (addr in targets) {
                        runCatching { ds.send(DatagramPacket(msg, msg.size, addr, DISCOVERY_PORT)) }
                    }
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
                                val pc = DiscoveredPc(name, host, port, isUsb = markUsb)
                                found[pc.address] = pc
                            }
                        } catch (_: SocketTimeoutException) { break }
                    }
                }
            }
        }
        return found.values.toList()
    }

    private fun detectLanIp(): String = runCatching {
        val ifaces = (NetworkInterface.getNetworkInterfaces()?.toList() ?: emptyList())
            .filter { isLanInterface(it) }
            .sortedBy { ni ->
                val n = ni.name.lowercase(Locale.ROOT)
                when { n.startsWith("wlan") || n.startsWith("wifi") -> 0; n.startsWith("eth") -> 1; else -> 2 }
            }
        val addrs = ifaces.flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .mapNotNull { it.hostAddress }
            .filter { it.isNotBlank() && !it.startsWith("127.") }
        addrs.firstOrNull { it.startsWith("192.168.") }
            ?: addrs.firstOrNull { it.startsWith("10.") }
            ?: addrs.firstOrNull { it.startsWith("172.") }
            ?: addrs.firstOrNull()
            ?: "127.0.0.1"
    }.getOrDefault("127.0.0.1")
}
