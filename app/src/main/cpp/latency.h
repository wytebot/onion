#pragma once
// Recording-latency trim, kept free of Oboe so it can be unit-tested on a PC (tests/latency_test.cpp).
//
// A take is heard late by the time it spends in the output pipeline plus the input pipeline. The old estimate
// was inBuffer + outBuffer, which ignores the converter/DAC/ADC stages and under-compensates by tens of ms.
// Preferred source: the stream's own timestamps (oboe calculateLatencyMillis). Fallback: buffer + one burst
// per direction. A speaker calibration, if the user ran one, wins over the estimate. Bluetooth output adds a
// codec delay no stream timestamp can see, so the Kotlin side passes a per-route allowance (routeExtraMs).
#include <algorithm>
#include <cmath>
#include <cstdint>

namespace onion {

struct TrimInput {
    int rate = 48000;
    double outMeasuredMs = -1.0, inMeasuredMs = -1.0;   // from stream timestamps; <= 0 or non-finite = unavailable
    int outBufferFrames = 0, outBurstFrames = 0;
    int inBufferFrames = 0, inBurstFrames = 0;
    double calibratedMs = -1.0;                         // speaker round trip measured by the user; < 0 = none
    double routeExtraMs = 0.0;                          // Bluetooth codec allowance for the active output route
};

struct TrimResult {
    double ms = 0.0;
    bool measured = false;     // both stream latencies came from timestamps
    bool calibrated = false;
};

inline bool plausibleLatencyMs(double v) { return std::isfinite(v) && v > 0.0 && v <= 1000.0; }

inline double streamLatencyMs(double measured, int bufferFrames, int burstFrames, int rate, bool& usedMeasured) {
    const double r = rate > 0 ? (double)rate : 48000.0;
    const double burstMs = std::max(0, burstFrames) * 1000.0 / r;
    usedMeasured = plausibleLatencyMs(measured);
    if (usedMeasured) return std::max(measured, burstMs);                       // never below one burst
    return (std::max(0, bufferFrames) + std::max(0, burstFrames)) * 1000.0 / r;  // buffer queue + one pipeline burst
}

inline TrimResult estimateTrim(const TrimInput& in) {
    TrimResult r;
    const double extra = std::isfinite(in.routeExtraMs) ? std::max(0.0, std::min(600.0, in.routeExtraMs)) : 0.0;
    if (std::isfinite(in.calibratedMs) && in.calibratedMs >= 0.0) {
        r.calibrated = true;
        r.ms = std::min(1500.0, in.calibratedMs + extra);
        return r;
    }
    bool mo = false, mi = false;
    const double o = streamLatencyMs(in.outMeasuredMs, in.outBufferFrames, in.outBurstFrames, in.rate, mo);
    const double i = streamLatencyMs(in.inMeasuredMs, in.inBufferFrames, in.inBurstFrames, in.rate, mi);
    r.measured = mo && mi;
    r.ms = std::min(1500.0, o + i + extra);
    return r;
}

// Output buffer policy. Recording and live monitoring need the shortest buffer (2 bursts, exclusive stream).
// Playback only has no such need, and a 2-burst buffer crackles on slow phones when the callback is late, so it gets
// 6 bursts and never less than 20 ms; a shared stream is enough.
inline int outputBufferFrames(bool lowLatency, int burstFrames, int rate) {
    const int burst = std::max(1, burstFrames);
    if (lowLatency) return burst * 2;
    return std::max(burst * 6, (rate > 0 ? rate : 48000) / 50);
}

inline int64_t trimFrames(double ms, int rate) {
    if (!std::isfinite(ms) || ms <= 0.0 || rate <= 0) return 0;
    return (int64_t)std::llround(ms * rate / 1000.0);
}

}  // namespace onion
