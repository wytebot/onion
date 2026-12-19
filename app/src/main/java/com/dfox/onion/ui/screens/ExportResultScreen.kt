package com.dfox.onion.ui.screens

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dfox.onion.OnionViewModel
import com.dfox.onion.audio.mixMime
import com.dfox.onion.export.JobState
import com.dfox.onion.export.PublishNames
import com.dfox.onion.ui.components.*
import com.dfox.onion.ui.theme.OnionColors as C
import kotlinx.coroutines.delay
import java.io.File

/** Shown when an export finishes (and from "Listen" in Review): play the exported file, then share, open or save it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExportResultScreen(vm: OnionViewModel, jobId: String, onBack: () -> Unit, onDone: () -> Unit) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val job = ui.exportJobs.firstOrNull { it.id == jobId }
    DisposableEffect(jobId) { onDispose { vm.stopResult() } }

    val ready = job != null && job.state == JobState.Ready && job.file != null && File(job.file).isFile
    val canPlay = ready && job != null && !job.stems

    // Poll the player for the seek bar while it plays.
    var position by remember { mutableIntStateOf(0) }
    var duration by remember { mutableIntStateOf(0) }
    var scrubbing by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(ui.resultPlaying) {
        while (true) {
            if (scrubbing == null) { position = vm.resultPositionMs(); duration = vm.resultDurationMs() }
            delay(if (ui.resultPlaying) 150L else 400L)
        }
    }

    val mime = if (job?.stems == true) "application/zip" else mixMime(job?.format ?: "wav")
    val saveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(mime)) { uri: Uri? ->
        if (uri != null) vm.saveJobTo(jobId, uri)
    }

    BackHandler { onBack() }
    Column(Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState())) {
        OnionTopBar(if (job?.stems == true) "Stems ready" else "Your export", onBack = onBack)
        if (job == null || !ready) {
            EmptyState(Icons.Default.ErrorOutline, "Export not available", "This export was removed or its file is gone. Go back and export again.")
            PrimaryButton("Back", onBack, Modifier.fillMaxWidth().padding(16.dp))
            return@Column
        }

        Box(Modifier.padding(16.dp).fillMaxWidth().aspectRatio(1.6f).clip(RoundedCornerShape(20.dp)).background(C.Surface2), contentAlignment = Alignment.Center) {
            Icon(if (job.stems) Icons.Default.Layers else Icons.Default.MusicNote, null, tint = C.Accent, modifier = Modifier.size(56.dp))
        }
        Text(job.projectName, Modifier.padding(horizontal = 16.dp), color = C.Text, fontSize = 20.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            if (job.stems) "Stems · ${job.format.uppercase()} · zip, one file per track" else "${job.format.uppercase()} mix · ${PublishNames.displayName(job.projectName, job.format, false)}",
            Modifier.padding(horizontal = 16.dp, vertical = 2.dp), color = C.Text2, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        if (job.savedUri != null) Text("Saved to ${PublishNames.placeLabel(job.stems)}", Modifier.padding(horizontal = 16.dp), color = C.Ok, fontSize = 12.sp)

        if (canPlay) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                val total = duration.coerceAtLeast(1)
                Slider(
                    value = (scrubbing ?: (position.toFloat() / total)).coerceIn(0f, 1f),
                    onValueChange = { scrubbing = it },
                    onValueChangeFinished = {
                        scrubbing?.let { f ->
                            vm.seekResult((f * total).toInt())
                            position = (f * total).toInt()
                        }
                        scrubbing = null
                    },
                    enabled = duration > 0,
                    colors = SliderDefaults.colors(thumbColor = C.Accent, activeTrackColor = C.AccentInk, inactiveTrackColor = C.Surface3),
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(fmtTime(((scrubbing?.times(total)) ?: position.toFloat()) / 1000f), color = C.Text2, fontSize = 12.sp)
                    Text(fmtTime(duration / 1000f), color = C.Text2, fontSize = 12.sp)
                }
            }
            PrimaryButton(if (ui.resultPlaying) "Pause" else "Play", { vm.toggleResult(jobId) }, Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                icon = if (ui.resultPlaying) Icons.Default.Pause else Icons.Default.PlayArrow)
        }

        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SubtleButton("Share", { vm.shareJob(jobId) }, Modifier.fillMaxWidth(), icon = Icons.Default.IosShare)
            if (job.savedUri != null && !job.stems) SubtleButton("Open in another player", { vm.openSaved(jobId) }, Modifier.fillMaxWidth(), icon = Icons.AutoMirrored.Filled.OpenInNew)
            SubtleButton("Save to another folder…", { saveLauncher.launch(PublishNames.displayName(job.projectName, job.format, job.stems)) }, Modifier.fillMaxWidth(), icon = Icons.Default.Download)
            SubtleButton("Back to project", onBack, Modifier.fillMaxWidth(), icon = Icons.Default.Edit)
            PrimaryButton("Done", onDone, Modifier.fillMaxWidth(), icon = Icons.Default.Check)
        }
    }
}
