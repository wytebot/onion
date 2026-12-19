#pragma once
// Offline vocal tools ported from audio.worker.ts / vocalPro.ts: auto-tune (YIN + PSOLA), in-key harmony voices, polish, constant pitch shift.
#include <string>
#include <vector>

namespace onion {
using Chan = std::vector<std::vector<float>>;

struct Audio { int rate = 48000; Chan ch; };
bool loadAudio(const std::string& path, Audio& out);                    // any WAV readWav accepts, at the file's own rate (1-2 channels)
bool saveAudio(const std::string& path, const Audio& a);                // PCM16 WAV

/** Thrown out of the long stages (spectral denoise, Auto Clean) when [vocalCancel] was set; unwinds before any output is written. */
struct VocalCancelled {};
void vocalCancel(bool on);                       // set/clear the flag the stages poll (about every 16 STFT frames)
bool vocalCancelled();
void vocalCheckCancel();                         // throws VocalCancelled if cancelled
void vocalProgressReset();                       // progress = unknown (-1) until a stage reports
float vocalProgress();                           // 0..1 of the running job, or -1 if the stage can't say
void vocalReportProgress(float frac);            // frac of the current window (see VocalProgressWindow)
/** Maps a stage's 0..1 onto [a,b] of the enclosing window while alive, so chained stages report one continuous 0..1. */
struct VocalProgressWindow { VocalProgressWindow(float a, float b); ~VocalProgressWindow(); float ob, os; };

Chan polishVocal(const Chan& in, int sr, float clean, float power, float width);
Chan denoiseVocal(const Chan& in, int sr, float strength);
// denoise.cpp: spectral denoise (STFT Wiener, noise profile from the quietest frames) and the automatic repair stages.
Chan spectralDenoise(const Chan& in, int sr, float strength);
Chan declipVocal(const Chan& in, int sr);
Chan repairVocal(const Chan& in, int sr, float amount);                 // plosive + breath control
Chan repairTakeChain(const Chan& in, int sr, float amount);             // de-clip, then plosive + breath control, in one float pass
Chan steadyLevel(const Chan& in, int sr, float amount);                 // slow level rider
Chan phoneVocal(const Chan& in, int sr, float amount);                  // phone-microphone correction EQ
Chan autoCleanChain(const Chan& in, int sr, float denoise, float phone, float loud);   // everything above in one float pass
/** Auto Clean followed by key-aware tuning without leaving float (tuneStrength 0..100 as autoTune takes it, retuneMs as autoTune). */
Chan autoCleanTuned(const Chan& in, int sr, float denoise, float phone, float loud, const std::string& key, const std::string& scale, float tuneStrength, float retuneMs);
Chan autoTune(const Chan& in, int sr, const std::string& key, const std::string& scale, float strength, float retuneMs);
/** One harmony voice. fixed=true moves every note by `fixedSemitones`; otherwise by `degrees` scale steps + `octaves` inside the key. Time-locked to the input. */
Chan harmonize(const Chan& in, int sr, const std::string& key, const std::string& scale, int degrees, int octaves, bool fixed, float fixedSemitones);
Chan resampleRate(const Chan& in, double rate);
Chan pitchShiftChan(const Chan& in, int sr, float semitones, bool align);

// exposed for tests
struct PitchResult { float hz; float confidence; };
PitchResult estimatePitch(const std::vector<float>& data, int sr, int start, int size);
// Low-pass then keep every `down`-th sample: the pitch search's decimation, exposed so its stopband can be tested.
std::vector<float> antiAliasDecimate(const std::vector<float>& data, int start, int n, int down);
}  // namespace onion
