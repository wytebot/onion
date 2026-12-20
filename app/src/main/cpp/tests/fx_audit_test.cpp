// Host-side effect audit (not part of the Android build).
// g++ -O2 -std=c++17 -I.. fx_audit_test.cpp ../fx.cpp -o fx_audit && ./fx_audit
//
// For each effect in the catalogue (keys and presets from data/Effects.kt):
//   FAIL  output is non-finite, silent, or depends on how the audio is split into blocks
//         (live playback uses varying callback sizes, export uses fixed ones: they must match)
//   WARN  two presets of the same effect render identically, so one of the names does nothing
// Exit code 1 only on FAIL.
#include "fx.h"
#include <cmath>
#include <cstdio>
#include <string>
#include <vector>
using namespace onion;

namespace {
struct Effect { std::string key; std::vector<std::string> presets; };

// Mirrors data/Effects.kt. `pitch` is baked offline (vocal.cpp), not in FxChain, so it is excluded.
const std::vector<Effect> kEffects = {
    {"compressor", {"Vocal leveler", "Gentle", "Vocal", "Rap punch", "Heavy", "Massive"}},
    {"eq", {"Vocal clarity", "Brightness", "Mid-range scoop", "Low and high boost", "Deep & clear", "Telephone", "Behind you"}},
    {"echo", {"Right to left", "8th note bounce", "Resonant buzz", "Slinky", "Coin drop", "Slapback", "Dotted quarter", "Ping-pong", "Triplet bounce", "Quarter note", "Sixteenth note"}},
    {"reverb", {"Stereo width", "Large hall", "Small club", "Long and narrow", "Cathedral", "Medium room"}},
    {"bass", {"Warmth", "Deep bass", "Bass lift", "Massive deep"}},
    {"chorus", {"Subtle double", "Wide chorus", "Thick vocal"}},
    {"gate", {"Gentle", "Room noise", "Strong gate"}},
    {"deesser", {"Soft S control", "Strong S control", "Air control"}},
    {"saturation", {"Warm tape", "Tube colour", "Vintage drive"}},
    {"limiter", {"Transparent peak", "Loudness catch", "Firm ceiling"}},
    {"stereo", {"Natural width", "Wide vocal", "Narrow centre"}},
    {"highpass", {"Vocal rumble cut", "Plosive cleanup", "Thin radio"}},
    {"flanger", {"Classic sweep", "Jet plane", "Subtle width"}},
    {"phaser", {"Warm phase", "Deep sweep", "Vintage swirl"}},
    {"tremolo", {"Soft pulse", "Vintage tremolo", "Hard chop"}},
    {"bitcrusher", {"Lo-fi grit", "Arcade 8-bit", "Crunch"}},
    {"autopan", {"Smooth sweep", "Fast flutter", "Hard ping"}},
    {"ringRobot", {"Robot voice"}},
    {"ringBell", {"Metallic bell"}},
    {"ringTremor", {"Slow tremor"}},
    {"lofitape", {"Warm cassette", "Worn VHS", "Warped cassette"}},
    {"vinyl", {"Dusty record", "Heavy crackle", "Old 78"}},
    {"sweepLow", {"Low-pass sweep"}},
    {"sweepBand", {"Band-pass sweep"}},
    {"sweepTide", {"Slow tide"}},
    {"voiceHigh", {"Super high"}},
    {"voiceBaby", {"Baby voice"}},
    {"voiceBehind", {"Distant voice"}},
    {"exciter", {"Air lift", "Presence boost", "Crisp edge"}},
    {"transient", {"Punchy attack", "Tight decay", "Soft attack"}},
    {"autowah", {"Classic wah", "Quack", "Gentle swell"}},
    {"spring", {"Surf twang", "Dub tank", "Short spring"}},
    {"parallel", {"New York punch", "Heavy parallel", "Smooth glue"}},
    {"vocalDepth", {"Vocal depth", "Smooth lead", "Forward and warm"}},
};

const int kRate = 48000;
const int kFrames = kRate * 3;

// Stereo test material: a vocal-like harmonic tone with syllable-style gating, plus a noise burst.
// `gain` 0.3 peaks well below the limiter; a hot pass (gain 1.2) is needed to exercise the limiter at all.
std::vector<float> testSignal(double gain) {
    std::vector<float> x(2 * (size_t)kFrames);
    unsigned seed = 12345;
    for (int i = 0; i < kFrames; i++) {
        const double t = (double)i / kRate;
        const double env = 0.5 + 0.5 * std::sin(2 * M_PI * 3.0 * t);
        double s = 0;
        for (int h = 1; h <= 8; h++) s += std::sin(2 * M_PI * 190.0 * h * t) / h;
        seed = seed * 1664525u + 1013904223u;
        const double noise = ((seed >> 8) / 16777216.0 - 0.5) * (t > 1.5 && t < 1.7 ? 0.3 : 0.01);
        const float v = (float)(gain * env * s + noise);
        x[2 * i] = v; x[2 * i + 1] = 0.8f * v;
    }
    return x;
}

// Renders the signal through one effect in blocks of `block` frames, as the audio path does.
std::vector<float> render(const std::string& key, const std::string& preset, const std::vector<float>& in, int block) {
    FxChain chain(kRate);
    chain.set(key, true, 50, -1, preset);
    std::vector<float> out = in;
    int64_t pos = 0;
    while (pos < kFrames) {
        const int n = (int)std::min<int64_t>(block, kFrames - pos);
        chain.process(out.data() + 2 * pos, n);
        pos += n;
    }
    return out;
}

double maxAbsDiff(const std::vector<float>& a, const std::vector<float>& b) {
    double m = 0;
    for (size_t i = 0; i < a.size(); i++) m = std::max(m, (double)std::fabs(a[i] - b[i]));
    return m;
}
double rms(const std::vector<float>& a) {
    double e = 0;
    for (float v : a) e += (double)v * v;
    return std::sqrt(e / std::max<size_t>(1, a.size()));
}
}  // namespace

int main() {
    const std::vector<std::vector<float>> inputs = {testSignal(0.3), testSignal(1.2)};   // quiet and hot material
    int fails = 0, warns = 0, checked = 0;
    std::printf("%-12s %-22s %-8s %s\n", "effect", "preset", "status", "detail");
    for (const auto& e : kEffects) {
        if (!fxSupported(e.key)) { std::printf("%-12s %-22s FAIL   not supported by FxChain\n", e.key.c_str(), "-"); fails++; continue; }
        // renders[input][preset]
        std::vector<std::vector<std::vector<float>>> renders(inputs.size());
        for (const auto& p : e.presets) {
            checked++;
            for (size_t k = 0; k < inputs.size(); k++) {
                const auto& in = inputs[k];
                const auto whole = render(e.key, p, in, 4096);
                const auto small = render(e.key, p, in, 128);
                const auto odd = render(e.key, p, in, 37);
                bool finite = true;
                for (float v : whole) if (!std::isfinite(v)) { finite = false; break; }
                const double level = rms(whole);
                const double dBlock = std::max(maxAbsDiff(whole, small), maxAbsDiff(whole, odd));
                std::string status = "ok", detail;
                char buf[160];
                if (!finite) { status = "FAIL"; detail = "non-finite samples"; }
                else if (level < 1e-6) { status = "FAIL"; detail = "silent output"; }
                else if (dBlock > 1e-5) { status = "FAIL"; std::snprintf(buf, sizeof buf, "block-size dependent (max diff %.2e): live and export would differ", dBlock); detail = buf; }
                if (status == "FAIL") fails++;
                std::snprintf(buf, sizeof buf, "%s rms %.4f", k == 0 ? "quiet" : "hot", level);
                if (detail.empty()) detail = buf;
                std::printf("%-12s %-22s %-8s %s\n", e.key.c_str(), p.c_str(), status.c_str(), detail.c_str());
                renders[k].push_back(whole);
            }
        }
        // Preset distinctness: presets must sound different on at least one of the test signals.
        for (size_t a = 0; a < e.presets.size(); a++)
            for (size_t b = a + 1; b < e.presets.size(); b++) {
                bool same = true;
                for (size_t k = 0; k < inputs.size() && same; k++)
                    if (maxAbsDiff(renders[k][a], renders[k][b]) >= 1e-5) same = false;
                if (same) {
                    warns++;
                    std::printf("%-12s %-22s WARN     renders the same as \"%s\" on both test signals: the name has no effect of its own\n",
                                e.key.c_str(), e.presets[b].c_str(), e.presets[a].c_str());
                }
            }
    }
    std::printf("\n%d presets checked on 2 signals, %d FAIL, %d WARN (identical presets; review by ear)\n", checked, fails, warns);
    return fails ? 1 : 0;
}
