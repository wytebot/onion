#pragma once
#include <array>
#include <atomic>
#include <cmath>
#include <cstdint>
#ifdef __ANDROID__
#include <oboe/Oboe.h>
#include <memory>
#endif

namespace vocal {

constexpr int kRate = 48000;

struct Biquad {   // RBJ cookbook, transposed direct form II
    float b0 = 1, b1 = 0, b2 = 0, a1 = 0, a2 = 0, z1 = 0, z2 = 0;
    void highPass(float f, float q);
    void peak(float f, float q, float db);
    void highShelf(float f, float q, float db);
    float tick(float x) {
        const float y = b0 * x + z1;
        z1 = b1 * x - a1 * y + z2;
        z2 = b2 * x - a2 * y;
        return y;
    }
};

class Expander {   // 2:1 below -45 dBFS, 5 ms lookahead
public:
    void reset();
    float process(float x);
private:
    std::array<float, 240> delay_{};
    int pos_ = 0;
    float env_ = 0, gainDb_ = 0;
};

class Compressor {   // 12 ms sliding RMS, soft knee
public:
    void reset();
    float process(float x, float ratio, float knee);
private:
    std::array<float, 576> win_{};
    double sum_ = 0;
    int pos_ = 0;
    float grDb_ = 0;
};

class Reverb {   // Schroeder: pre-delay, 4 damped combs + 2 allpasses per side
public:
    void reset();
    void process(float x, float& l, float& r);
private:
    struct Line { std::array<float, 2400> buf{}; int len = 1, pos = 0; float g = 0, lp = 0; };
    std::array<float, 720> pre_{};   // 15 ms
    int prePos_ = 0;
    Line comb_[2][4], ap_[2][2];
};

class VocalChain {
public:
    void reset();
    void process(const float* in, int inFrames, float* outStereo, int outFrames);
    std::atomic<float> smoothnessMacro{0.8f};   // 0.8 = ratio 3.5, knee 8 dB, wet 12%
private:
    Biquad hp_, box_, air_;
    Expander gate_;
    Compressor comp_;
    Reverb verb_;
    float macro_ = 0.8f, fade_ = 0;
};

#ifdef __ANDROID__
class VocalDspEngine : public oboe::FullDuplexStream {
public:
    bool start(bool unprocessedSupported);
    void shutdown();
    void setSmoothness(float v);
    oboe::DataCallbackResult onBothStreamsReady(const void* in, int inFrames,
                                                void* out, int outFrames) override;
private:
    VocalChain chain_;
    std::shared_ptr<oboe::AudioStream> in_, out_;
};
#endif
}  // namespace vocal
