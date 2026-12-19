# Studio UI update: web design and gestures

The old native Studio screen is gone. `ui/screens/StudioScreen.kt` is rewritten to match the web build's studio
(`src/screens/Studio.tsx` + `styles.css` in the web project). Behaviour is native; nothing loads a WebView.

## New files (`ui/studio/`)
- `StudioTimeline.kt`: ruler, 104 dp track-info column, clips, playhead, all timeline gestures.
- `Waveform.kt`: real waveform peaks read from the take's WAV file (10 ms resolution, cached, off the main thread).
- `StudioPanels.kt`: clip menu, fade panel, mixer card, time-shift sheet, effect strength sheet, Studio Settings sheet, toast.

## Design (from the web build)
Lyrics | Studio pill switch, mono time readout with red `● REC`, black OLED timeline with 3 dp accent bar on the selected
row, dashed "Add layer" pill, white playhead with a knob, toolbar (undo, redo, play from start, play/pause, mixer, crop),
rounded dock (FX, Monitor, white-ringed record button that turns into a square while recording, purple next / Stop /
Add Beat button) with the track's effect icons underneath, top toast instead of a bottom snackbar.

## Gestures (from the web build)
- Tap a clip: select it and open its menu (Snap to start, Time Shift, Fade, Split, Merge, Copy, Paste at playhead,
  De-esser, Denoise Voice, Auto Key Corrector, More, Remove). Items ignore taps for 500 ms; scrolling or tapping elsewhere closes it.
- Long-press a clip, then drag: move it. Haptic on lift, ghost outline at the old position, the view auto-scrolls near the edges,
  Snap to Grid is honoured. One undo step on release.
- Selected clip shows white handles: drag to trim. Crop mode (toolbar) shows handles on every clip plus the dimmed cut-off audio, so it can be dragged back.
- Tap the ruler or an empty lane spot: move the playhead. Drag the playhead knob: scrub. Pinch: zoom (20 to 120 dp per second).
- While playing or recording the timeline scrolls under the playhead; the clip tools say "Pause to edit clips".
- Tap a track name: arm it. The next take fills an empty armed layer or replaces an armed take (Undo brings it back).
  Long-press the track info for the full track action list (effects, polish, choir, rename, duplicate, reorder, reset, delete).
- Fade panel: In / Out sliders in ms, live, "Done" to close.

## ViewModel additions
`setClipOffset`, `cropClip` (trim and start move together so audio stays in place), `pasteTrackAt`, `playFromStart`, and
armed-layer handling when a take finishes (`commitTake`).

## Differences from the web build
- A native track holds one clip, so "Merge with other clips" is "Merge with next part" (adjacent split halves).
- De-esser applies the "Soft S control" preset; adjust it from its icon under the dock.
- Auto Mix is not in the mixer card (no native equivalent yet).
- The Activity button shows the live input level and the project key and tempo.

## Verification
Syntax-checked with the Kotlin 2.0.21 parser. Not compiled or run: the Android SDK is not available here. Build with
Android Studio or the GitHub Actions workflow and check the gestures on a device first.
