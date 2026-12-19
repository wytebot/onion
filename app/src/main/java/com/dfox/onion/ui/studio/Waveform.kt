package com.dfox.onion.ui.studio

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Real waveform peaks read straight from a take's WAV file: one peak per 10 ms of audio (all channels, absolute value),
 * so every zoom level can be drawn from the same array. Computed once off the main thread, then cached.
 */
object WavPeaks {
    const val PER_SEC = 100
    const val MS_PER_PEAK = 1000 / PER_SEC

    /** Total peak memory kept (16 MB), not an entry count: a handful of long takes can't outgrow it, many short ones all fit. */
    private const val BUDGET_BYTES = 16L * 1024 * 1024
    private val cache = LinkedHashMap<String, FloatArray>(16, 0.75f, true)   // access order: eldest = least recently used
    private var cacheBytes = 0L

    private fun remember(key: String, peaks: FloatArray) = synchronized(cache) {
        cache.put(key, peaks)?.let { cacheBytes -= it.size * 4L }
        cacheBytes += peaks.size * 4L
        val it = cache.entries.iterator()
        while (cacheBytes > BUDGET_BYTES && cache.size > 1 && it.hasNext()) {   // always keeps the newest entry, even if it alone is over budget
            val e = it.next()
            if (e.value === peaks) continue
            cacheBytes -= e.value.size * 4L
            it.remove()
        }
    }

    /** Already-computed peaks, without touching the disk beyond a stat; null if they have to be loaded. */
    fun peek(path: String?): FloatArray? {
        if (path == null) return null
        val f = File(path)
        if (!f.isFile) return null
        synchronized(cache) { return cache["$path|${f.length()}|${f.lastModified()}"] }
    }

    fun load(path: String): FloatArray? {
        val f = File(path)
        if (!f.isFile) return null
        val key = "$path|${f.length()}|${f.lastModified()}"
        synchronized(cache) { cache[key]?.let { return it } }
        val peaks = try { read(f) } catch (_: Exception) { null } ?: return null
        remember(key, peaks)
        return peaks
    }

    internal fun read(f: File): FloatArray? {
        RandomAccessFile(f, "r").use { raf ->
            val head = ByteArray(12)
            raf.readFully(head)
            if (String(head, 0, 4) != "RIFF" || String(head, 8, 4) != "WAVE") return null
            var channels = 1
            var rate = 48000
            var bits = 16
            var tag = 1
            var dataPos = -1L
            var dataLen = 0L
            val ch = ByteArray(8)
            while (raf.filePointer + 8 <= raf.length()) {
                raf.readFully(ch)
                val id = String(ch, 0, 4)
                val size = ByteBuffer.wrap(ch, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL
                if (id == "fmt ") {
                    val n = min(size, 40L).toInt()
                    val b = ByteArray(n)
                    raf.readFully(b)
                    val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
                    tag = bb.short.toInt() and 0xFFFF
                    channels = bb.short.toInt().coerceAtLeast(1)
                    rate = bb.int
                    bb.int
                    bb.short
                    bits = bb.short.toInt()
                    // WAVE_FORMAT_EXTENSIBLE: the real format tag is the first two bytes of the sub-format GUID.
                    if (tag == 0xFFFE && n >= 26) tag = (b[24].toInt() and 0xFF) or ((b[25].toInt() and 0xFF) shl 8)
                    raf.seek(raf.filePointer + (size - n) + (size and 1L))
                } else if (id == "data") {
                    dataPos = raf.filePointer
                    dataLen = size
                    break
                } else {
                    raf.seek(raf.filePointer + size + (size and 1L))
                }
            }
            val bytesPer = bits / 8
            if (dataPos < 0 || bytesPer !in 1..4 || rate <= 0) return null
            val avail = raf.length() - dataPos
            // Takes still being finalised can carry a 0 or 0xFFFFFFFF data size: trust the file length then.
            var remaining = if (dataLen <= 0L || dataLen > avail) avail else dataLen
            val frameBytes = bytesPer * channels
            val framesPerPeak = (rate / PER_SEC).coerceAtLeast(1)
            val totalFrames = remaining / frameBytes
            val count = ((totalFrames + framesPerPeak - 1) / framesPerPeak).toInt().coerceIn(1, 600_000)
            val out = FloatArray(count)
            val isFloat = tag == 3
            raf.seek(dataPos)
            val buf = ByteArray(frameBytes * 4096)
            var frame = 0L
            while (remaining >= frameBytes) {
                val want = min(buf.size.toLong(), remaining - remaining % frameBytes).toInt()
                raf.readFully(buf, 0, want)
                remaining -= want
                val bb = ByteBuffer.wrap(buf, 0, want).order(ByteOrder.LITTLE_ENDIAN)
                var n = want / frameBytes
                while (n-- > 0) {
                    var m = 0f
                    for (c in 0 until channels) {
                        val v = when (bytesPer) {
                            1 -> ((bb.get().toInt() and 0xFF) - 128) / 128f
                            2 -> bb.short / 32768f
                            3 -> {
                                val b0 = bb.get().toInt() and 0xFF
                                val b1 = bb.get().toInt() and 0xFF
                                val b2 = bb.get().toInt()
                                ((b2 shl 16) or (b1 shl 8) or b0) / 8388608f
                            }
                            else -> if (isFloat) bb.float else bb.int / 2147483648f
                        }
                        m = max(m, abs(v))
                    }
                    val i = (frame / framesPerPeak).toInt()
                    if (i < count && m > out[i]) out[i] = m
                    frame++
                }
            }
            return out
        }
    }
}

/** Peaks for a take, loaded in the background. Null while loading or when the file can't be read. */
@Composable
fun rememberPeaks(file: String?): FloatArray? {
    var peaks by remember(file) { mutableStateOf<FloatArray?>(WavPeaks.peek(file)) }
    LaunchedEffect(file) {
        if (file != null && peaks == null) peaks = withContext(Dispatchers.IO) { WavPeaks.load(file) }
    }
    return peaks
}

/**
 * Bar heights (0..1, already boosted like the old drawing) for one clip at one zoom: computed once per
 * (peaks, window, width, bar step), then every frame only draws the on-screen slice. Scrolling and the playhead no
 * longer re-scan the peak array.
 */
private class BarCache {
    var peaks: FloatArray? = null
    var fromMs = 0; var toMs = 0; var w = 0f; var step = 0f
    var bars: FloatArray = FloatArray(0)
    val path = Path()

    fun heightAt(p: FloatArray, bar: Int, w: Float, step: Float, fromMs: Int, span: Float): Float {
        val x = bar * step
        val t0 = fromMs + x / w * span
        val t1 = fromMs + (x + step) / w * span
        val i0 = (t0 / WavPeaks.MS_PER_PEAK).toInt().coerceIn(0, p.size - 1)
        val i1 = (t1 / WavPeaks.MS_PER_PEAK).toInt().coerceIn(i0, p.size - 1)
        var m = 0f
        for (i in i0..i1) if (p[i] > m) m = p[i]
        return min(1f, m * 2.6f)
    }

    /** True when [bars] is valid for these inputs; very wide clips skip the cache (computed per visible bar instead). */
    fun ensure(p: FloatArray, fromMs: Int, toMs: Int, w: Float, step: Float): Boolean {
        val count = (w / step).toInt() + 1
        if (count > MAX_BARS) { bars = FloatArray(0); peaks = null; return false }
        if (peaks === p && this.fromMs == fromMs && this.toMs == toMs && this.w == w && this.step == step) return true
        val span = (toMs - fromMs).coerceAtLeast(1).toFloat()
        val out = if (bars.size == count) bars else FloatArray(count)
        for (b in 0 until count) out[b] = heightAt(p, b, w, step, fromMs, span)
        bars = out; peaks = p; this.fromMs = fromMs; this.toMs = toMs; this.w = w; this.step = step
        return true
    }

    companion object { const val MAX_BARS = 120_000 }
}

/**
 * Draws the part of a take between [fromMs] and [toMs] across the whole width of the canvas. Only the columns that are
 * on screen are drawn: [scrollPx] is the timeline's scroll, [clipLeftPx] where this clip starts on the timeline and
 * [viewportPx] how wide the lane viewport is. All visible bars go out as one batched path.
 */
@Composable
fun ClipWave(
    peaks: FloatArray?,
    fromMs: Int,
    toMs: Int,
    color: Color,
    modifier: Modifier = Modifier,
    scrollPx: () -> Float = { 0f },
    clipLeftPx: Float = 0f,
    viewportPx: Float = Float.MAX_VALUE,
) {
    val cache = remember { BarCache() }
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@Canvas
        val step = max(2.dp.toPx(), 2f)
        val bar = step * 0.68f
        val mid = h / 2f
        if (peaks == null || peaks.isEmpty()) {
            drawRect(color.copy(alpha = 0.55f), Offset(0f, mid - 0.75f), Size(w, 1.5f))
            return@Canvas
        }
        val cached = cache.ensure(peaks, fromMs, toMs, w, step)
        val span = (toMs - fromMs).coerceAtLeast(1).toFloat()
        val local0 = scrollPx() - clipLeftPx
        var b = max(0f, local0 - step).let { (it / step).toInt() }
        val end = min(w, local0 + viewportPx + step)
        val path = cache.path
        path.rewind()
        while (b * step < end) {
            val m = if (cached) cache.bars[b.coerceAtMost(cache.bars.size - 1)] else cache.heightAt(peaks, b, w, step, fromMs, span)
            val bh = (m * (h - 6f)).coerceAtLeast(1.5f)
            val x = b * step
            path.addRect(androidx.compose.ui.geometry.Rect(x, mid - bh / 2f, x + bar, mid + bh / 2f))
            b++
        }
        drawPath(path, color)
    }
}

/**
 * The input level while recording, about 30 samples a second, in a fixed-size primitive buffer. When it fills, neighbouring
 * samples are merged (max) and the interval doubles, so an hour-long take costs the same memory and redraw work as a short one,
 * and nothing is boxed per sample. Reading [version] inside a draw block subscribes that block to new samples.
 */
class LivePeaks(private val capacity: Int = 4096) {
    private var data = FloatArray(capacity)
    private var stride = 1
    private var acc = 0f
    private var accN = 0
    var size = 0; private set
    var secPerPeak = BASE_SEC; private set
    private var versionState by mutableIntStateOf(0)
    val version: Int get() = versionState

    operator fun get(i: Int) = data[i]

    fun clear() { size = 0; stride = 1; acc = 0f; accN = 0; secPerPeak = BASE_SEC; versionState++ }

    fun add(v: Float) {
        if (v > acc) acc = v
        if (++accN < stride) return
        if (size == capacity) {
            for (i in 0 until capacity / 2) data[i] = max(data[2 * i], data[2 * i + 1])
            size = capacity / 2; stride *= 2; secPerPeak *= 2f
            if (accN < stride) return                       // the sample in flight now belongs to a longer bucket
        }
        data[size++] = acc; acc = 0f; accN = 0
        versionState++
    }

    companion object { const val BASE_SEC = 0.033f }
}
