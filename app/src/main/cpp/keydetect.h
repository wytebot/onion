#pragma once
// Musical key of a beat: note energies (Goertzel, C2..B6) folded to 12 pitch classes and matched against the
// Krumhansl key profiles. Returns tonic (C = 0) + 12 for minor, or -1 when no key is clear. Not for the audio thread.
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <vector>

namespace onion {
inline int detectKey(const int16_t* d, int64_t frames, int channels, int rate) {
    if (!d || frames <= 0 || channels < 1 || rate < 8000) return -1;
    const int step = std::max(1, rate / 11025), N = 8192;
    const double fs = (double)rate / step;
    const int64_t len = std::min<int64_t>(frames / step, (int64_t)(fs * 90));
    if (len < N) return -1;
    std::vector<float> x((size_t)len);
    for (int64_t i = 0; i < len; ++i) { double s = 0; for (int k = 0; k < step * channels; ++k) s += d[i * step * channels + k]; x[(size_t)i] = (float)(s / (32768.0 * step * channels)); }
    double chroma[12] = {};
    for (int64_t at = 0; at + N <= len; at += N) {
        for (int midi = 36; midi < 96; ++midi) {
            const double f = 440.0 * std::pow(2.0, (midi - 69) / 12.0), c = 2 * std::cos(6.283185307179586 * f / fs);
            double s1 = 0, s2 = 0;
            for (int i = 0; i < N; ++i) { const double w = .5 - .5 * std::cos(6.283185307179586 * i / N), s0 = w * x[(size_t)(at + i)] + c * s1 - s2; s2 = s1; s1 = s0; }
            chroma[midi % 12] += std::sqrt(std::max(0.0, s1 * s1 + s2 * s2 - c * s1 * s2)) / N;
        }
    }
    const double prof[2][12] = {{6.35, 2.23, 3.48, 2.33, 4.38, 4.09, 2.52, 5.19, 2.39, 3.66, 2.29, 2.88},
                                {6.33, 2.68, 3.52, 5.38, 2.60, 3.53, 2.54, 4.75, 3.98, 2.69, 3.34, 3.17}};
    double mc = 0; for (double v : chroma) mc += v / 12;
    if (mc < 1e-5) return -1;
    int best = -1; double bestR = 0.6;   // weaker matches (drums only, noise) are not trusted
    for (int m = 0; m < 2; ++m) for (int t = 0; t < 12; ++t) {
        double mp = 0; for (double v : prof[m]) mp += v / 12;
        double num = 0, a = 0, b = 0;
        for (int i = 0; i < 12; ++i) { const double u = chroma[(t + i) % 12] - mc, v = prof[m][i] - mp; num += u * v; a += u * u; b += v * v; }
        const double r = num / std::sqrt(a * b + 1e-30);
        if (r > bestR) { bestR = r; best = t + 12 * m; }
    }
    return best;
}
}  // namespace onion
