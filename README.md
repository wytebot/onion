# Onion (native Android)

Native Android application: Kotlin, Jetpack Compose, and a C++ Oboe audio engine.
Package id `com.onion001.studio` (a new app id, so it does not install over the old Capacitor build). Bump `versionCode` past the last upload.

## Native Android studio
This is a Kotlin + Jetpack Compose + C++/Oboe Android application. The studio UI does not load the web app and contains no WebView/JavaScript runtime. Projects and audio are stored in app-private storage.

Library, Studio (transport, track controls, clip-position nudge, context actions), FX (35 effects, presets, amount, mix), Review/Export, Saved settings, Pro plans, Settings, Help and Legal are native screens. Projects persist locally as JSON. Account and payment operations still call the configured service APIs; hosted checkout/legal destinations may open an external browser, but they are not used to render the studio.

## Build
Open in Android Studio (Ladybug or newer, JDK 17) and run. CLI: `./gradlew assembleDebug` (the wrapper scripts are included; the binary `gradle-wrapper.jar` is not, so run `gradle wrapper --gradle-version 8.9` once, or use the included GitHub Actions workflow which does it for you).
The legal pages are in `legal/` (privacy, terms, subscriptions, permissions, copyright, delete-account, licenses, faq). Deploy that folder so it is served at `https://onion-seven-eta.vercel.app/legal/` (for a Vercel project, put it in `public/legal/`). `onion.legalBaseUrl` in `gradle.properties` already points there. Support contact: wytetechcompany@gmail.com.
The current source has not been compiled in this environment because the Android SDK and system Gradle are unavailable. Use the GitHub Actions workflow or Android Studio to perform the first build and device validation.

## Native audio engine
C++ in `app/src/main/cpp`: Oboe low-latency output + input, lock-free recording to WAV, multi-track mixer (volume, pan, mute, solo, offset), metronome, input monitoring, live input meter. Any imported audio is decoded to WAV by `AudioImporter`. Untested on a device — see notes below.
Headphones are required for input monitoring (checked on toggle, at record start and on unplug). "Calibrate mic timing" in Settings plays six clicks through the speaker and measures the round trip; the result is stored and used to trim takes.

## Track memory
Tracks are no longer decoded into RAM. Each track's audio is a memory-mapped 16-bit WAV at the engine's sample rate, so the OS pages it in from disk and can evict it. Recorded takes and PCM16 imports at the engine rate are mapped as they are; anything else is converted once to `<file>.r<rate>.cache.wav` next to the original (deleted with the project). Play, seek and record-start ask the OS to read tracks ahead. Never rewrite or truncate an audio file while its track is loaded (takes are written once under a unique name, so this holds today).

## Export
Review → "Export mix" renders all tracks offline (native per-track effects, volume, pan, mute, solo and offsets applied; no metronome) to a stereo 16-bit WAV, or encodes it to AAC (.m4a, 192 kbps) with MediaCodec, then opens the share sheet. Android has no MP3 encoder, so MP3 was replaced by M4A. The project is marked finished and keeps the path in `mixFile`.

## Effects (native)
All 35 effects in the catalogue are processed natively (`fx.cpp`, `vocal.cpp`; parameters ported from audio.ts / audio.worker.ts / vocalPro.ts). The chain runs per track, before the fader, in the web build's order. Echo, reverb, spring and the distant voice ring out past the end of the clip, and tails are included in exports.
- **Baked offline** (the original keeps playing until the render finishes, then the baked file swaps in; exports wait for it): Pitch (Natural = auto-tune to the project key/scale, otherwise a semitone shift from Amount) and the speed part of Super high / Baby voice. Baked files are cached next to the take as `<take>.fx-<hash>.wav`.
- **Approximations**: reverb, spring and distant-voice rooms are algorithmic (Freeverb-style, tuned to the presets' decay times), not the web's generated impulse responses; the spring's "boing" chirp is not modelled; the stereo effect omits the Haas delay; look-ahead is not used in the compressors, so no latency is added.
- Genre presets (17) and per-effect starting amounts (PRESET_AMOUNT) match the web build. Dragging Amount keeps the chosen preset.
- CPU (host benchmark, 48 kHz): a 5-effect vocal chain is ~2% of one core, all 12 core effects ~3%, 29 effects at once ~8%. A phone is several times slower, so very large stacks on many tracks can add up.

## Vocal polish, auto-tune and choir
`vocal.cpp` ports the web worker: YIN pitch detection, PSOLA retuning, in-key harmony voices with timing lock, constant pitch shift and the polish chain (DC removal, hysteresis clean-up, tone EQ, parallel compression, warmth, level lift, width, soft ceiling). Polish replaces the take with a polished copy and keeps the original so it can be restored; choir adds up to 8 harmony tracks next to the source.

## Account & Pro
Google sign-in uses Credential Manager and exchanges the token with Firebase over REST (no Firebase SDK). Pro status, checkout and account deletion follow BILLING-SERVER.md against `onion.apiBaseUrl` (default: the origin of `onion.legalBaseUrl`). Register this build's SHA-1 in Firebase (and the Play App Signing SHA-1 for store builds). Checkout opens in the browser and Pro is re-checked on app resume. Exports are not gated by Pro yet.

## .onion archives
Review → "Export editable project (.onion)" and Library → "Import .onion" use the web app's archive layout (project.json + audio/*.wav). Imports keep the first clip of each web track and the effect settings; web-only fields are ignored.

## Native timeline editing

The timeline now supports non-destructive trim-in/trim-out, independent fade handles, split/merge of adjacent split clips, track reordering, waveform seeking, clip nudging, slider zoom, and per-track linear volume automation. Clip trim/fade and automation parameters are stored in the project JSON and applied by the native Oboe mixer, including offline mix export.

See `NATIVE-REBUILD-STATUS.md` for the verification boundary and remaining device-test requirements.
