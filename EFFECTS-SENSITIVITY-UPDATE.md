# Effects check + "short slide, strong effect"

## Slider response (like Volume)
Amount and Mix sliders are now bent (square-root curve): thumb at 10% = 32%, 25% = 50%, 50% = 71%.
Stored values stay plain 0..100, so presets, genre cards and saved projects sound the same as before.
Straight sliders (Amount is a pitch/frequency/rate, not a strength): pitch, highpass, ring mods, sweeps, voiceHigh/Baby, autowah.
Code: `sliderToValue` / `valueToSlider` / `fxAmountTapered` in data/Effects.kt, used by FxScreen and the strength sheet in StudioPanels.

## Engine fixes (fx.cpp)
- De-esser: did nothing (threshold far above the narrow detector band). Now -18 -> -38 dB with Amount.
- Exciter: Amount did not change the level of added harmonics; it now scales them.
- Echo: Amount only changed feedback; it now also scales the repeat level.
- Parallel compression: a small Amount doubled the level (+6 dB); blend now grows with Amount.

## Tests
`tests/run_host_tests.sh` now also runs `sens_test.cpp` (change vs dry at 5 amounts per effect).
fx_audit: 101 presets, 0 FAIL, 0 WARN. Kotlin was not compiled here (no Gradle/network); the Kotlin edits are small.
