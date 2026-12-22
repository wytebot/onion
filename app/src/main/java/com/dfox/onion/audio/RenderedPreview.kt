package com.dfox.onion.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import com.dfox.onion.data.Project
import com.dfox.onion.data.audibleEffects
import com.dfox.onion.data.playbackFile
import java.io.File
import java.security.MessageDigest

/**
 * Cache key for a rendered preview. Covers only what changes the sound: levels, pan, mute/solo, offsets, clip edits,
 * automation, FX and the audio file itself. Renaming a project or changing its lyrics does not change the key.
 */
fun renderKey(p: Project): String {
    val sb = StringBuilder()
    sb.append("lv=").append(AutoLevel.VERSION).append("|fx=8|")
    sb.append("blend=").append(KeyBlend.enabled).append(',').append(p.musicalKey).append(',').append(p.scale).append('|')   // fx: bump when effect voicing changes, so old renders are not reused
    sb.append("crop=").append(p.cropStartMs).append(',').append(p.cropEndMs).append('|')
    for (t in p.tracks) {
        val file = t.playbackFile?.let { File(it) }
        sb.append(t.id).append('|').append(t.playbackFile).append('|')
            .append(file?.length() ?: 0L).append(':').append(file?.lastModified() ?: 0L).append('|')
            .append(t.volume).append('|').append(t.clipVolume).append('|').append(t.pan).append('|').append(t.muted).append('|').append(t.solo).append('|')
            .append(t.offsetMs).append('|').append(t.trimStartMs).append('|').append(t.trimEndMs).append('|')
            .append(t.fadeInMs).append('|').append(t.fadeOutMs).append('|')
            .append(t.automationEnabled).append('|').append(t.automationStartVolume).append('|').append(t.automationEndVolume).append('|')
            .append(t.audibleEffects.toSortedMap().entries.joinToString(";") { (k, v) -> "$k=${v.enabled},${v.amount},${v.preset},${v.mix}" })
            .append('\n')
    }
    val digest = MessageDigest.getInstance("SHA-256").digest(sb.toString().toByteArray())
    return digest.take(16).joinToString("") { "%02x".format(it) }
}

/** The app-cache folder of offline renders. Only the newest render is kept; the OS may clear the whole folder at any time. */
class RenderedPreview(private val dir: File) {
    init { dir.mkdirs() }

    fun fileFor(key: String): File = File(dir, "$key.wav")
    fun partFor(key: String): File = File(dir, "$key.part")
    fun isCached(key: String): Boolean = fileFor(key).let { it.exists() && it.length() > 44 }

    /** Deletes every render except the one for [keep]. */
    fun prune(keep: String) { dir.listFiles()?.forEach { if (it.name != "$keep.wav") it.delete() } }
}

/**
 * Plays one WAV file with MediaPlayer, holding audio focus while it plays so calls and other apps can pause it.
 * Must be used from the main thread.
 */
class PreviewPlayer(private val ctx: Context) {
    private val audioManager = ctx.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
    private var player: MediaPlayer? = null
    private var focus: AudioFocusRequest? = null

    /** Called on the main thread when the file reaches its end (not when stopped by the caller). */
    var onFinished: (() -> Unit)? = null
    /** Called on the main thread when another app takes audio focus and playback stops. */
    var onFocusLost: (() -> Unit)? = null

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
            if (player != null) { stop(); onFocusLost?.invoke() }
        }
    }

    /** Starts playback. Returns false if audio focus was refused or the file couldn't be opened. */
    fun play(file: File): Boolean {
        stop()
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attributes)
            .setOnAudioFocusChangeListener(focusListener)
            .build()
        if (audioManager.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return false
        focus = request
        val mp = MediaPlayer()
        return try {
            mp.setAudioAttributes(attributes)
            mp.setDataSource(file.absolutePath)
            mp.prepare()
            mp.setOnCompletionListener { if (player === it) { stop(); onFinished?.invoke() } }
            mp.start()
            player = mp
            true
        } catch (e: Exception) {
            mp.release()
            abandonFocus()
            false
        }
    }

    /** True while a file is loaded (playing or paused). */
    val loaded: Boolean get() = player != null
    val isPlaying: Boolean get() = runCatching { player?.isPlaying == true }.getOrDefault(false)
    val positionMs: Int get() = runCatching { player?.currentPosition ?: 0 }.getOrDefault(0)
    val durationMs: Int get() = runCatching { player?.duration ?: 0 }.getOrDefault(0).coerceAtLeast(0)
    fun pause() { runCatching { player?.pause() } }
    /** Resumes a paused file; false when nothing is loaded. */
    fun resume(): Boolean = runCatching { player?.start() != null }.getOrDefault(false)
    fun seekTo(ms: Int) { runCatching { player?.seekTo(ms.coerceIn(0, durationMs)) } }

    fun stop() {
        val mp = player
        player = null
        if (mp != null) {
            runCatching { mp.stop() }
            mp.release()
        }
        abandonFocus()
    }

    private fun abandonFocus() {
        focus?.let { audioManager.abandonAudioFocusRequest(it) }
        focus = null
    }

    fun release() = stop()
}
