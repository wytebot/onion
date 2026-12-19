package com.dfox.onion.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build

/** Where playback is going right now. Bluetooth is kept apart from wired/USB because its codec delay (150-300+ ms) makes live monitoring unusable. */
enum class AudioRoute { Speaker, Wired, Bluetooth, Mixed }

/**
 * Classifies audio outputs. [connected] is true for any headphone-like output (the speaker would not be used),
 * [route] says which kind is in use, and [monitorSafe] is true only when playback is on a wired or USB headset.
 */
object Headphones {
    private val WIRED = setOf(
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET,
        AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE,
    )
    private val BLUETOOTH = setOf(
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_BROADCAST,
        AudioDeviceInfo.TYPE_HEARING_AID,
    )
    private val MEDIA = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()

    /** Outputs that media playback would use. Android 13+ answers directly; older versions fall back to everything attached. */
    private fun outputs(am: AudioManager): List<AudioDeviceInfo> {
        if (Build.VERSION.SDK_INT >= 33) {
            try { return am.getAudioDevicesForAttributes(MEDIA) } catch (_: Throwable) { /* fall through to the device list */ }
        }
        return am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()
    }

    fun route(am: AudioManager): AudioRoute {
        val outs = outputs(am)
        val wired = outs.any { it.type in WIRED }
        val bt = outs.any { it.type in BLUETOOTH }
        return when {
            wired && bt -> AudioRoute.Mixed      // cannot tell which one Android will use: treat Bluetooth as possible
            bt -> AudioRoute.Bluetooth
            wired -> AudioRoute.Wired
            else -> AudioRoute.Speaker
        }
    }

    /** Any headphone-like output is attached (wired, USB or Bluetooth). */
    fun connected(am: AudioManager): Boolean = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in WIRED || it.type in BLUETOOTH }
    fun connected(ctx: Context): Boolean = connected(ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager)

    /** Live input monitoring is only usable on a wired or USB headset. */
    fun monitorSafe(am: AudioManager): Boolean = route(am) == AudioRoute.Wired

    /** True if playback may go over Bluetooth (so a take will be heard late). */
    fun bluetoothInUse(am: AudioManager): Boolean = route(am).let { it == AudioRoute.Bluetooth || it == AudioRoute.Mixed }

    /**
     * Rough codec + radio delay for the active Bluetooth output, in ms. Stream timestamps cannot see it, so the
     * engine adds it to the recording trim. It is an estimate; headphones vary by 100 ms or more.
     */
    fun routeLatencyMs(am: AudioManager): Float {
        if (route(am) != AudioRoute.Bluetooth) return 0f   // wired, speaker, or unclear (Mixed): add nothing rather than over-shift
        val outs = outputs(am)
        return when {
            outs.any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP } -> 200f
            outs.any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO } -> 150f
            outs.any { it.type == AudioDeviceInfo.TYPE_BLE_HEADSET || it.type == AudioDeviceInfo.TYPE_BLE_BROADCAST } -> 100f
            outs.any { it.type == AudioDeviceInfo.TYPE_HEARING_AID } -> 100f
            else -> 0f
        }
    }

    /** Why live monitoring cannot be switched on, or null if it can. */
    fun monitorBlockReason(am: AudioManager): String? = when (route(am)) {
        AudioRoute.Wired -> null
        AudioRoute.Speaker -> "Plug in wired headphones first — monitoring through the speaker would feed back"
        AudioRoute.Bluetooth -> "Live monitoring is off over Bluetooth — it adds 150–300 ms of delay. Use wired or USB headphones"
        AudioRoute.Mixed -> "Bluetooth is also connected, so the sound may play late. Disconnect Bluetooth to monitor live"
    }
}
