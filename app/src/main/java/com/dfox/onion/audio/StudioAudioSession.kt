package com.dfox.onion.audio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper

/**
 * Audio focus and "becoming noisy" handling for Studio playback and recording (PreviewPlayer does the same for previews).
 * Main thread only. It reports what happened; the owner decides what to pause or stop.
 *
 * - [acquire] asks for focus (refused during a call, for example) and starts listening for headphones being unplugged.
 * - A transient loss (call, assistant) arrives as [Listener.onFocusLost] with transient = true; the request is kept so
 *   [Listener.onFocusGained] can fire when the other app is done. A permanent loss drops the request.
 * - Ducking requests from notifications are ignored: a studio take should not change level mid-song.
 */
class StudioAudioSession(private val ctx: Context, private val listener: Listener) {
    interface Listener {
        fun onFocusLost(transient: Boolean)
        fun onFocusGained()
        /** Headphones or a Bluetooth route went away and audio would switch to the speaker. */
        fun onBecomingNoisy()
    }

    private val am = ctx.getSystemService(AudioManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
    private var request: AudioFocusRequest? = null
    private var receiverOn = false

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> { drop(); listener.onFocusLost(transient = false) }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> listener.onFocusLost(transient = true)
            AudioManager.AUDIOFOCUS_GAIN -> listener.onFocusGained()
            else -> Unit   // LOSS_TRANSIENT_CAN_DUCK: keep going
        }
    }

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) listener.onBecomingNoisy()
        }
    }

    /** True while a focus request is held. */
    val held: Boolean get() = request != null

    /** Requests focus (if not already held) and starts the unplug listener. Returns false if focus was refused. */
    fun acquire(): Boolean {
        if (request == null) {
            val r = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(attributes)
                .setAcceptsDelayedFocusGain(false)
                .setOnAudioFocusChangeListener(focusListener, handler)
                .build()
            if (am.requestAudioFocus(r) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return false
            request = r
        }
        if (!receiverOn) {
            ctx.registerReceiver(noisyReceiver, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
            receiverOn = true
        }
        return true
    }

    /** Gives focus back and stops listening. Safe to call when nothing is held. */
    fun release() = drop()

    private fun drop() {
        request?.let { am.abandonAudioFocusRequest(it) }
        request = null
        if (receiverOn) { runCatching { ctx.unregisterReceiver(noisyReceiver) }; receiverOn = false }
    }
}
