#pragma once
// Fast dB <-> linear conversions for per-sample audio code (compressor, gate, activity followers).
// std::log10 / std::pow cost far more than the rest of an effect's inner loop on a Cortex-A53.
// log2 and exp2 use a cubic polynomial on the mantissa / fraction; both stay within 0.005 dB of the exact
// functions over the audio range (checked by tests/fastmath_test.cpp). No tables, no allocation, no branches
// that depend on data apart from the input clamp.
#include <algorithm>
#include <cstdint>
#include <cstring>

namespace onion { namespace fast {

inline float log2f(float x) {
    x = std::max(x, 1e-30f);
    uint32_t b; std::memcpy(&b, &x, 4);
    const int e = (int)((b >> 23) & 255) - 127;
    b = (b & 0x007fffffu) | 0x3f800000u;                 // mantissa in [1, 2)
    float m; std::memcpy(&m, &b, 4);
    const float p = -2.14495067f + m * (3.02949514f + m * (-1.03926702f + m * 0.155447256f));
    return (float)e + p;
}

inline float exp2f(float x) {
    x = std::min(126.f, std::max(-126.f, x));
    const float fl = (float)(int)(x < 0.f ? x - 0.99999994f : x);   // floor for the clamped range
    const float f = x - fl;                                         // [0, 1)
    const float p = 0.99989677f + f * (0.69639016f + f * (0.22451668f + f * 0.07908576f));
    const uint32_t b = (uint32_t)((int)fl + 127) << 23;
    float s; std::memcpy(&s, &b, 4);
    return s * p;
}

// 20 * log10(max(x, 1e-9)), and 10^(db / 20).
inline float linToDb(float x) { return 6.02059991f * log2f(std::max(x, 1e-9f)); }
inline float dbToLin(float db) { return exp2f(db * 0.16609640f); }

}}  // namespace onion::fast
