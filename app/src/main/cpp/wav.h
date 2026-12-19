#pragma once
#include <cstdint>
#include <cstdio>
#include <memory>
#include <string>
#include <vector>

namespace onion {

struct Pcm {
    std::vector<int16_t> samples;  // interleaved, `channels` per frame
    int channels = 2;              // 1 or 2
    int64_t frames = 0;
};

// Reads PCM16/24/32 or float32 WAV (extra channels beyond 2 are dropped) and resamples to targetRate.
// Tolerates a header left unfinalised by a crash (data size 0 / too large): reads to end of file.
bool readWav(const std::string& path, int targetRate, Pcm& out);

// Read-only memory map of a whole file. The OS pages it in from disk and can drop pages under memory pressure,
// so a mapped track costs almost no heap. Don't rewrite or truncate a file while it is mapped.
class MappedFile {
public:
    static std::shared_ptr<MappedFile> open(const std::string& path);
    ~MappedFile();
    const uint8_t* data() const { return base_; }
    size_t size() const { return size_; }
    void willNeed(size_t off, size_t len) const;   // async readahead hint; never blocks
private:
    MappedFile() = default;
    uint8_t* base_ = nullptr;
    size_t size_ = 0;
};

struct WavInfo { int tag = 0, channels = 0, rate = 0, bits = 0; int64_t dataOffset = 0, dataBytes = 0; };
// Parses the header only (same tolerance for unfinalised headers as readWav).
bool probeWav(const std::string& path, WavInfo& out);
bool writePcm16Wav(const std::string& path, int rate, int channels, const int16_t* samples, int64_t frames);

// A track's audio as a mapped 16-bit interleaved WAV at targetRate. Files that are already PCM16 at that rate are mapped
// as they are; anything else is converted once to "<path>.r<rate>.v2.cache.wav" (reused while newer than the source).
struct MappedPcm {
    std::shared_ptr<MappedFile> file;
    const int16_t* data = nullptr;
    int channels = 2;
    int64_t frames = 0;
};
bool mapWavPcm16(const std::string& path, int targetRate, MappedPcm& out);

// Mono/stereo 16-bit WAV writer fed with floats.
class WavWriter {
public:
    ~WavWriter();
    bool open(const std::string& path, int rate, int channels);
    bool writeFloat(const float* samples, size_t count);
    bool writeInt16(const int16_t* samples, size_t count);   // already quantised, e.g. from the converter
    int64_t close();  // finalises the header; returns frames written
private:
    FILE* f_ = nullptr;
    int rate_ = 0, channels_ = 1;
    int64_t frames_ = 0;
    std::vector<int16_t> tmp_;
};

}  // namespace onion
