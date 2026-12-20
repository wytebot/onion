# Loud vocals and beats, and no two effects that sound alike

## 1. Vocals and beats come out loud (auto level)

Before: nothing set a track's level. A quiet mic take or a quiet instrumental stayed quiet, and the master limiter only caught peaks.

Now each track gets one constant lift when its audio loads (`cpp/loudness.h`, called from `Engine::setAutoLevel` / `OfflineRender::setAutoLevel`, on the loader thread, never the audio thread):

- Level is the gated RMS (100 ms blocks; blocks under -55 dBFS and under -10 dB of the mean are ignored, so gaps between phrases do not count).
- Targets: vocal -14 dBFS, beat -15 dBFS, choir voice -19 dBFS (`AutoLevel.kt` mirrors the constants).
- The lift stops at the target, at +15 dB, or where the 99.9th-percentile peak would pass -1.5 dBFS. One plosive or click cannot hold a take down; the master limiter takes the top 0.1%.
- It never turns anything down. An already-loud, mastered beat keeps unity.
- It sits after the track's effects and under the fader, so the fader works on top of it. The same code runs in live playback, preview renders and exports, so they match.

Host result (`tests/loudness_test.cpp`): quiet vocal + quiet beat mix -26.0 -> -14.0 dBFS RMS (+12 dB), master peak 0.989 (no clipping), vocal not buried by the beat (-16.2 vs -17.7 dBFS alone); hot vocal + hot beat untouched.

Existing projects get louder when reopened if their takes were quiet. No project, preset, or archive schema changed. The preview-render cache key now includes `AutoLevel.VERSION`, so old cached previews are not reused.

### Fader range: -48 dB to +9 dB for every layer
The volume fader was 0 to 150% (+3.5 dB at most). It is now a dB slider from -48 dB (bottom = silence) to +9 dB, with a dB readout, in both the mixer strip and the track screen. It applies to every layer (vocal, beat, choir) and to clip volume automation. Stored volumes stay linear (1.0 = 0 dB), so projects and `.onion` archives load unchanged; values above +9 dB are clamped. Native clamp: `kFaderMaxLinear` in `mixer.h`, mirrored by `VolumeScale.kt`. Checked on the host: a +9 dB boost stays under full scale through the master limiter.

## 2. No two effects or presets sound alike

The old audit only flagged renders that were identical to 1e-5. A limiter preset that differed by 0.14 distance units passed it.

`tests/fx_unique_test.cpp` compares every effect and preset (101) pairwise at the amount the app starts it at, plus same-effect presets at slider positions 25 / 60 / 95, using a perceptual proxy (mid and side band energy, level envelope, level, and the same for the processed-minus-dry residual, on a vocal+drum signal and on a phrased vocal with a noise floor).

| | Closest pair before | Closest pair now |
|---|---|---|
| Starting amounts (all 101 items) | 0.14 (Limiter: Transparent peak ~ Firm ceiling) | 2.21 (limit 2.0) |
| Same effect across the slider | 0.00 (Stereo: Natural width = Wide vocal at 95) | 1.35 (limit 1.0) |

What changed (`cpp/fx.cpp`; preset names and settings are untouched, so saved projects still load, but these presets now sound different):

- **Limiter**: Transparent peak (gentle, slow release), Loudness catch (+3.5 dB drive, lower threshold), Firm ceiling (fast brick-wall with a tanh soft clip in front).
- **Stereo width**: each preset has its own width ceiling; Natural width and Wide vocal used to hit the same 2.4 cap and become identical.
- **Vocal depth**: three tonal voicings (the old ones were about 1 dB apart at the default amount); Smooth lead now really tames presence and air, as its comment said.
- **Reverb**: Large hall (lively), Cathedral (very long, late, dark), Long and narrow (band-limited, near-mono tail), Stereo width (bright, widened tail).
- **Bass**: four voicings (Warmth, Deep bass around 75-110 Hz, Bass lift around 165-230 Hz with brighter harmonics, Massive deep with a 55 Hz shelf), not four levels.
- **Echo**: per-preset repeat filtering and feedback; Slapback is one repeat, Resonant buzz rings, Coin drop darkens fast, Slinky wobbles in pitch.
- **Chorus** (Subtle double / Wide / Thick with a third voice), **Flanger** (Jet plane uses negative feedback), **Auto-wah** (Quack is fast and high-Q), **Lo-fi tape** (VHS: dull, flutter, dropouts; Warped: big slow wobble), **Vinyl** (sparse vs dense crackle), **Parallel compression** (presets no longer collapse at low Amount).

## Tests

`bash app/src/main/cpp/tests/run_host_tests.sh`: ALL PASS (run after the final native changes). It includes the click-free test (161 transitions, 0 clicks, block-size invariant), sensitivity, real-time and offline-render tests, the uniqueness test (`fx_unique_test.cpp`, 103 items), the configuration test (`fx_config_unique_test.cpp`, 49 chips and Pro cards: no dead settings, no near-duplicates, no dead slider tops) and the loudness test. The mixer clamp test was corrected to use a quiet signal (the master limiter sits after the mix). No allocation, lock or wait was added to the audio thread.

## Not verified (needs device test)

- **Needs a Gradle build:** nothing Kotlin has been compiled (no Android SDK or Kotlin compiler in the work environment). `engine.cpp` and `jni.cpp` edits mirror code that did compile in the host build (`offline.cpp`). Run `./gradlew testDebugUnitTest`, which includes `AutoLevelTest`, `FxStrengthTest` and `PlanLimitsTest`.
- **Needs listening on a phone:** the curve change in `OboeAudioEngine.fxArgs` (see the section on heavier effects), the new echo presets (Quarter note, Sixteenth note), and the phone and bass level changes.
- Targets (-14 / -15 dBFS, +15 dB cap, -1.5 dBFS ceiling) and every preset voicing need listening on a phone. The distance metric is a proxy: it shows presets differ, not that they sound good.
- The lift is computed from the source audio. Effects that add a lot of level (heavy bass, reverb) can still push the sum into the master limiter.

## Playhead drag scrolls the timeline at the edges (StudioTimeline.kt)
Dragging the playhead knob into the last 56 dp at the track-label edge (going back) or at the phone's right edge (going forward) now scrolls the timeline continuously, up to 20 px per frame, faster the deeper the finger is in the zone. It keeps scrolling while the finger is held still, and the playhead keeps seeking to the spot under it as the content moves. Before, it only nudged 16 px per finger-move event and stopped when the finger stopped. Same behaviour as dragging a clip or crop handle. Not compiled or tried on a device.

## Heavier effects from a few slider steps
- `OboeAudioEngine.fxArgs` (the one place live playback and exports both take their effect settings from) now uses `100 * value^0.36` for strength effects, up from `value^0.82 * 1.08`. Control value 20 -> 56, 50 -> 78, 100 -> 100 of the DSP range. Pitch/frequency/rate effects (ring mods, sweeps, voice characters, wah, high-pass) use `100 * value^0.71` so their pitch does not shift. Explicit Mix: `100 * mix^0.29`.
- Effect sliders are bent harder (`SLIDER_CURVE` 0.5 -> 0.4): a thumb at 10% = 40, 25% = 58, 50% = 76 before the curve above.
- Native default wet levels (used when an effect has no Mix of its own) raised: reverb .14 -> .32, echo .12 -> .30, chorus .28 -> .55, saturation .22 -> .45, stereo .45 -> .70, bass .75 -> .90.
- Live playback, preview and export all go through the same code, so recorded takes and live playback sound the same. Live mic monitoring while recording is not run through track effects (unchanged).
- Host suite still ALL PASS (click-free transitions, sensitivity, uniqueness: closest pair 2.29). `FxStrengthTest.kt` has not run on the JVM yet (needs a Gradle run). Existing projects and presets will sound different at the same slider positions; nothing stored changed.

## No dead controls, no duplicate sounds (FxCatalog.kt, Effects.kt, fxArgs, fx.cpp)

`tests/fx_config_unique_test.cpp` renders every chip and Pro card the FX page sends, with its real levels and mixes, through the same slider mapping the app uses. Before this change it found:

- **A dead top of the slider.** The old strength curve reached its clamp of 100 at slider 78, and the mix curve at about 88. From there to 100 nothing changed for any effect. Telephone at 80, 90 and 100 was identical. The curve is now `100 * value^0.36` (`mix^0.29` for mix, `value^0.71` for the straight curve), which reaches 100 only at 100. The test flags any configuration that sounds the same at 80 and 100.
- **Four chips that were exact copies.** "Beat Sync 1/8" = "8th Note", "Beat Sync Ping-Pong" = "Ping-Pong", "Beat Sync 1/4" = "Dotted Quarter", "Beat Sync 1/16" = "Slapback". The two plain chips "8th Note" and "Ping-Pong" are removed. The synced presets are relabelled to what they are: "Beat Sync 1/4" was Dotted quarter (1.5 beats) and "Beat Sync 1/16" was a fixed 110 ms Slapback. New presets "Quarter note" (1 beat) and "Sixteenth note" (0.25 beat) in `kEchoTimes` (fx.cpp) back them.
- **Near-copies.** Bass card (bass 50 Warmth) and Warm Bass (55 Warmth) were 0.38 apart. Telephone, Old Phone and Tiny Handset were 0.26 to 0.79 apart. Triplet Bounce and Slinky were 1.95 apart. Levels were moved: Bass card 40, Warm Bass 90, Light Phone 10, Old Phone 30, Telephone chip 60 (PRESET_AMOUNT), Tiny Handset 100. Triplet Bounce went from 45 to 60 mix 22.

Result: 49 configurations, 0 dead, 0 dead tops, closest pair 2.06 (limit 2.0). Saved projects still load. Presets that were saved keep their names; the chips that were removed were not saved. A project that stored a Telephone or Warm Bass level keeps that level, but the card's default in the picker is now different.

Tests: `FxStrengthTest.kt` now also asserts the top of the slider still changes the sound. It also fixes a wrong claim in the old doc: the old curve gave 47.5 at control value 20, not the 57 that was written, so the old `aSmallControlValueIsAlreadyHeavy` test would have failed. The new curve gives 56 there.

**Needs device test:** not compiled, and not listened to on a device. Pan presets Hard Left and Hard Right are the same effect mirrored and are not covered by the test (pan is not an FxChain effect).
