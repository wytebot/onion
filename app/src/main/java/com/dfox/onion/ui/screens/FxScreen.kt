package com.dfox.onion.ui.screens

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import kotlinx.coroutines.delay
import kotlin.math.roundToInt
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dfox.onion.OnionViewModel
import com.dfox.onion.voiceUi
import com.dfox.onion.data.*
import com.dfox.onion.ui.components.*
import com.dfox.onion.ui.theme.OnionColors as C

private val MIXABLE_FX = setOf("bass", "saturation", "chorus", "echo", "reverb", "stereo", "flanger", "phaser", "tremolo", "bitcrusher", "autopan", "ringRobot", "ringBell", "ringTremor", "lofitape", "sweepLow", "sweepBand", "sweepTide", "voiceHigh", "voiceBaby", "voiceBehind", "exciter", "autowah", "spring", "parallel", "vocalDepth")
private val DEFAULT_MIX = mapOf("bass" to 75, "saturation" to 22, "chorus" to 28, "echo" to 12, "reverb" to 14, "stereo" to 45)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun FxScreen(vm: OnionViewModel, id: String, onBack: () -> Unit) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val p = ui.projects.firstOrNull { it.id == id }
    if (p == null || p.tracks.isEmpty()) { LaunchedEffect(Unit) { onBack() }; return }
    val track = p.tracks.firstOrNull { it.id == ui.selectedTrackId } ?: p.tracks.first()
    var category by remember { mutableStateOf(FxCategory.Fx) }
    var selectedKey by remember { mutableStateOf("reverb") }
    val shown = EFFECTS.filter { it.category == category }
    val def = (shown.firstOrNull { it.key == selectedKey } ?: shown.first())
    val st = track.effects[def.key] ?: EffectState()

    Column(Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState())) {
        OnionTopBar("Effects", onBack = onBack)
        FxChipsPage(vm, id, track)
        HorizontalDivider(Modifier.padding(vertical = 20.dp), color = Color(0xFF222226))
        Text("ALL EFFECTS", color = FxLabel, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.4.sp, modifier = Modifier.padding(horizontal = 16.dp))
        Spacer(Modifier.height(8.dp))
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(p.tracks.distinctBy { it.lane }, key = { it.id }) { t ->
                FilterChip(t.lane == track.lane, { vm.selectTrack(t.id) }, { Text(t.name) })
            }
        }
        Spacer(Modifier.height(8.dp))
        TabRow(category.ordinal, containerColor = C.Bg, contentColor = C.Accent) {
            FxCategory.entries.forEach { c -> Tab(category == c, { category = c; selectedKey = EFFECTS.first { it.category == c }.key }, text = { Text(c.label) }, unselectedContentColor = C.Text2) }
        }
        FlowRow(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            shown.forEach { d ->
                val on = track.effects[d.key]?.enabled == true
                val sel = d.key == def.key
                Box(Modifier.clip(RoundedCornerShape(12.dp))
                    .background(if (on) C.AccentSoft else C.Surface2)
                    .border(1.dp, if (sel) C.Accent else C.Border, RoundedCornerShape(12.dp))
                    .clickable { selectedKey = d.key }.padding(horizontal = 14.dp, vertical = 10.dp)) {
                    Text(d.tab, color = if (on) C.Accent else C.Text, fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal, fontSize = 13.sp)
                }
            }
        }
        Column(Modifier.padding(horizontal = 16.dp).clip(RoundedCornerShape(16.dp)).background(C.Surface).border(1.dp, C.Border, RoundedCornerShape(16.dp)).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(def.name, color = C.Text, fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
                    Text("on ${track.name}", color = C.Text2, fontSize = 12.sp)
                }
                Switch(st.enabled, { vm.toggleEffect(id, track.id, def.key) }, colors = SwitchDefaults.colors(checkedTrackColor = C.AccentInk))
            }
            Text("Presets", color = C.Text2, fontSize = 13.sp)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                def.presets.forEach { name ->
                    FilterChip(st.enabled && st.preset == name, { vm.applyPreset(id, track.id, def.key, name) }, { Text(name) })
                }
            }
            LabeledSlider("Amount", valueToSlider(st.amount, fxAmountTapered(def.key)), { vm.setEffectAmount(id, track.id, def.key, sliderToValue(it, fxAmountTapered(def.key))) }, 0f..100f, "${st.amount}%")
            if (def.key in MIXABLE_FX) {
                val mixNow = st.mix ?: DEFAULT_MIX[def.key] ?: 100
                LabeledSlider("Mix", valueToSlider(mixNow), { vm.setEffectMix(id, track.id, def.key, sliderToValue(it)) }, 0f..100f, "$mixNow%")
            }
        }
        Spacer(Modifier.height(16.dp))
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Genre presets", color = C.Text, fontWeight = FontWeight.SemiBold)
            Text(if (track.kind == TrackKind.Beat) "Genre presets are for voice tracks." else "A complete starting chain. Every effect stays adjustable afterwards.", color = C.Text2, fontSize = 12.sp)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                GENRE_PRESETS.forEach { g -> AssistChip({ vm.applyGenre(id, track.id, g) }, { Text(g.name) }) }
            }
        }
        Spacer(Modifier.height(16.dp))
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Mix", color = C.Text, fontWeight = FontWeight.SemiBold)
            val laneClips = p.tracks.count { it.lane == track.lane }
            LabeledSlider(if (laneClips > 1) "Layer volume (all $laneClips clips)" else "Volume", VolumeScale.linearToDb(track.volume), { vm.setVolume(id, track.id, VolumeScale.dbToLinear(it)) }, VolumeScale.MIN_DB..VolumeScale.MAX_DB, VolumeScale.label(track.volume))
            ClipVolumeSlider(vm, id, track, alone = laneClips > 1)
            LabeledSlider("Pan", track.pan, { vm.setPan(id, track.id, it) }, -1f..1f,
                if (track.pan == 0f) "Centre" else if (track.pan < 0) "L ${(-track.pan * 100).toInt()}" else "R ${(track.pan * 100).toInt()}")
            LabeledSlider("Timing offset", track.offsetMs.toFloat(), { vm.setOffset(id, track.id, it.toInt()) }, -500f..500f, "${track.offsetMs} ms")
        }
        Spacer(Modifier.height(32.dp))
    }
}


private val FxLabel = Color(0xFF8B93A7)
private val FxGold = Color(0xFFF5C451)
private val FxPurple = Color(0xFFC25FC4)
private val FxCard = Color(0xFF111114)
private val FxCardLine = Color(0xFF222226)
private val FxPill = Color(0xFF1B1B1E)
private val FxPillLine = Color(0xFF2C2C30)

/** The web FX page: the Auto tools category, Strong Auto Tune, then every chip by section. A tap applies at once to the selected track and says so in a toast. */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun FxChipsPage(vm: OnionViewModel, id: String, track: Track) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val voice = track.voiceUi()
    var flashed by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(flashed) { if (flashed != null) { delay(450); flashed = null } }
    var drag by remember(voice.tune, track.id) { mutableFloatStateOf(voice.tune.toFloat()) }
    val busy = ui.vocalBusy != null

    Column(Modifier.padding(horizontal = 16.dp).padding(top = 8.dp)) {
        FxSectionLabel("Auto tools")
        Text("One-tap clean-up for the selected vocal. Set how strong it is, then apply. Each one shows in the studio dock, where you can change its strength or remove it.", color = Color(0xFF8E8E96), fontSize = 15.sp, lineHeight = 21.sp, modifier = Modifier.padding(bottom = 12.dp))
        Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(bottom = 22.dp)) {
            AUTO_TOOLS.forEach { tool -> AutoToolCard(vm, id, track, tool, busy) }
        }
        FxSectionLabel("Strong Auto Tune")
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(FxCard).border(1.dp, FxCardLine, RoundedCornerShape(20.dp)).padding(horizontal = 18.dp, vertical = 16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Auto Tune", color = Color(0xFFA0A0A8), fontSize = 17.sp, modifier = Modifier.width(110.dp))
                Text(if (drag.roundToInt() == 0) "Off" else "${drag.roundToInt()}%", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            }
            Slider(
                value = drag, onValueChange = { drag = it }, valueRange = 0f..100f,
                onValueChangeFinished = { if (!busy) vm.setAutoTune(id, track.id, drag.roundToInt()) },
                colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = FxPurple, inactiveTrackColor = Color(0xFF26262A)),
            )
        }
        Text("A short slide is already heavy. Around halfway is full, robotic tune.", color = Color(0xFF8E8E96), fontSize = 15.sp, modifier = Modifier.padding(vertical = 12.dp))

        FX_SECTIONS.forEach { sec ->
            FxSectionLabel(sec.title)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(9.dp), modifier = Modifier.padding(bottom = 16.dp)) {
                sec.chips.forEach { chip ->
                    val hot = flashed == chip.label
                    Row(
                        Modifier.clip(RoundedCornerShape(16.dp))
                            .background(if (hot) Color(0xFF5A3342) else FxPill)
                            .border(1.dp, if (hot) Color(0xFFE5A3BC) else FxPillLine, RoundedCornerShape(16.dp))
                            .clickable(enabled = !busy) { flashed = chip.label; vm.applyFxChip(id, track.id, chip) }
                            .padding(horizontal = 15.dp, vertical = 13.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(chip.label, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                        if (chip.pro) { Spacer(Modifier.width(8.dp)); FxCrown(13.dp) }
                    }
                }
            }
            if (sec.title == "Panning") AutoPanCard(vm, id, track)
        }
    }
}

/**
 * One Auto tool as a strength card: a switch for on/off, a Strength slider, and a button that applies the strength.
 * The render tools bake a new take, so the slider only picks the strength and the button applies it. Auto Fade follows the slider.
 */
@Composable
private fun AutoToolCard(vm: OnionViewModel, id: String, track: Track, tool: AutoTool, busy: Boolean) {
    val applied = autoStrengthOf(track, tool.key)
    val on = applied != null
    var pick by remember(applied, track.id) { mutableFloatStateOf((applied ?: tool.defaultStrength).toFloat()) }
    val picked = pick.roundToInt()
    val changed = on && picked != applied
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(FxCard).border(1.dp, FxCardLine, RoundedCornerShape(20.dp)).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(tool.name, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                    if (tool.pro) { Spacer(Modifier.width(8.dp)); FxCrown(14.dp) }
                }
                Text(tool.blurb, color = Color(0xFF8E8E96), fontSize = 13.sp, lineHeight = 18.sp)
            }
            Spacer(Modifier.width(10.dp))
            Switch(
                on, { want -> if (want) vm.applyAuto(id, track.id, tool.key, picked.coerceAtLeast(1)) else vm.removeAuto(id, track.id, tool.key) },
                enabled = !busy,
                colors = SwitchDefaults.colors(checkedTrackColor = FxPurple, uncheckedTrackColor = Color(0xFF26262A), uncheckedThumbColor = Color(0xFFB9BCC8), uncheckedBorderColor = Color.Transparent),
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Strength", color = Color(0xFFA0A0A8), fontSize = 15.sp, modifier = Modifier.weight(1f))
            Text("$picked%", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        }
        Slider(
            value = pick, onValueChange = { pick = it }, valueRange = 0f..100f,
            onValueChangeFinished = { if (on && !tool.renders && !busy) vm.applyAuto(id, track.id, tool.key, picked) },
            colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = FxPurple, inactiveTrackColor = Color(0xFF26262A)),
        )
        if (tool.renders && (!on || changed)) {
            Box(
                Modifier.fillMaxWidth().height(50.dp).clip(RoundedCornerShape(99.dp)).background(if (busy) Color(0xFF3A2A3C) else FxPurple)
                    .clickable(enabled = !busy) { vm.applyAuto(id, track.id, tool.key, picked) },
                contentAlignment = Alignment.Center,
            ) { Text(if (on) "Update to $picked%" else "Apply ${tool.name}", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold) }
        }
    }
}

/**
 * This clip's own volume, same -48 to +9 dB fader as the layer volume above it. Only the selected clip changes; the other clips
 * in its lane keep their level. The clip plays at layer volume times clip volume.
 */
@Composable
private fun ClipVolumeSlider(vm: OnionViewModel, id: String, track: Track, alone: Boolean) {
    var dragging by remember { mutableStateOf(false) }
    Column {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Clip volume", color = C.Text2, fontSize = 13.sp)
                Text(if (alone) "Only ${track.name}, not the rest of its lane" else "This clip, on top of the layer volume", color = C.Text3, fontSize = 11.sp)
            }
            if (track.clipVolume != 1f) TextButton({ vm.setClipVolume(id, track.id, 1f) }) { Text("Reset", color = C.Text2, fontSize = 12.sp) }
            Text(VolumeScale.label(track.clipVolume), color = C.Text, fontSize = 13.sp)
        }
        Slider(
            value = VolumeScale.linearToDb(track.clipVolume),
            onValueChange = { db ->
                if (!dragging) { dragging = true; vm.beginClipEditHistory(id) }   // one undo step per drag
                vm.setClipVolumeLive(id, track.id, VolumeScale.dbToLinear(db))
            },
            onValueChangeFinished = { dragging = false },
            valueRange = VolumeScale.MIN_DB..VolumeScale.MAX_DB,
            colors = SliderDefaults.colors(thumbColor = C.Accent, activeTrackColor = C.AccentInk, inactiveTrackColor = C.Surface3),
        )
    }
}

/** Auto panning: the sound travels left and right by itself. Strength is how far it goes, the + and - buttons set how fast. */
@Composable
private fun AutoPanCard(vm: OnionViewModel, id: String, track: Track) {
    val st = track.effects["autopan"]?.takeIf { it.preset?.startsWith(AUTOPAN_PREFIX) == true }
    val on = st?.enabled == true
    val step = (st?.preset?.removePrefix(AUTOPAN_PREFIX)?.toIntOrNull() ?: 5).coerceIn(1, 12)
    var strength by remember(st?.amount, track.id) { mutableFloatStateOf((st?.amount ?: 70).toFloat()) }
    Column(
        Modifier.padding(bottom = 18.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(FxCard).border(1.dp, FxCardLine, RoundedCornerShape(20.dp)).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Auto panning", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Text("The voice swings from side to side on its own", color = Color(0xFF8E8E96), fontSize = 13.sp)
            }
            Switch(on, { vm.toggleAutoPan(id, track.id) }, colors = SwitchDefaults.colors(checkedTrackColor = FxPurple, uncheckedTrackColor = Color(0xFF26262A), uncheckedThumbColor = Color(0xFFB9BCC8), uncheckedBorderColor = Color.Transparent))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Strength", color = Color(0xFFA0A0A8), fontSize = 15.sp, modifier = Modifier.weight(1f))
            Text("${strength.roundToInt()}%", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        }
        Slider(
            value = strength, onValueChange = { strength = it }, valueRange = 0f..100f,
            onValueChangeFinished = { vm.setAutoPanStrength(id, track.id, strength.roundToInt()) },
            colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = FxPurple, inactiveTrackColor = Color(0xFF26262A)),
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Speed", color = Color(0xFFA0A0A8), fontSize = 15.sp)
                Text(String.format("%.1f Hz · %d of 12", autoPanSpeedHz(step), step), color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            }
            FxStepButton(Icons.Default.Remove, "Slower", enabled = step > 1) { vm.setAutoPanSpeed(id, track.id, step - 1) }
            Spacer(Modifier.width(10.dp))
            FxStepButton(Icons.Default.Add, "Faster", enabled = step < 12) { vm.setAutoPanSpeed(id, track.id, step + 1) }
        }
    }
}

@Composable
private fun FxStepButton(icon: androidx.compose.ui.graphics.vector.ImageVector, desc: String, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(46.dp).clip(RoundedCornerShape(14.dp)).background(FxPill).border(1.dp, FxPillLine, RoundedCornerShape(14.dp)).clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, desc, tint = if (enabled) Color.White else Color(0xFF55555C), modifier = Modifier.size(22.dp)) }
}

@Composable
private fun FxSectionLabel(text: String, crown: Boolean = false) {
    Row(Modifier.padding(bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text.uppercase(), color = FxLabel, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.4.sp)
        if (crown) { Spacer(Modifier.width(8.dp)); FxCrown(18.dp) }
    }
}

/** Outlined gold crown, the web page's Pro marker. */
@Composable
private fun FxCrown(size: Dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val path = Path().apply {
            moveTo(w * .10f, h * .76f); lineTo(w * .04f, h * .28f); lineTo(w * .32f, h * .52f); lineTo(w * .50f, h * .14f)
            lineTo(w * .68f, h * .52f); lineTo(w * .96f, h * .28f); lineTo(w * .90f, h * .76f); close()
        }
        drawPath(path, FxGold, style = Stroke(width = w * .09f, join = StrokeJoin.Round))
        drawLine(FxGold, Offset(w * .12f, h * .92f), Offset(w * .88f, h * .92f), strokeWidth = w * .09f, cap = StrokeCap.Round)
    }
}
