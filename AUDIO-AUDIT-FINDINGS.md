# Onion Studio — prioritized audit findings

| ID | Area | File:line | Severity | Finding | Fix / proof |
|---|---|---|---|---|---|
| A-01 | Mixer real-time path | `app/src/main/cpp/mixer.cpp:47-64` | wrong audio | The callback previously used `try_lock` on the track-list mutex and rendered a silent block if a writer held it. This could create an audible dropout during track edits. | Replaced callback mutex access with immutable atomically published snapshots. Host mixer test passes; track removal/update snapshot is covered. |
| A-02 | Volume/pan automation | `app/src/main/cpp/mixer.cpp:67-78, 105-115` | wrong audio | Fader and pan were block-stepped, causing zipper/click risk while dragging. | Per-sample linear ramp across the callback block. Host test checks monotonic ramp from unity to zero. Device listening still required. |
| A-03 | Gain input validation | `app/src/main/cpp/engine.cpp:80-95`; `mixer.cpp:67-68` | wrong audio | Native entry points accepted non-finite/out-of-range fader and pan values, risking NaN propagation or unintended gain. | Clamp finite volume to 0–1.5 and pan to −1..1; non-finite values fall back safely. Mixer tests cover 0% and 150%. |
| A-04 | Master headroom | `app/src/main/cpp/mixer.cpp` (final output loop) | wrong audio | A hard sample clamp could flatten summed peaks. | Replaced with a continuous soft safety knee above 0.95; host test verifies finite bounded output and non-hard-clamped overload. |
| A-05 | Offline export concurrency | `app/src/main/cpp/engine.cpp:337-346` | broken feature | Offline rendering shares mutable FX and gain-smoothing state with live tracks; running it concurrently with playback could race/reset tails. | Export/stem now refuses while recording or transport is running. Static/native source review only; Android export integration still needs build/device verification. |
| A-06 | FX sensitivity regression coverage | `app/src/main/cpp/tests/sens_test.cpp`; `tests/run_host_tests.sh` | broken feature | Sensitivity output was informational only; flat, silent, non-finite, extreme-gain or severely reversing responses did not fail CI. | Added assertions and retained per-effect report. Host suite passes. Sensitivity metric is conservative and is not a substitute for listening. |
| A-07 | Audio-thread FX configuration | `app/src/main/cpp/fx.cpp` | wrong audio | `FxChain::process()` took a mutex (try_lock) and applied pending settings with STL work (maps, strings, vectors, a lazily built static map) on the callback. | **Fixed.** Settings now reach the audio thread through per-effect seqlock slots (no lock, no wait). Effect keys are enum indices, preset names are fixed 32-byte buffers, filter cascades and config scratch lists are fixed-capacity, the echo time table is constexpr. Proof: `tests/fx_rt_test.cpp` (0 heap allocations on the audio thread while 5M+ setting changes land; no torn settings; finite output; clean under ThreadSanitizer) and output is bit-identical to the previous implementation for every effect/preset/amount/mix plus a live-change scenario. Android device behaviour still unverified. |
| A-08 | Native saving | `OnionViewModel.kt`; `ReviewScreen.kt`; `export/MediaStorePublisher.kt` | broken feature | Save flow used SAF and sharing used FileProvider; no MediaStore publisher into Music/Downloads. | **Implemented, unverified.** MediaStore publishing on Android 10+ (Music/Onion, Download/Onion), done by the export service; picker kept for other folders; Android 8 and 9 keep the picker. Not compiled, not run on a device. See `MEDIASTORE-STEP.md`. |
| A-09 | Kotlin/Android build proof | `gradlew`; `app/src/test` | broken feature | Unit tests/build could not be executed because Gradle 8.9 could not be downloaded in the isolated environment. | Wrapper executable bit fixed; retry still blocked by DNS. No claim of Kotlin or APK verification. |
| A-10 | FX parameter changes | `app/src/main/cpp/fx.cpp` | wrong audio | Changing amount, mix or preset on a running effect could click: re-configuration zeroed filter state, coefficients and gains stepped at the block edge, the reverb pre-delay tap jumped, and on/off cut the effect instantly. | **Fixed on the host.** Coefficient glide, state kept across re-configuration, glided amount/mix, crossfaded preset change and on/off, slewed pre-delay. `tests/fx_smooth_test.cpp`: 161 transitions, 0 clicks and 0 block-size differences (original: 29 clicks). Listening and device checks outstanding. |

## Host test evidence

Final `bash app/src/main/cpp/tests/run_host_tests.sh` result: exit code 0. It runs denoise, FX audit, sensitivity assertions, and the new mixer test. The final log reports:

- Denoise: 22.3 dB gap reduction; speech SNR 21.8 dB vs 18.9 dB noisy input; no non-finite samples.
- FX audit: 101 presets checked on two signals, 0 FAIL / 0 WARN (the tool itself notes identical presets still need review by ear).
- Sensitivity assertions: PASS (0 failures).
- Mixer: pan law, hard pan, 0/150% gain, solo, snapshots, fader smoothing and master overload PASS.

## Not verified

See `CHANGELOG-AUDIO-AUDIT.md` for the full list. In particular: Android compilation, all 34 effect listening tests, FX parameter automation clicks, export encoding/flush parity, MediaStore publishing, audio focus/interruptions, Bluetooth, and long-session/device behaviour.
