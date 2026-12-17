package com.aidj.app

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import java.nio.ByteBuffer
import java.util.Locale

@OptIn(UnstableApi::class)
class ResonaAudioSink(
    delegate: AudioSink,
    private val deckLane: Int = 0,
    private val onOutputInfo: (spec: String, sessionId: Int) -> Unit
) : ForwardingAudioSink(delegate) {

    private var useNative = false
    private var driverMode = 0 // 0=AAudio, 1=AudioTrack
    private var nativeHandle = 0L
    private var inSampleRate = 48000
    private var inChannels = 2
    private var inEncoding = C.ENCODING_PCM_16BIT
    private var cachedEncId = 0
    private var cachedFrameBytes = 4
    private var currentVolume = 1.0f
    private var currentLufsGain = 1.0f
    private var playbackParams = PlaybackParameters.DEFAULT
    private var isPlaying = false
    private var streamStarted = false
    private var draining = false
    private var drainEmptyAtMs = 0L

    private var startPtsUs = C.TIME_UNSET
    private var submittedInputFrames = 0L
    private var lastReportedPosUs = C.TIME_UNSET
    private var pendingDiscontinuity = false
    private var byteScratch = ByteArray(0)
    private var lastReconnectAttemptMs = 0L
    private var sinkListener: AudioSink.Listener? = null
    @Volatile private var stemInstPcm: ShortArray? = null
    @Volatile private var stemStartUs: Long = 0L
    @Volatile private var stemSampleRate: Int = 44100
    @Volatile private var stemBlend: Float = 0f
    private var stemScratch = ByteArray(0)

    fun setStemInstrumentalWindow(pcmStereo16: ShortArray?, startMs: Long, sampleRate: Int = 44100) {
        stemInstPcm = pcmStereo16
        stemStartUs = startMs * 1000L
        stemSampleRate = sampleRate.coerceAtLeast(8000)
        if (pcmStereo16 == null) stemBlend = 0f
    }

    fun setStemBlend(blend: Float) {
        stemBlend = blend.coerceIn(0f, 1f)
    }

    override fun setListener(listener: AudioSink.Listener) {
        sinkListener = listener
        super.setListener(listener)
    }

    fun setLufsGain(gain: Float) {
        currentLufsGain = gain.coerceIn(0.1f, 2.0f)
        val h = nativeHandle
        if (h != 0L) NativeAudioEngine.setLaneLufsGain(h, currentLufsGain)
    }

    private fun encIdFor(enc: Int): Int = when (enc) {
        C.ENCODING_PCM_16BIT -> 0
        C.ENCODING_PCM_24BIT -> 1
        C.ENCODING_PCM_24BIT_BIG_ENDIAN -> 2
        C.ENCODING_PCM_32BIT -> 3
        C.ENCODING_PCM_32BIT_BIG_ENDIAN -> 4
        C.ENCODING_PCM_FLOAT -> 5
        else -> -1
    }

    private fun bytesPerSample(enc: Int): Int = when (enc) {
        C.ENCODING_PCM_16BIT -> 2
        C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN -> 3
        else -> 4
    }

    override fun supportsFormat(format: Format): Boolean {
        if (NativeAudioEngine.loaded && MimeTypes.AUDIO_RAW == format.sampleMimeType && encIdFor(format.pcmEncoding) >= 0) {
            return true
        }
        return super.supportsFormat(format)
    }

    override fun getFormatSupport(format: Format): Int {
        if (NativeAudioEngine.loaded && MimeTypes.AUDIO_RAW == format.sampleMimeType && encIdFor(format.pcmEncoding) >= 0) {
            return AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
        }
        return super.getFormatSupport(format)
    }

    override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
        destroyNative()
        val canNative = NativeAudioEngine.loaded &&
            MimeTypes.AUDIO_RAW == inputFormat.sampleMimeType &&
            encIdFor(inputFormat.pcmEncoding) >= 0

        if (canNative) {
            inSampleRate = inputFormat.sampleRate.coerceAtLeast(8000)
            inChannels = inputFormat.channelCount.coerceIn(1, 8)
            inEncoding = inputFormat.pcmEncoding
            cachedEncId = encIdFor(inEncoding)
            cachedFrameBytes = bytesPerSample(inEncoding) * inChannels
            val cfg = EqStore.config.value
            ResonaAudioEngine.pushMasterDsp(cfg)
            driverMode = if (cfg.driver == AudioDriver.AAUDIO) 0 else 1

            val targetDev = AudioProfileManager.activeDeviceInfo()
            val targetRoute = AudioProfileManager.state.value.activeRoute
            val tryExcl = cfg.aaudioExclusive && targetRoute != AudioOutputRoute.BLUETOOTH
            if (driverMode == 0 && AudioTrackRunner.isReady() && NativeAudioEngine.hasActivePlayingLane()) {
                driverMode = 1
            }
            if (driverMode == 1) {
                AudioTrackRunner.setPreferredDevice(targetDev)
                AudioTrackRunner.ensurePrepared(cfg.outputSampleRate.hz, cfg.dvcEnabled)
                if (!AudioTrackRunner.isReady() && cfg.dvcEnabled) {
                    AudioTrackRunner.ensurePrepared(cfg.outputSampleRate.hz, false)
                }
            } else {
                AudioTrackRunner.stopAndRelease()
                NativeAudioEngine.setPreferredDevice(targetDev?.id ?: 0, tryExcl, false)
            }
            var h = if (driverMode == 1 && !AudioTrackRunner.isReady()) {
                0L
            } else {
                NativeAudioEngine.openLane(
                    deckLane, driverMode, inSampleRate, cfg.outputSampleRate.hz, inChannels,
                    cfg.dvcEnabled, tryExcl, cfg.resamplerQuality == ResamplerQuality.SOX_HIGH,
                    cfg.aaudioBuffer.ms, cfg.aaudioBuffer.burstMult
                )
            }
            if (h == 0L && driverMode == 0) {
                driverMode = 1
                AudioTrackRunner.setPreferredDevice(targetDev)
                AudioTrackRunner.ensurePrepared(cfg.outputSampleRate.hz, false)
                if (AudioTrackRunner.isReady()) {
                    h = NativeAudioEngine.openLane(
                        deckLane, 1, inSampleRate, cfg.outputSampleRate.hz, inChannels,
                        false, false, cfg.resamplerQuality == ResamplerQuality.SOX_HIGH,
                        cfg.aaudioBuffer.ms, cfg.aaudioBuffer.burstMult
                    )
                }
            }
            if (h != 0L) {
                nativeHandle = h
                useNative = true
                NativeAudioEngine.setLaneVolume(h, currentVolume)
                NativeAudioEngine.setLaneLufsGain(h, currentLufsGain)
                NativeAudioEngine.setLaneSpeed(h, playbackParams.speed)
                resetClock()
                publishSpec(h)
                return
            }
        }

        useNative = false
        onOutputInfo("FALLBACK · ${fmtKhz(inputFormat.sampleRate.coerceAtLeast(8000))}", 0)
        super.configure(inputFormat, specifiedBufferSize, outputChannels)
    }

    fun refreshOutputSpec() {
        val h = nativeHandle
        if (useNative && h != 0L) publishSpec(h)
    }

    private fun publishSpec(h: Long) {
        val sr = NativeAudioEngine.getActualSampleRate().takeIf { it > 0 } ?: inSampleRate
        val isFlt = NativeAudioEngine.isFloatOutput()
        val isExcl = driverMode == 0 && NativeAudioEngine.isExclusive()
        val cfg = EqStore.config.value
        val drv = if (driverMode == 0) (if (isExcl) "AAUDIO EXCL" else "AAUDIO") else "AUDIOTRACK"
        val bits = if (isFlt) "32-BIT FLOAT" else if (cfg.ditherEnabled) "16-BIT TPDF" else "16-BIT"
        val rs = if (NativeAudioEngine.isResampling(h)) {
            if (cfg.resamplerQuality == ResamplerQuality.SOX_HIGH) " · SINC64" else " · SINC32"
        } else ""
        val sid = if (driverMode == 0) NativeAudioEngine.getSessionId() else AudioTrackRunner.sessionId
        onOutputInfo("$drv · ${fmtKhz(sr)} · $bits$rs", sid)
        AudioProfileManager.refreshDvcHeadroom()
    }

    private fun fmtKhz(sr: Int): String =
        if (sr % 1000 == 0) "${sr / 1000} KHZ" else String.format(Locale.US, "%.1f KHZ", sr / 1000f)

    private fun checkReconnect() {
        val h = nativeHandle
        if (h == 0L || driverMode != 0) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastReconnectAttemptMs < 200L) return
        lastReconnectAttemptMs = now
        if (NativeAudioEngine.reopenIfDisconnected(h)) {
            streamStarted = false
            publishSpec(h)
            if (isPlaying && NativeAudioEngine.startLane(h)) {
                streamStarted = true
            }
        }
    }

    override fun play() {
        isPlaying = true
        if (!useNative) { super.play(); return }
        checkReconnect()
        val h = nativeHandle
        if (h != 0L && !streamStarted) {
            if (NativeAudioEngine.startLane(h)) {
                streamStarted = true
                if (driverMode == 1) AudioTrackRunner.wake()
            }
        }
    }

    override fun pause() {
        isPlaying = false
        if (!useNative) { super.pause(); return }
        streamStarted = false
        val h = nativeHandle
        if (h != 0L) NativeAudioEngine.pauseLane(h)
    }

    override fun handleDiscontinuity() {
        if (!useNative) { super.handleDiscontinuity(); return }
        pendingDiscontinuity = true
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        if (!useNative) return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        checkReconnect()
        val h = nativeHandle
        if (h == 0L) return true

        val rem = buffer.remaining()
        if (rem == 0) return true

        val encId = cachedEncId
        val frameBytes = cachedFrameBytes
        val inFrames = rem / frameBytes
        if (inFrames <= 0) {
            buffer.position(buffer.limit())
            return true
        }

        val freeFrames = NativeAudioEngine.getFreeInputFrames(h)
        if (freeFrames <= 0) return false
        val framesToWrite = minOf(inFrames, freeFrames)

        if (startPtsUs == C.TIME_UNSET) {
            startPtsUs = presentationTimeUs
            submittedInputFrames = 0L
            lastReportedPosUs = presentationTimeUs
            pendingDiscontinuity = false
        } else if (pendingDiscontinuity) {
            startPtsUs = presentationTimeUs - (submittedInputFrames * 1_000_000L) / inSampleRate
            lastReportedPosUs = C.TIME_UNSET
            pendingDiscontinuity = false
        }

        val sPcm = stemInstPcm
        val sBlend = stemBlend
        val useStemBlend = sPcm != null && sBlend > 0.002f && inChannels == 2 &&
            (inEncoding == C.ENCODING_PCM_16BIT || inEncoding == C.ENCODING_PCM_FLOAT)
        val written = if (useStemBlend && sPcm != null) {
            val needBytes = framesToWrite * frameBytes
            if (stemScratch.size < needBytes) stemScratch = ByteArray(needBytes)
            val savedPos = buffer.position()
            buffer.get(stemScratch, 0, needBytes)
            buffer.position(savedPos)
            blendStemIntoScratch(stemScratch, framesToWrite, presentationTimeUs, sPcm, stemStartUs, stemSampleRate, sBlend)
            NativeAudioEngine.writePcmBytes(h, stemScratch, 0, framesToWrite, encId)
        } else if (buffer.isDirect) {
            NativeAudioEngine.writePcmBuffer(h, buffer, buffer.position(), framesToWrite, encId)
        } else if (buffer.hasArray()) {
            NativeAudioEngine.writePcmBytes(h, buffer.array(), buffer.arrayOffset() + buffer.position(), framesToWrite, encId)
        } else {
            val needBytes = framesToWrite * frameBytes
            if (byteScratch.size < needBytes) byteScratch = ByteArray(needBytes)
            val savedPos = buffer.position()
            buffer.get(byteScratch, 0, needBytes)
            buffer.position(savedPos)
            NativeAudioEngine.writePcmBytes(h, byteScratch, 0, framesToWrite, encId)
        }

        if (written > 0) {
            buffer.position(buffer.position() + written * frameBytes)
            submittedInputFrames += written
        }

        if (isPlaying && !streamStarted) {
            if (NativeAudioEngine.startLane(h)) {
                streamStarted = true
                if (driverMode == 1) AudioTrackRunner.wake()
            }
        }
        return written == inFrames
    }

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
        if (!useNative) return super.getCurrentPositionUs(sourceEnded)
        val h = nativeHandle
        if (h == 0L || startPtsUs == C.TIME_UNSET || submittedInputFrames == 0L) {
            return AudioSink.CURRENT_POSITION_NOT_SET
        }
        val buffered = NativeAudioEngine.getBufferedInputFrames(h).coerceAtLeast(0L)
        val played = (submittedInputFrames - buffered).coerceAtLeast(0L)
        var posUs = (startPtsUs + (played * 1_000_000L) / inSampleRate).coerceAtLeast(0L)
        if (lastReportedPosUs != C.TIME_UNSET && posUs < lastReportedPosUs) {
            posUs = if (lastReportedPosUs - posUs > 500_000L) posUs else lastReportedPosUs
        }
        lastReportedPosUs = posUs
        return posUs
    }

    private fun blendStemIntoScratch(
        dst: ByteArray, frames: Int, ptsUs: Long,
        instPcm: ShortArray, startUs: Long, instSr: Int, blend: Float
    ) {
        val instFrames = instPcm.size / 2
        if (instFrames <= 1) return
        val dry = 1f - blend
        val isFloat = inEncoding == C.ENCODING_PCM_FLOAT
        val usPerFrame = 1_000_000.0 / inSampleRate
        val srRatio = instSr.toDouble() / 1_000_000.0
        for (f in 0 until frames) {
            val relUs = (ptsUs + f * usPerFrame) - startUs
            if (relUs < 0.0) continue
            val pos = relUs * srRatio
            val i0 = pos.toInt()
            if (i0 < 0 || i0 >= instFrames) continue
            val i1 = if (i0 + 1 < instFrames) i0 + 1 else i0
            val frac = (pos - i0).toFloat()
            val b0 = i0 * 2; val b1 = i1 * 2
            val instL = (instPcm[b0] + (instPcm[b1] - instPcm[b0]) * frac) / 32768f
            val instR = (instPcm[b0 + 1] + (instPcm[b1 + 1] - instPcm[b0 + 1]) * frac) / 32768f
            if (!isFloat) {
                val o = f * 4
                val origL = (((dst[o + 1].toInt() shl 8) or (dst[o].toInt() and 0xFF)).toShort()) / 32768f
                val origR = (((dst[o + 3].toInt() shl 8) or (dst[o + 2].toInt() and 0xFF)).toShort()) / 32768f
                val mL = ((origL * dry + instL * blend).coerceIn(-1f, 1f) * 32767f).toInt()
                val mR = ((origR * dry + instR * blend).coerceIn(-1f, 1f) * 32767f).toInt()
                dst[o] = (mL and 0xFF).toByte(); dst[o + 1] = ((mL shr 8) and 0xFF).toByte()
                dst[o + 2] = (mR and 0xFF).toByte(); dst[o + 3] = ((mR shr 8) and 0xFF).toByte()
            } else {
                val o = f * 8
                val bitsL = (dst[o].toInt() and 0xFF) or ((dst[o + 1].toInt() and 0xFF) shl 8) or
                    ((dst[o + 2].toInt() and 0xFF) shl 16) or ((dst[o + 3].toInt() and 0xFF) shl 24)
                val bitsR = (dst[o + 4].toInt() and 0xFF) or ((dst[o + 5].toInt() and 0xFF) shl 8) or
                    ((dst[o + 6].toInt() and 0xFF) shl 16) or ((dst[o + 7].toInt() and 0xFF) shl 24)
                val outL = java.lang.Float.floatToRawIntBits((java.lang.Float.intBitsToFloat(bitsL) * dry + instL * blend).coerceIn(-1f, 1f))
                val outR = java.lang.Float.floatToRawIntBits((java.lang.Float.intBitsToFloat(bitsR) * dry + instR * blend).coerceIn(-1f, 1f))
                dst[o] = (outL and 0xFF).toByte(); dst[o + 1] = ((outL shr 8) and 0xFF).toByte()
                dst[o + 2] = ((outL shr 16) and 0xFF).toByte(); dst[o + 3] = ((outL shr 24) and 0xFF).toByte()
                dst[o + 4] = (outR and 0xFF).toByte(); dst[o + 5] = ((outR shr 8) and 0xFF).toByte()
                dst[o + 6] = ((outR shr 16) and 0xFF).toByte(); dst[o + 7] = ((outR shr 24) and 0xFF).toByte()
            }
        }
    }

    override fun playToEndOfStream() {
        if (!useNative) { super.playToEndOfStream(); return }
        draining = true
    }

    override fun isEnded(): Boolean {
        if (!useNative) return super.isEnded()
        if (!draining) return false
        val h = nativeHandle
        if (h == 0L) return true
        if (NativeAudioEngine.getQueuedInputFrames(h) > 64L) {
            drainEmptyAtMs = 0L
            return false
        }
        val now = android.os.SystemClock.elapsedRealtime()
        if (drainEmptyAtMs == 0L) {
            drainEmptyAtMs = now
            return false
        }
        val waitMs = NativeAudioEngine.getHwLatencyMs().coerceIn(20, 260) + 25L
        return (now - drainEmptyAtMs) >= waitMs
    }

    override fun hasPendingData(): Boolean {
        if (!useNative) return super.hasPendingData()
        val h = nativeHandle
        if (h == 0L) return false
        if (NativeAudioEngine.getQueuedInputFrames(h) > 64L) return true
        return draining && !isEnded()
    }

    override fun setPlaybackParameters(playbackParameters: PlaybackParameters) {
        playbackParams = playbackParameters
        if (!useNative) { super.setPlaybackParameters(playbackParameters); return }
        val h = nativeHandle
        if (h != 0L) NativeAudioEngine.setLaneSpeed(h, playbackParameters.speed)
    }

    override fun getPlaybackParameters(): PlaybackParameters =
        if (useNative) playbackParams else super.getPlaybackParameters()

    override fun setVolume(volume: Float) {
        currentVolume = volume.coerceIn(0f, 1f)
        if (!useNative) { super.setVolume(volume); return }
        val h = nativeHandle
        if (h != 0L) NativeAudioEngine.setLaneVolume(h, currentVolume)
    }

    override fun flush() {
        if (!useNative) { super.flush(); return }
        val h = nativeHandle
        if (h != 0L) NativeAudioEngine.flushLane(h)
        resetClock()
    }

    override fun reset() {
        destroyNative()
        useNative = false
        isPlaying = false
        resetClock()
        super.reset()
    }

    override fun release() {
        destroyNative()
        useNative = false
        isPlaying = false
        super.release()
    }

    private fun resetClock() {
        startPtsUs = C.TIME_UNSET
        submittedInputFrames = 0L
        lastReportedPosUs = C.TIME_UNSET
        pendingDiscontinuity = false
        draining = false
        drainEmptyAtMs = 0L
    }

    private fun destroyNative() {
        streamStarted = false
        val h = nativeHandle
        if (h != 0L) {
            nativeHandle = 0L
            NativeAudioEngine.closeLane(h)
        }
    }
}
