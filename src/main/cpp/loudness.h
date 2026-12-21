#pragma once
// Track loudness measurement and the constant "auto level" trim that keeps vocals and beats loud.
// Runs once per track when its audio is loaded, on the loader thread, never on the audio thread.
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <vector>

namespace onion {

struct Loudness {
    bool valid = false;     // false: digital silence or too short to judge
    double rmsDb = -120;    // gated RMS of the audible part, dBFS (mean of channel powers)
    double peakDb = -120;   // high-percentile sample peak, dBFS (see kPeakPercentile)
};

// Loudness targets in gated-RMS dBFS. The vocal sits a little above the beat so it stays in front.
// A choir voice is one of a stack: it is lifted less, its fader keeps the stack's own balance.
constexpr float kVocalTargetDb = -14.f;
constexpr float kBeatTargetDb = -15.f;
constexpr float kChoirTargetDb = -19.f;
constexpr float kMaxBoostDb = 24.f;        // a very quiet take is lifted at most this much (noise comes up with it)
constexpr float kPeakSlackDb = 8.f;        // vocals: how far rare peaks may pass the ceiling; softClip() rounds them off
constexpr float kMaxBeatCutDb = 8.f;       // a hot mastered beat is turned down at most this much
constexpr float kPeakCeilingDb = -1.5f;    // after the trim the program peak stays under this; the master limiter takes the rest
constexpr double kPeakPercentile = 0.999;  // the loudest 0.1% of frames are left to the master limiter: one click must not hold a whole take down

/**
 * Gated RMS and a percentile peak of interleaved PCM16.
 * RMS is taken over 100 ms blocks. Blocks below -55 dBFS are dropped, then blocks more than 10 dB under the mean of
 * the rest (BS.1770-style gating without the K filter), so silence between phrases does not pull a vocal's level down.
 */
inline Loudness measurePcm16(const int16_t* d, int64_t frames, int channels, int rate) {
    Loudness out;
    if (!d || frames <= 0 || channels < 1 || channels > 2 || rate <= 0) return out;
    const int64_t block = std::max<int64_t>(1, rate / 10);
    const double k = 1.0 / 32768.0;
    std::vector<double> power;                       // mean square per block
    std::vector<uint32_t> hist(32769, 0);            // |sample| histogram of the loudest channel per frame
    double acc = 0; int64_t inBlock = 0;
    for (int64_t i = 0; i < frames; ++i) {
        const int l = d[i * channels], r = channels == 2 ? d[i * channels + 1] : l;
        const double fl = l * k, fr = r * k;
        acc += 0.5 * (fl * fl + fr * fr);
        const int m = std::max(std::abs(l), std::abs(r));
        ++hist[(size_t)std::min(m, 32768)];
        if (++inBlock == block) { power.push_back(acc / (double)block); acc = 0; inBlock = 0; }
    }
    if (inBlock >= block / 2) power.push_back(acc / (double)inBlock);   // a last block of at least 50 ms counts
    if (power.empty()) return out;
    const double absGate = std::pow(10.0, -55.0 / 10.0);
    double sum = 0; int n = 0;
    for (double p : power) if (p >= absGate) { sum += p; ++n; }
    if (n == 0) return out;
    const double relGate = (sum / n) * std::pow(10.0, -10.0 / 10.0);
    double sum2 = 0; int n2 = 0;
    for (double p : power) if (p >= absGate && p >= relGate) { sum2 += p; ++n2; }
    if (n2 == 0) return out;
    out.rmsDb = 10.0 * std::log10(std::max(sum2 / n2, 1e-12));
    const int64_t want = (int64_t)std::ceil((double)frames * kPeakPercentile);
    int64_t seen = 0; int bin = 0;
    for (; bin <= 32768; ++bin) { seen += hist[(size_t)bin]; if (seen >= want) break; }
    out.peakDb = 20.0 * std::log10(std::max((double)bin * k, 1e-6));
    out.valid = true;
    return out;
}

/** Rounds off peaks of a lifted sample: untouched up to 0.75, never reaches 0.98. */
inline float softClip(float x) {
    const float a = std::fabs(x);
    if (a <= 0.75f) return x;
    return std::copysign(0.75f + 0.23f * std::tanh((a - 0.75f) / 0.23f), x);
}
/** A track's auto level applied to one sample, before its effects. */
inline float applyLift(float x, float g) { return g > 1.f ? softClip(x * g) : x * g; }

/**
 * Linear gain for a track. Only a beat is ever turned down; vocals and choir are only lifted.
 * The lift stops at the target, at maxBoostDb, or at the peak ceiling (plus kPeakSlackDb for voices).
 */
inline float autoLevelGain(const Loudness& m, float targetDb, float maxBoostDb = kMaxBoostDb, float peakCeilDb = kPeakCeilingDb) {
    if (!m.valid || !std::isfinite(targetDb)) return 1.f;
    const bool beat = targetDb == kBeatTargetDb;
    const double want = targetDb - m.rmsDb;
    double g;
    if (beat && want < 0) g = std::max<double>(want, -kMaxBeatCutDb);
    else {
        g = std::min<double>(want, peakCeilDb - m.peakDb + (beat ? 0.f : kPeakSlackDb));
        g = std::max(0.0, std::min<double>(g, maxBoostDb));
    }
    if (std::fabs(g) < 0.25) return 1.f;            // not worth touching
    return (float)std::pow(10.0, g / 20.0);
}

}  // namespace onion
