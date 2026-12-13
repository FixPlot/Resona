package com.aidj.app

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES30
import android.os.SystemClock
import android.view.TextureView
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.viewinterop.AndroidView
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.roundToInt

@Composable
fun VisualizerSurfaceView(
    preset: VisualizerPreset,
    config: VisualizerConfig,
    accent: Color,
    secondary: Color,
    isPlaying: Boolean,
    isUiActive: Boolean,
    keepAliveWhenPaused: Boolean = false,
    modifier: Modifier = Modifier
) {
    val controller = remember { VisualizerGlController() }

    DisposableEffect(isUiActive) {
        if (isUiActive) AudioSpectrumBus.registerObserver()
        onDispose {
            if (isUiActive) AudioSpectrumBus.unregisterObserver()
        }
    }

    DisposableEffect(controller) {
        onDispose { controller.release() }
    }

    val effPrimary = remember(config.palette, accent) {
        if (config.palette == VisualizerPalette.COVER) accent else Color(config.palette.primaryArgb)
    }
    val effSecondary = remember(config.palette, secondary) {
        if (config.palette == VisualizerPalette.COVER) {
            Color(
                red = (secondary.red * 1.45f + 0.08f).coerceIn(0f, 1f),
                green = (secondary.green * 1.45f + 0.08f).coerceIn(0f, 1f),
                blue = (secondary.blue * 1.45f + 0.08f).coerceIn(0f, 1f),
                alpha = 1f
            )
        } else Color(config.palette.secondaryArgb)
    }

    SideEffect {
        controller.updateState(
            preset = preset,
            config = config,
            primaryArgb = effPrimary.toArgb(),
            secondaryArgb = effSecondary.toArgb(),
            isPlaying = isPlaying,
            isUiActive = isUiActive,
            keepAliveWhenPaused = keepAliveWhenPaused
        )
    }

    AndroidView(
        factory = { ctx ->
            TextureView(ctx).apply {
                isOpaque = true
                surfaceTextureListener = controller
            }
        },
        modifier = modifier
    )
}

internal class VisualizerGlController : TextureView.SurfaceTextureListener {
    private val wakeLock = Object()
    private val lifecycleLock = Any()

    @Volatile private var running = false
    @Volatile private var renderThread: Thread? = null
    @Volatile private var surfaceTexture: SurfaceTexture? = null
    @Volatile private var releaseSurfaceOnExit = false
    @Volatile private var viewW = 1
    @Volatile private var viewH = 1
    @Volatile private var sizeDirty = true

    @Volatile private var curPreset: VisualizerPreset = VisualizerShaders.builtInPresets.first()
    @Volatile private var curConfig: VisualizerConfig = VisualizerConfig()
    @Volatile private var primaryArgb: Int = 0xFF38BDF8.toInt()
    @Volatile private var secondaryArgb: Int = 0xFFA855F7.toInt()
    @Volatile private var playing = false
    @Volatile private var uiActive = true
    @Volatile private var keepAlivePaused = false

    fun updateState(
        preset: VisualizerPreset,
        config: VisualizerConfig,
        primaryArgb: Int,
        secondaryArgb: Int,
        isPlaying: Boolean,
        isUiActive: Boolean,
        keepAliveWhenPaused: Boolean
    ) {
        val wake = preset.id != curPreset.id ||
            preset.customGlsl != curPreset.customGlsl ||
            config != curConfig ||
            isPlaying != playing ||
            isUiActive != uiActive ||
            keepAliveWhenPaused != keepAlivePaused ||
            primaryArgb != this.primaryArgb ||
            secondaryArgb != this.secondaryArgb
        curPreset = preset
        curConfig = config
        this.primaryArgb = primaryArgb
        this.secondaryArgb = secondaryArgb
        playing = isPlaying
        uiActive = isUiActive
        keepAlivePaused = keepAliveWhenPaused
        if (wake) notifyWake()
    }

    private fun notifyWake() {
        synchronized(wakeLock) { wakeLock.notifyAll() }
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        synchronized(lifecycleLock) {
            stopThreadLocked()
            surfaceTexture = surface
            releaseSurfaceOnExit = false
            viewW = width.coerceAtLeast(1)
            viewH = height.coerceAtLeast(1)
            sizeDirty = true
            running = true
            renderThread = Thread({ runGlLoop(surface) }, "resona-gl-vis").apply {
                isDaemon = true
                start()
            }
        }
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
        viewW = width.coerceAtLeast(1)
        viewH = height.coerceAtLeast(1)
        sizeDirty = true
        notifyWake()
    }

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        synchronized(lifecycleLock) {
            val stopped = stopThreadLocked()
            surfaceTexture = null
            if (!stopped) {
                releaseSurfaceOnExit = true
                return false
            }
        }
        return true
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}

    fun release() {
        synchronized(lifecycleLock) {
            stopThreadLocked()
            surfaceTexture = null
        }
    }

    private fun stopThreadLocked(): Boolean {
        running = false
        notifyWake()
        val t = renderThread
        renderThread = null
        if (t != null && t !== Thread.currentThread()) {
            try { t.join(1500L) } catch (_: InterruptedException) {}
            return !t.isAlive
        }
        return true
    }

    private fun runGlLoop(st: SurfaceTexture) {
        var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
        var context: EGLContext = EGL14.EGL_NO_CONTEXT
        var surface: EGLSurface = EGL14.EGL_NO_SURFACE

        var quadVbo = 0
        var audioTex = 0
        val fbo = IntArray(2)
        val fboTex = IntArray(2)
        var fboW = 0
        var fboH = 0
        var lastQuality: VisualizerQuality? = null
        var readIdx = 0

        var mainProgram = 0
        var blitProgram = 0
        var blitTexLoc = -1
        var compiledKey = ""
        var uLocRes = -1; var uLocTime = -1; var uLocDt = -1; var uLocFrame = -1
        var uLocCh0 = -1; var uLocCh1 = -1
        var uLocBass = -1; var uLocMid = -1; var uLocTreble = -1; var uLocEnergy = -1; var uLocBeat = -1
        var uLocAccent = -1; var uLocSec = -1
        var uLocSens = -1; var uLocSpeed = -1; var uLocBright = -1; var uLocFb = -1

        fun cacheMainUniforms(prog: Int) {
            uLocRes = GLES30.glGetUniformLocation(prog, "iResolution")
            uLocTime = GLES30.glGetUniformLocation(prog, "iTime")
            uLocDt = GLES30.glGetUniformLocation(prog, "iTimeDelta")
            uLocFrame = GLES30.glGetUniformLocation(prog, "iFrame")
            uLocCh0 = GLES30.glGetUniformLocation(prog, "iChannel0")
            uLocCh1 = GLES30.glGetUniformLocation(prog, "iChannel1")
            uLocBass = GLES30.glGetUniformLocation(prog, "uBass")
            uLocMid = GLES30.glGetUniformLocation(prog, "uMid")
            uLocTreble = GLES30.glGetUniformLocation(prog, "uTreble")
            uLocEnergy = GLES30.glGetUniformLocation(prog, "uEnergy")
            uLocBeat = GLES30.glGetUniformLocation(prog, "uBeat")
            uLocAccent = GLES30.glGetUniformLocation(prog, "uAccent")
            uLocSec = GLES30.glGetUniformLocation(prog, "uSecondary")
            uLocSens = GLES30.glGetUniformLocation(prog, "uSensitivity")
            uLocSpeed = GLES30.glGetUniformLocation(prog, "uSpeed")
            uLocBright = GLES30.glGetUniformLocation(prog, "uBrightness")
            uLocFb = GLES30.glGetUniformLocation(prog, "uFeedback")
        }

        val rawBars = FloatArray(AudioSpectrumBus.BARS)
        val rawWave = FloatArray(AudioSpectrumBus.WAVE_POINTS)
        val smoothBars = FloatArray(AudioSpectrumBus.BARS)
        val smoothWave = FloatArray(AudioSpectrumBus.WAVE_POINTS)
        val audioBytes = ByteBuffer.allocateDirect(64 * 2 * 4).order(ByteOrder.nativeOrder())

        var bassSm = 0f
        var bassSlow = 0f
        var midSm = 0f
        var trebleSm = 0f
        var energySm = 0f
        var beatSm = 0f
        var simTime = 0.0
        var frameIdx = 0
        var pausedFrames = 0

        try {
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            if (display == EGL14.EGL_NO_DISPLAY) return
            val ver = IntArray(2)
            if (!EGL14.eglInitialize(display, ver, 0, ver, 1)) return

            val cfgAttribs = intArrayOf(
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_NONE
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val numCfg = IntArray(1)
            if (!EGL14.eglChooseConfig(display, cfgAttribs, 0, configs, 0, 1, numCfg, 0) || numCfg[0] <= 0) return
            val eglConfig = configs[0] ?: return

            val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE)
            context = EGL14.eglCreateContext(display, eglConfig, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
            if (context == EGL14.EGL_NO_CONTEXT) {
                VisualizerStore.reportShaderError("OpenGL ES 3.0 context unavailable on this device")
                return
            }

            val surfAttribs = intArrayOf(EGL14.EGL_NONE)
            surface = EGL14.eglCreateWindowSurface(display, eglConfig, st, surfAttribs, 0)
            if (surface == EGL14.EGL_NO_SURFACE) return

            if (!EGL14.eglMakeCurrent(display, surface, surface, context)) return
            EGL14.eglSwapInterval(display, 1)

            // Full-screen quad VBO
            val vboArr = IntArray(1)
            GLES30.glGenBuffers(1, vboArr, 0)
            quadVbo = vboArr[0]
            val quadVerts = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
                put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
                position(0)
            }
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, quadVbo)
            GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, 8 * 4, quadVerts, GLES30.GL_STATIC_DRAW)

            // 64x2 RGBA audio texture (row 0 = FFT, row 1 = waveform)
            val texArr = IntArray(1)
            GLES30.glGenTextures(1, texArr, 0)
            audioTex = texArr[0]
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, audioTex)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, 64, 2, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, audioBytes)

            val blitRes = buildProgram(VisualizerShaders.VERTEX_SHADER, VisualizerShaders.BLIT_FRAGMENT_SHADER)
            blitProgram = blitRes.first
            if (blitProgram == 0) return
            blitTexLoc = GLES30.glGetUniformLocation(blitProgram, "uTex")

            GLES30.glGenFramebuffers(2, fbo, 0)
            GLES30.glGenTextures(2, fboTex, 0)
            GLES30.glDisable(GLES30.GL_DEPTH_TEST)
            GLES30.glDisable(GLES30.GL_BLEND)

            fun clearFbos() {
                for (i in 0..1) {
                    GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo[i])
                    GLES30.glClearColor(0f, 0f, 0f, 1f)
                    GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
                }
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            }

            fun ensureFbos(w: Int, h: Int, q: VisualizerQuality) {
                if (w <= 0 || h <= 0) return
                val maxSide = max(w, h).coerceAtLeast(1)
                val targetScale = minOf(q.scale, q.maxDim.toFloat() / maxSide.toFloat())
                val tw = (w * targetScale).roundToInt().coerceIn(96, q.maxDim)
                val th = (h * targetScale).roundToInt().coerceIn(96, q.maxDim)
                if (tw == fboW && th == fboH && lastQuality == q) return
                var ok = true
                for (i in 0..1) {
                    GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, fboTex[i])
                    GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
                    GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
                    GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
                    GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
                    GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, tw, th, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
                    GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo[i])
                    GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, fboTex[i], 0)
                    if (GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) != GLES30.GL_FRAMEBUFFER_COMPLETE) ok = false
                }
                if (!ok) {
                    fboW = 0; fboH = 0
                    GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
                    return
                }
                fboW = tw; fboH = th; lastQuality = q
                clearFbos()
            }

            var lastFrameNs = System.nanoTime()

            while (running) {
                val activeNow = uiActive
                val playNow = playing
                val keepNow = keepAlivePaused
                if (!activeNow || (!playNow && !keepNow && pausedFrames > 75)) {
                    synchronized(wakeLock) {
                        if (running && (!uiActive || (!playing && !keepAlivePaused && pausedFrames > 75))) {
                            try { wakeLock.wait(250L) } catch (_: InterruptedException) {}
                        }
                    }
                    lastFrameNs = System.nanoTime()
                    continue
                }

                val nowNs = System.nanoTime()
                val dt = ((nowNs - lastFrameNs) / 1_000_000_000f).coerceIn(0.004f, 0.055f)
                lastFrameNs = nowNs

                val cfg = curConfig
                val preset = curPreset
                val vw = viewW
                val vh = viewH

                if (sizeDirty || lastQuality != cfg.quality) {
                    sizeDirty = false
                    ensureFbos(vw, vh, cfg.quality)
                }

                val desiredKey = "${preset.id}:${preset.builtInKey}:${preset.customGlsl.hashCode()}"
                if (desiredKey != compiledKey) {
                    compiledKey = desiredKey
                    if (mainProgram != 0) {
                        GLES30.glDeleteProgram(mainProgram)
                        mainProgram = 0
                    }
                    val src = VisualizerShaders.fragmentSourceFor(preset)
                    val built = buildProgram(VisualizerShaders.VERTEX_SHADER, src)
                    if (built.first != 0) {
                        mainProgram = built.first
                        VisualizerStore.reportShaderError(null)
                    } else {
                        VisualizerStore.reportShaderError(built.second ?: "Shader compile error")
                        val fallbackSrc = VisualizerShaders.fragmentSourceFor(VisualizerShaders.builtInPresets.first())
                        mainProgram = buildProgram(VisualizerShaders.VERTEX_SHADER, fallbackSrc).first
                    }
                    if (mainProgram != 0) cacheMainUniforms(mainProgram)
                    clearFbos()
                    frameIdx = 0
                }

                if (mainProgram == 0 || fboW <= 0 || fboH <= 0) {
                    synchronized(wakeLock) { if (running) try { wakeLock.wait(30L) } catch (_: InterruptedException) {} }
                    continue
                }

                // Sample audio from Resona's post-DSP AudioSpectrumBus
                val sens = cfg.sensitivity.coerceIn(0.4f, 2.5f)
                val hasAudio = playNow && AudioSpectrumBus.sampleFrameAt(SystemClock.elapsedRealtime(), rawBars, rawWave)
                if (hasAudio) {
                    pausedFrames = 0
                    val att = 1f - exp(-dt / 0.020f)
                    val rel = 1f - exp(-dt / 0.115f)
                    for (i in 0 until AudioSpectrumBus.BARS) {
                        val t = (rawBars[i] * sens).coerceIn(0f, 1.35f)
                        val c = smoothBars[i]
                        smoothBars[i] = c + (t - c) * (if (t > c) att else rel)
                    }
                    val wK = 1f - exp(-dt / 0.016f)
                    for (i in 0 until AudioSpectrumBus.WAVE_POINTS) {
                        val t = (rawWave[i] * sens).coerceIn(-1.2f, 1.2f)
                        smoothWave[i] = smoothWave[i] + (t - smoothWave[i]) * wK
                    }
                } else {
                    pausedFrames = if (playNow) 0 else (pausedFrames + 1).coerceAtMost(200)
                    val dec = exp(-dt / 0.18f)
                    val idleAmp = if (keepNow) 0.14f else 0f
                    val simF = simTime.toFloat()
                    for (i in 0 until AudioSpectrumBus.BARS) {
                        val idle = if (keepNow) (0.08f + 0.06f * kotlin.math.sin(simF * 1.4f + i * 0.25f)) else 0f
                        smoothBars[i] = smoothBars[i] * dec + idle * (1f - dec)
                    }
                    for (i in 0 until AudioSpectrumBus.WAVE_POINTS) {
                        val idleW = if (keepNow) (idleAmp * kotlin.math.sin(simF * 2.2f + i * 0.22f)) else 0f
                        smoothWave[i] = smoothWave[i] * dec + idleW * (1f - dec)
                    }
                }

                var bSum = 0f; var mSum = 0f; var tSum = 0f
                for (i in 0 until 6) bSum += smoothBars[i]
                for (i in 6 until 22) mSum += smoothBars[i]
                for (i in 22 until 44) tSum += smoothBars[i]
                val bNow = (bSum / 6f).coerceIn(0f, 1.4f)
                val mNow = (mSum / 16f).coerceIn(0f, 1.4f)
                val tNow = (tSum / 22f).coerceIn(0f, 1.4f)
                val eNow = (bNow * 0.45f + mNow * 0.35f + tNow * 0.20f).coerceIn(0f, 1.4f)

                bassSm += (bNow - bassSm) * (1f - exp(-dt / 0.035f))
                bassSlow += (bNow - bassSlow) * (1f - exp(-dt / 0.24f))
                midSm += (mNow - midSm) * (1f - exp(-dt / 0.055f))
                trebleSm += (tNow - trebleSm) * (1f - exp(-dt / 0.045f))
                energySm += (eNow - energySm) * (1f - exp(-dt / 0.065f))
                val punch = ((bNow - bassSlow) * 3.4f).coerceIn(0f, 1.2f)
                beatSm = if (punch > beatSm) punch else (beatSm * exp(-dt / 0.14f))

                // Pack 64x2 audio texture
                audioBytes.position(0)
                for (x in 0 until 64) {
                    val fPos = (x / 63f) * (AudioSpectrumBus.BARS - 1)
                    val i0 = fPos.toInt().coerceIn(0, AudioSpectrumBus.BARS - 2)
                    val fr = fPos - i0
                    val v = (smoothBars[i0] * (1f - fr) + smoothBars[i0 + 1] * fr).coerceIn(0f, 1f)
                    val byteV = (v * 255f).roundToInt().coerceIn(0, 255).toByte()
                    audioBytes.put(byteV); audioBytes.put(byteV); audioBytes.put(byteV); audioBytes.put(255.toByte())
                }
                val wLast = (smoothWave.size - 1).coerceAtLeast(0)
                for (x in 0 until 64) {
                    val wi = if (wLast == 63) x else ((x / 63f) * wLast).roundToInt().coerceIn(0, wLast)
                    val v = (0.5f + smoothWave[wi] * 0.48f).coerceIn(0f, 1f)
                    val byteV = (v * 255f).roundToInt().coerceIn(0, 255).toByte()
                    audioBytes.put(byteV); audioBytes.put(byteV); audioBytes.put(byteV); audioBytes.put(255.toByte())
                }
                audioBytes.position(0)

                GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, audioTex)
                GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, 64, 2, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, audioBytes)

                // Pass 1: Render visualizer into write FBO
                val writeIdx = 1 - readIdx
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo[writeIdx])
                GLES30.glViewport(0, 0, fboW, fboH)
                GLES30.glUseProgram(mainProgram)

                GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, fboTex[readIdx])

                val pCol = primaryArgb
                val sCol = secondaryArgb
                if (uLocRes >= 0) GLES30.glUniform3f(uLocRes, fboW.toFloat(), fboH.toFloat(), 1f)
                if (uLocTime >= 0) GLES30.glUniform1f(uLocTime, simTime.toFloat())
                if (uLocDt >= 0) GLES30.glUniform1f(uLocDt, dt)
                if (uLocFrame >= 0) GLES30.glUniform1i(uLocFrame, frameIdx)
                if (uLocCh0 >= 0) GLES30.glUniform1i(uLocCh0, 0)
                if (uLocCh1 >= 0) GLES30.glUniform1i(uLocCh1, 1)
                if (uLocBass >= 0) GLES30.glUniform1f(uLocBass, bassSm)
                if (uLocMid >= 0) GLES30.glUniform1f(uLocMid, midSm)
                if (uLocTreble >= 0) GLES30.glUniform1f(uLocTreble, trebleSm)
                if (uLocEnergy >= 0) GLES30.glUniform1f(uLocEnergy, energySm)
                if (uLocBeat >= 0) GLES30.glUniform1f(uLocBeat, beatSm)
                if (uLocAccent >= 0) GLES30.glUniform3f(uLocAccent, ((pCol ushr 16) and 0xFF) / 255f, ((pCol ushr 8) and 0xFF) / 255f, (pCol and 0xFF) / 255f)
                if (uLocSec >= 0) GLES30.glUniform3f(uLocSec, ((sCol ushr 16) and 0xFF) / 255f, ((sCol ushr 8) and 0xFF) / 255f, (sCol and 0xFF) / 255f)
                if (uLocSens >= 0) GLES30.glUniform1f(uLocSens, sens)
                if (uLocSpeed >= 0) GLES30.glUniform1f(uLocSpeed, cfg.speed)
                if (uLocBright >= 0) GLES30.glUniform1f(uLocBright, cfg.brightness)
                if (uLocFb >= 0) GLES30.glUniform1f(uLocFb, cfg.feedback)

                GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, quadVbo)
                GLES30.glEnableVertexAttribArray(0)
                GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 0, 0)
                GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)

                // Pass 2: Blit write FBO to screen
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
                GLES30.glViewport(0, 0, vw, vh)
                GLES30.glUseProgram(blitProgram)
                GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, fboTex[writeIdx])
                if (blitTexLoc >= 0) GLES30.glUniform1i(blitTexLoc, 0)
                GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)

                if (!EGL14.eglSwapBuffers(display, surface)) {
                    val err = EGL14.eglGetError()
                    if (err == EGL14.EGL_CONTEXT_LOST || err == EGL14.EGL_BAD_SURFACE || err == EGL14.EGL_BAD_NATIVE_WINDOW) break
                }

                readIdx = writeIdx
                simTime += dt.toDouble(); if (simTime > 43200.0) simTime -= 43200.0
                frameIdx++

                val targetMs = if (!playNow && keepNow) 33L else if (cfg.targetFps <= 35) 33L else 16L
                val spentMs = (System.nanoTime() - nowNs) / 1_000_000L
                val sleepMs = targetMs - spentMs
                if (sleepMs >= 2L) {
                    synchronized(wakeLock) {
                        if (running) try { wakeLock.wait(sleepMs) } catch (_: InterruptedException) {}
                    }
                }
            }
        } catch (_: Throwable) {
        } finally {
            if (mainProgram != 0) runCatching { GLES30.glDeleteProgram(mainProgram) }
            if (blitProgram != 0) runCatching { GLES30.glDeleteProgram(blitProgram) }
            if (quadVbo != 0) runCatching { GLES30.glDeleteBuffers(1, intArrayOf(quadVbo), 0) }
            if (audioTex != 0) runCatching { GLES30.glDeleteTextures(1, intArrayOf(audioTex), 0) }
            runCatching { GLES30.glDeleteTextures(2, fboTex, 0) }
            runCatching { GLES30.glDeleteFramebuffers(2, fbo, 0) }
            if (display != EGL14.EGL_NO_DISPLAY) {
                runCatching { EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT) }
                if (surface != EGL14.EGL_NO_SURFACE) runCatching { EGL14.eglDestroySurface(display, surface) }
                if (context != EGL14.EGL_NO_CONTEXT) runCatching { EGL14.eglDestroyContext(display, context) }
                runCatching { EGL14.eglReleaseThread() }
            }
            if (releaseSurfaceOnExit) {
                runCatching { st.release() }
            }
        }
    }

    private fun buildProgram(vsSrc: String, fsSrc: String): Pair<Int, String?> {
        val vs = compileShader(GLES30.GL_VERTEX_SHADER, vsSrc)
        if (vs.first == 0) return 0 to ("VS: " + (vs.second ?: "error"))
        val fs = compileShader(GLES30.GL_FRAGMENT_SHADER, fsSrc)
        if (fs.first == 0) {
            GLES30.glDeleteShader(vs.first)
            return 0 to ("FS: " + (fs.second ?: "error"))
        }
        val prog = GLES30.glCreateProgram()
        if (prog == 0) {
            GLES30.glDeleteShader(vs.first); GLES30.glDeleteShader(fs.first)
            return 0 to "glCreateProgram failed"
        }
        GLES30.glAttachShader(prog, vs.first)
        GLES30.glAttachShader(prog, fs.first)
        GLES30.glLinkProgram(prog)
        GLES30.glDeleteShader(vs.first)
        GLES30.glDeleteShader(fs.first)
        val linkStatus = IntArray(1)
        GLES30.glGetProgramiv(prog, GLES30.GL_LINK_STATUS, linkStatus, 0)
        if (linkStatus[0] == 0) {
            val log = GLES30.glGetProgramInfoLog(prog)
            GLES30.glDeleteProgram(prog)
            return 0 to ("Link: " + log)
        }
        return prog to null
    }

    private fun compileShader(type: Int, src: String): Pair<Int, String?> {
        val sh = GLES30.glCreateShader(type)
        if (sh == 0) return 0 to "glCreateShader failed"
        GLES30.glShaderSource(sh, src)
        GLES30.glCompileShader(sh)
        val status = IntArray(1)
        GLES30.glGetShaderiv(sh, GLES30.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES30.glGetShaderInfoLog(sh)
            GLES30.glDeleteShader(sh)
            return 0 to log
        }
        return sh to null
    }
}
