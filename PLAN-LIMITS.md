# Free vs Pro track limits

## The rules

- **Free:** one beat and one layer. A layer is any vocal or choir track; the beat is not a layer.
- **Pro (any paid plan):** up to 12 layers, the same as the Choir studio's 12 voices. Beats are not limited on Pro.
- Existing projects keep everything they already have. A project over the limit just cannot add more.
- Pro is read from `UiState.proPlan`, the same value the rest of the app uses. The server still decides whether an export can run.

## Where it is enforced

The rules are in `data/PlanLimits.kt` (`canAddTrack`, `layerRoom`, `trackLimitMessage`, `trackGate`). `OnionViewModel` applies them:

- **`addTrack`:** refuses a track over the limit. This is the safety net for every path that adds a track.
- **`importAudio`:** refuses a beat or audio file before it is copied.
- **`toggleRecord`:** refuses to start a take that would need a new layer. Recording onto an armed layer, or onto an empty selected one, is still allowed. Free users with one layer arm it (R) to record over it.
- **`commitTake`:** if the plan changes while a take is recording, the take is refused and its file is deleted. The user sees "Your take was not saved: the layer limit was reached". This is a race and should be rare.
- **`makeChoir`:** builds only as many voices as there is room for. The Choir dialog offers only those counts; on Free it shows the upgrade line.
- **Archive import (`OnionArchive.import`):** tracks over the limit are skipped, not rejected. The user sees how many were left out and what the plan allows. Pro uses of skipped tracks are not carried across.

## Plan not yet known

Until the plan is known (from the cache, a server check that finished or failed, or signing out), every add is refused with "Checking your plan… try again in a moment". Nothing is judged on the Free limits during that window, so a Pro user is not restricted while the answer is pending. The check is not retried automatically: the user taps again.

`planKnown` becomes true when:
- the cached plan is applied,
- a server check finishes (success or failure; a thrown error counts as no answer),
- a signed-out user starts the app, or signs out.

Signing in resets it to unknown until the check finishes.

## Known limits of this design

- The limits are enforced in the app. Export is verified by the server, but nothing on the server limits how many layers a project has.
- Free users keep the take they recorded; the limit stops new layers, not existing audio.

## Status

- `PlanLimitsTest.kt` covers the rules, including the unknown-plan cases. It has not been run; it needs `./gradlew testDebugUnitTest`.
- **Needs device test:** a Free user with one layer tries to add a second and records a second take; a Pro user with no cache, online and offline; importing a Pro archive into a Free project; removing Pro access mid-take.
