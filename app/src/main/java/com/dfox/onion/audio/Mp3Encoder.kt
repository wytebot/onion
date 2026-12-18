package com.dfox.onion.audio

import java.io.File

/**
 * MP3 export. Android's MediaCodec cannot encode MP3, so this goes through the native LAME encoder.
 * [available] is false in builds without LAME (see app/src/main/cpp/CMakeLists.txt); the UI then hides MP3.
 */
object Mp3Encoder {
    val available: Boolean by lazy { runCatching { NativeBridge.nMp3Available() }.getOrDefault(false) }

    /** Returns false if the encoder is missing or the encode fails. A failed encode leaves no file behind. */
    fun wavToMp3(wav: File, out: File, kbps: Int = 192): Boolean =
        available && runCatching { NativeBridge.nEncodeMp3(wav.absolutePath, out.absolutePath, kbps) }.getOrDefault(false)
}

/** MIME type for a finished mix file extension (wav, mp3 or m4a). */
fun mixMime(ext: String): String = when (ext) {
    "wav" -> "audio/wav"
    "mp3" -> "audio/mpeg"
    else -> "audio/mp4"
}
