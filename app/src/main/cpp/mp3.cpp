#include "mp3.h"
#include "wav.h"

#include <algorithm>
#include <cstdio>
#include <vector>

#ifdef ONION_HAVE_LAME
#include "lame.h"
#endif

namespace onion {

bool mp3Available() {
#ifdef ONION_HAVE_LAME
    return true;
#else
    return false;
#endif
}

bool encodeMp3(const std::string& srcWav, const std::string& dstMp3, int kbps) {
#ifndef ONION_HAVE_LAME
    (void)srcWav; (void)dstMp3; (void)kbps;
    return false;
#else
    WavInfo wi;
    // Our renders are 16-bit PCM WAV. Anything else is refused rather than guessed at.
    if (!probeWav(srcWav, wi) || wi.bits != 16 || wi.tag != 1 || wi.channels < 1 || wi.channels > 2) return false;
    if (kbps != 128 && kbps != 192 && kbps != 256 && kbps != 320) kbps = 192;

    FILE* in = fopen(srcWav.c_str(), "rb");
    if (!in) return false;
    const std::string tmp = dstMp3 + ".tmp";
    FILE* out = fopen(tmp.c_str(), "wb");
    if (!out) { fclose(in); return false; }

    lame_t gfp = lame_init();
    bool ok = gfp != nullptr;
    if (ok) {
        lame_set_in_samplerate(gfp, wi.rate);
        lame_set_num_channels(gfp, wi.channels);
        lame_set_brate(gfp, kbps);
        lame_set_mode(gfp, wi.channels == 1 ? MONO : JOINT_STEREO);
        lame_set_quality(gfp, 2);   // high quality; slower than 5, fine for an offline export
        ok = lame_init_params(gfp) >= 0;
    }

    const size_t frameChunk = 4096;
    std::vector<int16_t> pcm(frameChunk * wi.channels);
    std::vector<unsigned char> mp3buf(static_cast<size_t>(1.25 * frameChunk) + 7200);
    int64_t remaining = wi.dataBytes / (2 * wi.channels) * (2 * wi.channels);  // whole frames only

    if (ok) ok = fseek(in, static_cast<long>(wi.dataOffset), SEEK_SET) == 0;
    while (ok && remaining > 0) {
        const size_t want = static_cast<size_t>(std::min<int64_t>(remaining, static_cast<int64_t>(pcm.size() * 2)));
        const size_t got = fread(pcm.data(), 1, want, in);
        if (got == 0) break;
        const int frames = static_cast<int>(got / (2 * wi.channels));
        const int n = lame_encode_buffer_interleaved(gfp, pcm.data(), frames, mp3buf.data(), static_cast<int>(mp3buf.size()));
        if (n < 0) { ok = false; break; }
        if (n > 0 && fwrite(mp3buf.data(), 1, static_cast<size_t>(n), out) != static_cast<size_t>(n)) { ok = false; break; }
        remaining -= static_cast<int64_t>(got);
    }
    if (ok) {
        const int n = lame_encode_flush(gfp, mp3buf.data(), static_cast<int>(mp3buf.size()));
        ok = n >= 0 && (n == 0 || fwrite(mp3buf.data(), 1, static_cast<size_t>(n), out) == static_cast<size_t>(n));
    }

    if (gfp) lame_close(gfp);
    fclose(in);
    const bool closed = fclose(out) == 0;
    if (!ok || !closed || std::rename(tmp.c_str(), dstMp3.c_str()) != 0) { std::remove(tmp.c_str()); std::remove(dstMp3.c_str()); return false; }
    return true;
#endif
}

}  // namespace onion
