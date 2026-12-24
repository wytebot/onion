#pragma once
// Real-time pitch shifter for the live monitor: one delay-line tap that jumps by the best-matching lag (about one
// period of the voice) and crossfades. Recorded takes are still shifted offline (vocal.cpp), which sounds cleaner.
#include <atomic>
#include <cmath>
#include <algorithm>

namespace onion {
class MonShift {
public:
    void set(float semitones) { st_.store(std::max(-24.f, std::min(24.f, semitones))); }
    void process(float* x, int n) {
        const float st = st_.load(std::memory_order_relaxed);
        const bool on = std::fabs(st) >= 0.05f;
        const float ratio = std::pow(2.f, st / 12.f);
        for (int i = 0; i < n; i++) {
            buf_[w_] = x[i];
            if (on) {
                const float low = 64.f + std::max(0.f, ratio - 1.f) * kFade;
                if (fade_ == 0 && (d_ < low || d_ > kMax)) {
                    old_ = d_; d_ += (d_ < low ? 1.f : -1.f) * (float)bestLag(d_, d_ < low ? 1 : -1); fade_ = kFade;
                }
                float y = tap(d_);
                if (fade_ > 0) {
                    const float g = (float)fade_ / kFade;
                    y += (tap(old_) - y) * g;
                    old_ += 1.f - ratio; fade_--;
                }
                d_ += 1.f - ratio;
                x[i] = y;
            }
            w_ = (w_ + 1) & (kSize - 1);
        }
    }
private:
    static constexpr int kSize = 4096, kFade = 256;
    static constexpr float kMax = 1600.f;
    float tap(float delay) const {
        float r = (float)w_ - std::max(1.f, delay); if (r < 0) r += kSize;
        const int a = (int)r; const float f = r - (float)a;
        return buf_[a & (kSize - 1)] * (1.f - f) + buf_[(a + 1) & (kSize - 1)] * f;
    }
    // The jump (400..1300 samples) whose audio looks most like what is playing now. dir: +1 older, -1 newer.
    int bestLag(float delay, int dir) const {
        const int base = w_ - (int)delay;
        int best = 600; float bestScore = -1e9f;
        for (int lag = 400; lag <= 1300; lag++) {
            if (dir < 0 && (int)delay - lag < 64) break;
            float c = 0.f, e = 1e-9f;
            for (int k = 0; k < 384; k += 2) {
                const float a = buf_[(base - k) & (kSize - 1)], b = buf_[(base - dir * lag - k) & (kSize - 1)];
                c += a * b; e += b * b;
            }
            const float score = c / std::sqrt(e);
            if (score > bestScore) { bestScore = score; best = lag; }
        }
        return best;
    }
    std::atomic<float> st_{0.f};
    float buf_[kSize] = {}, d_ = 600.f, old_ = 600.f;
    int w_ = 0, fade_ = 0;
};
}  // namespace onion
