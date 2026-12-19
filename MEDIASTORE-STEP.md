# MediaStore publishing: Music and Downloads

## User-visible changes (Review screen)
- **Android 10 and later:**
  - **Save mix to Music** saves the finished mix into `Music/Onion`, so it shows up in music players. No picker, no storage permission.
  - **Save stems to Downloads** puts the stems zip in `Download/Onion`.
  - "Save mix to another folder…" and "Save stems to another folder…" keep the document picker for any other location.
  - A saved mix gets an **Open** button in the export list. The status line says where the file went, or that saving failed and Share still works.
- **Android 8 and 9:** nothing changes. Writing to shared storage there needs the legacy storage permission, so the picker stays the only save route.
- Share buttons are unchanged (FileProvider).

## Design notes
- The export service does the copy right after the render, so it works even if the app was closed while the job ran. This also fixes the old limit "saving to a picked location fails if the app was closed" for these two buttons. The picker route still has that limit.
- The item is inserted with `IS_PENDING = 1` and flipped to 0 after the last byte is written. A failed copy deletes the half-written item.
- `ExportJob` gained `publish` and `savedUri`, both stored in `queue.json`. Old queue files load fine (both default to off).
- If publishing fails, the job stays Ready with its file in app storage, and Share still works.
- Duplicate names: MediaStore adds " (1)" itself when the same name exists in the same folder.
- File and folder naming is a pure rule (`PublishNames.kt`) with JVM tests.

## What changed
- `export/PublishNames.kt` (new), `export/MediaStorePublisher.kt` (new)
- `export/ExportQueue.kt`, `export/ExportService.kt`, `export/ExportNotifications.kt`
- `OnionViewModel.kt` (`publish` flag, result notice, `openSaved`), `ui/screens/ReviewScreen.kt`
- Tests: `PublishNamesTest` (8 cases)

## Not verified
- **Nothing here was compiled or run.** There is no Kotlin compiler or Android SDK in this environment. I only checked that brackets and string templates balance in every edited file. Expect a first round of compile errors, as with the rest of the Kotlin code.
- On a device, check: the file appears in Music/Onion and in a music player; the stems zip appears in Downloads/Onion; the same name twice gets "(1)"; saving while the app is closed; Open after the file was deleted; low storage during the copy.
- Scoped-storage behaviour differs a little between manufacturers. Check on at least one Samsung and one Pixel.
- A mix saved to Music is a copy. Removing the export in Onion does not delete it from Music.
