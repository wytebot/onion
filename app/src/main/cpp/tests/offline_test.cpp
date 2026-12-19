// Host checks for OfflineRender: correct length, stems, determinism, and isolation from a live Mixer.
#include "../offline.h"
#include "../wav.h"
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <thread>
#include <vector>
using namespace onion;

static void require(bool ok, const char* why) { if (!ok) { std::fprintf(stderr, "FAIL: %s\n", why); std::exit(1); } }

static const int kRate = 48000;

static void writeTone(const std::string& path, double seconds, float freq, float amp) {
    WavWriter w; require(w.open(path, kRate, 2), "open test wav");
    const int64_t n = (int64_t)(seconds * kRate);
    std::vector<float> s(2 * 1024);
    int64_t done = 0;
    while (done < n) {
        const int32_t k = (int32_t)std::min<int64_t>(1024, n - done);
        for (int32_t i = 0; i < k; ++i) {
            const float v = amp * std::sin(2.0 * M_PI * freq * (double)(done + i) / kRate);
            s[2 * i] = v; s[2 * i + 1] = v;
        }
        require(w.writeFloat(s.data(), 2 * (size_t)k), "write test wav");
        done += k;
    }
    w.close();
}

static std::vector<char> readFile(const std::string& p) {
    std::FILE* f = std::fopen(p.c_str(), "rb"); require(f != nullptr, "read output");
    std::vector<char> b; char tmp[4096]; size_t r;
    while ((r = std::fread(tmp, 1, sizeof tmp, f)) > 0) b.insert(b.end(), tmp, tmp + r);
    std::fclose(f); return b;
}

static int peak(const std::string& wav) {
    MappedPcm mp; require(mapWavPcm16(wav, kRate, mp), "map output");
    int m = 0;
    for (int64_t i = 0; i < 2 * mp.frames; ++i) m = std::max(m, std::abs((int)mp.data[i]));
    return m;
}

// A live track built the way Engine::setTrack builds one, so the live mixer plays it.
static std::shared_ptr<Track> liveTrack(const std::string& id, const std::string& path) {
    auto t = std::make_shared<Track>();
    t->fx.reset(new FxChain(kRate)); t->id = id;
    MappedPcm mp; require(mapWavPcm16(path, kRate, mp), "map live");
    t->channels = mp.channels; t->frames = mp.frames; t->data = mp.data; t->map = std::move(mp.file);
    return t;
}

int main() {
    const std::string beat = "/tmp/onion_off_beat.wav", vox = "/tmp/onion_off_vox.wav";
    writeTone(beat, 2.0, 110.f, 0.5f);
    writeTone(vox, 1.0, 440.f, 0.4f);

    // 1. Length: the vocal is offset 500 ms, so the mix is 2.0 s (the beat) long.
    {
        OfflineRender r(kRate);
        require(r.setTrack("beat", beat, 1.f, 0.f, false, false, 0), "set beat");
        require(r.setTrack("vox", vox, 1.f, 0.f, false, false, 500), "set vox");
        const std::string out = "/tmp/onion_off_mix.wav";
        const double sec = r.renderMix(out);
        require(std::fabs(sec - 2.0) < 1e-6, "mix length should be 2.0 s");
        require(readFile(out).size() >= (size_t)(2.0 * kRate) * 4, "mix file holds every frame");
        require(peak(out) > 0, "mix is not silent");
    }

    // 2. Stems: a muted track renders silence, and its stem is the full mix length.
    {
        OfflineRender r(kRate);
        require(r.setTrack("beat", beat, 1.f, 0.f, false, false, 0), "set beat");
        require(r.setTrack("vox", vox, 1.f, 0.f, true, false, 0), "set muted vox");
        const std::string stem = "/tmp/onion_off_stem.wav";
        require(std::fabs(r.renderStem("vox", stem) - 2.0) < 1e-6, "stem keeps full mix length");
        require(peak(stem) == 0, "muted stem is silent");
        require(peak([&] { OfflineRender q(kRate); q.setTrack("beat", beat, 1.f, 0.f, false, false, 0); const std::string s2 = "/tmp/onion_off_beat_stem.wav"; q.renderStem("beat", s2); return s2; }()) > 0, "beat stem has audio");
    }

    // 3. Determinism with FX: two fresh renders of the same settings are byte-identical.
    {
        auto run = [&](const std::string& out) {
            OfflineRender r(kRate);
            require(r.setTrack("vox", vox, 1.f, 0.f, false, false, 0), "set vox");
            r.setFx("vox", "reverb", true, 60.f, -1.f, "");
            r.setFx("vox", "echo", true, 40.f, -1.f, "");
            require(r.renderMix(out) > 0, "fx render");
            return readFile(out);
        };
        require(run("/tmp/onion_off_fx_a.wav") == run("/tmp/onion_off_fx_b.wav"), "fx renders must be identical");
    }

    // 4. Isolation: a live mixer plays the same audio whether or not offline renders run alongside it.
    //    The control plays alone; the experiment runs an offline render on another thread while it plays.
    const int blocks = 200, block = 512;
    auto playLive = [&](Mixer& m, std::vector<float>& outBuf) {
        m.setRunning(true);
        std::vector<float> b(2 * block);
        for (int i = 0; i < blocks; ++i) { m.render(b.data(), block, nullptr); outBuf.insert(outBuf.end(), b.begin(), b.end()); }
    };
    std::vector<float> control, experiment;
    {
        Mixer m(kRate); m.setTrack(liveTrack("live", vox)); playLive(m, control);
    }
    {
        Mixer m(kRate); m.setTrack(liveTrack("live", vox));
        std::thread offline([&] {
            OfflineRender r(kRate);
            r.setTrack("beat", beat, 1.f, 0.f, false, false, 0);
            r.setTrack("vox", vox, 1.f, 0.f, false, false, 0);
            r.setFx("vox", "reverb", true, 80.f, -1.f, "");
            r.renderMix("/tmp/onion_off_concurrent.wav");
        });
        playLive(m, experiment);
        offline.join();
    }
    require(control.size() == experiment.size(), "live block count");
    require(control == experiment, "live playback must be bit-identical while an offline render runs");

    std::printf("PASS offline: length, stems, FX determinism, live isolation\n");
    return 0;
}
