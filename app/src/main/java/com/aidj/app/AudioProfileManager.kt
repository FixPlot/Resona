package com.aidj.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import kotlin.math.abs
import kotlin.math.log10

enum class AudioOutputRoute { SPEAKER, WIRED, BLUETOOTH }
enum class AudioDeviceKind { SPEAKER, WIRED, USB, BLUETOOTH, HDMI }

@Immutable
data class OutputDeviceItem(
    val id: Int,
    val name: String,
    val route: AudioOutputRoute,
    val kind: AudioDeviceKind,
    val androidType: Int
)

@Immutable
data class AudioOutputUiState(
    val devices: List<OutputDeviceItem> = emptyList(),
    val activeDeviceId: Int = 0,
    val activeDeviceName: String = "",
    val activeRoute: AudioOutputRoute = AudioOutputRoute.SPEAKER,
    val activeKind: AudioDeviceKind = AudioDeviceKind.SPEAKER,
    val manualPinnedId: Int? = null,
    val hasExternalDevices: Boolean = false
)

object AudioProfileManager {
    private var initialized = false
    private var audioManager: AudioManager? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var btVerifyRunnable: Runnable? = null

    @Volatile var activeDeviceType: Int = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        private set

    private val _state = MutableStateFlow(AudioOutputUiState())
    val state = _state.asStateFlow()

    private val _dvcHeadroomDb = MutableStateFlow(0f)
    val dvcHeadroomDb = _dvcHeadroomDb.asStateFlow()
    @Volatile private var lastPushedDb = -1f

    @Volatile private var manualPinnedId: Int? = null
    @Volatile private var currentDeviceInfo: AudioDeviceInfo? = null
    @Volatile private var lastAppliedId: Int = -1
    private val deviceMap = LinkedHashMap<Int, AudioDeviceInfo>()

    fun activeDeviceInfo(): AudioDeviceInfo? = currentDeviceInfo

    fun init(ctx: Context) {
        if (initialized) return
        initialized = true
        val app = ctx.applicationContext
        val am = app.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        audioManager = am
        refresh(am, addedIds = emptySet(), forceApply = false)

        val cb = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                val addedExt = addedDevices.orEmpty()
                    .filter { classifyDevice(it)?.let { c -> c.route != AudioOutputRoute.SPEAKER } == true }
                    .mapTo(HashSet()) { it.id }
                if (addedExt.isNotEmpty()) {
                    // New headphones/BT plugged in -> auto-follow them instead of staying pinned to speaker
                    manualPinnedId = null
                }
                refresh(am, addedIds = addedExt, forceApply = addedExt.isNotEmpty())
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                val removedIds = removedDevices.orEmpty().mapTo(HashSet()) { it.id }
                if (manualPinnedId != null && manualPinnedId in removedIds) {
                    manualPinnedId = null
                }
                refresh(am, addedIds = emptySet(), forceApply = removedIds.isNotEmpty())
            }
        }
        runCatching { am.registerAudioDeviceCallback(cb, mainHandler) }

        val volReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                val stream = intent?.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1) ?: -1
                if (stream != -1 && stream != AudioManager.STREAM_MUSIC) return
                refreshDvcHeadroom()
                context?.let { VolumeHudController.syncExternalVolume(it) }
            }
        }
        val filter = IntentFilter("android.media.VOLUME_CHANGED_ACTION")
        runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                app.registerReceiver(volReceiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                app.registerReceiver(volReceiver, filter)
            }
        }
    }

    fun refreshNow() {
        val am = audioManager ?: return
        refresh(am, addedIds = emptySet(), forceApply = false)
    }

    fun selectDevice(deviceId: Int) {
        val am = audioManager ?: return
        manualPinnedId = deviceId
        refresh(am, addedIds = emptySet(), forceApply = true)
    }

    private fun refresh(am: AudioManager, addedIds: Set<Int>, forceApply: Boolean) {
        val outs = runCatching { am.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrNull().orEmpty()
        val dedup = LinkedHashMap<String, Pair<OutputDeviceItem, AudioDeviceInfo>>()

        for (d in outs) {
            val item = classifyDevice(d) ?: continue
            val addr = if (Build.VERSION.SDK_INT >= 28) runCatching { d.address.orEmpty() }.getOrDefault("") else ""
            val key = when (item.kind) {
                AudioDeviceKind.SPEAKER -> "speaker"
                AudioDeviceKind.BLUETOOTH -> {
                    val normAddr = addr.takeIf { it.isNotBlank() && it != "00:00:00:00:00:00" }
                    "bt:" + (normAddr ?: item.name.lowercase(Locale.ROOT).ifBlank { d.id.toString() })
                }
                else -> "ext:${item.kind.name}:${item.name.lowercase(Locale.ROOT)}"
            }
            val prev = dedup[key]
            if (prev == null || (item.androidType == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP && prev.first.androidType != AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)) {
                dedup[key] = item to d
            }
        }

        val sortedPairs = dedup.values.sortedWith(compareBy<Pair<OutputDeviceItem, AudioDeviceInfo>> {
            when (it.first.kind) {
                AudioDeviceKind.BLUETOOTH -> 0
                AudioDeviceKind.USB -> 1
                AudioDeviceKind.WIRED -> 2
                AudioDeviceKind.HDMI -> 3
                AudioDeviceKind.SPEAKER -> 4
            }
        }.thenBy { it.first.name.lowercase(Locale.ROOT) })

        val list = sortedPairs.map { it.first }
        synchronized(deviceMap) {
            deviceMap.clear()
            sortedPairs.forEach { (item, info) -> deviceMap[item.id] = info }
        }

        val pinned = manualPinnedId
        var chosenPair = if (pinned != null) sortedPairs.firstOrNull { it.first.id == pinned } else null
        if (chosenPair == null && pinned != null) manualPinnedId = null

        if (chosenPair == null && addedIds.isNotEmpty()) {
            chosenPair = sortedPairs.firstOrNull { it.first.id in addedIds }
        }
        if (chosenPair == null && Build.VERSION.SDK_INT >= 33) {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build()
            val sysPreferred = runCatching { am.getAudioDevicesForAttributes(attrs) }.getOrNull().orEmpty()
            for (sd in sysPreferred) {
                val hit = sortedPairs.firstOrNull { it.first.id == sd.id }
                    ?: sortedPairs.firstOrNull { it.first.androidType == sd.type }
                if (hit != null) { chosenPair = hit; break }
            }
        }
        if (chosenPair == null) {
            chosenPair = sortedPairs.firstOrNull { it.first.route == AudioOutputRoute.WIRED }
                ?: sortedPairs.firstOrNull { it.first.route == AudioOutputRoute.BLUETOOTH }
                ?: sortedPairs.firstOrNull { it.first.route == AudioOutputRoute.SPEAKER }
        }

        val activeItem = chosenPair?.first
        val activeInfo = chosenPair?.second
        val targetId = activeItem?.id ?: 0
        val targetRoute = activeItem?.route ?: AudioOutputRoute.SPEAKER
        val targetKind = activeItem?.kind ?: AudioDeviceKind.SPEAKER
        val targetName = activeItem?.name.orEmpty()
        val hasExternal = list.any { it.route != AudioOutputRoute.SPEAKER }

        activeDeviceType = activeItem?.androidType ?: AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        currentDeviceInfo = activeInfo

        _state.value = AudioOutputUiState(
            devices = list,
            activeDeviceId = targetId,
            activeDeviceName = targetName,
            activeRoute = targetRoute,
            activeKind = targetKind,
            manualPinnedId = manualPinnedId,
            hasExternalDevices = hasExternal
        )

        val changedDevice = targetId != lastAppliedId
        lastAppliedId = targetId

        val recreated = EqStore.onAudioRouteChanged(targetRoute, targetName)
        if (!recreated && (forceApply || changedDevice)) {
            val actualNativeId = if (NativeAudioEngine.loaded && EqStore.config.value.driver == AudioDriver.AAUDIO) {
                NativeAudioEngine.getActiveDeviceId()
            } else -1
            val needReopen = changedDevice || (targetId > 0 && actualNativeId > 0 && actualNativeId != targetId)
            DjEngine.applyPreferredAudioDevice(activeInfo, forceReopen = needReopen)
            if (needReopen) scheduleBluetoothVerify(targetId, targetKind, activeInfo)
        } else if (recreated) {
            scheduleBluetoothVerify(targetId, targetKind, activeInfo)
        }
        refreshDvcHeadroom()
    }

    private fun scheduleBluetoothVerify(targetId: Int, kind: AudioDeviceKind, devInfo: AudioDeviceInfo?) {
        btVerifyRunnable?.let { mainHandler.removeCallbacks(it) }
        btVerifyRunnable = null
        if (kind != AudioDeviceKind.BLUETOOTH || targetId <= 0) return
        val r = Runnable {
            if (_state.value.activeDeviceId != targetId) return@Runnable
            if (NativeAudioEngine.loaded && EqStore.config.value.driver == AudioDriver.AAUDIO) {
                val actualId = NativeAudioEngine.getActiveDeviceId()
                if (actualId != 0 && actualId != targetId) {
                    DjEngine.applyPreferredAudioDevice(devInfo, forceReopen = true)
                }
            }
        }
        btVerifyRunnable = r
        mainHandler.postDelayed(r, 420L)
    }

    fun refreshDvcHeadroom() {
        val am = audioManager ?: return
        val cfg = EqStore.config.value
        val eligible = cfg.dvcEnabled && cfg.dvcFloatHeadroom &&
            NativeAudioEngine.loaded && NativeAudioEngine.isFloatOutput() &&
            !(cfg.driver == AudioDriver.AAUDIO && NativeAudioEngine.isExclusive())
        if (!eligible) {
            applyDvcHeadroom(0f)
            return
        }
        val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val curVol = am.getStreamVolume(AudioManager.STREAM_MUSIC).coerceIn(0, maxVol)
        if (curVol <= 0 || curVol >= maxVol) {
            applyDvcHeadroom(0f)
            return
        }
        val fallbackDevType = when (_state.value.activeRoute) {
            AudioOutputRoute.BLUETOOTH -> AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
            AudioOutputRoute.WIRED -> AudioDeviceInfo.TYPE_WIRED_HEADPHONES
            AudioOutputRoute.SPEAKER -> AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        }
        var attenDb = 0f
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val d1 = runCatching {
                am.getStreamVolumeDb(AudioManager.STREAM_MUSIC, curVol, activeDeviceType)
            }.getOrDefault(Float.NaN)
            val d2 = if (d1.isFinite() && d1 < -0.1f) d1 else runCatching {
                am.getStreamVolumeDb(AudioManager.STREAM_MUSIC, curVol, fallbackDevType)
            }.getOrDefault(Float.NaN)
            if (d2.isFinite() && d2 < -0.1f) attenDb = -d2
        }
        if (attenDb <= 0.1f) {
            val ratio = curVol.toDouble() / maxVol.toDouble()
            attenDb = (-20.0 * log10(ratio * ratio)).toFloat().coerceAtLeast(0f)
        }
        val safeHeadroom = (attenDb - 1.5f).coerceIn(0f, 15f)
        applyDvcHeadroom(safeHeadroom)
    }

    private fun applyDvcHeadroom(db: Float) {
        val rounded = ((db * 10f).toInt() / 10f).coerceIn(0f, 15f)
        if (abs(_dvcHeadroomDb.value - rounded) >= 0.05f) {
            _dvcHeadroomDb.value = rounded
        }
        if (NativeAudioEngine.loaded && abs(lastPushedDb - rounded) >= 0.05f) {
            lastPushedDb = rounded
            NativeAudioEngine.setDvcHeadroomDb(rounded)
        }
    }

    private fun cleanExternalName(raw: String): String {
        val t = raw.trim()
        if (t.isEmpty() || t.equals(Build.MODEL, true) || t.equals(Build.DEVICE, true) || t.equals("Phone", true)) {
            return ""
        }
        return t
    }

    private fun classifyDevice(d: AudioDeviceInfo): OutputDeviceItem? {
        val rawName = d.productName?.toString()?.trim().orEmpty()
        return when (d.type) {
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_BLE_SPEAKER,
            AudioDeviceInfo.TYPE_HEARING_AID ->
                OutputDeviceItem(d.id, rawName.ifBlank { "Bluetooth" }, AudioOutputRoute.BLUETOOTH, AudioDeviceKind.BLUETOOTH, d.type)

            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_USB_DEVICE,
            AudioDeviceInfo.TYPE_USB_ACCESSORY ->
                OutputDeviceItem(d.id, cleanExternalName(rawName), AudioOutputRoute.WIRED, AudioDeviceKind.USB, d.type)

            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_LINE_ANALOG,
            AudioDeviceInfo.TYPE_LINE_DIGITAL,
            AudioDeviceInfo.TYPE_AUX_LINE ->
                OutputDeviceItem(d.id, cleanExternalName(rawName), AudioOutputRoute.WIRED, AudioDeviceKind.WIRED, d.type)

            AudioDeviceInfo.TYPE_HDMI,
            AudioDeviceInfo.TYPE_HDMI_ARC,
            AudioDeviceInfo.TYPE_HDMI_EARC ->
                OutputDeviceItem(d.id, cleanExternalName(rawName).ifBlank { "HDMI Audio" }, AudioOutputRoute.WIRED, AudioDeviceKind.HDMI, d.type)

            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER ->
                OutputDeviceItem(d.id, "", AudioOutputRoute.SPEAKER, AudioDeviceKind.SPEAKER, d.type)

            else -> null
        }
    }
}
