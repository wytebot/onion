# Beat import performance fix

- Supported PCM/float WAV beats are copied byte-for-byte into the app's audio directory instead of being decoded and re-encoded by MediaCodec. The native WAV reader already accepts PCM 16/24/32-bit and float32 sources, so this removes an unnecessary full-file decode pass for WAV imports.
- WAV copying reports progress while bytes are copied. Compressed formats continue through MediaCodec and report decoder progress.
- The PCM16 decoder hot path now performs one bulk byte copy and scans the source buffer for peak level, avoiding an intermediate `ShortArray` and a second copy.
- Decoder input-buffer polling is non-blocking so it does not add an avoidable 10 ms wait on every input cycle.
- Import progress now identifies decoding vs. timeline insertion and surfaces the underlying import error when available.

Compressed formats still require decoding into the PCM WAV format consumed by the native audio engine; their import time depends on the device decoder and source duration. The fast path specifically eliminates that conversion for supported WAV files.
