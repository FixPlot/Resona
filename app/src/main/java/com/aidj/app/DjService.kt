package com.aidj.app

import android.app.*
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.VolumeProvider
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder
import kotlinx.coroutines.*
import kotlin.math.abs
import kotlin.math.roundToInt

class DjService : Service() {
    companion object {
        const val CH_ID = "ai_dj_channel"
        const val ACT_TOGGLE = "com.aidj.TOGGLE"
        const val ACT_MIX = "com.aidj.MIX"
        const val ACT_NEXT = "com.aidj.NEXT"
        const val ACT_PREV = "com.aidj.PREV"
        const val ACT_VIBE = "com.aidj.VIBE"
        const val ACT_SYNC = "com.aidj.SYNC"
        const val ACT_CONNECT_KEEPALIVE = "com.aidj.CONNECT_KEEPALIVE"
        const val ACT_STOP = "com.aidj.STOP"

        @Volatile private var running = false

        fun send(ctx: Context, action: String) {
            if (action == ACT_STOP && !running) return
            val conn = PhoneConnectManager.state.value
            if (action == ACT_SYNC && !running &&
                !DjEngine.state.value.isPlaying &&
                !conn.serverRunning &&
                !conn.controlPcMode &&
                !JamManager.state.value.isActive
            ) return
            val i = Intent(ctx, DjService::class.java).setAction(action)
            val useNormalStart = running || Build.VERSION.SDK_INT < 26
            val ok = runCatching {
                if (useNormalStart) ctx.startService(i) else ctx.startForegroundService(i)
                true
            }.getOrDefault(false)
            if (!ok && !useNormalStart) {
                runCatching { ctx.startService(i) }
            }
        }
    }

    private lateinit var session: MediaSession
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var artJob: Job? = null
    private var loadingArtId: Long = -1L
    private var lastMetaIsRemote: Boolean? = null
    private var lastMetaTrackId: Long = Long.MIN_VALUE
    private var lastMetaTitle: String = ""
    private var lastMetaArtist: String = ""
    private var lastMetaDurMs: Long = -1L
    private var lastMetaArt: Bitmap? = null
    private var lastPbRemote: Boolean? = null
    private var lastPbPlaying: Boolean? = null
    private var lastPbPosMs: Long = Long.MIN_VALUE
    private var lastPbAtMs: Long = 0L
    private var lastNotifPlaying: Boolean? = null
    private var lastNotifTitle: String = ""
    private var lastNotifSubtitle: String = ""
    private var lastNotifOngoing: Boolean? = null
    private var lastNotifArt: Bitmap? = null
    private var inForeground: Boolean = false
    private var isRemotePlayback: Boolean = false
    private var remoteVolumeProvider: VolumeProvider? = null
    private var lastRemoteVolCmdMs: Long = 0L

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY && DjEngine.state.value.isPlaying) {
                DjEngine.pause(smooth = false)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        running = true
        DjEngine.init(this)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_ID, "Resona Playback", NotificationManager.IMPORTANCE_LOW))

        val noisyFilter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(noisyReceiver, noisyFilter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(noisyReceiver, noisyFilter)
        }

        session = MediaSession(this, "AIDJSession").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = PlaybackRouter.play(this@DjService)
                override fun onPause() = PlaybackRouter.pause()
                override fun onStop() {
                    PlaybackRouter.pause()
                    val conn = PhoneConnectManager.state.value
                    if (!conn.serverRunning && !conn.controlPcMode && !JamManager.state.value.isActive && inForeground) {
                        stopForeground(STOP_FOREGROUND_DETACH)
                        inForeground = false
                    }
                }
                override fun onSkipToNext() = PlaybackRouter.next(this@DjService, directLocal = true)
                override fun onSkipToPrevious() = PlaybackRouter.prev(this@DjService, directLocal = true)
                override fun onSeekTo(pos: Long) {
                    PlaybackRouter.seekTo(pos)
                    updateNotification()
                }
            })
            isActive = true
        }
        DjEngine.onStateChanged = { updateNotification() }
        serviceScope.launch {
            PhoneConnectManager.state.collect {
                updateNotification()
            }
        }
        val st = DjEngine.state.value
        val conn = PhoneConnectManager.state.value
        if (conn.controlPcMode && conn.pcConnected) {
            val pc = conn.pcState
            val title = pc.title.ifBlank { pc.deviceName }
            val sub = if (pc.artist.isNotBlank()) "${pc.artist} · ${pc.deviceName}" else pc.deviceName
            val art = (pc.artBitmap ?: pc.bgBitmap)?.takeUnless { it.isRecycled }
            startFg(buildNotif(title, sub, pc.isPlaying, true, art))
        } else {
            val art = st.current?.let { ArtworkLoader.getCached(it.id)?.let { v -> (v.notifBitmap ?: v.coverBitmap)?.takeUnless { b -> b.isRecycled } } }
            startFg(buildLocalNotif(st, art))
        }
        updateNotification()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACT_TOGGLE -> PlaybackRouter.togglePlay(this, directLocal = true)
            ACT_MIX -> PlaybackRouter.mixNow(this, directLocal = true)
            ACT_PREV -> PlaybackRouter.prev(this, directLocal = true)
            ACT_NEXT -> PlaybackRouter.next(this, directLocal = true)
            ACT_VIBE -> PlaybackRouter.vibe(this, directLocal = true)
            ACT_SYNC, ACT_CONNECT_KEEPALIVE -> {}
            ACT_STOP -> {
                running = false
                DjEngine.onStateChanged = null
                artJob?.cancel()
                if (PhoneConnectManager.state.value.controlPcMode) {
                    PhoneConnectManager.setControlPcMode(false)
                }
                DjEngine.pause(smooth = false)
                JamManager.stopSession(silent = true)
                PhoneConnectManager.stopLibraryServer(fromServiceStop = true)
                inForeground = false
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
        }
        updateNotification()
        return START_NOT_STICKY
    }

    private fun startFg(n: Notification) {
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        else startForeground(1, n)
        inForeground = true
    }

    private fun syncSessionPlaybackRoute(remote: Boolean, pcVol: Float, pcMuted: Boolean) {
        val volInt = if (pcMuted) 0 else (pcVol * 100f).roundToInt().coerceIn(0, 100)
        if (remote) {
            if (!isRemotePlayback || remoteVolumeProvider == null) {
                val vp = object : VolumeProvider(VOLUME_CONTROL_ABSOLUTE, 100, volInt) {
                    override fun onAdjustVolume(direction: Int) {
                        if (!PhoneConnectManager.state.value.controlPcMode) return
                        val cur = currentVolume
                        val next = when (direction) {
                            AudioManager.ADJUST_RAISE -> (cur + 5).coerceAtMost(100)
                            AudioManager.ADJUST_LOWER -> (cur - 5).coerceAtLeast(0)
                            AudioManager.ADJUST_MUTE -> 0
                            AudioManager.ADJUST_TOGGLE_MUTE -> if (cur > 0) 0 else 50
                            else -> return
                        }
                        currentVolume = next
                        lastRemoteVolCmdMs = System.currentTimeMillis()
                        PhoneConnectManager.sendPcCommand("volume", next / 100f)
                    }

                    override fun onSetVolumeTo(volume: Int) {
                        if (!PhoneConnectManager.state.value.controlPcMode) return
                        val next = volume.coerceIn(0, 100)
                        currentVolume = next
                        lastRemoteVolCmdMs = System.currentTimeMillis()
                        PhoneConnectManager.sendPcCommand("volume", next / 100f)
                    }
                }
                remoteVolumeProvider = vp
                isRemotePlayback = true
                runCatching {
                    session.setPlaybackToRemote(vp)
                    session.isActive = true
                }
            } else if (System.currentTimeMillis() - lastRemoteVolCmdMs > 900L) {
                remoteVolumeProvider?.let { vp ->
                    if (vp.currentVolume != volInt) vp.currentVolume = volInt
                }
            }
        } else if (isRemotePlayback) {
            isRemotePlayback = false
            remoteVolumeProvider = null
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build()
            runCatching { session.setPlaybackToLocal(attrs) }
        }
    }

    private fun updateNotification() {
        val conn = PhoneConnectManager.state.value
        if (conn.controlPcMode && conn.pcConnected) {
            applyRemoteMetadataAndNotify(conn)
            return
        }
        syncSessionPlaybackRoute(remote = false, pcVol = 0f, pcMuted = false)

        val st = DjEngine.state.value
        val t = st.current
        val cachedVis = t?.let { ArtworkLoader.getCached(it.id) }
        val art = (cachedVis?.notifBitmap ?: cachedVis?.coverBitmap)?.takeUnless { it.isRecycled }
        applyLocalMetadataAndNotify(st, t, art)

        if (t != null && cachedVis == null && loadingArtId != t.id) {
            loadingArtId = t.id
            artJob?.cancel()
            artJob = serviceScope.launch {
                val loaded = runCatching { ArtworkLoader.load(this@DjService, t) }.getOrNull()
                if (loadingArtId == t.id) loadingArtId = -1L
                val curConn = PhoneConnectManager.state.value
                val curSt = DjEngine.state.value
                if (!(curConn.controlPcMode && curConn.pcConnected) && curSt.current?.id == t.id) {
                    val bmp = (loaded?.notifBitmap ?: loaded?.coverBitmap)?.takeUnless { it.isRecycled }
                    applyLocalMetadataAndNotify(curSt, t, bmp)
                }
            }
        }
    }

    private fun applyRemoteMetadataAndNotify(conn: PhoneConnectUiState) {
        val pc = conn.pcState
        syncSessionPlaybackRoute(remote = true, pcVol = pc.volume, pcMuted = pc.muted)

        val safeArt = (pc.artBitmap ?: pc.bgBitmap)?.takeUnless { it.isRecycled }
        val title = pc.title.ifBlank { pc.deviceName }
        val artist = if (pc.artist.isNotBlank()) "${pc.artist} · ${pc.deviceName}" else pc.deviceName
        val metaChanged = lastMetaIsRemote != true ||
            pc.trackId != lastMetaTrackId ||
            title != lastMetaTitle ||
            artist != lastMetaArtist ||
            pc.durMs != lastMetaDurMs ||
            safeArt !== lastMetaArt
        if (metaChanged) {
            lastMetaIsRemote = true
            lastMetaTrackId = pc.trackId
            lastMetaTitle = title
            lastMetaArtist = artist
            lastMetaDurMs = pc.durMs
            lastMetaArt = safeArt
            val mb = MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, artist)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, pc.durMs.coerceAtLeast(0L))
            if (safeArt != null) {
                mb.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, safeArt)
                mb.putBitmap(MediaMetadata.METADATA_KEY_ART, safeArt)
            }
            session.setMetadata(mb.build())
        }

        val now = System.currentTimeMillis()
        val elapsed = if (pc.isPlaying && pc.syncedAtMs > 0L) (now - pc.syncedAtMs).coerceIn(0L, 6000L) else 0L
        val livePos = if (pc.durMs > 0L) (pc.posMs + elapsed).coerceIn(0L, pc.durMs) else (pc.posMs + elapsed).coerceAtLeast(0L)
        val expectedPos = if (lastPbPlaying == true) lastPbPosMs + (now - lastPbAtMs) else lastPbPosMs
        val pbChanged = lastPbRemote != true ||
            lastPbPlaying != pc.isPlaying ||
            metaChanged ||
            abs(livePos - expectedPos) > 1500L
        if (pbChanged) {
            lastPbRemote = true
            lastPbPlaying = pc.isPlaying
            lastPbPosMs = livePos
            lastPbAtMs = now
            val pbState = if (pc.isPlaying) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED
            val speed = if (pc.isPlaying) 1f else 0f
            session.setPlaybackState(
                PlaybackState.Builder()
                    .setActions(
                        PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
                            PlaybackState.ACTION_STOP or PlaybackState.ACTION_SKIP_TO_NEXT or
                            PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_SEEK_TO
                    )
                    .setState(pbState, livePos, speed)
                    .build()
            )
        }

        val ongoing = true
        val notifChanged = lastNotifPlaying != pc.isPlaying ||
            lastNotifTitle != title ||
            lastNotifSubtitle != artist ||
            lastNotifOngoing != ongoing ||
            lastNotifArt !== safeArt
        if (notifChanged || !inForeground) {
            lastNotifPlaying = pc.isPlaying
            lastNotifTitle = title
            lastNotifSubtitle = artist
            lastNotifOngoing = ongoing
            lastNotifArt = safeArt
            val notif = buildNotif(title, artist, pc.isPlaying, ongoing, safeArt)
            if (!inForeground) {
                runCatching { startFg(notif) }.onFailure { getSystemService(NotificationManager::class.java).notify(1, notif) }
            } else {
                getSystemService(NotificationManager::class.java).notify(1, notif)
            }
        }
    }

    private fun applyLocalMetadataAndNotify(st: DjUiState, t: Track?, art: Bitmap?) {
        val safeArt = art?.takeUnless { it.isRecycled }
        var metaChanged = false
        if (t != null) {
            metaChanged = lastMetaIsRemote != false ||
                t.id != lastMetaTrackId ||
                t.title != lastMetaTitle ||
                t.artist != lastMetaArtist ||
                t.durationMs != lastMetaDurMs ||
                safeArt !== lastMetaArt
            if (metaChanged) {
                lastMetaIsRemote = false
                lastMetaTrackId = t.id
                lastMetaTitle = t.title
                lastMetaArtist = t.artist
                lastMetaDurMs = t.durationMs
                lastMetaArt = safeArt
                val mb = MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, t.title)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, t.artist)
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, t.durationMs)
                if (safeArt != null) {
                    mb.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, safeArt)
                    mb.putBitmap(MediaMetadata.METADATA_KEY_ART, safeArt)
                }
                session.setMetadata(mb.build())
            }
        }
        val now = System.currentTimeMillis()
        val curPos = DjEngine.currentPositionMs()
        val expectedPos = if (lastPbPlaying == true) lastPbPosMs + (now - lastPbAtMs) else lastPbPosMs
        val pbChanged = lastPbRemote != false ||
            lastPbPlaying != st.isPlaying ||
            metaChanged ||
            abs(curPos - expectedPos) > 1200L
        if (pbChanged) {
            lastPbRemote = false
            lastPbPlaying = st.isPlaying
            lastPbPosMs = curPos
            lastPbAtMs = now
            val pbState = if (st.isPlaying) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED
            val speed = if (st.isPlaying) 1f else 0f
            session.setPlaybackState(
                PlaybackState.Builder()
                    .setActions(
                        PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
                            PlaybackState.ACTION_STOP or PlaybackState.ACTION_SKIP_TO_NEXT or
                            PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_SEEK_TO
                    )
                    .setState(pbState, curPos, speed)
                    .build()
            )
        }
        val conn = PhoneConnectManager.state.value
        val jam = JamManager.state.value
        val title = t?.title ?: "Resona"
        val subtitle = when {
            jam.isActive && st.isPlaying -> "Jam (${jam.memberCount}) · ${t?.artist ?: st.status}"
            jam.isActive -> if (jam.isHost) (if (AppStrings.current().isEn) "Jam Host (${jam.memberCount})" else "Jam Хост (${jam.memberCount})") else "Jam · ${jam.hostName}"
            st.isPlaying -> t?.artist ?: st.status
            conn.serverRunning -> "PC Wi-Fi · ${conn.localIp}:${PhoneConnectManager.PHONE_HTTP_PORT}"
            else -> t?.artist ?: st.status
        }
        val ongoing = st.isPlaying || conn.serverRunning || jam.isActive
        val notifChanged = lastNotifPlaying != st.isPlaying ||
            lastNotifTitle != title ||
            lastNotifSubtitle != subtitle ||
            lastNotifOngoing != ongoing ||
            lastNotifArt !== safeArt
        if (notifChanged || (ongoing && !inForeground)) {
            lastNotifPlaying = st.isPlaying
            lastNotifTitle = title
            lastNotifSubtitle = subtitle
            lastNotifOngoing = ongoing
            lastNotifArt = safeArt
            val notif = buildNotif(title, subtitle, st.isPlaying, ongoing, safeArt)
            if (ongoing && !inForeground) {
                runCatching { startFg(notif) }.onFailure { getSystemService(NotificationManager::class.java).notify(1, notif) }
            } else {
                getSystemService(NotificationManager::class.java).notify(1, notif)
                if (!ongoing && inForeground) {
                    stopForeground(STOP_FOREGROUND_DETACH)
                    inForeground = false
                }
            }
        }
    }

    private fun pi(action: String, code: Int) = PendingIntent.getService(
        this, code, Intent(this, DjService::class.java).setAction(action),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun buildLocalNotif(st: DjUiState, art: Bitmap?): Notification {
        val conn = PhoneConnectManager.state.value
        val jam = JamManager.state.value
        val subtitle = when {
            jam.isActive && st.isPlaying -> "Jam (${jam.memberCount}) · ${st.current?.artist ?: st.status}"
            jam.isActive -> if (jam.isHost) (if (AppStrings.current().isEn) "Jam Host (${jam.memberCount})" else "Jam Хост (${jam.memberCount})") else "Jam · ${jam.hostName}"
            st.isPlaying -> st.current?.artist ?: st.status
            conn.serverRunning -> "PC Wi-Fi · ${conn.localIp}:${PhoneConnectManager.PHONE_HTTP_PORT}"
            else -> st.current?.artist ?: st.status
        }
        val ongoing = st.isPlaying || conn.serverRunning || jam.isActive
        return buildNotif(st.current?.title ?: "Resona", subtitle, st.isPlaying, ongoing, art)
    }

    private fun buildNotif(title: String, subtitle: String, isPlaying: Boolean, ongoing: Boolean, art: Bitmap?): Notification {
        val openPi = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val playIcon = if (isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
        val b = Notification.Builder(this, CH_ID)
            .setSmallIcon(R.drawable.ic_notif_dj)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setContentIntent(openPi)
            .setOngoing(ongoing)
            .addAction(Notification.Action.Builder(android.R.drawable.ic_media_previous, "Prev", pi(ACT_PREV, 4)).build())
            .addAction(Notification.Action.Builder(playIcon, "Play/Pause", pi(ACT_TOGGLE, 1)).build())
            .addAction(Notification.Action.Builder(android.R.drawable.ic_media_next, "Next", pi(ACT_NEXT, 2)).build())
            .addAction(Notification.Action.Builder(android.R.drawable.ic_menu_close_clear_cancel, "Stop", pi(ACT_STOP, 3)).build())
            .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0, 1, 2))
        if (art != null && !art.isRecycled) b.setLargeIcon(art)
        return b.build()
    }

    override fun onDestroy() {
        running = false
        runCatching { unregisterReceiver(noisyReceiver) }
        DjEngine.onStateChanged = null
        artJob?.cancel()
        serviceScope.cancel()
        lastMetaArt = null
        lastNotifArt = null
        remoteVolumeProvider = null
        DjEngine.release()
        session.release()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
