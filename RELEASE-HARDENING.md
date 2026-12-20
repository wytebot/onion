# Release and data-safety changes

These are the behaviour changes from the hardening pass. Each one is also listed under "Needs device test" so nothing is treated as verified until it has run on a phone or in CI.

## Release build (`app/build.gradle.kts`, `.github/workflows/release.yml`)
- A release task (assemble, bundle, install or package, for the app) is refused unless the keystore exists and is non-empty, and the store password, key alias and key password are set. The message lists every problem.
- The release workflow checks the four secrets by name, then verifies the decoded keystore with `keytool` before the build starts.
- **Needs CI run:** a release with no secrets should fail with the named-secret message, and a release with secrets should produce a signed APK and AAB.

## Export service (`export/ExportService.kt`, `export/ExportQueue.kt`, `OnionViewModel.kt`)
- If Android refuses to start the export service (the app was in the background), the job stays queued and the user gets an "Export paused: open Onion to finish your export" notice. No crash.
- Queued exports left from the last session resume only once the app is in the foreground.
- On Android 14+, if the system stops the service for its time limit, the job that was rendering goes back to the queue and the user gets the same notice. The drain lock is released so later exports still run.
- A cancelled render is no longer recorded as "Failed".
- **Needs device test:** Android 12+ (switch apps during the Pro check, then reopen); Android 14+ with a long export.

## Project saves (`data/AtomicFile.kt`, `data/ProjectStore.kt`)
- A project is written to a temporary file, synced, then moved over the old file. If the write fails, the previous saved version is kept.
- A failed save shows "Couldn't save your project: storage problem". The project stays marked as unsaved and is saved again on the next change. An export is not started from a project that could not be saved.
- `AtomicFileTest.kt` covers the normal replace, a failed replace that keeps the old file, and a first save that fails.
- **Needs device test:** a full storage device, if one can be arranged.

## Archive import (`data/OnionArchive.kt`)
- Audio entries must be single plain file names directly under `audio/`. Entries in folders, with `..`, or with control characters are ignored; the rest of the archive still imports.
- Any failure removes the audio written so far, and the user sees "Couldn't open this archive". A file that is not an archive still shows "That isn't a valid Onion archive".
- Plan limits apply to imported tracks (see PLAN-LIMITS.md).

## Late takes (`OnionViewModel.commitTake`)
- A take that arrives when the plan no longer allows a new layer is deleted, and the user is told why. No file is left behind.

## Force-unwraps (`ui/OnionApp.kt`, `ui/screens/AccountScreens.kt`, `ui/studio/StudioTimeline.kt`, `audio/AudioImporter.kt`, `audio/AacEncoder.kt`)
- The app code no longer has force-unwraps. Unexpected navigation arguments become an empty id, which the screens treat as "not found".
- Decoder and encoder buffer failures now raise an explicit error. Import shows "Couldn't read that audio file"; export reports a failed export.
- **Needs device test:** a bad deep link to a project or a result screen.
