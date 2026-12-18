#pragma once
// Offline vocal tools ported from audio.worker.ts / vocalPro.ts: auto-tune (YIN + PSOLA), in-key harmony voices, polish, constant pitch shift.
#include <string>
#include <vector>

namespace onion {
using Chan = std::vector<std::vector<float>>;

struct Audio { int rate = 48000; Chan ch; };
bool loadAudio(const std::string& path, Audio& out);                    // any WAV readWav accepts, at the file's own rate (1-2 channels)
bool saveAudio(const std::string& path, const Audio& a);                // PCM16 WAV

Chan polishVocal(const Chan& in, int sr, float clean, float power, float width);
Chan denoiseVocal(const Chan& in, int sr, float strength);
// denoise.cpp: spectral denoise (STFT Wiener, noise profile from the quietest frames) and the automatic repair stages.
Chan spectralDenoise(const Chan& in, int sr, float strength);
Chan declipVocal(const Chan& in, int sr);
Chan repairVocal(const Chan& in, int sr, float amount);                 // plosive + breath control
Chan steadyLevel(const Chan& in, int sr, float amount);                 // slow level rider
Chan phoneVocal(const Chan& in, int sr, float amount);                  // phone-microphone correction EQ
Chan autoCleanChain(const Chan& in, int sr, float denoise, float phone, float loud);   // everything above in one float pass
Chan autoTune(const Chan& in, int sr, const std::string& key, const std::string& scale, float strength, float retuneMs);
/** One harmony voice. fixed=true moves every note by `fixedSemitones`; otherwise by `degrees` scale steps + `octaves` inside the key. Time-locked to the input. */
Chan harmonize(const Chan& in, int sr, const std::string& key, const std::string& scale, int degrees, int octaves, bool fixed, float fixedSemitones);
Chan resampleRate(const Chan& in, double rate);
Chan pitchShiftChan(const Chan& in, int sr, float semitones, bool align);

// exposed for tests
struct PitchResult { float hz; float confidence; };
PitchResult estimatePitch(const std::vector<float>& data, int sr, int start, int size);
}  // namespace onion
