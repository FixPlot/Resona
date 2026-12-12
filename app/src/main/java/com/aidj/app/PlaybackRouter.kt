package com.aidj.app

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import java.util.Locale
import kotlin.math.abs

enum class PlaybackTarget {
    LOCAL,
    PC_REMOTE,
    JAM_HOST,
    JAM_GUEST
}

@Immutable
data class UnifiedPlayerState(
    val target: PlaybackTarget,
    val deviceLabel: String,
    val trackId: Long,
    val title: String,
    val artist: String,
    val bpm: Float,
    val key: String,
    val isPlaying: Boolean,
    val isMixing: Boolean,
    val mixStyleLabel: String,
    val posMs: Long,
    val durMs: Long,
    val syncedAtMs: Long,
    val waveform: String,
    val mixMarkerMs: Long,
    val autoMix: Boolean,
    val activeMoodLabel: String,
    val isRadio: Boolean,
    val remoteArt: ImageBitmap? = null,
    val remoteBgBitmap: Bitmap? = null,
    val remoteBgTop: Color = Color(0xFF1F2A44),
    val remoteBgMid: Color = Color(0xFF101522),
    val remoteAccent: Color = Color(0xFF38BDF8),
    val matchedLocalTrack: Track? = null,
    val pcQueue: List<PcQueueItem> = emptyList(),
    val pcQueueIndex: Int = 0,
    val jamQueueIndex: Int = 0,
    val jamQueueTotal: Int = 0
) {
    val isPcRemote: Boolean get() = target == PlaybackTarget.PC_REMOTE
    val isJamGuest: Boolean get() = target == PlaybackTarget.JAM_GUEST
    val isJamHost: Boolean get() = target == PlaybackTarget.JAM_HOST
    val isJamActive: Boolean get() = isJamHost || isJamGuest

    fun toTrackVisuals(): TrackVisuals {
        val safeAbs = if (trackId == Long.MIN_VALUE) 0L else abs(trackId)
        return TrackVisuals(
            imageBitmap = remoteArt,
            bgBitmap = remoteBgBitmap,
            bgTop = remoteBgTop,
            bgMid = remoteBgMid,
            accent = remoteAccent,
            audioSpec = deviceLabel,
            trackId = -2_000_000_000L - safeAbs
        )
    }
}

@Composable
fun rememberUnifiedPlayerState(
    st: DjUiState,
    conn: PhoneConnectUiState,
    jam: JamUiState,
    shownLocalTrack: Track?
): UnifiedPlayerState {
    val s = LocalStrings.current
    val isPc = !jam.isActive && conn.controlPcMode && conn.pcConnected
    if (isPc) {
        val pc = conn.pcState
        val matched = remember(pc.fileName, pc.matchKey, st.allTracks) {
            if (st.allTracks.isEmpty()) null
            else st.allTracks.firstOrNull {
                pc.fileName.isNotBlank() && it.fileName.equals(pc.fileName, ignoreCase = true)
            } ?: st.allTracks.firstOrNull {
                pc.matchKey.isNotBlank() &&
                    "${it.artist.trim().lowercase(Locale.ROOT)}::${it.title.trim().lowercase(Locale.ROOT)}" == pc.matchKey
            }
        }
        val curIdx = remember(pc.queue) {
            pc.queue.indexOfFirst { it.isCurrent }.coerceAtLeast(0)
        }
        return UnifiedPlayerState(
            target = PlaybackTarget.PC_REMOTE,
            deviceLabel = pc.deviceName.ifBlank { "Resona PC" },
            trackId = pc.trackId,
            title = pc.title.ifBlank { "Resona Desktop" },
            artist = pc.artist.ifBlank { pc.deviceName.ifBlank { "Resona PC" } },
            bpm = pc.bpm,
            key = pc.key,
            isPlaying = pc.isPlaying,
            isMixing = pc.isMixing,
            mixStyleLabel = "",
            posMs = pc.posMs,
            durMs = pc.durMs,
            syncedAtMs = pc.syncedAtMs,
            waveform = matched?.waveform.orEmpty(),
            mixMarkerMs = 0L,
            autoMix = pc.autoMix,
            activeMoodLabel = pc.activeMood,
            isRadio = false,
            remoteArt = pc.art,
            remoteBgBitmap = pc.bgBitmap,
            remoteBgTop = pc.bgTop,
            remoteBgMid = pc.bgMid,
            remoteAccent = pc.accent,
            matchedLocalTrack = matched,
            pcQueue = pc.queue,
            pcQueueIndex = curIdx
        )
    }

    val target = when (jam.role) {
        JamRole.HOST -> PlaybackTarget.JAM_HOST
        JamRole.GUEST -> PlaybackTarget.JAM_GUEST
        JamRole.NONE -> PlaybackTarget.LOCAL
    }
    val devLabel = when (jam.role) {
        JamRole.HOST -> "Jam (${jam.memberCount})"
        JamRole.GUEST -> "Jam · ${jam.hostName}"
        JamRole.NONE -> ""
    }
    val tr = shownLocalTrack ?: st.current
    return UnifiedPlayerState(
        target = target,
        deviceLabel = devLabel,
        trackId = st.current?.id ?: 0L,
        title = tr?.title ?: s.readyToPlay,
        artist = tr?.artist ?: st.status,
        bpm = tr?.bpm ?: 0f,
        key = tr?.key.orEmpty(),
        isPlaying = st.isPlaying,
        isMixing = st.isMixing,
        mixStyleLabel = st.activeMixStyleLabel,
        posMs = st.positionMs,
        durMs = st.durationMs,
        syncedAtMs = 0L,
        waveform = st.current?.waveform.orEmpty(),
        mixMarkerMs = if (jam.isGuest) 0L else st.activeMidOutMs,
        autoMix = st.autoMix,
        activeMoodLabel = st.activeMoodLabel,
        isRadio = tr?.isRadio == true,
        matchedLocalTrack = tr,
        jamQueueIndex = jam.globalQueueIndex,
        jamQueueTotal = jam.queueTotal
    )
}

object PlaybackRouter {
    fun isPcRemote(conn: PhoneConnectUiState = PhoneConnectManager.state.value): Boolean =
        !JamManager.state.value.isActive && conn.controlPcMode && conn.pcConnected

    private fun checkJamControlAllowed(): Boolean {
        if (!JamManager.isGuestActive()) return true
        if (JamManager.state.value.canControlPlayback) return true
        val en = AppStrings.current().isEn
        AppToast.show(if (en) "Listener mode — you can only enqueue tracks" else "Режим слушателя — можно только добавлять в очередь")
        return false
    }

    fun play(ctx: Context) {
        if (!checkJamControlAllowed()) return
        when {
            JamManager.isGuestActive() -> JamManager.sendGuestCommand("play")
            isPcRemote() -> PhoneConnectManager.sendPcCommand("play")
            else -> DjEngine.play(ctx)
        }
    }

    fun pause() {
        if (!checkJamControlAllowed()) return
        when {
            JamManager.isGuestActive() -> JamManager.sendGuestCommand("pause")
            isPcRemote() -> PhoneConnectManager.sendPcCommand("pause")
            else -> DjEngine.pause()
        }
    }

    fun togglePlay(ctx: Context, directLocal: Boolean = false) {
        if (!checkJamControlAllowed()) return
        when {
            JamManager.isGuestActive() -> JamManager.sendGuestCommand("toggle")
            isPcRemote() -> PhoneConnectManager.sendPcCommand("toggle")
            directLocal -> DjEngine.togglePlay(ctx)
            else -> DjService.send(ctx, DjService.ACT_TOGGLE)
        }
    }

    fun prev(ctx: Context, directLocal: Boolean = false) {
        if (!checkJamControlAllowed()) return
        when {
            JamManager.isGuestActive() -> JamManager.sendGuestCommand("prev")
            isPcRemote() -> PhoneConnectManager.sendPcCommand("prev")
            directLocal -> DjEngine.previousQuick(false)
            else -> DjService.send(ctx, DjService.ACT_PREV)
        }
    }

    fun next(ctx: Context, directLocal: Boolean = false) {
        if (!checkJamControlAllowed()) return
        when {
            JamManager.isGuestActive() -> JamManager.sendGuestCommand("next")
            isPcRemote() -> PhoneConnectManager.sendPcCommand("next")
            directLocal -> DjEngine.nextQuick()
            else -> DjService.send(ctx, DjService.ACT_NEXT)
        }
    }

    fun seekTo(ms: Long) {
        if (!checkJamControlAllowed()) return
        when {
            JamManager.isGuestActive() -> JamManager.sendGuestCommand("seek", ms)
            isPcRemote() -> PhoneConnectManager.sendPcCommand("seek", ms)
            else -> DjEngine.seekTo(ms)
        }
    }

    fun vibe(ctx: Context, directLocal: Boolean = false) {
        if (!checkJamControlAllowed()) return
        when {
            JamManager.isGuestActive() -> {
                JamManager.sendGuestCommand("vibe")
                val en = AppStrings.current().isEn
                AppToast.show(if (en) "Vibe shift in Jam" else "Смена вайба в Jam")
            }
            isPcRemote() -> {
                PhoneConnectManager.sendPcCommand("vibe")
                val en = AppStrings.current().isEn
                AppToast.show(if (en) "Vibe shift on PC" else "Смена вайба на ПК")
            }
            directLocal -> DjEngine.mixNow(true)
            else -> DjService.send(ctx, DjService.ACT_VIBE)
        }
    }

    fun mixNow(ctx: Context, directLocal: Boolean = false) {
        if (!checkJamControlAllowed()) return
        when {
            JamManager.isGuestActive() -> JamManager.sendGuestCommand("mixNow")
            isPcRemote() -> PhoneConnectManager.sendPcCommand("mix")
            directLocal -> DjEngine.mixNow(false)
            else -> DjService.send(ctx, DjService.ACT_MIX)
        }
    }

    fun toggleAutoMix(en: Boolean) {
        if (!checkJamControlAllowed()) return
        when {
            JamManager.isGuestActive() -> {
                JamManager.sendGuestCommand("mix")
                AppToast.show(if (en) "Toggled Auto-Mix in Jam" else "Auto-Mix переключён в Jam")
            }
            isPcRemote() -> {
                val next = !PhoneConnectManager.state.value.pcState.autoMix
                PhoneConnectManager.sendPcCommand("mix")
                AppToast.show(
                    if (next) (if (en) "PC Auto-Mix: On" else "Auto-Mix на ПК: Вкл")
                    else (if (en) "PC Auto-Mix: Off" else "Auto-Mix на ПК: Выкл")
                )
            }
            else -> {
                val on = DjEngine.toggleAutoMix()
                val s = AppStrings.current()
                AppToast.show(if (on) s.autoMixOnToast else s.autoMixOffToast)
            }
        }
    }

    fun jumpQueue(index: Int) {
        if (!checkJamControlAllowed()) return
        when {
            JamManager.isGuestActive() -> {
                val tr = DjEngine.state.value.queue.getOrNull(index)
                val uid = tr?.let { JamManager.uidForTrackId(it.id) }
                JamManager.sendGuestCommand("jump", value = index, trackUid = uid)
            }
            isPcRemote() -> PhoneConnectManager.sendPcCommand("jump", index)
            else -> DjEngine.skipToIndex(index, autoPlayIfPaused = true)
        }
    }

    fun playTrackFromLibrary(track: Track) {
        if (JamManager.isGuestActive()) {
            val en = AppStrings.current().isEn
            if (!JamManager.state.value.canControlPlayback) {
                if (DjEngine.state.value.current?.id == track.id) return
                JamManager.sendGuestCommand("enqueueTrack", track = track)
                AppToast.show(if (en) "Requested next: ${track.title}" else "В очередь Jam: ${track.title}")
                return
            }
            JamManager.sendGuestCommand("playTrack", track = track)
            AppToast.show(if (en) "Playing in Jam: ${track.title}" else "В Jam: ${track.title}")
        } else {
            DjEngine.playTrackFromLibrary(track)
        }
    }

    fun playTrackInContext(list: List<Track>, index: Int, label: String) {
        val tr = list.getOrNull(index) ?: return
        if (JamManager.isGuestActive()) {
            playTrackFromLibrary(tr)
        } else {
            DjEngine.playTrackInContext(list, index, label)
        }
    }

    fun playCollection(list: List<Track>, shuffle: Boolean = false, label: String = "") {
        if (list.isEmpty()) return
        if (JamManager.isGuestActive()) {
            val pick = if (shuffle) list.random() else list.first()
            playTrackFromLibrary(pick)
        } else {
            DjEngine.playCollection(list, shuffle = shuffle, label = label)
        }
    }

    fun syncPlayContext(list: List<Track>, label: String = "") {
        if (list.isEmpty() || JamManager.isGuestActive() || isPcRemote()) return
        DjEngine.syncPlayContext(list, label)
    }

    fun enqueueNext(track: Track): Boolean {
        val st = DjEngine.state.value
        if (st.current?.id == track.id) return false
        if (JamManager.isGuestActive()) {
            if (st.next?.id == track.id) return false
            JamManager.sendGuestCommand("enqueueTrack", track = track)
            return true
        }
        return DjEngine.enqueueNext(track)
    }
}
