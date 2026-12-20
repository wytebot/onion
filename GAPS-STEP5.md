# Gap fixes: queue control, storage, battery, feedback, audio focus

## User-visible changes
- **Export list per project (Review):** every export for the project (up to five, newest first) with its status.
  - Queued jobs: **Cancel**.
  - Rendering jobs: a progress bar. They can't be cancelled, because the native render has no cancel point.
  - Ready jobs: **Share**.
  - Failed jobs: **Retry**.
  - Finished jobs: **Remove** (removes the record only).
- **Preview progress:** a progress bar shows while the preview renders.
- **Audio focus for preview:** a phone call or another app that takes audio focus stops the preview, and the button returns to "Preview mix".
- **Storage cleanup:** export files that no job or project refers to, and that are older than one hour, are deleted. Project archives (.onion) are never touched.
- **Battery:** when the app stops and nothing is playing, recording or exporting, the native audio output is released. It returns on the next start, or just before the next render.

## Design notes
- `AudioHost.suspendOutputIfIdle` takes the render lock first. It can't release the engine while a preview or export is using it.
- Lock order is always render lock, then output lock. Nothing takes them in the other order.
- `ensureOutput` runs inside the render lock before every render, so a render always has a live engine.
- `ExportCleanup.staleFiles` is a pure rule, separated from file access so it can be unit tested.
- Queue rules (`cancelQueued`, `removeFinished`) are pure and tested on the JVM.

## What changed
- `audio/AudioHost.kt`: output suspend and resume, lifecycle observer (ProcessLifecycleOwner), lock order.
- `audio/RenderedPreview.kt`: `PreviewPlayer` takes audio focus and reports focus loss.
- `export/ExportQueue.kt`: `cancelQueued`, `removeFinished` (pure and hub).
- `export/ExportCleanup.kt`: new. The rule and the sweep.
- `export/ExportRunner.kt`: `ensureOutput` before rendering.
- `OnionViewModel.kt`: cancel, remove, sweep after each queue change, preview uses `ensureOutput` and the focus-aware player.
- `ReviewScreen.kt`: export list, progress indicators.
- `build.gradle.kts`: `lifecycle-process` for ProcessLifecycleOwner.
- Tests: `ExportCleanupTest` (four rules), plus cancel and remove cases in `ExportQueueLogicTest`.

## Verification done here
- Brackets and parens balance in every edited Kotlin file. No Kotlin compiler or Android SDK is available in this sandbox.
- Pure rules have JVM tests. Nothing else has been run.

## Not verified (needs a device)
- Output release and resume: the engine comes back after the app is backgrounded for several minutes, and a preview or export started right after resume works.
- Battery: measure idle drain with the output released versus held.
- Audio focus: start a preview, then take focus with a call or another app's player.
- Cleanup: an old export deleted, and a shared file still usable while the share sheet is open.
- Progress bars appear and disappear on the right transitions.

## Known limits
- Rendering progress is indeterminate. The native renderer has no progress callback, so an exact percentage would need a native change.
- A job that is already rendering can't be cancelled.
- Saving to a document location still fails if the app was closed before the job finished. Review says so, and Share works.
- On devices where the OS kills background audio before ON_STOP fires, output release is skipped and the engine stays open, as before.

## Still open
- The effects audit and the testing items.
- Android production items: deep links, release signing, Firebase, crash recovery.
