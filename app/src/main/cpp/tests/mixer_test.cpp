#include "mixer.h"
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <vector>
using namespace onion;
static void require(bool ok, const char* why) { if (!ok) { std::fprintf(stderr, "FAIL: %s\n", why); std::exit(1); } }
static std::shared_ptr<Track> track(const char* id, std::vector<int16_t>& pcm, float vol=1.f, float pan=0.f) {
    auto t=std::make_shared<Track>(); t->id=id; t->data=pcm.data(); t->frames=(int64_t)pcm.size()/2; t->channels=2; t->volume=vol; t->pan=pan; return t;
}
static float first(Mixer& m) { float out[16]{}; m.setRunning(true); m.render(out, 8, nullptr); return out[0]; }
int main() {
    std::vector<int16_t> pcm(16, 10000);
    Mixer center(48000); center.setTrack(track("c",pcm));
    float c=first(center);
    require(std::fabs(c - 10000.f/32768.f) < .0001f, "centre pan must preserve unity gain");
    std::vector<int16_t> leftPcm(16,10000);
    Mixer left(48000); left.setTrack(track("l",leftPcm,1.f,-1.f)); float l=first(left);
    require(std::fabs(l - 10000.f/32768.f*1.41421356f) < .0001f, "hard-left equal-power pan gain");
    std::vector<int16_t> rightPcm(16,10000);
    Mixer right(48000); right.setTrack(track("r",rightPcm,1.f,1.f)); float r=first(right);
    require(std::fabs(r) < .00001f, "hard-right must mute left channel");
    std::vector<int16_t> zeroPcm(16,10000);
    Mixer zero(48000); zero.setTrack(track("z",zeroPcm,0.f,0.f)); require(std::fabs(first(zero)) < .000001f, "zero volume must be silent");
    // A quiet source keeps the master limiter (knee about -0.45 dBFS) out of the way, so the gain is exact.
    std::vector<int16_t> hotPcm(16,1000);
    Mixer hot(48000); hot.setTrack(track("h",hotPcm,kFaderMaxLinear,0.f)); float h=first(hot);
    require(std::fabs(h - 1000.f/32768.f*kFaderMaxLinear) < .0002f, "+18 dB fader gain");
    // The gain request above +18 dB is clamped to kTrackGainMaxLinear (+36 dB). A quiet source keeps the master limiter out of the way
    // (its knee is about -0.45 dBFS), so the output shows the clamped gain exactly.
    std::vector<int16_t> overPcm(16,100);
    Mixer over(48000); over.setTrack(track("o",overPcm,100.f,0.f)); float ov=first(over);
    require(std::fabs(ov - 100.f/32768.f*kTrackGainMaxLinear) < .0002f, "a track gain above +36 dB (layer fader x clip volume) is clamped to +36 dB");
    // A loud source pushed through the same clamped gain is limited, never allowed past full scale.
    std::vector<int16_t> loudPcm(16,10000);
    Mixer loud(48000); loud.setTrack(track("l2",loudPcm,100.f,0.f)); float lo=first(loud);
    require(std::fabs(lo) <= 1.f, "a hot track is held inside full scale by the master limiter");
    std::vector<int16_t> stackPcm(16,100);
    Mixer stack(48000); stack.setTrack(track("s",stackPcm,kFaderMaxLinear*kFaderMaxLinear,0.f)); float sk=first(stack);
    require(std::fabs(sk - 100.f/32768.f*kFaderMaxLinear*kFaderMaxLinear) < .0002f, "layer +18 dB and clip +18 dB stack to +36 dB");
    std::vector<int16_t> a(16,10000), b(16,10000);
    Mixer solo(48000); auto ta=track("a",a); auto tb=track("b",b); tb->solo=true; solo.setTrack(ta); solo.setTrack(tb);
    require(std::fabs(first(solo)-10000.f/32768.f) < .0001f, "solo must exclude non-solo tracks");
    solo.removeTrack("b"); require(solo.snapshot().size()==1, "published snapshot after remove");
    // Fader change: the mix runs 5 ms ahead of the output, so the change lands about 5 ms later. It must ramp
    // without a step and end in silence. A pure tone is used, not DC: a DC blocker would ring at a level step.
    std::vector<int16_t> rampPcm(2 * 8192);
    for (size_t i = 0; i < rampPcm.size() / 2; ++i) rampPcm[2 * i] = rampPcm[2 * i + 1] = (int16_t)std::lround(8000.0 * std::sin(2.0 * M_PI * 1000.0 * (double)i / 48000.0));
    auto rampTrack = track("ramp", rampPcm); Mixer ramp(48000); ramp.setTrack(rampTrack);
    ramp.setRunning(true);
    std::vector<float> seq; float blk[16];
    for (int b = 0; b < 60; ++b) { if (b == 2) rampTrack->volume = 0.f; ramp.render(blk, 8, nullptr); for (int i = 0; i < 8; ++i) seq.push_back(blk[2 * i]); }
    float maxStep = 0.f; for (size_t i = 1; i < seq.size(); ++i) maxStep = std::max(maxStep, std::fabs(seq[i] - seq[i - 1]));
    require(maxStep < 0.1f, "fader change must not step");
    float before = 0.f; for (size_t i = 0; i < 200; ++i) before = std::max(before, std::fabs(seq[i]));
    require(before > 0.1f, "tone must be audible before the fader change");
    float tailPeak = 0.f; for (size_t i = seq.size() - 64; i < seq.size(); ++i) tailPeak = std::max(tailPeak, std::fabs(seq[i]));
    require(tailPeak < 0.01f, "fader at zero must settle to near silence (DC blocker tail after a cut mid-cycle)");
    std::vector<int16_t> loudA(16,30000), loudB(16,30000); Mixer safety(48000);
    safety.setTrack(track("la",loudA)); safety.setTrack(track("lb",loudB)); float safe[16]{};
    safety.setRunning(true); safety.render(safe,8,nullptr);
    for (float v : safe) require(std::isfinite(v) && std::fabs(v) <= 1.f, "master safety stage must prevent digital over-range");
    require(safe[0] > .95f && safe[0] < 1.f, "master over should use a soft knee, not a hard clamp");
    // DC blocker: a constant offset is removed once the filter settles.
    std::vector<int16_t> dcPcm(2 * 48000, 6554);            // 0.2 of full scale, constant
    auto dcTrack = track("dc", dcPcm); Mixer dc(48000); dc.setTrack(dcTrack); dc.setRunning(true);
    float dcOut[2 * 512]; float dcTail = 0.f;
    for (int b = 0; b < 80; ++b) { dc.render(dcOut, 512, nullptr); if (b == 79) for (int i = 0; i < 512; ++i) dcTail = std::max(dcTail, std::fabs(dcOut[2 * i])); }
    require(dcTail < 0.002f, "DC blocker must remove a constant offset");

    // Lookahead master limiter: a hot kick over a quiet tone must not reach full scale, and the quiet tone between
    // kicks must come through at its own level.
    const int N = 96000;   // 2 s
    std::vector<int16_t> kickPcm(2 * N, 0), tonePcm(2 * N, 0);
    for (int i = 0; i < N; ++i) {
        const int ph = i % 24000;   // a kick every half second: a 40 ms 60 Hz burst
        const float kick = ph < 1920 ? 0.99f * (float)std::sin(2.0 * M_PI * 60.0 * ph / 48000.0) : 0.f;   // 40 ms, 2.4 cycles
        const float tone = 0.10f * (float)std::sin(2.0 * M_PI * 220.0 * i / 48000.0);   // quiet against the kick
        kickPcm[2 * i] = kickPcm[2 * i + 1] = (int16_t)std::lround(kick * 32767.f);
        tonePcm[2 * i] = tonePcm[2 * i + 1] = (int16_t)std::lround(tone * 32767.f);
    }
    auto kt = track("kick", kickPcm); auto tt = track("tone", tonePcm);
    Mixer limit(48000); limit.setTrack(kt); limit.setTrack(tt); limit.setRunning(true);
    std::vector<float> o(2 * (size_t)N); float hb[2 * 480];
    for (int b = 0; b < N / 480; ++b) { limit.render(hb, 480, nullptr); std::copy(hb, hb + 960, o.begin() + (size_t)b * 960); }
    float peakAll = 0.f; for (int i = 0; i < N; ++i) peakAll = std::max(peakAll, std::fabs(o[2 * (size_t)i]));
    float hotIn = 0.f; for (int i = 0; i < N; ++i) hotIn = std::max(hotIn, std::fabs((kickPcm[2 * (size_t)i] + tonePcm[2 * (size_t)i]) / 32768.f));
    require(hotIn > 1.0f, "test input must actually exceed full scale, or the limiter is not exercised");
    require(peakAll < 0.995f, "limiter must keep hot material below full scale (no hard clipping)");
    for (int seg = 0; seg < 4; ++seg) {   // windows 300 ms after each kick, once the release has recovered
        const int start = seg * 24000 + 14400, end = start + 4800;
        float outPeak = 0.f, inPeak = 0.f;
        for (int i = start; i < end; ++i) {
            outPeak = std::max(outPeak, std::fabs(o[2 * (size_t)i]));
            inPeak = std::max(inPeak, std::fabs(tonePcm[2 * (size_t)i] / 32768.f));
        }
        require(std::fabs(outPeak - inPeak) / inPeak < 0.02f, "quiet tone between kicks must pass at unity");
    }
    std::puts("mixer tests: centre/equal-power pan, hard pan, -inf..+18 dB gain, solo, snapshots, fader ramp, DC blocker, lookahead limiter PASS");
    return 0;
}
