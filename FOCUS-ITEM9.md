# Item 9: audio focus, becoming noisy, microphone error recovery

## Audio focus and unplug (Kotlin)
- New `audio/StudioAudioSession.kt`: requests `AUDIOFOCUS_GAIN` (media/music attributes) and registers a receiver for `ACTION_AUDIO_BECOMING_NOISY` only while the studio plays or records. Ducking requests are ignored.
- `OnionViewModel` owns it. Focus is requested before play and before record starts, so a call in progress refuses it without a blip of sound. A collector also holds focus whenever the engine reports playing or recording, and gives it back when idle.
- Transient focus loss (call, assistant): playback pauses and the request is kept, so playback resumes on regain. Permanent loss: playback stays paused. Recording is always stopped and the take is saved, because a call takes the mic.
- Headphones unplugged or Bluetooth dropped: playback pauses and does not resume by itself. A running recording is stopped and saved, since the beat would otherwise play out of the speaker into the mic. Monitoring is already turned off by the item 8 device callback.
- Preview playback and Studio each hold their own focus request, so starting one stops the other.
- If a play request never starts (nothing to play), focus is released after 1.5 s so other apps' audio is not left paused.

## Microphone stream lost mid-take (native + Kotlin)
- `Engine::InCb` now also implements `oboe::AudioStreamErrorCallback`. `onErrorAfterClose` runs on Oboe's error thread, not the audio thread. It stops output, joins the writer, finalises the WAV (`finishRecordLocked`) and sets `inputLost_`. Errors from a stream that is not the current input are ignored.
- New `recMu_` serialises start, stop and lost-input handling (never taken on audio threads). Lock order is `recMu_` then `streamMu_`.
- `stopRecord()` returns the saved length once if a lost input already ended the take.
- Kotlin: `EngineState.inputLost` is set by the poller via `nInputLost`. The view model sees it and runs the normal stop-and-save path, so the REC timer cannot stick. The user is told "Microphone disconnected. Your take was saved."
- The stop-and-save code in `toggleRecord` moved into `stopAndCommitRecording(pid, why)` and is shared by all of these paths.

## Verified here
- `run_host_tests.sh` passes (all earlier tests plus the item 8 latency test).
- `engine.cpp` passes `-fsyntax-only` against stub Oboe headers, not the real library. Kotlin and `jni.cpp` were not compiled.

## Needs a device
- Call arrives during playback and during a take; regain after the call.
- Unplug wired and USB headphones, and drop Bluetooth, during playback and during a take.
- Unplug a USB mic or drop a Bluetooth input mid-take; confirm the WAV opens and the take lands on the layer.
- Whether Oboe 1.9.3 delivers `onErrorAfterClose` on every input route, and that no lock-order problem appears between Oboe's close and `recMu_`.
