# Export step 4: background exports and recovery

## What it does
- **Background export:** "Export" and "Save/Share" now queue a job instead of rendering inside the screen. A foreground service (`ExportService`, type `dataSync`) renders the job, so it keeps going after the user leaves the app. A progress notification shows while it works, and a notice appears when the file is ready.
- **Queue:** jobs are stored in `exports/queue.json` and rewritten on every change. Each job has a state (Queued, Rendering, Ready, Failed), an attempt count and, when ready, its file.
- **Recovery:**
  - If the process dies mid-render, the job is requeued on the next start. After two interrupted attempts it is marked Failed with "Tap Retry", so a crash can't loop forever.
  - A finished mix is written back to its project (finished, format, file) once the projects have loaded, so a job that finishes while the app is closed still shows up in the library.
  - An unreadable queue file is kept as `queue.corrupt.json`, not discarded.
- **Retry:** Review shows the job's status. Failed jobs get a Retry button. Ready jobs get a Share button.
- **Save to device:** if the app is open when the job finishes, the file is copied to the chosen location. If not, the file stays in the exports folder and Review offers Share. A SAF grant may not survive the Activity being closed, so the copy can fail. Review says so.

## Engine ownership
The audio engine moved from the view model to `AudioHost` (process-wide). It was released when the screen closed, which would have killed any export in progress. Preview renders and exports share `AudioHost.renderLock`, so they never render at the same time.

## What changed
- `audio/AudioHost.kt`: owns the engine and the render lock.
- `export/ExportQueue.kt`: job model, pure queue rules (`ExportQueueLogic`), persisted queue (`ExportHub`), status text.
- `export/ExportRunner.kt`: renders one job from the project saved on disk (mix or stems, Pro re-checked).
- `export/ExportService.kt`: foreground service that drains the queue, then stops.
- `export/ExportNotifications.kt`: channel, progress, ready and failed notices.
- `OnionViewModel.kt`: export and preview now use the shared engine and queue. Enqueueing saves the project first, since the job reads it from disk.
- `ReviewScreen.kt`: job status, Share and Retry buttons, and the notification-permission prompt on first export.
- `AndroidManifest.xml`: `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC`, `POST_NOTIFICATIONS`, and the service declaration.
- Tests: `ExportQueueLogicTest` covers recovery, ordering, write-back selection, trimming and status text.

## Verification done here
- Brackets and parens balance in every edited Kotlin file. The Kotlin compiler and Android SDK aren't in this sandbox.
- The queue rules are pure functions and have JVM tests. The JSON persistence, the service and the notifications are not tested.

## Not verified (needs a device)
- The export keeps running after the app is swiped away and after the screen is locked, across Android versions 8 through 15.
- The foreground service starts without a "not allowed to start" error. Android restricts starting foreground services from the background, so the start is only called from the app's own screens.
- Notification permission flow on Android 13+.
- A process kill during render: the job is requeued once, then marked Failed.
- Save to device after the app was closed: expected to fail and say so.
- Long-running dataSync limits on Android 15 (a total time cap applies to this service type).

## Known gaps
- Old exported files stay in the exports folder. Nothing deletes them yet.
- The engine keeps its audio output open while the app is in the background. Closing the output stream when idle would save battery.
- Queue management UI (cancel a queued job, see all jobs) is not built. Only the current project's latest job is shown.

## Still open in your list
The effects audit and the testing items, then the Android production items (deep links, release signing, Firebase, crash recovery) and the rest of the phase 2 list.
