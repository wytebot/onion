# Adaptive Sonic Engine implementation

- Added native, allocation-free output shaping after the master limiter and monitor sum. It therefore affects playback and live monitoring, not raw mic capture or the original recorded WAV.
- Added profile modes: Auto, Phone speaker, Earpiece, Headphones, External speaker.
- Added profile selector under Settings > Adaptive Sonic output.
- Auto mode uses Oboe's currently routed output device ID matched against Android AudioDeviceInfo, with a connected-device fallback. AudioDeviceCallback refreshes routing when devices connect/disconnect.
- Native DSP uses fixed one-pole band separation, modest device-specific tonal shaping, a slow level rider that avoids lifting quiet noise, soft-knee peak control and a -1 dBFS sample ceiling.
- No heap allocations, locks, or dynamic configuration changes are performed in the render callback.

Validation: `mixer.cpp` passes host `g++ -std=c++17 -fsyntax-only`. Existing host audio test suite started and passed its denoise/effect checks but exceeded the execution time limit during the longer FX real-time safety suite. Android Gradle compilation could not run because the Gradle wrapper distribution was not cached and network access to services.gradle.org was unavailable. Full Android build and physical-device listening tests remain required.
