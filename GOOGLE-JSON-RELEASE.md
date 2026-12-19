# google-services.json in the root, and release builds

## google-services.json
- Put `google-services.json` (or `google.json`) in the project root, next to `settings.gradle.kts`. Not in `app/`.
- `app/build.gradle.kts` reads `api_key[0].current_key` and the `client_type 3` OAuth client from the entry for package `com.onion001.studio`.
- Missing file: debug builds warn and fall back to `onion.firebaseApiKey` / `onion.googleWebClientId` in `gradle.properties`. `assembleRelease` and `bundleRelease` fail.
- The file holds public identifiers only, so it can be committed. If you keep it out of git, add it as the `GOOGLE_SERVICES_JSON` secret.
- If `client_type 3` is missing, enable Google sign-in in Firebase Auth and register SHA-1/SHA-256 for debug, upload and Play signing keys, then download the file again.

## Where release APK and AAB are produced
- CI (recommended, nothing is compiled locally yet): Actions > "Release build (APK + AAB)" > Run workflow, enter a versionCode above your last upload. Needs secrets ONION_KEYSTORE_BASE64, ONION_KEYSTORE_PASSWORD, ONION_KEY_ALIAS, ONION_KEY_PASSWORD.
- Local: Android Studio (JDK 17, NDK, CMake 3.22.1) then
  `ONION_KEYSTORE_FILE=/path/upload.jks ONION_KEYSTORE_PASSWORD=... ONION_KEY_ALIAS=... ONION_KEY_PASSWORD=... ./gradlew assembleRelease bundleRelease`
- Outputs: `app/build/outputs/apk/release/app-release.apk`, `app/build/outputs/bundle/release/app-release.aab`, `app/build/outputs/mapping/release/mapping.txt`.
- Upload the AAB to Play. The APK is for sideload testing and is signed with the upload key, so its SHA-1 must be registered in Firebase.
