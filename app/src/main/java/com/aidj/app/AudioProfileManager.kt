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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs
import kotlin.math.log10

enum class AudioOutputRoute { SPEAKER, WIRED, BLUETOOTH }

object AudioProfileManager {
    private var initialized = false
    private var audioManager: AudioManager? = null
    @Volatile var activeDeviceType: Int = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        private set

    private val _dvcHeadroomDb = MutableStateFlow(0f)
    val dvcHeadroomDb = _dvcHeadroomDb.asStateFlow()
    @Volatile private var lastPushedDb = -1f

    fun init(ctx: Context) {
        if (initialized) return
        initialized = true
        val app = ctx.applicationContext
        val am = app.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        audioManager = am
        refresh(am)
        val cb = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) = refresh(am)
            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) = refresh(am)
        }
        runCatching { am.registerAudioDeviceCallback(cb, Handler(Looper.getMainLooper())) }

        val volReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                refreshDvcHeadroom()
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

    private fun refresh(am: AudioManager) {
        val (route, name, devType) = detectRoute(am)
        activeDeviceType = devType
        EqStore.onAudioRouteChanged(route, name)
        refreshDvcHeadroom()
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
        val fallbackDevType = when (EqStore.activeRoute.value) {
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

    private fun classifyDevice(d: AudioDeviceInfo): Triple<AudioOutputRoute, String, Int>? = when (d.type) {
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_HEARING_AID ->
            Triple(AudioOutputRoute.BLUETOOTH, d.productName?.toString()?.trim().orEmpty(), d.type)
        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_LINE_ANALOG, AudioDeviceInfo.TYPE_LINE_DIGITAL ->
            Triple(AudioOutputRoute.WIRED, d.productName?.toString()?.trim().orEmpty(), d.type)
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER ->
            Triple(AudioOutputRoute.SPEAKER, "", d.type)
        else -> null
    }

    private fun detectRoute(am: AudioManager): Triple<AudioOutputRoute, String, Int> {
        if (Build.VERSION.SDK_INT >= 33) {
            val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
            runCatching { am.getAudioDevicesForAttributes(attrs) }.getOrNull()?.forEach { classifyDevice(it)?.let { r -> return r } }
        }
        val outs = runCatching { am.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrNull()
            ?: return Triple(AudioOutputRoute.SPEAKER, "", AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
        for (d in outs) classifyDevice(d)?.takeIf { it.first == AudioOutputRoute.WIRED }?.let { return it }
        for (d in outs) classifyDevice(d)?.takeIf { it.first == AudioOutputRoute.BLUETOOTH }?.let { return it }
        return Triple(AudioOutputRoute.SPEAKER, "", AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
    }
}
