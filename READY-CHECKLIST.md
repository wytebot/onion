# Onion native: what is wired, and what is still needed

## Wired in this step
- **Effect audit** (`app/src/main/cpp/tests/fx_audit_test.cpp`). Runs all 35 effects (101 presets) through the real FX chain on the PC, on a quiet and a hot test signal, at three block sizes.
  - Found and fixed: autowah, phaser and the three sweep filters updated their filters on a grid that restarted each block. Live playback (variable callback sizes) and export (fixed blocks) could sound different. They now use a running sample clock. The default 4096-frame export path is unchanged.
  - Found and fixed: compressor "Massive" was identical to "Heavy". Vocal depth ignored its presets.
  - Found and fixed: the limiter was never exercised by the test material. The hot pass covers it.
  - Result: 0 failures, 0 identical presets. The new preset settings are proposals; they still need listening.
- **Deep links**: `onion://project/<id>` opens that project's Review screen. Only well-formed ids pass, and the project must exist on the device. Export notifications open their project this way.
- **Crash recovery**: on an uncaught Java/Kotlin exception, a crash report is written and every project is saved (bounded to 1.5 s). The next launch tells the user their work was saved.
- **Release signing**: keystore and passwords come from `-P` properties or `ONION_KEYSTORE_*` environment variables. Nothing secret is in the repository. A release build without them fails with a clear message.
- **CI** (`.github/workflows/android.yml`): runs the native host checks, then the JVM unit tests, then the debug build, on every push and pull request. `app/src/main/cpp/tests/run_host_tests.sh` runs the native checks locally.
- Compiler warnings in the FX code are cleared.

## Blocking: the app will not run or build yet
1. **Kotlin and Compose have never been compiled.** Every Kotlin change in this project was checked by reading and bracket balance only. Expect a first round of compile errors. Run `./gradlew assembleDebug` and fix them.
2. **Native engine not compiled for Android.** `engine.cpp`, `mixer.cpp`, `jni.cpp`, `vocal.cpp` and `wav.cpp` have not built against the NDK. Only `fx.cpp`, `denoise.cpp` and the render helper compiled on the PC. Build for arm64-v8a, armeabi-v7a and x86_64.
3. **Gradle wrapper jar is missing** from the source zip. CI now generates it (`.github/workflows/android.yml`, step "Generate Gradle wrapper jar if missing"), then runs `./gradlew --version` to confirm it works. To keep it, download the `gradle-wrapper` artifact from a green run and commit those four files. Locally: `gradle wrapper --gradle-version 8.9`.
4. **Server endpoints must be live.** `/api/billing/checkout`, `/status`, `/history`, `/api/account/delete`, and the webhook. The app fails closed without them.
5. **Set the deployed origins** in `gradle.properties`: `onion.legalBaseUrl` (the release build refuses the placeholder) and `onion.apiBaseUrl` if it differs.
6. **Firebase**: put `google-services.json` (package `com.onion001.studio`) in the project root, next to `settings.gradle.kts`. The build reads the API key and web client id from it; release builds fail without it. Also register the SHA-1 and SHA-256 of the debug, upload and Play signing keys. Without this, Google sign-in fails.
7. **Keystore**: create an upload key and keep it out of the repository. The release APK and AAB are built by `.github/workflows/release.yml` (Actions > Release build > Run workflow) or locally with `./gradlew assembleRelease bundleRelease`; outputs are in `app/build/outputs/apk/release/` and `app/build/outputs/bundle/release/`. Build with `-Ponion.keystoreFile=... ONION_KEYSTORE_PASSWORD=...` (see `build.gradle.kts`).
8. **MP3 export** needs LAME 3.100 unpacked at `app/src/main/cpp/third_party/lame`. Without it the MP3 option stays hidden.

## Blocking: money and policy
9. **Hosted checkout redirect** must be verified end to end in the Flutterwave sandbox. The app uses the `onion://billing/return` scheme. If the provider or browser rejects it, switch to a verified HTTPS App Link and publish the Digital Asset Links file for the release certificate.
10. **Google Play billing policy**: the app sells Pro plans through Flutterwave, outside Play Billing. Check this against Play's digital-goods rules before submitting. This is a business and legal decision, not a code change.
11. **Privacy policy, Terms and data-safety form**: they must cover microphone audio, the account, payments and the deletion flow.

## Quality: what decides whether the output sounds good
12. **Master bus has no limiter.** The mixer sums tracks with no master stage, and the WAV conversion hard-clips at full scale. Loud multi-track mixes will distort on export. Add a master ceiling and a loudness target, then tune by ear. This changes every export, so it needs listening tests first.
13. **Listening tests are not done.** Denoise was measured only on white noise. Real rooms, wind, hum and breath behave differently. The Auto Clean chain is not bit-identical to the web version; its thresholds were tuned on synthetic material.
14. **Preset settings to review by ear**: compressor "Massive" (new), vocal depth "Smooth lead" and "Forward and warm" (new). The harness only confirms they differ, not that they sound good.
15. **Native parity with the web DSP** is incomplete: the repair, steady and loud stages of Auto Clean, and breath and plosive repair specifics (see `NATIVE-WIRING-UPDATE.md`).
16. **Preview against export**: the preview and export now share one renderer, and the FX chain is block-size invariant. The full path (mixer, clip edits, automation, Oboe output) still needs a null test: export minus preview should be silent.
17. **Pitch correction** (PSOLA) and **de-clip** need checks on real voices for artifacts.
18. **Long takes**: the spectral denoiser makes three passes per channel. Benchmark on a phone for a ten-minute take.
19. **Latency**: calibrate on several devices and headsets. The calibration only works when the speaker reaches the microphone.

## Testing: on real devices
20. **Android versions 8 to 15**, and a range of manufacturers. Background export, the foreground service and its notifications behave differently across them.
21. **Audio routes**: wired and Bluetooth headphones, speaker, USB audio. Check monitoring, latency and the audio focus behaviour of the preview.
22. **Process death**: kill the app during a render, a recording and a checkout. Check the queue resumes once, and the crash notice appears.
23. **Low storage**: exports and recordings when storage is nearly full. The failure message must say so.
24. **Deep links**: tapping an export notification, and an `onion://project/<id>` link from another app.
25. **Accessibility**: TalkBack labels on the timeline and the FX controls. Large font sizes.

## Known gaps still open
26. **Native crashes** (C++ faults) are not reported. Add Crashlytics NDK or Breakpad, or accept that they show only as a process exit.
27. **Crashlytics or other crash reporting** is not integrated. It needs `google-services.json` for the Firebase project.
28. **Rendering progress** is indeterminate; the native renderer has no progress callback.
29. **Queue screen**: a full list of all jobs and their cancellation is not built. Only the current project's jobs show.
30. **Old exports and crash reports**: cleanup covers exports older than an hour. Crash reports are kept until the next launch, then removed.
31. **Audio output** is released when idle in the background. Some OEM builds may keep it open anyway.

## Suggested order
1. Get the debug build compiling (items 1 to 3), then run the device checks on the core flow: record, edit, preview, export.
2. Fix the master-bus limiter (12) and the listening tests (13 to 15). These decide quality.
3. Finish the server and account items (4 to 7, 9 to 11) before any paid release.
4. Run the device matrix (20 to 25) and fix what it finds.
