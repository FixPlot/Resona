package com.aidj.app

import android.content.Context
import android.media.AudioDeviceCallback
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
        val (route, name) = detectRoute(am)
        EqStore.onAudioRouteChanged(route, name)
    }

    private fun detectRoute(am: AudioManager): Pair<AudioOutputRoute, String> {
        val outs = runCatching { am.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrNull()
            ?: return AudioOutputRoute.SPEAKER to ""

        for (d in outs) {
            when (d.type) {
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                AudioDeviceInfo.TYPE_BLE_HEADSET,
                AudioDeviceInfo.TYPE_BLE_SPEAKER,
                AudioDeviceInfo.TYPE_HEARING_AID -> {
                    val n = d.productName?.toString()?.trim().orEmpty()
                    return AudioOutputRoute.BLUETOOTH to n
                }
            }
        }
        for (d in outs) {
            when (d.type) {
                AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                AudioDeviceInfo.TYPE_USB_HEADSET,
                AudioDeviceInfo.TYPE_USB_DEVICE,
                AudioDeviceInfo.TYPE_LINE_ANALOG,
                AudioDeviceInfo.TYPE_LINE_DIGITAL -> {
                    val n = d.productName?.toString()?.trim().orEmpty()
                    return AudioOutputRoute.WIRED to n
                }
            }
        }
        return AudioOutputRoute.SPEAKER to ""
    }
}
