// Host checks for the resampler (wav.cpp: readWav and mapWavPcm16), the pitch-search decimation and resampleRate (vocal.cpp).
// Each check prints the measured value, and the old method's value where that makes the change visible.
#include "../wav.h"
#include "../vocal.h"
#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <vector>
using namespace onion;

static void require(bool ok, const char* why) { if (!ok) { std::fprintf(stderr, "FAIL: %s\n", why); std::exit(1); } }
static constexpr double kPi = 3.14159265358979323846;

static void writeSine(const std::string& path, int rate, int channels, int64_t frames, double freqHz, double amp) {
    std::vector<int16_t> s((size_t)frames * channels);
    for (int64_t i = 0; i < frames; ++i) {
        const double v = freqHz == 0 ? amp : amp * std::sin(2 * kPi * freqHz * (double)i / rate);
        for (int c = 0; c < channels; ++c) s[(size_t)i * channels + c] = (int16_t)std::lround(std::max(-1.0, std::min(1.0, v)) * 32767.0);
    }
    require(writePcm16Wav(path, rate, channels, s.data(), frames), "write test wav");
}

static std::vector<float> left(const Pcm& p) {
    std::vector<float> x; x.reserve((size_t)p.frames);
    for (int64_t i = 0; i < p.frames; ++i) x.push_back(p.samples[(size_t)i * p.channels] / 32768.f);
    return x;
}
static double rmsOf(const std::vector<float>& x, size_t a, size_t b) {
    double s = 0; for (size_t i = a; i < b; ++i) s += (double)x[i] * x[i];
    return std::sqrt(s / (double)(b - a));
}
static double peakOf(const std::vector<float>& x, size_t a, size_t b) {
    double m = 0; for (size_t i = a; i < b; ++i) m = std::max(m, std::fabs((double)x[i])); return m;
}

int main() {
    const std::string dir = "/tmp";

    // 1. DC unity: a constant stays constant, to within the dither (+-1 LSB) plus rounding.
    {
        const std::string src = dir + "/rs_dc.wav";
        writeSine(src, 48000, 2, 20000, 0, 0.5);
        Pcm p; require(readWav(src, 32000, p), "readWav dc");
        require(p.frames == 13333, "48k->32k frame count");
        int worst = 0;
        for (int16_t s : p.samples) worst = std::max(worst, std::abs((int)s - 16384));
        std::printf("1. DC 0.5 through 48k->32k: worst deviation %d LSB\n", worst);
        require(worst <= 2, "DC must pass at unity gain");
    }

    // 2. Passband: a 1 kHz tone keeps its level.
    {
        const std::string src = dir + "/rs_pass.wav";
        writeSine(src, 48000, 2, 48000, 1000.0, 0.5);
        Pcm p; require(readWav(src, 32000, p), "readWav pass");
        const auto x = left(p);
        const double pk = peakOf(x, 2000, 10000);
        std::printf("2. 1 kHz (0.5 peak) at 32 kHz: measured peak %.5f (error %.3f%%)\n", pk, 100.0 * std::fabs(pk - 0.5) / 0.5);
        require(std::fabs(pk - 0.5) / 0.5 < 0.005, "passband must be flat within 0.5%");
    }

    // 3. Stopband: a 22 kHz tone (above the 16 kHz Nyquist of 32 kHz) must not fold back down.
    {
        const std::string src = dir + "/rs_stop.wav";
        writeSine(src, 48000, 2, 48000, 22000.0, 0.5);
        Pcm p; require(readWav(src, 32000, p), "readWav stop");
        const auto x = left(p);
        const double r = rmsOf(x, 2000, 10000);
        // The old converter linearly interpolated, which folds 22 kHz down to 10 kHz with little attenuation.
        std::vector<float> lin; for (int64_t i = 0; i < 13333; ++i) {
            const double pos = i * 1.5; const int64_t i0 = (int64_t)pos; const double f = pos - i0;
            const double a = 0.5 * std::sin(2 * kPi * 22000.0 * i0 / 48000.0), b = 0.5 * std::sin(2 * kPi * 22000.0 * (i0 + 1) / 48000.0);
            lin.push_back((float)(a + (b - a) * f));
        }
        const double rOld = rmsOf(lin, 2000, 10000);
        std::printf("3. 22 kHz tone at 32 kHz: residual %.1f dB (old linear interpolation: %.1f dB)\n",
                    20 * std::log10(r / (0.5 / std::sqrt(2.0))), 20 * std::log10(rOld / (0.5 / std::sqrt(2.0))));
        require(r < 0.5 / std::sqrt(2.0) * 0.001, "stopband must be at least 60 dB down");
    }

    // 4. Streaming: a file longer than the 4096-frame read chunk has no seams where chunks join.
    {
        const std::string src = dir + "/rs_long.wav";
        const int64_t frames = 200000;
        writeSine(src, 48000, 2, frames, 1000.0, 0.5);
        Pcm p; require(readWav(src, 32000, p), "readWav long");
        const auto x = left(p);
        double worst = 0;
        for (size_t j = 3000; j + 3000 < x.size(); ++j) worst = std::max(worst, std::fabs(x[j] - 0.5 * std::sin(2 * kPi * 1000.0 * (double)j / 32000.0)));
        std::printf("4. %lld-frame file, streamed in chunks: worst error vs ideal sine %.5f\n", (long long)frames, worst);
        require(worst < 0.002, "chunked conversion must match a continuous one");
    }

    // 5. Cache: mapWavPcm16 converts once into the v2 cache file and maps it.
    {
        const std::string src = dir + "/rs_cache_441.wav";
        writeSine(src, 44100, 2, 44100, 440.0, 0.3);
        MappedPcm mp; require(mapWavPcm16(src, 48000, mp), "map 44.1k source");
        require(mp.frames == 48000, "44.1k->48k frame count");
        require(peakOf(std::vector<float>(mp.data, mp.data + 2 * 4000), 0, 4000) > 0.0, "cache holds audio");
        FILE* f = fopen((src + ".r48000.v2.cache.wav").c_str(), "rb");
        require(f != nullptr, "v2 cache file must exist");
        fclose(f);
        std::printf("5. 44.1 kHz source mapped at 48 kHz: %lld frames, cached as .r48000.v2.cache.wav\n", (long long)mp.frames);
    }

    // 6. Pitch-search decimation: a 15 kHz tone must not fold into the 12 kHz pitch analysis; a 220 Hz tone must pass.
    {
        const int down = 4, n = 4000, start = 2000;
        std::vector<float> hi(start + n * down + 2000), lo(start + n * down + 2000);
        for (size_t i = 0; i < hi.size(); ++i) { hi[i] = (float)std::sin(2 * kPi * 15000.0 * i / 48000.0); lo[i] = (float)std::sin(2 * kPi * 220.0 * i / 48000.0); }
        const auto xh = antiAliasDecimate(hi, start, n, down);
        const auto xl = antiAliasDecimate(lo, start, n, down);
        const double rh = rmsOf(xh, 500, 3500), rl = rmsOf(xl, 500, 3500);
        // Old method: a 4-sample average of the input.
        std::vector<float> box((size_t)n);
        for (int i = 0; i < n; ++i) { double s = 0; for (int j = 0; j < down; ++j) s += hi[(size_t)(start + i * down + j)]; box[(size_t)i] = (float)(s / down); }
        const double rb = rmsOf(box, 500, 3500);
        std::printf("6. 15 kHz leakage into the pitch analysis: %.4f%% (old 4-sample average: %.1f%%); 220 Hz passband %.3f\n",
                    100 * rh / (1 / std::sqrt(2.0)), 100 * rb / (1 / std::sqrt(2.0)), rl / (1 / std::sqrt(2.0)));
        require(rh / (1 / std::sqrt(2.0)) < 0.01, "15 kHz must be attenuated before decimation");
        require(std::fabs(rl / (1 / std::sqrt(2.0)) - 1.0) < 0.01, "220 Hz must pass decimation");
    }

    // 7. resampleRate (speed-up) low-passes first: input at 0.4 cycles/sample is above the new Nyquist at rate 2.
    {
        const int n = 4000;
        std::vector<float> hi(n), lo(n);
        for (int i = 0; i < n; ++i) { hi[(size_t)i] = (float)std::sin(2 * kPi * 0.4 * i); lo[(size_t)i] = (float)std::sin(2 * kPi * 0.1 * i); }
        const Chan outHi = resampleRate({hi}, 2.0), outLo = resampleRate({lo}, 2.0);
        const double rh = rmsOf(outHi[0], 200, 1800), rl = rmsOf(outLo[0], 200, 1800);
        std::printf("7. resampleRate x2: 0.4 cycles/sample residual %.3f%%, 0.1 cycles/sample gain %.4f\n",
                    100 * rh / (1 / std::sqrt(2.0)), rl / (1 / std::sqrt(2.0)));
        require(rh / (1 / std::sqrt(2.0)) < 0.01, "speed-up must remove content above the new Nyquist");
        require(std::fabs(rl / (1 / std::sqrt(2.0)) - 1.0) < 0.03, "in-band content must pass a speed-up");
    }

    std::puts("PASS resampler: DC unity, passband, 60 dB stopband, chunk seams, v2 cache; decimation and resampleRate anti-aliasing");
    return 0;
}
