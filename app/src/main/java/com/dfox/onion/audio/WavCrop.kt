package com.dfox.onion.audio

import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Trims a rendered WAV in place to [startMs, endMs) on the project timeline. Used for the project crop, so the
 * cropped audio never reaches an export. Supports 16-bit PCM and 32-bit float. Writes a fresh 44-byte header.
 */
object WavCrop {
    /** Returns the new length in seconds, or null if the file can't be read or nothing is left. */
    fun trim(file: File, startMs: Int, endMs: Int?): Float? = runCatching {
        RandomAccessFile(file, "r").use { raf ->
            val len = raf.length()
            val head = ByteArray(12)
            raf.readFully(head)
            if (String(head, 0, 4) != "RIFF" || String(head, 8, 4) != "WAVE") return null
            var fmtTag = 0; var ch = 0; var rate = 0; var bits = 0
            var dataOff = -1L; var dataLen = 0L
            while (raf.filePointer + 8 <= len) {
                val h = ByteArray(8)
                raf.readFully(h)
                val id = String(h, 0, 4)
                val sz = ByteBuffer.wrap(h, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL
                val body = raf.filePointer
                if (id == "fmt ") {
                    val b = ByteArray(minOf(sz, 40L).toInt())
                    raf.readFully(b)
                    val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
                    fmtTag = bb.getShort(0).toInt(); ch = bb.getShort(2).toInt(); rate = bb.getInt(4); bits = bb.getShort(14).toInt()
                } else if (id == "data") {
                    dataOff = body
                    dataLen = if (sz == 0L || sz > len - body) len - body else sz
                    break
                }
                raf.seek(body + sz + (sz and 1))
            }
            if (dataOff < 0 || ch <= 0 || rate <= 0 || (bits != 16 && bits != 32)) return null
            val frameBytes = ch * (bits / 8)
            val frames = dataLen / frameBytes
            val s = (startMs.toLong() * rate / 1000).coerceIn(0L, frames)
            val e = (endMs?.let { it.toLong() * rate / 1000 } ?: frames).coerceIn(s, frames)
            if (e <= s) return null
            val outBytes = (e - s) * frameBytes
            val format = if (bits == 32 && fmtTag == 3) 3 else 1
            val tmp = File(file.parentFile, file.name + ".crop.tmp")
            FileOutputStream(tmp).buffered().use { out ->
                val hdr = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
                hdr.put("RIFF".toByteArray()).putInt((36 + outBytes).toInt()).put("WAVE".toByteArray())
                hdr.put("fmt ".toByteArray()).putInt(16).putShort(format.toShort()).putShort(ch.toShort())
                    .putInt(rate).putInt(rate * frameBytes).putShort(frameBytes.toShort()).putShort(bits.toShort())
                hdr.put("data".toByteArray()).putInt(outBytes.toInt())
                out.write(hdr.array())
                raf.seek(dataOff + s * frameBytes)
                var left = outBytes
                val buf = ByteArray(64 * 1024)
                while (left > 0) {
                    val n = raf.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                    if (n <= 0) break
                    out.write(buf, 0, n)
                    left -= n
                }
            }
            file.delete()
            if (!tmp.renameTo(file)) { tmp.delete(); return null }
            (e - s).toFloat() / rate
        }
    }.getOrNull()
}
