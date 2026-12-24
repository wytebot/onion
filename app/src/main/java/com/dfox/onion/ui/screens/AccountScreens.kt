package com.dfox.onion.ui.screens

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.RadioButton
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dfox.onion.BuildConfig
import com.dfox.onion.OnionViewModel
import com.dfox.onion.data.*
import com.dfox.onion.ui.components.*
import com.dfox.onion.ui.theme.OnionColors as C
import kotlinx.coroutines.launch

@Composable
fun ProScreen(vm: OnionViewModel, onBack: () -> Unit) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { vm.refreshPro() }
    val scope = rememberCoroutineScope()
    var checkout by remember { mutableStateOf<com.dfox.onion.account.BillingApi.Checkout?>(null) }
    var checkoutPlan by remember { mutableStateOf<Plan?>(null) }
    var checkoutBusy by remember { mutableStateOf(false) }
    var checkoutError by remember { mutableStateOf("") }
    var currency by remember { mutableStateOf("USD") }
    val activity = LocalContext.current as? android.app.Activity
    Column(Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState())) {
        OnionTopBar("Onion Pro", onBack = onBack)
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(ui.userEmail ?: "Not signed in", color = C.Text, fontWeight = FontWeight.SemiBold)
                Text(
                    if (ui.proPlan != null) "Pro ${ui.proPlan?.name.orEmpty().lowercase()} · until " + java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(ui.proExpiresAt))
                    else if (ui.userEmail != null) "No active Pro plan" else "Sign in to buy or restore Pro",
                    color = C.Text2, fontSize = 12.sp,
                )
            }
            if (ui.userEmail == null) PrimaryButton(if (ui.accountBusy) "…" else "Sign in", { activity?.let(vm::signIn) }, enabled = !ui.accountBusy)
            else Column(horizontalAlignment = Alignment.CenterHorizontally) {
                SubtleButton("Sign out", { vm.signOut(activity) })
                Text(ui.userEmail.orEmpty(), color = C.Text2.copy(alpha = 0.6f), fontSize = 12.sp)
            }
        }
        if (ui.billingPending) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).clip(RoundedCornerShape(12.dp)).background(C.Surface).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.HourglassTop, null, tint = C.Accent)
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text("Payment awaiting confirmation", color = C.Text, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    Text("Onion checks with the billing server when you return. Pro unlocks only after verification.", color = C.Text2, fontSize = 11.sp)
                }
                TextButton(onClick = vm::refreshPro) { Text("Check", color = C.Accent) }
            }
        }
        if (ui.userEmail != null) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = vm::refreshPro, enabled = !ui.accountBusy) { Text("Restore / refresh Pro", color = C.Accent) }
            }
        }
        SectionTitle(
            if (ui.proPlan == null) "Unlock everything" else "Upgrade your plan",
            "Everything is free to try while you create. Exporting a mix that uses Pro features needs a plan. No automatic renewal.",
        )
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("Auto Clean, Denoise Voice and Auto Key Corrector", "Premium bass, punch, reverb, delay and telephone cards", "Premium pitch correction and stereo movement", "Preview Pro sounds before paying", "Export finished mixes while your Pro plan is active").forEach { item ->
                Row(verticalAlignment = Alignment.CenterVertically) { Icon(Icons.Default.CheckCircle, null, tint = C.Accent, modifier = Modifier.size(16.dp)); Spacer(Modifier.width(8.dp)); Text(item, color = C.Text2, fontSize = 12.sp) }
            }
        }
        if (BuildConfig.API_BASE_URL.isBlank() || BuildConfig.API_BASE_URL.contains("YOUR-DOMAIN")) {
            Text("Billing server URL is not configured in this build. Set onion.apiBaseUrl to the deployed Onion API origin before accepting payments.", Modifier.padding(horizontal = 16.dp, vertical = 6.dp), color = C.Danger, fontSize = 12.sp)
        }
        Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(currency == "USD", { currency = "USD" }, { Text("Pay in $ · USD") })
            FilterChip(currency == "NGN", { currency = "NGN" }, { Text("Pay in ₦ · NGN") })
        }
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            // The plan you are subscribed to is not offered again. The others stay for upgrading.
            PLANS.filter { it.id != ui.proPlan }.forEach { plan ->
                val shape = RoundedCornerShape(16.dp)
                Row(Modifier.fillMaxWidth().clip(shape).background(C.Surface).border(1.dp, if (plan.popular) C.Accent else C.Border, shape).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(plan.name, color = C.Text, fontWeight = FontWeight.SemiBold)
                            if (plan.popular) { Spacer(Modifier.width(8.dp)); Text("POPULAR", color = C.Accent, fontSize = 10.sp, fontWeight = FontWeight.Bold) }
                        }
                        Text("${plan.period} access · one-time payment", color = C.Text2, fontSize = 12.sp)
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(if (currency == "USD") "$" + "%.2f".format(plan.usd) else "₦" + String.format("%,.0f", plan.usd * ui.usdNgnRate), color = C.Text, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                        Text(if (currency == "USD") "≈ ₦" + String.format("%,.0f", plan.usd * ui.usdNgnRate) else "$" + "%.2f".format(plan.usd), color = C.Text2, fontSize = 12.sp)
                    }
                    Spacer(Modifier.width(12.dp))
                    PrimaryButton(
                        if (ui.userEmail == null) "Sign in" else if (checkoutBusy) "…" else "Choose",
                        {
                            if (ui.userEmail == null) activity?.let(vm::signIn)
                            else if (!checkoutBusy) scope.launch {
                                checkoutBusy = true; checkoutError = ""
                                vm.prepareNativeCheckout(plan.id, currency)
                                    .onSuccess { checkoutPlan = plan; checkout = it }
                                    .onFailure { checkoutError = it.message ?: "Couldn't start payment" }
                                checkoutBusy = false
                            }
                        }, enabled = !ui.accountBusy && !checkoutBusy
                    )
                }
            }
        }
        if (ui.userEmail != null) {
            SectionTitle("Payment history", "Recent billing attempts from your Onion account.")
            if (ui.billingTransactions.isEmpty()) {
                Text(if (ui.billingHistoryAvailable) "No payments found yet." else "Payment history is unavailable. Check your connection and refresh.", Modifier.padding(horizontal = 16.dp), color = C.Text3, fontSize = 12.sp)
            } else {
                Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ui.billingTransactions.forEach { tx ->
                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(C.Surface).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("${tx.plan.replaceFirstChar { it.uppercase() }} · ${tx.status.replace('_', ' ')}", color = C.Text, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                                Text(tx.reference, color = C.Text3, fontSize = 9.sp)
                                Text(if (tx.createdAt > 0) java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(tx.createdAt)) else "Date unavailable", color = C.Text2, fontSize = 10.sp)
                            }
                            Column(horizontalAlignment = Alignment.End) {
                                Text(if (tx.currency == "USD") "$" + "%.2f".format(tx.amount) else "₦" + String.format("%,.0f", tx.amount), color = C.Text, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                // A dollar bill also shows naira, at the current rate (not necessarily the rate on the day it was made).
                                if (tx.currency == "USD") Text("≈ ₦" + String.format("%,.0f", tx.amount * ui.usdNgnRate), color = C.Text2, fontSize = 10.sp)
                            }
                        }
                    }
                }
            }
        }
        Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.Top) {
            Icon(Icons.Default.Shield, null, tint = C.Text3, modifier = Modifier.size(16.dp)); Spacer(Modifier.width(8.dp))
            Text("Pay by card in dollars or naira. Pro activates after the server confirms your payment.", color = C.Text2, fontSize = 12.sp)
        }
        Spacer(Modifier.height(32.dp))
    }
    // A dialog, so the reason is visible wherever the page is scrolled.
    if (checkoutError.isNotBlank()) androidx.compose.material3.AlertDialog(
        onDismissRequest = { checkoutError = "" },
        confirmButton = { TextButton(onClick = { checkoutError = "" }) { Text("OK", color = C.Accent) } },
        title = { Text("Couldn't open payment") },
        text = { Text(checkoutError) },
    )
    val activeCheckout = checkout
    val activePlan = checkoutPlan
    if (activeCheckout != null && activePlan != null) {
        val amount = if (currency == "USD") "$" + "%.2f".format(activePlan.usd)
            else "₦" + String.format("%,.0f", activePlan.usd * ui.usdNgnRate)
        NativePaymentSheet(
            checkout = activeCheckout,
            planName = activePlan.name,
            amountLabel = amount,
            onDismiss = { checkout = null; checkoutPlan = null },
            onCharge = { payload -> vm.chargeNativePayment(activeCheckout.ticket, payload) },
            onPending = { vm.nativePaymentPending(activeCheckout.reference) },
        )
    }
}

@Composable
fun SettingsScreen(vm: OnionViewModel, onBack: () -> Unit, onPro: () -> Unit, onHelp: () -> Unit, onLegal: () -> Unit) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    var info by remember { mutableStateOf<Pair<String, String>?>(null) }
    var calibInfo by remember { mutableStateOf(false) }
    var sonicPicker by remember { mutableStateOf(false) }
    var deleteAsk by remember { mutableStateOf(false) }
    val ctx = LocalContext.current
    val micPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) vm.calibrateMic() else vm.notify("Microphone permission is needed to calibrate")
    }
    Column(Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState())) {
        OnionTopBar("Settings", onBack = onBack)
        Text("Version ${com.dfox.onion.BuildConfig.VERSION_NAME} (${com.dfox.onion.BuildConfig.VERSION_CODE})", Modifier.fillMaxWidth().padding(8.dp), color = C.Text3, fontSize = 12.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        ListRow(Icons.Default.Headphones, "Audio & latency", { info = "Audio & latency" to "Use wired or USB headphones for live monitoring; Bluetooth adds 150–300 ms, so Onion keeps monitoring off over Bluetooth and shifts takes by an estimate of the delay. Android devices differ in latency. Pick a supported input and close other apps that use the microphone." })
        ListRow(Icons.Default.VolumeUp, "Adaptive Sonic output · ${listOf("Auto", "Phone speaker", "Earpiece", "Headphones", "External speaker").getOrElse(vm.sonicOutputMode) { "Auto" }}", { sonicPicker = true })
        ListRow(Icons.Default.Vibration, "Haptic feedback: ${if (ui.hapticsOn) "On" else "Off"}", vm::toggleHaptics)
        ListRow(Icons.Default.Timer, when { ui.calibrating -> "Calibrating… keep quiet"; ui.latencyMs != null -> "Calibrate mic timing (${(ui.latencyMs ?: 0f).toInt()} ms)"; else -> "Calibrate mic timing" }, { if (!ui.calibrating) calibInfo = true })
        ListRow(Icons.Default.WorkspacePremium, "Onion Pro", onPro)
        ListRow(Icons.Default.Folder, "Storage & backups", { info = "Storage & backups" to "Projects and recordings are stored locally. Keep free space for recording and exports, and export editable archives for manual backup." })
        ListRow(Icons.AutoMirrored.Filled.HelpOutline, "Tutorials & help", onHelp)
        ListRow(Icons.Default.Shield, "Legal & privacy", onLegal)
        if (ui.userEmail != null) {
            ListRow(Icons.Default.Logout, "Sign out (${ui.userEmail})", { vm.signOut(ctx as? android.app.Activity) })
            ListRow(Icons.Default.DeleteForever, "Delete account", { deleteAsk = true })
        }
    }
    if (sonicPicker) AlertDialog(
        onDismissRequest = { sonicPicker = false }, containerColor = C.Surface2,
        title = { Text("Adaptive Sonic output", color = C.Text) },
        text = { Column {
            Text("Choose how Onion adapts playback. Auto follows the connected output; choose a profile to override detection.", color = C.Text2)
            listOf("Auto detect", "Phone speaker", "Earpiece", "Headphones", "External speaker").forEachIndexed { index, label ->
                Row(Modifier.fillMaxWidth().clickable { vm.setSonicOutputMode(index); sonicPicker = false }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = vm.sonicOutputMode == index, onClick = { vm.setSonicOutputMode(index); sonicPicker = false })
                    Text(label, color = C.Text)
                }
            }
        } },
        confirmButton = { TextButton({ sonicPicker = false }) { Text("Close", color = C.Accent) } }
    )
    if (deleteAsk) AlertDialog(
        onDismissRequest = { deleteAsk = false }, containerColor = C.Surface2,
        title = { Text("Delete your account?", color = C.Text) },
        text = { Text("This erases your sign-in and Pro record on our servers. Your projects stay on this device. This can't be undone.", color = C.Text2) },
        confirmButton = { TextButton({ deleteAsk = false; vm.deleteAccount(ctx as? android.app.Activity) }) { Text("Delete", color = C.Accent) } },
        dismissButton = { TextButton({ deleteAsk = false }) { Text("Cancel", color = C.Text2) } },
    )
    if (calibInfo) AlertDialog(
        onDismissRequest = { calibInfo = false },
        containerColor = C.Surface2,
        title = { Text("Calibrate mic timing", color = C.Text) },
        text = { Text("Disconnect headphones (wired or Bluetooth), raise the volume and hold the phone still in a quiet room. Onion plays six short clicks through the speaker and times how long they take to come back through the mic (about 3 seconds). Recorded takes are then shifted by that amount so they line up with the beat. The result is for the phone's own speaker and mic; Onion adds an estimate on top when Bluetooth headphones are used.", color = C.Text2) },
        confirmButton = { TextButton({
            calibInfo = false
            if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) vm.calibrateMic()
            else micPerm.launch(Manifest.permission.RECORD_AUDIO)
        }) { Text("Start", color = C.Accent) } },
        dismissButton = { Row { if (ui.latencyMs != null) TextButton({ calibInfo = false; vm.resetCalibration() }) { Text("Reset", color = C.Text2) }; TextButton({ calibInfo = false }) { Text("Cancel", color = C.Text2) } } },
    )
    info?.let { (t, b) -> AlertDialog({ info = null }, confirmButton = { TextButton({ info = null }) { Text("OK", color = C.Accent) } }, containerColor = C.Surface2, title = { Text(t, color = C.Text) }, text = { Text(b, color = C.Text2) }) }
}

@Composable
fun HelpScreen(onBack: () -> Unit) {
    var open by remember { mutableStateOf<Pair<String, String>?>(null) }
    Column(Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState())) {
        OnionTopBar("Help & tutorials", onBack = onBack)
        HELP_TOPICS.forEach { t -> ListRow(Icons.AutoMirrored.Filled.HelpOutline, t.first, { open = t }) }
    }
    open?.let { (t, b) -> AlertDialog({ open = null }, confirmButton = { TextButton({ open = null }) { Text("Got it", color = C.Accent) } }, containerColor = C.Surface2, title = { Text(t, color = C.Text) }, text = { Text(b, color = C.Text2) }) }
}

@Composable
fun BeatsScreen(vm: OnionViewModel, onBack: () -> Unit) {
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        OnionTopBar("Beat library", onBack = onBack)
        EmptyState(Icons.Default.MusicNote, "Bring your own beat", "Import a licensed instrumental from inside any project. Built-in beat packs can be added later with the right distribution rights.")
    }
}

@Composable
fun LegalScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    Column(Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState())) {
        OnionTopBar("Legal & privacy", onBack = onBack)
        LEGAL_DOCS.forEach { (title, file) ->
            ListRow(Icons.Default.Description, title, {
                runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(BuildConfig.LEGAL_BASE_URL + file))) }
            })
        }
        ListRow(Icons.Default.Mail, "Contact support (wytetechcompany@gmail.com)", {
            runCatching { ctx.startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:wytetechcompany@gmail.com?subject=" + Uri.encode("Onion support")))) }
        })
    }
}
