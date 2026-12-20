# Auto tools moved from the clip menu to the FX page

## What changed
- Clip menu: Denoise Voice and Auto Key Corrector are gone. The "More…" sheet lost "Automatic tools" (Auto Clean, Denoise Voice,
  Auto Key Corrector, Phone Mic Fix, Repair Take, Auto Level) and "Auto Fade".
- FX page: a new **Auto tools** category at the top, one strength card per tool (`AutoToolCard` in `FxScreen.kt`):
  Auto Clean, Denoise Voice, Auto Key Corrector, Phone Mic Fix, Repair Take, Auto Level, Auto Fade. Each card has a switch, a Strength
  slider (starts at the old one-tap value) and an Apply / Update button. Auto Fade follows the slider. The old Auto Clean card is replaced
  (its "live monitoring" switch was a local flag that was never wired to anything).
- Studio dock: an applied auto tool shows as an icon like any other effect. Tapping it opens `AutoStrengthSheet` (strength, Apply, Remove, All effects).

## How it works
- `data/AutoTools.kt`: the tool list, `TrackRender` (the saved pipeline) and the pure helpers `autoStrengthOf` / `autoFadeMs` / `validRender`.
- One pipeline per take: the take before any of this (`TrackRender.base`) goes through pitch shift, then Auto Tune (the Tune and Voice chips), then the
  Auto tools in the order they were applied, giving `TrackRender.last`. Changing any one of them re-renders from `base` (`renderPipeline` in
  `OnionViewModel`), so nothing stacks on a previous render and a Tune or Voice chip no longer loses the Auto tools.
- `applyAuto`, `removeAuto`, `setAutoFade` replace `autoClean`, `denoiseVoice`, `phoneMicFix`, `repairTake`, `autoKeyCorrect` and `autoLevel`.
  Removing the last tool (with no voice stage left) puts the base take back.
- Strength maps to the native `a` argument (Auto Clean scales its clean/power/width, its tuning and its effect-chain amounts).
- The pipeline is saved with the track (`Track.render`, `Track.autoFadeStrength`, in `ProjectStore`), so the dock icons and strengths survive an app
  restart. It is the same state that now drives the Tune and Voice chips, so those survive a restart too (`UiState.voice` is gone; `Track.voiceUi()` reads it).
- Polish keeps the pipeline: the polished take becomes the new `base` and the voice and Auto tools are run again on top of it. "Restore original" clears it.
- A pipeline is only trusted while the track still plays `last`. If something else replaces the audio (re-recording over the take), the dock icons go away.
- `OrphanAudio` counts `render.base` and `render.last` as referenced, and a render no longer deletes a file that a duplicated clip still plays.
- Not carried: the `.onion` share archive only holds the final audio, so an imported project starts without dock icons for these.

# Clip volume, FX in the clip menu
- The dock's FX button is gone (the "+" next to the effect icons and the icons themselves still open the FX page). The clip menu has an "FX" item that
  opens the FX page for that clip.
- FX page, Mix: the existing slider is the layer volume (shown as "Layer volume (all N clips)" when the lane has several clips). Below it a new
  **Clip volume** slider, same -48 to +9 dB fader, changes only the selected clip. The clip plays at layer volume times clip volume.
- `Track.clipVolume` (linear, saved in the project and the .onion archive), `Track.effectiveVolume` is what the engine, the export and the preview cache key use.
  The native track gain limit is now +18 dB (`kTrackGainMaxLinear`) so a raised layer and a raised clip stack instead of the clip being cut at +9 dB.
- Merging clips bakes each clip's volume into the merged clip, which starts at 0 dB clip volume. "Reset mix & effects" also resets clip volume.
  Saved mix settings (Saved Settings screen) still store only the layer volume and pan.
