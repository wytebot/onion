# Export step 1: MP3

## What changed
- `app/src/main/cpp/mp3.h`, `mp3.cpp`: native encoder. Reads our 16-bit WAV render in chunks, encodes with LAME at 192 kbps CBR (joint stereo, quality 2), writes to `<dst>.tmp` and renames on success. A failed encode leaves no partial file.
- `CMakeLists.txt`: builds LAME only when `app/src/main/cpp/third_party/lame` exists (`include/lame.h` and `libmp3lame/lame.c`). Without it, the build succeeds and MP3 is hidden.
- `jni.cpp` and `NativeBridge.kt`: `nMp3Available` and `nEncodeMp3`.
- `audio/Mp3Encoder.kt`: `Mp3Encoder.available` and `wavToMp3`, plus `mixMime()` for WAV/MP3/M4A.
- `OnionViewModel.exportMix`: `mp3` goes through the same gate as the other formats (premium check, render, then encode). If MP3 is unavailable it says so before rendering. The project records `mixFormat = "mp3"`, and share uses `audio/mpeg`.
- `ReviewScreen.kt`: the MP3 chip appears only when the encoder is present. The save dialog uses the matching MIME type.
- `app/src/test/.../Mp3MimeTest.kt`: MIME mapping test.

## To enable MP3 on device
1. Unpack LAME 3.100 into `app/src/main/cpp/third_party/lame`.
2. Make sure the LAME C files compile for Android. LAME's autotools `config.h` is not included here. The `onion_lame` target defines a few HAVE_* macros. Add a `config.h` if the compiler asks for one.
3. Build. CMake prints "LAME found, MP3 export enabled".

## Verification done here
- `mp3.cpp` compiles with `-fsyntax-only` both with and without `ONION_HAVE_LAME`. The LAME check used a stub header with the same signatures, so it confirms the calls are shaped correctly, not that LAME works.
- Kotlin was checked by reading and bracket balance only. No kotlinc or Android SDK here.

## Not verified (needs a device)
- Real LAME encode output: decode a file with an external player and check length, gain and stereo image against the WAV.
- Encode time on a long take (the encoder runs off the UI thread on `Dispatchers.Default`).
- Behaviour on mono projects, and on very short renders (under one frame).
- Whether the library tab plays `mixFormat = "mp3"` in its player.

## Still open in the phase 2 list
Stems, rendered preview, background exports with a foreground service, export queue recovery, and the Android production items (deep links, notifications, release signing, Firebase, crash recovery) are not started in this step.
