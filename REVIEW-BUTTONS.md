# Review page: Download, Save, Onion Pro

- Review now has three buttons: **Download** (mix onto the device: Music/Onion on Android 10+, a folder picker on older Android), **Save** (renders the mix and keeps it under Finished), **Onion Pro**.
- Removed: Preview mix, Save mix to another folder, Share rendered mix, all stems buttons, Export editable project (.onion). The Exports status list stays (progress, Cancel, Retry, Remove).
- Save shows "Saving your song…" while it renders, then returns to the library on the Finished tab with the song listed (`OnionViewModel.saveToFinished`, `showFinished`).
- Download keeps the old behaviour of also moving the project to Finished, and opens the result page when done.
- Not built or run on a device (no Gradle here).
