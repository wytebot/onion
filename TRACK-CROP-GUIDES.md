# Track-wide crop guides

- Enter Crop from the studio toolbar and select a track.
- Two full-height vertical guides appear over that track waveform: IN at the track's start and OUT at the end of its source duration (the longest item on that track).
- Drag anywhere on the waveform to move the nearest guide. The shaded regions are excluded from the audible/exported clip; the retained middle region remains non-destructive.
- Drag the guides back toward the edges to restore the audio. Exit Crop to return to ordinary waveform tap/long-press-drag behavior and the trim sliders.
- Undo and Redo remain in the toolbar and operate on the project's existing edit history.

The app's existing native audio engine and render/export path consume trimStartMs and trimEndMs, so the guide edits update the same values used by playback and export.

Build verification was attempted with `./gradlew testDebugUnitTest --offline`, but the wrapper required Gradle 8.9 and the environment could not reach services.gradle.org. Compilation/tests therefore remain unverified.
