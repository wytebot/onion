# Audio engine (roadmap step 2)

New file `app/src/main/cpp/denoise.cpp` (added to CMake). New `nVocal` ops:

| op | what |
|----|------|
| 6 | Spectral denoise: STFT (about 32 ms, 75% overlap), noise profile from the take's quietest frames, decision-directed Wiener gain, frequency + time smoothing, noise tracking in speech gaps. a = strength 0..1 |
| 7 | De-clip: cubic Hermite rebuild of flat-topped runs (only when several flat tops exist; runs longer than ~0.6 ms are left alone; overshoot capped) |
| 8 | Plosive control (<160 Hz burst damping) + breath reduction (quiet, high-HF frames). a = amount |
| 9 | Phone-mic correction: 90 Hz HPF, 260 Hz box dip, 3.3 kHz harsh dip, 10.5 kHz air shelf. a = amount |
| 10 | Level rider toward a target RMS, gated so noise is never lifted, soft ceiling |
| 11 | Auto Clean in one float pass: DC, de-clip, spectral denoise, repair, phone fix, rider, loudness, ceiling (no 16-bit requantising between stages) |
| 12 | Repair Take in one float pass: de-clip then plosive + breath repair. a = amount (see VOCAL-REPAIR-ITEM7.md) |
| 13 | Auto Clean + key-aware tuning in one float pass. a,b,c as op 11; key, scale; i1 = tune strength 0..100, i2 = retune ms |

## App wiring
- Auto Clean = op 13 (op 11's chain then key-aware tuning, one float pass). Original take stays recoverable.
- Denoise Voice now uses op 6 (was the op 5 gate).
- New Pro tools in the Auto sheet and clip menu: Phone Mic Fix (op 9), Repair Take (op 12: de-clip then repair, one float pass). Both are recorded in the premium manifest. Say if either should be free.
- Auto Level (free) now uses the op 10 level rider instead of the old polish chain.

## Host test (synthetic voice + white noise, 48 kHz)
- Gap noise reduced about 22 dB; speech level -0.3 dB; speech SNR 18.9 to 21.8 dB.
- De-clip error vs the unclipped original down about 35% at three clip depths.
- No non-finite output on silence or tiny input.
`app/src/main/cpp/tests/denoise_test.cpp` reruns this on a PC.

## Not done / needs a device
- Not compiled for Android here (no NDK). `denoise.cpp` was compiled and run on a PC; `jni.cpp` changes are small switch cases.
- Real recordings and listening tests are still required. Synthetic noise is white; real room noise, wind and hum will behave differently.
- Auto Clean is not claimed bit-identical to the web DSP; thresholds are tuned by the synthetic test, not by ears.
- Long takes: three STFT passes per channel (memory stays small, CPU time grows with length). Not benchmarked on a phone.
