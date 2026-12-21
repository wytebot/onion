// Host test for the auto-level stage (loudness.h) and its place in the mixer.
// g++ -O2 -std=c++17 -I.. loudness_test.cpp ../mixer.cpp ../wav.cpp ../fx.cpp -o loudness && ./loudness
#include "loudness.h"
#include "mixer.h"
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <vector>
using namespace onion;
static void require(bool ok, const char* why) { if (!ok) { std::fprintf(stderr, "FAIL: %s\n", why); std::exit(1); } }
static const int R = 48000;

// Vocal-like take: phrases with gaps, harmonic tone, crest factor about 12 dB, peak set to `peakDb`.
static std::vector<int16_t> vocal(double peakDb, double seconds = 8) {
    const int64_t n = (int64_t)(R * seconds); std::vector<double> v(n); double pk = 1e-9; unsigned s = 5;
    for (int64_t i = 0; i < n; ++i) {
        const double t = (double)i / R, ph = std::fmod(t, 1.0), env = ph < 0.6 ? std::sin(M_PI * ph / 0.6) : 0.0;
        double x = 0; for (int h = 1; h <= 10; ++h) x += std::sin(2 * M_PI * 200.0 * h * t) / h;
        s = s * 1664525u + 1013904223u; const double nz = ((s >> 8) / 16777216.0 - .5) * 0.002;
        v[i] = env * x + nz; pk = std::max(pk, std::fabs(v[i]));
    }
    // a plosive-like single spike well above the rest: the percentile peak must ignore it
    v[R * 3 + 100] = pk * 1.6; pk *= 1.6;
    const double k = std::pow(10.0, peakDb / 20.0) * 32767.0 / pk;
    std::vector<int16_t> out(2 * (size_t)n);
    for (int64_t i = 0; i < n; ++i) out[2 * i] = out[2 * i + 1] = (int16_t)std::lround(v[i] * k);
    return out;
}
// Beat-like: kick + hat + bass, steady level
static std::vector<int16_t> beat(double peakDb, double seconds = 8) {
    const int64_t n = (int64_t)(R * seconds); std::vector<double> v(n); double pk = 1e-9; unsigned s = 9;
    for (int64_t i = 0; i < n; ++i) {
        const double t = (double)i / R, b = std::fmod(t, 0.5);
        double kick = b < 0.2 ? std::sin(2 * M_PI * (50 + 100 * std::exp(-30 * b)) * b) * std::exp(-9 * b) : 0;
        s = s * 1664525u + 1013904223u; const double nz = ((s >> 8) / 16777216.0 - .5);
        double hat = std::fmod(t + .25, .5) < .03 ? nz * .4 : 0;
        v[i] = kick + hat + 0.25 * std::sin(2 * M_PI * 55 * t); pk = std::max(pk, std::fabs(v[i]));
    }
    const double k = std::pow(10.0, peakDb / 20.0) * 32767.0 / pk;
    std::vector<int16_t> out(2 * (size_t)n);
    for (int64_t i = 0; i < n; ++i) out[2 * i] = out[2 * i + 1] = (int16_t)std::lround(v[i] * k);
    return out;
}
static double rmsDb(const std::vector<float>& x, size_t from, size_t to) {
    double e = 0; for (size_t i = from; i < to; ++i) e += (double)x[i] * x[i]; return 10 * std::log10(e / (double)(to - from) + 1e-12);
}
static std::shared_ptr<Track> mk(const char* id, std::vector<int16_t>& pcm, float targetDb) {
    auto t = std::make_shared<Track>(); t->id = id; t->data = pcm.data(); t->frames = (int64_t)pcm.size() / 2; t->channels = 2;
    t->autoGain.store(autoLevelGain(measurePcm16(t->data, t->frames, 2, R), targetDb)); return t;
}
static std::vector<float> renderMix(std::vector<std::shared_ptr<Track>> ts, int64_t frames, int block) {
    Mixer m(R); for (auto& t : ts) m.setTrack(t); m.setRunning(true);
    std::vector<float> out(2 * (size_t)frames), blk(2 * (size_t)block);
    for (int64_t d = 0; d < frames; d += block) { const int n = (int)std::min<int64_t>(block, frames - d); m.render(blk.data(), n, nullptr); std::copy(blk.begin(), blk.begin() + 2 * n, out.begin() + 2 * d); }
    return out;
}

int main() {
    // 1. Measurement: a -23 dBFS-ish quiet vocal reads quiet; its gaps do not drag the gated level down.
    auto quietV = vocal(-12.0);
    const Loudness lq = measurePcm16(quietV.data(), (int64_t)quietV.size() / 2, 2, R);
    std::printf("1. quiet vocal (peak -12 dB): gated RMS %.1f dBFS, p99.9 peak %.1f dBFS\n", lq.rmsDb, lq.peakDb);
    require(lq.valid && lq.rmsDb < -20 && lq.rmsDb > -40, "gated RMS of the quiet vocal is plausible");
    require(lq.peakDb < -12.0, "the single plosive spike must not set the peak (percentile)");
    // gate check: same take with an extra 20 s of silence appended measures the same
    auto padded = quietV; padded.resize(padded.size() + 2 * 20 * R, 0);
    const Loudness lp = measurePcm16(padded.data(), (int64_t)padded.size() / 2, 2, R);
    require(std::fabs(lp.rmsDb - lq.rmsDb) < 0.3, "silence must not change the gated level");
    // silence and bad input
    std::vector<int16_t> zeros(2 * R, 0);
    require(!measurePcm16(zeros.data(), R, 2, R).valid, "digital silence is not valid");
    require(autoLevelGain(measurePcm16(zeros.data(), R, 2, R), -14.f) == 1.f, "silence gets unity");
    require(!measurePcm16(nullptr, 100, 2, R).valid && !measurePcm16(zeros.data(), 0, 2, R).valid, "null and empty are safe");

    // 2. Lift: quiet vocal and quiet beat are brought up; never past the cap, the target or the peak ceiling.
    const float gv = autoLevelGain(lq, kVocalTargetDb);
    const double afterV = lq.rmsDb + 20 * std::log10(gv), afterPk = lq.peakDb + 20 * std::log10(gv);
    std::printf("2. quiet vocal lifted %.1f dB -> RMS %.1f dBFS, peak %.1f dBFS (target %.0f, ceiling %.1f)\n", 20 * std::log10(gv), afterV, afterPk, kVocalTargetDb, kPeakCeilingDb);
    require(gv > 1.5f, "a quiet vocal must be lifted clearly");
    require(afterV <= kVocalTargetDb + 0.1, "never lifted past the target");
    require(afterPk <= kPeakCeilingDb + kPeakSlackDb + 0.1, "never lifted past the peak ceiling");
    require(20 * std::log10(gv) <= kMaxBoostDb + 0.01, "boost cap");
    auto quietB = beat(-20.0);
    const Loudness lb = measurePcm16(quietB.data(), (int64_t)quietB.size() / 2, 2, R);
    const float gb = autoLevelGain(lb, kBeatTargetDb);
    std::printf("   quiet beat (peak -20 dB): RMS %.1f dBFS, lifted %.1f dB -> RMS %.1f dBFS\n", lb.rmsDb, 20 * std::log10(gb), lb.rmsDb + 20 * std::log10(gb));
    require(gb > 1.5f && lb.rmsDb + 20 * std::log10(gb) <= kBeatTargetDb + 0.1, "a quiet beat is lifted, not past its target");
    // very quiet: capped at kMaxBoostDb
    auto tiny = vocal(-30.0); const Loudness lt = measurePcm16(tiny.data(), (int64_t)tiny.size() / 2, 2, R);
    require(std::fabs(20 * std::log10(autoLevelGain(lt, kVocalTargetDb)) - kMaxBoostDb) < 0.01, "a very quiet take (-30 dB peak) is lifted by the cap exactly");

    // 3. A hot mastered beat is turned down, by no more than kMaxBeatCutDb; a loud voice never is.
    auto hotB = beat(-0.3); const Loudness lh = measurePcm16(hotB.data(), (int64_t)hotB.size() / 2, 2, R);
    const double cut = 20 * std::log10(autoLevelGain(lh, kBeatTargetDb));
    std::printf("3. hot beat (peak -0.3 dB): RMS %.1f dBFS -> %.1f dB\n", lh.rmsDb, cut);
    require(cut < -0.25 && cut >= -kMaxBeatCutDb - 0.01 && lh.rmsDb + cut >= kBeatTargetDb - 0.1, "a hot beat is cut towards its target");
    require(autoLevelGain(lh, kVocalTargetDb) >= 1.f, "a voice is never turned down");

    // 4. Mixer: the lift is applied once, under the fader, and mono/stereo give the same result.
    auto qv = vocal(-12.0); auto tq = mk("v", qv, kVocalTargetDb);
    auto base = std::make_shared<Track>(); base->id = "v0"; base->data = qv.data(); base->frames = (int64_t)qv.size() / 2; base->channels = 2;
    const int64_t F = R * 6;
    auto louder = renderMix({tq}, F, 480), plain = renderMix({base}, F, 480);
    const double dl = rmsDb(louder, 2 * R, 2 * (size_t)F) - rmsDb(plain, 2 * R, 2 * (size_t)F);
    std::printf("4. mixer: same vocal, with lift vs without = %+.1f dB (lift reported %+.1f dB)\n", dl, 20 * std::log10(tq->autoGain.load()));
    require(std::fabs(dl - 20 * std::log10(tq->autoGain.load())) < 0.6, "mixer applies exactly the measured lift");
    tq->volume = 0.5f; auto half = renderMix({tq}, F, 480);
    require(std::fabs((rmsDb(half, 2 * R, 2 * (size_t)F) - rmsDb(louder, 2 * R, 2 * (size_t)F)) + 6.02) < 0.6, "the fader still works on top of the lift (50% = -6 dB)");
    auto fresh1 = mk("v", qv, kVocalTargetDb), fresh2 = mk("v", qv, kVocalTargetDb);   // fader smoothing state lives on the track: compare fresh ones
    auto big = renderMix({fresh1}, F, 480), blk37 = renderMix({fresh2}, F, 37);
    double md = 0; for (size_t i = 0; i < big.size(); ++i) md = std::max(md, (double)std::fabs(big[i] - blk37[i]));
    require(md < 1e-5, "output must not depend on the callback block size");

    // 5. Vocal + beat together: both quiet recordings end up loud, the sum stays under full scale, vocal stays on top.
    auto qb2 = beat(-20.0, 8); auto tvb = mk("b", qb2, kBeatTargetDb), tvv = mk("v", qv, kVocalTargetDb);
    auto before = std::make_shared<Track>(); before->id = "b0"; before->data = qb2.data(); before->frames = (int64_t)qb2.size() / 2; before->channels = 2;
    auto mixOld = renderMix({base, before}, F, 480), mixNew = renderMix({tvv, tvb}, F, 480);
    double pkNew = 0; for (float v : mixNew) pkNew = std::max(pkNew, (double)std::fabs(v));
    const double rOld = rmsDb(mixOld, 2 * R, 2 * (size_t)F), rNew = rmsDb(mixNew, 2 * R, 2 * (size_t)F);
    auto vOnly = renderMix({tvv}, F, 480), bOnly = renderMix({tvb}, F, 480);
    std::printf("5. quiet vocal + quiet beat: mix RMS %.1f -> %.1f dBFS (peak %.3f)   vocal alone %.1f, beat alone %.1f dBFS\n", rOld, rNew, pkNew, rmsDb(vOnly, 2 * R, 2 * (size_t)F), rmsDb(bOnly, 2 * R, 2 * (size_t)F));
    require(rNew - rOld > 6.0, "a quiet vocal+beat mix must come out at least 6 dB louder");
    require(pkNew <= 1.0, "master must not clip");
    require(rmsDb(vOnly, 2 * R, 2 * (size_t)F) > rmsDb(bOnly, 2 * R, 2 * (size_t)F) - 1.0, "vocal is not buried under the beat");

    // 6. Loud vocal + hot beat: unchanged by the stage and still safe.
    auto hv = vocal(-0.5); auto hb = beat(-0.3);
    auto thv = mk("hv", hv, kVocalTargetDb), thb = mk("hb", hb, kBeatTargetDb);
    require(thv->autoGain.load() == 1.f && thb->autoGain.load() < 1.f, "loud voice left alone, hot beat turned down");
    auto hot = renderMix({thv, thb}, F, 480); double hp = 0; for (float v : hot) hp = std::max(hp, (double)std::fabs(v));
    require(hp <= 1.0 && std::isfinite(hp), "hot mix stays under full scale");
    std::printf("6. hot vocal + hot beat: safe, peak %.3f\n", hp);
    // 7. Quiet, dynamic raw vocal (high crest factor) still arrives near the vocal target.
    auto raw = vocal(-12.0);
    for (auto& x : raw) x = (int16_t)(x / 3);                                   // about -22 dB peak body
    for (int i = R / 2; i < (int)raw.size() / 2; i += R) for (int j = 0; j < 40; ++j) raw[2 * (i + j)] = raw[2 * (i + j) + 1] = 5800;   // consonant spikes, -15 dBFS
    auto traw = mk("raw", raw, kVocalTargetDb);
    auto rawOut = renderMix({traw}, F, 480);
    const double rawDb = rmsDb(rawOut, 2 * R, 2 * (size_t)F);
    const Loudness lr = measurePcm16(raw.data(), (int64_t)raw.size() / 2, 2, R);
    std::printf("7. raw vocal RMS %.1f, peak %.1f -> lifted %.1f dB (gain only, before gate effects on level: mix %.1f dBFS)\n", lr.rmsDb, lr.peakDb, 20 * std::log10(traw->autoGain.load()), rawDb);
    require(std::fabs(lr.rmsDb + 20 * std::log10(traw->autoGain.load()) - kVocalTargetDb) < 1.0, "a quiet dynamic vocal reaches about -14 dBFS");

    // 8. Mastered beat near -7 dBFS RMS against a -14 dBFS vocal: the voice stays clearly there, nothing clips.
    auto master = beat(-0.3);
    for (auto& x : master) x = (int16_t)std::lround(std::tanh(x / 32768.0 * 4.0) * 32000);   // squashed like a master
    auto lead = vocal(-2.0);
    auto tm = mk("m", master, kBeatTargetDb), tl = mk("l", lead, kVocalTargetDb);
    const Loudness lm = measurePcm16(master.data(), (int64_t)master.size() / 2, 2, R);
    auto duo = renderMix({tm, tl}, F, 480), vo = renderMix({tl}, F, 480), bo = renderMix({tm}, F, 480);
    double dp = 0; for (float v : duo) dp = std::max(dp, (double)std::fabs(v));
    const double vr = rmsDb(vo, 2 * R, 2 * (size_t)F), br = rmsDb(bo, 2 * R, 2 * (size_t)F);
    std::printf("8. master %.1f dBFS -> beat %.1f, vocal %.1f dBFS, mix peak %.3f\n", lm.rmsDb, br, vr, dp);
    require(lm.rmsDb > -9 && br < lm.rmsDb - 4, "the mastered beat is turned down");
    require(vr > br - 3 && dp < 1.0, "the vocal is not buried and nothing clips");

    std::printf("loudness tests: gated RMS, percentile peak, voice lift, beat trim, caps, fader on top, block-size invariance, vocal+beat mix PASS\n");
}
