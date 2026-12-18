#pragma once
#include <string>

namespace onion {

// True when this build contains a real MP3 encoder (LAME, compiled in via ONION_HAVE_LAME).
bool mp3Available();

// Encodes one of our own PCM16 WAV files to a constant-bitrate MP3. Writes to "<dst>.tmp" and renames on success,
// so a failed or interrupted encode never leaves a half-written file at dst. Blocking: call off the main thread.
bool encodeMp3(const std::string& srcWav, const std::string& dstMp3, int kbps);

}  // namespace onion
