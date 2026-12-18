package com.dfox.onion.audio

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager

/** True when audio is going somewhere other than the phone speaker/earpiece (wired, USB or Bluetooth headphones). */
object Headphones {
    private val TYPES = buildSet {
        add(AudioDeviceInfo.TYPE_WIRED_HEADPHONES); add(AudioDeviceInfo.TYPE_WIRED_HEADSET)
        add(AudioDeviceInfo.TYPE_USB_HEADSET); add(AudioDeviceInfo.TYPE_USB_DEVICE)
        add(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP); add(AudioDeviceInfo.TYPE_BLUETOOTH_SCO)
        add(AudioDeviceInfo.TYPE_BLE_HEADSET); add(AudioDeviceInfo.TYPE_BLE_BROADCAST)
        add(AudioDeviceInfo.TYPE_HEARING_AID)
    }
    fun connected(am: AudioManager): Boolean = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in TYPES }
    fun connected(ctx: Context): Boolean = connected(ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager)
}
