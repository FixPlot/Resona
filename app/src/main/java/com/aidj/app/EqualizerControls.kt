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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.*

@Composable
internal fun CompactParamSlider(
    label: String,
    valueText: String,
    value: Float,
    color: Color,
    modifier: Modifier = Modifier,
    onValueClick: (() -> Unit)? = null,
    onChange: (Float) -> Unit
) {
    val rc = LocalResonaColors.current
    Column(modifier.padding(top = 2.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .then(if (onValueClick != null) Modifier.clickable { onValueClick() } else Modifier)
                .padding(vertical = 3.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(label, color = rc.ink.copy(alpha = 0.80f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(end = 4.dp))
            ValueBadgeChip(valueText, color, enabled = true, editable = onValueClick != null)
        }
        Slider(
            value = value.coerceIn(0f, 1f),
            onValueChange = onChange,
            valueRange = 0f..1f,
            colors = SliderDefaults.colors(
                thumbColor = color,
                activeTrackColor = color,
                inactiveTrackColor = rc.ink.copy(alpha = if (rc.isLight) 0.22f else 0.14f)
            ),
            modifier = Modifier.fillMaxWidth().height(28.dp)
        )
    }
}

@Composable
internal fun GraphicFaderBank(
    cfg: EqConfig,
    accent: Color,
    activeBand: Int,
    faderHeight: Dp = 192.dp,
    onActiveBandChange: (Int) -> Unit,
    onRequestNumericEdit: (NumericEditRequest) -> Unit
) {
    val rc = LocalResonaColors.current
    val ctx = LocalContext.current
    val view = LocalView.current
    val bandsRef by rememberUpdatedState(cfg.bands)
    var lastTapBand by remember { mutableIntStateOf(-1) }
    var lastTapMs by remember { mutableLongStateOf(0L) }

    Column(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(rc.cardBg)
            .border(0.6.dp, rc.cardBorder, RoundedCornerShape(14.dp))
            .padding(horizontal = 6.dp, vertical = 10.dp)
    ) {
        Canvas(
            modifier = Modifier.fillMaxWidth().height(faderHeight)
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        val padY = 12.dp.toPx()
                        val trackH = (size.height - padY * 2f).coerceAtLeast(1f)
                        val downBand = ((down.position.x / size.width) * 10f).toInt().coerceIn(0, 9)
                        val now = System.currentTimeMillis()
                        val isDoubleTap = (downBand == lastTapBand && now - lastTapMs < 300L)
                        lastTapBand = downBand
                        lastTapMs = now

                        fun applyTouch(pos: Offset) {
                            val idx = ((pos.x / size.width) * 10f).toInt().coerceIn(0, 9)
                            onActiveBandChange(idx)
                            val norm = 1f - ((pos.y - padY) / trackH).coerceIn(0f, 1f)
                            val rawDb = norm * 24f - 12f
                            val snapped = if (abs(rawDb) < 0.45f) 0f else (rawDb * 2f).roundToInt() / 2f
                            val prev = bandsRef[idx]
                            if (abs(prev - snapped) >= 0.25f) {
                                if (snapped == 0f && prev != 0f) {
                                    Haptics.snap(ctx, view)
                                }
                                EqStore.setBand(idx, snapped)
                            }
                        }

                        if (isDoubleTap) {
                            onActiveBandChange(downBand)
                            EqStore.setBand(downBand, 0f)
                            Haptics.snap(ctx, view)
                            lastTapBand = -1
                        } else {
                            applyTouch(down.position)
                        }

                        var moved = false
                        while (true) {
                            val ev = awaitPointerEvent()
                            val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                            if (!ch.pressed) {
                                ch.consume()
                                break
                            }
                            ch.consume()
                            if (!isDoubleTap || moved || (ch.position - down.position).getDistance() > 14f) {
                                moved = true
                                applyTouch(ch.position)
                            }
                        }
                        onActiveBandChange(-1)
                    }
                }
        ) {
            val padY = 12.dp.toPx()
            val trackH = size.height - padY * 2f
            val midY = padY + trackH / 2f
            val slotW = size.width / 10f
            val trackW = 4.dp.toPx()
            val onAlpha = if (cfg.eqEnabled) 1f else 0.42f

            drawLine(
                rc.ink.copy(alpha = 0.12f),
                Offset(slotW * 0.3f, midY), Offset(size.width - slotW * 0.3f, midY),
                strokeWidth = 1.dp.toPx()
            )

            for (i in 0 until 10) {
                val cx = slotW * (i + 0.5f)
                val db = cfg.bands.getOrElse(i) { 0f }.coerceIn(-12f, 12f)
                val norm = (db + 12f) / 24f
                val thumbY = padY + (1f - norm) * trackH
                val isAct = i == activeBand

                drawRoundRect(
                    rc.ink.copy(alpha = if (isAct) 0.18f else 0.09f),
                    Offset(cx - trackW / 2f, padY),
                    Size(trackW, trackH),
                    CornerRadius(trackW / 2f)
                )

                val fillTop = minOf(midY, thumbY)
                val fillH = abs(thumbY - midY)
                if (fillH > 1f) {
                    drawRoundRect(
                        accent.copy(alpha = (if (isAct) 1f else 0.85f) * onAlpha),
                        Offset(cx - trackW / 2f, fillTop),
                        Size(trackW, fillH),
                        CornerRadius(trackW / 2f)
                    )
                }

                val r = if (isAct) 8.5.dp.toPx() else 6.2.dp.toPx()
                if (isAct) drawCircle(accent.copy(alpha = 0.28f), r * 1.65f, Offset(cx, thumbY))
                drawCircle(
                    if (isAct || abs(db) > 0.1f) accent.copy(alpha = onAlpha) else rc.ink.copy(alpha = 0.82f * onAlpha),
                    r, Offset(cx, thumbY)
                )
                drawCircle(rc.dialogBg, r * 0.36f, Offset(cx, thumbY))
            }
        }

        Row(Modifier.fillMaxWidth()) {
            for (i in 0 until 10) {
                val db = cfg.bands.getOrElse(i) { 0f }
                val isAct = i == activeBand
                Column(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(6.dp))
                        .clickable {
                            Haptics.tick(ctx, view)
                            onRequestNumericEdit(
                                NumericEditRequest(
                                    title = "${EqStore.BAND_LABELS[i]} Hz",
                                    unit = "dB",
                                    initialText = fmtPlain(db, 1),
                                    min = -12f, max = 12f, defaultValue = 0f
                                ) { v -> EqStore.setBand(i, v) }
                            )
                        }
                        .padding(vertical = 3.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        EqStore.BAND_LABELS[i],
                        color = if (isAct) accent else rc.ink.copy(alpha = 0.72f),
                        fontSize = 9.5.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, maxLines = 1
                    )
                    Text(
                        if (abs(db) < 0.05f) "0" else String.format(Locale.US, "%+.0f", db),
                        color = if (abs(db) >= 0.05f && cfg.eqEnabled) accent.copy(alpha = 0.9f) else rc.ink.copy(alpha = 0.38f),
                        fontSize = 8.5.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center, maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
internal fun ParametricEditorPanel(
    cfg: EqConfig,
    selectedBand: EqBand?,
    accent: Color,
    onSelectBand: (Long) -> Unit,
    onAddBand: () -> Unit,
    onRequestNumericEdit: (NumericEditRequest) -> Unit
) {
    val rc = LocalResonaColors.current
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    val view = LocalView.current
    val stripState = rememberLazyListState()

    LaunchedEffect(selectedBand?.id) {
        val idx = cfg.parametricBands.indexOfFirst { it.id == selectedBand?.id }
        if (idx >= 0) stripState.animateScrollToItem(idx)
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        LazyRow(
            state = stripState,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            itemsIndexed(cfg.parametricBands, key = { _, b -> b.id }) { idx, b ->
                val isSel = b.id == selectedBand?.id
                val col = bandColor(b)
                Column(
                    modifier = Modifier
                        .width(68.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (isSel) col.copy(alpha = 0.22f) else rc.ink.copy(alpha = 0.045f))
                        .border(
                            width = if (isSel) 1.2.dp else 0.6.dp,
                            color = if (isSel) col else rc.ink.copy(alpha = 0.09f),
                            shape = RoundedCornerShape(12.dp)
                        )
                        .clickable {
                            Haptics.tick(ctx, view)
                            onSelectBand(b.id)
                        }
                        .padding(horizontal = 6.dp, vertical = 7.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Box(Modifier.size(6.dp).clip(CircleShape).background(col))
                        Text(
                            "#${idx + 1} ${b.type.shortLabel}",
                            color = if (isSel) rc.ink else rc.ink.copy(alpha = 0.7f),
                            fontSize = 9.5.sp, fontWeight = FontWeight.Bold, maxLines = 1
                        )
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        fmtFreqShort(b.freqHz),
                        color = rc.ink,
                        fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1
                    )
                    Text(
                        when (b.type) {
                            EqFilterType.LOW_PASS, EqFilterType.HIGH_PASS, EqFilterType.BAND_PASS -> "Q ${String.format(Locale.US, "%.1f", b.q)}"
                            else -> if (abs(b.gainDb) < 0.05f) "0.0 dB" else String.format(Locale.US, "%+.1f", b.gainDb)
                        },
                        color = if (isSel) col else rc.ink.copy(alpha = 0.54f),
                        fontSize = 9.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1
                    )
                }
            }

            if (cfg.parametricBands.size < EqStore.MAX_PARAMETRIC_BANDS) {
                item(key = "add_band") {
                    Column(
                        modifier = Modifier
                            .width(64.dp)
                            .height(60.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(accent.copy(alpha = 0.12f))
                            .border(0.7.dp, accent.copy(alpha = 0.38f), RoundedCornerShape(12.dp))
                            .clickable {
                                Haptics.tick(ctx, view)
                                onAddBand()
                            },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        IconPlus(accent, 18.dp)
                        Spacer(Modifier.height(2.dp))
                        Text(if (en) "Band" else "Полоса", color = accent, fontSize = 9.5.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        if (selectedBand != null) {
            val b = selectedBand
            val col = bandColor(b)
            val idx = cfg.parametricBands.indexOfFirst { it.id == b.id }.coerceAtLeast(0)
            val gainApplies = b.type == EqFilterType.PEAKING || b.type == EqFilterType.LOW_SHELF || b.type == EqFilterType.HIGH_SHELF

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(rc.cardBg)
                    .border(0.7.dp, col.copy(alpha = 0.42f), RoundedCornerShape(14.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp)
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(Modifier.size(10.dp).clip(CircleShape).background(col))
                        Text(
                            if (en) "Band #${idx + 1}" else "Полоса #${idx + 1}",
                            color = rc.ink, fontSize = 14.sp, fontWeight = FontWeight.Bold
                        )
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(rc.ink.copy(alpha = 0.09f))
                                .clickable(enabled = !b.locked) {
                                    Haptics.tick(ctx, view)
                                    val nextCh = when (b.channel) {
                                        EqChannel.STEREO -> EqChannel.LEFT
                                        EqChannel.LEFT -> EqChannel.RIGHT
                                        EqChannel.RIGHT -> EqChannel.STEREO
                                    }
                                    EqStore.updateParametricBand(b.id) { it.copy(channel = nextCh) }
                                }
                                .padding(horizontal = 9.dp, vertical = 4.dp)
                        ) {
                            Text(b.channel.label, color = col, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (b.locked) col.copy(alpha = 0.24f) else rc.ink.copy(alpha = 0.07f))
                                .clickable {
                                    Haptics.tick(ctx, view)
                                    EqStore.toggleBandLock(b.id)
                                }
                                .padding(horizontal = 8.dp, vertical = 5.dp)
                        ) {
                            Text(
                                if (b.locked) (if (en) "Locked" else "Замок") else (if (en) "Lock" else "Блок"),
                                color = if (b.locked) col else rc.ink.copy(alpha = 0.72f),
                                fontSize = 10.5.sp, fontWeight = FontWeight.Bold
                            )
                        }

                        if (cfg.parametricBands.size > 1 && !b.locked) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(rc.danger.copy(alpha = 0.14f))
                                    .clickable {
                                        Haptics.snap(ctx, view)
                                        EqStore.removeParametricBands(setOf(b.id))
                                    }
                                    .padding(horizontal = 8.dp, vertical = 5.dp)
                            ) {
                                Text(
                                    if (en) "Del" else "Удал.",
                                    color = rc.danger, fontSize = 10.5.sp, fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.height(9.dp))

                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    EqFilterType.entries.forEach { ft ->
                        val sel = b.type == ft
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(9.dp))
                                .background(if (sel) col else rc.ink.copy(alpha = 0.06f))
                                .clickable(enabled = !b.locked) {
                                    Haptics.tick(ctx, view)
                                    EqStore.updateParametricBand(b.id) { it.copy(type = ft) }
                                }
                                .padding(vertical = 5.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            FilterShapeIcon(
                                type = ft,
                                tint = if (sel) onAccentColor(col) else rc.ink.copy(alpha = 0.78f),
                                size = 16.dp
                            )
                            Text(
                                ft.shortLabel,
                                color = if (sel) onAccentColor(col) else rc.ink.copy(alpha = 0.65f),
                                fontSize = 9.sp, fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }

                Spacer(Modifier.height(8.dp))

                ParamSliderRow(
                    label = if (en) "Frequency" else "Частота",
                    valueText = fmtFreq(b.freqHz),
                    value = freqToNorm(b.freqHz),
                    range = 0f..1f,
                    color = col,
                    enabled = !b.locked,
                    onValueClick = if (!b.locked) {
                        {
                            Haptics.tick(ctx, view)
                            onRequestNumericEdit(
                                NumericEditRequest(
                                    title = if (en) "Frequency" else "Частота",
                                    unit = "Hz",
                                    initialText = fmtPlain(b.freqHz, 0),
                                    min = 20f, max = 20000f, defaultValue = 1000f
                                ) { f -> EqStore.updateParametricBand(b.id) { it.copy(freqHz = f) } }
                            )
                        }
                    } else null
                ) { norm ->
                    val raw = normToFreq(norm)
                    val rounded = when {
                        raw < 100f -> raw.roundToInt().toFloat()
                        raw < 1000f -> (raw / 5f).roundToInt() * 5f
                        else -> (raw / 50f).roundToInt() * 50f
                    }
                    EqStore.updateParametricBand(b.id) { it.copy(freqHz = rounded) }
                }

                ParamSliderRow(
                    label = if (en) "Gain" else "Усиление",
                    valueText = if (gainApplies) fmtDb(b.gainDb) else "—",
                    value = if (gainApplies) b.gainDb else 0f,
                    range = -15f..15f,
                    snapTarget = 0f,
                    color = col,
                    enabled = !b.locked && gainApplies,
                    onValueClick = if (!b.locked && gainApplies) {
                        {
                            Haptics.tick(ctx, view)
                            onRequestNumericEdit(
                                NumericEditRequest(
                                    title = if (en) "Gain" else "Усиление",
                                    unit = "dB",
                                    initialText = fmtPlain(b.gainDb, 1),
                                    min = -15f, max = 15f, defaultValue = 0f
                                ) { g -> EqStore.updateParametricBand(b.id) { it.copy(gainDb = g) } }
                            )
                        }
                    } else null
                ) { g ->
                    val snapped = if (abs(g) < 0.35f) 0f else (g * 2f).roundToInt() / 2f
                    EqStore.updateParametricBand(b.id) { it.copy(gainDb = snapped) }
                }

                ParamSliderRow(
                    label = "Q",
                    valueText = String.format(Locale.US, "%.2f", b.q),
                    value = qToNorm(b.q),
                    range = 0f..1f,
                    color = col,
                    enabled = !b.locked,
                    onValueClick = if (!b.locked) {
                        {
                            Haptics.tick(ctx, view)
                            onRequestNumericEdit(
                                NumericEditRequest(
                                    title = "Q Factor",
                                    unit = "",
                                    initialText = fmtPlain(b.q, 2),
                                    min = 0.1f, max = 12f, defaultValue = 1.41f
                                ) { qv -> EqStore.updateParametricBand(b.id) { it.copy(q = qv) } }
                            )
                        }
                    } else null
                ) { norm ->
                    val rounded = (normToQ(norm) * 20f).roundToInt() / 20f
                    EqStore.updateParametricBand(b.id) { it.copy(q = rounded.coerceIn(0.1f, 12f)) }
                }
            }
        }
    }
}

@Composable
internal fun ParamSliderRow(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    color: Color,
    enabled: Boolean,
    snapTarget: Float? = null,
    onValueClick: (() -> Unit)? = null,
    onChange: (Float) -> Unit
) {
    val rc = LocalResonaColors.current
    val ctx = LocalContext.current
    val view = LocalView.current
    var wasAtSnap by remember { mutableStateOf(snapTarget != null && abs(value - snapTarget) < 0.02f) }

    Column(Modifier.fillMaxWidth().padding(top = 2.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .then(if (enabled && onValueClick != null) Modifier.clickable { onValueClick() } else Modifier)
                .padding(vertical = 3.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(label, color = rc.ink.copy(alpha = if (enabled) 0.80f else 0.44f), fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(end = 6.dp))
            ValueBadgeChip(valueText, color, enabled = enabled, editable = onValueClick != null)
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = { v ->
                if (snapTarget != null) {
                    val tol = (range.endInclusive - range.start) * 0.025f
                    val nowAtSnap = abs(v - snapTarget) <= tol
                    if (nowAtSnap && !wasAtSnap) Haptics.snap(ctx, view)
                    wasAtSnap = nowAtSnap
                }
                onChange(v)
            },
            enabled = enabled,
            valueRange = range,
            colors = SliderDefaults.colors(
                thumbColor = color,
                activeTrackColor = color,
                inactiveTrackColor = rc.ink.copy(alpha = if (rc.isLight) 0.22f else 0.14f),
                disabledThumbColor = rc.ink.copy(alpha = if (rc.isLight) 0.42f else 0.25f),
                disabledActiveTrackColor = rc.ink.copy(alpha = if (rc.isLight) 0.30f else 0.18f),
                disabledInactiveTrackColor = rc.ink.copy(alpha = if (rc.isLight) 0.14f else 0.08f)
            ),
            modifier = Modifier.fillMaxWidth().height(28.dp)
        )
    }
}

@Composable
internal fun FilterShapeIcon(type: EqFilterType, tint: Color, size: Dp = 16.dp) {
    Canvas(Modifier.size(width = size * 1.35f, height = size)) {
        val w = this.size.width; val h = this.size.height
        val p = Path()
        when (type) {
            EqFilterType.PEAKING -> {
                p.moveTo(w * 0.08f, h * 0.72f)
                p.cubicTo(w * 0.32f, h * 0.72f, w * 0.36f, h * 0.20f, w * 0.50f, h * 0.20f)
                p.cubicTo(w * 0.64f, h * 0.20f, w * 0.68f, h * 0.72f, w * 0.92f, h * 0.72f)
            }
            EqFilterType.LOW_SHELF -> {
                p.moveTo(w * 0.08f, h * 0.28f)
                p.lineTo(w * 0.34f, h * 0.28f)
                p.cubicTo(w * 0.52f, h * 0.28f, w * 0.52f, h * 0.72f, w * 0.70f, h * 0.72f)
                p.lineTo(w * 0.92f, h * 0.72f)
            }
            EqFilterType.HIGH_SHELF -> {
                p.moveTo(w * 0.08f, h * 0.72f)
                p.lineTo(w * 0.30f, h * 0.72f)
                p.cubicTo(w * 0.48f, h * 0.72f, w * 0.48f, h * 0.28f, w * 0.66f, h * 0.28f)
                p.lineTo(w * 0.92f, h * 0.28f)
            }
            EqFilterType.LOW_PASS -> {
                p.moveTo(w * 0.08f, h * 0.30f)
                p.lineTo(w * 0.46f, h * 0.30f)
                p.cubicTo(w * 0.64f, h * 0.30f, w * 0.74f, h * 0.58f, w * 0.88f, h * 0.85f)
            }
            EqFilterType.HIGH_PASS -> {
                p.moveTo(w * 0.12f, h * 0.85f)
                p.cubicTo(w * 0.26f, h * 0.58f, w * 0.36f, h * 0.30f, w * 0.54f, h * 0.30f)
                p.lineTo(w * 0.92f, h * 0.30f)
            }
            EqFilterType.BAND_PASS -> {
                p.moveTo(w * 0.10f, h * 0.84f)
                p.cubicTo(w * 0.28f, h * 0.55f, w * 0.38f, h * 0.22f, w * 0.50f, h * 0.22f)
                p.cubicTo(w * 0.62f, h * 0.22f, w * 0.72f, h * 0.55f, w * 0.90f, h * 0.84f)
            }
        }
        drawPath(p, tint, style = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
internal fun EqTogglePill(label: String, checked: Boolean, accent: Color, onClick: () -> Unit) {
    val rc = LocalResonaColors.current
    val bg by animateColorAsState(if (checked) accent else rc.ink.copy(alpha = 0.09f), tween(180), label = "etp")
    val tc by animateColorAsState(if (checked) onAccentColor(accent) else rc.ink.copy(alpha = 0.75f), tween(180), label = "etc")
    Box(
        modifier = Modifier.clip(RoundedCornerShape(50))
            .background(bg)
            .clickable { onClick() }
            .padding(horizontal = 11.dp, vertical = 6.dp)
    ) {
        Text(label, color = tc, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
internal fun CompactToneSlider(
    title: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    accent: Color,
    modifier: Modifier = Modifier,
    snapTarget: Float? = null,
    extraChipText: String? = null,
    onExtraChipClick: (() -> Unit)? = null,
    onValueClick: (() -> Unit)? = null,
    onChange: (Float) -> Unit
) {
    val rc = LocalResonaColors.current
    val ctx = LocalContext.current
    val view = LocalView.current
    var wasAtSnap by remember { mutableStateOf(snapTarget != null && abs(value - snapTarget) < 0.04f) }

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(rc.cardBg)
            .border(0.5.dp, rc.cardBorder, RoundedCornerShape(12.dp))
            .padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(7.dp))
                .then(if (onValueClick != null) Modifier.clickable { onValueClick() } else Modifier)
                .padding(vertical = 2.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(Modifier.weight(1f).padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(title, color = rc.ink.copy(alpha = 0.82f), fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (extraChipText != null && onExtraChipClick != null) { Box(Modifier.clip(RoundedCornerShape(6.dp)).background(rc.ink.copy(alpha = 0.08f)).clickable { onExtraChipClick() }.padding(horizontal = 5.dp, vertical = 1.dp)) { Text(extraChipText, color = rc.ink.copy(alpha = 0.68f), fontSize = 9.5.sp, fontWeight = FontWeight.Bold) } }
            }
            ValueBadgeChip(valueText, accent, enabled = true, editable = onValueClick != null)
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = { v ->
                if (snapTarget != null) {
                    val tol = (range.endInclusive - range.start) * 0.025f
                    val nowAtSnap = abs(v - snapTarget) <= tol
                    if (nowAtSnap && !wasAtSnap) Haptics.snap(ctx, view)
                    wasAtSnap = nowAtSnap
                }
                onChange(v)
            },
            valueRange = range,
            colors = SliderDefaults.colors(
                thumbColor = accent,
                activeTrackColor = accent,
                inactiveTrackColor = rc.ink.copy(alpha = if (rc.isLight) 0.22f else 0.14f)
            ),
            modifier = Modifier.fillMaxWidth().height(28.dp)
        )
    }
}

@Composable
internal fun LimiterStatusBadge(limiterOn: Boolean, anyDspActive: Boolean, isPlaying: Boolean, isUiActive: Boolean, accent: Color) {
    val rc = LocalResonaColors.current
    var gr by remember { mutableFloatStateOf(0f) }
    var clip by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(isPlaying, limiterOn, isUiActive) {
        if (!isPlaying || !isUiActive) {
            if (!isPlaying) {
                gr = 0f
                clip = 0f
            }
            return@LaunchedEffect
        }
        while (isActive) {
            val tGr = if (limiterOn) AudioSpectrumBus.limGrDb else 0f
            gr = if (tGr > gr) gr + (tGr - gr) * 0.65f else gr * 0.80f
            if (gr < 0.05f) gr = 0f
            clip = if (!limiterOn) AudioSpectrumBus.clipPeakDb else 0f
            delay(60L)
        }
    }
    if (!limiterOn) {
        if (clip >= 0.10f) {
            Box(
                Modifier.clip(RoundedCornerShape(6.dp)).background(rc.danger.copy(alpha = 0.14f))
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            ) {
                Text(
                    text = String.format(Locale.US, "CLIP +%.1f", clip),
                    color = rc.danger, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1, softWrap = false
                )
            }
        }
        return
    }
    if (!anyDspActive) return
    val hot = gr >= 0.15f
    val hotCol = if (rc.isLight) Color(0xFFD97706) else Color(0xFFF59E0B)
    Text(
        text = if (hot) String.format(Locale.US, "LIM -%.1f", gr) else "LIM 0.0",
        color = if (hot) hotCol else accent.copy(alpha = 0.84f),
        fontSize = 10.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false
    )
}
