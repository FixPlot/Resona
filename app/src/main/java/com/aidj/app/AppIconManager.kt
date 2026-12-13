package com.aidj.app

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Paint
import android.graphics.Path as AndroidPath
import android.graphics.RectF
import android.graphics.drawable.Icon
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min

enum class AppIconStyle(
    val aliasKey: String,
    val ru: String,
    val en: String,
    val bgColor: Color,
    val ringColor: Color,
    val arcColor: Color,
    val playColor: Color
) {
    CLASSIC("Classic", "Классика", "Classic", Color(0xFF10182B), Color(0xFF38D4F5), Color(0xFFA855F7), Color.White),
    AMOLED("Amoled", "AMOLED", "AMOLED", Color(0xFF000000), Color.White, Color(0xFF38D4F5), Color.White),
    NEON("Neon", "Неон", "Neon", Color(0xFF130724), Color(0xFFEC4899), Color(0xFF22D3EE), Color.White),
    GOLD("Gold", "Hi-Res", "Hi-Res Gold", Color(0xFF141008), Color(0xFFF59E0B), Color(0xFFFDE68A), Color(0xFFFFFBEB)),
    EMERALD("Emerald", "Изумруд", "Emerald", Color(0xFF061A14), Color(0xFF10B981), Color(0xFF6EE7B7), Color(0xFFECFDF5)),
    MINIMAL("Minimal", "Светлая", "Minimal", Color(0xFFF1F5F9), Color(0xFF0F172A), Color(0xFF3B82F6), Color(0xFF0F172A))
}

enum class AppLauncherName(val aliasKey: String, val label: String) {
    RESONA("Resona", "Resona"),
    RESONA_DJ("ResonaDj", "Resona DJ"),
    MUSIC("Music", "Music"),
    PLAYER("Player", "Player")
}

@Immutable
data class AppIdentityState(
    val icon: AppIconStyle = AppIconStyle.CLASSIC,
    val name: AppLauncherName = AppLauncherName.RESONA
)

object AppIconManager {
    private const val PREF = "ai_dj_identity"
    private val _state = MutableStateFlow(AppIdentityState())
    val state = _state.asStateFlow()

    private fun aliasClass(ctx: Context, icon: AppIconStyle, name: AppLauncherName): ComponentName =
        ComponentName(ctx.packageName, "com.aidj.app.Launcher${icon.aliasKey}${name.aliasKey}")

    private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun init(ctx: Context) {
        val app = ctx.applicationContext
        val p = app.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val savedIc = runCatching { AppIconStyle.valueOf(p.getString("icon", "CLASSIC")!!) }.getOrDefault(AppIconStyle.CLASSIC)
        val savedNm = runCatching { AppLauncherName.valueOf(p.getString("name", "RESONA")!!) }.getOrDefault(AppLauncherName.RESONA)
        _state.value = AppIdentityState(savedIc, savedNm)

        bgScope.launch {
            val pm = app.packageManager
            val savedSt = runCatching { pm.getComponentEnabledSetting(aliasClass(app, savedIc, savedNm)) }
                .getOrDefault(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
            val savedActive = savedSt == PackageManager.COMPONENT_ENABLED_STATE_ENABLED ||
                (savedIc == AppIconStyle.CLASSIC && savedNm == AppLauncherName.RESONA && savedSt == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
            if (savedActive) return@launch

            var detected: AppIdentityState? = null
            outer@ for (ic in AppIconStyle.entries) {
                for (nm in AppLauncherName.entries) {
                    val st = runCatching { pm.getComponentEnabledSetting(aliasClass(app, ic, nm)) }
                        .getOrDefault(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
                    if (st == PackageManager.COMPONENT_ENABLED_STATE_ENABLED) {
                        detected = AppIdentityState(ic, nm)
                        break@outer
                    }
                }
            }
            if (detected != null && detected != _state.value) {
                p.edit().putString("icon", detected.icon.name).putString("name", detected.name.name).apply()
                _state.value = detected
            }
        }
    }

    fun applyLauncherIdentity(ctx: Context, icon: AppIconStyle, name: AppLauncherName): Boolean {
        val app = ctx.applicationContext
        val pm = app.packageManager
        val target = aliasClass(app, icon, name)
        return runCatching {
            pm.setComponentEnabledSetting(target, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
            for (ic in AppIconStyle.entries) {
                for (nm in AppLauncherName.entries) {
                    if (ic == icon && nm == name) continue
                    val cn = aliasClass(app, ic, nm)
                    val cur = pm.getComponentEnabledSetting(cn)
                    val isDefaultActive = (ic == AppIconStyle.CLASSIC && nm == AppLauncherName.RESONA && cur == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
                    if (cur == PackageManager.COMPONENT_ENABLED_STATE_ENABLED || isDefaultActive) {
                        pm.setComponentEnabledSetting(cn, PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
                    }
                }
            }
            app.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
                .putString("icon", icon.name)
                .putString("name", name.name)
                .apply()
            _state.value = AppIdentityState(icon, name)
            true
        }.getOrDefault(false)
    }

    fun renderStyleBitmap(style: AppIconStyle, sizePx: Int = 256): Bitmap {
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val c = AndroidCanvas(bmp)
        val w = sizePx.toFloat(); val cx = w / 2f; val cy = w / 2f
        c.drawColor(style.bgColor.toArgb())
        val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = style.ringColor.toArgb(); this.style = Paint.Style.STROKE; strokeWidth = w * 0.056f }
        c.drawCircle(cx, cy, w * 0.24f, ringPaint)
        val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = style.arcColor.toArgb(); this.style = Paint.Style.STROKE; strokeWidth = w * 0.038f; strokeCap = Paint.Cap.ROUND }
        val arcR = w * 0.165f
        c.drawArc(RectF(cx - arcR, cy - arcR, cx + arcR, cy + arcR), -90f, 90f, false, arcPaint)
        val triPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = style.playColor.toArgb(); this.style = Paint.Style.FILL }
        val tri = AndroidPath().apply { moveTo(cx - w * 0.062f, cy - w * 0.108f); lineTo(cx + w * 0.120f, cy); lineTo(cx - w * 0.062f, cy + w * 0.108f); close() }
        c.drawPath(tri, triPaint)
        return bmp
    }

    suspend fun decodeSquareBitmap(ctx: Context, uri: Uri, targetPx: Int = 256): Bitmap? = withContext(Dispatchers.IO) {
        runCatching {
            val raw = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return@runCatching null
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(raw, 0, raw.size, opts)
            var s = 1; val m = max(opts.outWidth, opts.outHeight)
            while (m / (s * 2) >= targetPx) s *= 2
            val bmp = BitmapFactory.decodeByteArray(raw, 0, raw.size, BitmapFactory.Options().apply { inSampleSize = s }) ?: return@runCatching null
            val side = min(bmp.width, bmp.height).coerceAtLeast(1)
            val cropped = if (bmp.width != bmp.height) Bitmap.createBitmap(bmp, (bmp.width - side) / 2, (bmp.height - side) / 2, side, side).also { bmp.recycle() } else bmp
            if (cropped.width != targetPx) Bitmap.createScaledBitmap(cropped, targetPx, targetPx, true).also { if (it !== cropped) cropped.recycle() } else cropped
        }.getOrNull()
    }

    fun pinCustomShortcut(ctx: Context, label: String, customBitmap: Bitmap?, fallbackStyle: AppIconStyle): Boolean {
        val clean = label.trim().take(28)
        if (clean.isEmpty()) return false
        val sm = ctx.getSystemService(ShortcutManager::class.java) ?: return false
        if (!sm.isRequestPinShortcutSupported) return false
        val bmp = if (customBitmap != null) {
            val sz = 256
            val out = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888)
            val c = AndroidCanvas(out)
            c.drawColor(fallbackStyle.bgColor.toArgb())
            val inset = (sz * 0.14f)
            c.drawBitmap(customBitmap, null, RectF(inset, inset, sz - inset, sz - inset), Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
            out
        } else {
            renderStyleBitmap(fallbackStyle, 256)
        }
        val launchIntent = Intent(ctx, MainActivity::class.java).apply {
            action = Intent.ACTION_MAIN
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val info = ShortcutInfo.Builder(ctx, "resona_custom_${System.currentTimeMillis()}")
            .setShortLabel(clean).setLongLabel(clean)
            .setIcon(Icon.createWithAdaptiveBitmap(bmp))
            .setIntent(launchIntent).build()
        return runCatching { sm.requestPinShortcut(info, null) }.getOrDefault(false)
    }
}

@Composable
fun AppIconStylePreview(style: AppIconStyle, size: Dp = 56.dp, cornerDp: Dp = 15.dp) {
    Box(
        modifier = Modifier.size(size).clip(RoundedCornerShape(cornerDp))
            .background(style.bgColor)
            .border(0.8.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(cornerDp)),
        contentAlignment = Alignment.Center
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val w = this.size.width; val h = this.size.height
            val cx = w / 2f; val cy = h / 2f
            val ringR = w * 0.34f; val arcR = w * 0.235f
            drawCircle(style.ringColor, ringR, Offset(cx, cy), style = Stroke(width = w * 0.080f))
            drawArc(
                color = style.arcColor, startAngle = -90f, sweepAngle = 90f, useCenter = false,
                topLeft = Offset(cx - arcR, cy - arcR), size = Size(arcR * 2f, arcR * 2f),
                style = Stroke(width = w * 0.052f, cap = StrokeCap.Round)
            )
            val tri = Path().apply {
                moveTo(cx - w * 0.09f, cy - h * 0.15f); lineTo(cx + w * 0.17f, cy); lineTo(cx - w * 0.09f, cy + h * 0.15f); close()
            }
            drawPath(tri, style.playColor)
        }
    }
}

@Composable
fun AppIconSettingsContent(
    accent: Color,
    onPickGalleryImage: ((Uri) -> Unit) -> Unit
) {
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val applied by AppIconManager.state.collectAsState()

    var pickedIcon by remember(applied) { mutableStateOf(applied.icon) }
    var pickedName by remember(applied) { mutableStateOf(applied.name) }
    val hasChanges = pickedIcon != applied.icon || pickedName != applied.name

    var customLabel by remember { mutableStateOf("Resona") }
    var customBmp by remember { mutableStateOf<Bitmap?>(null) }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                .background(Color.White.copy(alpha = 0.05f))
                .border(0.7.dp, accent.copy(alpha = 0.32f), RoundedCornerShape(16.dp))
                .padding(vertical = 18.dp, horizontal = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                if (en) "LAUNCHER PREVIEW" else "ПРЕВЬЮ НА РАБОЧЕМ СТОЛЕ",
                color = Color.White.copy(alpha = 0.48f), fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp
            )
            AppIconStylePreview(style = pickedIcon, size = 68.dp, cornerDp = 18.dp)
            Text(pickedName.label, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }

        Column(
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                .background(Color.White.copy(alpha = 0.045f))
                .border(0.6.dp, Color.White.copy(alpha = 0.09f), RoundedCornerShape(14.dp))
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                if (en) "APP ICON" else "ИКОНКА ПРИЛОЖЕНИЯ",
                color = Color.White.copy(alpha = 0.46f), fontSize = 10.5.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.9.sp
            )
            AppIconStyle.entries.chunked(3).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { st ->
                        val sel = pickedIcon == st
                        Column(
                            modifier = Modifier.weight(1f).clip(RoundedCornerShape(13.dp))
                                .background(if (sel) accent.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.035f))
                                .border(if (sel) 1.2.dp else 0.6.dp, if (sel) accent else Color.White.copy(alpha = 0.08f), RoundedCornerShape(13.dp))
                                .clickable { Haptics.tick(ctx, view); pickedIcon = st }
                                .padding(vertical = 10.dp, horizontal = 6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            AppIconStylePreview(style = st, size = 48.dp, cornerDp = 13.dp)
                            Text(
                                if (en) st.en else st.ru,
                                color = if (sel) accent else Color.White.copy(alpha = 0.85f),
                                fontSize = 11.sp, fontWeight = if (sel) FontWeight.Bold else FontWeight.Medium,
                                maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(2.dp))
            Text(
                if (en) "APP NAME IN LAUNCHER" else "НАЗВАНИЕ В ЛАУНЧЕРЕ",
                color = Color.White.copy(alpha = 0.46f), fontSize = 10.5.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.9.sp
            )
            SegmentedChoice(AppLauncherName.entries.map { it to it.label }, pickedName, accent) { nm ->
                Haptics.tick(ctx, view); pickedName = nm
            }
            Text(
                if (en) "Android launcher refreshes the icon & name within 1–3 seconds."
                else "Лаунчер Android обновит иконку и название через 1–3 секунды.",
                color = Color.White.copy(alpha = 0.50f), fontSize = 11.sp, lineHeight = 15.sp
            )

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        Haptics.snap(ctx, view)
                        val targetIc = pickedIcon; val targetNm = pickedName
                        scope.launch {
                            val ok = withContext(Dispatchers.IO) { AppIconManager.applyLauncherIdentity(ctx, targetIc, targetNm) }
                            AppToast.show(
                                if (ok) (if (en) "Applied: ${targetNm.label} · ${targetIc.en}" else "Применено: ${targetNm.label} · ${targetIc.ru}")
                                else (if (en) "Failed to switch icon" else "Не удалось сменить иконку"),
                                isError = !ok
                            )
                        }
                    },
                    enabled = hasChanges,
                    colors = ButtonDefaults.buttonColors(containerColor = accent, disabledContainerColor = Color.White.copy(alpha = 0.10f)),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1.3f).height(44.dp)
                ) {
                    Text(
                        if (hasChanges) (if (en) "Apply to Launcher" else "Применить") else (if (en) "Applied" else "Уже активно"),
                        color = if (hasChanges) Color(0xFF0A0B0F) else Color.White.copy(alpha = 0.45f),
                        fontSize = 13.sp, fontWeight = FontWeight.Bold
                    )
                }
                if (applied.icon != AppIconStyle.CLASSIC || applied.name != AppLauncherName.RESONA) {
                    OutlinedButton(
                        onClick = {
                            Haptics.tick(ctx, view)
                            pickedIcon = AppIconStyle.CLASSIC; pickedName = AppLauncherName.RESONA
                            scope.launch {
                                withContext(Dispatchers.IO) { AppIconManager.applyLauncherIdentity(ctx, AppIconStyle.CLASSIC, AppLauncherName.RESONA) }
                                AppToast.show(if (en) "Reset to default Resona" else "Сброшено на стандартную Resona")
                            }
                        },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(0.7f).height(44.dp)
                    ) { Text(if (en) "Reset" else "Сброс", color = Color.White, fontSize = 12.sp) }
                }
            }
        }

        Column(
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                .background(Color.White.copy(alpha = 0.045f))
                .border(0.6.dp, Color.White.copy(alpha = 0.09f), RoundedCornerShape(14.dp))
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                if (en) "CUSTOM NAME & PHOTO SHORTCUT" else "СВОЁ НАЗВАНИЕ И КАРТИНКА (ЯРЛЫК)",
                color = Color.White.copy(alpha = 0.46f), fontSize = 10.5.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.9.sp
            )
            Text(
                if (en) "Pin a shortcut to your home screen with any custom name and any image from Gallery."
                else "Создай ярлык на рабочем столе с любым своим текстом и любой картинкой из галереи.",
                color = Color.White.copy(alpha = 0.58f), fontSize = 11.5.sp, lineHeight = 16.sp
            )
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(
                    modifier = Modifier.size(58.dp).clip(RoundedCornerShape(15.dp)).clickable {
                        Haptics.tick(ctx, view)
                        onPickGalleryImage { uri ->
                            scope.launch {
                                val decoded = AppIconManager.decodeSquareBitmap(ctx, uri, 256)
                                if (decoded != null) customBmp = decoded
                                else AppToast.show(if (en) "Couldn't read image" else "Не удалось открыть фото", isError = true)
                            }
                        }
                    },
                    contentAlignment = Alignment.Center
                ) {
                    val bmp = customBmp
                    if (bmp != null) {
                        Image(bmp.asImageBitmap(), null, contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize().border(0.8.dp, accent.copy(alpha = 0.6f), RoundedCornerShape(15.dp)))
                    } else {
                        AppIconStylePreview(style = pickedIcon, size = 58.dp, cornerDp = 15.dp)
                    }
                }
                OutlinedTextField(
                    value = customLabel, onValueChange = { if (it.length <= 28) customLabel = it },
                    label = { Text(if (en) "Any custom name" else "Любое название", fontSize = 12.sp) },
                    singleLine = true, shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = accent, unfocusedBorderColor = Color.White.copy(alpha = 0.20f),
                        focusedTextColor = Color.White, unfocusedTextColor = Color.White, cursorColor = accent
                    ),
                    modifier = Modifier.weight(1f)
                )
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        Haptics.tick(ctx, view)
                        onPickGalleryImage { uri ->
                            scope.launch {
                                val decoded = AppIconManager.decodeSquareBitmap(ctx, uri, 256)
                                if (decoded != null) customBmp = decoded
                                else AppToast.show(if (en) "Couldn't read image" else "Не удалось открыть фото", isError = true)
                            }
                        }
                    },
                    shape = RoundedCornerShape(12.dp), modifier = Modifier.weight(1f).height(42.dp)
                ) {
                    Text(
                        if (customBmp != null) (if (en) "Change photo" else "Другое фото") else (if (en) "Pick photo" else "Фото из галереи"),
                        color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1
                    )
                }
                if (customBmp != null) {
                    Box(
                        Modifier.size(42.dp).clip(RoundedCornerShape(12.dp)).background(Color.White.copy(alpha = 0.08f))
                            .clickable { Haptics.tick(ctx, view); customBmp = null },
                        contentAlignment = Alignment.Center
                    ) { IconClose(Color.White.copy(alpha = 0.8f), 15.dp) }
                }
                Button(
                    onClick = {
                        Haptics.snap(ctx, view)
                        val ok = AppIconManager.pinCustomShortcut(ctx, customLabel, customBmp, pickedIcon)
                        AppToast.show(
                            if (ok) (if (en) "Shortcut sent to launcher" else "Ярлык отправлен на рабочий стол")
                            else (if (en) "Allow «Home screen shortcuts» in system App Info" else "Разреши «Ярлыки рабочего стола» в настройках приложения"),
                            isError = !ok, durationMs = if (ok) 2200L else 3600L
                        )
                    },
                    enabled = customLabel.isNotBlank(),
                    colors = ButtonDefaults.buttonColors(containerColor = accent),
                    shape = RoundedCornerShape(12.dp), modifier = Modifier.weight(1.1f).height(42.dp)
                ) { Text(if (en) "Add to Home" else "На экран", color = Color(0xFF0A0B0F), fontSize = 12.5.sp, fontWeight = FontWeight.Bold) }
            }
        }
    }
}
