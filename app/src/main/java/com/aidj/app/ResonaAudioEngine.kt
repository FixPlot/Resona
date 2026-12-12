package com.aidj.app

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.os.Process
import java.nio.ByteBuffer
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

object NativeAudioEngine {
    @Volatile var loaded: Boolean = false
        private set

    init {
        loaded = runCatching {
            System.loadLibrary("resona_audio")
            true
        }.getOrDefault(false)
    }

    external fun openLane(
        lane: Int, driverMode: Int, inRate: Int, outRate: Int, inCh: Int,
        fxBypass: Boolean, exclusive: Boolean, highSinc: Boolean, bufMs: Int, burstMult: Int
    ): Long
    external fun startLane(handle: Long): Boolean
    external fun pauseLane(handle: Long)
    external fun flushLane(handle: Long)
    external fun closeLane(handle: Long)
    external fun setLaneVolume(handle: Long, vol: Float)
    external fun setLaneLufsGain(handle: Long, gain: Float)
    external fun setLaneSpeed(handle: Long, speed: Float)
    external fun setLaneFx(
        lane: Int, bass: Float, mid: Float, high: Float, hpfHz: Float, lpfHz: Float,
        dry: Float, echoSend: Float, echoWet: Float, echoDelayMs: Float, echoFb: Float,
        filterQ: Float, vocalDuck: Float
    )
    external fun resetLaneFx(lane: Int)
    external fun triggerLaneBrake(lane: Int, durationMs: Int)
    external fun getFreeInputFrames(handle: Long): Int
    external fun writePcmBuffer(handle: Long, directBuf: ByteBuffer, byteOffset: Int, frames: Int, encId: Int): Int
    external fun writePcmBytes(handle: Long, data: ByteArray, byteOffset: Int, frames: Int, encId: Int): Int
    external fun getBufferedInputFrames(handle: Long): Long
    external fun getQueuedInputFrames(handle: Long): Long
    external fun getHwLatencyMs(): Int
    external fun getActualSampleRate(): Int
    external fun getSessionId(): Int
    external fun isFloatOutput(): Boolean
    external fun isExclusive(): Boolean
    external fun isResampling(handle: Long): Boolean
    external fun reopenIfDisconnected(handle: Long): Boolean
    external fun setPreferredDevice(deviceId: Int, allowExclusive: Boolean, forceReopen: Boolean): Boolean
    external fun getActiveDeviceId(): Int
    external fun hasActivePlayingLane(): Boolean
    external fun configureExternalOutput(sr: Int, isFlt: Boolean)
    external fun setExternalHwLatencyMs(ms: Int)
    external fun renderOutputFloats(dst: FloatArray, frames: Int): Int
    external fun renderOutputShorts(dst: ShortArray, frames: Int): Int
    external fun updateMasterDsp(
        eqOn: Boolean, toneOn: Boolean, limOn: Boolean, compOn: Boolean, ditherOn: Boolean,
        filterMode: Int, autoPreampMode: Int, limCeil: Float, preampDb: Float,
        bassDb: Float, bassFreq: Float, bassQ: Float, trebleDb: Float, trebleFreq: Float, trebleQ: Float,
        stereoWidth: Float, balance: Float, outBoostDb: Float,
        compAtt: Float, compRel: Float, compRatio: Float, compFreq: Float, compThresh: Float, compMakeup: Float,
        bFreqs: FloatArray, bGains: FloatArray, bQs: FloatArray, bTypes: IntArray, bChans: IntArray
    )
    external fun setSpectrumEnabled(enabled: Boolean)
    external fun readSpectrumSamples(dst: FloatArray, maxCount: Int): Int
    external fun setDvcHeadroomDb(headroomDb: Float)
    external fun getTelemetry(out4: FloatArray)
}

class DeckFxBridge(val lane: Int) {
    private var _bass = 1.0f
    private var _mid = 1.0f
    private var _high = 1.0f
    private var _hpf = 20.0f
    private var _lpf = 20000.0f
    private var _dry = 1.0f
    private var _echoSend = 0.0f
    private var _echoWet = 0.0f
    private var _echoDelay = 250.0f
    private var _echoFb = 0.40f
    private var _filterQ = 0.7071f
    private var _vocalDuck = 0.0f
    private var batchDepth = 0
    private var dirty = false

    var bassGain: Float get() = _bass; set(v) { if (_bass != v) { _bass = v; push() } }
    var midGain: Float get() = _mid; set(v) { if (_mid != v) { _mid = v; push() } }
    var highGain: Float get() = _high; set(v) { if (_high != v) { _high = v; push() } }
    var hpfFreqHz: Float get() = _hpf; set(v) { if (_hpf != v) { _hpf = v; push() } }
    var lpfFreqHz: Float get() = _lpf; set(v) { if (_lpf != v) { _lpf = v; push() } }
    var dryGain: Float get() = _dry; set(v) { if (_dry != v) { _dry = v; push() } }
    var echoSend: Float get() = _echoSend; set(v) { if (_echoSend != v) { _echoSend = v; push() } }
    var echoWet: Float get() = _echoWet; set(v) { if (_echoWet != v) { _echoWet = v; push() } }
    var echoDelayMs: Float get() = _echoDelay; set(v) { if (_echoDelay != v) { _echoDelay = v; push() } }
    var echoFeedback: Float get() = _echoFb; set(v) { if (_echoFb != v) { _echoFb = v; push() } }
    var filterQ: Float get() = _filterQ; set(v) { if (_filterQ != v) { _filterQ = v; push() } }
    var vocalDuck: Float get() = _vocalDuck; set(v) { if (_vocalDuck != v) { _vocalDuck = v; push() } }

    fun beginBatch() { batchDepth++ }

    fun endBatch() {
        if (batchDepth > 0) batchDepth--
        if (batchDepth == 0 && dirty) {
            dirty = false
            pushNow()
        }
    }

    inline fun <R> batch(block: DeckFxBridge.() -> R): R {
        beginBatch()
        return try {
            block()
        } finally {
            endBatch()
        }
    }

    private fun push() {
        if (batchDepth > 0) dirty = true else pushNow()
    }

    private fun pushNow() {
        if (NativeAudioEngine.loaded) {
            NativeAudioEngine.setLaneFx(lane, _bass, _mid, _high, _hpf, _lpf, _dry, _echoSend, _echoWet, _echoDelay, _echoFb, _filterQ, _vocalDuck)
        }
    }

    fun triggerBrake(durationMs: Int) {
        if (NativeAudioEngine.loaded) NativeAudioEngine.triggerLaneBrake(lane, durationMs)
    }

    fun resetTransition() {
        _bass = 1.0f; _mid = 1.0f; _high = 1.0f
        _hpf = 20.0f; _lpf = 20000.0f
        _dry = 1.0f; _echoSend = 0.0f; _echoWet = 0.0f; _echoFb = 0.40f
        _filterQ = 0.7071f
        _vocalDuck = 0.0f
        dirty = false
        if (NativeAudioEngine.loaded) NativeAudioEngine.resetLaneFx(lane)
    }
}

object AudioTrackRunner {
    private val lifecycleLock = Any()
    private val trackLock = Any()
    private val lock = ReentrantLock()
    private val wakeCond = lock.newCondition()
    @Volatile private var running = false
    @Volatile private var track: AudioTrack? = null
    @Volatile var sampleRate: Int = 48000
        private set
    @Volatile var isFloat: Boolean = true
        private set
    @Volatile var sessionId: Int = 0
        private set
    @Volatile private var fxBypassMode: Boolean = false
    @Volatile private var preferredDevice: android.media.AudioDeviceInfo? = null
    private var worker: Thread? = null

    fun setPreferredDevice(device: android.media.AudioDeviceInfo?) {
        preferredDevice = device
        synchronized(trackLock) {
            runCatching { track?.setPreferredDevice(device) }
        }
    }

    fun isReady(): Boolean = track != null && running && worker?.isAlive == true

    fun ensurePrepared(requestedRate: Int, fxBypass: Boolean = false) {
        val targetSr = if (requestedRate > 0) requestedRate else 48000
        synchronized(lifecycleLock) {
            if (track != null && sampleRate == targetSr && fxBypassMode == fxBypass && running && worker?.isAlive == true) {
                NativeAudioEngine.configureExternalOutput(sampleRate, isFloat)
                return
            }
            stopLocked()
            val opened = openTrack(targetSr, true, fxBypass) ?: openTrack(targetSr, false, fxBypass)
                ?: openTrack(48000, false, fxBypass) ?: return
            track = opened.first
            isFloat = opened.second
            sampleRate = opened.third
            fxBypassMode = fxBypass
            sessionId = opened.first.audioSessionId
            NativeAudioEngine.configureExternalOutput(sampleRate, isFloat)
            running = true
            worker = Thread({ loop() }, "resona-audiotrack").apply { isDaemon = true; start() }
        }
    }

    fun wake() {
        lock.withLock { wakeCond.signalAll() }
    }

    fun stopAndRelease() {
        synchronized(lifecycleLock) { stopLocked() }
    }

    private fun stopLocked() {
        running = false
        lock.withLock { wakeCond.signalAll() }
        synchronized(trackLock) { runCatching { track?.pause(); track?.flush() } }
        val t = worker; worker = null
        try { t?.join(700L) } catch (_: InterruptedException) {}
        val at = synchronized(trackLock) {
            val old = track
            track = null
            sessionId = 0
            old
        }
        runCatching { at?.stop(); at?.release() }
    }

    private fun openTrack(sr: Int, tryFloat: Boolean, fxBypass: Boolean): Triple<AudioTrack, Boolean, Int>? = runCatching {
        val enc = if (tryFloat) AudioFormat.ENCODING_PCM_FLOAT else AudioFormat.ENCODING_PCM_16BIT
        val minBytes = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_STEREO, enc)
        if (minBytes <= 0) return null
        val bytesPerFrame = if (tryFloat) 8 else 4
        val targetBytes = maxOf(minBytes * 2, (sr / 15) * bytesPerFrame)
        val at = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(if (fxBypass) AudioAttributes.USAGE_GAME else AudioAttributes.USAGE_MEDIA)
                    .setContentType(if (fxBypass) AudioAttributes.CONTENT_TYPE_UNKNOWN else AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(enc)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .setSampleRate(sr)
                    .build()
            )
            .setBufferSizeInBytes(targetBytes)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setSessionId(AudioManager.AUDIO_SESSION_ID_GENERATE)
            .build()
        if (at.state != AudioTrack.STATE_INITIALIZED) { at.release(); return null }
        preferredDevice?.let { dev -> runCatching { at.setPreferredDevice(dev) } }
        Triple(at, tryFloat, sr)
    }.getOrNull()

    private fun loop() {
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO) }
        val chunkFrames = 512
        val fBuf = FloatArray(chunkFrames * 2)
        val sBuf = ShortArray(chunkFrames * 2)
        val ts = AudioTimestamp()
        var writtenFrames = 0L
        var tsTick = 0
        var trackPlaying = false

        try {
            while (running) {
                val at = track ?: break
                if (!NativeAudioEngine.hasActivePlayingLane()) {
                    if (trackPlaying) {
                        runCatching { at.pause(); at.flush() }
                        trackPlaying = false
                        writtenFrames = 0L
                    }
                    lock.withLock {
                        if (running && !NativeAudioEngine.hasActivePlayingLane()) {
                            runCatching { wakeCond.awaitNanos(80_000_000L) }
                        }
                    }
                    continue
                }
                if (!trackPlaying) {
                    runCatching { at.play() }
                    trackPlaying = true
                }
                val sr = sampleRate
                val res = if (isFloat) {
                    NativeAudioEngine.renderOutputFloats(fBuf, chunkFrames)
                    at.write(fBuf, 0, chunkFrames * 2, AudioTrack.WRITE_BLOCKING)
                } else {
                    NativeAudioEngine.renderOutputShorts(sBuf, chunkFrames)
                    at.write(sBuf, 0, chunkFrames * 2, AudioTrack.WRITE_BLOCKING)
                }
                if (res > 0) {
                    writtenFrames += (res / 2)
                } else if (res < 0 && running) {
                    trackPlaying = false
                    writtenFrames = 0L
                    runCatching { Thread.sleep(60L) }
                    if (!running) break
                    if (res == AudioTrack.ERROR_DEAD_OBJECT || res == AudioTrack.ERROR_INVALID_OPERATION) {
                        val reopened = openTrack(sr, isFloat, fxBypassMode) ?: openTrack(48000, false, fxBypassMode)
                        var oldToRelease: AudioTrack? = null
                        var keepGoing = false
                        synchronized(trackLock) {
                            if (running && track === at) {
                                oldToRelease = at
                                if (reopened != null) {
                                    track = reopened.first
                                    isFloat = reopened.second
                                    sampleRate = reopened.third
                                    sessionId = reopened.first.audioSessionId
                                    keepGoing = true
                                } else {
                                    track = null
                                    sessionId = 0
                                }
                            }
                        }
                        if (!keepGoing) runCatching { reopened?.first?.release() }
                        else NativeAudioEngine.configureExternalOutput(sampleRate, isFloat)
                        runCatching { oldToRelease?.stop(); oldToRelease?.release() }
                        if (!keepGoing) break
                    }
                }
                if ((++tsTick and 15) == 0 && writtenFrames > 0L) {
                    if (runCatching { at.getTimestamp(ts) }.getOrDefault(false) && ts.nanoTime > 0L) {
                        val pending = (writtenFrames - ts.framePosition).coerceAtLeast(0L)
                        val ageMs = ((System.nanoTime() - ts.nanoTime) / 1_000_000.0).coerceIn(0.0, 200.0)
                        val est = ((pending * 1000.0) / sr - ageMs).toInt().coerceIn(8, 350)
                        NativeAudioEngine.setExternalHwLatencyMs(est)
                    }
                }
            }
        } finally {
            running = false
        }
    }
}

object ResonaAudioEngine {
    fun pushMasterDsp(cfg: EqConfig) {
        if (!NativeAudioEngine.loaded) return
        val count: Int
        val freqs: FloatArray; val gains: FloatArray; val qs: FloatArray
        val types: IntArray; val chans: IntArray

        if (cfg.mode == EqMode.GRAPHIC) {
            count = 10
            freqs = FloatArray(10) { EqStore.BAND_FREQS[it].toFloat() }
            gains = FloatArray(10) { cfg.bands.getOrElse(it) { 0f } }
            qs = FloatArray(10) { EqMath.GRAPHIC_PEAK_Q.toFloat() }
            types = IntArray(10) { 0 }
            chans = IntArray(10) { 0 }
        } else {
            val list = cfg.parametricBands.take(EqStore.MAX_PARAMETRIC_BANDS)
            count = list.size
            freqs = FloatArray(count) { list[it].freqHz }
            gains = FloatArray(count) { list[it].gainDb }
            qs = FloatArray(count) { list[it].q }
            types = IntArray(count) { b ->
                when (list[b].type) {
                    EqFilterType.PEAKING -> 0
                    EqFilterType.LOW_SHELF -> 1
                    EqFilterType.HIGH_SHELF -> 2
                    EqFilterType.LOW_PASS -> 3
                    EqFilterType.HIGH_PASS -> 4
                    EqFilterType.BAND_PASS -> 5
                }
            }
            chans = IntArray(count) { b ->
                when (list[b].channel) {
                    EqChannel.STEREO -> 0
                    EqChannel.LEFT -> 1
                    EqChannel.RIGHT -> 2
                }
            }
        }

        NativeAudioEngine.updateMasterDsp(
            eqOn = cfg.eqEnabled,
            toneOn = cfg.toneEnabled,
            limOn = cfg.limiter,
            compOn = cfg.compEnabled,
            ditherOn = cfg.ditherEnabled,
            filterMode = if (cfg.eqFilterMode == EqFilterMode.MATCHED_VICANEK) 1 else 0,
            autoPreampMode = when (cfg.autoPreampMode) {
                AutoPreampMode.OFF -> 0
                AutoPreampMode.HALF -> 1
                AutoPreampMode.FULL -> 2
            },
            limCeil = cfg.limiterCeiling.linear.toFloat(),
            preampDb = cfg.preampDb,
            bassDb = cfg.bassDb, bassFreq = cfg.bassFreqHz, bassQ = cfg.bassQ,
            trebleDb = cfg.trebleDb, trebleFreq = cfg.trebleFreqHz, trebleQ = cfg.trebleQ,
            stereoWidth = cfg.stereoWidth,
            balance = cfg.balance,
            outBoostDb = cfg.outputBoostDb,
            compAtt = cfg.compAttackMs, compRel = cfg.compReleaseMs, compRatio = cfg.compRatio,
            compFreq = cfg.compFreqHz, compThresh = cfg.compThresholdDb, compMakeup = cfg.compGainDb,
            bFreqs = freqs, bGains = gains, bQs = qs, bTypes = types, bChans = chans
        )
    }

    fun releaseOutput() {
        AudioTrackRunner.stopAndRelease()
    }
}
