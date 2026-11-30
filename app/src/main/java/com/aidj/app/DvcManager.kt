package com.aidj.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

enum class DvcStatus {
    OFF, BT_ABSVOL_BLOCKED, NOT_FLOAT_SHARED, ACTIVE
}

@Immutable
data class DvcTelemetry(
    val status: DvcStatus = DvcStatus.OFF,
    val activeGainDb: Float = 0f,
    val activeHeadroomDb: Float = 0f,
    val targetHeadroomDb: Float = 0f,
    val sysVolDb: Float = 0f,
    val maxVolDb: Float = 0f,
    val effVolDb: Float = 0f,
    val volStep: Int = 0,
    val volMax: Int = 15,
    val btAbsVolDisabledProp: Boolean? = null,
    val usingAAudio: Boolean = true,
    val isFloat: Boolean = true,
    val isExclusive: Boolean = false
)

object DvcManager {
    private val lock = Any()
    private var appCtx: Context? = null
    private var audioManager: AudioManager? = null
    private var receiverRegistered = false

    private var usingAAudio = true
    private var outputIsFloat = true
    private var outputIsExclusive = false
    private var route = AudioOutputRoute.SPEAKER
    private var deviceType = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
    private var lastVolStep = -1

    @Volatile var activeGainDb: Float = 0f
        private set
    @Volatile var activeHeadroomDb: Float = 0f
        private set
    @Volatile var isDvcActive: Boolean = false
        private set
    @Volatile var usingAAudioFlag: Boolean = true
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

    fun onOutputCapsChanged(isAAudio: Boolean, isFloat: Boolean, isExclusive: Boolean) {
        synchronized(lock) {
            usingAAudio = isAAudio
            usingAAudioFlag = isAAudio
            outputIsFloat = isFloat
            outputIsExclusive = isExclusive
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

    fun releaseAllSessions() {
        synchronized(lock) {
            updateParamsLocked(active = false, gainDb = 0f, headroomDb = 0f)
            _telemetry.value = _telemetry.value.copy(status = DvcStatus.OFF, activeGainDb = 0f, activeHeadroomDb = 0f)
        }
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

    private fun queryDevDb(am: AudioManager, step: Int, dev: Int): Float? =
        runCatching { am.getStreamVolumeDb(AudioManager.STREAM_MUSIC, step, dev) }
            .getOrNull()?.takeIf { it.isFinite() }

    /** Returns Triple(rawStepDb, rawMaxDb, safeEffectiveRelDb <= 0) */
    private fun computeVolDbLocked(am: AudioManager?, step: Int, maxStep: Int): Triple<Float, Float, Float> {
        val safeMax = maxStep.coerceAtLeast(1)
        val frac = (step.toFloat() / safeMax).coerceIn(0f, 1f)
        val safeCurveDb = if (step <= 0) -60f else (-(1f - frac) * 30f).coerceIn(-60f, 0f)
        if (step <= 0) return Triple(-60f, 0f, -60f)

        var rawDb = safeCurveDb
        var maxDb = 0f
        if (am != null && Build.VERSION.SDK_INT >= 28) {
            val dev = when {
                deviceType > 0 -> deviceType
                route == AudioOutputRoute.BLUETOOTH -> AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                route == AudioOutputRoute.WIRED -> AudioDeviceInfo.TYPE_WIRED_HEADPHONES
                else -> AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
            }
            val fbDev = if (route == AudioOutputRoute.BLUETOOTH) AudioDeviceInfo.TYPE_BLUETOOTH_A2DP else AudioDeviceInfo.TYPE_WIRED_HEADPHONES
            val dStep = queryDevDb(am, step, dev) ?: queryDevDb(am, step, fbDev)
            val dMax = queryDevDb(am, safeMax, dev) ?: queryDevDb(am, safeMax, fbDev) ?: 0f
            maxDb = dMax.coerceIn(-24f, 0f)
            if (dStep != null) rawDb = dStep.coerceIn(-60f, 0f)
        }
        if (step >= safeMax) return Triple(rawDb, maxDb, 0f)
        val relSysDb = (rawDb - maxDb).coerceIn(-60f, 0f)
        // Take the LESS negative (more conservative) attenuation so AudioFlinger never hard-clips
        val effDb = max(relSysDb, safeCurveDb).coerceIn(-60f, 0f)
        return Triple(rawDb, maxDb, effDb)
    }

    private fun updateParamsLocked(active: Boolean, gainDb: Float, headroomDb: Float) {
        val gLin = 10.0.pow(gainDb.toDouble() / 20.0).toFloat().coerceIn(1.0f, 4.0f)
        val totalLin = 10.0.pow((gainDb + headroomDb).toDouble() / 20.0).toFloat().coerceIn(1.0f, 12.0f)
        if (NativeAAudio.loaded) runCatching { NativeAAudio.setDvcParams(gLin, totalLin) }
        val changed = (active != isDvcActive) ||
            abs(gainDb - activeGainDb) >= 0.05f ||
            abs(headroomDb - activeHeadroomDb) >= 0.05f
        isDvcActive = active
        activeGainDb = gainDb
        activeHeadroomDb = headroomDb
        if (changed) version++
    }

    fun recompute() {
        val cfg = EqStore.config.value
        val sr = AudioSpectrumBus.sampleRate.coerceAtLeast(8000)
        val needH = if (cfg.dvcEnabled) DspEqualizerProcessor.computeNeededDvcHeadroomDb(cfg, sr) else 0f

        synchronized(lock) {
            val am = audioManager
            val maxVol = am?.let { runCatching { it.getStreamMaxVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(15) }?.coerceAtLeast(1) ?: 15
            val curVol = am?.let { runCatching { it.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(maxVol) }?.coerceIn(0, maxVol) ?: maxVol
            lastVolStep = curVol
            val (sysDb, maxDb, effDb) = computeVolDbLocked(am, curVol, maxVol)
            val btProp = if (route == AudioOutputRoute.BLUETOOTH) readBtDisableAbsVolProp() else null

            if (!cfg.dvcEnabled) {
                updateParamsLocked(false, 0f, 0f)
                _telemetry.value = DvcTelemetry(DvcStatus.OFF, 0f, 0f, 0f, sysDb, maxDb, effDb, curVol, maxVol, btProp, usingAAudio, outputIsFloat, outputIsExclusive)
                return
            }

            if (!outputIsFloat || outputIsExclusive) {
                updateParamsLocked(false, 0f, 0f)
                _telemetry.value = DvcTelemetry(DvcStatus.NOT_FLOAT_SHARED, 0f, 0f, needH, sysDb, maxDb, effDb, curVol, maxVol, btProp, usingAAudio, outputIsFloat, outputIsExclusive)
                return
            }

            if (route == AudioOutputRoute.BLUETOOTH && cfg.dvcNoBtAbsVol && btProp == false) {
                updateParamsLocked(false, 0f, 0f)
                _telemetry.value = DvcTelemetry(DvcStatus.BT_ABSVOL_BLOCKED, 0f, 0f, needH, sysDb, maxDb, effDb, curVol, maxVol, btProp, usingAAudio, outputIsFloat, outputIsExclusive)
                return
            }

            val availDb = (-effDb - 1.8f).coerceAtLeast(0f)
            val frac = curVol.toFloat() / maxVol.coerceAtLeast(1)
            // Priority #1: reserve headroom for EQ peaks so bass never clips
            val eqReserve = min(needH, availDb)
            val spareForBoost = (availDb - eqReserve).coerceAtLeast(0f)
            // Priority #2: smooth monotonic loudness boost that tapers cleanly to 0 dB toward 100%
            val lowRamp = if (curVol <= 0) 0f else (frac / 0.20f).coerceIn(0.35f, 1.0f)
            val upperTaper = ((1f - frac) / 0.42f).coerceIn(0f, 1f)
            val rawGain = min(cfg.dvcBoostMode.boostDb * lowRamp * upperTaper, spareForBoost).coerceIn(0f, 6f)
            val gainDb = (rawGain * 4f).toInt() / 4f
            val remHeadroom = min((availDb - gainDb).coerceAtLeast(0f), 14f)
            val headroomDb = (remHeadroom * 4f).toInt() / 4f

            updateParamsLocked(true, gainDb, headroomDb)
            _telemetry.value = DvcTelemetry(
                status = DvcStatus.ACTIVE,
                activeGainDb = gainDb,
                activeHeadroomDb = headroomDb,
                targetHeadroomDb = needH,
                sysVolDb = sysDb,
                maxVolDb = maxDb,
                effVolDb = effDb,
                volStep = curVol,
                volMax = maxVol,
                btAbsVolDisabledProp = btProp,
                usingAAudio = usingAAudio,
                isFloat = outputIsFloat,
                isExclusive = outputIsExclusive
            )
        }
    }
}
