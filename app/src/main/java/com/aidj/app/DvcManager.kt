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
    val activeTotalCeilDb: Float = 0f,
    val targetHeadroomDb: Float = 0f,
    val sysVolDb: Float = 0f,
    val maxVolDb: Float = 0f,
    val effVolDb: Float = 0f,
    val usedRealVolDb: Boolean = false,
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
    @Volatile var activeTotalCeilDb: Float = 0f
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
            updateParamsLocked(active = false, gainDb = 0f, headroomDb = 0f, totalCeilDb = 0f)
            _telemetry.value = _telemetry.value.copy(
                status = DvcStatus.OFF,
                activeGainDb = 0f,
                activeHeadroomDb = 0f,
                activeTotalCeilDb = 0f
            )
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

    private data class VolQuery(val rawDb: Float, val maxDb: Float, val effRelDb: Float, val usedReal: Boolean)

    private fun computeVolDbLocked(am: AudioManager?, step: Int, maxStep: Int): VolQuery {
        val safeMax = maxStep.coerceAtLeast(1)
        val frac = (step.toFloat() / safeMax).coerceIn(0f, 1f)
        // Realistic AOSP-like logarithmic fallback curve ONLY if getStreamVolumeDb is unavailable
        val fallbackDb = if (step <= 0) -60f else (-42f * (1f - frac).pow(1.45f)).coerceIn(-60f, 0f)
        if (step <= 0) return VolQuery(-60f, 0f, -60f, false)

        var rawDb = fallbackDb
        var maxDb = 0f
        var gotReal = false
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
            if (dStep != null) {
                rawDb = dStep.coerceIn(-60f, 0f)
                if (step >= safeMax || dStep < dMax - 0.05f) gotReal = true
            }
        }
        if (step >= safeMax) return VolQuery(rawDb, maxDb, 0f, gotReal)
        val relSysDb = if (gotReal) (rawDb - maxDb).coerceIn(-60f, 0f) else fallbackDb
        return VolQuery(rawDb, maxDb, relSysDb, gotReal)
    }

    private fun updateParamsLocked(active: Boolean, gainDb: Float, headroomDb: Float, totalCeilDb: Float) {
        // DVC boost now runs inside 64-bit DspEqualizerProcessor; C++ keeps unity gain + passive safe float ceiling
        val totalLin = if (active) 10.0.pow(totalCeilDb.toDouble() / 20.0).toFloat().coerceIn(1.0f, 12.0f) else 1.0f
        if (NativeAAudio.loaded) runCatching { NativeAAudio.setDvcParams(1.0f, totalLin) }
        val changed = (active != isDvcActive) ||
            abs(gainDb - activeGainDb) >= 0.05f ||
            abs(headroomDb - activeHeadroomDb) >= 0.05f ||
            abs(totalCeilDb - activeTotalCeilDb) >= 0.05f
        isDvcActive = active
        activeGainDb = gainDb
        activeHeadroomDb = headroomDb
        activeTotalCeilDb = totalCeilDb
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
            val vq = computeVolDbLocked(am, curVol, maxVol)
            val btProp = if (route == AudioOutputRoute.BLUETOOTH) readBtDisableAbsVolProp() else null

            if (!cfg.dvcEnabled) {
                updateParamsLocked(false, 0f, 0f, 0f)
                _telemetry.value = DvcTelemetry(
                    DvcStatus.OFF, 0f, 0f, 0f, 0f, vq.rawDb, vq.maxDb, vq.effRelDb, vq.usedReal,
                    curVol, maxVol, btProp, usingAAudio, outputIsFloat, outputIsExclusive
                )
                return
            }

            if (!outputIsFloat || outputIsExclusive) {
                updateParamsLocked(false, 0f, 0f, 0f)
                _telemetry.value = DvcTelemetry(
                    DvcStatus.NOT_FLOAT_SHARED, 0f, 0f, 0f, needH, vq.rawDb, vq.maxDb, vq.effRelDb, vq.usedReal,
                    curVol, maxVol, btProp, usingAAudio, outputIsFloat, outputIsExclusive
                )
                return
            }

            if (route == AudioOutputRoute.BLUETOOTH && cfg.dvcNoBtAbsVol && btProp == false) {
                updateParamsLocked(false, 0f, 0f, 0f)
                _telemetry.value = DvcTelemetry(
                    DvcStatus.BT_ABSVOL_BLOCKED, 0f, 0f, 0f, needH, vq.rawDb, vq.maxDb, vq.effRelDb, vq.usedReal,
                    curVol, maxVol, btProp, usingAAudio, outputIsFloat, outputIsExclusive
                )
                return
            }

            // Full safe float ceiling before AudioFlinger attenuates by effRelDb and converts to 16-bit
            val availDb = (-vq.effRelDb - 0.6f).coerceIn(0f, 18f)
            val frac = curVol.toFloat() / maxVol.coerceAtLeast(1)
            // Priority #1: reserve headroom for EQ peaks so bass/highs never clip
            val eqReserve = min(needH, availDb)
            val spareForBoost = (availDb - eqReserve).coerceAtLeast(0f)
            // Priority #2: clean loudness boost up to user's target (tapers naturally near 100% via spareForBoost)
            val lowRamp = if (curVol <= 0) 0f else (frac / 0.15f).coerceIn(0.40f, 1.0f)
            val rawGain = min(cfg.dvcBoostMode.boostDb * lowRamp, spareForBoost).coerceIn(0f, 6f)
            val gainDb = (rawGain * 4f).toInt() / 4f
            val remHeadroom = (availDb - gainDb).coerceIn(0f, 16f)
            val headroomDb = (remHeadroom * 4f).toInt() / 4f

            updateParamsLocked(true, gainDb, headroomDb, availDb)
            _telemetry.value = DvcTelemetry(
                status = DvcStatus.ACTIVE,
                activeGainDb = gainDb,
                activeHeadroomDb = headroomDb,
                activeTotalCeilDb = availDb,
                targetHeadroomDb = needH,
                sysVolDb = vq.rawDb,
                maxVolDb = vq.maxDb,
                effVolDb = vq.effRelDb,
                usedRealVolDb = vq.usedReal,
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
