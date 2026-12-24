package com.dfox.onion.ui.screens

import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.dfox.onion.account.BillingApi
import com.dfox.onion.account.CardCrypto
import com.dfox.onion.ui.theme.OnionColors as C
import kotlinx.coroutines.launch
import org.json.JSONObject

/** Onion-styled native checkout. Card and bank authorization values are encrypted before leaving the device. */
@Composable
fun NativePaymentSheet(
    checkout: BillingApi.Checkout,
    planName: String,
    amountLabel: String,
    onDismiss: () -> Unit,
    onCharge: suspend (JSONObject) -> Result<JSONObject>,
    onPending: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val uriHandler = LocalUriHandler.current
    var step by remember { mutableStateOf("card") }
    var first by remember { mutableStateOf("") }
    var last by remember { mutableStateOf("") }
    var number by remember { mutableStateOf("") }
    var month by remember { mutableStateOf("") }
    var year by remember { mutableStateOf("") }
    var cvv by remember { mutableStateOf("") }
    var pin by remember { mutableStateOf("") }
    var otp by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var complete by remember { mutableStateOf(false) }

    fun submit(payload: JSONObject) {
        if (busy) return
        busy = true; message = ""
        scope.launch {
            onCharge(payload).onSuccess { result ->
                when (result.optString("step")) {
                    "pin" -> { step = "pin"; pin = "" }
                    "otp" -> { step = "otp"; otp = "" }
                    "wait", "resume" -> { step = "wait"; message = result.optString("message", "Waiting for your bank to confirm."); onPending() }
                    "done" -> { complete = true; step = "done"; onPending() }
                    "redirect" -> {
                        val url = result.optString("url")
                        if (url.startsWith("https://")) runCatching { uriHandler.openUri(url) }
                            .onFailure { message = "Your bank requires an additional secure verification. Open the bank verification link from your payment status." }
                        else message = "The bank returned an invalid verification link."
                        onPending()
                    }
                    "failed" -> message = result.optString("message", "Your bank declined this payment.")
                    else -> { step = "wait"; message = result.optString("message", "Payment submitted. Checking with your bank…"); onPending() }
                }
            }.onFailure { message = it.message ?: "Payment failed. Please try again." }
            busy = false
        }
    }

    Dialog(onDismissRequest = { if (!busy) onDismiss() }) {
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(C.Surface2).verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Secure checkout", color = C.Text, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    Text("$planName · one-time payment", color = C.Text2, fontSize = 12.sp)
                }
                Icon(Icons.Default.Lock, null, tint = C.Accent)
            }
            Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(C.Surface).padding(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("TOTAL", color = C.Text3, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        Text(amountLabel, color = C.Text, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                    }
                    Text("ONION PRO", color = C.Accent, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                }
            }
            when (step) {
                "card" -> {
                    Text("Card details", color = C.Text, fontWeight = FontWeight.SemiBold)
                    Field(first, { first = it }, "First name on card")
                    Field(last, { last = it }, "Last name on card")
                    Field(number, { number = it.filter(Char::isDigit).take(19) }, "Card number", KeyboardType.Number)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(Modifier.weight(1f)) { Field(month, { month = it.filter(Char::isDigit).take(2) }, "MM", KeyboardType.Number) }
                        Box(Modifier.weight(1f)) { Field(year, { year = it.filter(Char::isDigit).take(4) }, "YYYY", KeyboardType.Number) }
                        Box(Modifier.weight(1f)) { Field(cvv, { cvv = it.filter(Char::isDigit).take(4) }, "CVV", KeyboardType.Number, secret = true) }
                    }
                    Text("Your card details are encrypted on this device and sent securely to Flutterwave. Onion does not save your card.", color = C.Text3, fontSize = 10.sp)
                }
                "pin" -> {
                    Text("Card PIN", color = C.Text, fontWeight = FontWeight.SemiBold)
                    Text("Enter your card PIN to authorize this payment.", color = C.Text2, fontSize = 12.sp)
                    Field(pin, { pin = it.filter(Char::isDigit).take(6) }, "Card PIN", KeyboardType.Number, secret = true)
                }
                "otp" -> {
                    Text("Bank verification", color = C.Text, fontWeight = FontWeight.SemiBold)
                    Text("Enter the one-time code sent by your bank.", color = C.Text2, fontSize = 12.sp)
                    Field(otp, { otp = it.filter(Char::isDigit).take(10) }, "One-time password", KeyboardType.Number)
                }
                "wait" -> {
                    Text("Confirming payment", color = C.Text, fontWeight = FontWeight.SemiBold)
                    Text("Your payment is being checked with Flutterwave. Onion Pro unlocks only after the server verifies the payment.", color = C.Text2, fontSize = 13.sp)
                }
                "done" -> {
                    Text("Payment submitted", color = C.Text, fontWeight = FontWeight.SemiBold)
                    Text("We're verifying the transaction. Your Pro access will activate as soon as the server confirms it.", color = C.Text2, fontSize = 13.sp)
                }
            }
            if (message.isNotBlank()) Text(message, color = C.Danger, fontSize = 12.sp)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TextButton(onClick = onDismiss, enabled = !busy, modifier = Modifier.weight(1f)) { Text(if (step == "done") "Close" else "Cancel", color = C.Text2) }
                if (step != "done") Button(
                    onClick = {
                        when (step) {
                            "card" -> {
                                if (first.isBlank() || last.isBlank() || number.length !in 12..19 || (month.toIntOrNull() ?: 0) !in 1..12 || year.length !in 2..4 || cvv.length !in 3..4) { message = "Check the cardholder name and card details."; return@Button }
                                runCatching {
                                    val nonce = CardCrypto.nonce()
                                    val digits = number.filter(Char::isDigit)
                                    val card = JSONObject().put("nonce", nonce)
                                        .put("encrypted_card_number", CardCrypto.encrypt(digits, nonce, checkout.encryptionKey))
                                        .put("encrypted_expiry_month", CardCrypto.encrypt(month.padStart(2, '0'), nonce, checkout.encryptionKey))
                                        .put("encrypted_expiry_year", CardCrypto.encrypt(year.takeLast(2), nonce, checkout.encryptionKey))
                                        .put("encrypted_cvv", CardCrypto.encrypt(cvv, nonce, checkout.encryptionKey))
                                    JSONObject().put("step", "card").put("first", first.trim()).put("last", last.trim()).put("card", card)
                                }.onSuccess { number = ""; cvv = ""; submit(it) }.onFailure { message = it.message ?: "Couldn't encrypt card details." }
                            }
                            "pin" -> {
                                if (pin.length !in 4..6) { message = "Enter your card PIN."; return@Button }
                                runCatching { val nonce = CardCrypto.nonce(); JSONObject().put("step", "pin").put("nonce", nonce).put("encrypted_pin", CardCrypto.encrypt(pin, nonce, checkout.encryptionKey)) }
                                    .onSuccess { pin = ""; submit(it) }.onFailure { message = it.message ?: "Couldn't encrypt PIN." }
                            }
                            "otp" -> { if (otp.length !in 4..10) { message = "Enter the code from your bank."; return@Button }; submit(JSONObject().put("step", "otp").put("code", otp)) }
                            "wait" -> submit(JSONObject().put("step", "check"))
                        }
                    }, enabled = !busy && step != "done", modifier = Modifier.weight(1f), colors = ButtonDefaults.buttonColors(containerColor = C.Accent, contentColor = Color.White), shape = RoundedCornerShape(14.dp)
                ) { Text(if (busy) "Please wait…" else when (step) { "card" -> "Pay $amountLabel"; "pin", "otp" -> "Confirm"; "wait" -> "Check payment"; else -> "Done" }, fontWeight = FontWeight.Bold) }
            }
        }
    }
}

@Composable
private fun Field(value: String, onValue: (String) -> Unit, label: String, keyboard: KeyboardType = KeyboardType.Text, secret: Boolean = false) {
    OutlinedTextField(
        value = value, onValueChange = onValue, label = { Text(label) }, singleLine = true,
        modifier = Modifier.fillMaxWidth(), keyboardOptions = KeyboardOptions(keyboardType = keyboard),
        visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
        colors = OutlinedTextFieldDefaults.colors(focusedTextColor = C.Text, unfocusedTextColor = C.Text, focusedBorderColor = C.Accent, unfocusedBorderColor = C.Border, focusedLabelColor = C.Accent, unfocusedLabelColor = C.Text3, cursorColor = C.Accent)
    )
}
