package com.aidj.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.audiofx.DynamicsProcessing
import android.os.Build
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs
import kotlin.math.min

enum class DvcStatus {
    OFF, UNSUPPORTED_API, BT_ABSVOL_BLOCKED, WAITING_SESSION, ATTACH_FAILED, FLAT_BYPASS, ACTIVE
}

@Immutable
data class DvcTelemetry(
    val status: DvcStatus = DvcStatus.OFF,
    val activeHeadroomDb: Float = 0f,
    val targetHeadroomDb: Float = 0f,
    val sysVolDb: Float = 0f,
    val volStep: Int = 0,
    val volMax: Int = 15,
    val btAbsVolDisabledProp: Boolean? = null,
    val sessionId: Int = 0,
    val usingAAudio: Boolean = true,
    val errorNote: String = ""
)

object DvcManager {
    private val lock = Any()
    private var appCtx: Context? = null
    private var audioManager: AudioManager? = null
    private var receiverRegistered = false

    private val laneSessions = intArrayOf(0, 0)
    private val effects = HashMap<Int, DynamicsProcessing>()
    private var usingAAudio = true
    private var route = AudioOutputRoute.SPEAKER
    private var deviceType = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
    private var lastVolStep = -1
    private var lastAppliedGainDb = Float.NaN
    private var lastAttachError = ""

    @Volatile var activeHeadroomDb: Float = 0f
        private set
    @Volatile var version: Long = 1L
        private set

    private val _telemetry = MutableStateFlow(DvcTelemetry())
    val telemetry = _telemetry.asStateFlow()

    private val volReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            recompute()
        }
    }

    fun init(ctx: Context) {
        synchronized(lock) {
            if (appCtx != null) return
            val app = ctx.applicationContext
            appCtx = app
            audioManager = app.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            if (!receiverRegistered) {
                receiverRegistered = true
                val f = IntentFilter().apply {
                    addAction("android.media.VOLUME_CHANGED_ACTION")
                    addAction("android.media.STREAM_MUTE_CHANGED_ACTION")
                }
                runCatching {
                    if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(volReceiver, f, Context.RECEIVER_EXPORTED)
                    else @Suppress("DEPRECATION") app.registerReceiver(volReceiver, f)
                }
            }
        }
        recompute()
    }

    fun onRouteChanged(newRoute: AudioOutputRoute, newDevType: Int, @Suppress("UNUSED_PARAMETER") devName: String) {
        synchronized(lock) {
            route = newRoute
            deviceType = newDevType
        }
        recompute()
    }

    fun onEqConfigChanged(@Suppress("UNUSED_PARAMETER") cfg: EqConfig) = recompute()

    fun pollVolumeIfChanged() {
        val am = audioManager ?: return
        if (!EqStore.config.value.dvcEnabled) return
        val cur = runCatching { am.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(lastVolStep)
        if (cur != lastVolStep) recompute()
    }

    fun onSessionReady(lane: Int, sessionId: Int, isAAudio: Boolean) {
        if (sessionId <= 0) return
        synchronized(lock) {
            usingAAudio = isAAudio
            if (isAAudio) {
                laneSessions[0] = sessionId
                laneSessions[1] = sessionId
            } else {
                laneSessions[lane.coerceIn(0, 1)] = sessionId
            }
            lastAttachError = ""
            syncEffectsLocked(EqStore.config.value.dvcEnabled)
        }
        recompute()
    }

    fun releaseAllSessions() {
        synchronized(lock) {
            laneSessions[0] = 0
            laneSessions[1] = 0
            releaseEffectsLocked()
            lastAppliedGainDb = Float.NaN
            lastAttachError = ""
            updateActiveHeadroomLocked(0f)
        }
        recompute()
    }

    private fun releaseEffectsLocked() {
        effects.values.forEach { dp -> runCatching { dp.enabled = false; dp.release() } }
        effects.clear()
    }

    private fun syncEffectsLocked(wantEnabled: Boolean) {
        if (!wantEnabled || Build.VERSION.SDK_INT < 28) {
            releaseEffectsLocked()
            return
        }
        val wanted = LinkedHashSet<Int>()
        for (sid in laneSessions) if (sid > 0) wanted.add(sid)

        val it = effects.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            if (e.key !in wanted) {
                runCatching { e.value.enabled = false; e.value.release() }
                it.remove()
            }
        }
        for (sid in wanted) {
            if (sid !in effects) {
                attachEffectLocked(sid)?.let { effects[sid] = it }
            }
        }
    }

    private fun attachEffectLocked(sessionId: Int): DynamicsProcessing? {
        if (Build.VERSION.SDK_INT < 28 || sessionId <= 0) return null
        return runCatching {
            val cfg = DynamicsProcessing.Config.Builder(
                DynamicsProcessing.VARIANT_FAVOR_TIME_RESOLUTION,
                2,
                false, 0,
                false, 0,
                false, 0,
                false
            ).build()
            DynamicsProcessing(0, sessionId, cfg).apply {
                setInputGainAllChannelsTo(0f)
                enabled = true
            }
        }.onFailure { err ->
            lastAttachError = err.message?.take(80) ?: err.javaClass.simpleName
        }.getOrNull()
    }

    private fun readBtDisableAbsVolProp(): Boolean? {
        val raw = runCatching {
            val cls = Class.forName("android.os.SystemProperties")
            val m = cls.getMethod("get", String::class.java, String::class.java)
            (m.invoke(null, "persist.bluetooth.disableabsvol", "") as? String)?.trim().orEmpty()
        }.getOrDefault("")
        return when (raw.lowercase()) {
            "true", "1" -> true
            "false", "0" -> false
            else -> null
        }
    }

    private fun computeSysVolDbLocked(am: AudioManager?, step: Int, maxStep: Int): Float {
        if (step <= 0) return -60f
        if (step >= maxStep) return 0f
        if (am != null && Build.VERSION.SDK_INT >= 28) {
            val dev = when {
                deviceType > 0 -> deviceType
                route == AudioOutputRoute.BLUETOOTH -> AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                route == AudioOutputRoute.WIRED -> AudioDeviceInfo.TYPE_WIRED_HEADPHONES
                else -> AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
            }
            val db = runCatching { am.getStreamVolumeDb(AudioManager.STREAM_MUSIC, step, dev) }.getOrNull()
            if (db != null && db.isFinite() && db < -0.1f) return db.coerceIn(-60f, 0f)
            val fbDev = if (route == AudioOutputRoute.BLUETOOTH) AudioDeviceInfo.TYPE_BLUETOOTH_A2DP else AudioDeviceInfo.TYPE_WIRED_HEADPHONES
            val fb = runCatching { am.getStreamVolumeDb(AudioManager.STREAM_MUSIC, step, fbDev) }.getOrNull()
            if (fb != null && fb.isFinite() && fb < -0.1f) return fb.coerceIn(-60f, 0f)
        }
        return (-42f * (1f - step.toFloat() / maxStep.coerceAtLeast(1))).coerceIn(-60f, 0f)
    }

    private fun updateActiveHeadroomLocked(nextDb: Float) {
        if (abs(nextDb - activeHeadroomDb) >= 0.05f) {
            activeHeadroomDb = nextDb
            version++
        }
    }

    fun recompute() {
        val cfg = EqStore.config.value
        val sr = AudioSpectrumBus.sampleRate.coerceAtLeast(8000)
        val targetH = if (cfg.dvcEnabled) DspEqualizerProcessor.computeNeededDvcHeadroomDb(cfg, sr) else 0f

        synchronized(lock) {
            val am = audioManager
            val maxVol = am?.let { runCatching { it.getStreamMaxVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(15) }?.coerceAtLeast(1) ?: 15
            val curVol = am?.let { runCatching { it.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(maxVol) }?.coerceIn(0, maxVol) ?: maxVol
            lastVolStep = curVol
            val sysDb = computeSysVolDbLocked(am, curVol, maxVol)
            val btProp = if (route == AudioOutputRoute.BLUETOOTH) readBtDisableAbsVolProp() else null

            if (!cfg.dvcEnabled) {
                releaseEffectsLocked()
                lastAppliedGainDb = Float.NaN
                updateActiveHeadroomLocked(0f)
                _telemetry.value = DvcTelemetry(DvcStatus.OFF, 0f, 0f, sysDb, curVol, maxVol, btProp, 0, usingAAudio)
                return
            }

            if (Build.VERSION.SDK_INT < 28) {
                releaseEffectsLocked()
                updateActiveHeadroomLocked(0f)
                _telemetry.value = DvcTelemetry(DvcStatus.UNSUPPORTED_API, 0f, targetH, sysDb, curVol, maxVol, btProp, 0, usingAAudio)
                return
            }

            if (route == AudioOutputRoute.BLUETOOTH && cfg.dvcNoBtAbsVol && btProp == false) {
                applyGainToEffectsLocked(0f)
                updateActiveHeadroomLocked(0f)
                val sid = laneSessions.firstOrNull { it > 0 } ?: 0
                _telemetry.value = DvcTelemetry(DvcStatus.BT_ABSVOL_BLOCKED, 0f, targetH, sysDb, curVol, maxVol, btProp, sid, usingAAudio)
                return
            }

            syncEffectsLocked(true)
            val primarySid = laneSessions.firstOrNull { it > 0 } ?: 0
            if (primarySid <= 0) {
                updateActiveHeadroomLocked(0f)
                _telemetry.value = DvcTelemetry(DvcStatus.WAITING_SESSION, 0f, targetH, sysDb, curVol, maxVol, btProp, 0, usingAAudio)
                return
            }

            if (effects.isEmpty()) {
                updateActiveHeadroomLocked(0f)
                _telemetry.value = DvcTelemetry(DvcStatus.ATTACH_FAILED, 0f, targetH, sysDb, curVol, maxVol, btProp, primarySid, usingAAudio, lastAttachError)
                return
            }

            if (targetH < 0.1f) {
                applyGainToEffectsLocked(0f)
                updateActiveHeadroomLocked(0f)
                _telemetry.value = DvcTelemetry(DvcStatus.FLAT_BYPASS, 0f, 0f, sysDb, curVol, maxVol, btProp, primarySid, usingAAudio)
                return
            }

            val availDb = (-sysDb - 0.5f).coerceAtLeast(0f)
            val rawApplied = min(targetH, availDb).coerceIn(0f, 15f)
            val quantized = (rawApplied * 4f).toInt() / 4f
            val ok = applyGainToEffectsLocked(quantized)
            val finalH = if (ok) quantized else 0f
            updateActiveHeadroomLocked(finalH)
            _telemetry.value = DvcTelemetry(
                status = if (ok) DvcStatus.ACTIVE else DvcStatus.ATTACH_FAILED,
                activeHeadroomDb = finalH,
                targetHeadroomDb = targetH,
                sysVolDb = sysDb,
                volStep = curVol,
                volMax = maxVol,
                btAbsVolDisabledProp = btProp,
                sessionId = primarySid,
                usingAAudio = usingAAudio,
                errorNote = if (ok) "" else lastAttachError
            )
        }
    }

    private fun applyGainToEffectsLocked(gainDb: Float): Boolean {
        if (effects.isEmpty()) return false
        if (lastAppliedGainDb.isFinite() && abs(lastAppliedGainDb - gainDb) < 0.05f) return true
        var anyOk = false
        for (dp in effects.values) {
            val res = runCatching {
                dp.setInputGainAllChannelsTo(gainDb)
                if (!dp.enabled) dp.enabled = true
                true
            }.onFailure { err ->
                lastAttachError = err.message?.take(80) ?: err.javaClass.simpleName
            }.getOrDefault(false)
            if (res) anyOk = true
        }
        if (anyOk) lastAppliedGainDb = gainDb
        return anyOk
    }
}
