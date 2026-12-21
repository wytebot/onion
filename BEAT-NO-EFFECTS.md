# Beats take no effects

- Clip menu: the "FX" item is no longer shown for beat clips (`StudioScreen.kt`, the clip menu list).
- `Track.audibleEffects` (`data/Model.kt`) is empty for a beat track. Everything that reads a track's effects for audio uses it instead of `effects`: live playback push (`OboeAudioEngine.pushEffects`, `bakeSteps`), the offline export (`OfflineRenderer`), and the preview cache key (`RenderedPreview`). A beat with effects stored in an old project is therefore silent to the effects.
- Test: `app/src/test/.../data/BeatEffectsTest.kt`.

Not verified: Kotlin was not compiled here (no Android SDK). Run `./gradlew testDebugUnitTest` and the GitHub Actions build.
