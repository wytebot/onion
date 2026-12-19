# Item 12 — Studio UI & gesture fixes
- Negative start (`StudioTimeline.kt`): crop-start handle and its hit zone are clamped to 8 dp from the lane's left edge. `previewTrack` drops the inaudible head (`-offsetMs`) on the first drag, so audio doesn't move.
- `ClipMenuOverlay`: tap guard 500 ms -> 150 ms (`TAP_GUARD_MS`).
- Solo: "S" button beside Mute in `TrackRow` (`TimelineActions.onSolo` -> `vm.toggleSolo`); SOLO chip + Pan slider (snaps to centre, L/R readout) per track in `MixerCard`. New `vm.setPanLive` shares the gesture's undo snapshot.
- `StudioScreen`: Calibrate mic requests RECORD_AUDIO first (same flow as `SettingsScreen`).
- `LiveRow` now renders where the take will land (after the last non-beat layer), so stopping swaps it for the new row without shifting anything above; it also calls bringIntoView when recording starts.
