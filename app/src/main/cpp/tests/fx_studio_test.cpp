// Host checks for the item 6 FX studio changes: tempo-synced echo, equal-power dry, stereo reverb tail, limiter
// lookahead, quiet-material compressor makeup, and silence-gated vinyl and tape beds.
#include "../fx.h"
#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <vector>
using namespace onion;

static void require(bool ok, const char* why) { if (!ok) { std::fprintf(stderr, "FAIL: %s\n", why); std::exit(1); } }
static constexpr double kPi = 3.14159265358979323846;
static const int kRate = 48000;

// Runs interleaved stereo through the chain in 256-frame blocks, as the audio thread would.
static void run(FxChain& fx, std::vector<float>& io) {
    const int32_t frames = (int32_t)(io.size() / 2);
    for (int32_t i = 0; i < frames; i += 256) fx.process(io.data() + 2 * (size_t)i, std::min<int32_t>(256, frames - i));
}
static double rms(const std::vector<float>& io, size_t a, size_t b, int ch) {
    double s = 0; for (size_t i = a; i < b; ++i) s += (double)io[2 * i + ch] * io[2 * i + ch];
    return std::sqrt(s / (double)(b - a));
}

int main() {
    // 1. BPM-synced echo: the first repeat lands on the delay the musical value gives at the project tempo.
    struct Case { const char* preset; double bpm; double beats; };
    const Case cases[] = {{"8th note bounce", 120, .5}, {"8th note bounce", 90, .5}, {"Dotted quarter", 120, 1.5}, {"Triplet bounce", 120, 2.0 / 3.0}};
    for (const Case& c : cases) {
        FxChain fx(kRate);
        fx.setTempo((float)c.bpm);
        fx.set("echo", true, 100, 100, c.preset);
        std::vector<float> io(2 * (size_t)kRate * 3, 0.f);   // 3 s
        std::vector<float> warm(2 * 24000, 0.f);              // let the effect's fade-in finish on silence
        run(fx, warm);
        const size_t at = 24000;
        io[2 * at] = io[2 * at + 1] = 1.f;                    // impulse, after the warm-up
        run(fx, io);
        size_t best = 0; float peak = 0;
        for (size_t i = at + 1000; i < io.size() / 2; ++i) if (std::fabs(io[2 * i]) > peak) { peak = std::fabs(io[2 * i]); best = i; }
        const double expect = c.beats * 60.0 / c.bpm * kRate;
        const double got = (double)(best - at);
        std::printf("1. %-16s at %3.0f BPM: first repeat at %.1f ms (expected %.1f ms)\n", c.preset, c.bpm, 1000.0 * got / kRate, 1000.0 * expect / kRate);
        require(std::fabs(got - expect) <= 3.0, "echo repeat must land on the tempo-synced time");
    }

    // 2. Equal-power dry: at half mix the dry sits at cos(45 deg), about -3 dB, not -6 dB.
    {
        FxChain fx(kRate);
        fx.setTempo(120);
        fx.set("echo", true, 100, 50, "8th note bounce");
        std::vector<float> warm(2 * 24000, 0.f);
        run(fx, warm);
        std::vector<float> io(2 * 512, 0.f);
        io[0] = io[1] = 1.f;
        run(fx, io);
        std::printf("2. echo dry at 50%% mix: %.4f (equal-power 0.7071; old linear 0.5)\n", io[0]);
        require(std::fabs(io[0] - 0.70711f) < 0.002f, "dry must follow an equal-power law at half mix");
    }

    // 3. Reverb keeps the stereo image: a left-only source leaves a left-leaning tail.
    {
        FxChain fx(kRate);
        fx.set("reverb", true, 60, 100, "Medium room");
        // Broadband noise, not a steady tone: a tone interferes with the comb bank at one frequency and says little about the image.
        std::vector<float> io(2 * (size_t)kRate * 2, 0.f);
        uint32_t seed = 1;
        for (int i = 0; i < kRate * 2; ++i) { seed = seed * 1664525u + 1013904223u; io[2 * (size_t)i] = 0.3f * ((float)(seed >> 8) / 8388608.f - 1.f); }
        run(fx, io);
        const double l = rms(io, kRate, 2 * (size_t)kRate, 0), r = rms(io, kRate, 2 * (size_t)kRate, 1);
        std::printf("3. reverb tail from a left-only source: L %.4f, R %.4f (L/R %.2f)\n", l, r, l / r);
        require(l > 1.3 * r, "reverb tail must keep the input's left-right image");
    }

    // 4. Limiter lookahead: a spike is already held down when it reaches the output, so the output never reaches full scale.
    {
        FxChain fx(kRate);
        fx.set("limiter", true, 0, -1, "");
        std::vector<float> warm(2 * 4096, 0.f);
        run(fx, warm);
        // A 5 ms full-scale transient (a hard consonant). Shorter than the 1 ms attack, a click cannot be held down in time.
        std::vector<float> io(2 * 1600, 0.f);
        for (int i = 0; i < 1600; ++i) { const float v = (i >= 500 && i < 740) ? 1.f : 0.5f; io[2 * (size_t)i] = io[2 * (size_t)i + 1] = v; }
        run(fx, io);
        // The output is 3 ms behind the input, so the transient (input 500-740) arrives at about 644-884.
        float peak = 0; for (int i = 480; i < 900; ++i) peak = std::max(peak, std::fabs(io[2 * (size_t)i]));
        std::printf("4. limiter with a full-scale spike: output peak %.3f (must stay below full scale)\n", peak);
        require(peak < 0.92f, "limiter lookahead must hold a spike below full scale");
    }

    // 5. Compressor makeup only while compressing: quiet material (-60 dBFS) must not be boosted.
    {
        FxChain fx(kRate);
        fx.set("compressor", true, 50, 100, "Vocal");
        std::vector<float> io(2 * (size_t)kRate, 0.f);
        for (int i = 0; i < kRate; ++i) io[2 * (size_t)i] = io[2 * (size_t)i + 1] = (float)(0.001 * std::sin(2 * kPi * 220.0 * i / kRate));
        const std::vector<float> in = io;
        run(fx, io);
        const double gainDb = 20 * std::log10(rms(io, 36000, 48000, 0) / rms(in, 36000, 48000, 0));
        std::printf("5. compressor on quiet material: %+.2f dB (old fixed makeup: about +2.5 dB)\n", gainDb);
        require(std::fabs(gainDb) < 0.5, "quiet material must not be boosted by compressor makeup");
    }

    // 6. Vinyl and lo-fi tape: the hiss and crackle beds stay silent over silence.
    for (const char* key : {"vinyl", "lofitape"}) {
        require(fxSupported(key), "effect key must be supported");
        FxChain fx(kRate);
        fx.set(key, true, 80, 100, "");
        std::vector<float> io(2 * (size_t)kRate, 0.f);
        run(fx, io);
        float worst = 0; for (float v : io) worst = std::max(worst, std::fabs(v));
        std::printf("6. %-9s over silence: peak %.6f\n", key, worst);
        require(worst < 1e-4f, "beds must not hiss or pop over silence");
    }

    std::puts("PASS fx studio: BPM-synced echo, equal-power dry, stereo reverb tail, limiter lookahead, compressor makeup, silent beds");
    return 0;
}
