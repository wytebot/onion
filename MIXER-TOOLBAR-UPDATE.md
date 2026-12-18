# Toolbar Mixer Update

- Added a Volume button to the Studio top toolbar.
- The button opens a mixer bottom sheet with an independent volume slider for every project track/layer.
- Slider values update the existing track gain in the native playback engine and rendered export path.
- Each slider gesture creates one undo snapshot; intermediate slider movement does not flood undo history.
- Added live input monitoring to the same panel. It uses the existing native monitor switch and retains the headphone safety check; attempting to enable monitoring without headphones shows the existing warning.
- Removed the duplicate per-track volume slider from each timeline row. Pan remains on the track row.
- Removed the duplicate input-monitor switch from Project Settings; it now lives with the mixer controls.

Build note: Android Kotlin compilation could not be run because the Gradle 8.9 wrapper distribution is not cached and network access to services.gradle.org is unavailable.
