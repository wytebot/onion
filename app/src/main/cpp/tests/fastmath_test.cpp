#include "fastmath.h"
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstdlib>
using namespace onion;
static void require(bool ok, const char* why) { if (!ok) { std::fprintf(stderr, "FAIL: %s\n", why); std::exit(1); } }
int main() {
    // linToDb over -180 dB .. +40 dB, dbToLin over -120 .. +40 dB: worst error in dB.
    double worstLin = 0, worstDb = 0;
    for (double db = -180.0; db <= 40.0; db += 0.0137) {
        const float x = (float)std::pow(10.0, db / 20.0);
        const double e = std::fabs((double)fast::linToDb(x) - 20.0 * std::log10(std::max((double)x, 1e-9)));
        worstLin = std::max(worstLin, e);
    }
    for (double db = -120.0; db <= 40.0; db += 0.0137) {
        const double a = fast::dbToLin((float)db), b = std::pow(10.0, db / 20.0);
        worstDb = std::max(worstDb, std::fabs(20.0 * std::log10(a / b)));
    }
    std::printf("1. linToDb worst error %.5f dB, dbToLin worst error %.5f dB (limit 0.05)\n", worstLin, worstDb);
    require(worstLin < 0.05 && worstDb < 0.05, "fast dB conversions must stay within 0.05 dB");
    // Edge inputs stay finite: zero, denormal, huge, negative.
    const float edge[] = {0.f, 1e-45f, 1e-20f, 1e9f, -1.f, 1e38f};
    for (float v : edge) require(std::isfinite(fast::linToDb(v)), "linToDb must stay finite");
    const float dbEdge[] = {-1000.f, -200.f, 200.f, 1000.f, 0.f};
    for (float v : dbEdge) require(std::isfinite(fast::dbToLin(v)) && fast::dbToLin(v) >= 0.f, "dbToLin must stay finite and non-negative");
    require(std::fabs(fast::dbToLin(0.f) - 1.f) < 1e-3f && std::fabs(fast::linToDb(1.f)) < 0.01f, "0 dB maps to unity");
    std::printf("2. zero, denormal, huge, negative and extreme-dB inputs stay finite\n");
    // Speed (informational; machines differ).
    volatile float sink = 0; const int N = 5000000;
    auto t0 = std::chrono::steady_clock::now();
    for (int i = 0; i < N; i++) { float x = 1e-4f + (float)(i & 1023) * 1e-3f; sink = sink + 20.f * std::log10(x) + std::pow(10.f, -x / 20.f); }
    auto t1 = std::chrono::steady_clock::now();
    for (int i = 0; i < N; i++) { float x = 1e-4f + (float)(i & 1023) * 1e-3f; sink = sink + fast::linToDb(x) + fast::dbToLin(-x); }
    auto t2 = std::chrono::steady_clock::now();
    const double a = std::chrono::duration<double, std::nano>(t1 - t0).count() / N, b = std::chrono::duration<double, std::nano>(t2 - t1).count() / N;
    std::printf("3. log10+pow %.1f ns vs fast pair %.1f ns per sample on this PC (%.1fx)\n", a, b, a / std::max(b, 0.01));
    std::printf("PASS fastmath: within 0.05 dB, finite at the edges\n");
    return 0;
}
