package com.dfox.onion.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dfox.onion.OnionViewModel
import com.dfox.onion.ui.components.*
import com.dfox.onion.ui.theme.OnionColors as C

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReviewScreen(vm: OnionViewModel, id: String, onBack: () -> Unit, onPro: () -> Unit) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val engine by vm.engineState.collectAsStateWithLifecycle()
    val p = ui.projects.firstOrNull { it.id == id }
    if (p == null) { LaunchedEffect(Unit) { onBack() }; return }
    var name by remember(p.id) { mutableStateOf(p.name) }
    var format by remember { mutableStateOf("wav") }
    val saveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(if (format == "wav") "audio/wav" else "audio/mp4")) { uri: Uri? ->
        if (uri != null) vm.exportMix(id, format, uri)
    }

    Column(Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState())) {
        OnionTopBar("Review", onBack = onBack)
        Box(Modifier.padding(16.dp).fillMaxWidth().aspectRatio(1.6f).clip(RoundedCornerShape(20.dp)).background(C.Surface2), contentAlignment = Alignment.Center) {
            Icon(Icons.Default.MusicNote, null, tint = C.Accent, modifier = Modifier.size(56.dp))
        }
        OutlinedTextField(name, { name = it.take(128); vm.rename(id, name) }, Modifier.fillMaxWidth().padding(horizontal = 16.dp), singleLine = true,
            label = { Text("Track title") }, supportingText = { Text("${name.length}/128") })
        WaveformStrip(p.id, C.Accent, Modifier.fillMaxWidth().height(64.dp).padding(16.dp, 8.dp))
        Text("${p.tracks.size} tracks · ${fmtTime(p.lengthSec)}", Modifier.padding(horizontal = 16.dp), color = C.Text2, fontSize = 13.sp)
        if (p.premiumUsed && ui.proPlan == null) Text("This project uses Pro tools. You can preview your work for free; Pro is required to export the final mix.", Modifier.padding(horizontal = 16.dp, vertical = 8.dp), color = C.Accent, fontSize = 12.sp)
        Spacer(Modifier.height(16.dp))
        Text("Format", Modifier.padding(horizontal = 16.dp), color = C.Text, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
        Row(Modifier.padding(16.dp, 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("wav" to "WAV (lossless)", "m4a" to "M4A (AAC)").forEach { (k, l) -> FilterChip(format == k, { format = k }, { Text(l) }) }
        }
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SubtleButton(if (engine.playing) "Stop preview" else "Preview mix", { if (engine.playing) vm.stopAll(id) else vm.togglePlay() }, Modifier.fillMaxWidth(), icon = if (engine.playing) Icons.Default.Stop else Icons.Default.PlayArrow)
            PrimaryButton(if (ui.exporting) "Rendering…" else "Save mix to device", { if (!ui.exporting) if (p.premiumUsed && ui.proPlan == null) onPro() else saveLauncher.launch("${name.replace(Regex("[^A-Za-z0-9 _.-]"), "_").ifBlank { "Onion mix" }}.$format") }, Modifier.fillMaxWidth(), icon = Icons.Default.Download)
            if (!(p.premiumUsed && ui.proPlan == null)) SubtleButton("Share rendered mix", { if (!ui.exporting) vm.exportMix(id, format) }, Modifier.fillMaxWidth(), icon = Icons.Default.IosShare)
            SubtleButton("Export editable project (.dfox)", { vm.exportDfox(id) }, Modifier.fillMaxWidth(), icon = Icons.Default.Archive)
            if (p.premiumUsed && ui.proPlan == null) PrimaryButton("Unlock Pro to export", onPro, Modifier.fillMaxWidth(), icon = Icons.Default.WorkspacePremium)
            else SubtleButton("Onion Pro", onPro, Modifier.fillMaxWidth(), icon = Icons.Default.WorkspacePremium)
        }
    }
}
