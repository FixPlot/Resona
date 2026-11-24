package com.aidj.app

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder

class DjService : Service() {
    companion object {
        const val CH_ID = "ai_dj_channel"
        const val ACT_TOGGLE = "com.aidj.TOGGLE"
        const val ACT_MIX = "com.aidj.MIX"
        const val ACT_NEXT = "com.aidj.NEXT"
        const val ACT_PREV = "com.aidj.PREV"
        const val ACT_VIBE = "com.aidj.VIBE"
        const val ACT_STOP = "com.aidj.STOP"

        fun send(ctx: Context, action: String) {
            val i = Intent(ctx, DjService::class.java).setAction(action)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }
    }

    private lateinit var session: MediaSession

    override fun onCreate() {
        super.onCreate()
        DjEngine.init(this)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_ID, "AI DJ Playback", NotificationManager.IMPORTANCE_LOW))

        session = MediaSession(this, "AIDJSession").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = DjEngine.togglePlay(this@DjService)
                override fun onPause() = DjEngine.pause()
                override fun onSkipToNext() = DjEngine.nextQuick()
                override fun onSkipToPrevious() = DjEngine.previousQuick(false)
            })
            isActive = true
        }
        DjEngine.onStateChanged = { updateNotification() }
        startFg(buildNotif())
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACT_TOGGLE -> DjEngine.togglePlay(this)
            ACT_MIX -> DjEngine.mixNow(false)
            ACT_PREV -> DjEngine.previousQuick(false)
            ACT_NEXT -> DjEngine.nextQuick()
            ACT_VIBE -> DjEngine.mixNow(true)
            ACT_STOP -> { DjEngine.pause(); stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return START_NOT_STICKY }
        }
        updateNotification()
        return START_STICKY
    }

    private fun startFg(n: Notification) {
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        else startForeground(1, n)
    }

    private fun updateNotification() {
        val st = DjEngine.state.value
        val t = st.current
        if (t != null) {
            session.setMetadata(
                MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, t.title)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, t.artist)
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, t.durationMs)
                    .build()
            )
        }
        val pbState = if (st.isPlaying) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS)
                .setState(pbState, DjEngine.playbackPosMs.value, 1f)
                .build()
        )
        getSystemService(NotificationManager::class.java).notify(1, buildNotif())
    }

    private fun pi(action: String, code: Int) = PendingIntent.getService(
        this, code, Intent(this, DjService::class.java).setAction(action),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun buildNotif(): Notification {
        val st = DjEngine.state.value
        val openPi = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val playIcon = if (st.isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
        return Notification.Builder(this, CH_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(st.current?.title ?: "AI DJ")
            .setContentText(st.current?.artist ?: st.status)
            .setContentIntent(openPi)
            .setOngoing(st.isPlaying)
            .addAction(Notification.Action.Builder(playIcon, "Play/Pause", pi(ACT_TOGGLE, 1)).build())
            .addAction(Notification.Action.Builder(android.R.drawable.ic_media_next, "Mix", pi(ACT_NEXT, 2)).build())
            .addAction(Notification.Action.Builder(android.R.drawable.ic_menu_close_clear_cancel, "Stop", pi(ACT_STOP, 3)).build())
            .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0, 1))
            .build()
    }

    override fun onDestroy() {
        DjEngine.onStateChanged = null
        DjEngine.release()
        session.release()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
