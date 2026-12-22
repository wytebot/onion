// Beat key detection, and the background blend pulling a flat take onto the note.
#include "keydetect.h"
#include "livetune.h"
#include <cstdio>
#include <cstdlib>
using namespace onion;
static const int R = 48000;
static void require(bool ok, const char* why) { if (!ok) { std::fprintf(stderr, "FAIL: %s\n", why); std::exit(1); } }
static std::vector<int16_t> song(std::vector<std::vector<int>> chords) {
    std::vector<int16_t> out;
    for (auto& c : chords) for (int i = 0; i < 2 * R; ++i) { double v = 0; for (int m : c) for (int h = 1; h <= 2; ++h) v += std::sin(2 * M_PI * h * 440 * std::pow(2.0, (m - 69) / 12.0) * i / R) / h; out.push_back((int16_t)(v * 3000)); }
    return out;
}
static int key(const std::vector<std::vector<int>>& c) { auto s = song(c); return detectKey(s.data(), (int64_t)s.size(), 1, R); }
int main() {
    require(key({{48, 64, 67}, {53, 65, 69}, {55, 62, 71}, {48, 64, 72}}) == 0, "C major");
    require(key({{45, 60, 64}, {50, 62, 65}, {52, 64, 68}, {45, 60, 69}}) == 9 + 12, "A minor");
    require(key({{54, 69, 73}, {47, 62, 66}, {49, 65, 68}, {54, 69, 78}}) == 6 + 12, "F# minor");
    std::vector<int16_t> quiet(R * 4, 0); require(detectKey(quiet.data(), R * 4, 1, R) == -1, "silence has no key");
    // 40 cents flat A3, C major: the blend should remove most of the error.
    const float f = 220.f * std::pow(2.f, -.4f / 12.f);
    std::vector<float> x(R * 3); for (int i = 0; i < R * 3; ++i) x[i] = .4f * std::sin(2 * M_PI * f * i / R);
    LiveTune t(R); t.set(.65f, 0xAB5); t.process(x.data(), R * 3);
    int n = 0; double first = 0, last = 0;
    for (int i = R; i < R * 3 - 1; ++i) if (x[i] <= 0 && x[i + 1] > 0) { const double z = i + x[i] / (x[i] - x[i + 1]); if (!n) first = z; last = z; ++n; }
    const double cents = 1200 * std::log2((n - 1) * R / (last - first) / 220.0);
    std::printf("flat take after blend: %.1f cents from A\n", cents);
    require(std::fabs(cents) < 22, "blend pulls the note towards the key");
    std::puts("keyblend: ALL PASS");
}
