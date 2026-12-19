package com.aidj.app

import android.content.Context
import android.graphics.Typeface
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.ui.text.font.FontFamily
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

object CustomLyricsFontStore {
    private const val FILE_NAME = "custom_lyrics_font.ttf"
    private val _fontFamily = MutableStateFlow<FontFamily?>(null)
    val fontFamily = _fontFamily.asStateFlow()
    private val _fontName = MutableStateFlow("")
    val fontName = _fontName.asStateFlow()

    fun init(ctx: Context) {
        val app = ctx.applicationContext
        val f = File(app.filesDir, FILE_NAME)
        val p = app.getSharedPreferences("ai_dj_theme", Context.MODE_PRIVATE)
        val savedName = p.getString("customLyricsFontName", "") ?: ""
        if (f.exists() && f.length() > 1024L) {
            val tf = runCatching { Typeface.createFromFile(f) }.getOrNull()
            if (tf != null) {
                _fontFamily.value = FontFamily(tf)
                _fontName.value = savedName.ifBlank { "Custom Font" }
                return
            }
        }
        _fontFamily.value = null
        _fontName.value = ""
    }

    private fun isFontMagic(h: ByteArray, n: Int): Boolean {
        if (n < 4) return false
        val b0 = h[0].toInt() and 0xFF; val b1 = h[1].toInt() and 0xFF
        val b2 = h[2].toInt() and 0xFF; val b3 = h[3].toInt() and 0xFF
        val s = String(h, 0, 4, Charsets.US_ASCII)
        return (b0 == 0 && b1 == 1 && b2 == 0 && b3 == 0) || s == "OTTO" || s == "true" || s == "ttcf"
    }

    private fun queryDisplayName(ctx: Context, uri: Uri): String {
        runCatching {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) return c.getString(0)?.takeIf { it.isNotBlank() } ?: ""
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':') ?: "Custom.ttf"
    }

    fun installFromUri(ctx: Context, uri: Uri): Result<String> = runCatching {
        val app = ctx.applicationContext
        val tmp = File(app.filesDir, "$FILE_NAME.tmp")
        app.contentResolver.openInputStream(uri)?.use { ins ->
            tmp.outputStream().use { out -> ins.copyTo(out, 32768) }
        } ?: error("Cannot read file")
        val head = ByteArray(4)
        val read = tmp.inputStream().use { it.read(head) }
        if (tmp.length() < 1024L || !isFontMagic(head, read)) {
            tmp.delete()
            error("Not a valid .ttf / .otf font")
        }
        val tf = Typeface.createFromFile(tmp) ?: run { tmp.delete(); error("Unsupported font") }
        val dst = File(app.filesDir, FILE_NAME)
        if (!tmp.renameTo(dst)) { tmp.copyTo(dst, overwrite = true); tmp.delete() }
        val name = queryDisplayName(app, uri).ifBlank { "Custom Font" }
        app.getSharedPreferences("ai_dj_theme", Context.MODE_PRIVATE).edit().putString("customLyricsFontName", name).apply()
        _fontFamily.value = FontFamily(Typeface.createFromFile(dst))
        _fontName.value = name
        name
    }

    fun clear(ctx: Context) {
        val app = ctx.applicationContext
        runCatching { File(app.filesDir, FILE_NAME).delete() }
        app.getSharedPreferences("ai_dj_theme", Context.MODE_PRIVATE).edit().remove("customLyricsFontName").apply()
        _fontFamily.value = null
        _fontName.value = ""
    }
}
