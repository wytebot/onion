#pragma once
// Baseline vocal conditioning shared by the live monitor, playback, preview and export.
// Fixed state only: no allocation, no locks, no lookahead, and per-sample, so block size never changes the output.
#include <algorithm>
#include <cmath>
#include "fastmath.h"

namespace onion {

// Linear up to 0.8, then a smooth bend that stays under 0.98.
inline float softClip(float x) {
    if (!std::isfinite(x)) return 0.f;
    const float a = std::fabs(x);
    if (a <= 0.8f) return x;
    return std::copysign(0.8f + 0.18f * std::tanh((a - 0.8f) / 0.18f), x);
}

class StudioMic {
public:
    bool ready() const { return fs_ > 0; }
    void prepare(int rate) {
        fs_ = rate > 0 ? (float)rate : 48000.f;
        eq_[0].highPass(fs_, 70.f, .707f);
        eq_[1].peak(fs_, 140.f, .7f, 4.0f);       // bass and chest
        eq_[2].peak(fs_, 380.f, 1.15f, -2.0f);    // boxiness
        eq_[3].peak(fs_, 1100.f, 1.4f, -1.0f);
        eq_[4].peak(fs_, 2800.f, .9f, 1.5f);      // presence: brings the voice forward
        eq_[5].peak(fs_, 4800.f, .8f, 1.8f);
        eq_[6].highShelf(fs_, 11500.f, .7f, 1.5f);
        att_ = std::exp(-1.f / (.025f * fs_));    // slow enough to let the punch of each word through
        rel_ = std::exp(-1.f / (.110f * fs_));
        reset();
    }
    void reset() { for (auto& b : eq_) b.z1[0] = b.z1[1] = b.z2[0] = b.z2[1] = 0.f; reduction_ = 0.f; }
    // Interleaved stereo, in place.
    void process(float* io, int n) {
        for (int i = 0; i < n; ++i) {
            float v[2];
            for (int c = 0; c < 2; ++c) {
                float x = std::isfinite(io[2 * i + c]) ? io[2 * i + c] : 0.f;
                for (auto& b : eq_) x = b.tick(x, c);
                v[c] = std::tanh(1.3f * x) / 1.3f;
            }
            // Stereo-linked 3:1 soft-knee leveler: threshold -22 dBFS, knee 10 dB. Dense and close.
            const float over = fast::linToDb(std::max(std::fabs(v[0]), std::fabs(v[1]))) + 22.f;
            const float want = over <= -5.f ? 0.f : over >= 5.f ? .6667f * over : .6667f * (over + 5.f) * (over + 5.f) / 20.f;
            const float k = want > reduction_ ? att_ : rel_;
            reduction_ = k * reduction_ + (1.f - k) * want;
            if (reduction_ < 1e-6f) reduction_ = 0.f;
            const float g = fast::dbToLin(4.f - reduction_);
            io[2 * i] = softClip(v[0] * g);
            io[2 * i + 1] = softClip(v[1] * g);
        }
    }
private:
    struct Biquad {   // RBJ cookbook, transposed direct form II
        float b0 = 1, b1 = 0, b2 = 0, a1 = 0, a2 = 0, z1[2] = {0, 0}, z2[2] = {0, 0};
        float tick(float x, int c) {
            const float y = b0 * x + z1[c];
            z1[c] = b1 * x - a1 * y + z2[c];
            z2[c] = b2 * x - a2 * y;
            if (std::fabs(z1[c]) < 1e-20f) z1[c] = 0.f;
            if (std::fabs(z2[c]) < 1e-20f) z2[c] = 0.f;
            return y;
        }
        void set(float n0, float n1, float n2, float d0, float d1, float d2) { b0 = n0 / d0; b1 = n1 / d0; b2 = n2 / d0; a1 = d1 / d0; a2 = d2 / d0; }
        static float w(float fs, float f) { return 6.2831853f * std::min(f, fs * .45f) / fs; }
        void highPass(float fs, float f, float q) { const float c = std::cos(w(fs, f)), al = std::sin(w(fs, f)) / (2 * q); set((1 + c) / 2, -(1 + c), (1 + c) / 2, 1 + al, -2 * c, 1 - al); }
        void peak(float fs, float f, float q, float db) { const float c = std::cos(w(fs, f)), al = std::sin(w(fs, f)) / (2 * q), A = std::pow(10.f, db / 40.f); set(1 + al * A, -2 * c, 1 - al * A, 1 + al / A, -2 * c, 1 - al / A); }
        void highShelf(float fs, float f, float q, float db) {
            const float c = std::cos(w(fs, f)), A = std::pow(10.f, db / 40.f), s = 2 * std::sqrt(A) * std::sin(w(fs, f)) / (2 * q);
            set(A * ((A + 1) + (A - 1) * c + s), -2 * A * ((A - 1) + (A + 1) * c), A * ((A + 1) + (A - 1) * c - s), (A + 1) - (A - 1) * c + s, 2 * ((A - 1) - (A + 1) * c), (A + 1) - (A - 1) * c - s);
        }
    };
    Biquad eq_[7];
    float fs_ = 0, att_ = 0, rel_ = 0, reduction_ = 0;
};

// Live-monitor preamp: rides speech and singing towards -14 dBFS (0..+5 dB) and turns faint sound down by up to 3 dB.
// Both are kept small on purpose: this gain also moves the mic hiss, which is heard as noise that comes and goes with the voice.
class VocalRider {
public:
    void prepare(int rate) {
        const float fs = rate > 0 ? (float)rate : 48000.f;
        auto c = [fs](float s) { return std::exp(-1.f / (s * fs)); };
        envA_ = c(.010f); envR_ = c(.250f); down_ = c(.050f); up_ = c(.400f); actA_ = c(.005f); actR_ = c(.150f);
        reset();
    }
    void reset(float startDb = 5.f) { env_ = 0.f; gainDb_ = startDb; act_ = 0.f; }
    void process(float* mono, int n) {
        for (int i = 0; i < n; ++i) {
            const float x = std::isfinite(mono[i]) ? mono[i] : 0.f, p = x * x;
            const float e = p > env_ ? envA_ : envR_;
            env_ = e * env_ + (1.f - e) * p;
            if (env_ < 1e-12f) env_ = 0.f;
            const float db = .5f * fast::linToDb(env_);
            if (db > -40.f) {
                const float want = std::max(0.f, std::min(5.f, -14.f - db));
                const float k = want < gainDb_ ? down_ : up_;
                gainDb_ = k * gainDb_ + (1.f - k) * want;
            }
            const float open = std::max(0.f, std::min(1.f, (db + 44.f) / 8.f));
            const float a = open > act_ ? actA_ : actR_;
            act_ = a * act_ + (1.f - a) * open;
            mono[i] = softClip(x * fast::dbToLin(gainDb_ * act_ - 3.f * (1.f - act_)));   // faint sound (leaked beat, room) is turned down
        }
    }
private:
    float env_ = 0, gainDb_ = 5, act_ = 0, envA_ = 0, envR_ = 0, down_ = 0, up_ = 0, actA_ = 0, actR_ = 0;
};

}  // namespace onion
