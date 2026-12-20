# Onion Studio — audio audit and fixes

Date: 2026-12-19

## Applied changes

- Replaced the audio callback's `try_lock` around the track list with immutable, atomically published track-list snapshots. Writers still serialize updates off the callback; retired snapshots are retained until `Mixer` destruction so callback readers never dereference freed list storage.
- Added per-sample linear ramps for track volume and pan across each render block. The first render initializes to the stored fader/pan values; subsequent changes no longer step abruptly.
- Sanitized native track volume and pan inputs (finite values only; volume 0–1.5 and pan −1..1), including defensive validation in the mixer callback.
- Added a gentle master safety knee above 0.95 full scale, replacing the previous hard `[-1,1]` clamp. The same mixer is used for live rendering and offline WAV rendering, so the safety stage is shared.
- Refused native offline mix/stem rendering while recording or while the live transport is running. The renderer shares mutable per-track DSP state with playback; refusing overlap prevents the offline render from racing the callback or resetting its effect tails.
- Extended host tests with mixer pan/gain/mute/solo/snapshot/fader-ramp/master-overload checks. Extended sensitivity checks to fail on non-finite or silent outputs, effectively-flat effects at full amount, extreme RMS gain jumps, and severe monotonic reversals. Existing small phase/modulation changes near the numerical floor are excluded from monotonic comparisons to avoid treating inaudible cancellation as a broken amount taper.
- Marked `gradlew` executable so the normal wrapper entry point works on Unix.

## Test results

### Baseline

- `bash app/src/main/cpp/tests/run_host_tests.sh`: PASS. Denoise synthetic test reported 22.3 dB gap reduction and 2.9 dB SNR improvement; FX audit reported 101 presets checked, 0 FAIL / 0 WARN. Sensitivity test was informational only and had no assertions.
- Kotlin unit tests: could not start at baseline. `./gradlew` was not executable; invoking it via `bash gradlew testDebugUnitTest --no-daemon` then failed while downloading Gradle 8.9 because the environment could not resolve `services.gradle.org` (`UnknownHostException`).

### After fixes

- `bash app/src/main/cpp/tests/run_host_tests.sh`: PASS. Denoise, FX audit, sensitivity assertions and the new mixer test all pass. New mixer test output: `mixer tests: centre/equal-power pan, hard pan, 0/150% gain, solo, snapshots and fader smoothing PASS`.
- Kotlin unit tests: still not runnable in this environment because the Gradle 8.9 distribution is not cached and outbound DNS/network access to `services.gradle.org` is unavailable. No Kotlin unit test is claimed as run.
- Android/NDK APK build: not run; Android SDK/NDK/Oboe toolchain availability was not established in this environment.

## Findings not fully fixed / limitations

1. **FX command application is still not strictly real-time safe.** `FxChain::process()` calls `try_lock()` and, when it wins, calls `applyPending()` on the audio thread. `applyPending()` reconfigures effect state and may resize/copy STL containers. This is non-blocking in the lock-contention case but still violates the strict “no locks / no allocations on audio thread” requirement. A correct fix needs a prepared immutable DSP-command/configuration handoff and preallocated effect-state transitions; changing this casually risks corrupting effect tails and preset compatibility. This remains a high-priority engineering item.
2. **FX parameter coefficient/delay smoothing is not complete for all 34 effects.** Existing code contains block-boundary configuration and some sample-clock coefficient updates; this audit did not redesign every effect's internal state transition. Device listening is required before claiming click-free live FX changes.  **Superseded:** see "Click-free effect changes (A-10)" below.
3. **MediaStore is not used by the current save flow.** The UI uses Android's Storage Access Framework `CreateDocument` destination picker (which is scoped-storage safe), while sharing uses `FileProvider`. This is functional for user-selected destinations but does not automatically publish into Music/Downloads through MediaStore or provide a MediaStore item URI. No storage migration was introduced.
4. **No physical device tests were possible.** Oboe stream recovery, audio focus, Bluetooth routing, permission revocation, thermal behaviour, notification/foreground-service survival, and real speaker/headphone listening remain unverified.
5. **The hard-coded 48 kHz synthetic host tests do not prove output parity on all device sample rates.** Android Oboe conversion and the native import/resampling path need device tests.
6. **The master safety knee is a peak safety stage, not a loudness normalizer or true-peak lookahead limiter.** It protects the final sample stream from hard clipping, but inter-sample peaks and perceived loudness still require measurement/listening.

## Backward compatibility

No project, preset, genre-card, or `.onion` stored schema was changed. No migration is required for these edits.

## FX configuration made real-time safe (A-07)
- `fx.cpp`: removed the mutex, `std::map`, `std::string` and `std::vector` from the audio path (see AUDIO-AUDIT-FINDINGS A-07).
- New `tests/fx_rt_test.cpp`, run by `tests/run_host_tests.sh`. Also run once under `-fsanitize=thread`: no reports.
- Still open: MediaStore publishing, Kotlin unit tests / release compile, device-level recording/Bluetooth/interruption checks. (Coefficient and delay smoothing is done: see below.)

## Click-free effect changes (A-10, step 1 of the open items)
Before: changing an effect's amount, mix or preset while audio played could click. A re-configuration zeroed the memory of the filters it touched, coefficients and gains stepped at the block edge, the pre-delay of the reverbs jumped, and switching an effect on or off cut it at once.

- `Biquad`: coefficients now glide linearly to the new target (32 samples for a settings change, 16 or 8 for the filters that move continuously: auto-wah, the three sweep filters, the phaser). Filter state is kept across a re-configuration. The first configuration after a reset snaps. Linear interpolation between two stable biquads stays stable.
- `Cascade::assign` is replaced by `resize`: stages that stay keep their state and glide; stages that go away come back fresh.
- Reverb pre-delay tap slews at most half a sample per sample instead of jumping.
- Per effect, the settings that actually run (`vw`) follow the latest settings (`cur`):
  - amount and mix glide toward the target (about 15 ms time constant) on a 32-frame grid of the running sample clock, and every derived coefficient follows in small steps;
  - a preset change fades the effect out through the dry signal (12 ms), clears its filters and delay memory, switches, and fades back in;
  - switching on starts the effect clean and fades it in; switching off fades it out before it stops running (`FxChain::active()` stays true until that has happened);
  - the very first settings of a chain and every reset (a new render, a seek) apply instantly, so exports start exactly at their settings.
- With nothing moving, `process()` is still one pass over the whole block. The 32-frame cutting only happens while something is gliding or fading, and it is keyed to the sample clock, so the result is the same for any block size.
- No allocation, lock or wait was added to the audio thread. The stack crossfade buffer is 256 bytes.
- Output for unchanged settings is bit-identical to before for 35 of the 39 effect/preset renders compared. The four that differ are phaser, the sweep filters and auto-wah, whose moving filters now glide between their 8 to 16 sample updates instead of stepping (peak level differs by under 1.5%).

### Evidence
- New `tests/fx_smooth_test.cpp`, run by `tests/run_host_tests.sh`: 161 transitions (every effect; amount 15 to 95, mix 20 to 100, preset A to B, off, on). A click is a sample-to-sample jump in the 60 ms after the change that is more than twice the effect's own largest jump plus 0.01. The same transitions are rendered at block sizes 512, 64, 128 and 480 and must match to 1e-4.
  - Original `fx.cpp`: 29 of 161 transitions click (worst: flanger amount 15.8x, voice characters on/off/mix 11 to 12x, bass preset 5.8x).
  - This version: 0 clicks, 0 block-size differences.
- Full host suite: PASS (denoise, FX audit 101 presets 0 FAIL / 0 WARN, mixer, sensitivity, real-time). `fx_rt_test` under ThreadSanitizer: no reports. `fx_smooth_test` under AddressSanitizer and UBSan: clean.

### Not verified, and known limits
- Nothing here was compiled for Android or run on a device; this is host C++ only. Listening tests on a phone are still needed: the 12 ms dip when a preset changes, and the 15 ms amount glide, are choices that need ears.
- The click metric is a jump detector on a smooth test tone, not a perceptual test. It does not prove silence of clicks on real material.
- A preset change drops the old preset's echo and reverb tail instead of carrying it over.
- Compressor, gate and limiter parameters are not smoothed inside the processors. They change in small steps because amount is glided, and a preset change is covered by the fade.
- The reverb decay is still quantised to 10% steps of amount (the web version does this). Each step changes the feedback by under 1%.

## MediaStore publishing (A-08, step 2 of the open items)
Mixes can now be saved into `Music/Onion` and stems zips into `Download/Onion` through MediaStore on Android 10 and later, in one tap and by the export service itself. The document picker is kept as "another folder". Android 8 and 9 keep the picker only. Details and the device checklist: `MEDIASTORE-STEP.md`.
Verification: bracket and string-template balance of every edited Kotlin file; naming rules have JVM tests (`PublishNamesTest`) that have not been run. Not compiled, not run on a device.

## Spectral denoise and vocal repair robustness (audit item 7)

See `VOCAL-REPAIR-ITEM7.md`. Continuous takes with no silent gap no longer have their quiet speech used as the noise profile (steady-voice SNR vs clean 0.6 dB -> 24.3 dB, level -23.6 dB -> -0.25 dB); stereo denoise uses one shared gain; breath reduction leaves soft s/f/t alone; Repair Take (op 12) and Auto Clean + tune (op 13) run entirely in float. `denoise_robust_test` added to `run_host_tests.sh`; the full host suite passes. Auto Clean's tune step was a silent no-op (strength passed as 0.88 on a 0..100 scale) and now tunes at 88.


## Loud vocals/beats and unique effects

See `LOUDNESS-AND-UNIQUE-FX.md`: per-track auto level (vocal -14, beat -15 dBFS RMS, lift only), and every effect/preset now measurably different (`fx_unique_test`, `loudness_test` in `run_host_tests.sh`).
