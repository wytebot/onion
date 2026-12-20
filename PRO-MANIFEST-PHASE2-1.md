# Premium usage manifest (roadmap step 1)

Replaces the single `premiumUsed` boolean with a per-feature manifest.

## Model
- `Track.premiumUses: List<PremiumUse>` (id, label, kind, firstUsedAt, lastUsedAt, count). Lives on the track, so duplicate/split copies keep it.
- `Project.premiumLegacy` holds rows with no track to attach to (old flag, web import, imported render uses).
- `Project.premiumManifest`, `premiumFeatureLabels`, and `premiumUsed` (derived: manifest non-empty) are computed. No stored flag can drift.
- Kinds: `Render` (baked into audio: Auto Clean, Denoise Voice, Auto Key Corrector, tune cards), `Chain` (Pro sound card on the live effect chain), `Legacy`.

## Reconciliation (runs on every commit and on load)
- `Render` row stays only while the untouched take is kept (`sourceFile != null`); reverting the take removes it.
- `Chain` row stays only while the effects/pan still match the card; changing or resetting the chain removes it.
- Removing a track removes its rows. Legacy rows are never auto-dropped.

## Persistence
- Project JSON: per-track `premium` array + `premiumLegacy`; `premiumUsed` still written (derived) for compatibility.
- Migration: an old project with `premiumUsed=true` and no manifest gets one Legacy row, so it stays gated.
- `.onion`: per-track `premium`, project `premiumLegacy`, and top-level `premiumUsed`. On import, chain rows stay on tracks; render rows move to project-level legacy rows (the untouched take isn't archived); a flag-only archive (web) becomes one Legacy row.

## Export gate
`exportMix` still requires a fresh server `/api/billing/status` for any premium project; the manifest decides *whether* it is premium, and the failure message now names the Pro features used. Review screen lists them. Also removed a duplicated notify on save-to-device.

## Known limits
- Gate is client-side by design; the server-verified entitlement is the real control. A hand-edited `.onion` can drop its manifest.
- Genre presets, free presets and Auto Level are not premium and are not recorded.
- Not compiled in this environment (no Android SDK/Gradle here). `PremiumManifestTest` covers the reconcile logic; run `./gradlew testDebugUnitTest assembleDebug`.
