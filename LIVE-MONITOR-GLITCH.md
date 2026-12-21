# Live monitor glitches (earpiece and headphones)

## Causes found
1. The mic and the speaker run on separate clocks. The mic ring slowly gained or lost frames. The old code then jumped the read pointer
   forward whenever the ring was over 4 blocks full, which clicked every time.
2. When the ring ran dry, the non-effects path stopped early, so one output block was short and partly unfilled.
3. Shared output streams (earpiece, many headsets, devices that refuse exclusive mode) got the shortest buffer, two bursts.
   The system mixes shared streams with other audio, so two bursts underran into clicks.

## Changes
- `mixer.cpp`, `Mixer::monResample`: the mic ring is read through a linear-interpolation resampler. The read ratio follows the
  fill level (target 15 ms, ratio within +-0.2%), so drift is absorbed without jumps. A dry mic gives silence; it no longer
  repeats or cuts short a block. `addMonitor` no longer discards frames.
- `mixer.h`: the new drift buffer (`monQ_`, `monPrev_`, `monFrac_`), used only on the audio thread, with no allocation.
- `engine.cpp`, `openOutput`: shared output streams get at least 4 bursts and 10 ms of buffer. Exclusive streams are unchanged.

## Tests
- `run_host_tests.sh`: ALL PASS (run on this machine).
- `monitor_test.cpp` case 6: mic running +1000 ppm faster than the speaker. The monitor must not click (step < 0.05) and the mic
  ring must stay under 200 ms.

## Not verified
- `engine.cpp` was not compiled (no Oboe headers here). `getSharingMode()` is part of Oboe's `AudioStream`; check it at build time.
- Not listened to on a phone, especially earpiece and Bluetooth-free wired headphones. Run the GitHub Actions build, then test on the device.
- The monitor is now about 15 ms more latency than before. Recording latency calibration still applies, but re-run it once on the device.
