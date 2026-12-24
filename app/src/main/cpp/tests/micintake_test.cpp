// Mic intake (host test): the first stage of the vocal chain, used by the live monitor and recorded vocal takes.
// Build: g++ -O2 -std=c++17 -Wall -I.. micintake_test.cpp -o micintake && ./micintake
//   1. smooth low-pass: 1 kHz passes (within 0.3 dB), 16 kHz is pulled down by at least 5 dB
//   2. shake tamer: a 6 Hz loudness wobble is reduced by at least 20 %, with a 1.5 dB cap
//   3. steady tone: left alone (within 0.3 dB); silence stays silent; NaN input gives finite output
//   4. block-size invariant: one big block and many small ones give identical output
#include "studiomic.h"
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <vector>
using namespace onion;
static void require(bool ok, const char* why) { if (!ok) { std::fprintf(stderr, "FAIL: %s\n", why); std::exit(1); } }
static const int R = 48000;
static double rmsRange(const std::vector<float>& v, int a, int b) { double s = 0; for (int i = a; i < b; i++) s += (double)v[i] * v[i]; return std::sqrt(s / (b - a)); }
static double db(double r) { return 20 * std::log10(r + 1e-30); }
// Depth of the 10 ms RMS envelope over [a, b): (max - min) / (max + min), linear amplitude.
static double depth(const std::vector<float>& v, int a, int b) {
    double mx = 0, mn = 1e9; const int w = R / 100;
    for (int s = a; s + w < b; s += w / 4) { double r = rmsRange(v, s, s + w); mx = std::max(mx, r); mn = std::min(mn, r); }
    return (mx - mn) / (mx + mn + 1e-30);
}
static std::vector<float> run(const std::vector<float>& in, int block) {
    MicIntake m; m.prepare(R);
    std::vector<float> out(in);
    for (size_t p = 0; p < out.size(); p += block) m.process(out.data() + p, (int)std::min<size_t>(block, out.size() - p));
    return out;
}
int main() {
    const int N = R * 4;
    // 1. Low-pass response
    {
        std::vector<float> a(N), b(N);
        for (int i = 0; i < N; i++) { a[i] = 0.3f * std::sin(2 * 3.14159265f * 1000.f * i / R); b[i] = 0.3f * std::sin(2 * 3.14159265f * 16000.f * i / R); }
        auto ya = run(a, 480), yb = run(b, 480);
        const double g1 = db(rmsRange(ya, R, N) / rmsRange(a, R, N));
        const double g16 = db(rmsRange(yb, R, N) / rmsRange(b, R, N));
        std::printf("1 kHz gain %+.2f dB, 16 kHz gain %+.2f dB\n", g1, g16);
        require(std::fabs(g1) < 0.3, "1 kHz must pass unchanged (within 0.3 dB)");
        require(g16 < -5.0, "16 kHz must be pulled down by at least 5 dB");
    }
    // 2. Shake tamer: 220 Hz voice with a 6 Hz loudness wobble (gain 1 +/- 0.5)
    {
        std::vector<float> in(N);
        for (int i = 0; i < N; i++) { const double t = (double)i / R; in[i] = (float)(0.2 * (1 + 0.5 * std::sin(2 * M_PI * 6.0 * t)) * std::sin(2 * M_PI * 220.0 * t)); }
        auto out = run(in, 480);
        const double din = depth(in, R, N), dout = depth(out, R, N);
        std::printf("wobble depth in %.3f, out %.3f (ratio %.2f)\n", din, dout, dout / din);
        require(dout < 0.8 * din, "a 6 Hz wobble must be reduced by at least 20 %");
    }
    // 3. Steady tone unchanged, silence silent, NaN safe
    {
        std::vector<float> in(N);
        for (int i = 0; i < N; i++) in[i] = 0.2f * std::sin(2 * 3.14159265f * 220.f * i / R);
        auto out = run(in, 480);
        const double g = db(rmsRange(out, R, N) / rmsRange(in, R, N));
        std::printf("steady tone gain %+.2f dB\n", g);
        require(std::fabs(g) < 0.3, "steady tone must be left alone (within 0.3 dB)");

        std::vector<float> sil(N, 0.f);
        auto ys = run(sil, 480);
        for (float v : ys) require(v == 0.f, "silence must stay exactly silent");

        std::vector<float> bad(N, 0.1f); bad[100] = NAN; bad[200] = INFINITY;
        auto yb = run(bad, 480);
        for (float v : yb) require(std::isfinite(v), "NaN and infinite input must give finite output");
    }
    // 4. Block-size invariance
    {
        std::vector<float> in(N);
        for (int i = 0; i < N; i++) { const double t = (double)i / R; in[i] = (float)(0.25 * (1 + 0.4 * std::sin(2 * M_PI * 5.0 * t)) * std::sin(2 * M_PI * 300.0 * t)); }
        auto one = run(in, N), many = run(in, 37);
        double worst = 0;
        for (int i = 0; i < N; i++) worst = std::max(worst, (double)std::fabs(one[i] - many[i]));
        std::printf("block-size max difference %.3g\n", worst);
        require(worst < 1e-6, "output must not depend on the block size");
    }
    std::printf("micintake: all checks passed\n");
    return 0;
}
