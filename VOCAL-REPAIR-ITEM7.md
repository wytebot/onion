# Spectral denoise and vocal repair robustness (audit item 7)

Files: `cpp/denoise.cpp`, `cpp/vocal.cpp`, `cpp/vocal.h`, `cpp/jni.cpp`, `NativeBridge.kt`, `OnionViewModel.kt`, `cpp/tests/denoise_robust_test.cpp`.
Items 8 onward are not touched.

## Denoise (`denoiseLinked`, replaces `denoiseOne`)

- **Gap detection.** A take only gets the "quietest frames are noise" profile if it has a real gap: at least 12 floor-level frames, at least 6 in a row (about 65 ms), and a step of more than ~10 dB up to speech level. Only frames within ~6 dB of the floor are used, so a few quiet speech frames cannot leak into the profile.
- **Continuous takes (no gap).** The profile becomes a minimum-statistics floor (per-bin minimum of smoothed power over ~3 s, bias corrected), then a lower envelope across about +/-300 Hz, because a steady harmonic never leaves its bin and a per-bin time minimum alone reads it as noise. Adaptive gap tracking is off and strength is capped at 0.4 (floor about -17 dB), so an uncertain profile can only ever do a gentle clean-up.
- **Stereo.** All channels are analysed in lockstep and share one Wiener gain per bin (channel-mean power against channel-mean noise). The L/R balance and pan image no longer drift or bubble.
- Digital silence and inputs shorter than two FFT frames come back untouched.

## Repair (`repairInPlace`)

Breath reduction now judges the whole stretch, not single frames: very bright frames (HF share >= 0.72) are fricatives and are never touched; a run must last >= 100 ms; run ends within ~80 ms of speech or a fricative are trimmed by 60 ms; depth ramps in with run length. Soft s / f / t stay at 0.0 dB, a 380 ms breath still drops about 6.6 dB.

## No 16-bit round trips

| App action | Before | Now |
|---|---|---|
| Repair Take | op 7 -> stage .wav (PCM16) -> op 8 | op 12, one float pass |
| Auto Clean | op 11 -> stage .wav (PCM16) -> op 1 | op 13, one float pass |

The only PCM16 write left is the final file. `repairTakeChain` and `autoCleanTuned` are bit-identical to chaining the float stages (asserted).

## Fixed on the way: Auto Clean's tuning step was a no-op

`autoTune` takes strength on a 0..100 scale (it divides by 100). Auto Clean passed `.88f`, i.e. 0.88%, which falls under the "nothing to correct" early return, so Auto Clean never actually tuned. Op 13 is called with 88 (`AUTO_CLEAN_TUNE_STRENGTH`). This audibly changes Auto Clean output: it now retunes toward the project key. Set the constant to 0 to restore the old behaviour.
**Not changed:** `autoKeyCorrect` passes `1f` (1%) the same way, so Auto Key Corrector is also effectively a no-op. It is outside item 7; it likely wants `100f`.

## Measured (host test, synthetic voice + white noise, 48 kHz)

| Case | Before | After |
|---|---|---|
| Continuous take, steady voice, no gap (input 20.5 dB SNR vs clean) | 0.6 dB, level -23.6 dB | 24.3 dB, level -0.25 dB |
| Continuous take, 4 Hz vibrato | 0.7 dB, level -20.7 dB | 27.8 dB, level -0.15 dB |
| Continuous take, 25 Hz vibrato | 1.5 dB, level -14.2 dB | 19.0 dB, level -0.43 dB |
| Take with gaps: noise between phrases (`denoise_test`) | 22.3 dB down | 22.3 dB down (unchanged) |
| Stereo L/R balance (true 6.02 dB), voice-gain mismatch L vs R | 6.76 dB, 0.053 (per-channel gains) | 6.00 dB, 0.001 |
| Soft "s" / "t" / short "f" under breath reduction | -4.9 / -4.5 / not measured | 0.0 / 0.0 / 0.0 dB |
| 380 ms breath | -6.7 dB | -6.6 dB |

## Limits

- All tests are synthetic. Real rooms, wind, hum and real breaths need listening tests; the 0.72 fricative threshold and the 100 ms run length are tuned on synthetic material.
- A continuous take that really is nothing but noise is now treated conservatively (about -16 dB) instead of fully removed.
- Kotlin was edited but not compiled here (no Android SDK / Gradle network). The JNI switch was compile-checked against stub JNI types.
- Item 11's denoise cancellation / progress and its redundant STFT pass are not done.
