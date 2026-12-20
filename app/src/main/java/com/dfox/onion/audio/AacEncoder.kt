package com.dfox.onion.audio

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Encodes one of our own PCM16 WAV files (44-byte header) to AAC in an .m4a. Android has no MP3 encoder, so AAC is the compressed format. */
object AacEncoder {
    fun wavToM4a(wav: File, out: File, bitRate: Int = 192_000): Boolean {
        var codec: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var muxStarted = false
        return try {
            RandomAccessFile(wav, "r").use { raf ->
                val h = ByteArray(44).also { raf.readFully(it) }
                val bb = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN)
                val ch = bb.getShort(22).toInt()
                val rate = bb.getInt(24)
                val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, ch).apply {
                    setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                    setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
                    setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
                }
                codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).also {
                    it.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE); it.start()
                }
                muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                val mx = muxer ?: error("Muxer was not created")
                val c = codec ?: error("Encoder was not created")
                val info = MediaCodec.BufferInfo()
                val buf = ByteArray(8192)
                val frameBytes = 2 * ch
                var track = -1
                var inputDone = false
                var bytesIn = 0L
                while (true) {
                    if (!inputDone) {
                        val i = c.dequeueInputBuffer(10_000)
                        if (i >= 0) {
                            val ib = c.getInputBuffer(i) ?: error("Encoder has no input buffer")
                            ib.clear()
                            var n = raf.read(buf, 0, minOf(buf.size, ib.capacity()))
                            n -= n % frameBytes
                            val pts = bytesIn / frameBytes * 1_000_000L / rate
                            if (n <= 0) { c.queueInputBuffer(i, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true }
                            else { ib.put(buf, 0, n); c.queueInputBuffer(i, 0, n, pts, 0); bytesIn += n }
                        }
                    }
                    val o = c.dequeueOutputBuffer(info, 10_000)
                    if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        track = mx.addTrack(c.outputFormat); mx.start(); muxStarted = true
                    } else if (o >= 0) {
                        val ob = c.getOutputBuffer(o) ?: error("Encoder has no output buffer")
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                        if (info.size > 0 && muxStarted) { ob.position(info.offset); ob.limit(info.offset + info.size); mx.writeSampleData(track, ob, info) }
                        c.releaseOutputBuffer(o, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                    }
                }
            }
            true
        } catch (t: Throwable) {
            android.util.Log.e("AacEncoder", "encode failed", t); out.delete(); false
        } finally {
            runCatching { codec?.stop() }; runCatching { codec?.release() }
            runCatching { if (muxStarted) muxer?.stop() }; runCatching { muxer?.release() }
        }
    }
}
