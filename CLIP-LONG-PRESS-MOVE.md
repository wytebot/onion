# Clip long-press move gesture

- Tap a waveform clip to select it and seek within it.
- Press and hold on the waveform, then drag horizontally to move the clip in time.
- The waveform receives a highlighted border and the helper label changes to “Moving clip…” while dragging.
- Ordinary horizontal drags no longer shift the clip, leaving timeline scrolling available.
- The track overflow (⋮) button remains the entry point for clip actions, including Time Shift where provided.

The gesture calls the existing `nudgeOffset` ViewModel operation incrementally, preserving the track's audio, effects, trims, fades, and automation. The current ViewModel constrains offsets to -2000..2000 ms.
