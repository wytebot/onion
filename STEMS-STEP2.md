# Export step 2: stems

## What a stem is
One file per track that the mix actually plays, each rendered alone with its own volume, pan, FX chain, clip trim and fades, and volume automation. The files are delivered together in one zip, `<project>-stems.zip`.

Which tracks get stems (`audibleStemTracks` in `data/Model.kt`):
- If any track is soloed, only soloed tracks get stems.
- Otherwise every unmuted track gets a stem.
- Tracks with no audio are skipped.

Muted tracks are not exported, so a stem always matches what you hear in the mix.

## Length and alignment
Every stem is padded to the full mix length (the same total the mix uses), so all stems start at zero and line up in a DAW. Frames past a track's end are silence.

## Formats
The format chips apply to stems too: WAV, M4A or MP3 (when the MP3 encoder is in the build). Each stem is encoded separately and the intermediate WAV is deleted.

## What changed
- `engine.cpp`, `engine.h`: the offline render is now one helper, `renderOffline`. `exportMix` uses it with no filter, and the new `exportStem(trackId, path)` uses it with only that track. The stem's length comes from a mixer holding every track, so it matches the mix exactly. The live transport and mixer are not touched.
- `jni.cpp`, `NativeBridge.kt`: `nExportStem`.
- `AudioEngine.kt`, `OboeAudioEngine.kt`, `SwitchingAudioEngine.kt`, `StubAudioEngine.kt`: `exportStem`.
- `OnionViewModel.kt`: `exportMix` and `exportStems` share one `exportRender` path. The premium gate, MP3 check, render and share/save steps are the same. `renderMix` and `renderStems` are separate, and `encodeTo` handles WAV to M4A or MP3.
- A stems export does not mark the project finished and does not replace its library mix, because the library plays one audio file.
- `ReviewScreen.kt`: "Save stems (zip, one file per track)" and "Share stems" buttons.
- Tests: `StemSelectionTest.kt` covers the selection rule.

## Verification done here
- `renderOffline` compiles on its own (extracted into a harness with `mixer.h` and `wav.h`). The full `engine.cpp` could not be compiled because the Oboe headers aren't in this sandbox.
- Kotlin was checked by reading and bracket balance only.

## Not verified (needs a device)
- Sum check: with all stems at unity gain and no FX, their sum should match the mix. Check this on a real project.
- Stem length equals mix length in a DAW.
- Export time and memory for a long project with many tracks. Stems are rendered one after another, each with its own offline pass.
- Zip opens on desktop and on Android's Files app.
- Behaviour when a track has FX that have a tail beyond its end (the tail is included, as in the mix).

## Still open in the phase 2 list
Rendered preview, background exports with a foreground service, export queue recovery, and the Android production items.
