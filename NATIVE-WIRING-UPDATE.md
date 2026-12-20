# Onion Native — integrated wiring update

## Implemented in this pass
- Native offline vocal Auto Clean: cleanup/polish stage followed by key/scale-aware pitch correction and a production effect chain. Processing runs off the UI thread and preserves the untouched source take for restore.
- Native Denoise Voice operation using an adaptive background-noise gate. This is not yet a spectral-profile denoiser; the web implementation uses adaptive spectral denoising, so exact parity still requires a native spectral denoise implementation and listening tests.
- Native Auto Key Corrector using the C++ pitch-analysis/PSOLA path and the project key/scale.
- Free Auto Level operation.
- Auto tool sheet on the studio toolbar and corresponding clip/track menu actions; includes Auto Clean, Denoise Voice, Auto Key Corrector and Auto Level. Auto Fade is available in the clip/track action menu.
- Ported premium one-tap FX cards from the web FX page, including bass/punch, reverb, delay, panning, telephone and pitch-correction cards. Free users can audition Pro cards; using a Pro card marks the project as premium-used.
- Pro-use marker persisted in project JSON and .onion archives. Final mix export is blocked for a premium-used project unless the server-verified Pro entitlement is active. Preview remains available.
- Pro pricing copied from the web plan table: $0.50 daily, $1 weekly, $3 monthly, $34 yearly; USD/NGN selection and server-supplied USD/NGN rate display. Checkout sends the selected currency to the existing billing endpoint. Pro is activated only by the authenticated billing status response.
- Native preview transport and Android Storage Access Framework save-to-device export for WAV/M4A, plus share export.
- Phone-first effect response: native DSP receives a stronger nonlinear amount and wet-mix curve while the stored slider values remain unchanged, avoiding Compose slider feedback jumps.

## External configuration still required
- Set `onion.apiBaseUrl` in `gradle.properties` (or via `-Ponion.apiBaseUrl=...`) to the HTTPS origin of the deployed Onion web/API project. It cannot be inferred safely from the source ZIP.
- Set `onion.legalBaseUrl` to the deployed legal-page origin; the release build intentionally rejects the placeholder.
- Flutterwave server secrets, Firebase Admin credentials, webhook configuration and the server-side billing deployment must exist in the Vercel environment. They must never be placed in the APK.
- Google/Firebase public client configuration is present in Gradle properties, but the signing certificate SHA-1/SHA-256 for the actual debug/upload/Play signing keys must be registered in Firebase.

## Remaining parity / release work
- Native spectral denoise, breath/plosive-specific repair, de-clip and the web Auto Clean repair/steady/loud stages are not yet equivalent to the web DSP.
- Native export currently offers WAV and AAC/M4A. MP3, selectable bit depth/sample rate/bitrate, export queue recovery and background foreground-service export remain to be implemented.
- Native card checkout/OTP/PIN UI is not ported; the native app uses the web app's safer hosted Flutterwave checkout flow. Provider authorization remains on Flutterwave.
- Complete Android SDK/Gradle build, real-device audio stress tests, effect-by-effect listening tests, payment end-to-end tests and store signing are still required.
