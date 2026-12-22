// StudioMic and the monitor level rider: voicing, transients, ceiling, block-size invariance.
#include "studiomic.h"
#include <cstdio>
#include <cstdlib>
#include <vector>
using namespace onion;
static const int R = 48000;
static void require(bool ok, const char* why) { if (!ok) { std::fprintf(stderr, "FAIL: %s\n", why); std::exit(1); } }
static std::vector<float> tone(float hz, float amp, int n) {
    std::vector<float> x(2 * n);
    for (int i = 0; i < n; i++) x[2 * i] = x[2 * i + 1] = amp * (float)std::sin(2 * M_PI * hz * i / R);
    return x;
}
static std::vector<float> run(std::vector<float> x, int block) {
    StudioMic m; m.prepare(R);
    const int n = (int)x.size() / 2;
    for (int p = 0; p < n; p += block) m.process(x.data() + 2 * p, std::min(block, n - p));
    return x;
}
static double rms(const std::vector<float>& x) { double s = 0; for (size_t i = x.size() / 2; i < x.size(); i++) s += (double)x[i] * x[i]; return std::sqrt(2 * s / x.size()); }
// Small-signal gain (below the compressor), relative to 800 Hz.
static double gainDb(float hz) { return 20 * std::log10(rms(run(tone(hz, .02f, R), 480)) / rms(tone(hz, .02f, R))); }
int main() {
    const double ref = gainDb(800), box = gainDb(380) - ref, body = gainDb(150) - ref, air = gainDb(11500) - ref, rumble = gainDb(30) - ref;
    std::printf("relative to 800 Hz: 30 Hz %.1f, 150 Hz %.1f, 380 Hz %.1f, 11.5 kHz %.1f dB\n", rumble, body, box, air);
    require(box < body - 2.5, "380 Hz stays well under the chest band");
    require(body > 2.5, "150 Hz body");
    require(air > .5, "11.5 kHz air");
    require(gainDb(2800) - ref > 1.0, "presence");
    require(rumble < -12, "rumble removed");
    // A burst after silence keeps its first milliseconds (18 ms attack).
    auto burst = tone(800, .5f, R / 5);
    const auto y = run(burst, 480);
    float early = 0, late = 0;
    for (int i = 0; i < 2 * 240; i++) early = std::max(early, std::fabs(y[i]));
    for (size_t i = y.size() - 960; i < y.size(); i++) late = std::max(late, std::fabs(y[i]));
    require(early > late * 1.15f, "transient preserved");
    auto hot = tone(150, 4.f, R); hot[100] = NAN;
    for (float v : run(hot, 480)) require(std::isfinite(v) && std::fabs(v) < 1.f, "finite and under full scale");
    const auto in = tone(523, .6f, R / 2);
    const auto a = run(in, 4096);
    for (int b : {37, 64, 128, 480}) require(run(in, b) == a, "block-size invariant");
    auto ride = [](float amp) { VocalRider r; r.prepare(R); std::vector<float> m(2 * R); for (int i = 0; i < 2 * R; i++) m[i] = amp * (float)std::sin(2 * M_PI * 220 * i / R); r.process(m.data(), 2 * R); double s = 0; for (int i = R; i < 2 * R; i++) s += (double)m[i] * m[i]; return std::sqrt(s / R) / (amp * std::sqrt(.5)); };
    require(20 * std::log10(ride(.05f)) > 9, "quiet voice lifted");
    require(std::fabs(20 * std::log10(ride(.001f))) < .5, "room noise not lifted");
    std::printf("studiomic: ALL PASS\n");
}
