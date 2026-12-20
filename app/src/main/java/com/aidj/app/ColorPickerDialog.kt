package com.aidj.app

import android.content.Context
import android.graphics.Color as AColor
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

private fun loadMaterialYouSwatches(ctx: Context): List<List<Int>> {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val rows = listOf(
            intArrayOf(android.R.color.system_accent1_100, android.R.color.system_accent1_200, android.R.color.system_accent1_300, android.R.color.system_accent1_400, android.R.color.system_accent1_500, android.R.color.system_accent1_600, android.R.color.system_accent1_700, android.R.color.system_accent1_800),
            intArrayOf(android.R.color.system_accent2_100, android.R.color.system_accent2_200, android.R.color.system_accent2_300, android.R.color.system_accent2_400, android.R.color.system_accent2_500, android.R.color.system_accent2_600, android.R.color.system_accent2_700, android.R.color.system_accent2_800),
            intArrayOf(android.R.color.system_accent3_100, android.R.color.system_accent3_200, android.R.color.system_accent3_300, android.R.color.system_accent3_400, android.R.color.system_accent3_500, android.R.color.system_accent3_600, android.R.color.system_accent3_700, android.R.color.system_accent3_800),
            intArrayOf(android.R.color.system_neutral1_100, android.R.color.system_neutral1_200, android.R.color.system_neutral1_300, android.R.color.system_neutral1_400, android.R.color.system_neutral1_500, android.R.color.system_neutral1_600, android.R.color.system_neutral1_700, android.R.color.system_neutral1_800),
            intArrayOf(android.R.color.system_neutral2_100, android.R.color.system_neutral2_200, android.R.color.system_neutral2_300, android.R.color.system_neutral2_400, android.R.color.system_neutral2_500, android.R.color.system_neutral2_600, android.R.color.system_neutral2_700, android.R.color.system_neutral2_800)
        )
        return rows.map { arr -> arr.map { id -> ctx.getColor(id) } }
    }
    return listOf(
        listOf(0xFFFFD8D8, 0xFFF28B82, 0xFFD93025, 0xFF8C1D18, 0xFF571D1D, 0xFF3E1414, 0xFF280D0D, 0xFF140707),
        listOf(0xFFFFE0B2, 0xFFFFB74D, 0xFFF57C00, 0xFFB25400, 0xFF6B3410, 0xFF47240C, 0xFF2D1708, 0xFF180C04),
        listOf(0xFFC8E6C9, 0xFF81C784, 0xFF388E3C, 0xFF1E5E24, 0xFF16401B, 0xFF0F2C13, 0xFF0A1D0D, 0xFF051007),
        listOf(0xFFBBDEFB, 0xFF64B5F6, 0xFF1976D2, 0xFF154E8A, 0xFF13335A, 0xFF0E233E, 0xFF091628, 0xFF050C16),
        listOf(0xFFE1BEE7, 0xFFBA68C8, 0xFF7B1FA2, 0xFF4F176A, 0xFF341247, 0xFF230C30, 0xFF170820, 0xFF000000)
    ).map { r -> r.map { it.toInt() } }
}

private fun argbToHex(argb: Int): String = String.format(Locale.US, "%06X", argb and 0xFFFFFF)

@Composable
fun BottomGradientColorDialog(
    initialArgb: Int,
    fallbackCoverColor: Color,
    accent: Color,
    onSelect: (Int) -> Unit,
    onDismiss: () -> Unit,
    titleText: String? = null,
    allowAuto: Boolean = true
) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val en = LocalStrings.current.isEn
    val swatches = remember(ctx) { loadMaterialYouSwatches(ctx) }

    val startArgb = if (initialArgb != 0) initialArgb else fallbackCoverColor.toArgb()
    val initHsv = remember(startArgb) { FloatArray(3).also { AColor.colorToHSV(startArgb, it) } }
    var hue by remember { mutableFloatStateOf(initHsv[0]) }
    var sat by remember { mutableFloatStateOf(initHsv[1]) }
    var value by remember { mutableFloatStateOf(initHsv[2]) }
    var isAuto by remember { mutableStateOf(allowAuto && initialArgb == 0) }
    var hexInput by remember { mutableStateOf(argbToHex(startArgb)) }

    val pickedColor = Color.hsv(hue.coerceIn(0f, 359.9f), sat.coerceIn(0f, 1f), value.coerceIn(0f, 1f))
    val pickedArgb = pickedColor.toArgb()

    fun setFromArgb(argb: Int) {
        val hsv = FloatArray(3)
        AColor.colorToHSV(argb, hsv)
        hue = hsv[0]; sat = hsv[1]; value = hsv[2]
        isAuto = false
        hexInput = argbToHex(argb)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF141824),
        titleContentColor = Color.White,
        textContentColor = Color.White,
        title = {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text(titleText ?: (if (en) "Gradient Color" else "Цвет градиента"), fontSize = 16.sp, fontWeight = FontWeight.Bold)
                if (allowAuto) Box(
                    modifier = Modifier.clip(RoundedCornerShape(50))
                        .background(if (isAuto) accent else Color.White.copy(alpha = 0.10f))
                        .clickable {
                            Haptics.tick(ctx, view)
                            isAuto = true
                            val hsv = FloatArray(3)
                            AColor.colorToHSV(fallbackCoverColor.toArgb(), hsv)
                            hue = hsv[0]; sat = hsv[1]; value = hsv[2]
                            hexInput = argbToHex(fallbackCoverColor.toArgb())
                        }
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(
                        if (en) "Auto · Cover" else "Авто · Обложка",
                        color = if (isAuto) Color(0xFF0A0B0F) else Color.White.copy(alpha = 0.82f),
                        fontSize = 10.5.sp, fontWeight = FontWeight.Bold
                    )
                }
            }
        },
        text = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth().height(186.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Canvas(
                        modifier = Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(10.dp))
                            .border(0.6.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(10.dp))
                            .pointerInput(Unit) {
                                awaitEachGesture {
                                    val down = awaitFirstDown(requireUnconsumed = false)
                                    down.consume()
                                    fun applyPos(p: Offset) {
                                        sat = (p.x / size.width).coerceIn(0f, 1f)
                                        value = (1f - p.y / size.height).coerceIn(0f, 1f)
                                        isAuto = false
                                        hexInput = argbToHex(Color.hsv(hue, sat, value).toArgb())
                                    }
                                    applyPos(down.position)
                                    while (true) {
                                        val ev = awaitPointerEvent()
                                        val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                                        if (!ch.pressed) { ch.consume(); break }
                                        ch.consume(); applyPos(ch.position)
                                    }
                                }
                            }
                    ) {
                        drawRect(Brush.horizontalGradient(listOf(Color.White, Color.hsv(hue.coerceIn(0f, 359.9f), 1f, 1f))))
                        drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color.Black)))
                        val cx = sat * size.width
                        val cy = (1f - value) * size.height
                        drawCircle(Color.Black.copy(alpha = 0.45f), 8.dp.toPx(), Offset(cx, cy), style = Stroke(2.5.dp.toPx()))
                        drawCircle(Color.White, 6.5.dp.toPx(), Offset(cx, cy), style = Stroke(1.8.dp.toPx()))
                    }

                    Canvas(
                        modifier = Modifier.width(26.dp).fillMaxHeight().clip(RoundedCornerShape(10.dp))
                            .border(0.6.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(10.dp))
                            .pointerInput(Unit) {
                                awaitEachGesture {
                                    val down = awaitFirstDown(requireUnconsumed = false)
                                    down.consume()
                                    fun applyY(y: Float) {
                                        hue = ((y / size.height) * 360f).coerceIn(0f, 359.9f)
                                        isAuto = false
                                        hexInput = argbToHex(Color.hsv(hue, sat, value).toArgb())
                                    }
                                    applyY(down.position.y)
                                    while (true) {
                                        val ev = awaitPointerEvent()
                                        val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                                        if (!ch.pressed) { ch.consume(); break }
                                        ch.consume(); applyY(ch.position.y)
                                    }
                                }
                            }
                    ) {
                        drawRect(
                            Brush.verticalGradient(
                                listOf(Color.Red, Color.Yellow, Color.Green, Color.Cyan, Color.Blue, Color.Magenta, Color.Red)
                            )
                        )
                        val cy = ((hue / 360f) * size.height).coerceIn(4.dp.toPx(), size.height - 4.dp.toPx())
                        drawLine(Color.White, Offset(0f, cy), Offset(size.width, cy), strokeWidth = 3.dp.toPx())
                    }
                }

                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(
                        Modifier.width(52.dp).height(36.dp).clip(RoundedCornerShape(18.dp))
                            .background(if (isAuto) fallbackCoverColor else pickedColor)
                            .border(1.dp, Color.White.copy(alpha = 0.25f), RoundedCornerShape(18.dp))
                    )
                    OutlinedTextField(
                        value = hexInput,
                        onValueChange = { raw ->
                            val clean = raw.uppercase(Locale.US).filter { it in "0123456789ABCDEF" }.take(6)
                            hexInput = clean
                            if (clean.length == 6) {
                                runCatching { (0xFF000000L or clean.toLong(16)).toInt() }.getOrNull()?.let { argb ->
                                    val hsv = FloatArray(3)
                                    AColor.colorToHSV(argb, hsv)
                                    hue = hsv[0]; sat = hsv[1]; value = hsv[2]
                                    isAuto = false
                                }
                            }
                        },
                        prefix = { Text("#", color = Color.White.copy(alpha = 0.5f), fontSize = 13.sp) },
                        singleLine = true,
                        shape = RoundedCornerShape(10.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = accent, unfocusedBorderColor = Color.White.copy(alpha = 0.2f),
                            focusedTextColor = Color.White, unfocusedTextColor = Color.White, cursorColor = accent
                        ),
                        modifier = Modifier.weight(1f)
                    )
                }

                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        if (en) "Material You colors" else "Цвета Material You",
                        color = Color.White.copy(alpha = 0.62f), fontSize = 11.sp, fontWeight = FontWeight.Medium
                    )
                    swatches.forEach { row ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            row.forEach { argb ->
                                val sel = !isAuto && ((argb and 0xFFFFFF) == (pickedArgb and 0xFFFFFF))
                                Box(
                                    modifier = Modifier.size(26.dp).clip(CircleShape)
                                        .background(Color(argb))
                                        .border(
                                            if (sel) 2.2.dp else 0.6.dp,
                                            if (sel) Color.White else Color.White.copy(alpha = 0.16f),
                                            CircleShape
                                        )
                                        .clickable {
                                            Haptics.tick(ctx, view)
                                            setFromArgb(argb)
                                        }
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    Haptics.snap(ctx, view)
                    onSelect(if (isAuto) 0 else pickedArgb)
                    onDismiss()
                },
                colors = ButtonDefaults.buttonColors(containerColor = accent)
            ) { Text("OK", color = Color(0xFF0A0B0F), fontWeight = FontWeight.Bold) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(if (en) "Cancel" else "Отмена", color = Color.White.copy(alpha = 0.7f))
            }
        }
    )
}
