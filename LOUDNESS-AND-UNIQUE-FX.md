# Loud vocals and beats, and no two effects that sound alike

## 1. Vocals and beats come out loud (auto level)

Before: nothing set a track's level. A quiet mic take or a quiet instrumental stayed quiet, and the master limiter only caught peaks.

Now each track gets one constant lift when its audio loads (`cpp/loudness.h`, called from `Engine::setAutoLevel` / `OfflineRender::setAutoLevel`, on the loader thread, never the audio thread):

- Level is the gated RMS (100 ms blocks; blocks under -55 dBFS and under -10 dB of the mean are ignored, so gaps between phrases do not count).
- Targets: vocal -14 dBFS, beat -15 dBFS, choir voice -19 dBFS (`AutoLevel.kt` mirrors the constants).
- The lift stops at the target, at +15 dB, or where the 99.9th-percentile peak would pass -1.5 dBFS. One plosive or click cannot hold a take down; the master limiter takes the top 0.1%.
- It never turns anything down. An already-loud, mastered beat keeps unity.
- It sits after the track's effects and under the fader, so the fader (0 to 150%) works as before. The same code runs in live playback, preview renders and exports, so they match.

Host result (`tests/loudness_test.cpp`): quiet vocal + quiet beat mix -26.0 -> -14.0 dBFS RMS (+12 dB), master peak 0.989 (no clipping), vocal not buried by the beat (-16.2 vs -17.7 dBFS alone); hot vocal + hot beat untouched.

Existing projects get louder when reopened if their takes were quiet. No project, preset, or archive schema changed. The preview-render cache key now includes `AutoLevel.VERSION`, so old cached previews are not reused.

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

`bash app/src/main/cpp/tests/run_host_tests.sh`: ALL PASS, including the existing click-free test (161 transitions, 0 clicks, block-size invariant), sensitivity, real-time and offline-render tests, plus the two new ones. No allocation, lock or wait was added to the audio thread.

## Not verified

- Nothing was compiled for Android (no NDK/Oboe/JNI headers or Gradle download here). `engine.cpp` and `jni.cpp` edits mirror code that did compile in the host build (`offline.cpp`); the Kotlin changes and `AutoLevelTest.kt` were not compiled or run.
- Targets (-14 / -15 dBFS, +15 dB cap, -1.5 dBFS ceiling) and every preset voicing need listening on a phone. The distance metric is a proxy: it shows presets differ, not that they sound good.
- The lift is computed from the source audio. Effects that add a lot of level (heavy bass, reverb) can still push the sum into the master limiter.
