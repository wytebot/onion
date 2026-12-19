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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dfox.onion.OnionViewModel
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
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(p.tracks, key = { it.id }) { t ->
                FilterChip(t.id == track.id, { vm.selectTrack(t.id) }, { Text(t.name) })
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
        Column(Modifier.padding(horizontal = 16.dp).clip(RoundedCornerShape(16.dp)).background(C.Surface2).border(1.dp, C.Accent.copy(alpha = .55f), RoundedCornerShape(16.dp)).padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Pro sound cards", color = C.Text, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                Text("FREE PREVIEW · PRO EXPORT", color = C.Accent, fontSize = 9.sp, fontWeight = FontWeight.Bold)
            }
            Text("One-tap production sounds from the web studio. Try them on this track; final mix export requires Pro.", color = C.Text2, fontSize = 11.sp)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                PHONE_PRO_CARDS.forEach { card ->
                    AssistChip(onClick = { vm.applyPhoneProCard(id, track.id, card) }, label = { Text(card.name) }, leadingIcon = { Icon(Icons.Default.WorkspacePremium, null, tint = C.Accent, modifier = Modifier.size(14.dp)) })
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
            LabeledSlider("Volume", track.volume, { vm.setVolume(id, track.id, it) }, 0f..1.5f, "${(track.volume * 100).toInt()}%")
            LabeledSlider("Pan", track.pan, { vm.setPan(id, track.id, it) }, -1f..1f,
                if (track.pan == 0f) "Centre" else if (track.pan < 0) "L ${(-track.pan * 100).toInt()}" else "R ${(track.pan * 100).toInt()}")
            LabeledSlider("Timing offset", track.offsetMs.toFloat(), { vm.setOffset(id, track.id, it.toInt()) }, -500f..500f, "${track.offsetMs} ms")
        }
        Spacer(Modifier.height(32.dp).navigationBarsPadding())
    }
}
