#include "wav.h"
#include <algorithm>
#include <cmath>
#include <cstring>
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
}  // namespace

bool readWav(const std::string& path, int targetRate, Pcm& out) {
    FILE* f = fopen(path.c_str(), "rb");
    if (!f) return false;
    fseek(f, 0, SEEK_END);
    long fileSize = ftell(f);
    fseek(f, 0, SEEK_SET);
    uint8_t hdr[12];
    if (fread(hdr, 1, 12, f) != 12 || memcmp(hdr, "RIFF", 4) != 0 || memcmp(hdr + 8, "WAVE", 4) != 0) { fclose(f); return false; }

    int tag = 0, ch = 0, rate = 0, bits = 0;
    bool haveFmt = false, haveData = false;
    std::vector<uint8_t> data;
    uint8_t ck[8];
    while (fread(ck, 1, 8, f) == 8) {
        uint32_t sz = rd32(ck + 4);
        if (memcmp(ck, "fmt ", 4) == 0) {
            if (sz < 16 || sz > 4096) break;
            std::vector<uint8_t> b(sz);
            if (fread(b.data(), 1, sz, f) != sz) break;
            tag = rd16(b.data()); ch = rd16(b.data() + 2); rate = (int)rd32(b.data() + 4); bits = rd16(b.data() + 14);
            if (tag == 0xFFFE && sz >= 26) tag = rd16(b.data() + 24);  // WAVE_FORMAT_EXTENSIBLE sub-format
            haveFmt = true;
            if (sz & 1) fseek(f, 1, SEEK_CUR);
        } else if (memcmp(ck, "data", 4) == 0) {
            long remaining = fileSize - ftell(f);
            size_t n = (sz == 0 || (long)sz > remaining) ? (size_t)std::max(0L, remaining) : sz;
            data.resize(n);
            if (n && fread(data.data(), 1, n, f) != n) { fclose(f); return false; }
            haveData = true;
            break;
        } else {
            fseek(f, (long)sz + (sz & 1), SEEK_CUR);
        }
    }
    fclose(f);
    if (!haveFmt || !haveData || ch < 1 || rate <= 0 || targetRate <= 0) return false;
    const bool isFloat = (tag == 3 && bits == 32);
    const bool isPcm = (tag == 1 && (bits == 16 || bits == 24 || bits == 32));
    if (!isFloat && !isPcm) return false;

    const int bps = bits / 8;
    const int64_t srcFrames = (int64_t)(data.size() / ((size_t)bps * ch));
    const int outCh = ch >= 2 ? 2 : 1;
    if (srcFrames == 0) { out.samples.clear(); out.channels = outCh; out.frames = 0; return true; }

    auto sampleAt = [&](int64_t frame, int c) -> float {
        const uint8_t* p = data.data() + ((size_t)frame * ch + c) * bps;
        if (isFloat) { float v; memcpy(&v, p, 4); return v; }
        if (bits == 16) return (int16_t)rd16(p) / 32768.f;
        if (bits == 24) { int32_t v = (int32_t)((uint32_t)p[0] << 8 | (uint32_t)p[1] << 16 | (uint32_t)p[2] << 24) >> 8; return v / 8388608.f; }
        return (int32_t)rd32(p) / 2147483648.f;
    };

    const int64_t dstFrames = (rate == targetRate) ? srcFrames : (int64_t)((double)srcFrames * targetRate / rate);
    out.channels = outCh;
    out.frames = dstFrames;
    out.samples.assign((size_t)dstFrames * outCh, 0);
    const double step = (double)rate / targetRate;
    for (int64_t i = 0; i < dstFrames; i++) {
        double pos = i * step;
        int64_t i0 = (int64_t)pos;
        if (i0 >= srcFrames) i0 = srcFrames - 1;
        int64_t i1 = std::min(i0 + 1, srcFrames - 1);
        float fr = (float)(pos - (double)i0);
        for (int c = 0; c < outCh; c++) {
            float a = sampleAt(i0, c), b = sampleAt(i1, c);
            out.samples[(size_t)i * outCh + c] = toI16(a + (b - a) * fr);
        }
    }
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
        use = path + ".r" + std::to_string(targetRate) + ".cache.wav";
        struct stat a, b;
        const bool fresh = stat(use.c_str(), &b) == 0 && stat(path.c_str(), &a) == 0 && b.st_mtime >= a.st_mtime;
        if (!fresh) {
            Pcm pcm;                                   // transient: freed as soon as the cache file is written
            if (!readWav(path, targetRate, pcm)) return false;
            const std::string tmp = use + ".tmp";
            if (!writePcm16Wav(tmp, targetRate, pcm.channels, pcm.samples.data(), pcm.frames)) { remove(tmp.c_str()); return false; }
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
