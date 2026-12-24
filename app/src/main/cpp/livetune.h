#pragma once
// Real-time pitch correction for the live monitor: pitch detection on a 4x decimated copy of the mic, then a short
// delay line read at the corrected speed, jumping by whole pitch periods. Adds about 2-15 ms. No allocation.
#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdint>

namespace onion {
class LiveTune {
public:
    explicit LiveTune(int rate) : rate_(rate) {}
    /** Any thread. strength 0 = off .. 1 = hard snap. scaleMask: bit n set = pitch class n (C = 0) is in the key. */
    void set(float strength, int scaleMask) {
        mask_.store(scaleMask & 0xFFF);
        strength_.store(std::max(0.f, std::min(1.f, strength)));
    }
    /** Audio thread: forget the history (after a seek). */
    void reset() { std::fill(buf_, buf_ + kSize, 0.f); std::fill(dec_, dec_ + kDec, 0.f); w_ = dw_ = dn_ = hop_ = fade_ = 0; acc_ = 0.f; delay_ = old_ = 128.f; ratio_ = target_ = 1.f; period_ = 256.f; held_ = -1; gap_ = 0; }
    void process(float* x, int n) {
        const float s = strength_.load(std::memory_order_relaxed);
        if (s <= 0.f) return;
        const float glide = 1.f - std::exp(-1.f / ((0.001f + 0.04f * (1.f - s)) * (float)rate_));   // 1 ms at full strength
        for (int i = 0; i < n; i++) {
            buf_[w_ & kMask] = x[i];
            acc_ += x[i];
            if (++dn_ == 4) { dec_[dw_++ & (kDec - 1)] = acc_ * 0.25f; acc_ = 0.f; dn_ = 0; }
            if (++hop_ >= 256) { hop_ = 0; analyse(s); }
            ratio_ += (target_ - ratio_) * glide;
            delay_ += 1.f - ratio_;
            const float lo = 32.f, p = period_;
            if (fade_ == 0 && (delay_ < lo || delay_ > lo + p * 1.5f)) {
                old_ = delay_;
                delay_ += delay_ < lo ? p : -p;
                fade_ = kFade;
            }
            float y = tap(delay_);
            if (fade_ > 0) {
                const float g = (float)fade_ / (float)kFade;
                y = y * (1.f - g) + tap(old_) * g;
                old_ += 1.f - ratio_;
                --fade_;
            }
            x[i] = y;
            ++w_;
        }
    }
private:
    static constexpr int kSize = 8192, kMask = kSize - 1, kDec = 1024, kWin = 384, kMaxLag = 160, kFade = 96, kHold = 6;   // kHold: analysis hops, about 32 ms
    static constexpr float kStick = 0.6f;                                    // semitones
    float tap(float d) const {
        d = std::max(1.f, std::min((float)(kSize - 2), d));
        const int k = (int)d;
        const float f = d - (float)k, a = buf_[(w_ - k) & kMask], b = buf_[(w_ - k - 1) & kMask];
        return a + (b - a) * f;
    }
    void analyse(float s) {
        const int dr = rate_ / 4, minLag = std::max(2, dr / 1000), maxLag = std::min(kMaxLag, dr / 80);
        float win[kWin + kMaxLag], cm[kMaxLag + 1];
        for (int i = 0; i < kWin + maxLag; i++) win[i] = dec_[(dw_ - (kWin + maxLag) + i) & (kDec - 1)];
        float energy = 0.f;
        for (int i = 0; i < kWin; i++) energy += win[i] * win[i];
        float sum = 0.f; int best = 0;
        for (int lag = 1; lag <= maxLag; lag++) {
            float d = 0.f;
            for (int i = 0; i < kWin; i++) { const float e = win[i] - win[i + lag]; d += e * e; }
            sum += d;
            cm[lag] = sum > 0.f ? d * (float)lag / sum : 1.f;
        }
        for (int lag = minLag; lag < maxLag; lag++) {
            if (cm[lag] < 0.15f) { while (lag + 1 < maxLag && cm[lag + 1] < cm[lag]) ++lag; best = lag; break; }
        }
        if (!best || energy / kWin < 1e-5f) {   // unvoiced or silent
            if (++gap_ > kHold) { target_ = 1.f; held_ = -1; }   // a short breath or consonant keeps the last correction
            return;
        }
        gap_ = 0;
        const float a = cm[best - 1], b = cm[best], c = cm[best + 1], den = a - 2.f * b + c;
        const float lag = (float)best + (den > 1e-9f ? 0.5f * (a - c) / den : 0.f);
        period_ = lag * 4.f;
        const float midi = 69.f + 12.f * std::log2((float)rate_ / period_ / 440.f);
        const int mask = mask_.load(std::memory_order_relaxed);
        float note = midi, dist = 100.f;
        for (int m = (int)midi - 6; m <= (int)midi + 7; m++) {
            if (!(mask & (1 << (((m % 12) + 12) % 12)))) continue;
            const float d = std::fabs((float)m - midi);
            if (d < dist) { dist = d; note = (float)m; }
        }
        // Stay on the current note unless another is clearly closer, so vibrato near a boundary cannot flip it.
        if (held_ >= 0 && (mask & (1 << (held_ % 12))) && std::fabs((float)held_ - midi) < dist + kStick) note = (float)held_;
        held_ = (int)note;
        target_ = std::pow(2.f, (note - midi) * s / 12.f);
    }
    int rate_, w_ = 0, dw_ = 0, dn_ = 0, hop_ = 0, fade_ = 0, held_ = -1, gap_ = 0;
    float buf_[kSize] = {}, dec_[kDec] = {}, acc_ = 0.f, delay_ = 128.f, old_ = 128.f, ratio_ = 1.f, target_ = 1.f, period_ = 256.f;
    std::atomic<float> strength_{0.f};
    std::atomic<int> mask_{0xFFF};
};
}  // namespace onion
