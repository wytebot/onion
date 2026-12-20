package com.dfox.onion.audio

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteOrder

/** Decodes any audio the phone can play (mp3, m4a, ogg, wav, flac…) into a 16-bit PCM WAV the native engine can load. */
object AudioImporter {
    /**
     * Float to 16-bit with TPDF dither: two uniform values in (-0.5, 0.5) LSB are summed before rounding, so the
     * quantisation error does not track the signal. Plain truncation adds distortion that is audible on quiet tails.
     */
    private fun toPcm16(v: Float, rnd: java.util.Random): Int {
        val s = v.coerceIn(-1f, 1f) * 32767f + (rnd.nextFloat() - 0.5f) + (rnd.nextFloat() - 0.5f)
        return Math.round(s).coerceIn(-32768, 32767)
    }

    /** Returns the duration in seconds. Blocking: call from a background thread. Throws if the file isn't audio. */
    fun toWav(ctx: Context, uri: Uri, dest: File): Float {
        // Fixed seed: the same source always imports to the same bytes.
        val rnd = java.util.Random(0x5EEDL)
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            ex.setDataSource(ctx, uri, null)
            var idx = -1
            var fmt: MediaFormat? = null
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) { idx = i; fmt = f; break }
            }
            require(idx >= 0 && fmt != null) { "No audio track" }
            ex.selectTrack(idx)
            val mime = fmt.getString(MediaFormat.KEY_MIME) ?: error("The file has no audio format")
            val c = MediaCodec.createDecoderByType(mime)
            codec = c
            c.configure(fmt, null, null, 0)
            c.start()

            var rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var inCh = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var isFloat = false
            val info = MediaCodec.BufferInfo()
            var inDone = false
            var outDone = false
            var frames = 0L
            var stalls = 0

            FileOutputStream(dest).buffered(1 shl 16).use { out ->
                out.write(ByteArray(44))   // header patched at the end
                while (!outDone) {
                    if (!inDone) {
                        val i = c.dequeueInputBuffer(10_000)
                        if (i >= 0) {
                            val buf = c.getInputBuffer(i) ?: error("Decoder has no input buffer")
                            val n = ex.readSampleData(buf, 0)
                            if (n < 0) { c.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inDone = true }
                            else { c.queueInputBuffer(i, 0, n, ex.sampleTime, 0); ex.advance() }
                        }
                    }
                    val o = c.dequeueOutputBuffer(info, 10_000)
                    when {
                        o >= 0 -> {
                            stalls = 0
                            val buf = c.getOutputBuffer(o) ?: error("Decoder has no output buffer")
                            if (info.size > 0) {
                                buf.position(info.offset); buf.limit(info.offset + info.size)
                                val outCh = minOf(inCh, 2)
                                val bytes = ByteArray(0).let { _ ->
                                    val nFrames: Int
                                    val arr: ByteArray
                                    if (isFloat) {
                                        val fb = buf.order(ByteOrder.nativeOrder()).asFloatBuffer()
                                        nFrames = fb.remaining() / inCh
                                        arr = ByteArray(nFrames * outCh * 2)
                                        var p = 0
                                        for (fr in 0 until nFrames) for (ch in 0 until inCh) {
                                            val v = fb.get()
                                            if (ch < outCh) { val s = toPcm16(v, rnd); arr[p++] = s.toByte(); arr[p++] = (s shr 8).toByte() }
                                        }
                                    } else {
                                        val sb = buf.order(ByteOrder.nativeOrder()).asShortBuffer()
                                        nFrames = sb.remaining() / inCh
                                        arr = ByteArray(nFrames * outCh * 2)
                                        var p = 0
                                        for (fr in 0 until nFrames) for (ch in 0 until inCh) {
                                            val s = sb.get().toInt()
                                            if (ch < outCh) { arr[p++] = s.toByte(); arr[p++] = (s shr 8).toByte() }
                                        }
                                    }
                                    frames += nFrames
                                    arr
                                }
                                out.write(bytes)
                            }
                            c.releaseOutputBuffer(o, false)
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outDone = true
                        }
                        o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val nf = c.outputFormat
                            rate = nf.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            inCh = nf.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            isFloat = nf.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                                nf.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                        }
                        else -> if (inDone && ++stalls > 300) error("Decoder stalled")   // ~3 s with nothing coming out
                    }
                }
            }
            val outCh = minOf(inCh, 2)
            RandomAccessFile(dest, "rw").use { raf ->
                val dataBytes = frames * outCh * 2
                val h = java.nio.ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
                h.put("RIFF".toByteArray()).putInt((36 + dataBytes).toInt()).put("WAVEfmt ".toByteArray())
                h.putInt(16).putShort(1).putShort(outCh.toShort()).putInt(rate).putInt(rate * outCh * 2)
                h.putShort((outCh * 2).toShort()).putShort(16).put("data".toByteArray()).putInt(dataBytes.toInt())
                raf.seek(0); raf.write(h.array())
            }
            require(frames > 0) { "Decoded no audio" }
            return frames.toFloat() / rate
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            ex.release()
        }
    }
}
