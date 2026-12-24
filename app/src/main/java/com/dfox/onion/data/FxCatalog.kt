package com.dfox.onion.data

/** What tapping a chip on the FX page does. */
sealed interface FxAct {
    /** A multi-effect card: turns on its effects (and pan). Tapping again turns them off. */
    data class Card(val card: PhoneProCard) : FxAct
    /** One effect with one preset. Tapping again turns the effect off. */
    data class Preset(val key: String, val preset: String) : FxAct
    /** Auto Tune strength 0..100, baked into the voice. Tapping the same chip again sets it back to Off. */
    data class Tune(val strength: Int) : FxAct
    /** Pitch shift in semitones, baked into the voice. 0 = Original Voice. Tapping the same chip again resets it. */
    data class Shift(val semitones: Int) : FxAct
}

data class FxChip(val label: String, val pro: Boolean, val act: FxAct)
data class FxSection(val title: String, val chips: List<FxChip>)

private fun pro(name: String): FxChip {
    val c = PHONE_PRO_CARDS.first { it.name == name }
    val tune = c.tuneStrength
    return FxChip(name, true, if (tune != null) FxAct.Tune(Math.round(tune * 100f)) else FxAct.Card(c))
}
private fun card(name: String, levels: Map<String, Int>, presets: Map<String, String>, mixes: Map<String, Int> = emptyMap()) =
    FxChip(name, false, FxAct.Card(PhoneProCard(name, "", levels, presets, mixes)))
private fun preset(label: String, key: String, preset: String) = FxChip(label, false, FxAct.Preset(key, preset))
private fun tune(label: String, strength: Int) = FxChip(label, false, FxAct.Tune(strength))
private fun shift(label: String, st: Int, pro: Boolean = false) = FxChip(label, pro, FxAct.Shift(st))

/** The web FX page, section by section. A crown marks the chips that are Pro. */
val FX_SECTIONS: List<FxSection> = listOf(
    FxSection("Bass & Punch", listOf(
        // Clean up, body, then control. Stored amounts pass through OboeAudioEngine.strong(): 34 = high-pass at 80 Hz, 69 = 4:1.
        card("Bass & Punch", mapOf("highpass" to 34, "bass" to 15, "saturation" to 20, "compressor" to 69, "transient" to 15),
            mapOf("highpass" to "Vocal rumble cut", "bass" to "Chest body", "saturation" to "Warm tape", "compressor" to "Vocal", "transient" to "Punchy attack")),
        pro("Deep Thump"), pro("Warm Punch"), pro("Club Slam"), pro("Tight Low End"),
    )),
    FxSection("Headphone Vocal", listOf(
        preset("Wide Double", "stereo", "Micro-pitch double"), preset("Studio Ambience", "reverb", "Vocal ambience"),
    )),
    FxSection("Tune", listOf(
        tune("Hard Tune", 100), tune("Natural Tune", 70), tune("Smooth Tune", 40),
        pro("Studio Tune"), pro("Pop Tune"), pro("Gentle Polish"), pro("Subtle Tune"),
    )),
    FxSection("Voice", listOf(
        preset("Baby Voice", "voiceBaby", "Baby voice"), shift("2% Helium", 2), preset("Super High", "voiceHigh", "Super high"),
        shift("Get Low", -5), shift("Original Voice", 0), shift("Slight Lift", 1, pro = true),
        shift("Chipmunk", 9, pro = true), shift("Deep Voice", -7, pro = true), shift("Giant", -12, pro = true),
    )),
    FxSection("Punch & Bass", listOf(
        card("Bass", mapOf("bass" to 40), mapOf("bass" to "Warmth")),
        card("Punch", mapOf("transient" to 55), mapOf("transient" to "Punchy attack")),
        pro("Sub Bass"), pro("Warm Bass"), pro("Tight Punch"), pro("Soft Punch"),
    )),
    FxSection("Fullness", listOf(
        // Chest body (120-200 Hz) gives weight, tube colour adds harmonics that small speakers and earpieces can still reproduce,
        // and vocal compression keeps the body even. Together they make a thin voice sound fuller on any playback device.
        card("Make Vocals Full", mapOf("bass" to 30, "saturation" to 24, "compressor" to 45),
            mapOf("bass" to "Chest body", "saturation" to "Tube colour", "compressor" to "Vocal"),
            mapOf("saturation" to 30)),
    )),
    FxSection("Reverb", listOf(
        preset("Small club", "reverb", "Small club"), preset("Medium room", "reverb", "Medium room"),
        preset("Long and narrow", "reverb", "Long and narrow"), preset("Large hall", "reverb", "Large hall"),
        preset("Cathedral", "reverb", "Cathedral"), preset("Spring Reverb", "spring", "Short spring"),
        pro("Subtle Air"), pro("Stereo Width"), pro("Big Stage"), pro("Dreamy Wash"),
    )),
    FxSection("Delay", listOf(
        preset("Beat Sync 1/4", "echo", "Quarter note"), preset("Beat Sync 1/8", "echo", "8th note bounce"),
        preset("Beat Sync Dotted 1/8", "echo", "Right to left"), preset("Beat Sync 1/16", "echo", "Sixteenth note"),
        preset("Beat Sync Triplet", "echo", "Triplet bounce"), preset("Beat Sync Ping-Pong", "echo", "Ping-pong"),
        preset("Slapback", "echo", "Slapback"),
        preset("Dotted Quarter", "echo", "Dotted quarter"),
        pro("Triplet Bounce"), pro("Right to Left"), pro("Slinky"), pro("Coin Drop"), pro("Long Tail"),
    )),
    FxSection("Panning", listOf(
        preset("Panning", "autopan", "Rate 5"),
        pro("Hard Left"), pro("Hard Right"), pro("Slow Sweep"), pro("Fast Flutter"),
    )),
    FxSection("Telephone", listOf(
        preset("Telephone", "eq", "Telephone"),
        pro("Light Phone"), pro("Old Phone"), pro("Tiny Handset"),
    )),
    FxSection("Dynamics & Tone", listOf(
        preset("Moderate Compression", "compressor", "Vocal"), preset("Clarity EQ", "eq", "Vocal clarity"),
        pro("Gentle Compression"), pro("Rap Punch Compression"), pro("Bright EQ"), pro("Deep & Clear EQ"),
    )),
)

/** Preset prefix of the FX page's auto panning ("Rate 1".."Rate 12"): the native auto-pan reads the speed from it. */
const val AUTOPAN_PREFIX = "Rate "

fun autoPanSpeedHz(step: Int): Float = 0.2f * Math.pow(1.35, (step.coerceIn(1, 12) - 1).toDouble()).toFloat()
