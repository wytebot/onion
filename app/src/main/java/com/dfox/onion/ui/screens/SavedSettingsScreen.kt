package com.dfox.onion.ui.screens

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import java.text.DateFormat
import java.util.Date

@Composable
fun SavedSettingsScreen(vm: OnionViewModel, id: String, onBack: () -> Unit, onOpenStudio: () -> Unit) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val p = ui.projects.firstOrNull { it.id == id }
    if (p == null) { LaunchedEffect(Unit) { onBack() }; return }
    var rename by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        OnionTopBar(p.name, onBack = onBack)
        SectionTitle("Saved settings", "Restoring replaces that track's current mix and effects with the saved entry.")
        Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PrimaryButton("Open studio", onOpenStudio, icon = Icons.Default.GraphicEq)
            SubtleButton("Save all", { vm.saveAllSettings(id) }, icon = Icons.Default.Save)
            SubtleButton("Rename", { rename = true })
        }
        Spacer(Modifier.height(8.dp))
        if (p.savedSettings.isEmpty()) EmptyState(Icons.Default.Save, "No saved settings yet", "Tap “Save all” in the studio to keep a restore point for every track.")
        else LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(p.savedSettings, key = { it.id }) { s ->
                val on = s.effects.count { it.value.enabled }
                val exists = p.tracks.any { it.id == s.trackId }
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(C.Surface).border(1.dp, C.Border, RoundedCornerShape(14.dp)).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(s.trackName, color = C.Text, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
                        Text(DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(s.savedAt)), color = C.Text2, fontSize = 11.sp)
                        Text("$on effect${if (on == 1) "" else "s"} on · ${(s.volume * 100).toInt()}% volume", color = C.Text2, fontSize = 11.sp)
                    }
                    PrimaryButton("Restore", { vm.restoreSetting(id, s); vm.notify("Restored ${s.trackName}") }, enabled = exists)
                    IconButton({ vm.deleteSetting(id, s.id) }) { Icon(Icons.Default.Delete, "Delete saved settings", tint = C.Text2) }
                }
            }
        }
    }
    if (rename) TextPromptDialog("Rename project", p.name, onDismiss = { rename = false }) { vm.rename(id, it) }
}
