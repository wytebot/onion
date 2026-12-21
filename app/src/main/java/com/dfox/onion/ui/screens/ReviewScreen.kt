package com.dfox.onion.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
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
import kotlinx.coroutines.delay
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dfox.onion.OnionViewModel
import com.dfox.onion.export.JobState
import com.dfox.onion.export.statusLine
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.dfox.onion.audio.Mp3Encoder
import com.dfox.onion.audio.mixMime
import com.dfox.onion.export.MediaStorePublisher
import com.dfox.onion.data.premiumFeatureLabels
import com.dfox.onion.ui.components.*
import com.dfox.onion.ui.theme.OnionColors as C

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReviewScreen(vm: OnionViewModel, id: String, onBack: () -> Unit, onPro: () -> Unit, onListen: (String) -> Unit = {}) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    DisposableEffect(id) { onDispose { vm.stopPreview() } }
    val p = ui.projects.firstOrNull { it.id == id }
    if (p == null) { LaunchedEffect(Unit) { onBack() }; return }
    var name by remember(p.id) { mutableStateOf(p.name) }
    // Preview player: poll the position for the seek bar while it plays.
    var position by remember { mutableIntStateOf(0) }
    var duration by remember { mutableIntStateOf(0) }
    var scrubbing by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(ui.previewPlaying) {
        while (true) {
            if (scrubbing == null) { position = vm.previewPositionMs(); duration = vm.previewDurationMs() }
            delay(if (ui.previewPlaying) 150L else 400L)
        }
    }
    var format by remember { mutableStateOf("wav") }
    val formats = remember { buildList { add("wav" to "WAV (lossless)"); add("m4a" to "M4A (AAC)"); if (Mp3Encoder.available) add("mp3" to "MP3 (192 kbps)") } }
    // Background exports post a notice when they finish. Android 13+ asks before an app can post, so ask on the first export.
    val ctx = LocalContext.current
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    fun askNotifications() {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    val saveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(mixMime(format))) { uri: Uri? ->
        if (uri != null) { askNotifications(); vm.exportMix(id, format, uri) }
    }
    Column(Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState())) {
        OnionTopBar("Review", onBack = onBack)
        Box(Modifier.padding(16.dp).fillMaxWidth().aspectRatio(1.6f).clip(RoundedCornerShape(20.dp)).background(C.Surface2), contentAlignment = Alignment.Center) {
            Icon(Icons.Default.MusicNote, null, tint = C.Accent, modifier = Modifier.size(56.dp))
        }
        // Listen to the mix before exporting: the same offline render the export uses. Preview is free.
        Column(Modifier.padding(horizontal = 16.dp)) {
            val total = duration.coerceAtLeast(1)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.size(52.dp).clip(CircleShape).background(C.Accent).clickable(enabled = !ui.previewRendering) { vm.togglePreview(id) }, contentAlignment = Alignment.Center) {
                    if (ui.previewRendering) CircularProgressIndicator(Modifier.size(24.dp), color = androidx.compose.ui.graphics.Color.White, strokeWidth = 2.5.dp)
                    else Icon(if (ui.previewPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, if (ui.previewPlaying) "Pause preview" else "Play preview", tint = androidx.compose.ui.graphics.Color.White, modifier = Modifier.size(30.dp))
                }
                Column(Modifier.weight(1f)) {
                    Slider(
                        value = (scrubbing ?: (position.toFloat() / total)).coerceIn(0f, 1f),
                        onValueChange = { scrubbing = it },
                        onValueChangeFinished = {
                            scrubbing?.let { f -> vm.seekPreview((f * total).toInt()); position = (f * total).toInt() }
                            scrubbing = null
                        },
                        enabled = duration > 0,
                        colors = SliderDefaults.colors(thumbColor = C.Accent, activeTrackColor = C.AccentInk, inactiveTrackColor = C.Surface3),
                    )
                    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(fmtTime(((scrubbing?.times(total)) ?: position.toFloat()) / 1000f), color = C.Text2, fontSize = 12.sp)
                        Text(if (ui.previewRendering) "Preparing preview…" else if (duration > 0) fmtTime(duration / 1000f) else fmtTime(p.lengthSec), color = C.Text2, fontSize = 12.sp)
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(name, { name = it.take(128); vm.rename(id, name) }, Modifier.fillMaxWidth().padding(horizontal = 16.dp), singleLine = true,
            label = { Text("Track title") }, supportingText = { Text("${name.length}/128") })
        WaveformStrip(p.id, C.Accent, Modifier.fillMaxWidth().height(64.dp).padding(16.dp, 8.dp))
        Text("${p.tracks.size} tracks · ${fmtTime(p.lengthSec)}", Modifier.padding(horizontal = 16.dp), color = C.Text2, fontSize = 13.sp)
        if (p.premiumUsed) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(if (ui.proPlan == null) "This project uses Pro tools. Pro is required to download or save the final mix." else "Pro tools in this project", color = C.Accent, fontSize = 12.sp)
                Text(p.premiumFeatureLabels.joinToString(" · "), color = C.Text2, fontSize = 11.sp)
            }
        }
        Spacer(Modifier.height(16.dp))
        Text("Format", Modifier.padding(horizontal = 16.dp), color = C.Text, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
        Row(Modifier.padding(16.dp, 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            formats.forEach { (k, l) -> FilterChip(format == k, { format = k }, { Text(l) }) }
        }
        val projectJobs = ui.exportJobs.filter { it.projectId == id }.sortedByDescending { it.createdAt }.take(5)
        if (projectJobs.isNotEmpty()) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Exports", color = C.Text, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
                projectJobs.forEach { job ->
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        if (job.state == JobState.Rendering) LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text(job.statusLine(), color = C.Text2, fontSize = 12.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            when (job.state) {
                                JobState.Queued -> TextButton(onClick = { vm.cancelExport(job.id) }) { Text("Cancel") }
                                JobState.Ready -> Unit
                                JobState.Failed -> TextButton(onClick = { vm.retryExport(job.id) }) { Text("Retry") }
                                JobState.Rendering -> Unit
                            }
                            if (!job.active) TextButton(onClick = { vm.removeExport(job.id) }) { Text("Remove", color = C.Text2) }
                        }
                    }
                }
            }
        }
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val safeName = name.replace(Regex("[^A-Za-z0-9 _.-]"), "_").ifBlank { "Onion mix" }
            val toMusic = MediaStorePublisher.available
            // Download: the song goes onto the device. Android 10+: straight into Music/Onion. Older Android asks where to put it.
            PrimaryButton("Download",
                { if (toMusic) { askNotifications(); vm.exportMix(id, format, publish = true) } else saveLauncher.launch("$safeName.$format") }, Modifier.fillMaxWidth(), icon = Icons.Default.Download)
            // Save: renders the song and puts it under Finished in the library.
            SubtleButton("Save", { askNotifications(); vm.saveToFinished(id, format) }, Modifier.fillMaxWidth(), icon = Icons.Default.Save)
            if (p.premiumUsed && ui.proPlan == null) PrimaryButton("Unlock Pro to export", onPro, Modifier.fillMaxWidth(), icon = Icons.Default.WorkspacePremium)
            else SubtleButton("Onion Pro", onPro, Modifier.fillMaxWidth(), icon = Icons.Default.WorkspacePremium)
        }
    }
}
