package com.dfox.onion.audio

import android.content.Context
import android.provider.OpenableColumns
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

    /**
     * Converts one decoder output buffer to interleaved 16-bit little-endian stereo/mono. The decoder may output 16-bit, float,
     * 24-bit packed or 32-bit integer PCM; reading everything as 16-bit turned the others into noise. More than two channels keep
     * the first two (front left/right). [stat] receives the frame count and the buffer's peak (0..32767).
     */
    private fun decodeToPcm16(buf: java.nio.ByteBuffer, encoding: Int, inCh: Int, outCh: Int, rnd: java.util.Random, stat: (Int, Int) -> Unit): ByteArray {
        buf.order(ByteOrder.nativeOrder())
        // Fast paths for the common cases, in bulk instead of one sample at a time (this runs for every buffer of a long file).
        if (encoding == AudioFormat.ENCODING_PCM_16BIT && inCh == outCh) {
            // The overwhelmingly common decoder output. Copy bytes in one bulk operation instead of
            // allocating a ShortArray, copying samples into it, then copying them into a second array.
            // Android's PCM decoder output is little-endian; keep an explicit order for the peak scan.
            val src = buf.duplicate().order(ByteOrder.LITTLE_ENDIAN)
            val byteCount = src.remaining() and -2
            val scan = src.slice().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            var pk = 0
            while (scan.hasRemaining()) {
                val v = scan.get().toInt()
                val a = if (v == -32768) 32768 else kotlin.math.abs(v)
                if (a > pk) pk = a
            }
            val arr = ByteArray(byteCount)
            src.get(arr)
            stat(byteCount / (2 * outCh), minOf(pk, 32767))
            return arr
        }
        if (encoding == AudioFormat.ENCODING_PCM_FLOAT && inCh == outCh) {
            val fb = buf.asFloatBuffer()
            val n = fb.remaining()
            val tmp = FloatArray(n); fb.get(tmp)
            val arr = ByteArray(n * 2)
            val dst = java.nio.ByteBuffer.wrap(arr).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            var pk = 0
            for (f in tmp) { val v = toPcm16(f, rnd); val a = if (v < 0) -v else v; if (a > pk) pk = a; dst.put(v.toShort()) }
            stat(n / outCh, minOf(pk, 32767))
            return arr
        }
        val bytesPer = when (encoding) { AudioFormat.ENCODING_PCM_FLOAT, AudioFormat.ENCODING_PCM_32BIT -> 4; AudioFormat.ENCODING_PCM_24BIT_PACKED -> 3; AudioFormat.ENCODING_PCM_8BIT -> 1; else -> 2 }
        val nFrames = buf.remaining() / (bytesPer * inCh)
        val arr = ByteArray(nFrames * outCh * 2)
        var p = 0; var pk = 0
        val base = buf.position()
        for (fr in 0 until nFrames) for (ch in 0 until inCh) {
            if (ch >= outCh) continue
            val at = base + (fr * inCh + ch) * bytesPer
            val s: Int = when (encoding) {
                AudioFormat.ENCODING_PCM_FLOAT -> toPcm16(buf.getFloat(at), rnd)
                AudioFormat.ENCODING_PCM_32BIT -> buf.getInt(at) shr 16
                AudioFormat.ENCODING_PCM_24BIT_PACKED -> ((buf.get(at).toInt() and 0xFF) or ((buf.get(at + 1).toInt() and 0xFF) shl 8) or (buf.get(at + 2).toInt() shl 16)) shr 8
                AudioFormat.ENCODING_PCM_8BIT -> ((buf.get(at).toInt() and 0xFF) - 128) shl 8
                else -> buf.getShort(at).toInt()
            }
            val v = s.coerceIn(-32768, 32767)
            if (kotlin.math.abs(v) > pk) pk = kotlin.math.abs(v)
            arr[p++] = v.toByte(); arr[p++] = (v shr 8).toByte()
        }
        stat(nFrames, pk)
        return arr
    }

    /**
     * WAV is already the native engine's input format. Copy supported WAV files byte-for-byte instead
     * of decoding and re-encoding them through MediaCodec (which can take as long as the beat itself).
     * Returns null when the source is not a supported RIFF/WAVE file, so the normal decoder can handle it.
     */
    private fun copyCompatibleWav(ctx: Context, uri: Uri, dest: File, onProgress: ((Float) -> Unit)?): Float? {
        val mime = runCatching { ctx.contentResolver.getType(uri)?.lowercase() }.getOrNull().orEmpty()
        val name = runCatching {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0)?.lowercase() else null
            }
        }.getOrNull().orEmpty()
        if (mime !in setOf("audio/wav", "audio/x-wav", "audio/wave", "audio/vnd.wave") && !name.endsWith(".wav")) return null

        val total = runCatching { ctx.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L }.getOrDefault(-1L)
        ctx.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(dest).buffered(1 shl 18).use { output ->
                val buffer = ByteArray(1 shl 16)
                var copied = 0L
                var lastReport = 0L
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    output.write(buffer, 0, n)
                    copied += n
                    val now = System.currentTimeMillis()
                    if (total > 0 && now - lastReport >= 200L) {
                        lastReport = now
                        onProgress?.invoke((copied.toFloat() / total).coerceIn(0f, 0.99f))
                    }
                }
            }
        } ?: return null

        val info = runCatching {
            RandomAccessFile(dest, "r").use { f ->
                if (f.length() < 44) return@use null
                val head = ByteArray(12); f.readFully(head)
                if (String(head, 0, 4, Charsets.US_ASCII) != "RIFF" || String(head, 8, 4, Charsets.US_ASCII) != "WAVE") return@use null
                var tag = 0; var channels = 0; var rate = 0; var bits = 0; var dataBytes = -1L
                while (f.filePointer + 8 <= f.length()) {
                    val id = ByteArray(4); f.readFully(id)
                    val size = Integer.toUnsignedLong(java.lang.Integer.reverseBytes(f.readInt()))
                    val chunk = String(id, Charsets.US_ASCII)
                    val start = f.filePointer
                    when (chunk) {
                        "fmt " -> if (size >= 16 && size <= 65536) {
                            tag = java.lang.Short.toUnsignedInt(java.lang.Short.reverseBytes(f.readShort()))
                            channels = java.lang.Short.toUnsignedInt(java.lang.Short.reverseBytes(f.readShort()))
                            rate = java.lang.Integer.reverseBytes(f.readInt())
                            f.skipBytes(6) // byteRate + blockAlign; bitsPerSample follows
                            bits = java.lang.Short.toUnsignedInt(java.lang.Short.reverseBytes(f.readShort()))
                        }
                        "data" -> dataBytes = if (start + size <= f.length()) size else -1L
                    }
                    val next = start + size + (size and 1L)
                    if (next > f.length()) break
                    f.seek(next)
                    if (tag != 0 && dataBytes >= 0) break
                }
                val supported = (tag == 1 && bits in setOf(16, 24, 32)) || (tag == 3 && bits == 32)
                if (!supported || channels !in 1..8 || rate !in 8000..192000 || dataBytes <= 0) null
                else dataBytes.toDouble() / (rate.toDouble() * channels * (bits / 8))
            }
        }.getOrNull()
        if (info == null || !info.isFinite() || info <= 0.0) { dest.delete(); return null }
        onProgress?.invoke(1f)
        return info.toFloat()
    }

    /** Returns the duration in seconds. Blocking: call from a background thread. Throws if the file isn't audio. */
    fun toWav(ctx: Context, uri: Uri, dest: File, onProgress: ((Float) -> Unit)? = null): Float {
        copyCompatibleWav(ctx, uri, dest, onProgress)?.let { return it }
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
            var encoding = AudioFormat.ENCODING_PCM_16BIT   // what the decoder really outputs; updated when its output format is announced
            var peak = 0
            val info = MediaCodec.BufferInfo()
            var inDone = false
            var outDone = false
            var frames = 0L
            var stalls = 0
            val totalUs = if (fmt.containsKey(MediaFormat.KEY_DURATION)) fmt.getLong(MediaFormat.KEY_DURATION) else 0L
            var lastReport = 0L

            FileOutputStream(dest).buffered(1 shl 18).use { out ->
                out.write(ByteArray(44))   // header patched at the end
                while (!outDone) {
                    // Fill every free input buffer before waiting on output, so the decoder is never starved.
                    while (!inDone) {
                        val i = c.dequeueInputBuffer(0)
                        if (i < 0) break
                            val buf = c.getInputBuffer(i) ?: error("Decoder has no input buffer")
                            val n = ex.readSampleData(buf, 0)
                            if (n < 0) { c.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inDone = true }
                            else {
                                val t = ex.sampleTime
                                c.queueInputBuffer(i, 0, n, t, 0); ex.advance()
                                val now = System.currentTimeMillis()
                                if (onProgress != null && totalUs > 0 && now - lastReport > 250) { lastReport = now; onProgress((t.toFloat() / totalUs).coerceIn(0f, 1f)) }   // a few updates a second is plenty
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
                                val bytes = decodeToPcm16(buf, encoding, inCh, outCh, rnd) { n, pk -> frames += n; if (pk > peak) peak = pk }
                                out.write(bytes)
                            }
                            c.releaseOutputBuffer(o, false)
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outDone = true
                        }
                        o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val nf = c.outputFormat
                            rate = nf.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            inCh = nf.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                            encoding = if (nf.containsKey(MediaFormat.KEY_PCM_ENCODING)) nf.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT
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
            require(peak > 2) { "Decoded only silence" }   // better a clear error than a silent beat on the timeline
            return frames.toFloat() / rate
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            ex.release()
        }
    }
}
