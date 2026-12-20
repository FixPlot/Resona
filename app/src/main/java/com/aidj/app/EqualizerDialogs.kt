package com.aidj.app

import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.*

internal val BAND_PALETTE = listOf(
    Color(0xFFF43F5E), // Rose
    Color(0xFF38BDF8), // Sky
    Color(0xFF34D399), // Emerald
    Color(0xFFFBBF24), // Amber
    Color(0xFFA78BFA), // Violet
    Color(0xFFFB7185), // Coral
    Color(0xFF2DD4BF), // Teal
    Color(0xFF60A5FA)  // Blue
)

internal data class NumericEditRequest(
    val title: String,
    val unit: String,
    val initialText: String,
    val min: Float,
    val max: Float,
    val defaultValue: Float,
    val onApply: (Float) -> Unit
)

internal fun bandColor(b: EqBand): Color = BAND_PALETTE[b.colorIndex.mod(BAND_PALETTE.size)]

internal fun logToNorm(value: Float, minV: Float, maxV: Float): Float =
    (ln(value.coerceIn(minV, maxV) / minV.toDouble()) / ln(maxV.toDouble() / minV.toDouble())).toFloat().coerceIn(0f, 1f)

internal fun normToLog(norm: Float, minV: Float, maxV: Float): Float =
    (minV.toDouble() * (maxV.toDouble() / minV.toDouble()).pow(norm.coerceIn(0f, 1f).toDouble())).toFloat().coerceIn(minV, maxV)

internal fun freqToNorm(freqHz: Float): Float = logToNorm(freqHz, 20f, 20000f)
internal fun normToFreq(norm: Float): Float = normToLog(norm, 20f, 20000f)
internal fun qToNorm(q: Float): Float = logToNorm(q, 0.1f, 12f)
internal fun normToQ(norm: Float): Float = normToLog(norm, 0.1f, 12f)

internal fun fmtFreq(hz: Float): String = when {
    hz < 1000f -> "${hz.roundToInt()} Hz"
    hz < 10000f -> {
        val khz = (hz / 100f).roundToInt() / 10f
        if (abs(khz - khz.roundToInt()) < 0.05f) "${khz.roundToInt()} kHz"
        else String.format(Locale.US, "%.1f kHz", khz)
    }
    else -> "${(hz / 1000f).roundToInt()} kHz"
}

internal fun fmtFreqShort(hz: Float): String = when {
    hz < 1000f -> "${hz.roundToInt()}"
    else -> {
        val khz = (hz / 100f).roundToInt() / 10f
        if (abs(khz - khz.roundToInt()) < 0.05f) "${khz.roundToInt()}K"
        else String.format(Locale.US, "%.1fK", khz)
    }
}

internal fun fmtMs(ms: Float): String =
    if (ms < 100f) String.format(Locale.US, "%.1f ms", ms) else "${ms.roundToInt()} ms"

internal fun routeLabel(route: AudioOutputRoute, devName: String, en: Boolean): String = when (route) {
    AudioOutputRoute.BLUETOOTH -> if (devName.isNotBlank()) "BT · $devName" else "Bluetooth"
    AudioOutputRoute.WIRED -> if (devName.isNotBlank()) (if (en) "Wired · $devName" else "Провод · $devName") else (if (en) "Wired / USB" else "Проводные / USB")
    AudioOutputRoute.SPEAKER -> if (en) "Speaker" else "Динамик"
}

internal fun fmtPlain(v: Float, decimals: Int = 1): String =
    if (decimals == 0) v.roundToInt().toString()
    else String.format(Locale.US, "%.${decimals}f", v)

@Composable
internal fun NumericValueDialog(
    req: NumericEditRequest,
    accent: Color,
    onDismiss: () -> Unit
) {
    val rc = LocalResonaColors.current
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    val view = LocalView.current
    var text by remember(req) { mutableStateOf(req.initialText) }
    val focusReq = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(80); runCatching { focusReq.requestFocus() } }

    fun submit() {
        val parsed = text.trim().replace(',', '.').toFloatOrNull()
        if (parsed != null) {
            req.onApply(parsed.coerceIn(req.min, req.max))
            Haptics.snap(ctx, view)
            onDismiss()
        }
    }

    val rangeHint = "${fmtPlain(req.min, if (req.min % 1f == 0f) 0 else 1)} .. ${fmtPlain(req.max, if (req.max % 1f == 0f) 0 else 1)} ${req.unit}".trim()

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = rc.dialogBg,
        titleContentColor = rc.ink,
        textContentColor = rc.ink,
        title = {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text(req.title, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                Text(rangeHint, color = rc.ink.copy(alpha = 0.45f), fontSize = 11.sp)
            }
        },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { s ->
                    if (s.length <= 10 && s.all { it.isDigit() || it == '.' || it == ',' || it == '-' || it == '+' }) {
                        text = s
                    }
                },
                singleLine = true,
                suffix = if (req.unit.isNotEmpty()) {
                    { Text(req.unit, color = accent, fontSize = 12.sp, fontWeight = FontWeight.Bold) }
                } else null,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submit() }),
                shape = RoundedCornerShape(12.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = accent, unfocusedBorderColor = rc.ink.copy(alpha = 0.22f),
                    focusedTextColor = rc.ink, unfocusedTextColor = rc.ink, cursorColor = accent
                ),
                modifier = Modifier.fillMaxWidth().focusRequester(focusReq)
            )
        },
        confirmButton = {
            Button(
                onClick = { submit() },
                colors = ButtonDefaults.buttonColors(containerColor = accent)
            ) { Text("OK", color = onAccentColor(accent), fontWeight = FontWeight.Bold) }
        },
        dismissButton = {
            Row {
                TextButton(onClick = {
                    req.onApply(req.defaultValue)
                    Haptics.snap(ctx, view)
                    onDismiss()
                }) { Text(if (en) "Reset" else "Сброс", color = accent, fontWeight = FontWeight.SemiBold) }
                TextButton(onClick = onDismiss) {
                    Text(if (en) "Cancel" else "Отмена", color = rc.ink.copy(alpha = 0.65f))
                }
            }
        }
    )
}

@Composable
internal fun ValueBadgeChip(
    text: String,
    color: Color,
    enabled: Boolean,
    editable: Boolean
) {
    val rc = LocalResonaColors.current
    if (editable && enabled) {
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(7.dp))
                .background(color.copy(alpha = 0.14f))
                .border(0.6.dp, color.copy(alpha = 0.34f), RoundedCornerShape(7.dp))
                .padding(horizontal = 7.dp, vertical = 2.dp)
        ) {
            Text(text, color = color, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        }
    } else {
        Text(
            text,
            color = if (enabled) color else rc.ink.copy(alpha = 0.35f),
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold
        )
    }
}

internal fun fmtDb(db: Float): String =
    if (abs(db) < 0.05f) "0.0 dB" else String.format(Locale.US, "%+.1f dB", db)

@Composable
internal fun ToneShelfTuningDialog(isBass: Boolean, cfg: EqConfig, accent: Color, onDismiss: () -> Unit) {
    val rc = LocalResonaColors.current
    val en = LocalStrings.current.isEn; val ctx = LocalContext.current; val view = LocalView.current
    val freq = if (isBass) cfg.bassFreqHz else cfg.trebleFreqHz
    val qVal = if (isBass) cfg.bassQ else cfg.trebleQ
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = rc.dialogBg, titleContentColor = rc.ink, textContentColor = rc.ink,
        title = { Text(if (isBass) (if (en) "Bass Tone Shelf" else "Полка тембра: Бас") else (if (en) "Treble Tone Shelf" else "Полка тембра: Верха"), fontSize = 16.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                ParamSliderRow(if (en) "Cutoff Frequency" else "Частота среза", fmtFreq(freq), freq, if (isBass) 40f..200f else 4000f..16000f, accent, true) { v ->
                    val r = if (isBass) (v / 5f).roundToInt() * 5f else (v / 100f).roundToInt() * 100f
                    EqStore.update { if (isBass) it.copy(bassFreqHz = r) else it.copy(trebleFreqHz = r) }
                }
                ParamSliderRow(if (en) "Slope (Q)" else "Крутизна (Q)", String.format(Locale.US, "%.2f", qVal), qVal, 0.40f..1.50f, accent, true, snapTarget = 0.85f) { v ->
                    val r = (v * 20f).roundToInt() / 20f
                    EqStore.update { if (isBass) it.copy(bassQ = r) else it.copy(trebleQ = r) }
                }
            }
        },
        confirmButton = { Button(onClick = { Haptics.tick(ctx, view); onDismiss() }, colors = ButtonDefaults.buttonColors(containerColor = accent)) { Text("OK", color = onAccentColor(accent), fontWeight = FontWeight.Bold) } },
        dismissButton = { TextButton(onClick = { Haptics.snap(ctx, view); EqStore.update { if (isBass) it.copy(bassFreqHz = 95f, bassQ = 0.85f) else it.copy(trebleFreqHz = 8500f, trebleQ = 0.85f) } }) { Text(if (en) "Reset" else "Сброс", color = accent, fontWeight = FontWeight.SemiBold) } }
    )
}
