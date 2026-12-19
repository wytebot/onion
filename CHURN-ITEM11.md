# Item 11 — Compose UI & background churn

## OboeAudioEngine.update()
- Per-track `ParamSig` (volume, pan, mute, solo, offset, trim, fades, automation) diffed by value: unchanged tracks send nothing.
- Param pushes coalesce: ticks land in `paramPending`, one loader task applies only the newest per track (a busy loader no longer queues one JNI burst per drag tick).
- `pushEffects` returns at once when the track's `effects` map is the same instance/equal (fader and fade drags share it), otherwise only changed effects are compared. Signature is a data class, no per-tick string building. Removed tracks now also drop their diff state (fxSent leaked before).

## Waveform
- `ClipWave`: bar heights cached per (peaks, window, width, step); visible bars drawn as one reused `Path`. Clips wider than 120k bars fall back to per-visible-bar compute.
- `WavPeaks.cache`: 16 MB byte budget (LRU), replaces 32 unbounded entries.
- `LivePeaks` (new): fixed 4096-sample primitive buffer, merges neighbours (max) and doubles the interval when full. Replaces `mutableStateListOf<Float>` (boxed, unbounded).

## denoise.cpp
- Continuous-mode noise tracker now rides on pass 1's FFTs (pre-roll frames replayed from a small cache): 3 full STFT passes -> 2. Gap mode already re-analysed only quiet frames.
- Dropped the zero-padded per-channel copy of the input (frames read with implicit padding).
- Output verified bit-identical to the previous implementation (gap, continuous, stereo, short input).
- `vocalCancel / vocalCheckCancel / vocalProgress / VocalProgressWindow` (vocal.h). Polled every 16 frames; Auto Clean and Auto Clean+Tune report one continuous 0..1.
- JNI: `nVocalCancel(on)`, `nVocalProgress()`. nVocal returns false and writes nothing when cancelled.
- ViewModel: `cancelVocal()`, `vocalProgress` in UiState; polish / replaceVocalFile / makeChoir use `beginVocalJob/endVocalJob`. Studio dialog shows a determinate bar when progress is known and a Cancel button.

## Tests
- New `tests/denoise_cancel_test.cpp` (added to run_host_tests.sh).
