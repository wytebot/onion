# Studio history and track crop controls

- Added per-project Undo and Redo stacks (up to 60 project snapshots each).
- Undo/Redo restore the project snapshot, refresh the native engine, and persist through the existing project save path.
- Added Undo and Redo actions to the studio top toolbar; they disable when their respective history stack is empty.
- Added a track Crop mode in the toolbar. It focuses the selected track and highlights its existing IN/OUT trim controls. Those trim values are already passed to the native engine and rendered/exported non-destructively, so restoring the values restores the audio.

## Current limitation
The crop UI in this update highlights the existing IN/OUT trim sliders; it does not yet implement the requested full-height draggable vertical guide handles across the waveform lane. The underlying trim operation is reversible and covered by Undo/Redo, but the guide-handle interaction remains to be implemented.
