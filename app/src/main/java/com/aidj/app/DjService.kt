package com.aidj.app

import android.app.*
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder
import kotlinx.coroutines.*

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
            if (action == ACT_SYNC && !running &&
                !DjEngine.state.value.isPlaying &&
                !PhoneConnectManager.state.value.serverRunning &&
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
    private var lastMetaTrackId: Long = Long.MIN_VALUE
    private var lastMetaTitle: String = ""
    private var lastMetaArtist: String = ""
    private var lastMetaDurMs: Long = -1L
    private var lastMetaArt: Bitmap? = null
    private var lastNotifPlaying: Boolean? = null
    private var lastNotifTitle: String = ""
    private var lastNotifSubtitle: String = ""
    private var lastNotifOngoing: Boolean? = null
    private var lastNotifArt: Bitmap? = null
    private var inForeground: Boolean = false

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
                    if (!PhoneConnectManager.state.value.serverRunning && !JamManager.state.value.isActive && inForeground) {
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
        val st = DjEngine.state.value
        val art = st.current?.let { ArtworkLoader.getCached(it.id)?.let { v -> (v.notifBitmap ?: v.coverBitmap)?.takeUnless { b -> b.isRecycled } } }
        startFg(buildNotif(st, art))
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

    private fun updateNotification() {
        val st = DjEngine.state.value
        val t = st.current
        val cachedVis = t?.let { ArtworkLoader.getCached(it.id) }
        val art = (cachedVis?.notifBitmap ?: cachedVis?.coverBitmap)?.takeUnless { it.isRecycled }
        applyMetadataAndNotify(st, t, art)

        if (t != null && cachedVis == null && loadingArtId != t.id) {
            loadingArtId = t.id
            artJob?.cancel()
            artJob = serviceScope.launch {
                val loaded = runCatching { ArtworkLoader.load(this@DjService, t) }.getOrNull()
                if (loadingArtId == t.id) loadingArtId = -1L
                val curSt = DjEngine.state.value
                if (curSt.current?.id == t.id) {
                    val bmp = (loaded?.notifBitmap ?: loaded?.coverBitmap)?.takeUnless { it.isRecycled }
                    applyMetadataAndNotify(curSt, t, bmp)
                }
            }
        }
    }

    private fun applyMetadataAndNotify(st: DjUiState, t: Track?, art: Bitmap?) {
        val safeArt = art?.takeUnless { it.isRecycled }
        if (t != null) {
            val metaChanged = t.id != lastMetaTrackId ||
                t.title != lastMetaTitle ||
                t.artist != lastMetaArtist ||
                t.durationMs != lastMetaDurMs ||
                safeArt !== lastMetaArt
            if (metaChanged) {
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
        val pbState = if (st.isPlaying) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED
        val speed = if (st.isPlaying) 1f else 0f
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
                        PlaybackState.ACTION_STOP or PlaybackState.ACTION_SKIP_TO_NEXT or
                        PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_SEEK_TO
                )
                .setState(pbState, DjEngine.currentPositionMs(), speed)
                .build()
        )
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
            val notif = buildNotif(st, safeArt)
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

    private fun buildNotif(st: DjUiState, art: Bitmap?): Notification {
        val openPi = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val playIcon = if (st.isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
        val conn = PhoneConnectManager.state.value
        val jam = JamManager.state.value
        val subtitle = when {
            jam.isActive && st.isPlaying -> "Jam (${jam.memberCount}) · ${st.current?.artist ?: st.status}"
            jam.isActive -> if (jam.isHost) (if (AppStrings.current().isEn) "Jam Host (${jam.memberCount})" else "Jam Хост (${jam.memberCount})") else "Jam · ${jam.hostName}"
            st.isPlaying -> st.current?.artist ?: st.status
            conn.serverRunning -> "PC Wi-Fi · ${conn.localIp}:${PhoneConnectManager.PHONE_HTTP_PORT}"
            else -> st.current?.artist ?: st.status
        }
        val b = Notification.Builder(this, CH_ID)
            .setSmallIcon(R.drawable.ic_notif_dj)
            .setContentTitle(st.current?.title ?: "Resona")
            .setContentText(subtitle)
            .setContentIntent(openPi)
            .setOngoing(st.isPlaying || conn.serverRunning || jam.isActive)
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
        DjEngine.release()
        session.release()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
