# Onion native studio — integrated editing pass

This pass wires the timeline editing controls to the Kotlin project model and native Oboe mixer.

## Wired in this pass

- Native, non-destructive clip trim-in and trim-out (persisted per project).
- Independent fade-in and fade-out handles with visible fade curves; fades are applied in the native mixer.
- Native mix rendering respects clip trims, fades, track gain/pan, mute/solo and the existing per-track FX chain.
- Split clip into two adjacent timeline parts; merge the matching adjacent split part back together.
- Track reordering from the track action menu.
- Tap waveform to seek, transport scrubber, horizontal clip drag to move, long-press for track actions.
- Timeline zoom slider.
- Per-track volume automation ramp (start/end gain) persisted in project JSON and applied by the native mixer.
- Clip edit and automation updates are sent through the background audio loader; no WAV decoding/rendering was added to the Compose UI thread.

## Verification and limitations

- `mixer.cpp` passes a local C++17 syntax-only compile.
- Kotlin source was checked for parser-level syntax errors. A full Android/Compose compile could not be run because this archive does not contain `gradle-wrapper.jar`, and no system Gradle/Android SDK is installed in this environment.
- Device testing is still required for Oboe stream behaviour, touch arbitration between pinch/drag/scroll, audio timing and export playback.
- Automation currently provides a native linear start-to-end gain ramp, not a multi-point automation curve editor.
- The fade UI exposes two independently draggable handles and visible curves; the editing state remains non-destructive.
