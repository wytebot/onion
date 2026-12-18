# Export step 3: rendered preview

## What it does
"Preview mix" on the Review screen now plays the same offline render the export uses (same track levels, pan, mute/solo, clip edits, automation and FX), instead of the live real-time engine. What you hear is what the export will contain.

- The first preview renders the mix to a WAV in the app cache, then plays it with MediaPlayer. A "Rendering preview…" label shows while this runs.
- Renders are cached under a key (`renderKey` in `audio/RenderedPreview.kt`). Replaying an unchanged mix starts immediately.
- The key covers only sound-changing state: levels, pan, mute/solo, offsets, trims, fades, automation, FX, and each track's audio file (path, size, modified time). Renaming a project or track does not re-render.
- Only the newest render is kept. The cache is in the app cache, so Android may clear it at any time; the next preview simply re-renders.
- Preview stays free, as before. Only the export is gated by Pro.
- Playback stops when you leave the Review screen, and when you start an export.

## What changed
- `audio/RenderedPreview.kt`: `renderKey`, `RenderedPreview` (cache and pruning) and `PreviewPlayer` (MediaPlayer wrapper).
- `OnionViewModel.kt`: `togglePreview`, `stopPreview`, and `previewRendering` / `previewPlaying` in `UiState`. Preview and export share the offline renderer, so each one blocks the other while running. `onCleared` releases the player.
- `ReviewScreen.kt`: the preview button shows the three states, and playback stops on leave.
- The Studio's Play button still uses the live engine. That is intentional: live playback is for editing and needs to start instantly.

## Verification done here
- `RenderKeyTest.kt` covers: renaming keeps the key; each sound-changing edit (volume, pan, mute, offset, trim, fade, automation, FX, audio file) changes it.
- Kotlin was checked by reading and bracket balance only. There is no Kotlin compiler or Android SDK here.

## Not verified (needs a device)
- The preview sounds the same as the exported file (compare by ear and by a null test on one project).
- Render time for a long project before the first play. A progress indicator for the render is not done yet.
- MediaPlayer on the chosen audio output, including Bluetooth and wired headphones.
- Audio focus: the preview does not yet pause for calls or other apps.
- The cache clears and re-renders cleanly after the OS removes it.

## Still open in the phase 2 list
Background exports with a foreground service, export queue recovery, and the Android production items (deep links, notifications, release signing, Firebase, crash recovery). The effects audit and the testing items are also open.
