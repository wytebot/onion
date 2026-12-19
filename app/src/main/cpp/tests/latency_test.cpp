#include "latency.h"
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <limits>
using namespace onion;
static void require(bool ok, const char* why) { if (!ok) { std::fprintf(stderr, "FAIL: %s\n", why); std::exit(1); } }
static bool near(double a, double b, double eps = 1e-6) { return std::fabs(a - b) < eps; }
int main() {
    // Buffer fallback: (buffer + burst) per direction. 48 kHz, out 384+192, in 192+96.
    TrimInput f; f.rate = 48000; f.outBufferFrames = 384; f.outBurstFrames = 192; f.inBufferFrames = 192; f.inBurstFrames = 96;
    TrimResult r = estimateTrim(f);
    require(near(r.ms, (576 + 288) * 1000.0 / 48000), "fallback is buffer + one burst per direction");
    require(!r.measured && !r.calibrated, "fallback is not marked measured");
    const double oldMs = (192 + 384) * 1000.0 / 48000;      // the previous inBuffer + outBuffer estimate
    require(r.ms > oldMs + 5.0, "new fallback must compensate more than the old buffer-only sum");

    // Stream timestamps win over the buffer sums.
    TrimInput m = f; m.outMeasuredMs = 38.0; m.inMeasuredMs = 24.0;
    r = estimateTrim(m);
    require(near(r.ms, 62.0) && r.measured, "measured stream latencies are used and added");

    // Implausible measurements are ignored (negative, NaN, absurd) and fall back per stream.
    TrimInput bad = f; bad.outMeasuredMs = std::numeric_limits<double>::quiet_NaN(); bad.inMeasuredMs = 5000.0;
    r = estimateTrim(bad);
    require(near(r.ms, estimateTrim(f).ms) && !r.measured, "NaN / absurd timestamps fall back to the buffer estimate");
    TrimInput half = f; half.outMeasuredMs = 40.0;
    r = estimateTrim(half);
    require(near(r.ms, 40.0 + 288 * 1000.0 / 48000) && !r.measured, "one missing stream falls back for that stream only");

    // Never below one burst, even if a timestamp reads suspiciously low.
    TrimInput lo = f; lo.outMeasuredMs = 0.5; lo.inMeasuredMs = 0.5;
    r = estimateTrim(lo);
    require(r.ms >= (192 + 96) * 1000.0 / 48000 - 1e-9, "measured latency is floored at one burst");

    // A speaker calibration replaces the estimate; Bluetooth allowance is added on top of either.
    TrimInput c = m; c.calibratedMs = 71.5;
    r = estimateTrim(c);
    require(near(r.ms, 71.5) && r.calibrated, "calibration wins over timestamps");
    c.routeExtraMs = 200.0;
    require(near(estimateTrim(c).ms, 271.5), "Bluetooth allowance adds to a calibration");
    m.routeExtraMs = 200.0;
    require(near(estimateTrim(m).ms, 262.0), "Bluetooth allowance adds to measured latency");
    TrimInput neg = f; neg.routeExtraMs = -50.0;
    require(near(estimateTrim(neg).ms, estimateTrim(f).ms), "negative allowance is ignored");
    TrimInput huge = f; huge.routeExtraMs = 1e9;
    require(estimateTrim(huge).ms <= estimateTrim(f).ms + 600.0 + 1e-9, "allowance is capped at 600 ms");
    TrimInput zeroCal = f; zeroCal.calibratedMs = 0.0;
    require(estimateTrim(zeroCal).calibrated && near(estimateTrim(zeroCal).ms, 0.0), "a calibration of 0 ms is honoured");

    // Frame conversion.
    require(trimFrames(62.0, 48000) == 2976, "62 ms at 48 kHz is 2976 frames");
    require(trimFrames(-3.0, 48000) == 0 && trimFrames(std::numeric_limits<double>::infinity(), 48000) == 0 && trimFrames(10.0, 0) == 0, "bad trim inputs give 0 frames");
    // Output buffer policy: tight for recording, roomy for playback.
    require(outputBufferFrames(true, 192, 48000) == 384, "recording keeps 2 bursts");
    require(outputBufferFrames(false, 192, 48000) == 1152, "playback gets 6 bursts");
    require(outputBufferFrames(false, 96, 48000) == 960, "playback never below 20 ms (960 frames at 48 kHz)");
    require(outputBufferFrames(false, 0, 0) == 960 && outputBufferFrames(true, 0, 48000) == 2, "zero burst / rate do not break the policy");
    std::printf("latency tests: fallback > old estimate, timestamps, NaN/absurd rejection, burst floor, calibration, Bluetooth allowance, output buffer policy PASS\n");
    return 0;
}
