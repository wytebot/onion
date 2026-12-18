# Voloco-style clip fade editor

- Track menu now opens a dedicated Fade In / Fade Out bottom sheet.
- Fade In and Fade Out are independent duration controls, each limited to 0–2000 ms and the available trimmed clip duration.
- A live curve preview updates as the controls move.
- Slider changes update the native track clip-edit state immediately; the C++ mixer already applies the fade envelopes sample-by-sample, including FX tracks.
- Offline export uses the same native engine mixer, so the fades are included in mix and stem exports.
- Opening the fade editor creates one project history checkpoint. Continuous slider movement does not flood Undo history; Undo/Redo restores the pre-edit and post-edit fade state.
- Auto Fade remains available as a quick preset. Reset clears both fades.

Android Kotlin compilation could not be verified in this environment because Gradle 8.9 is not cached and the wrapper could not reach services.gradle.org. Native host effect/denoise tests passed.
