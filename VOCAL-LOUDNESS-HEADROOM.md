# Louder vocals from the faders (live monitor and recorded takes)

## What changed
- Every fader (layer volume, clip volume, live monitor) now goes to +18 dB instead of +9 dB. Readout top is 94 dB (was 85 dB); 0 dB gain still reads 76 dB.
- A layer fader and a clip fader stack up to +36 dB on one track (was +18 dB).
- Files: `app/.../data/VolumeScale.kt` (MAX_DB, DISPLAY_MAX_DB, MAX_LINEAR), `app/src/main/cpp/mixer.h` (kFaderMaxLinear; kTrackGainMaxLinear follows from it).
- Live monitor: boosted monitor output used to be hard-clipped to +-1 after the limiter, which would crackle at +18 dB. It now uses a soft knee (`monitorKnee` in `mixer.cpp`): linear below 0.9, then a smooth bend that never reaches 1.0.
- Recorded takes: the master limiter still sits after the mix, so a boosted take is limited, not clipped.

## Tests
- `app/src/main/cpp/tests/mixer_test.cpp`: gain checks use quiet sources so the master limiter does not engage; clamp checks now expect +36 dB. PASS on the host.
- `monitor_test.cpp`: PASS on the host.
- `app/src/test/.../VolumeScaleTest.kt`: updated to +18 dB and the 94 dB readout. Not run here (no Android SDK). Run `./gradlew testDebugUnitTest`.

## Not verified
- Not listened to on a phone. A vocal at a +18 dB fader sits well above the beat; expect the master limiter to work hard on very loud settings. If it sounds squashed, lower the top of the range rather than raising the limiter.
- Auto-level targets (-14 dBFS vocal) are unchanged. Raising the vocal target is a separate change in `loudness.h` and `AutoLevel.kt`.
- Root-level `src/` is a second, older-looking copy of part of the tree (it already has +18 dB). It is not built by Gradle (`settings.gradle.kts` includes only `:app`) and was left untouched.
