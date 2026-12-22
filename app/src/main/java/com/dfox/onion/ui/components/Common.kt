package com.dfox.onion.ui.components

import com.dfox.onion.data.VolumeScale
import androidx.compose.foundation.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.dfox.onion.ui.theme.OnionColors as C
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OnionTopBar(
    title: String,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    TopAppBar(
        title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold) },
        navigationIcon = {
            if (onBack != null) IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
        },
        actions = actions,
        colors = TopAppBarDefaults.topAppBarColors(containerColor = C.Bg, titleContentColor = C.Text, actionIconContentColor = C.Text, navigationIconContentColor = C.Text),
    )
}

@Composable
fun PrimaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null, enabled: Boolean = true) {
    Button(
        onClick = onClick, enabled = enabled, modifier = modifier.heightIn(min = 44.dp),
        colors = ButtonDefaults.buttonColors(containerColor = C.AccentInk, contentColor = Color.White),
        shape = RoundedCornerShape(999.dp),
    ) {
        if (icon != null) { Icon(icon, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)) }
        Text(text, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun SubtleButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null) {
    OutlinedButton(
        onClick = onClick, modifier = modifier.heightIn(min = 44.dp), shape = RoundedCornerShape(999.dp),
        border = BorderStroke(1.dp, C.BorderStrong), colors = ButtonDefaults.outlinedButtonColors(contentColor = C.Text),
    ) {
        if (icon != null) { Icon(icon, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)) }
        Text(text)
    }
}

@Composable
fun SectionTitle(title: String, subtitle: String? = null) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(title, style = MaterialTheme.typography.headlineMedium, color = C.Text)
        if (subtitle != null) Text(subtitle, color = C.Text2, fontSize = 14.sp)
    }
}

@Composable
fun ListRow(icon: ImageVector, label: String, onClick: () -> Unit, trailing: String? = null) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(C.Surface3), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = C.Accent, modifier = Modifier.size(20.dp))
        }
        Spacer(Modifier.width(14.dp))
        Text(label, Modifier.weight(1f), color = C.Text)
        if (trailing != null) Text(trailing, color = C.Text2, fontSize = 13.sp)
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = C.Text3)
    }
    HorizontalDivider(color = C.Border)
}

@Composable
fun EmptyState(icon: ImageVector, title: String, body: String, action: (@Composable () -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(64.dp).clip(CircleShape).background(C.AccentSoft), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = C.Accent, modifier = Modifier.size(30.dp))
        }
        Spacer(Modifier.height(16.dp))
        Text(title, style = MaterialTheme.typography.titleLarge, color = C.Text)
        Spacer(Modifier.height(6.dp))
        Text(body, color = C.Text2, fontSize = 14.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        if (action != null) { Spacer(Modifier.height(20.dp)); action() }
    }
}

/** Decorative waveform. Replaced by real peak data once the engine writes audio files. */
@Composable
fun WaveformStrip(seed: String, color: Color, modifier: Modifier = Modifier, bars: Int = 48) {
    val heights = remember(seed) {
        val r = Random(seed.hashCode())
        List(bars) { i -> (0.25f + 0.75f * abs(sin(i * 0.37f + r.nextFloat())) * r.nextFloat().coerceAtLeast(0.3f)).coerceIn(0.12f, 1f) }
    }
    Canvas(modifier) {
        val w = size.width / bars
        heights.forEachIndexed { i, h ->
            val bh = size.height * h
            drawRoundRect(
                color, topLeft = Offset(i * w + w * 0.2f, (size.height - bh) / 2),
                size = Size(w * 0.6f, bh), cornerRadius = androidx.compose.ui.geometry.CornerRadius(w * 0.3f),
            )
        }
    }
}

@Composable
fun LabeledSlider(label: String, value: Float, onChange: (Float) -> Unit, range: ClosedFloatingPointRange<Float> = 0f..100f, valueText: String, modifier: Modifier = Modifier) {
    Column(modifier) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, color = C.Text2, fontSize = 13.sp)
            Text(valueText, color = C.Text, fontSize = 13.sp)
        }
        Slider(
            value = value, onValueChange = onChange, valueRange = range,
            colors = SliderDefaults.colors(thumbColor = C.Accent, activeTrackColor = C.AccentInk, inactiveTrackColor = C.Surface3),
        )
    }
}

@Composable
fun TextPromptDialog(title: String, initial: String, confirm: String = "Save", onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = C.Surface2,
        title = { Text(title, color = C.Text) },
        text = { OutlinedTextField(text, { text = it.take(128) }, singleLine = true) },
        confirmButton = { TextButton({ onConfirm(text); onDismiss() }) { Text(confirm, color = C.Accent) } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel", color = C.Text2) } },
    )
}

@Composable
fun ConfirmDialog(title: String, body: String, confirm: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = C.Surface2,
        title = { Text(title, color = C.Text) }, text = { Text(body, color = C.Text2) },
        confirmButton = { TextButton({ onConfirm(); onDismiss() }) { Text(confirm, color = C.Danger) } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel", color = C.Text2) } },
    )
}

data class SheetAction(val label: String, val icon: ImageVector, val danger: Boolean = false, val subtitle: String? = null, val onClick: () -> Unit)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActionSheet(title: String, actions: List<SheetAction>, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = C.Surface2) {
        Text(title, Modifier.padding(horizontal = 20.dp, vertical = 8.dp), color = C.Text, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        actions.forEach { a ->
            Row(
                Modifier.fillMaxWidth().clickable { onDismiss(); a.onClick() }.padding(horizontal = 20.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(a.icon, null, tint = if (a.danger) C.Danger else C.Text2)
                Spacer(Modifier.width(16.dp))
                Column {
                    Text(a.label, color = if (a.danger) C.Danger else C.Text)
                    a.subtitle?.let { Text(it, color = C.Text2.copy(alpha = 0.6f), fontSize = 12.sp) }
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

fun fmtTime(sec: Float): String {
    val s = sec.coerceAtLeast(0f)
    val m = (s / 60).toInt(); val r = s - m * 60
    return "%02d:%02d.%d".format(m, r.toInt(), ((r % 1f) * 10).toInt())
}

/** Blocking "working…" popup. Cannot be dismissed by tapping outside or Back; [onBackground] adds a button for work that continues anyway. */
@Composable
fun ProcessingDialog(title: String, detail: String?, onBackground: (() -> Unit)? = null) {
    AlertDialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        containerColor = C.Surface2,
        title = { Text(title, color = C.Text) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                LinearProgressIndicator(Modifier.fillMaxWidth(), color = C.Accent, trackColor = C.Surface3)
                if (!detail.isNullOrBlank()) Text(detail, color = C.Text2, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        },
        confirmButton = { if (onBackground != null) TextButton(onBackground) { Text("Continue in background", color = C.Accent) } },
    )
}

/** Live monitor level, on the same range and readout as the layer volume faders. */
@Composable
fun MonitorVolumeSlider(volume: Float, onChange: (Float) -> Unit) {
    LabeledSlider("Live monitor volume", VolumeScale.linearToDb(volume), { onChange(VolumeScale.dbToLinear(it)) }, VolumeScale.MIN_DB..VolumeScale.MAX_DB, VolumeScale.label(volume))
}
