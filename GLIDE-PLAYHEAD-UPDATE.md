# Playhead and track glide: update

Changes in `app/src/main/java/com/dfox/onion/ui/studio/StudioTimeline.kt` and `ui/screens/StudioScreen.kt`.

- Glide is time-based (`1 - exp(-dt / 0.06 s)`), so it runs at the same speed on 60, 90 and 120 Hz screens. Before, it was a fixed 0.12 per frame.
- A seek or loop still jumps, but the threshold is now 0.6 s (was 0.3 s), so normal engine timer jitter no longer causes a visible stick-and-jump.
- The track scroll is rounded, not truncated, and the playhead is drawn from the same applied scroll value, so track and playhead stay in step by under a pixel.
- The top time readout shows the same smoothed clock as the playhead while playing or recording (`ReadoutClock`), so it no longer jumps against the track. It updates at most once per 0.1 s step.

Not changed: the playhead still pins to the left and right edges of the track area while the position is outside it, and the lifted-clip edge scroll still uses fixed steps.

Needs device check: glide feel on a 120 Hz phone, and that the readout matches the playhead during recording.
