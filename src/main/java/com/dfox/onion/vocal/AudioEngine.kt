package com.dfox.onion.vocal

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts

object AudioEngine {
    init { System.loadLibrary("vocaldsp") }
    private external fun nativeStart(unprocessed: Boolean): Boolean
    private external fun nativeStop()
    private external fun nativeSetSmoothness(value: Float)

    fun start(context: Context): Boolean {
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return false
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        return nativeStart(am.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true")
    }
    fun stop() = nativeStop()
    fun setSmoothness(value: Float) = nativeSetSmoothness(value)
}

/** Create as an Activity property, then call toggleOn() from a button. Wear headphones. */
class MicPermission(private val activity: ComponentActivity, private val onResult: (Boolean) -> Unit) {
    private val launcher = activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        onResult(ok && AudioEngine.start(activity))
    }
    fun toggleOn() = launcher.launch(Manifest.permission.RECORD_AUDIO)   // returns at once if already granted
}
// UI: Slider(value = s, onValueChange = { s = it; AudioEngine.setSmoothness(it) })
// Activity.onStop(): AudioEngine.stop()
