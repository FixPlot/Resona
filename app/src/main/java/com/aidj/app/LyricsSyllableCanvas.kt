package com.aidj.app

import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URLEncoder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

internal enum class VocalPhase { NOT_SUNG, ACTIVE, SUNG }

@Immutable
private data class PositionedSyl(
    val syl: LyricSyllable,
    val layout: TextLayoutResult,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val rowStartX: Float,
    val rowWidth: Float
)

@Immutable
private data class PositionedWord(
    val startMs: Long,
    val endMs: Long,
    val centerX: Float,
    val centerY: Float,
    val items: List<PositionedSyl>
)

@Immutable
private data class MeasuredSyllableBlock(
    val words: List<PositionedWord>,
    val totalHeightPx: Float
)

private class TempWord(
    val startMs: Long,
    val endMs: Long,
    val syls: List<Pair<LyricSyllable, TextLayoutResult>>,
    val width: Float
)

@Composable
internal fun SyllableCanvasLine(
    syllables: List<LyricSyllable>,
    textMeasurer: TextMeasurer,
    phase: VocalPhase,
    isParentHighlighted: Boolean,
    isRight: Boolean,
    fontSize: TextUnit,
    lineHeight: TextUnit,
    baseDimAlpha: Float = 0.36f,
    brightAlpha: Float = 1.0f,
    contentAlpha: Float = 1.0f,
    posState: LongState,
    isCenter: Boolean = false,
    fontFamily: FontFamily = FontFamily.Default,
    fontWeight: FontWeight = FontWeight.ExtraBold,
    letterSpacing: TextUnit = 0.sp,
    highlightStyle: LyricsHighlightStyle = LyricsHighlightStyle.WHITE,
    accent: Color = Color.White,
    glowLevel: LyricsGlowLevel = LyricsGlowLevel.SOFT,
    bounce: Boolean = true
) {
    val density = LocalDensity.current
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val maxWidthPx = with(density) { maxWidth.toPx() }.coerceAtLeast(64f)
        val lineStepPx = with(density) { maxOf(lineHeight.toPx(), fontSize.toPx() * 1.24f) }
        val minSpacePx = with(density) { fontSize.toPx() * 0.25f }

        val block = remember(syllables, maxWidthPx.roundToInt(), fontSize, lineHeight, isRight, isCenter, fontFamily, fontWeight, letterSpacing) {
            val style = TextStyle(
                fontSize = fontSize,
                lineHeight = lineHeight,
                fontWeight = fontWeight,
                fontFamily = fontFamily,
                letterSpacing = letterSpacing,
                color = Color.White
            )
            val unbounded = Constraints()
            val spaceW = textMeasurer.measure(" ", style = style, maxLines = 1, constraints = unbounded)
                .size.width.toFloat().coerceAtLeast(minSpacePx)

            fun measureOrSplit(s: LyricSyllable): List<Pair<LyricSyllable, TextLayoutResult>> {
                val full = textMeasurer.measure(s.text, style = style, maxLines = 1, constraints = unbounded)
                if (full.size.width <= maxWidthPx || s.text.length <= 2) return listOf(s to full)
                val out = ArrayList<Pair<LyricSyllable, TextLayoutResult>>()
                val totalLen = s.text.length
                val totalDur = (s.endMs - s.startMs).coerceAtLeast(0L)
                var pos = 0
                while (pos < totalLen) {
                    var lo = pos + 1
                    var hi = totalLen
                    var bestEnd = pos + 1
                    while (lo <= hi) {
                        val mid = (lo + hi) ushr 1
                        val m = textMeasurer.measure(s.text.substring(pos, mid), style = style, maxLines = 1, constraints = unbounded)
                        if (m.size.width <= maxWidthPx) { bestEnd = mid; lo = mid + 1 } else { hi = mid - 1 }
                    }
                    if (bestEnd < totalLen) {
                        val dash = s.text.lastIndexOf('-', bestEnd - 1)
                        if (dash > pos) bestEnd = dash + 1
                    }
                    val piece = s.text.substring(pos, bestEnd)
                    val pStart = s.startMs + (totalDur * pos) / totalLen
                    val pEnd = if (bestEnd >= totalLen) s.endMs else (s.startMs + (totalDur * bestEnd) / totalLen)
                    val subSyl = LyricSyllable(
                        text = piece,
                        startMs = pStart,
                        endMs = maxOf(pStart + 40L, pEnd),
                        spaceAfter = if (bestEnd >= totalLen) s.spaceAfter else false
                    )
                    val subLay = textMeasurer.measure(piece, style = style, maxLines = 1, constraints = unbounded)
                    out.add(subSyl to subLay)
                    pos = bestEnd
                }
                return out
            }

            // 1. Group syllables into cohesive words, breaking over-wide words cleanly at syllable boundaries
            val rawWords = ArrayList<TempWord>()
            var curList = ArrayList<Pair<LyricSyllable, TextLayoutResult>>()
            var curW = 0f

            fun flushWord() {
                if (curList.isEmpty()) return
                if (curW <= maxWidthPx || curList.size == 1) {
                    rawWords.add(TempWord(curList.first().first.startMs, curList.last().first.endMs, curList.toList(), curW))
                } else {
                    var part = ArrayList<Pair<LyricSyllable, TextLayoutResult>>()
                    var partW = 0f
                    for (pair in curList) {
                        val pw = pair.second.size.width.toFloat()
                        if (part.isNotEmpty() && partW + pw > maxWidthPx) {
                            rawWords.add(TempWord(part.first().first.startMs, part.last().first.endMs, part.toList(), partW))
                            part = ArrayList()
                            partW = 0f
                        }
                        part.add(pair)
                        partW += pw
                    }
                    if (part.isNotEmpty()) {
                        rawWords.add(TempWord(part.first().first.startMs, part.last().first.endMs, part.toList(), partW))
                    }
                }
                curList = ArrayList()
                curW = 0f
            }

            for (s in syllables) {
                for ((subS, res) in measureOrSplit(s)) {
                    curList.add(subS to res)
                    curW += res.size.width.toFloat()
                    if (subS.spaceAfter) flushWord()
                }
            }
            flushWord()

            // 2. Wrap words/chunks into visual rows
            val rows = ArrayList<Pair<Float, List<TempWord>>>()
            var rowWords = ArrayList<TempWord>()
            var rowW = 0f
            for (tw in rawWords) {
                val needed = if (rowWords.isEmpty()) tw.width else (rowW + spaceW + tw.width)
                if (rowWords.isNotEmpty() && needed > maxWidthPx) {
                    rows.add(rowW to rowWords)
                    rowWords = ArrayList()
                    rowWords.add(tw)
                    rowW = tw.width
                } else {
                    if (rowWords.isNotEmpty()) rowW += spaceW
                    rowWords.add(tw)
                    rowW += tw.width
                }
            }
            if (rowWords.isNotEmpty()) rows.add(rowW to rowWords)

            // 3. Position every word & syllable
            val positionedWords = ArrayList<PositionedWord>(rawWords.size)
            rows.forEachIndexed { rIdx, (rWidth, rWords) ->
                val y = rIdx * lineStepPx
                val rowStart = when {
                    isRight -> (maxWidthPx - rWidth).coerceAtLeast(0f)
                    isCenter -> ((maxWidthPx - rWidth) * 0.5f).coerceAtLeast(0f)
                    else -> 0f
                }
                val safeRowW = rWidth.coerceAtLeast(1f)
                var cx = rowStart
                for (tw in rWords) {
                    val wordStartX = cx
                    val items = ArrayList<PositionedSyl>(tw.syls.size)
                    var maxH = lineStepPx
                    for ((syl, layout) in tw.syls) {
                        val w = layout.size.width.toFloat()
                        val h = layout.size.height.toFloat()
                        if (h > maxH) maxH = h
                        items.add(PositionedSyl(syl, layout, cx, y, w, h, rowStart, safeRowW))
                        cx += w
                    }
                    positionedWords.add(PositionedWord(tw.startMs, tw.endMs, wordStartX + tw.width * 0.5f, y + maxH * 0.72f, items))
                    cx += spaceW
                }
            }

            val totalH = (rows.size * lineStepPx).coerceAtLeast(lineStepPx)
            MeasuredSyllableBlock(positionedWords, totalH)
        }

        val heightDp = with(density) { block.totalHeightPx.toDp() }
        val liftMaxPx = with(density) { 2.7.dp.toPx() }
        val aBright = (brightAlpha * contentAlpha).coerceIn(0f, 1f)
        val dimCol = Color.White.copy(alpha = (baseDimAlpha * contentAlpha).coerceIn(0f, 1f))
        val whiteBright = Color.White.copy(alpha = aBright)
        val vividAcc = remember(accent) {
            val hsv = FloatArray(3)
            android.graphics.Color.colorToHSV(accent.toArgb(), hsv)
            if (hsv[1] > 0.06f) hsv[1] = maxOf(hsv[1], 0.58f).coerceAtMost(0.95f)
            hsv[2] = hsv[2].coerceIn(0.84f, 1.0f)
            Color(android.graphics.Color.HSVToColor(hsv))
        }
        val accBright = vividAcc.copy(alpha = aBright)
        val glowBase = when (highlightStyle) {
            LyricsHighlightStyle.WHITE -> Color.White
            LyricsHighlightStyle.ACCENT -> vividAcc
            LyricsHighlightStyle.GRADIENT -> lerp(Color.White, vividAcc, 0.55f)
        }
        val glowShadows = remember(glowBase, glowLevel) {
            if (glowLevel == LyricsGlowLevel.OFF) null
            else Array(8) { i -> Shadow(glowBase.copy(alpha = glowLevel.alphaMult * ((i + 1) / 8f)), Offset.Zero, glowLevel.blurRadius) }
        }

        Canvas(modifier = Modifier.fillMaxWidth().height(heightDp)) {
            if (phase != VocalPhase.ACTIVE) {
                val keepGrad = isParentHighlighted && phase == VocalPhase.SUNG && highlightStyle == LyricsHighlightStyle.GRADIENT
                val staticCol = when {
                    !isParentHighlighted -> whiteBright
                    phase == VocalPhase.NOT_SUNG -> dimCol
                    highlightStyle == LyricsHighlightStyle.ACCENT -> accBright
                    else -> whiteBright
                }
                for (w in block.words) for (it in w.items) {
                    if (keepGrad) {
                        val u0 = ((it.x - it.rowStartX) / it.rowWidth).coerceIn(0f, 1f)
                        val u1 = ((it.x + it.width - it.rowStartX) / it.rowWidth).coerceIn(u0, 1f)
                        val c0 = lerp(whiteBright, accBright, u0)
                        val c1 = lerp(whiteBright, accBright, u1)
                        withTransform({ translate(left = it.x, top = it.y) }) {
                            drawText(it.layout, brush = Brush.horizontalGradient(0f to c0, 1f to c1, startX = 0f, endX = it.width.coerceAtLeast(1f)), topLeft = Offset.Zero)
                        }
                    } else {
                        drawText(it.layout, color = staticCol, topLeft = Offset(it.x, it.y))
                    }
                }
                return@Canvas
            }

            val now = posState.longValue
            for (word in block.words) {
                for (item in word.items) {
                    val sDur = (item.syl.endMs - item.syl.startMs).coerceAtLeast(70L).toFloat()
                    val p = ((now - item.syl.startMs).toFloat() / sDur).coerceIn(0f, 1f)
                    val sRawEnv = syllableLiftEnv(now, item.syl.startMs, item.syl.endMs, sDur)
                    val liftEnv = if (bounce) sRawEnv else 0f
                    val liftY = -liftEnv * liftMaxPx
                    val sc = 1f + liftEnv * (if (sDur >= 420f) 0.052f else 0.032f)

                    val edge = 0.18f
                    val lead = -edge + p * (1f + edge * 2f)
                    val s0 = (lead - edge).coerceIn(0f, 1f)
                    val s1 = (lead + edge).coerceIn(0f, 1f)
                    val sh = if (glowShadows != null && sRawEnv > 0.05f && p > 0.08f && contentAlpha > 0.65f) {
                        glowShadows[((sRawEnv * p) * 7.99f).toInt().coerceIn(0, 7)]
                    } else null

                    val u0 = ((item.x - item.rowStartX) / item.rowWidth).coerceIn(0f, 1f)
                    val u1 = ((item.x + item.width - item.rowStartX) / item.rowWidth).coerceIn(u0, 1f)
                    val cLeft = when (highlightStyle) {
                        LyricsHighlightStyle.WHITE -> whiteBright
                        LyricsHighlightStyle.ACCENT -> accBright
                        LyricsHighlightStyle.GRADIENT -> lerp(whiteBright, accBright, u0)
                    }
                    val cRight = when (highlightStyle) {
                        LyricsHighlightStyle.WHITE -> whiteBright
                        LyricsHighlightStyle.ACCENT -> accBright
                        LyricsHighlightStyle.GRADIENT -> lerp(whiteBright, accBright, u1)
                    }

                    fun paintSyl() {
                        when {
                            s1 <= 0.002f -> drawText(item.layout, color = dimCol, topLeft = Offset(item.x, item.y))
                            s0 >= 0.998f -> if (highlightStyle == LyricsHighlightStyle.GRADIENT) {
                                withTransform({ translate(left = item.x, top = item.y) }) {
                                    drawText(item.layout, brush = Brush.horizontalGradient(0f to cLeft, 1f to cRight, startX = 0f, endX = item.width.coerceAtLeast(1f)), topLeft = Offset.Zero, shadow = sh)
                                }
                            } else {
                                drawText(item.layout, color = cLeft, topLeft = Offset(item.x, item.y), shadow = sh)
                            }
                            else -> withTransform({ translate(left = item.x, top = item.y) }) {
                                val wPx = item.width.coerceAtLeast(1f)
                                val brush = if (s0 <= 0.002f) {
                                    val st1 = s1.coerceIn(0.003f, 0.999f)
                                    val leadCol = lerp(dimCol, cLeft, (s1 / (edge * 2f)).coerceIn(0f, 1f))
                                    Brush.horizontalGradient(0f to leadCol, st1 to dimCol, 1f to dimCol, startX = 0f, endX = wPx)
                                } else {
                                    val st0 = s0.coerceIn(0.002f, 0.995f)
                                    val st1 = s1.coerceIn(st0 + 0.002f, 0.999f)
                                    Brush.horizontalGradient(0f to cLeft, st0 to lerp(cLeft, cRight, st0), st1 to dimCol, 1f to dimCol, startX = 0f, endX = wPx)
                                }
                                drawText(item.layout, brush = brush, topLeft = Offset.Zero, shadow = sh)
                            }
                        }
                    }

                    if (liftEnv > 0.004f) {
                        withTransform({
                            translate(top = liftY)
                            scale(sc, sc, pivot = Offset(item.x + item.width * 0.5f, item.y + item.height * 0.72f))
                        }) { paintSyl() }
                    } else {
                        paintSyl()
                    }
                }
            }
        }
    }
}

private fun syllableLiftEnv(now: Long, startMs: Long, endMs: Long, dur: Float): Float {
    if (now < startMs) return 0f
    return if (now <= endMs) {
        val p = ((now - startMs).toFloat() / dur).coerceIn(0f, 1f)
        val rise = (p / 0.28f).coerceIn(0f, 1f)
        sin(rise * (PI / 2.0)).toFloat()
    } else {
        val post = ((now - endMs).toFloat() / 280f).coerceIn(0f, 1f)
        (1f - post) * (1f - post)
    }
}
