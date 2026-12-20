package com.dfox.onion.data

enum class FxCategory(val label: String) { Fx("FX"), Compressor("Compressor"), Eq("EQ") }

data class FxDef(val key: String, val name: String, val tab: String, val presets: List<String>, val hint: String = "") {
    val category: FxCategory
        get() = when (key) { "compressor" -> FxCategory.Compressor; "eq" -> FxCategory.Eq; else -> FxCategory.Fx }
}

/** Effect catalogue ported from lib.ts (EFFECT_NAMES / EFFECT_TAB / EFFECT_PRESETS). Order matches EFFECT_ORDER. */
val EFFECTS: List<FxDef> = listOf(
    FxDef("pitch", "Pitch Shift", "Pitch", listOf("Natural", "Down 5 semitones", "Down 1 octave", "Up 5 semitones", "Up 1 octave")),
    FxDef("compressor", "Compressor", "Comp", listOf("Vocal leveler", "Gentle", "Vocal", "Rap punch", "Heavy", "Massive")),
    FxDef("eq", "Equalizer", "EQ", listOf("Vocal clarity", "Brightness", "Mid-range scoop", "Low and high boost", "Deep & clear", "Telephone", "Behind you")),
    FxDef("echo", "Echo / Delay", "Echo", listOf("Right to left", "8th note bounce", "Resonant buzz", "Slinky", "Coin drop", "Slapback", "Dotted quarter", "Ping-pong", "Triplet bounce", "Quarter note", "Sixteenth note")),
    FxDef("reverb", "Reverb", "Reverb", listOf("Stereo width", "Large hall", "Small club", "Long and narrow", "Cathedral", "Medium room")),
    FxDef("bass", "Bass Boost", "Bass", listOf("Warmth", "Deep bass", "Bass lift", "Massive deep")),
    FxDef("chorus", "Chorus / Doubler", "Chorus", listOf("Subtle double", "Wide chorus", "Thick vocal")),
    FxDef("gate", "Noise Gate", "Gate", listOf("Gentle", "Room noise", "Strong gate")),
    FxDef("deesser", "De-esser", "De-ess", listOf("Soft S control", "Strong S control", "Air control")),
    FxDef("saturation", "Saturation", "Sat", listOf("Warm tape", "Tube colour", "Vintage drive")),
    FxDef("limiter", "Limiter", "Limit", listOf("Transparent peak", "Loudness catch", "Firm ceiling")),
    FxDef("stereo", "Stereo Width", "Width", listOf("Natural width", "Wide vocal", "Narrow centre")),
    FxDef("highpass", "High-pass Filter", "HPF", listOf("Vocal rumble cut", "Plosive cleanup", "Thin radio")),
    FxDef("flanger", "Flanger", "Flange", listOf("Classic sweep", "Jet plane", "Subtle width")),
    FxDef("phaser", "Phaser", "Phase", listOf("Warm phase", "Deep sweep", "Vintage swirl")),
    FxDef("tremolo", "Tremolo", "Tremolo", listOf("Soft pulse", "Vintage tremolo", "Hard chop")),
    FxDef("bitcrusher", "Bitcrusher", "Crush", listOf("Lo-fi grit", "Arcade 8-bit", "Crunch")),
    FxDef("autopan", "Auto-pan", "Pan", listOf("Smooth sweep", "Fast flutter", "Hard ping")),
    FxDef("ringRobot", "Robot Voice", "Robot", listOf("Robot voice")),
    FxDef("ringBell", "Metallic Bell", "Bell", listOf("Metallic bell")),
    FxDef("ringTremor", "Slow Tremor", "Tremor", listOf("Slow tremor")),
    FxDef("lofitape", "Lo-fi Tape", "Tape", listOf("Warm cassette", "Worn VHS", "Warped cassette")),
    FxDef("vinyl", "Vinyl Crackle", "Vinyl", listOf("Dusty record", "Heavy crackle", "Old 78")),
    FxDef("sweepLow", "Low-pass Sweep", "Low sweep", listOf("Low-pass sweep")),
    FxDef("sweepBand", "Band-pass Sweep", "Band sweep", listOf("Band-pass sweep")),
    FxDef("sweepTide", "Slow Tide", "Tide", listOf("Slow tide")),
    FxDef("voiceHigh", "Super High Voice", "High", listOf("Super high")),
    FxDef("voiceBaby", "Baby Voice", "Baby", listOf("Baby voice")),
    FxDef("voiceBehind", "Behind You", "Behind", listOf("Distant voice")),
    FxDef("exciter", "Exciter / Enhancer", "Exciter", listOf("Air lift", "Presence boost", "Crisp edge")),
    FxDef("transient", "Transient Shaper", "Transient", listOf("Punchy attack", "Tight decay", "Soft attack")),
    FxDef("autowah", "Auto-wah", "Wah", listOf("Classic wah", "Quack", "Gentle swell")),
    FxDef("spring", "Spring Reverb", "Spring", listOf("Surf twang", "Dub tank", "Short spring")),
    FxDef("parallel", "Parallel Compression", "NY comp", listOf("New York punch", "Heavy parallel", "Smooth glue")),
    FxDef("vocalDepth", "Vocal Depth & Smooth", "Depth", listOf("Vocal depth", "Smooth lead", "Forward and warm")),
)

/** Every effect in the catalogue is processed natively now (`pitch` and the speed part of the voice effects are baked offline). */
val FxDef.native: Boolean get() = true

fun fxDef(key: String): FxDef = EFFECTS.first { it.key == key }

/**
 * Slider response, like a volume fader: a short move already makes a heavy difference.
 * The stored Amount/Mix stays a plain 0..100 value (presets and genre cards are tuned to it); only the slider is bent, so a thumb at 10% means 40%,
 * at 25% means 58%, at 50% means 76%. (That value is then shaped again by OboeAudioEngine.strengthCurve before it reaches the DSP.) Effects whose Amount is a pitch/frequency/rate (ring mods, sweeps, voice characters, wah, high-pass) keep a straight slider.
 */
private val STRAIGHT_AMOUNT_FX = setOf("pitch", "highpass", "ringRobot", "ringBell", "ringTremor", "sweepLow", "sweepBand", "sweepTide", "voiceHigh", "voiceBaby", "autowah", "autopan")
private const val SLIDER_CURVE = 0.4f
fun fxAmountTapered(key: String) = key !in STRAIGHT_AMOUNT_FX
/** Slider thumb position (0..100) -> stored value (0..100). */
fun sliderToValue(pos: Float, tapered: Boolean = true): Int {
    val p = (pos / 100f).coerceIn(0f, 1f)
    return Math.round(100f * (if (tapered) Math.pow(p.toDouble(), SLIDER_CURVE.toDouble()).toFloat() else p))
}
/** Stored value (0..100) -> slider thumb position (0..100). */
fun valueToSlider(value: Int, tapered: Boolean = true): Float {
    val v = (value / 100f).coerceIn(0f, 1f)
    return 100f * (if (tapered) Math.pow(v.toDouble(), 1.0 / SLIDER_CURVE).toFloat() else v)
}

/** Genre starting points (the web app's 17 production profiles). The real parameter maps are ported in milestone 3. */
val GENRES = listOf(
    "Afrobeats", "Amapiano", "Rap", "Trap", "R&B", "Gospel", "Acoustic", "Pop", "Spoken",
    "Dancehall", "Drill", "Lo-fi", "Indie", "Soul", "Choir", "Afro Soul",
)


/** One-tap premium cards ported from the web FX page. Free users may audition them; using one marks the project Pro for final export. */
data class PhoneProCard(
    val name: String, val desc: String, val levels: Map<String, Int> = emptyMap(),
    val presets: Map<String, String> = emptyMap(), val mixes: Map<String, Int> = emptyMap(),
    val pan: Float? = null, val autoPan: Boolean = false, val tuneStrength: Float? = null,
)
val PHONE_PRO_CARDS = listOf(
    PhoneProCard("Deep Thump", "Deep chest weight and attack", mapOf("bass" to 80, "transient" to 50), mapOf("bass" to "Deep bass", "transient" to "Punchy attack")),
    PhoneProCard("Warm Punch", "Warm body and smooth attack", mapOf("bass" to 55, "transient" to 40), mapOf("bass" to "Warmth", "transient" to "Soft attack")),
    PhoneProCard("Club Slam", "Huge low end and tight hit", mapOf("bass" to 90, "transient" to 70), mapOf("bass" to "Massive deep", "transient" to "Tight decay")),
    PhoneProCard("Tight Low End", "Lifted but controlled bass", mapOf("bass" to 60, "transient" to 55), mapOf("bass" to "Bass lift", "transient" to "Tight decay")),
    PhoneProCard("Sub Bass", "Deep low-end weight", mapOf("bass" to 80), mapOf("bass" to "Deep bass")),
    PhoneProCard("Warm Bass", "Soft rounded low end", mapOf("bass" to 90), mapOf("bass" to "Warmth")),
    PhoneProCard("Tight Punch", "Snappy attack and body", mapOf("transient" to 82, "bass" to 72, "saturation" to 48), mapOf("transient" to "Tight decay", "bass" to "Warmth", "saturation" to "Warm tape")),
    PhoneProCard("Soft Punch", "Smooth attack and full body", mapOf("transient" to 68, "bass" to 78, "saturation" to 52), mapOf("transient" to "Soft attack", "bass" to "Warmth", "saturation" to "Warm tape")),
    PhoneProCard("Subtle Air", "Light room ambience", mapOf("reverb" to 35), mapOf("reverb" to "Small club"), mapOf("reverb" to 12)),
    PhoneProCard("Stereo Width", "Wide open space around the voice", mapOf("reverb" to 55), mapOf("reverb" to "Stereo width"), mapOf("reverb" to 28)),
    PhoneProCard("Big Stage", "Large lively hall", mapOf("reverb" to 55), mapOf("reverb" to "Large hall"), mapOf("reverb" to 24)),
    PhoneProCard("Dreamy Wash", "Huge floating ambience", mapOf("reverb" to 80), mapOf("reverb" to "Cathedral"), mapOf("reverb" to 40)),
    PhoneProCard("Triplet Bounce", "Rolling triplet repeats", mapOf("echo" to 45), mapOf("echo" to "Triplet bounce"), mapOf("echo" to 22)),
    PhoneProCard("Right to Left", "Wide travelling repeats", mapOf("echo" to 55), mapOf("echo" to "Right to left"), mapOf("echo" to 26)),
    PhoneProCard("Slinky", "Bouncy springy repeats", mapOf("echo" to 45), mapOf("echo" to "Slinky"), mapOf("echo" to 22)),
    PhoneProCard("Coin Drop", "Tight dropping repeats", mapOf("echo" to 45), mapOf("echo" to "Coin drop"), mapOf("echo" to 20)),
    PhoneProCard("Long Tail", "Slow echo fading into the distance", mapOf("echo" to 60), mapOf("echo" to "Dotted quarter"), mapOf("echo" to 28)),
    PhoneProCard("Gentle Compression", "Light natural level control", mapOf("compressor" to 30), mapOf("compressor" to "Gentle")),
    PhoneProCard("Rap Punch Compression", "Fast forward vocal compression", mapOf("compressor" to 65), mapOf("compressor" to "Rap punch")),
    PhoneProCard("Bright EQ", "Open airy top end", mapOf("eq" to 50), mapOf("eq" to "Brightness")),
    PhoneProCard("Deep & Clear EQ", "Full low end and clear top", mapOf("eq" to 50), mapOf("eq" to "Deep & clear")),
    PhoneProCard("Hard Left", "Full left placement", pan = -1f),
    PhoneProCard("Hard Right", "Full right placement", pan = 1f),
    PhoneProCard("Slow Sweep", "Slow automatic stereo sweep", levels = mapOf("autopan" to 100), presets = mapOf("autopan" to "Smooth sweep"), autoPan = true),
    PhoneProCard("Fast Flutter", "Fast automatic stereo sweep", levels = mapOf("autopan" to 100), presets = mapOf("autopan" to "Fast flutter"), autoPan = true),
    PhoneProCard("Light Phone", "Thin filtered phone line", mapOf("eq" to 10), mapOf("eq" to "Telephone")),
    PhoneProCard("Old Phone", "Narrow vintage handset", mapOf("eq" to 30), mapOf("eq" to "Telephone")),
    PhoneProCard("Tiny Handset", "Very small tinny speaker", mapOf("eq" to 100), mapOf("eq" to "Telephone")),
    PhoneProCard("Studio Tune", "Firm polished correction", tuneStrength = .85f),
    PhoneProCard("Pop Tune", "Modern clearly tuned lead", tuneStrength = .60f),
    PhoneProCard("Gentle Polish", "Natural pitch correction", tuneStrength = .50f),
    PhoneProCard("Subtle Tune", "Light pitch correction", tuneStrength = .25f),
)

val HELP_TOPICS: List<Pair<String, String>> = listOf(
    "Recording" to "Record from your microphone. If the project already has tracks they play along so you can sing over them. Wired headphones are the most reliable option; Bluetooth delays the beat you hear.",
    "Adding a beat" to "Import an instrumental or backing track from your device.",
    "Vocal polish" to "Analyses the selected vocal take and applies a gentle starting chain for EQ, dynamics, gating and room. You can adjust or bypass every stage afterwards.",
    "Choir studio" to "Turn the selected vocal take into a double, triple or bigger stack. Every harmony voice becomes its own track, timed exactly with the original, so you can mix and edit each one.",
    "Exporting a mix" to "Render the full session, respecting mute and solo, to an audio file on your device.",
    "Project archives" to "Package every original audio track and the project settings into a portable .onion archive you can re-import later.",
    "Presets" to "Apply a genre starting point to the selected track. You can still adjust every effect afterwards.",
    "Input monitoring" to "Hear your microphone through your headphones while you record. Use wired or USB headphones: it avoids feedback, and Bluetooth is too slow to monitor live.",
)

val LEGAL_DOCS: List<Pair<String, String>> = listOf(
    "Privacy Policy" to "privacy.html",
    "Terms of Service" to "terms.html",
    "Plans, Payments & Refunds" to "subscriptions.html",
    "Permissions & Data Safety" to "permissions.html",
    "Copyright & Content Policy" to "copyright.html",
    "Data & Account Deletion" to "delete-account.html",
    "Open-source Licenses" to "licenses.html",
    "FAQs" to "faq.html",
)

/** Starting amount when a preset is picked (PRESET_AMOUNT in the web build). */
val PRESET_AMOUNT: Map<String, Int> = mapOf(
    "New York punch" to 55, "Heavy parallel" to 75, "Smooth glue" to 35, "Surf twang" to 50, "Dub tank" to 65, "Short spring" to 30, "Classic wah" to 55, "Quack" to 70, "Gentle swell" to 35,
    "Punchy attack" to 60, "Tight decay" to 45, "Soft attack" to 35, "Air lift" to 40, "Presence boost" to 55, "Crisp edge" to 70, "Gentle" to 25, "Vocal" to 45, "Rap punch" to 68, "Vocal leveler" to 72,
    "Heavy" to 82, "Right to left" to 60, "8th note bounce" to 55, "Resonant buzz" to 72, "Slinky" to 38, "Coin drop" to 48, "Stereo width" to 58, "Large hall" to 72, "Small club" to 30,
    "Long and narrow" to 55, "Cathedral" to 90, "Medium room" to 42, "Warmth" to 32, "Deep bass" to 78, "Bass lift" to 55, "Subtle double" to 25, "Wide chorus" to 72, "Thick vocal" to 55,
    "Room noise" to 45, "Strong gate" to 80, "Down 5 semitones" to 18, "Down 1 octave" to 0, "Up 5 semitones" to 82, "Up 1 octave" to 100, "Mid-range scoop" to 62, "Brightness" to 70,
    "Low and high boost" to 68, "Vocal clarity" to 58, "Telephone" to 60, "Parametric" to 50, "Soft S control" to 32, "Strong S control" to 72, "Air control" to 45, "Warm tape" to 28,
    "Tube colour" to 48, "Vintage drive" to 72, "Transparent peak" to 35, "Loudness catch" to 65, "Firm ceiling" to 85, "Natural width" to 35, "Wide vocal" to 72, "Narrow centre" to 12,
    "Vocal rumble cut" to 28, "Plosive cleanup" to 80, "Thin radio" to 100, "Natural" to 50, "Classic sweep" to 42, "Jet plane" to 78, "Subtle width" to 25, "Warm phase" to 35,
    "Deep sweep" to 80, "Vintage swirl" to 58, "Soft pulse" to 28, "Vintage tremolo" to 52, "Hard chop" to 88, "Slapback" to 30, "Dotted quarter" to 58, "Ping-pong" to 68, "Triplet bounce" to 74, "Quarter note" to 55, "Sixteenth note" to 50,
    "Lo-fi grit" to 35, "Arcade 8-bit" to 60, "Crunch" to 80, "Smooth sweep" to 40, "Fast flutter" to 55, "Hard ping" to 70, "Robot voice" to 55, "Metallic bell" to 45, "Slow tremor" to 35,
    "Warm cassette" to 30, "Worn VHS" to 55, "Warped cassette" to 75, "Dusty record" to 30, "Heavy crackle" to 70, "Old 78" to 55, "Low-pass sweep" to 50, "Band-pass sweep" to 55,
    "Slow tide" to 40, "Super high" to 60, "Baby voice" to 75, "Behind you" to 75, "Distant voice" to 75,
)

data class GenrePreset(val name: String, val genre: String, val desc: String, val values: Map<String, Int>)

val GENRE_PRESETS: List<GenrePreset> = listOf(
    GenrePreset("Afrobeats Lead", "Afrobeats", "Forward, warm lead with controlled ambience", mapOf("compressor" to 48, "eq" to 55, "reverb" to 18, "echo" to 14, "bass" to 28)),
    GenrePreset("Amapiano Smooth", "Amapiano", "Soft top end, round low mids and space", mapOf("compressor" to 34, "eq" to 42, "reverb" to 32, "echo" to 24, "bass" to 36)),
    GenrePreset("Rap Presence", "Rap", "Dry, present vocal with firm dynamics", mapOf("compressor" to 66, "eq" to 65, "reverb" to 8, "echo" to 6, "bass" to 18)),
    GenrePreset("Trap Edge", "Trap", "Bright attack, tighter low end and rhythmic echo", mapOf("compressor" to 72, "eq" to 72, "reverb" to 15, "echo" to 34, "bass" to 22)),
    GenrePreset("R&B Velvet", "R&B", "Smooth compression with spacious reverb and delay", mapOf("compressor" to 42, "eq" to 48, "reverb" to 42, "echo" to 26, "bass" to 32)),
    GenrePreset("Gospel Lead", "Gospel", "Open, sustained vocal with hall ambience", mapOf("compressor" to 40, "eq" to 52, "reverb" to 48, "echo" to 12, "bass" to 24)),
    GenrePreset("Acoustic Natural", "Acoustic", "Gentle control with minimal colour", mapOf("compressor" to 22, "eq" to 40, "reverb" to 14, "echo" to 4, "bass" to 18)),
    GenrePreset("Bright Pop", "Pop", "Clear upper mids and polished dynamics", mapOf("compressor" to 52, "eq" to 70, "reverb" to 22, "echo" to 12, "bass" to 20)),
    GenrePreset("Soft Spoken", "Spoken", "Intelligible, close and restrained", mapOf("compressor" to 58, "eq" to 62, "reverb" to 4, "echo" to 0, "bass" to 14)),
    GenrePreset("Dancehall Bounce", "Dancehall", "Punchy vocal with rhythmic delay and warm low mids", mapOf("compressor" to 62, "eq" to 58, "reverb" to 14, "echo" to 42, "bass" to 38, "saturation" to 22, "deesser" to 32)),
    GenrePreset("UK Drill Focus", "Drill", "Dry, tight and forward with controlled low end", mapOf("compressor" to 76, "eq" to 68, "reverb" to 5, "echo" to 8, "bass" to 12, "saturation" to 18, "limiter" to 58)),
    GenrePreset("Lo-fi Intimate", "Lo-fi", "Softened top end, warm body and close ambience", mapOf("compressor" to 38, "eq" to 32, "reverb" to 22, "echo" to 16, "bass" to 42)),
    GenrePreset("Indie Air", "Indie", "Open vocal with restrained room ambience", mapOf("compressor" to 28, "eq" to 62, "reverb" to 34, "echo" to 10, "bass" to 18)),
    GenrePreset("Soulful Lead", "Soul", "Smooth dynamics, warm body and expressive room", mapOf("compressor" to 44, "eq" to 52, "reverb" to 36, "echo" to 22, "bass" to 34, "deesser" to 28)),
    GenrePreset("Choir Bed", "Choir", "Soft, spacious starting point for harmony tracks", mapOf("compressor" to 32, "eq" to 48, "reverb" to 58, "echo" to 12, "bass" to 20)),
    GenrePreset("Bright Female Pop", "Pop", "Clear presence, smooth sibilance and controlled air", mapOf("compressor" to 48, "eq" to 72, "reverb" to 20, "echo" to 14, "bass" to 14, "deesser" to 48, "limiter" to 42)),
    GenrePreset("Afro Soul", "Afro Soul", "Warm rounded vocal with organic room ambience", mapOf("compressor" to 40, "eq" to 54, "reverb" to 30, "echo" to 18, "bass" to 38)),
)
private val G_EQ = mapOf("Rap" to "Vocal clarity", "Amapiano" to "Mid-range scoop", "Trap" to "Low and high boost", "Pop" to "Brightness", "Drill" to "Vocal clarity", "Lo-fi" to "Vocal clarity")
private val G_REVERB = mapOf("Gospel" to "Cathedral", "R&B" to "Large hall", "Amapiano" to "Medium room", "Afrobeats" to "Medium room", "Acoustic" to "Medium room", "Pop" to "Large hall", "Indie" to "Large hall", "Soul" to "Large hall", "Choir" to "Cathedral", "Trap" to "Long and narrow", "Afro Soul" to "Medium room", "Lo-fi" to "Medium room", "Rap" to "Small club", "Drill" to "Small club", "Dancehall" to "Small club", "Spoken" to "Small club")
private val G_ECHO = mapOf("Trap" to "8th note bounce", "Amapiano" to "Slinky", "R&B" to "Right to left", "Afrobeats" to "Dotted quarter", "Dancehall" to "8th note bounce", "Pop" to "Slapback", "Indie" to "Slapback", "Drill" to "Slapback", "Soul" to "Ping-pong", "Gospel" to "Dotted quarter")
private val G_COMP = mapOf("Rap" to "Rap punch", "Trap" to "Heavy", "Drill" to "Heavy", "Dancehall" to "Rap punch", "Acoustic" to "Gentle", "Gospel" to "Gentle", "Choir" to "Gentle", "Soul" to "Gentle", "Afro Soul" to "Gentle")
private val G_SAT = mapOf("Drill" to "Vintage drive", "Lo-fi" to "Warm tape", "Afro Soul" to "Tube colour", "Soul" to "Tube colour", "Trap" to "Vintage drive", "Rap" to "Tube colour")
private val G_LIMIT = mapOf("Drill" to "Firm ceiling", "Trap" to "Loudness catch", "Rap" to "Loudness catch", "Pop" to "Loudness catch", "Dancehall" to "Loudness catch")

/** Same rules as presetEffects() in the web studio: only the effects the preset names change; names come from the genre tables. */
fun applyGenrePreset(base: Map<String, EffectState>, preset: GenrePreset): Map<String, EffectState> {
    val out = HashMap(base); val g = preset.genre
    for ((k, raw) in preset.values) {
        val prev = out[k] ?: EffectState()
        val n = if (k in setOf("compressor", "eq", "bass", "saturation", "deesser") && raw > 0) minOf(95, Math.round(raw * 1.18f)) else raw
        val name = when (k) { "eq" -> G_EQ[g] ?: "Vocal clarity"; "reverb" -> G_REVERB[g] ?: "Small club"; "echo" -> G_ECHO[g] ?: "Slapback"; "compressor" -> G_COMP[g] ?: "Vocal"
            "saturation" -> G_SAT[g] ?: "Warm tape"; "limiter" -> G_LIMIT[g] ?: "Transparent peak"; else -> prev.preset }
        val mix = if (k in setOf("reverb", "echo", "chorus", "stereo", "saturation")) minOf(70, maxOf(14, Math.round(n * (if (k == "saturation") 1.3f else 1.25f) + 6))) else 100
        out[k] = prev.copy(enabled = n > 0, amount = n, preset = name, mix = mix)
    }
    return out
}

data class HarmonyVoice(val id: String, val name: String, val semitones: Int, val degrees: Int, val octaves: Int, val pan: Float, val volume: Float)
val HARMONY_VOICES = listOf(
    HarmonyVoice("high3", "High 3rd", 4, 2, 0, -.35f, .8f), HarmonyVoice("low3", "Low 3rd", -3, -2, 0, .35f, .8f), HarmonyVoice("high5", "High 5th", 7, 4, 0, -.65f, .7f),
    HarmonyVoice("oct-down", "Octave down", -12, 0, -1, .1f, .62f), HarmonyVoice("oct-up", "Octave up", 12, 0, 1, -.1f, .55f), HarmonyVoice("low5", "Low 5th", -7, -4, 0, .65f, .62f),
    HarmonyVoice("high6", "High 6th", 9, 5, 0, -.9f, .55f), HarmonyVoice("top3", "Top 3rd", 16, 2, 1, .9f, .48f),
)
fun harmonyStackName(added: Int) = when { added <= 1 -> "Double"; added == 2 -> "Triple"; added == 3 -> "Quad"; else -> "${added + 1}-voice stack" }
