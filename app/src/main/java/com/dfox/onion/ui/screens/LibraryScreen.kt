package com.dfox.onion.ui.screens

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dfox.onion.OnionViewModel
import com.dfox.onion.data.Project
import com.dfox.onion.ui.components.*
import com.dfox.onion.ui.theme.OnionColors as C
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(vm: OnionViewModel, onOpen: (String) -> Unit, onMenu: () -> Unit, onSettingsOf: (String) -> Unit) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    var tab by remember { mutableIntStateOf(0) }
    val showFinished by vm.showFinished.collectAsStateWithLifecycle()
    LaunchedEffect(showFinished) { if (showFinished) { tab = 1; vm.consumeShowFinished() } }   // a Save just finished: show it under Finished
    var actionsFor by remember { mutableStateOf<Project?>(null) }
    var renaming by remember { mutableStateOf<Project?>(null) }
    var deleting by remember { mutableStateOf<Project?>(null) }
    // Download a finished project. Android 10+ saves straight to Music/Onion; Android 8-9 asks where to put it.
    var pickFor by remember { mutableStateOf<Project?>(null) }
    val pickDestination = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("*/*")) { uri ->
        pickFor?.let { p -> if (uri != null) vm.saveFinishedTo(p.id, uri) }
        pickFor = null
    }
    fun download(p: Project) {
        if (!vm.downloadNeedsPicker) vm.downloadFinished(p.id)
        else if (!vm.hasSavedMix(p.id)) vm.notify("That mix is no longer stored on this device. Open the project and save it from Review.")
        else { pickFor = p; pickDestination.launch(com.dfox.onion.export.PublishNames.displayName(p.name, p.mixFormat ?: "wav", false)) }
    }
    val q = ui.query.trim().lowercase()
    val inTab = ui.projects.filter { it.finished == (tab == 1) }
    val list = inTab.filter { it.name.lowercase().contains(q) }

    val openArchive = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) vm.importDfox(uri) { id -> if (id != null) onOpen(id) } }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(38.dp).clip(RoundedCornerShape(12.dp)).background(C.AccentSoft), contentAlignment = Alignment.Center) {
                Icon(Icons.Default.GraphicEq, null, tint = C.Accent)
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("Onion", fontWeight = FontWeight.Bold, fontSize = 18.sp, color = C.Text)
                Text("Vocal production studio", fontSize = 12.sp, color = C.Text2)
            }
            IconButton(onMenu) { Icon(Icons.Default.Menu, "Open menu") }
        }
        SectionTitle("Projects", if (ui.projects.isEmpty()) "Your sessions are stored on this device" else "${ui.projects.size} project${if (ui.projects.size == 1) "" else "s"} on this device")
        Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PrimaryButton("New", { onOpen(vm.newProject()) }, icon = Icons.Default.Add)
            SubtleButton("Import .onion", { openArchive.launch(arrayOf("*/*")) }, icon = Icons.Default.Archive)
        }
        Spacer(Modifier.height(8.dp))
        TabRow(tab, containerColor = C.Bg, contentColor = C.Accent) {
            listOf("Unfinished", "Finished").forEachIndexed { i, t ->
                val n = ui.projects.count { it.finished == (i == 1) }
                Tab(tab == i, { tab = i }, text = { Text("$t ($n)") }, unselectedContentColor = C.Text2)
            }
        }
        if (ui.projects.isNotEmpty()) OutlinedTextField(
            ui.query, vm::setQuery, Modifier.fillMaxWidth().padding(16.dp, 12.dp, 16.dp, 4.dp), singleLine = true,
            placeholder = { Text("Search projects") }, leadingIcon = { Icon(Icons.Default.Search, null) },
            shape = RoundedCornerShape(999.dp),
        )
        when {
            !ui.loaded -> EmptyState(Icons.Default.HourglassTop, "Loading…", "Opening your projects")
            ui.projects.isEmpty() -> EmptyState(Icons.Default.MusicNote, "Your studio starts here",
                "Create a project, record a vocal or bring in a beat. Everything stays on this device.") {
                PrimaryButton("Create first project", { onOpen(vm.newProject()) }, icon = Icons.Default.Add)
            }
            list.isEmpty() -> EmptyState(Icons.Default.Search, "Nothing here",
                if (tab == 1) "No finished projects yet. Export a project and it appears here." else "No unfinished projects match.")
            tab == 1 -> LazyColumn(Modifier.weight(1f)) {
                items(list.size) { i -> FinishedRow(list[i], onDownload = { download(list[i]) }) { actionsFor = list[i] } }
            }
            else -> LazyVerticalGrid(GridCells.Fixed(2), Modifier.weight(1f), contentPadding = PaddingValues(16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items(list, key = { it.id }) { p -> ProjectCard(p, i = ui.projects.indexOf(p), onOpen = { onOpen(p.id) }, onMore = { actionsFor = p }) }
            }
        }
        Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Shield, null, tint = C.Text3, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(6.dp)); Text("Saved locally on this device", color = C.Text3, fontSize = 12.sp)
        }
    }

    actionsFor?.let { p ->
        ActionSheet(p.name, listOf(
            SheetAction("Open", Icons.Default.OpenInNew) { onOpen(p.id) },
            *(if (p.finished) arrayOf(SheetAction("Download to device", Icons.Default.Download) { download(p) }) else emptyArray<SheetAction>()),
            SheetAction("Rename", Icons.Default.Edit) { renaming = p },
            SheetAction("Saved settings", Icons.Default.History) { onSettingsOf(p.id) },
            SheetAction("Duplicate", Icons.Default.ContentCopy) { vm.duplicate(p.id) },
            SheetAction(if (p.finished) "Move to unfinished" else "Mark as finished", Icons.Default.CheckCircle) { vm.setFinished(p.id, !p.finished) },
            SheetAction("Delete", Icons.Default.Delete, danger = true) { deleting = p },
        )) { actionsFor = null }
    }
    renaming?.let { p -> TextPromptDialog("Rename project", p.name, onDismiss = { renaming = null }) { vm.rename(p.id, it) } }
    deleting?.let { p -> ConfirmDialog("Delete “${p.name}”?", "The project and its recordings will be removed from this device. This can't be undone.", "Delete", { deleting = null }) { vm.delete(p.id) } }
}

@Composable
private fun ProjectCard(p: Project, i: Int, onOpen: () -> Unit, onMore: () -> Unit) {
    val color = C.TrackColors[i.coerceAtLeast(0) % C.TrackColors.size]
    Column(Modifier.clip(RoundedCornerShape(16.dp)).background(C.Surface).border(1.dp, C.Border, RoundedCornerShape(16.dp))) {
        Box(Modifier.fillMaxWidth().height(96.dp).background(C.Surface2).clickable(onClick = onOpen).padding(16.dp), contentAlignment = Alignment.Center) {
            if (p.tracks.isEmpty()) Icon(Icons.Default.GraphicEq, null, tint = C.Text3, modifier = Modifier.size(30.dp))
            else WaveformStrip(p.id, color, Modifier.fillMaxSize())
        }
        Row(Modifier.padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).clickable(onClick = onOpen)) {
                Text(p.name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, color = C.Text)
                Text("${DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(p.updated))} · ${p.tracks.size} track${if (p.tracks.size == 1) "" else "s"}", fontSize = 11.sp, color = C.Text2)
            }
            IconButton(onMore) { Icon(Icons.Default.MoreHoriz, "Actions for ${p.name}") }
        }
    }
}

@Composable
private fun FinishedRow(p: Project, onDownload: () -> Unit, onMore: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(C.AccentSoft), contentAlignment = Alignment.Center) {
            Icon(Icons.Default.PlayArrow, "Play ${p.name}", tint = C.Accent)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(p.name, fontWeight = FontWeight.SemiBold, color = C.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(p.updated)) + (p.mixFormat?.let { " · ${it.uppercase()}" } ?: ""), fontSize = 12.sp, color = C.Text2)
        }
        IconButton(onDownload) { Icon(Icons.Default.Download, "Download ${p.name} to device", tint = C.Accent) }
        IconButton(onMore) { Icon(Icons.Default.MoreVert, "Options for ${p.name}") }
    }
}
