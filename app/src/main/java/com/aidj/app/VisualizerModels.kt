package com.aidj.app

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

enum class VisualizerPlacement { OFF, BACKGROUND, COVER, IMMERSIVE }

enum class VisualizerCategory(val ru: String, val en: String) {
    ALL("Все", "All"),
    TRAILS("Шлейф", "Trails"),
    SPACE_3D("3D", "3D"),
    SPECTRUM("Спектр", "Spectrum"),
    CUSTOM("Свои", "Custom")
}

enum class VisualizerPalette(
    val ru: String,
    val en: String,
    val primaryArgb: Int,
    val secondaryArgb: Int
) {
    COVER("Обложка", "Cover", 0, 0),
    CYBER("Неон", "Cyber", 0xFF22D3EE.toInt(), 0xFFEC4899.toInt()),
    SUNSET("Закат", "Sunset", 0xFFF59E0B.toInt(), 0xFFF43F5E.toInt()),
    ARCTIC("Арктика", "Arctic", 0xFF38BDF8.toInt(), 0xFF818CF8.toInt()),
    EMERALD("Изумруд", "Emerald", 0xFF10B981.toInt(), 0xFF2DD4BF.toInt()),
    CRIMSON("Рубин", "Crimson", 0xFFEF4444.toInt(), 0xFFA855F7.toInt())
}

enum class VisualizerQuality(val scale: Float, val maxDim: Int, val ru: String, val en: String) {
    ECO(0.45f, 480, "Эко", "Eco"),
    BALANCED(0.68f, 720, "Баланс", "Balanced"),
    HIGH(0.90f, 1080, "Высокое", "High")
}

enum class VisualizerAutoCycle(val sec: Int, val ru: String, val en: String) {
    OFF(0, "Выкл", "Off"),
    PER_TRACK(-1, "На трек", "Per track"),
    SEC_30(30, "30 сек", "30s"),
    SEC_60(60, "60 сек", "60s")
}

@Immutable
data class VisualizerPreset(
    val id: String,
    val name: String,
    val category: VisualizerCategory,
    val builtInKey: String,
    val customGlsl: String = "",
    val isCustom: Boolean = false,
    val usesFeedback: Boolean = true,
    val defaultSensitivity: Float = 1.15f,
    val defaultSpeed: Float = 1.0f,
    val defaultFeedback: Float = 0.86f,
    val defaultBrightness: Float = 1.0f,
    val savedPalette: VisualizerPalette? = null,
    val savedOpacity: Float? = null
)

@Immutable
data class VisualizerConfig(
    val placement: VisualizerPlacement = VisualizerPlacement.OFF,
    val lastActivePlacement: VisualizerPlacement = VisualizerPlacement.BACKGROUND,
    val activePresetId: String = "prism_lasers",
    val palette: VisualizerPalette = VisualizerPalette.COVER,
    val sensitivity: Float = 1.15f,
    val speed: Float = 1.0f,
    val feedback: Float = 0.86f,
    val brightness: Float = 1.0f,
    val opacity: Float = 0.84f,
    val quality: VisualizerQuality = VisualizerQuality.BALANCED,
    val targetFps: Int = 60,
    val autoCycle: VisualizerAutoCycle = VisualizerAutoCycle.OFF
) {
    val isActive: Boolean get() = placement != VisualizerPlacement.OFF
}

object VisualizerCodec {
    fun exportRvisJson(preset: VisualizerPreset, cfg: VisualizerConfig): String {
        val o = JSONObject()
            .put("format", "resona_visualizer")
            .put("version", 1)
            .put("name", preset.name)
            .put("basePresetId", preset.builtInKey)
            .put("palette", cfg.palette.name)
            .put("sensitivity", cfg.sensitivity.toDouble())
            .put("speed", cfg.speed.toDouble())
            .put("feedback", cfg.feedback.toDouble())
            .put("brightness", cfg.brightness.toDouble())
            .put("opacity", cfg.opacity.toDouble())
            .put("usesFeedback", preset.usesFeedback)
        if (preset.customGlsl.isNotBlank()) {
            o.put("glsl", preset.customGlsl)
        }
        return o.toString(2)
    }

    fun parseImportedText(rawText: String, fileName: String): VisualizerPreset? {
        val trimmed = rawText.trim()
        if (trimmed.length < 16) return null
        val cleanName = fileName.substringBeforeLast('.').trim().take(36).ifBlank { "Custom Shader" }
        val stamp = System.currentTimeMillis()
        if (trimmed.startsWith("{")) {
            return runCatching {
                val o = JSONObject(trimmed)
                val fmt = o.optString("format", "")
                val hasBase = o.has("basePresetId") || o.has("glsl")
                if (fmt != "resona_visualizer" && !hasBase) return null
                val name = o.optString("name", cleanName).trim().take(36).ifEmpty { cleanName }
                val baseId = o.optString("basePresetId", "prism_lasers").trim().ifEmpty { "prism_lasers" }
                val glsl = o.optString("glsl", "").trim()
                val pal = runCatching { VisualizerPalette.valueOf(o.optString("palette", "")) }.getOrNull()
                VisualizerPreset(
                    id = "custom_${stamp}_${(Math.random() * 9999).toInt()}",
                    name = name,
                    category = VisualizerCategory.CUSTOM,
                    builtInKey = if (VisualizerShaders.isBuiltInKey(baseId)) baseId else "prism_lasers",
                    customGlsl = glsl,
                    isCustom = true,
                    usesFeedback = o.optBoolean("usesFeedback", true),
                    defaultSensitivity = o.optDouble("sensitivity", 1.15).toFloat().coerceIn(0.4f, 2.5f),
                    defaultSpeed = o.optDouble("speed", 1.0).toFloat().coerceIn(0.25f, 2.5f),
                    defaultFeedback = o.optDouble("feedback", 0.86).toFloat().coerceIn(0f, 0.96f),
                    defaultBrightness = o.optDouble("brightness", 1.0).toFloat().coerceIn(0.35f, 1.6f),
                    savedPalette = pal,
                    savedOpacity = if (o.has("opacity")) o.optDouble("opacity", 0.84).toFloat().coerceIn(0.25f, 1f) else null
                )
            }.getOrNull()
        }
        val looksLikeGlsl = trimmed.contains("mainImage") ||
            trimmed.contains("void main") ||
            trimmed.contains("gl_FragColor") ||
            trimmed.contains("fragColor")
        if (!looksLikeGlsl) return null
        return VisualizerPreset(
            id = "glsl_${stamp}_${(Math.random() * 9999).toInt()}",
            name = cleanName,
            category = VisualizerCategory.CUSTOM,
            builtInKey = "custom_glsl",
            customGlsl = trimmed,
            isCustom = true,
            usesFeedback = trimmed.contains("iChannel1"),
            defaultSensitivity = 1.15f,
            defaultSpeed = 1.0f,
            defaultFeedback = 0.84f,
            defaultBrightness = 1.0f
        )
    }

    fun wrapCustomGlsl(rawSource: String): String {
        val stripped = rawSource
            .replace("\r\n", "\n")
            .lines()
            .filterNot { it.trimStart().startsWith("#version ") }
            .joinToString("\n")
            .trim()
        val hasMainImage = Regex("""void\s+mainImage\s*\(""").containsMatchIn(stripped)
        val header = VisualizerShaders.SHADERTOY_COMPAT_HEADER
        return if (hasMainImage) {
            buildString {
                append(header)
                append("\n")
                append(stripped)
                append("\nvoid main() {\n")
                append("    vec4 _c = vec4(0.0, 0.0, 0.0, 1.0);\n")
                append("    mainImage(_c, gl_FragCoord.xy);\n")
                append("    fragColor = vec4(clamp(_c.rgb * uBrightness, 0.0, 1.0), 1.0);\n")
                append("}\n")
            }
        } else {
            val compat = if (stripped.contains("gl_FragColor") && !stripped.contains("out vec4 fragColor")) {
                "#define gl_FragColor fragColor\n"
            } else ""
            header + compat + "\n" + stripped + "\n"
        }
    }
}

object VisualizerStore {
    private val _config = MutableStateFlow(VisualizerConfig())
    val config = _config.asStateFlow()

    private val _presets = MutableStateFlow(VisualizerShaders.builtInPresets)
    val presets = _presets.asStateFlow()

    private val _lastShaderError = MutableStateFlow<String?>(null)
    val lastShaderError = _lastShaderError.asStateFlow()

    private var prefs: SharedPreferences? = null
    private var appCtx: Context? = null
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val ioLock = Any()
    private val fileLock = Any()
    private var saveSeq = 0L
    private var lastSavedSeq = 0L
    @Volatile private var customLoaded = false
    @Volatile private var customList: List<VisualizerPreset> = emptyList()

    fun init(ctx: Context) {
        if (prefs != null) return
        val app = ctx.applicationContext
        appCtx = app
        val p = app.getSharedPreferences("ai_dj_visualizer", Context.MODE_PRIVATE)
        prefs = p
        val placement = runCatching {
            VisualizerPlacement.valueOf(p.getString("placement", "OFF")!!)
        }.getOrDefault(VisualizerPlacement.OFF)
        val lastActive = runCatching {
            VisualizerPlacement.valueOf(p.getString("lastActive", "BACKGROUND")!!)
        }.getOrDefault(VisualizerPlacement.BACKGROUND).let {
            if (it == VisualizerPlacement.OFF) VisualizerPlacement.BACKGROUND else it
        }
        _config.value = VisualizerConfig(
            placement = placement,
            lastActivePlacement = lastActive,
            activePresetId = p.getString("presetId", "prism_lasers") ?: "prism_lasers",
            palette = runCatching { VisualizerPalette.valueOf(p.getString("palette", "COVER")!!) }.getOrDefault(VisualizerPalette.COVER),
            sensitivity = p.getFloat("sensitivity", 1.15f).coerceIn(0.4f, 2.5f),
            speed = p.getFloat("speed", 1.0f).coerceIn(0.25f, 2.5f),
            feedback = p.getFloat("feedback", 0.86f).coerceIn(0f, 0.96f),
            brightness = p.getFloat("brightness", 1.0f).coerceIn(0.35f, 1.6f),
            opacity = p.getFloat("opacity", 0.84f).coerceIn(0.25f, 1.0f),
            quality = runCatching { VisualizerQuality.valueOf(p.getString("quality", "BALANCED")!!) }.getOrDefault(VisualizerQuality.BALANCED),
            targetFps = if (p.getInt("targetFps", 60) <= 35) 30 else 60,
            autoCycle = runCatching { VisualizerAutoCycle.valueOf(p.getString("autoCycle", "OFF")!!) }.getOrDefault(VisualizerAutoCycle.OFF)
        )
        ioScope.launch { ensureCustomLoaded(app) }
    }

    fun activePreset(cfg: VisualizerConfig = _config.value, list: List<VisualizerPreset> = _presets.value): VisualizerPreset =
        list.firstOrNull { it.id == cfg.activePresetId } ?: list.first()

    fun update(block: (VisualizerConfig) -> VisualizerConfig) {
        val prev = _config.value
        var next = block(prev)
        if (next.placement != VisualizerPlacement.OFF && next.placement != VisualizerPlacement.IMMERSIVE) {
            next = next.copy(lastActivePlacement = next.placement)
        }
        if (next == prev) return
        _config.value = next
        prefs?.edit()
            ?.putString("placement", next.placement.name)
            ?.putString("lastActive", next.lastActivePlacement.name)
            ?.putString("presetId", next.activePresetId)
            ?.putString("palette", next.palette.name)
            ?.putFloat("sensitivity", next.sensitivity)
            ?.putFloat("speed", next.speed)
            ?.putFloat("feedback", next.feedback)
            ?.putFloat("brightness", next.brightness)
            ?.putFloat("opacity", next.opacity)
            ?.putString("quality", next.quality.name)
            ?.putInt("targetFps", next.targetFps)
            ?.putString("autoCycle", next.autoCycle.name)
            ?.apply()
    }

    fun toggleQuick(): Boolean {
        val cur = _config.value
        return if (cur.placement == VisualizerPlacement.OFF) {
            val target = cur.lastActivePlacement.takeIf { it != VisualizerPlacement.OFF } ?: VisualizerPlacement.BACKGROUND
            update { it.copy(placement = target) }
            true
        } else {
            update { it.copy(placement = VisualizerPlacement.OFF) }
            false
        }
    }

    fun exitImmersive() {
        val cur = _config.value
        if (cur.placement == VisualizerPlacement.IMMERSIVE) {
            val target = cur.lastActivePlacement.takeIf { it == VisualizerPlacement.BACKGROUND || it == VisualizerPlacement.COVER }
                ?: VisualizerPlacement.OFF
            update { it.copy(placement = target) }
        }
    }

    fun selectPreset(presetId: String, applyPresetDefaults: Boolean = true) {
        val found = _presets.value.firstOrNull { it.id == presetId } ?: return
        _lastShaderError.value = null
        update { cur ->
            val nextPlacement = if (cur.placement == VisualizerPlacement.OFF) {
                cur.lastActivePlacement.takeIf { it != VisualizerPlacement.OFF } ?: VisualizerPlacement.BACKGROUND
            } else cur.placement
            if (applyPresetDefaults) {
                cur.copy(
                    placement = nextPlacement,
                    activePresetId = found.id,
                    sensitivity = found.defaultSensitivity,
                    speed = found.defaultSpeed,
                    feedback = found.defaultFeedback,
                    brightness = found.defaultBrightness,
                    palette = found.savedPalette ?: cur.palette,
                    opacity = found.savedOpacity ?: cur.opacity
                )
            } else {
                cur.copy(placement = nextPlacement, activePresetId = found.id)
            }
        }
    }

    fun nextPreset(): VisualizerPreset {
        val list = _presets.value
        val curIdx = list.indexOfFirst { it.id == _config.value.activePresetId }
        val next = list[(curIdx + 1).mod(list.size)]
        selectPreset(next.id, applyPresetDefaults = true)
        return next
    }

    fun randomPreset(): VisualizerPreset {
        val list = _presets.value
        val curId = _config.value.activePresetId
        val pool = list.filter { it.id != curId }.ifEmpty { list }
        val picked = pool.random()
        selectPreset(picked.id, applyPresetDefaults = true)
        return picked
    }

    fun resetTuning() {
        val cur = activePreset()
        update {
            it.copy(
                palette = VisualizerPalette.COVER,
                sensitivity = cur.defaultSensitivity,
                speed = cur.defaultSpeed,
                feedback = cur.defaultFeedback,
                brightness = cur.defaultBrightness,
                opacity = 0.84f
            )
        }
    }

    fun reportShaderError(error: String?) {
        _lastShaderError.value = error?.take(220)
    }

    fun saveCurrentAsCustomPreset(rawName: String): VisualizerPreset? {
        val name = rawName.trim().take(36)
        if (name.isEmpty()) return null
        val curCfg = _config.value
        val base = activePreset(curCfg)
        val saved = VisualizerPreset(
            id = "custom_${System.currentTimeMillis()}_${(Math.random() * 9999).toInt()}",
            name = name,
            category = VisualizerCategory.CUSTOM,
            builtInKey = base.builtInKey,
            customGlsl = base.customGlsl,
            isCustom = true,
            usesFeedback = base.usesFeedback,
            defaultSensitivity = curCfg.sensitivity,
            defaultSpeed = curCfg.speed,
            defaultFeedback = curCfg.feedback,
            defaultBrightness = curCfg.brightness,
            savedPalette = curCfg.palette,
            savedOpacity = curCfg.opacity
        )
        addCustomPreset(saved)
        selectPreset(saved.id, applyPresetDefaults = false)
        return saved
    }

    fun importFromUri(ctx: Context, uri: Uri, displayName: String): VisualizerPreset? {
        init(ctx)
        val raw = runCatching {
            ctx.contentResolver.openInputStream(uri)?.use { ins ->
                val bytes = ins.readBytes()
                if (bytes.size in 16..512_000) String(bytes, Charsets.UTF_8) else null
            }
        }.getOrNull() ?: return null
        val parsed = VisualizerCodec.parseImportedText(raw, displayName) ?: return null
        addCustomPreset(parsed)
        selectPreset(parsed.id, applyPresetDefaults = true)
        return parsed
    }

    private fun ensureCustomLoaded(app: Context) {
        if (customLoaded) return
        synchronized(fileLock) {
            if (customLoaded) return
            val loaded = loadCustomPresets(app)
            synchronized(ioLock) {
                if (!customLoaded) {
                    val cur = customList
                    customList = if (cur.isEmpty()) loaded else {
                        val names = cur.mapTo(HashSet()) { it.name.lowercase(Locale.ROOT) }
                        loaded.filterNot { it.name.lowercase(Locale.ROOT) in names } + cur
                    }
                    _presets.value = VisualizerShaders.builtInPresets + customList
                    customLoaded = true
                }
            }
        }
    }

    private fun flushCustomPresets(app: Context) {
        synchronized(fileLock) {
            val (seq, latest) = synchronized(ioLock) {
                if (saveSeq <= lastSavedSeq) return
                saveSeq to customList
            }
            saveCustomPresets(app, latest)
            synchronized(ioLock) { if (seq > lastSavedSeq) lastSavedSeq = seq }
        }
    }

    fun deleteCustomPreset(id: String) {
        val app = appCtx ?: return
        ensureCustomLoaded(app)
        var changed = false
        synchronized(ioLock) {
            val next = customList.filterNot { it.id == id }
            if (next.size != customList.size) {
                customList = next
                _presets.value = VisualizerShaders.builtInPresets + next
                saveSeq++
                changed = true
            }
        }
        if (!changed) return
        ioScope.launch { flushCustomPresets(app) }
        if (_config.value.activePresetId == id) {
            selectPreset("prism_lasers", applyPresetDefaults = false)
        }
    }

    private fun addCustomPreset(item: VisualizerPreset) {
        val app = appCtx ?: return
        ensureCustomLoaded(app)
        synchronized(ioLock) {
            val next = customList.filterNot { it.name.equals(item.name, ignoreCase = true) } + item
            customList = next
            _presets.value = VisualizerShaders.builtInPresets + next
            saveSeq++
        }
        ioScope.launch { flushCustomPresets(app) }
    }

    fun reloadFromDisk(ctx: Context) {
        val app = ctx.applicationContext
        prefs = null
        customLoaded = false
        init(app)
        val loaded = loadCustomPresets(app)
        synchronized(fileLock) {
            customList = loaded
            customLoaded = true
        }
        _presets.value = VisualizerShaders.builtInPresets + loaded
    }

    private fun customFile(ctx: Context): File = File(ctx.filesDir, "visualizer_presets.json")

    private fun saveCustomPresets(ctx: Context, list: List<VisualizerPreset>) {
        runCatching {
                val arr = JSONArray()
                list.forEach { p ->
                    val o = JSONObject()
                        .put("id", p.id)
                        .put("name", p.name)
                        .put("base", p.builtInKey)
                        .put("glsl", p.customGlsl)
                        .put("fb", p.usesFeedback)
                        .put("sens", p.defaultSensitivity.toDouble())
                        .put("spd", p.defaultSpeed.toDouble())
                        .put("decay", p.defaultFeedback.toDouble())
                        .put("br", p.defaultBrightness.toDouble())
                    p.savedPalette?.let { o.put("pal", it.name) }
                    p.savedOpacity?.let { o.put("op", it.toDouble()) }
                    arr.put(o)
                }
                val f = customFile(ctx)
                val tmp = File(ctx.filesDir, "visualizer_presets.json.tmp")
                tmp.writeText(arr.toString(), Charsets.UTF_8)
                if (!tmp.renameTo(f)) { tmp.copyTo(f, overwrite = true); tmp.delete() }
            }
    }

    private fun loadCustomPresets(ctx: Context): List<VisualizerPreset> = runCatching {
        val f = customFile(ctx)
        if (!f.exists() || f.length() < 4L) return emptyList()
        val arr = JSONArray(f.readText(Charsets.UTF_8))
        List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            VisualizerPreset(
                id = o.optString("id", "custom_$i"),
                name = o.optString("name", "Custom").trim().ifEmpty { "Custom" },
                category = VisualizerCategory.CUSTOM,
                builtInKey = o.optString("base", "prism_lasers"),
                customGlsl = o.optString("glsl", ""),
                isCustom = true,
                usesFeedback = o.optBoolean("fb", true),
                defaultSensitivity = o.optDouble("sens", 1.15).toFloat().coerceIn(0.4f, 2.5f),
                defaultSpeed = o.optDouble("spd", 1.0).toFloat().coerceIn(0.25f, 2.5f),
                defaultFeedback = o.optDouble("decay", 0.86).toFloat().coerceIn(0f, 0.96f),
                defaultBrightness = o.optDouble("br", 1.0).toFloat().coerceIn(0.35f, 1.6f),
                savedPalette = o.optString("pal", "").takeIf { it.isNotEmpty() }?.let {
                    runCatching { VisualizerPalette.valueOf(it) }.getOrNull()
                },
                savedOpacity = if (o.has("op")) o.optDouble("op", 0.84).toFloat().coerceIn(0.25f, 1f) else null
            )
        }
    }.getOrDefault(emptyList())
}
