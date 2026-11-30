package com.aidj.app

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

object NativeAAudio {
    @Volatile var loaded: Boolean = false
        private set

    init {
        loaded = runCatching {
            System.loadLibrary("aidj_aaudio")
            true
        }.getOrDefault(false)
    }

    external fun create(
        lane: Int, inRate: Int, outRate: Int, channels: Int,
        dvcBypass: Boolean, exclusive: Boolean, highSinc: Boolean, bufMs: Int, burstMult: Int
    ): Long
    external fun start(handle: Long): Boolean
    external fun pause(handle: Long)
    external fun flush(handle: Long)
    external fun setVolume(handle: Long, volume: Float)
    external fun setSpeed(handle: Long, speed: Float)
    external fun setDvcParams(gainLin: Float, maxLin: Float)
    external fun getFreeInputFrames(handle: Long): Int
    external fun writeFloats(handle: Long, data: FloatArray, offsetFloats: Int, frames: Int): Int
    external fun writeFloatBuffer(handle: Long, directBuf: ByteBuffer, byteOffset: Int, frames: Int): Int
    external fun getBufferedInputFrames(handle: Long): Long
    external fun getOutputLatencyMs(handle: Long): Long
    external fun getActualSampleRate(handle: Long): Int
    external fun getSessionId(handle: Long): Int
    external fun isFloatOutput(handle: Long): Boolean
    external fun isExclusive(handle: Long): Boolean
    external fun isResampling(handle: Long): Boolean
    external fun reopenIfDisconnected(handle: Long): Boolean
    external fun destroy(handle: Long)
}

@OptIn(UnstableApi::class)
class AAudioSink(
    delegate: AudioSink,
    private val bassProc: BassSwapAudioProcessor,
    private val eqProc: DspEqualizerProcessor,
    private val deckLane: Int = 0,
    private val isPrimaryDeck: () -> Boolean,
    private val onOutputInfo: (spec: String, sessionId: Int) -> Unit
) : ForwardingAudioSink(delegate) {

    private var useAAudio = false
    private var nativeHandle: Long = 0L
    private var inSampleRate = 48000
    private var inChannels = 2
    private var inEncoding = C.ENCODING_PCM_16BIT
    private var currentVolume = 1.0f
    private var playbackParams = PlaybackParameters.DEFAULT
    private var isPlaying = false
    private var streamStarted = false
    private var draining = false

    private var startPtsUs = C.TIME_UNSET
    private var submittedInputFrames = 0L
    private var lastReportedPosUs = C.TIME_UNSET
    private var lastSubmittedEndUs = 0L

    private var floatBuf: ByteBuffer = ByteBuffer.allocateDirect(0).order(ByteOrder.nativeOrder())
    private var floatScratch = FloatArray(0)

    private fun shouldUseAAudio(): Boolean =
        NativeAAudio.loaded && EqStore.config.value.driver == AudioDriver.AAUDIO

    private fun isSupportedPcm(enc: Int): Boolean = when (enc) {
        C.ENCODING_PCM_16BIT,
        C.ENCODING_PCM_24BIT,
        C.ENCODING_PCM_24BIT_BIG_ENDIAN,
        C.ENCODING_PCM_32BIT,
        C.ENCODING_PCM_32BIT_BIG_ENDIAN,
        C.ENCODING_PCM_FLOAT -> true
        else -> false
    }

    override fun supportsFormat(format: Format): Boolean {
        if (shouldUseAAudio() && MimeTypes.AUDIO_RAW == format.sampleMimeType && isSupportedPcm(format.pcmEncoding)) {
            return true
        }
        return super.supportsFormat(format)
    }

    override fun getFormatSupport(format: Format): Int {
        if (shouldUseAAudio() && MimeTypes.AUDIO_RAW == format.sampleMimeType && isSupportedPcm(format.pcmEncoding)) {
            return AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
        }
        return super.getFormatSupport(format)
    }

    override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
        destroyNative()
        val wantAAudio = shouldUseAAudio() &&
            MimeTypes.AUDIO_RAW == inputFormat.sampleMimeType &&
            isSupportedPcm(inputFormat.pcmEncoding)

        if (wantAAudio) {
            inSampleRate = inputFormat.sampleRate.coerceAtLeast(8000)
            inChannels = inputFormat.channelCount.coerceIn(1, 8)
            inEncoding = inputFormat.pcmEncoding
            val cfg = EqStore.config.value
            val h = NativeAAudio.create(
                deckLane, inSampleRate, cfg.outputSampleRate.hz, inChannels,
                cfg.dvcEnabled, cfg.aaudioExclusive, cfg.resamplerQuality == ResamplerQuality.SOX_HIGH,
                cfg.aaudioBuffer.ms, cfg.aaudioBuffer.burstMult
            )
            if (h != 0L) {
                nativeHandle = h
                useAAudio = true
                val floatFmt = AudioProcessor.AudioFormat(inSampleRate, inChannels, C.ENCODING_PCM_FLOAT)
                bassProc.configure(floatFmt); bassProc.flush()
                eqProc.configure(floatFmt); eqProc.flush()
                NativeAAudio.setVolume(h, currentVolume)
                NativeAAudio.setSpeed(h, playbackParams.speed)
                resetClock()
                publishSpec(h)
                return
            }
        }

        useAAudio = false
        DvcManager.onOutputCapsChanged(isAAudio = false, isFloat = (inputFormat.pcmEncoding == C.ENCODING_PCM_FLOAT), isExclusive = false)
        val srKhz = fmtKhz(inputFormat.sampleRate.coerceAtLeast(8000))
        val bitsTag = if (inputFormat.pcmEncoding == C.ENCODING_PCM_FLOAT) "32-BIT FLOAT"
        else if (EqStore.config.value.ditherEnabled) "16-BIT TPDF" else "16-BIT"
        onOutputInfo("AUDIOTRACK · $srKhz · $bitsTag", 0)
        super.configure(inputFormat, specifiedBufferSize, outputChannels)
    }

    private fun publishSpec(h: Long) {
        val sr = NativeAAudio.getActualSampleRate(h).takeIf { it > 0 } ?: inSampleRate
        val isFlt = NativeAAudio.isFloatOutput(h)
        val isExcl = NativeAAudio.isExclusive(h)
        DvcManager.onOutputCapsChanged(isAAudio = true, isFloat = isFlt, isExclusive = isExcl)
        val bits = if (isFlt) "32-BIT FLOAT" else "16-BIT"
        val excl = if (isExcl) " EXCL" else ""
        val rs = if (NativeAAudio.isResampling(h)) {
            if (EqStore.config.value.resamplerQuality == ResamplerQuality.SOX_HIGH) " · SINC64" else " · SINC32"
        } else ""
        val sid = NativeAAudio.getSessionId(h)
        onOutputInfo("AAUDIO$excl · ${fmtKhz(sr)} · $bits$rs", sid)
    }

    private fun fmtKhz(sr: Int): String =
        if (sr % 1000 == 0) "${sr / 1000} KHZ" else String.format(Locale.US, "%.1f KHZ", sr / 1000f)

    private fun reopenIfDisconnected() {
        val h = nativeHandle
        if (h != 0L && NativeAAudio.reopenIfDisconnected(h)) {
            publishSpec(h)
        }
    }

    override fun play() {
        isPlaying = true
        if (!useAAudio) { super.play(); return }
        reopenIfDisconnected()
        val h = nativeHandle
        if (h != 0L && !streamStarted) { NativeAAudio.start(h); streamStarted = true }
    }

    override fun pause() {
        isPlaying = false
        if (!useAAudio) { super.pause(); return }
        val h = nativeHandle
        streamStarted = false
        if (h != 0L) NativeAAudio.pause(h)
    }

    override fun handleDiscontinuity() {
        if (!useAAudio) { super.handleDiscontinuity(); return }
        startPtsUs = C.TIME_UNSET
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        if (!useAAudio) {
            if (AudioSpectrumBus.isActive()) {
                val curPosUs = super.getCurrentPositionUs(false)
                val leadMs = if (curPosUs != AudioSink.CURRENT_POSITION_NOT_SET && curPosUs > 0L && presentationTimeUs >= curPosUs) {
                    ((presentationTimeUs - curPosUs) / 1000L).coerceIn(30L, 1600L)
                } else 260L
                AudioSpectrumBus.setPipelineLeadMs(deckLane, leadMs)
            }
            return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        }
        reopenIfDisconnected()
        val h = nativeHandle
        if (h == 0L) return true

        val rem = buffer.remaining()
        if (rem == 0) return true

        val bytesPerSample = when (inEncoding) {
            C.ENCODING_PCM_16BIT -> 2
            C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN -> 3
            else -> 4
        }
        val frameBytes = bytesPerSample * inChannels
        val inFrames = rem / frameBytes
        if (inFrames <= 0) {
            buffer.position(buffer.limit())
            return true
        }

        if (NativeAAudio.getFreeInputFrames(h) < inFrames) return false

        if (startPtsUs == C.TIME_UNSET) {
            startPtsUs = presentationTimeUs
            submittedInputFrames = 0L
            lastReportedPosUs = presentationTimeUs
        }

        // 1. Direct Float passthrough (FFmpeg 32-bit float!) or PCM -> 32-bit native Float
        val floatInput: ByteBuffer
        val savedLim: Int
        if (inEncoding == C.ENCODING_PCM_FLOAT && buffer.order() == ByteOrder.nativeOrder()) {
            savedLim = buffer.limit()
            buffer.limit(buffer.position() + inFrames * inChannels * 4)
            floatInput = buffer
        } else {
            savedLim = -1
            val floatBytes = inFrames * inChannels * 4
            if (floatBuf.capacity() < floatBytes) {
                floatBuf = ByteBuffer.allocateDirect(floatBytes).order(ByteOrder.nativeOrder())
            }
            floatBuf.clear()
            val sampleCount = inFrames * inChannels
            val prevOrder = buffer.order()
            buffer.order(ByteOrder.LITTLE_ENDIAN)
            when (inEncoding) {
                C.ENCODING_PCM_16BIT -> {
                    for (i in 0 until sampleCount) floatBuf.putFloat(buffer.short / 32768.0f)
                }
                C.ENCODING_PCM_24BIT -> {
                    for (i in 0 until sampleCount) {
                        val b0 = buffer.get().toInt() and 0xFF
                        val b1 = buffer.get().toInt() and 0xFF
                        val b2 = buffer.get().toInt()
                        val v = (b2 shl 16) or (b1 shl 8) or b0
                        floatBuf.putFloat(v / 8388608.0f)
                    }
                }
                C.ENCODING_PCM_24BIT_BIG_ENDIAN -> {
                    for (i in 0 until sampleCount) {
                        val b2 = buffer.get().toInt()
                        val b1 = buffer.get().toInt() and 0xFF
                        val b0 = buffer.get().toInt() and 0xFF
                        val v = (b2 shl 16) or (b1 shl 8) or b0
                        floatBuf.putFloat(v / 8388608.0f)
                    }
                }
                C.ENCODING_PCM_32BIT -> {
                    for (i in 0 until sampleCount) floatBuf.putFloat((buffer.int / 2147483648.0).toFloat())
                }
                C.ENCODING_PCM_32BIT_BIG_ENDIAN -> {
                    buffer.order(ByteOrder.BIG_ENDIAN)
                    for (i in 0 until sampleCount) floatBuf.putFloat((buffer.int / 2147483648.0).toFloat())
                }
                C.ENCODING_PCM_FLOAT -> {
                    buffer.order(prevOrder)
                    for (i in 0 until sampleCount) floatBuf.putFloat(buffer.float)
                }
            }
            buffer.order(prevOrder)
            floatBuf.flip()
            floatInput = floatBuf
        }

        // 2. Run BassSwap -> 64-bit DSP
        if (AudioSpectrumBus.isActive()) {
            val cfg = EqStore.config.value
            val limMs = if (cfg.limiter && cfg.anyDspActive) 2L else 0L
            AudioSpectrumBus.setPipelineLeadMs(deckLane, NativeAAudio.getOutputLatencyMs(h) + limMs)
        }
        bassProc.queueInput(floatInput)
        if (savedLim >= 0) buffer.limit(savedLim)
        val afterBass = bassProc.output
        eqProc.queueInput(afterBass)
        val finalOut = eqProc.output

        // 3. Zero-copy DirectByteBuffer push into C++ Master Mixer lane
        val outFloats = finalOut.remaining() / 4
        val outFrames = outFloats / inChannels
        var writtenFrames = 0
        if (outFrames > 0) {
            if (finalOut.isDirect && finalOut.order() == ByteOrder.nativeOrder()) {
                writtenFrames = NativeAAudio.writeFloatBuffer(h, finalOut, finalOut.position(), outFrames)
                finalOut.position(finalOut.position() + writtenFrames * inChannels * 4)
            } else {
                if (floatScratch.size < outFloats) floatScratch = FloatArray(outFloats)
                val sp = finalOut.position()
                finalOut.asFloatBuffer().get(floatScratch, 0, outFloats)
                writtenFrames = NativeAAudio.writeFloats(h, floatScratch, 0, outFrames)
                finalOut.position(sp + writtenFrames * inChannels * 4)
            }
        }

        submittedInputFrames += if (outFrames > 0) writtenFrames else inFrames
        lastSubmittedEndUs = startPtsUs + (submittedInputFrames * 1_000_000L) / inSampleRate
        if (isPlaying && !streamStarted) { NativeAAudio.start(h); streamStarted = true }
        return true
    }

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
        if (!useAAudio) return super.getCurrentPositionUs(sourceEnded)
        val h = nativeHandle
        if (h == 0L || startPtsUs == C.TIME_UNSET || submittedInputFrames == 0L) {
            return AudioSink.CURRENT_POSITION_NOT_SET
        }
        val bufferedFrames = NativeAAudio.getBufferedInputFrames(h).coerceAtLeast(0L)
        val playedFrames = (submittedInputFrames - bufferedFrames).coerceAtLeast(0L)
        var posUs = startPtsUs + (playedFrames * 1_000_000L) / inSampleRate
        if (lastReportedPosUs != C.TIME_UNSET && posUs < lastReportedPosUs) {
            posUs = lastReportedPosUs
        }
        lastReportedPosUs = posUs
        return posUs
    }

    override fun playToEndOfStream() {
        if (!useAAudio) { super.playToEndOfStream(); return }
        draining = true
    }

    override fun isEnded(): Boolean {
        if (!useAAudio) return super.isEnded()
        if (!draining) return false
        val h = nativeHandle
        return h == 0L || NativeAAudio.getBufferedInputFrames(h) <= 128L
    }

    override fun hasPendingData(): Boolean {
        if (!useAAudio) return super.hasPendingData()
        val h = nativeHandle
        return h != 0L && NativeAAudio.getBufferedInputFrames(h) > 64L
    }

    override fun setPlaybackParameters(playbackParameters: PlaybackParameters) {
        playbackParams = playbackParameters
        if (!useAAudio) { super.setPlaybackParameters(playbackParameters); return }
        val h = nativeHandle
        if (h != 0L) NativeAAudio.setSpeed(h, playbackParameters.speed)
    }

    override fun getPlaybackParameters(): PlaybackParameters =
        if (useAAudio) playbackParams else super.getPlaybackParameters()

    override fun setVolume(volume: Float) {
        currentVolume = volume.coerceIn(0f, 1f)
        if (!useAAudio) { super.setVolume(volume); return }
        val h = nativeHandle
        if (h != 0L) NativeAAudio.setVolume(h, currentVolume)
    }

    override fun flush() {
        AudioSpectrumBus.clearLane(deckLane)
        if (!useAAudio) { super.flush(); return }
        val h = nativeHandle
        if (h != 0L) NativeAAudio.flush(h)
        bassProc.flush()
        eqProc.flush()
        resetClock()
    }

    override fun reset() {
        destroyNative()
        useAAudio = false
        isPlaying = false
        resetClock()
        super.reset()
    }

    override fun release() {
        destroyNative()
        useAAudio = false
        isPlaying = false
        super.release()
    }

    private fun resetClock() {
        startPtsUs = C.TIME_UNSET
        submittedInputFrames = 0L
        lastReportedPosUs = C.TIME_UNSET
        draining = false
    }

    private fun destroyNative() {
        streamStarted = false
        val h = nativeHandle
        if (h != 0L) {
            nativeHandle = 0L
            NativeAAudio.destroy(h)
        }
    }
}
