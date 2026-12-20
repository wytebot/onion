# Audio fixes: live monitor, recording, input wave

- Output: if the exclusive low-latency output is refused while recording, Onion falls back to a shared output stream.
  Previously the output callback never ran, so the live monitor and the beat were silent.
- Input: if an exclusive input stream is refused, recording retries with a shared input stream.
- Record start: the microphone permission is checked first, with a clear message if it is missing.
- Input wave: the level envelope decays by elapsed time (about 120 ms release) instead of per audio callback,
  so the wave no longer depends on buffer size.
- Input meter: shown on a -60 dB to 0 dB scale instead of sqrt(level), so quiet voice moves and loud peaks don't pin it.
- Logs: the output and input fallbacks log under the OboeAudioEngine tag.

Not verified on a device or compiled here. Check logcat for "falling back" / "refused" messages.

## Paste at the press point

- Long-press an empty part of any lane (with a clip copied) to get a "Paste here" button at that spot.
  The pasted clip starts at the pressed position, not at the playhead, and lands as a new layer right under that lane.
- A tap on an empty lane still moves the playhead there. A drag still scrolls the timeline.
- The clip menu's "Paste at playhead" is unchanged.
- With nothing copied, the long press shows "Copy a clip first".

## Timeline pan from any lane

- A horizontal drag that starts anywhere on a lane (clip body or empty space) scrolls the timeline.
- Vertical drags on a lane still scroll the track list.
- Long press still lifts a clip; the clip trim handles at the edges of a selected clip still take priority.

## Split at the playhead, halves stay in the same lane (stage 1)

- Split cuts the clip at the playhead. The playhead must be over the clip with at least 200 ms on each side.
  Otherwise the app says "Move the playhead over the clip to split it".
- Both halves share a lane (`Track.laneId`). The timeline draws one row per lane, with every clip in it.
  Taps, long-press lift and trim handles act on the clip under the finger.
- Lane-level settings (volume, pan, mute, solo, effects, automation, and audio processing) apply to every clip in the lane.
- Clip-level edits (move, trim, fades, split, copy) apply only to the clip.
- Delete on a lane removes all its clips. The clip menu's Remove removes just that clip.
- Recording into a lane replaces the whole lane with the new take.
- Copy, paste and duplicate create a new lane.
- The mixer and FX list show one entry per lane.
- `laneId` is saved in the project file. Old projects load unchanged.
- `.onion` archive: the lane of each clip is saved (`lane` key) and restored on import. Each source audio file is stored once, so split clips don't duplicate the audio.

Not compiled or run here. Please test split, move, trim, mute and FX on a split lane, then save and reopen the project.

## Extension and archive

- The project archive extension is now `.onion` everywhere (menus, import/export file names, docs, legal pages, tests).
  The package name `com.dfox.onion` is unchanged.
- The class `DfoxArchive` is now `OnionArchive` and `exportDfox` is now `exportOnion`.
- The archive's internal format id is still `DFoxProject` so existing archives and the web app keep working.

## Merge two clips

- Long press a clip without moving it to mark it. A second long press marks another clip.
  A third mark replaces the oldest. A marked clip has an amber outline.
- The merge bar appears above the timeline. Merge is active only with exactly two clips marked. Clear unmarks both.
- Merge renders both clips into one audio file at their current positions. The space between them is silence.
  The merged clip keeps the first clip's position and length, and the clip-level fades are baked in.
- Clips in the same lane stay in that lane and keep its settings. Clips from different lanes are baked with their own
  volume, pan, mute, effects and automation, and the merged clip goes into its own lane.
- Beat clips can't be merged. Both clips need audio.
- The old "Merge with next part" clip-menu item is removed.

## Crop the whole song with two lines

- Crop mode shows two lines across all tracks: the start and the end of the song. The defaults are the first clip's
  start and the last clip's end.
- Drag a line to crop. Cropped areas are dimmed on every track. Drag a line back to the edge to restore it.
- The start line stays at least 0.5 s before the end line, and the end line stays at least 0.5 s after the start line.
- The cropped audio is removed from every export and preview (mix and stems). It stays in the project.
- Crop lines are saved with the project and in the .onion archive.
- Per-clip trim handles now appear only on the selected clip, outside crop mode. The old crop-mode ghosts are gone.
- Merge renders are never cropped.
- Playback is not cropped. Only exports and previews are.

## Bottom buttons stay clear of the system buttons

- The app's content now stops above the system navigation bar (home, back, recents), on every screen. Before, some
  bottom buttons could sit under those buttons.
- The Studio dock no longer adds its own nav-bar padding, since the screen already does. It keeps a 12 dp bottom margin.
- Removed the extra nav-bar spacers on the Library and FX screens.

## Sign in and sign out from the menu

- The collapsible menu (the sheet opened from the Library) has a Sign in item when signed out, and a Sign out item
  showing the account email when signed in. It uses the same sign-in and sign-out as Settings.

## Pro plan list after subscribing

- The plan you are subscribed to is removed from the plan list. The other plans stay there for upgrading.
- The section heading reads "Upgrade your plan" while you have an active plan.
- When the plan expires, the full list returns.

## Native features, and billing check

- Keep screen on: the screen stays awake while a take is recording or a project is playing, and is released afterwards.
- Open .onion from other apps: an .onion archive opened from Files, email or a chat app is imported as a new project and
  opened. Other files get a message instead. The file name is checked, since some apps send a generic MIME type.
  Note: Android may list Onion under "Open with" for generic zip and binary files.
- Already in the app, not changed: share sheet for archives and mixes, export notifications, the foreground export
  service, headphone and Bluetooth detection, haptics, audio focus.
- Billing: plans are one-time purchases through the web checkout, with no automatic renewal. No recurring billing code
  exists. The legal label "Subscriptions, Payments & Refunds" is renamed "Plans, Payments & Refunds". The file name
  subscriptions.html is kept so existing links still work.
- Google Play Billing is not added. It is needed only for the Play Store build.

## Strength sliders and live Time Shift

- Time Shift is live. The clip moves while the slider drags, and the Done button only closes the sheet. There is no Apply
  step. The undo step is taken when the sheet opens.
- De-esser (clip menu) opens a Strength slider. It applies live while dragging, like the dock effect sliders.
- Denoise Voice (clip menu and Automatic tools) opens a Strength slider, 0 to 100%. Apply runs the denoise with that
  strength. It is not live, because each change renders a new take. The original is kept for undo.
- Same sheet for both: StrengthSheet.
