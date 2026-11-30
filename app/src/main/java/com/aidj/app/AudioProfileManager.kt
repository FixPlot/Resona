package com.aidj.app

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.os.Build
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper

enum class AudioOutputRoute { SPEAKER, WIRED, BLUETOOTH }

object AudioProfileManager {
    private var initialized = false
    private var audioManager: AudioManager? = null

    fun init(ctx: Context) {
        if (initialized) return
        initialized = true
        val am = ctx.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        audioManager = am
        refresh(am)
        val cb = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) = refresh(am)
            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) = refresh(am)
        }
        runCatching { am.registerAudioDeviceCallback(cb, Handler(Looper.getMainLooper())) }
    }

    private fun refresh(am: AudioManager) {
        val (route, name, devType) = detectRoute(am)
        DvcManager.onRouteChanged(route, devType, name)
        EqStore.onAudioRouteChanged(route, name)
    }

    private fun classifyDevice(d: AudioDeviceInfo): Triple<AudioOutputRoute, String, Int>? = when (d.type) {
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_HEARING_AID ->
            Triple(AudioOutputRoute.BLUETOOTH, d.productName?.toString()?.trim().orEmpty(), d.type)
        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_LINE_ANALOG, AudioDeviceInfo.TYPE_LINE_DIGITAL ->
            Triple(AudioOutputRoute.WIRED, d.productName?.toString()?.trim().orEmpty(), d.type)
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> Triple(AudioOutputRoute.SPEAKER, "", d.type)
        else -> null
    }

    private fun detectRoute(am: AudioManager): Triple<AudioOutputRoute, String, Int> {
        if (Build.VERSION.SDK_INT >= 33) {
            val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
            runCatching { am.getAudioDevicesForAttributes(attrs) }.getOrNull()?.forEach { classifyDevice(it)?.let { r -> return r } }
        }
        val outs = runCatching { am.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrNull() ?: return Triple(AudioOutputRoute.SPEAKER, "", AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
        for (d in outs) classifyDevice(d)?.takeIf { it.first == AudioOutputRoute.WIRED }?.let { return it }
        for (d in outs) classifyDevice(d)?.takeIf { it.first == AudioOutputRoute.BLUETOOTH }?.let { return it }
        return Triple(AudioOutputRoute.SPEAKER, "", AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
    }
}
