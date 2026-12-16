package com.aidj.app

import android.os.SystemClock
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.isActive
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin

@Composable
internal fun CoverPulseHalo(
    enabled: Boolean,
    isPlaying: Boolean,
    isUiActive: Boolean,
    isPcRemote: Boolean,
    accent: Color,
    secondary: Color,
    cornerDp: Float = 22f,
    coverScale: Float = 1f,
    isScrollingProvider: () -> Boolean = { false },
    pageOffsetProvider: () -> Float = { 0f },
    modifier: Modifier = Modifier
) {
    if (!enabled) return

    val needSpectrum = isPlaying && isUiActive && !isPcRemote
    DisposableEffect(needSpectrum) {
        if (needSpectrum) AudioSpectrumBus.registerObserver()
        onDispose {
            if (needSpectrum) AudioSpectrumBus.unregisterObserver()
        }
    }

    val bars = remember { FloatArray(AudioSpectrumBus.BARS) }
    val presenceRef = remember { floatArrayOf(0f) }
    val pulseRef = remember { floatArrayOf(0f) }
    val baseBassRef = remember { floatArrayOf(0.20f) }
    val phaseRef = remember { floatArrayOf(0f) }
    val swipeVisRef = remember { floatArrayOf(1f) }
    val frameTick = remember { mutableIntStateOf(0) }

    val isScrollState = rememberUpdatedState(isScrollingProvider)
    val pageOffsetState = rememberUpdatedState(pageOffsetProvider)

    LaunchedEffect(isPlaying, isUiActive, isPcRemote) {
        if (!isUiActive) {
            if (!isPlaying) {
                presenceRef[0] = 0f
                pulseRef[0] = 0f
                frameTick.intValue = frameTick.intValue + 1
            }
            return@LaunchedEffect
        }
        var lastNs = 0L
        while (isActive) {
            var keepRunning = false
            withFrameNanos { now ->
                val dt = if (lastNs == 0L) 0.016f else ((now - lastNs) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
                lastNs = now

                val tgtPresence = if (isPlaying) 1f else 0f
                val presAlpha = 1f - exp(-dt / (if (isPlaying) 0.20f else 0.18f))
                presenceRef[0] = presenceRef[0] + (tgtPresence - presenceRef[0]) * presAlpha
                if (!isPlaying && presenceRef[0] < 0.003f) presenceRef[0] = 0f

                val scrollingNow = isScrollState.value()
                val offAbs = abs(pageOffsetState.value())
                val hideForSwipe = scrollingNow || offAbs > 0.006f
                if (hideForSwipe) {
                    val vanishK = 1f - exp(-dt / 0.016f)
                    val nextV = swipeVisRef[0] * (1f - vanishK)
                    swipeVisRef[0] = if (nextV < 0.01f) 0f else nextV
                } else {
                    val bloomK = 1f - exp(-dt / 0.17f)
                    val nextV = swipeVisRef[0] + (1f - swipeVisRef[0]) * bloomK
                    swipeVisRef[0] = if (nextV > 0.995f) 1f else nextV
                }

                if (isPlaying) {
                    val targetPulse = if (!isPcRemote) {
                        if (AudioSpectrumBus.sampleAt(SystemClock.elapsedRealtime(), bars)) {
                            var subSum = 0f
                            for (i in 0..5) subSum += bars[i]
                            var bodySum = 0f
                            for (i in 6..11) bodySum += bars[i]
                            val rawBass = ((subSum / 6f) * 0.60f + (bodySum / 6f) * 0.40f).coerceIn(0f, 1f)
                            val baseAlpha = 1f - exp(-dt / 0.60f)
                            baseBassRef[0] = baseBassRef[0] + (rawBass - baseBassRef[0]) * baseAlpha
                            val punch = ((rawBass - baseBassRef[0] * 0.78f) * 2.65f).coerceIn(0f, 1f)
                            (rawBass * 0.54f + punch * 0.72f).coerceIn(0f, 1f)
                        } else {
                            pulseRef[0] * exp(-dt / 0.20f)
                        }
                    } else {
                        (0.28f + 0.20f * sin(phaseRef[0] * 1.7f)).coerceIn(0f, 1f)
                    }
                    val k = if (targetPulse > pulseRef[0]) (1f - exp(-dt / 0.024f)) else (1f - exp(-dt / 0.175f))
                    pulseRef[0] = (pulseRef[0] + (targetPulse - pulseRef[0]) * k).coerceIn(0f, 1f)
                    phaseRef[0] = (phaseRef[0] + dt * (0.55f + pulseRef[0] * 1.05f)) % 628.3185f
                } else {
                    val nextP = pulseRef[0] * exp(-dt / 0.13f)
                    pulseRef[0] = if (nextP < 0.003f) 0f else nextP
                }

                frameTick.intValue = frameTick.intValue + 1
                keepRunning = isPlaying || presenceRef[0] > 0f || pulseRef[0] > 0f
            }
            if (!keepRunning) break
        }
    }

    val accentState = rememberUpdatedState(accent)
    val secondaryState = rememberUpdatedState(secondary)
    val cornerState = rememberUpdatedState(cornerDp)
    val scaleState = rememberUpdatedState(coverScale)

    Spacer(
        modifier = modifier.drawWithCache {
            val acc = accentState.value
            val glowMain = lerp(acc, Color.White, 0.14f)
            val glowSub = lerp(secondaryState.value, acc, 0.62f)
            val rimCol = lerp(acc, Color.White, 0.34f)
            val ctr = Offset(size.width / 2f, size.height / 2f)
            val cornerPx = cornerState.value.dp.toPx()
            val cornerRad = CornerRadius(cornerPx, cornerPx)
            val minSpreadPx = 9.dp.toPx()
            val maxExtraPx = 17.dp.toPx()
            val rimStrokePx = 2.8.dp.toPx()

            val contourBrush = Brush.linearGradient(
                colors = listOf(glowMain, glowSub, glowMain),
                start = Offset.Zero,
                end = Offset(size.width, size.height)
            )

            onDrawBehind {
                @Suppress("UNUSED_VARIABLE")
                val tick = frameTick.intValue
                val offAbs = abs(pageOffsetState.value())
                val instantOffFade = (1f - offAbs * 24f).coerceIn(0f, 1f)
                val vis = (swipeVisRef[0] * instantOffFade).coerceIn(0f, 1f)
                if (vis <= 0.008f) return@onDrawBehind

                val pres = presenceRef[0]
                val p = pulseRef[0]
                if (pres <= 0.004f && p <= 0.004f) return@onDrawBehind

                val coverSc = scaleState.value
                val spreadPx = minSpreadPx + maxExtraPx * p
                val energyAlpha = ((pres * 0.34f + p * 0.78f).coerceIn(0f, 1.15f)) * vis
                val rimAlpha = ((pres * 0.16f + p * 0.44f).coerceIn(0f, 0.60f)) * vis

                withTransform({
                    scale(scaleX = coverSc, scaleY = coverSc, pivot = ctr)
                }) {
                    val layers = 12
                    val weightNorm = 5.4f
                    for (k in layers - 1 downTo 0) {
                        val u = (k + 1).toFloat() / layers.toFloat()
                        val halfW = spreadPx * (0.28f * u + 0.72f * u * u)
                        val wFactor = 1f - 0.78f * u
                        val layerAlpha = (energyAlpha * wFactor / weightNorm).coerceIn(0f, 0.28f)
                        if (layerAlpha > 0.002f) {
                            drawRoundRect(
                                brush = contourBrush,
                                topLeft = Offset.Zero,
                                size = size,
                                cornerRadius = cornerRad,
                                alpha = layerAlpha,
                                style = Stroke(width = halfW * 2f)
                            )
                        }
                    }

                    if (rimAlpha > 0.003f) {
                        drawRoundRect(
                            color = rimCol,
                            topLeft = Offset.Zero,
                            size = size,
                            cornerRadius = cornerRad,
                            alpha = rimAlpha,
                            style = Stroke(width = rimStrokePx)
                        )
                    }
                }
            }
        }
    )
}
