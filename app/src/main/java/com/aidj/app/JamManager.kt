package com.aidj.app

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.os.SystemClock
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

object JamManager {
    private val _state = MutableStateFlow(JamUiState())
    val state = _state.asStateFlow()

    private val errHandler = CoroutineExceptionHandler { _, e -> android.util.Log.e("ResonaJam", "Jam bg error", e) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + errHandler)
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private class JamHttpException(val code: Int, message: String) : IllegalStateException(message)

    private val revGen = AtomicLong(1L)
    private val transIdGen = AtomicLong(1L)
    private val sessionGen = AtomicLong(0L)
    private val snapshotMutex = Mutex()
    @Volatile private var hostSessionId: String = ""
    @Volatile private var joinedHostSessionId: String = ""
    @Volatile private var localJamToken: String = ""
    private var joinJob: Job? = null

    fun isValidSessionToken(token: String): Boolean {
        val cur = localJamToken
        if (cur.isEmpty() || token.isEmpty() || !_state.value.isActive) return false
        return java.security.MessageDigest.isEqual(
            token.toByteArray(Charsets.UTF_8),
            cur.toByteArray(Charsets.UTF_8)
        )
    }

    private var appCtx: Context? = null
    @Volatile private var selfId: String = ""
    @Volatile private var selfName: String = Build.MODEL.ifBlank { "Resona" }

    // Host state
    private val peersMap = ConcurrentHashMap<String, JamPeer>()
    private val peerCatalogs = ConcurrentHashMap<String, List<JamTrackDto>>()
    private val trackDtoRegistry = ConcurrentHashMap<Long, JamTrackDto>()
    @Volatile private var activeTransition: JamActiveTransition? = null
    private var hostMaintenanceJob: Job? = null
    private var pushDebounceJob: Job? = null

    // Guest state
    private var guestSyncJob: Job? = null
    private val guestSyncWake = Channel<Unit>(Channel.CONFLATED)
    private val ntpSamples = ArrayDeque<Pair<Long, Long>>() // (rttMs, clockOffsetMs)
    private val trackUidById = ConcurrentHashMap<Long, String>()
    private val failedDownloads = ConcurrentHashMap<Long, Long>()
    @Volatile private var clockOffsetMs: Long = 0L
    @Volatile private var lastExecutedTransitionId: Long = -1L
    @Volatile private var lastHostQueueSig: String = ""
    @Volatile private var lastAppliedRevision: Long = -1L
    @Volatile private var latestSnapshotJson: JSONObject? = null
    @Volatile private var desiredDownloadTrackId: Long = 0L
    @Volatile private var activeDownloadTrackId: Long = 0L

    fun init(ctx: Context) {
        val app = ctx.applicationContext
        if (appCtx != null) return
        appCtx = app
        val p = app.getSharedPreferences("ai_dj_jam", Context.MODE_PRIVATE)
        selfId = p.getString("self_id", null)?.takeIf { it.length >= 8 }
            ?: UUID.randomUUID().toString().take(12).also { p.edit().putString("self_id", it).apply() }
        selfName = Build.MODEL.ifBlank { "Resona" }
        val savedOff = p.getInt("sync_offset_ms", 0).coerceIn(-300, 300)
        _state.update { it.copy(syncOffsetMs = savedOff) }
    }

    fun isHostActive(): Boolean = _state.value.isHost
    fun isGuestActive(): Boolean = _state.value.isGuest
    fun isHostSharedPoolActive(): Boolean = _state.value.let { it.isHost && it.sharedPool }
    fun isAiDjSuppressed(): Boolean {
        val st = _state.value
        return st.isGuest || (st.isHost && !st.allowAiDj)
    }

    fun uidForTrackId(trackId: Long): String? = trackUidById[trackId]
    fun estimatedHostNowMs(): Long = SystemClock.elapsedRealtime() + clockOffsetMs

    fun reportGuestDrift(driftMs: Int) {
        if (_state.value.isGuest && kotlin.math.abs(_state.value.lastDriftMs - driftMs) >= 3) {
            _state.update { it.copy(lastDriftMs = driftMs) }
        }
    }

    fun setSyncOffsetMs(ms: Int) {
        val clamped = ms.coerceIn(-300, 300)
        appCtx?.getSharedPreferences("ai_dj_jam", Context.MODE_PRIVATE)?.edit()?.putInt("sync_offset_ms", clamped)?.apply()
        _state.update { it.copy(syncOffsetMs = clamped) }
    }

    fun setAllowAiDj(enabled: Boolean) {
        if (!_state.value.isHost) return
        _state.update { it.copy(allowAiDj = enabled) }
        revGen.incrementAndGet()
        broadcastEventToPeers("state")
    }

    fun setSharedPool(enabled: Boolean) {
        if (!_state.value.isHost) return
        _state.update { it.copy(sharedPool = enabled) }
        rebuildHostExtraTracks()
        revGen.incrementAndGet()
        broadcastEventToPeers("state")
    }

    fun setPeerRank(peerId: String, rank: JamMemberRank) {
        if (!_state.value.isHost) return
        val cur = peersMap[peerId] ?: return
        val safeRank = if (rank == JamMemberRank.HOST) JamMemberRank.CO_DJ else rank
        peersMap[peerId] = cur.copy(rank = safeRank)
        syncPeersUi()
        revGen.incrementAndGet()
        broadcastEventToPeers("state")
        val en = AppStrings.current().isEn
        val roleLbl = if (safeRank == JamMemberRank.CO_DJ) (if (en) "DJ" else "Диджей") else (if (en) "Listener" else "Слушатель")
        AppToast.show("${cur.name}: $roleLbl")
    }

    fun kickPeer(peerId: String) {
        if (!_state.value.isHost) return
        val removed = peersMap.remove(peerId) ?: return
        peerCatalogs.remove(peerId)
        syncPeersUi()
        rebuildHostExtraTracks()
        revGen.incrementAndGet()
        scope.launch {
            runCatching {
                val payload = JSONObject().put("type", "closed").toString()
                postToPeer(removed.host, removed.port, removed.pin, "/jam/event", payload)
            }
            broadcastEventToPeers("state")
        }
        val en = AppStrings.current().isEn
        AppToast.show(if (en) "Removed ${removed.name}" else "Удалён: ${removed.name}")
    }

    fun handleDeepLink(uri: Uri?) {
        if (uri == null) return
        val parsed = JamQrCodec.decode(uri.toString()) ?: return
        joinSession(parsed.first, parsed.second)
    }

    fun saveRemoteTrackToDevice(ctx: Context, track: Track) {
        if (!track.isRemoteJam) return
        val app = ctx.applicationContext
        val en = AppStrings.current().isEn
        AppToast.show(if (en) "Saving ${track.title}..." else "Сохраняю ${track.title}...")
        scope.launch {
            try {
                val res = JamAudioCache.ensureDownloaded(app, track)
                val srcFile = res.getOrNull() ?: error(res.exceptionOrNull()?.message ?: "Download failed")
                val rawExt = track.fileName.substringAfterLast('.', "").lowercase().filter { it.isLetterOrDigit() }
                    .takeIf { it.length in 2..5 } ?: srcFile.extension.ifBlank { "mp3" }
                val baseName = "${track.artist} - ${track.title}"
                    .replace(Regex("""[\\/:*?"<>|]"""), "_")
                    .trim()
                    .take(100)
                    .ifBlank { "Resona_Jam_${System.currentTimeMillis()}" }
                val finalName = "$baseName.$rawExt"
                val mime = when (rawExt) {
                    "flac" -> "audio/flac"
                    "m4a", "mp4" -> "audio/mp4"
                    "ogg", "opus" -> "audio/ogg"
                    "wav" -> "audio/wav"
                    else -> "audio/mpeg"
                }

                if (Build.VERSION.SDK_INT >= 29) {
                    val relPath = "${Environment.DIRECTORY_MUSIC}/Resona Jam/"
                    val alreadyExists = runCatching {
                        app.contentResolver.query(
                            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                            arrayOf(MediaStore.Audio.Media._ID),
                            "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND (${MediaStore.MediaColumns.RELATIVE_PATH} = ? OR ${MediaStore.MediaColumns.RELATIVE_PATH} = ?)",
                            arrayOf(finalName, relPath, relPath.trimEnd('/')),
                            null
                        )?.use { it.moveToFirst() } ?: false
                    }.getOrDefault(false)
                    if (alreadyExists) {
                        AppToast.show(if (en) "Already saved in Music/Resona Jam" else "Уже сохранено в Music/Resona Jam")
                        return@launch
                    }
                    val cv = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, finalName)
                        put(MediaStore.MediaColumns.MIME_TYPE, mime)
                        put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_MUSIC}/Resona Jam")
                        put(MediaStore.Audio.Media.IS_MUSIC, 1)
                        put(MediaStore.MediaColumns.IS_PENDING, 1)
                    }
                    val uri = app.contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, cv)
                        ?: error("MediaStore insert failed")
                    try {
                        app.contentResolver.openOutputStream(uri)?.use { out ->
                            srcFile.inputStream().use { inp -> inp.copyTo(out) }
                        } ?: error("Output stream unavailable")
                        cv.clear()
                        cv.put(MediaStore.MediaColumns.IS_PENDING, 0)
                        app.contentResolver.update(uri, cv, null, null)
                    } catch (e: Exception) {
                        runCatching { app.contentResolver.delete(uri, null, null) }
                        throw e
                    }
                } else {
                    @Suppress("DEPRECATION")
                    val dir = java.io.File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "Resona Jam").apply { mkdirs() }
                    val dst = java.io.File(dir, finalName)
                    if (dst.exists() && dst.length() > 256L) {
                        AppToast.show(if (en) "Already saved in Music/Resona Jam" else "Уже сохранено в Music/Resona Jam")
                        return@launch
                    }
                    srcFile.copyTo(dst, overwrite = true)
                    MediaScannerConnection.scanFile(app, arrayOf(dst.absolutePath), arrayOf(mime), null)
                }
                AppToast.show(if (en) "Saved to Music/Resona Jam" else "Сохранено в Music/Resona Jam")
            } catch (e: Exception) {
                AppToast.show(e.message?.take(100) ?: if (en) "Failed to save track" else "Не удалось сохранить трек", isError = true)
            }
        }
    }

    fun refreshHostIp(): String {
        val ip = PhoneConnectManager.refreshLocalIpPublic()
        if (_state.value.isHost && ip.isNotBlank() && !ip.startsWith("127.")) {
            val nextAddr = "$ip:${PhoneConnectManager.PHONE_HTTP_PORT}"
            if (_state.value.hostAddress != nextAddr) {
                _state.update { it.copy(hostAddress = nextAddr) }
            }
        }
        return ip
    }

    fun startHostSession() {
        val ctx = appCtx ?: return
        joinJob?.cancel(); joinJob = null
        if (_state.value.isGuest) stopSession(silent = true)
        sessionGen.incrementAndGet()
        hostSessionId = UUID.randomUUID().toString().take(12)
        joinedHostSessionId = ""
        localJamToken = UUID.randomUUID().toString().replace("-", "").take(16)
        if (PhoneConnectManager.state.value.controlPcMode) PhoneConnectManager.setControlPcMode(false)
        val ip = PhoneConnectManager.ensureServerForJam()
        peersMap.clear()
        peerCatalogs.clear()
        trackDtoRegistry.clear()
        activeTransition = null
        revGen.incrementAndGet()
        val conn = PhoneConnectManager.state.value
        _state.update {
            it.copy(
                role = JamRole.HOST,
                hostName = selfName,
                hostAddress = "$ip:${PhoneConnectManager.PHONE_HTTP_PORT}",
                hostPin = if (conn.requireLanPin) conn.lanPin else "",
                peers = emptyList(),
                allowAiDj = false,
                sharedPool = true,
                isBufferingTrack = false,
                globalQueueIndex = 0,
                queueTotal = 0,
                lastError = null
            )
        }
        DjService.send(ctx, DjService.ACT_CONNECT_KEEPALIVE)
        startHostMaintenance()
        val en = AppStrings.current().isEn
        AppToast.show(if (en) "Jam session started" else "Сессия Jam создана")
    }

    fun stopSession(silent: Boolean = false, fromRelease: Boolean = false) {
        val cur = _state.value
        joinJob?.cancel(); joinJob = null
        if (!cur.isActive && !cur.isConnecting) return
        sessionGen.incrementAndGet()
        hostSessionId = ""
        joinedHostSessionId = ""
        localJamToken = ""
        hostMaintenanceJob?.cancel(); hostMaintenanceJob = null
        pushDebounceJob?.cancel(); pushDebounceJob = null
        guestSyncJob?.cancel(); guestSyncJob = null

        if (cur.isHost) {
            val snapshotPeers = peersMap.values.toList()
            scope.launch {
                val payload = JSONObject().put("type", "closed").toString()
                for (p in snapshotPeers) {
                    runCatching { postToPeer(p.host, p.port, p.pin, "/jam/event", payload) }
                }
            }
            peersMap.clear()
            peerCatalogs.clear()
            trackDtoRegistry.clear()
            activeTransition = null
        } else if (cur.isGuest) {
            val hAddr = cur.hostAddress
            val hPin = cur.hostPin
            scope.launch {
                runCatching {
                    val body = JSONObject().put("id", selfId).toString()
                    postToUrl("http://$hAddr/jam/leave", hPin, body)
                }
            }
        }

        synchronized(ntpSamples) { ntpSamples.clear() }
        trackDtoRegistry.clear()
        trackUidById.clear()
        failedDownloads.clear()
        clockOffsetMs = 0L
        lastExecutedTransitionId = -1L
        lastHostQueueSig = ""
        lastAppliedRevision = -1L
        latestSnapshotJson = null
        desiredDownloadTrackId = 0L
        activeDownloadTrackId = 0L

        _state.update {
            it.copy(
                role = JamRole.NONE,
                hostName = "",
                hostAddress = "",
                hostPin = "",
                peers = emptyList(),
                isConnecting = false,
                isBufferingTrack = false,
                globalQueueIndex = 0,
                queueTotal = 0,
                rttMs = 0,
                lastDriftMs = 0,
                lastError = null
            )
        }
        if (!fromRelease) DjEngine.onJamEnded()
        appCtx?.let { JamAudioCache.trimCache(it) }
        PhoneConnectManager.releaseServerForJam()
        if (!silent) {
            val en = AppStrings.current().isEn
            AppToast.show(if (en) "Left Jam session" else "Выход из Jam")
        }
    }

    fun scanForJams() {
        if (_state.value.isScanning) return
        _state.update { it.copy(isScanning = true, discoveredJams = emptyList(), lastError = null) }
        scope.launch {
            val ctx = appCtx
            val tempLock = ctx?.let { PhoneConnectManager.acquireTempMulticastPublic(it) }
            try {
                val targets = PhoneConnectManager.collectLanBroadcastsPublic()
                val myIp = PhoneConnectManager.detectLanIpPublic()
                DatagramSocket().use { ds ->
                    ds.broadcast = true
                    ds.soTimeout = 700
                    val msg = "RESONA_JAM_FIND".toByteArray(Charsets.UTF_8)
                    val found = LinkedHashMap<String, DiscoveredJam>()
                    val buf = ByteArray(512)
                    repeat(3) {
                        for (addr in targets) {
                            runCatching { ds.send(DatagramPacket(msg, msg.size, addr, PhoneConnectManager.DISCOVERY_PORT)) }
                        }
                        val end = System.currentTimeMillis() + 750L
                        while (System.currentTimeMillis() < end) {
                            try {
                                val pkt = DatagramPacket(buf, buf.size)
                                ds.receive(pkt)
                                val txt = String(pkt.data, 0, pkt.length, Charsets.UTF_8).trim()
                                if (txt.startsWith("RESONA_JAM|")) {
                                    val parts = txt.split('|')
                                    val name = parts.getOrNull(1)?.ifBlank { "Resona Host" } ?: "Resona Host"
                                    val port = parts.getOrNull(2)?.toIntOrNull() ?: PhoneConnectManager.PHONE_HTTP_PORT
                                    val members = parts.getOrNull(3)?.toIntOrNull() ?: 1
                                    val pinReq = (parts.getOrNull(4)?.toIntOrNull() ?: 1) != 0
                                    val host = pkt.address.hostAddress ?: continue
                                    if (host == myIp && _state.value.isHost) continue
                                    val dj = DiscoveredJam(name, host, port, members, pinReq)
                                    found[dj.address] = dj
                                    _state.update { it.copy(discoveredJams = found.values.toList()) }
                                }
                            } catch (_: SocketTimeoutException) { break }
                        }
                    }
                }
            } finally {
                runCatching { if (tempLock?.isHeld == true) tempLock.release() }
                _state.update { it.copy(isScanning = false) }
            }
        }
    }

    fun normalizeJamAddr(raw: String): String {
        val clean = raw.trim().removePrefix("http://").removePrefix("https://").substringBefore('/')
        if (clean.isEmpty()) return ""
        return if (clean.contains(':')) clean else "$clean:${PhoneConnectManager.PHONE_HTTP_PORT}"
    }

    fun joinSession(rawAddr: String, pinRaw: String) {
        val ctx = appCtx ?: return
        val addr = normalizeJamAddr(rawAddr)
        if (addr.isBlank()) return
        val pin = pinRaw.trim()
        if (_state.value.isActive) stopSession(silent = true)
        if (PhoneConnectManager.state.value.controlPcMode) PhoneConnectManager.setControlPcMode(false)

        joinJob?.cancel()
        val myGen = sessionGen.incrementAndGet()
        _state.update { it.copy(isConnecting = true, lastError = null) }
        joinJob = scope.launch {
            var serverAcquired = false
            try {
                val myIp = PhoneConnectManager.ensureServerForJam()
                serverAcquired = true
                val myPin = UUID.randomUUID().toString().replace("-", "").take(16)
                localJamToken = myPin
                val localTracks = DjEngine.state.value.allTracks.filter { !it.isRadio && !it.isRemoteJam }

                val catArr = JSONArray()
                localTracks.forEach { t ->
                    catArr.put(
                        JamTrackDto.fromLocalTrack(
                            t, selfId, selfName, myIp, PhoneConnectManager.PHONE_HTTP_PORT, myPin
                        ).toJson(includeWaveform = false)
                    )
                }

                val joinBody = JSONObject()
                    .put("id", selfId)
                    .put("name", selfName)
                    .put("host", myIp)
                    .put("port", PhoneConnectManager.PHONE_HTTP_PORT)
                    .put("pin", myPin)
                    .put("tracks", catArr)
                    .toString()

                val t0 = SystemClock.elapsedRealtime()
                val respStr = postToUrl("http://$addr/jam/join", pin, joinBody)
                val t1 = SystemClock.elapsedRealtime()
                val resp = JSONObject(respStr)
                if (!resp.optBoolean("ok", false)) {
                    error(resp.optString("error", "Join failed"))
                }
                if (sessionGen.get() != myGen) {
                    PhoneConnectManager.releaseServerForJam()
                    return@launch
                }

                synchronized(ntpSamples) { ntpSamples.clear() }
                trackDtoRegistry.clear()
                trackUidById.clear()
                failedDownloads.clear()
                lastExecutedTransitionId = -1L
                lastHostQueueSig = ""
                lastAppliedRevision = -1L
                latestSnapshotJson = null
                desiredDownloadTrackId = 0L
                activeDownloadTrackId = 0L

                val hostName = resp.optString("hostName", "Resona Host")
                val sessionToken = resp.optString("jamToken", "").trim().ifEmpty { pin }
                _state.update {
                    it.copy(
                        role = JamRole.GUEST,
                        hostName = hostName,
                        hostAddress = addr,
                        hostPin = sessionToken,
                        isConnecting = false,
                        isBufferingTrack = false,
                        lastError = null
                    )
                }
                DjService.send(ctx, DjService.ACT_CONNECT_KEEPALIVE)

                resp.optJSONObject("sync")?.let { syncObj ->
                    updateClockFilter(t0, t1, syncObj.optLong("hostNowMs", 0L))
                    applyHostSnapshot(syncObj, addr, sessionToken)
                }
                repeat(2) {
                    delay(80L)
                    runCatching { pollHostOnce(addr, sessionToken, clockOnly = true) }
                }

                if (sessionGen.get() != myGen || !_state.value.isGuest) return@launch
                startGuestSyncLoop(addr, sessionToken, myGen)
                val en = AppStrings.current().isEn
                AppToast.show(if (en) "Joined $hostName" else "Подключено к $hostName")
            } catch (e: CancellationException) {
                if (serverAcquired && sessionGen.get() != myGen && !_state.value.isActive) {
                    PhoneConnectManager.releaseServerForJam()
                }
                throw e
            } catch (e: Exception) {
                if (serverAcquired) PhoneConnectManager.releaseServerForJam()
                if (sessionGen.get() == myGen) {
                    val en = AppStrings.current().isEn
                    val msg = e.message?.take(120) ?: if (en) "Failed to join Jam" else "Не удалось подключиться"
                    _state.update { it.copy(isConnecting = false, role = JamRole.NONE, lastError = msg) }
                    AppToast.show(msg, isError = true)
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // Host maintenance, extra tracks & push broadcasting
    // ------------------------------------------------------------------
    private fun startHostMaintenance() {
        hostMaintenanceJob?.cancel()
        hostMaintenanceJob = scope.launch {
            while (isActive && _state.value.isHost) {
                delay(5_000L)
                val now = System.currentTimeMillis()
                var removedAny = false
                val it = peersMap.entries.iterator()
                while (it.hasNext()) {
                    val e = it.next()
                    if (now - e.value.lastSeenMs > 28_000L) {
                        it.remove()
                        peerCatalogs.remove(e.key)
                        removedAny = true
                    }
                }
                if (removedAny) {
                    syncPeersUi()
                    rebuildHostExtraTracks()
                    revGen.incrementAndGet()
                    broadcastEventToPeers("state")
                }
            }
        }
    }

    private fun syncPeersUi() {
        _state.update { it.copy(peers = peersMap.values.sortedBy { p -> p.name }) }
    }

    private fun rebuildHostExtraTracks() {
        if (!_state.value.isHost) return
        val djSt = DjEngine.state.value
        val localTracks = djSt.allTracks
        val activeQueueIds = djSt.queue.mapTo(HashSet()) { it.id }
        val activePeerIds = peersMap.keys.toSet()
        val nextReg = HashMap<Long, JamTrackDto>()
        for ((tid, dto) in trackDtoRegistry) {
            if (tid in activeQueueIds && dto.ownerId in activePeerIds) {
                nextReg[tid] = dto
            }
        }
        val remotes = ArrayList<Track>()
        for ((_, dtos) in peerCatalogs) {
            for (dto in dtos) {
                val tr = dto.toRemoteTrack(localTracks, selfId)
                if (tr.isRemoteJam) {
                    nextReg[tr.id] = dto
                    remotes.add(tr)
                }
            }
        }
        trackDtoRegistry.putAll(nextReg)
        trackDtoRegistry.keys.retainAll(nextReg.keys)
        DjEngine.setJamExtraTracks(if (_state.value.sharedPool) remotes else emptyList())
    }

    private fun trackToDto(t: Track): JamTrackDto {
        if (t.isRemoteJam) {
            trackDtoRegistry[t.id]?.let { return it }
        }
        val conn = PhoneConnectManager.state.value
        val ip = conn.localIp.takeIf { it.isNotBlank() && !it.startsWith("127.") } ?: PhoneConnectManager.detectLanIpPublic()
        val pin = localJamToken.ifEmpty { if (conn.requireLanPin) conn.lanPin else "" }
        return JamTrackDto.fromLocalTrack(t, selfId, selfName, ip, PhoneConnectManager.PHONE_HTTP_PORT, pin)
    }

    private fun buildHostSyncJson(): JSONObject {
        val dj = DjEngine.state.value
        val jSt = _state.value
        val nowRt = SystemClock.elapsedRealtime()
        val posMs = DjEngine.currentPositionMs()

        val qStart = (dj.queueIndex - 2).coerceAtLeast(0)
        val qEnd = (dj.queueIndex + 16).coerceAtMost(dj.queue.size)
        val qArr = JSONArray()
        for (i in qStart until qEnd) {
            qArr.put(trackToDto(dj.queue[i]).toJson(includeWaveform = true))
        }
        val relIdx = (dj.queueIndex - qStart).coerceAtLeast(0)

        val pArr = JSONArray()
        peersMap.values.forEach { pArr.put(it.toPublicJson()) }

        return JSONObject()
            .put("ok", true)
            .put("sessionId", hostSessionId)
            .put("revision", revGen.get())
            .put("hostId", selfId)
            .put("hostNowMs", nowRt)
            .put("hostName", selfName)
            .put("isPlaying", dj.isPlaying)
            .put("isMixing", dj.isMixing)
            .put("posMs", posMs)
            .put("autoMix", dj.autoMix)
            .put("allowAiDj", jSt.allowAiDj)
            .put("sharedPool", jSt.sharedPool)
            .put("queueIndex", relIdx)
            .put("globalQueueIndex", dj.queueIndex)
            .put("queueTotal", dj.queue.size)
            .put("queue", qArr)
            .put("peers", pArr)
            .apply {
                dj.current?.let { put("current", trackToDto(it).toJson(includeWaveform = true)) }
                activeTransition?.let { put("transition", it.toJson()) }
            }
    }

    fun onHostPlaybackChanged() {
        if (!_state.value.isHost) return
        if (!DjEngine.state.value.isMixing && activeTransition != null) activeTransition = null
        if (peersMap.isEmpty()) return
        revGen.incrementAndGet()
        pushDebounceJob?.cancel()
        pushDebounceJob = scope.launch {
            delay(45L)
            runCatching { broadcastEventToPeers("state") }
        }
    }

    fun onHostTransitionStarted(
        from: Track,
        to: Track,
        plan: TransitionPlan?,
        isAutoMix: Boolean,
        fadeMs: Long,
        useBassSwap: Boolean,
        useVocalDuck: Boolean,
        nextStartCueMs: Long,
        matchSpeed: Float = 1f
    ) {
        if (!_state.value.isHost) return
        val tr = JamActiveTransition(
            id = transIdGen.incrementAndGet(),
            fromTrack = trackToDto(from),
            toTrack = trackToDto(to),
            startedHostMs = SystemClock.elapsedRealtime(),
            fadeMs = fadeMs,
            isAutoMix = isAutoMix,
            useBassSwap = useBassSwap,
            useVocalDuck = useVocalDuck,
            nextStartCueMs = nextStartCueMs,
            matchSpeed = matchSpeed,
            plan = plan
        )
        activeTransition = tr
        revGen.incrementAndGet()
        if (peersMap.isNotEmpty()) {
            scope.launch { broadcastEventToPeers("mixStart") }
        }
    }

    fun onHostTransitionEnded() {
        if (!_state.value.isHost) return
        activeTransition = null
        revGen.incrementAndGet()
        if (peersMap.isNotEmpty()) {
            scope.launch { broadcastEventToPeers("state") }
        }
    }

    private fun broadcastEventToPeers(eventType: String) {
        if (!_state.value.isHost || peersMap.isEmpty()) return
        scope.launch {
            if (!_state.value.isHost || peersMap.isEmpty()) return@launch
            val payload = JSONObject()
                .put("type", eventType)
                .put("sync", buildHostSyncJson())
                .toString()
            val targets = peersMap.values.toList()
            for (p in targets) {
                launch {
                    runCatching { postToPeer(p.host, p.port, p.pin, "/jam/event", payload) }
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // HTTP endpoint handler (called from PhoneConnectManager on port 17480)
    // ------------------------------------------------------------------
    fun handleHttp(
        ctx: Context,
        method: String,
        path: String,
        queryStr: String,
        remoteIp: String,
        bodyBytes: ByteArray
    ): Pair<Int, String> {
        val jSt = _state.value
        val bodyStr = if (bodyBytes.isNotEmpty()) String(bodyBytes, Charsets.UTF_8) else ""

        if (method == "POST" && path == "/jam/event") {
            if (!jSt.isGuest) return 200 to """{"ok":false}"""
            val expectedHost = jSt.hostAddress.substringBefore(':').trim()
            if (expectedHost.isNotBlank() && remoteIp.isNotBlank() && remoteIp != "unknown" && remoteIp != expectedHost) {
                return 403 to """{"ok":false,"error":"Unexpected event source"}"""
            }
            val o = runCatching { JSONObject(bodyStr) }.getOrNull() ?: return 400 to """{"ok":false}"""
            val type = o.optString("type", "state")
            if (type == "closed") {
                scope.launch {
                    stopSession(silent = true)
                    val en = AppStrings.current().isEn
                    AppToast.show(if (en) "Host ended the Jam session" else "Хост завершил сессию Jam")
                }
                return 200 to """{"ok":true}"""
            }
            val syncObj = o.optJSONObject("sync")
            if (syncObj != null) {
                scope.launch { applyHostSnapshot(syncObj, jSt.hostAddress, jSt.hostPin) }
            }
            return 200 to """{"ok":true}"""
        }

        if (!jSt.isHost) {
            return 404 to """{"ok":false,"error":"No active Jam session on this device"}"""
        }

        return when {
            method == "POST" && path == "/jam/join" -> {
                val o = runCatching { JSONObject(bodyStr) }.getOrNull()
                    ?: return 400 to """{"ok":false,"error":"Invalid JSON"}"""
                val pid = o.optString("id", "").trim().ifEmpty { UUID.randomUUID().toString().take(12) }
                val pName = o.optString("name", "Guest").trim().ifEmpty { "Guest" }
                val pHost = remoteIp.takeIf { it.isNotBlank() && it != "unknown" && !it.startsWith("127.") }
                    ?: o.optString("host", "").trim()
                val pPort = o.optInt("port", PhoneConnectManager.PHONE_HTTP_PORT).takeIf { it in 1..65535 } ?: PhoneConnectManager.PHONE_HTTP_PORT
                val pPin = o.optString("pin", "")
                val tArr = o.optJSONArray("tracks")
                val dtos = ArrayList<JamTrackDto>(tArr?.length() ?: 0)
                if (tArr != null) {
                    for (i in 0 until tArr.length()) {
                        tArr.optJSONObject(i)?.let { to ->
                            dtos.add(
                                JamTrackDto.fromJson(to, fallbackHost = pHost, fallbackPin = pPin, fallbackPort = pPort)
                                    .copy(ownerId = pid, ownerName = pName, ownerHost = pHost, ownerPort = pPort, ownerPin = pPin)
                            )
                        }
                    }
                }
                val prevRank = peersMap[pid]?.rank ?: JamMemberRank.CO_DJ
                peersMap[pid] = JamPeer(
                    id = pid, name = pName, host = pHost, port = pPort, pin = pPin,
                    rank = prevRank, trackCount = dtos.size, lastSeenMs = System.currentTimeMillis()
                )
                peerCatalogs[pid] = dtos
                syncPeersUi()
                rebuildHostExtraTracks()
                revGen.incrementAndGet()
                scope.launch {
                    val en = AppStrings.current().isEn
                    AppToast.show(if (en) "$pName joined Jam" else "$pName подключился к Jam")
                    broadcastEventToPeers("state")
                }
                val resp = JSONObject()
                    .put("ok", true)
                    .put("hostName", selfName)
                    .put("jamToken", localJamToken)
                    .put("sync", buildHostSyncJson())
                200 to resp.toString()
            }

            method == "POST" && path == "/jam/leave" -> {
                val o = runCatching { JSONObject(bodyStr) }.getOrNull()
                val pid = o?.optString("id", "")?.trim().orEmpty()
                if (pid.isNotEmpty()) {
                    val removed = peersMap.remove(pid)
                    peerCatalogs.remove(pid)
                    syncPeersUi()
                    rebuildHostExtraTracks()
                    revGen.incrementAndGet()
                    scope.launch {
                        removed?.let {
                            val en = AppStrings.current().isEn
                            AppToast.show(if (en) "${it.name} left Jam" else "${it.name} вышел из Jam")
                        }
                        broadcastEventToPeers("state")
                    }
                }
                200 to """{"ok":true}"""
            }

            method == "GET" && path == "/jam/sync" -> {
                val cid = queryStr.split('&').firstOrNull { it.startsWith("id=") }?.substringAfter('=')?.trim().orEmpty()
                if (cid.isNotEmpty()) {
                    peersMap[cid]?.let { p ->
                        peersMap[cid] = p.copy(lastSeenMs = System.currentTimeMillis())
                    }
                }
                200 to buildHostSyncJson().toString()
            }

            method == "POST" && path == "/jam/cmd" -> {
                val o = runCatching { JSONObject(bodyStr) }.getOrNull()
                    ?: return 400 to """{"ok":false,"error":"Invalid JSON"}"""
                val cid = o.optString("id", "").trim()
                val cmd = o.optString("cmd", "")
                val peer = peersMap[cid]
                    ?: return 403 to """{"ok":false,"error":"Not a Jam member"}"""
                peersMap[cid] = peer.copy(lastSeenMs = System.currentTimeMillis())
                if (peer.rank == JamMemberRank.LISTENER && cmd != "enqueueTrack") {
                    return 403 to """{"ok":false,"error":"Listener cannot control playback"}"""
                }
                val trackObj = o.optJSONObject("track")
                val fallbackHost = peer.host.ifBlank { remoteIp }
                val fallbackPort = peer.port.takeIf { it in 1..65535 } ?: PhoneConnectManager.PHONE_HTTP_PORT
                val fallbackPin = peer.pin

                scope.launch(Dispatchers.Main) {
                    when (cmd) {
                        "toggle" -> DjEngine.togglePlay(ctx)
                        "play" -> DjEngine.play(ctx)
                        "pause" -> DjEngine.pause()
                        "next" -> DjEngine.nextQuick()
                        "prev" -> DjEngine.previousQuick(false)
                        "seek" -> DjEngine.seekTo(o.optLong("value", 0L))
                        "vibe" -> DjEngine.mixNow(true)
                        "mix" -> DjEngine.toggleAutoMix()
                        "mixNow" -> DjEngine.mixNow(false)
                        "jump" -> {
                            val uid = o.optString("uid", "").trim()
                            val rel = o.optInt("value", 0)
                            val dj = DjEngine.state.value
                            val byUid = if (uid.isNotEmpty() && dj.queue.isNotEmpty()) {
                                val lo = (dj.queueIndex - 5).coerceAtLeast(0)
                                val hi = (dj.queueIndex + 30).coerceAtMost(dj.queue.lastIndex)
                                (lo..hi).firstOrNull { idx -> trackToDto(dj.queue[idx]).uid == uid }
                                    ?: dj.queue.indexOfFirst { t -> trackToDto(t).uid == uid }.takeIf { it >= 0 }
                            } else null
                            val qStart = (dj.queueIndex - 2).coerceAtLeast(0)
                            val absIdx = byUid ?: (qStart + rel).coerceIn(0, (dj.queue.size - 1).coerceAtLeast(0))
                            DjEngine.skipToIndex(absIdx, autoPlayIfPaused = true)
                        }
                        "playTrack", "enqueueTrack" -> {
                            if (trackObj != null) {
                                val rawDto = JamTrackDto.fromJson(trackObj, fallbackHost, fallbackPin, fallbackPort)
                                val dto = if (rawDto.ownerId == cid || rawDto.ownerId.isBlank()) {
                                    rawDto.copy(ownerId = cid, ownerName = peer.name, ownerHost = fallbackHost, ownerPort = fallbackPort, ownerPin = fallbackPin)
                                } else rawDto
                                val localTracks = DjEngine.state.value.allTracks
                                val resolved = dto.toRemoteTrack(localTracks, selfId)
                                if (resolved.isRemoteJam) trackDtoRegistry[resolved.id] = dto
                                DjEngine.playJamInjectedTrack(resolved, playNow = cmd == "playTrack")
                            }
                        }
                    }
                }
                200 to """{"ok":true}"""
            }

            else -> 404 to """{"ok":false,"error":"Unknown Jam endpoint"}"""
        }
    }

    // ------------------------------------------------------------------
    // Guest sync loop, mini-NTP filter, OkHttp local cache & remote commands
    // ------------------------------------------------------------------
    private fun startGuestSyncLoop(addr: String, pin: String, myGen: Long) {
        guestSyncJob?.cancel()
        guestSyncJob = scope.launch {
            var failCount = 0
            while (isActive && sessionGen.get() == myGen && _state.value.isGuest) {
                try {
                    pollHostOnce(addr, pin, clockOnly = false)
                    failCount = 0
                } catch (e: CancellationException) {
                    throw e
                } catch (e: JamHttpException) {
                    if (e.code == 401 || e.code == 403 || e.code == 404) {
                        if (sessionGen.get() == myGen) {
                            val en = AppStrings.current().isEn
                            val msg = if (e.code == 404) {
                                if (en) "Host ended the Jam session" else "Хост завершил сессию Jam"
                            } else {
                                if (en) "Disconnected from Jam (HTTP ${e.code})" else "Отключено от Jam (HTTP ${e.code})"
                            }
                            AppToast.show(msg, isError = e.code != 404)
                            stopSession(silent = true)
                        }
                        return@launch
                    }
                    failCount++
                    if (failCount >= 6) {
                        if (sessionGen.get() == myGen) {
                            val en = AppStrings.current().isEn
                            AppToast.show(if (en) "Lost connection to Jam host" else "Потеряна связь с хостом Jam", isError = true)
                            stopSession(silent = true)
                        }
                        return@launch
                    }
                } catch (e: Exception) {
                    failCount++
                    if (failCount >= 6) {
                        if (sessionGen.get() == myGen) {
                            val en = AppStrings.current().isEn
                            AppToast.show(if (en) "Lost connection to Jam host" else "Потеряна связь с хостом Jam", isError = true)
                            stopSession(silent = true)
                        }
                        return@launch
                    }
                }
                val waitMs = if (DjEngine.state.value.isPlaying) 1100L else 1900L
                withTimeoutOrNull(waitMs) { guestSyncWake.receive() }
            }
        }
    }

    private suspend fun pollHostOnce(addr: String, pin: String, clockOnly: Boolean) {
        val t0 = SystemClock.elapsedRealtime()
        val req = Request.Builder()
            .url("http://$addr/jam/sync?id=$selfId")
            .apply { if (pin.isNotBlank()) header("X-Resona-Pin", pin) }
            .get()
            .build()
        val body = PhoneConnectManager.lanClient.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw JamHttpException(r.code, "HTTP ${r.code}")
            r.body?.string().orEmpty()
        }
        val t1 = SystemClock.elapsedRealtime()
        val obj = JSONObject(body)
        updateClockFilter(t0, t1, obj.optLong("hostNowMs", 0L))
        if (!clockOnly) {
            applyHostSnapshot(obj, addr, pin)
        }
    }

    private fun updateClockFilter(t0: Long, t1: Long, hostNowMs: Long) {
        if (hostNowMs <= 0L) return
        val rtt = (t1 - t0).coerceIn(0L, 4000L)
        val sampleOff = hostNowMs + (rtt / 2L) - t1
        synchronized(ntpSamples) {
            ntpSamples.addLast(rtt to sampleOff)
            while (ntpSamples.size > 8) ntpSamples.removeFirst()
            val best = ntpSamples.minByOrNull { it.first } ?: (rtt to sampleOff)
            clockOffsetMs = best.second
        }
        _state.update { it.copy(rttMs = rtt.toInt()) }
    }

    private fun scheduleGuestTrackDownload(ctx: Context, track: Track) {
        desiredDownloadTrackId = track.id
        if (activeDownloadTrackId == track.id) return
        val failAt = failedDownloads[track.id] ?: 0L
        if (failAt > 0L && SystemClock.elapsedRealtime() - failAt < 6_000L) return

        val myGen = sessionGen.get()
        activeDownloadTrackId = track.id
        _state.update { it.copy(isBufferingTrack = true, lastError = null) }
        scope.launch {
            val res = JamAudioCache.ensureDownloaded(ctx, track)
            if (activeDownloadTrackId == track.id) activeDownloadTrackId = 0L
            if (sessionGen.get() != myGen || !_state.value.isGuest) return@launch
            res.onSuccess {
                failedDownloads.remove(track.id)
                if (desiredDownloadTrackId == track.id) {
                    _state.update { it.copy(isBufferingTrack = false, lastError = null) }
                    val stNow = _state.value
                    val snap = latestSnapshotJson
                    if (stNow.isGuest && snap != null) {
                        applyHostSnapshot(snap, stNow.hostAddress, stNow.hostPin, forceReapply = true)
                    }
                }
            }.onFailure { err ->
                failedDownloads[track.id] = SystemClock.elapsedRealtime()
                val msg = err.message?.take(120) ?: "Jam audio download failed"
                if (desiredDownloadTrackId == track.id) {
                    _state.update { it.copy(isBufferingTrack = false, lastError = msg) }
                    AppToast.show(msg, isError = true)
                }
            }
        }
    }

    private suspend fun applyHostSnapshot(
        o: JSONObject,
        hostAddr: String,
        hostPin: String,
        forceReapply: Boolean = false
    ) = snapshotMutex.withLock {
        val ctx = appCtx ?: return@withLock
        if (!_state.value.isGuest) return@withLock
        val sid = o.optString("sessionId", "").trim()
        if (sid.isNotEmpty() && joinedHostSessionId.isNotEmpty() && sid != joinedHostSessionId) {
            lastAppliedRevision = -1L
            lastExecutedTransitionId = -1L
            lastHostQueueSig = ""
        }
        if (sid.isNotEmpty()) joinedHostSessionId = sid
        val rev = o.optLong("revision", 0L)
        if (!forceReapply && rev > 0L && rev < lastAppliedRevision) return@withLock
        if (rev >= lastAppliedRevision) {
            lastAppliedRevision = rev
            latestSnapshotJson = o
        }

        val hostHost = hostAddr.substringBefore(':')
        val hostPort = hostAddr.substringAfter(':', "").toIntOrNull() ?: PhoneConnectManager.PHONE_HTTP_PORT
        val hostOwnerId = o.optString("hostId", "")
        val hostNowMs = o.optLong("hostNowMs", 0L)
        val hostPlaying = o.optBoolean("isPlaying", false)
        val hostPosMs = o.optLong("posMs", 0L)
        val allowAiDj = o.optBoolean("allowAiDj", false)
        val sharedPool = o.optBoolean("sharedPool", true)
        val hostName = o.optString("hostName", _state.value.hostName)
        val globalQIdx = o.optInt("globalQueueIndex", 0)
        val queueTot = o.optInt("queueTotal", 0)

        val pArr = o.optJSONArray("peers")
        val peers = ArrayList<JamPeer>()
        if (pArr != null) {
            for (i in 0 until pArr.length()) {
                val po = pArr.optJSONObject(i) ?: continue
                peers.add(
                    JamPeer(
                        id = po.optString("id"),
                        name = po.optString("name", "Guest"),
                        host = "",
                        port = 0,
                        pin = "",
                        rank = runCatching { JamMemberRank.valueOf(po.optString("rank", "CO_DJ")) }.getOrDefault(JamMemberRank.CO_DJ),
                        trackCount = po.optInt("tracks", 0)
                    )
                )
            }
        }
        val myRankNow = peers.firstOrNull { it.id == selfId }?.rank ?: JamMemberRank.CO_DJ
        _state.update {
            it.copy(
                hostName = hostName,
                peers = peers,
                myRank = myRankNow,
                allowAiDj = allowAiDj,
                sharedPool = sharedPool,
                globalQueueIndex = globalQIdx,
                queueTotal = queueTot
            )
        }

        val localTracks = DjEngine.state.value.allTracks
        val qArr = o.optJSONArray("queue")
        val qIdx = o.optInt("queueIndex", 0)
        val resolvedQueue = ArrayList<Track>(qArr?.length() ?: 0)
        val sigBuilder = StringBuilder()
        if (qArr != null) {
            for (i in 0 until qArr.length()) {
                val to = qArr.optJSONObject(i) ?: continue
                val dto = JamTrackDto.fromJson(to, hostHost, hostPin, hostPort, hostOwnerId)
                val tr = dto.toRemoteTrack(localTracks, selfId)
                if (tr.isRemoteJam) trackDtoRegistry[tr.id] = dto
                trackUidById[tr.id] = dto.uid
                resolvedQueue.add(tr)
                sigBuilder.append(tr.id).append(',')
            }
        }
        sigBuilder.append('#').append(qIdx)
        val sig = sigBuilder.toString()

        val curDto = o.optJSONObject("current")?.let { JamTrackDto.fromJson(it, hostHost, hostPin, hostPort, hostOwnerId) }
        val targetTrack = curDto?.toRemoteTrack(localTracks, selfId)?.also {
            if (it.isRemoteJam) trackDtoRegistry[it.id] = curDto
            trackUidById[it.id] = curDto.uid
        } ?: resolvedQueue.getOrNull(qIdx)
        val trObj = o.optJSONObject("transition")
        val activeTr = trObj?.let { JamActiveTransition.fromJson(it, hostHost, hostPin, hostPort, hostOwnerId) }

        // Background preload next 2 upcoming tracks so Auto-Mix & skips are instant from local cache
        val upcomingToPreload = buildList {
            for (k in 1..2) {
                resolvedQueue.getOrNull(qIdx + k)?.let { if (it.isRemoteJam) add(it) }
            }
        }
        if (upcomingToPreload.isNotEmpty()) {
            JamAudioCache.preload(ctx, upcomingToPreload)
        }

        val needCacheTarget = targetTrack != null && targetTrack.isRemoteJam &&
            JamAudioCache.getCachedFile(ctx, targetTrack.id, targetTrack.fileName) == null

        val cachedPlayableTarget = if (targetTrack != null && targetTrack.isRemoteJam) {
            JamAudioCache.getCachedFile(ctx, targetTrack.id, targetTrack.fileName)?.let { f ->
                targetTrack.copy(uri = Uri.fromFile(f))
            }
        } else targetTrack

        withContext(Dispatchers.Main) {
            if (!_state.value.isGuest) return@withContext
            if (resolvedQueue.isNotEmpty() && sig != lastHostQueueSig) {
                lastHostQueueSig = sig
                DjEngine.syncGuestQueue(resolvedQueue, qIdx)
            }

            val estHostNow = estimatedHostNowMs()
            if (activeTr != null && activeTr.id != lastExecutedTransitionId && hostPlaying) {
                lastExecutedTransitionId = activeTr.id
                val rawTo = activeTr.toTrack.toRemoteTrack(localTracks, selfId)
                val toTrack = if (rawTo.isRemoteJam) {
                    JamAudioCache.getCachedFile(ctx, rawTo.id, rawTo.fileName)?.let { f ->
                        rawTo.copy(uri = Uri.fromFile(f))
                    } ?: rawTo
                } else rawTo
                DjEngine.executeGuestTransition(toTrack, activeTr, estHostNow)
                return@withContext
            }

            if (targetTrack != null) {
                if (needCacheTarget) {
                    DjEngine.prepareGuestBuffering(targetTrack)
                    scheduleGuestTrackDownload(ctx, targetTrack)
                } else if (cachedPlayableTarget != null) {
                    desiredDownloadTrackId = targetTrack.id
                    if (_state.value.isBufferingTrack) _state.update { it.copy(isBufferingTrack = false) }
                    val elapsed = if (hostPlaying && hostNowMs > 0L) (estHostNow - hostNowMs).coerceIn(0L, 15_000L) else 0L
                    val targetPos = (hostPosMs + elapsed + _state.value.syncOffsetMs).coerceAtLeast(0L)
                    DjEngine.syncGuestPlayback(cachedPlayableTarget, hostPlaying, targetPos)
                }
            }
        }
    }

    fun sendGuestCommand(cmd: String, value: Any? = null, track: Track? = null, trackUid: String? = null) {
        val st = _state.value
        if (!st.isGuest || st.hostAddress.isBlank()) return
        scope.launch {
            runCatching {
                val j = JSONObject()
                    .put("id", selfId)
                    .put("cmd", cmd)
                if (value != null) j.put("value", value)
                if (!trackUid.isNullOrBlank()) j.put("uid", trackUid)
                if (track != null) {
                    val conn = PhoneConnectManager.state.value
                    val myIp = conn.localIp.takeIf { it.isNotBlank() && !it.startsWith("127.") } ?: PhoneConnectManager.detectLanIpPublic()
                    val myPin = localJamToken.ifEmpty { if (conn.requireLanPin) conn.lanPin else "" }
                    val dto = if (track.isRemoteJam) {
                        trackDtoRegistry[track.id] ?: return@launch
                    } else {
                        JamTrackDto.fromLocalTrack(track, selfId, selfName, myIp, PhoneConnectManager.PHONE_HTTP_PORT, myPin)
                    }
                    j.put("track", dto.toJson(includeWaveform = true))
                }
                postToUrl("http://${st.hostAddress}/jam/cmd", st.hostPin, j.toString())
                delay(90L)
                guestSyncWake.trySend(Unit)
            }
        }
    }

    private fun postToPeer(host: String, port: Int, pin: String, path: String, jsonBody: String) {
        if (host.isBlank() || port <= 0) return
        postToUrl("http://$host:$port$path", pin, jsonBody)
    }

    private fun postToUrl(url: String, pin: String, jsonBody: String): String {
        val req = Request.Builder()
            .url(url)
            .apply { if (pin.isNotBlank()) header("X-Resona-Pin", pin) }
            .post(jsonBody.toRequestBody(jsonMedia))
            .build()
        return PhoneConnectManager.lanClient.newCall(req).execute().use { r ->
            val body = r.body?.string().orEmpty()
            if (!r.isSuccessful) {
                val err = runCatching { JSONObject(body).optString("error") }.getOrNull()?.takeIf { it.isNotBlank() }
                    ?: "HTTP ${r.code}"
                error(err)
            }
            body
        }
    }
}
