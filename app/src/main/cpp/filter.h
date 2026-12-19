#pragma once
// Windowed-sinc low-pass helpers, shared by the resampler (wav.cpp) and the vocal tools (vocal.cpp).
#include <cmath>
#include <vector>

namespace onion {
namespace dsp {
static constexpr double kPi = 3.14159265358979323846;

// Blackman window over |t| <= half, zero outside. Its ends reach exactly 0, so the kernel has no hard edge.
inline double blackmanWindow(double t, double half) {
    if (std::fabs(t) > half) return 0.0;
    const double x = (t + half) / (2.0 * half);   // 0 at -half, 1 at +half
    return 0.42 - 0.5 * std::cos(2.0 * kPi * x) + 0.08 * std::cos(4.0 * kPi * x);
}

// Taps for `phases` fractional positions. Phase p is the position floor(x) + p / phases. Tap j (0 .. 2*half-1) is
// the source sample at floor(x) + (j - half + 1). fcNorm is the cutoff in cycles per source sample (0.5 = Nyquist).
// Each phase is normalised to unit DC gain.
inline std::vector<float> sincTable(double fcNorm, int half, int phases) {
    const int taps = 2 * half;
    std::vector<float> t((size_t)phases * taps);
    for (int p = 0; p < phases; ++p) {
        const double frac = (double)p / phases;
        double sum = 0.0;
        for (int j = 0; j < taps; ++j) {
            const double x = (double)(j - half + 1) - frac;   // distance from the kernel centre
            const double u = 2.0 * fcNorm * x;
            const double s = std::fabs(u) < 1e-12 ? 1.0 : std::sin(kPi * u) / (kPi * u);
            const double w = 2.0 * fcNorm * s * blackmanWindow(x, half);
            t[(size_t)p * taps + j] = (float)w;
            sum += w;
        }
        if (sum != 0.0) for (int j = 0; j < taps; ++j) t[(size_t)p * taps + j] = (float)(t[(size_t)p * taps + j] / sum);
    }
    return t;
}

// Zero-delay low-pass of a whole channel: out[i] lines up with in[i]. Samples outside the input count as 0.
inline std::vector<float> lowpassSame(const std::vector<float>& in, double fcNorm, int half) {
    const std::vector<float> h = sincTable(fcNorm, half, 1);
    const long n = (long)in.size();
    std::vector<float> out(in.size());
    for (long i = 0; i < n; ++i) {
        double acc = 0.0;
        for (int j = 0; j < 2 * half; ++j) {
            const long k = i + (j - half + 1);
            if (k >= 0 && k < n) acc += (double)h[(size_t)j] * in[(size_t)k];
        }
        out[(size_t)i] = (float)acc;
    }
    return out;
}

}  // namespace dsp
}  // namespace onion
