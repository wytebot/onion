# Item 8: Bluetooth / headphone routing and recording latency trim

## What changed
- `Headphones.kt`: wired/USB and Bluetooth (A2DP, SCO, BLE headset/broadcast, hearing aid) are separate. `route()` returns Speaker, Wired, Bluetooth or Mixed. On Android 13+ it asks `getAudioDevicesForAttributes(USAGE_MEDIA)` which output will really be used; older versions use the attached-device list, so wired + Bluetooth together is reported as Mixed.
- Live input monitoring is allowed only on a wired/USB route (`monitorSafe`). Over Bluetooth, or Mixed, the toggle is refused with an explanation. If monitoring is on and a device is added or removed so the route is no longer wired, monitoring turns itself off (`OnionViewModel.deviceCb`, both callbacks).
- Recording over Bluetooth is allowed but warned about: "delays the beat by about N ms". Calibration now asks to disconnect wired and Bluetooth headphones.
- `engine.cpp` / new `latency.h`: the head trim for a take is no longer `inBuffer + outBuffer`. Order of preference: (1) your speaker calibration, (2) Oboe stream timestamps (`calculateLatencyMillis` on both streams, median of up to 5 samples within 500 ms), (3) buffer + one burst per direction. A Bluetooth allowance (A2DP 200, SCO 150, BLE 100, hearing aid 100 ms) is added on top of (1) or (2) for a pure Bluetooth route; Mixed adds nothing so it cannot over-shift.
- The trim is resolved on the disk-writer thread, so `startRecord` does not wait for timestamps. Audio callbacks are untouched (no new allocations, locks or I/O there).
- New JNI/bridge calls: `nSetRouteLatencyMs`, `nLastTrimMs`. `AudioEngine.setRouteLatencyMs` is implemented in Oboe, Stub (no-op) and Switching (replayed on reinstall).

## Verified here
- `bash app/src/main/cpp/tests/run_host_tests.sh`: all earlier tests still pass, plus new `latency_test.cpp` (fallback beats the old estimate, timestamps, NaN/absurd rejection, burst floor, calibration, Bluetooth allowance, frame conversion).
- `engine.cpp` passes a `-fsyntax-only` check against stub Oboe headers (not the real library).

## Not verified (needs a device)
- Android/Kotlin compile, `jni.cpp` build, real Oboe `calculateLatencyMillis` values on MMAP and legacy paths.
- The Bluetooth allowances are typical figures, not measurements; real headphones vary by 100 ms or more. Take-alignment on wired, USB and Bluetooth routes should be checked by ear against a click track.
- `getAudioDevicesForAttributes` behaviour on Android 13+ with several outputs attached.
