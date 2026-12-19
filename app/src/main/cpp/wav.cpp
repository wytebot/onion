#include "wav.h"
#include "filter.h"
#include <algorithm>
#include <cmath>
#include <cstring>
#include <functional>
#include <memory>
#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

namespace onion {
namespace {
inline uint16_t rd16(const uint8_t* p) { return (uint16_t)(p[0] | (p[1] << 8)); }
inline uint32_t rd32(const uint8_t* p) { return (uint32_t)p[0] | ((uint32_t)p[1] << 8) | ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24); }
inline void wr16(uint8_t* p, uint16_t v) { p[0] = v & 255; p[1] = v >> 8; }
inline void wr32(uint8_t* p, uint32_t v) { p[0] = v & 255; p[1] = (v >> 8) & 255; p[2] = (v >> 16) & 255; p[3] = (v >> 24) & 255; }
inline int16_t toI16(float v) {
    v = std::max(-1.f, std::min(1.f, v));
    return (int16_t)std::lrintf(v * 32767.f);
}
// Resampler settings. The filter cutoff sits at 0.94 of the lower Nyquist, so the stopband starts close to the new
// Nyquist. Half-width 24 gives 48 taps, and the Blackman window puts the stopband near -74 dB.
constexpr int kHalf = 24;
constexpr int kPhases = 512;
constexpr int kChunkFrames = 4096;

// TPDF dither: two uniform values in [-0.5, 0.5) LSB summed before rounding, so the quantisation error does not track
// the signal. The seed is fixed, so one source always converts to the same bytes, which the cache depends on.
struct Dither {
    uint32_t state = 0x9E3779B9u;
    float uniform() {
        state = state * 1664525u + 1013904223u;
        return (float)(state >> 8) * (1.f / 16777216.f) - 0.5f;
    }
    int16_t toI16(float v) {
        const float s = v * 32767.f + uniform() + uniform();
        return (int16_t)std::lrintf(std::max(-32768.f, std::min(32767.f, s)));
    }
};

// Receives interleaved PCM16 blocks; `values` counts int16 values, not frames.
using PcmSink = std::function<bool(const int16_t* samples, size_t values)>;

}  // namespace

// Streams a WAV through the converter. Source frames are read in chunks, so memory is bounded by the filter window,
// not by the file length. Sets outChannels and outFrames before the first sink call. Returns false if the file can't
// be read or the sink refuses a block.
bool convertWav(const std::string& path, int targetRate, int& outChannels, int64_t& outFrames, const PcmSink& sink) {
    WavInfo wi;
    if (targetRate <= 0 || !probeWav(path, wi)) return false;
    const bool isFloat = wi.tag == 3 && wi.bits == 32;
    const bool isPcm = wi.tag == 1 && (wi.bits == 16 || wi.bits == 24 || wi.bits == 32);
    if (!isFloat && !isPcm) return false;

    const int ch = wi.channels, bps = wi.bits / 8, outCh = ch >= 2 ? 2 : 1;
    const int64_t srcFrames = wi.dataBytes / ((int64_t)bps * ch);
    const bool passthrough = wi.rate == targetRate;                 // same rate: no filtering at all
    const bool exact16 = passthrough && isPcm && wi.bits == 16;     // PCM16 at the target rate: copy the samples
    const int64_t dstFrames = passthrough ? srcFrames : (int64_t)((double)srcFrames * targetRate / wi.rate);
    outChannels = outCh;
    outFrames = dstFrames;
    if (srcFrames == 0) return true;

    std::unique_ptr<FILE, int (*)(FILE*)> f(fopen(path.c_str(), "rb"), &fclose);
    if (!f || fseek(f.get(), (long)wi.dataOffset, SEEK_SET) != 0) return false;

    auto sampleAt = [&](const uint8_t* p) -> float {
        if (isFloat) { float v; memcpy(&v, p, 4); return v; }
        if (wi.bits == 16) return (int16_t)rd16(p) / 32768.f;
        if (wi.bits == 24) { int32_t v = (int32_t)((uint32_t)p[0] << 8 | (uint32_t)p[1] << 16 | (uint32_t)p[2] << 24) >> 8; return v / 8388608.f; }
        return (int32_t)rd32(p) / 2147483648.f;
    };

    // Source frames, kept as floats only over the filter window: buf holds frames [bufStart, bufEnd()).
    std::vector<uint8_t> raw((size_t)kChunkFrames * ch * bps);
    std::vector<float> buf;
    int64_t bufStart = 0, loaded = 0;
    auto bufEnd = [&]() { return bufStart + (int64_t)(buf.size() / outCh); };
    auto readChunk = [&]() -> bool {
        const int64_t n = std::min<int64_t>(kChunkFrames, srcFrames - loaded);
        if (n <= 0) return false;
        const size_t bytes = (size_t)n * ch * bps;
        if (fread(raw.data(), 1, bytes, f.get()) != bytes) return false;
        for (int64_t i = 0; i < n; ++i)
            for (int c = 0; c < outCh; ++c) buf.push_back(sampleAt(raw.data() + ((size_t)i * ch + c) * bps));
        loaded += n;
        return true;
    };
    bool ioOk = true;
    auto ensureUntil = [&](int64_t k) { while (ioOk && bufEnd() <= k) if (!readChunk()) ioOk = false; };
    auto trimBefore = [&](int64_t keep) {
        const int64_t drop = keep - bufStart;
        if (drop >= kChunkFrames) {
            buf.erase(buf.begin(), buf.begin() + (std::ptrdiff_t)(drop * outCh));
            bufStart = keep;
        }
    };

    const int taps = 2 * kHalf;
    const std::vector<float> table = passthrough ? std::vector<float>()
        : dsp::sincTable(0.47 * std::min(1.0, (double)targetRate / wi.rate), kHalf, kPhases);
    const double step = (double)wi.rate / targetRate;
    std::vector<float> win((size_t)taps * outCh);
    Dither dither;
    std::vector<int16_t> block;
    const size_t blockValues = (size_t)kChunkFrames * outCh;
    bool sinkOk = true;
    auto flush = [&]() { if (!block.empty()) { sinkOk = sink(block.data(), block.size()) && sinkOk; block.clear(); } };
    auto emit = [&](float v) { block.push_back(exact16 ? (int16_t)std::lrintf(v * 32768.f) : dither.toI16(v)); };

    for (int64_t i = 0; i < dstFrames && ioOk && sinkOk; ++i) {
        if (passthrough) {
            ensureUntil(i);
            trimBefore(i);
            for (int c = 0; c < outCh; ++c) emit(buf[(size_t)(i - bufStart) * outCh + c]);
        } else {
            const double pos = (double)i * step;
            int64_t c0 = (int64_t)std::floor(pos);
            int p = (int)std::lround((pos - (double)c0) * kPhases);
            if (p == kPhases) { p = 0; ++c0; }
            const int64_t lo = c0 - kHalf + 1, hi = c0 + kHalf;   // the taps reach frames lo .. hi
            ensureUntil(std::min<int64_t>(hi, srcFrames - 1));
            trimBefore(std::max<int64_t>(0, lo));
            for (int j = 0; j < taps; ++j) {
                const int64_t k = std::max<int64_t>(0, std::min<int64_t>(srcFrames - 1, lo + j));   // edges repeat
                for (int c = 0; c < outCh; ++c) win[(size_t)j * outCh + c] = buf[(size_t)(k - bufStart) * outCh + c];
            }
            const float* t = &table[(size_t)p * taps];
            for (int c = 0; c < outCh; ++c) {
                float acc = 0.f;
                for (int j = 0; j < taps; ++j) acc += t[j] * win[(size_t)j * outCh + c];
                emit(acc);
            }
        }
        if (block.size() >= blockValues) flush();
    }
    flush();
    return ioOk && sinkOk;
}

bool readWav(const std::string& path, int targetRate, Pcm& out) {
    int ch = 0;
    int64_t frames = 0;
    std::vector<int16_t> samples;
    const bool ok = convertWav(path, targetRate, ch, frames, [&](const int16_t* s, size_t n) {
        samples.insert(samples.end(), s, s + n);
        return true;
    });
    if (!ok) return false;
    out.samples = std::move(samples);
    out.channels = ch;
    out.frames = frames;
    return true;
}

std::shared_ptr<MappedFile> MappedFile::open(const std::string& path) {
    int fd = ::open(path.c_str(), O_RDONLY | O_CLOEXEC);
    if (fd < 0) return nullptr;
    struct stat st;
    if (fstat(fd, &st) != 0 || st.st_size <= 0) { ::close(fd); return nullptr; }
    void* m = mmap(nullptr, (size_t)st.st_size, PROT_READ, MAP_PRIVATE, fd, 0);
    ::close(fd);
    if (m == MAP_FAILED) return nullptr;
    std::shared_ptr<MappedFile> f(new MappedFile());
    f->base_ = static_cast<uint8_t*>(m);
    f->size_ = (size_t)st.st_size;
    return f;
}

MappedFile::~MappedFile() { if (base_) munmap(base_, size_); }

void MappedFile::willNeed(size_t off, size_t len) const {
    if (!base_ || off >= size_) return;
    const size_t pg = (size_t)sysconf(_SC_PAGESIZE);
    const size_t a = off - (off % pg);
    len = std::min(len + (off - a), size_ - a);
    madvise(base_ + a, len, MADV_WILLNEED);
}

bool probeWav(const std::string& path, WavInfo& o) {
    FILE* f = fopen(path.c_str(), "rb");
    if (!f) return false;
    fseek(f, 0, SEEK_END);
    long fileSize = ftell(f);
    fseek(f, 0, SEEK_SET);
    uint8_t hdr[12];
    if (fread(hdr, 1, 12, f) != 12 || memcmp(hdr, "RIFF", 4) != 0 || memcmp(hdr + 8, "WAVE", 4) != 0) { fclose(f); return false; }
    bool haveFmt = false, haveData = false;
    uint8_t ck[8];
    while (fread(ck, 1, 8, f) == 8) {
        uint32_t sz = rd32(ck + 4);
        if (memcmp(ck, "fmt ", 4) == 0) {
            if (sz < 16 || sz > 4096) break;
            std::vector<uint8_t> b(sz);
            if (fread(b.data(), 1, sz, f) != sz) break;
            o.tag = rd16(b.data()); o.channels = rd16(b.data() + 2); o.rate = (int)rd32(b.data() + 4); o.bits = rd16(b.data() + 14);
            if (o.tag == 0xFFFE && sz >= 26) o.tag = rd16(b.data() + 24);
            haveFmt = true;
            if (sz & 1) fseek(f, 1, SEEK_CUR);
        } else if (memcmp(ck, "data", 4) == 0) {
            long pos = ftell(f), remaining = fileSize - pos;
            o.dataOffset = pos;
            o.dataBytes = (sz == 0 || (long)sz > remaining) ? std::max(0L, remaining) : (long)sz;
            haveData = true;
            break;
        } else {
            fseek(f, (long)sz + (sz & 1), SEEK_CUR);
        }
    }
    fclose(f);
    return haveFmt && haveData && o.channels >= 1 && o.rate > 0;
}

bool writePcm16Wav(const std::string& path, int rate, int channels, const int16_t* samples, int64_t frames) {
    FILE* f = fopen(path.c_str(), "wb");
    if (!f) return false;
    const uint32_t bytes = (uint32_t)(frames * channels * 2);
    uint8_t h[44] = {0};
    memcpy(h, "RIFF", 4); wr32(h + 4, 36 + bytes); memcpy(h + 8, "WAVEfmt ", 8);
    wr32(h + 16, 16); wr16(h + 20, 1); wr16(h + 22, (uint16_t)channels);
    wr32(h + 24, (uint32_t)rate); wr32(h + 28, (uint32_t)(rate * channels * 2));
    wr16(h + 32, (uint16_t)(channels * 2)); wr16(h + 34, 16);
    memcpy(h + 36, "data", 4); wr32(h + 40, bytes);
    bool ok = fwrite(h, 1, 44, f) == 44;
    if (ok && bytes) ok = fwrite(samples, 1, bytes, f) == bytes;
    return (fclose(f) == 0) && ok;
}

bool mapWavPcm16(const std::string& path, int targetRate, MappedPcm& out) {
    WavInfo wi;
    if (!probeWav(path, wi)) return false;
    std::string use = path;
    const bool direct = wi.tag == 1 && wi.bits == 16 && wi.rate == targetRate && (wi.channels == 1 || wi.channels == 2) && (wi.dataOffset % 2 == 0);
    if (!direct) {
        // "v2": the converter changed (windowed sinc, dither). The new name keeps old caches from being reused.
        use = path + ".r" + std::to_string(targetRate) + ".v2.cache.wav";
        struct stat a, b;
        const bool fresh = stat(use.c_str(), &b) == 0 && stat(path.c_str(), &a) == 0 && b.st_mtime >= a.st_mtime;
        if (!fresh) {
            // Streams straight into the cache file, so a long import never holds the whole converted audio in RAM.
            const std::string tmp = use + ".tmp";
            WavWriter w;
            const int outCh = wi.channels >= 2 ? 2 : 1;
            int chOut = 0;
            int64_t frames = 0;
            const bool ok = w.open(tmp, targetRate, outCh) &&
                convertWav(path, targetRate, chOut, frames, [&](const int16_t* s, size_t n) { return w.writeInt16(s, n); });
            const int64_t written = w.close();
            if (!ok || written != frames) { remove(tmp.c_str()); return false; }
            if (rename(tmp.c_str(), use.c_str()) != 0) { remove(tmp.c_str()); return false; }
        }
        if (!probeWav(use, wi)) return false;
    }
    out.channels = wi.channels;
    out.frames = wi.dataBytes / (2 * wi.channels);
    out.file.reset(); out.data = nullptr;
    if (out.frames == 0) return true;
    auto m = MappedFile::open(use);
    if (!m || (size_t)(wi.dataOffset + out.frames * 2 * wi.channels) > m->size()) return false;
    out.data = reinterpret_cast<const int16_t*>(m->data() + wi.dataOffset);
    out.file = std::move(m);
    return true;
}

WavWriter::~WavWriter() { close(); }

bool WavWriter::open(const std::string& path, int rate, int channels) {
    close();
    f_ = fopen(path.c_str(), "wb");
    if (!f_) return false;
    rate_ = rate; channels_ = channels; frames_ = 0;
    uint8_t h[44] = {0};
    memcpy(h, "RIFF", 4); memcpy(h + 8, "WAVEfmt ", 8);
    wr32(h + 16, 16); wr16(h + 20, 1); wr16(h + 22, (uint16_t)channels);
    wr32(h + 24, (uint32_t)rate); wr32(h + 28, (uint32_t)(rate * channels * 2));
    wr16(h + 32, (uint16_t)(channels * 2)); wr16(h + 34, 16);
    memcpy(h + 36, "data", 4);
    return fwrite(h, 1, 44, f_) == 44;
}

bool WavWriter::writeInt16(const int16_t* s, size_t n) {
    if (!f_) return false;
    bool ok = fwrite(s, 2, n, f_) == n;
    frames_ += (int64_t)(n / channels_);
    return ok;
}

bool WavWriter::writeFloat(const float* s, size_t n) {
    if (!f_) return false;
    tmp_.resize(n);
    for (size_t i = 0; i < n; i++) tmp_[i] = toI16(s[i]);
    bool ok = fwrite(tmp_.data(), 2, n, f_) == n;
    frames_ += (int64_t)(n / channels_);
    return ok;
}

int64_t WavWriter::close() {
    if (!f_) return frames_;
    uint32_t dataBytes = (uint32_t)(frames_ * channels_ * 2);
    uint8_t b[4];
    fseek(f_, 4, SEEK_SET);  wr32(b, 36 + dataBytes); fwrite(b, 1, 4, f_);
    fseek(f_, 40, SEEK_SET); wr32(b, dataBytes);      fwrite(b, 1, 4, f_);
    fclose(f_);
    f_ = nullptr;
    return frames_;
}

}  // namespace onion
