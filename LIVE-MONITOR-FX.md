# Live monitor with effects (before any take)

- Monitor now works with nothing recorded: it opens the mic only to feed the headphones (`Engine::startMonitor`), runs the voice through a monitor effect chain (`Mixer::monFx_`) and plays it with the transport stopped (`Mixer::render` idle path).
- The chain follows the effects of the layer the next take goes to (armed layer, else selected vocal, else first vocal), so changing an effect in the FX page changes what you hear at once. `pitch` is baked offline and is not part of the live sound.
- Recording keeps those effects: a take on the armed/selected empty layer keeps its effects; a take on a new layer inherits the effects that were heard (all but `pitch`).
- Monitor stays on between takes, turns off when leaving the studio, when the app goes to the background, when the headphones are unplugged or another app takes the audio.
- Host test: `app/src/main/cpp/tests/monitor_test.cpp` (in `run_host_tests.sh`). Not run: Gradle/NDK build and any on-device check (latency, feedback, Bluetooth, interruptions).
- Known, unrelated: `mixer_test.cpp` fails on its "+18 dB clamp" assertion in the original v27 as well.
