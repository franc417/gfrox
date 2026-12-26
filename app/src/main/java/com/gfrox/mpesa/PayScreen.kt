package com.gfrox.mpesa

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ReceiptLong
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.LocalAtm
import androidx.compose.material.icons.rounded.SimCard
import androidx.compose.material.icons.rounded.Storefront
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private fun iconOf(kind: PayKind) = when (kind) {
    PayKind.SEND -> Icons.AutoMirrored.Rounded.Send
    PayKind.TILL -> Icons.Rounded.Storefront
    PayKind.PAYBILL -> Icons.AutoMirrored.Rounded.ReceiptLong
    PayKind.AIRTIME -> Icons.Rounded.SimCard
    PayKind.WITHDRAW -> Icons.Rounded.LocalAtm
}

@Composable
fun PayScreen(snap: Snapshot) {
    val ctx = LocalContext.current
    val colors = MaterialTheme.colorScheme
    var kind by rememberSaveable { mutableStateOf(PayKind.SEND) }
    var number by rememberSaveable { mutableStateOf("") }
    var account by rememberSaveable { mutableStateOf("") }
    var amount by rememberSaveable { mutableStateOf("") }
    val resumes = rememberResumes()
    val suggestions = remember(kind, snap, resumes) { Payees.suggestions(ctx, kind, snap.txs) }

    var askService by remember { mutableStateOf(false) }
    var waiting by remember { mutableStateOf<(() -> Unit)?>(null) }
    val callPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) waiting?.invoke()
        waiting = null
    }

    fun run(code: String, goal: Goal, title: String) {
        val go = { if (Ussd.isOn(ctx)) Ussd.start(ctx, code, goal, title) else askService = true }
        if (ctx.checkSelfPermission(Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED) go()
        else {
            waiting = go
            callPermission.launch(Manifest.permission.CALL_PHONE)
        }
    }

    val target: String? = when (kind) {
        PayKind.SEND -> Dial.phone(number)
        PayKind.AIRTIME -> if (number.isBlank()) "" else Dial.phone(number)
        else -> Dial.shortcode(number)
    }
    val value = amount.toIntOrNull()?.takeIf { it > 0 }
    val ready = target != null && value != null && (kind != PayKind.PAYBILL || account.isNotBlank())
    val numberLabel = when (kind) {
        PayKind.SEND -> "Phone number"
        PayKind.TILL -> "Till number"
        PayKind.PAYBILL -> "Paybill number"
        PayKind.AIRTIME -> "Phone number (leave empty for yours)"
        PayKind.WITHDRAW -> "Agent number"
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).imePadding().padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
            PayKind.values().forEach { k ->
                val selected = k == kind
                Column(
                    Modifier.weight(1f).clickable { if (!selected) { kind = k; number = ""; account = "" } },
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(
                        Modifier.size(54.dp).clip(CircleShape).background(if (selected) colors.primary else colors.surfaceVariant),
                        contentAlignment = Alignment.Center
                    ) { Icon(iconOf(k), contentDescription = null, tint = if (selected) colors.onPrimary else colors.onSurface) }
                    Text(k.label, fontSize = 12.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal, modifier = Modifier.padding(top = 6.dp))
                }
            }
        }
        if (suggestions.isNotEmpty()) Row(
            Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            suggestions.forEach { p ->
                SuggestionChip(onClick = { number = p.number; account = p.account }, label = { Text(p.name.ifBlank { p.number }, maxLines = 1) })
            }
        }
        OutlinedTextField(
            number, { number = it }, label = { Text(numberLabel) }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone), modifier = Modifier.fillMaxWidth()
        )
        if (kind == PayKind.PAYBILL) OutlinedTextField(
            account, { account = it }, label = { Text("Account number") }, singleLine = true, modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            amount, { amount = it.filter(Char::isDigit).take(7) }, label = { Text("Amount (KSh)") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(14.dp))
        Button(
            onClick = {
                val n = target.orEmpty()
                val a = value ?: return@Button
                Payees.expect(ctx, kind, n, account.trim(), a)
                val title = when (kind) {
                    PayKind.SEND -> "Sending KSh $a to $n"
                    PayKind.TILL -> "Paying KSh $a to till $n"
                    PayKind.PAYBILL -> "Paying KSh $a to $n, account ${account.trim()}"
                    PayKind.AIRTIME -> "Buying KSh $a airtime"
                    PayKind.WITHDRAW -> "Withdrawing KSh $a at agent $n"
                }
                run(Dial.MENU, Goal(kind, n, account.trim(), a.toString()), title)
            },
            enabled = ready, modifier = Modifier.fillMaxWidth().height(52.dp)
        ) { Text("Pay", fontWeight = FontWeight.Bold, fontSize = 16.sp) }
        if (kind == PayKind.AIRTIME) {
            OutlinedButton(
                onClick = { run("*544#", Goal(null), "Safaricom offers") },
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp).height(52.dp)
            ) { Text("See all offers") }
            if (!target.isNullOrEmpty() && value != null) TextButton(
                onClick = { run(Dial.sambaza(value, target), Goal(null), "Sharing KSh $value airtime") },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Send from my airtime balance") }
        }
        Spacer(Modifier.height(16.dp))
        Text(
            "Safaricom asks for your PIN on its own screen. This app never sees or types it.",
            color = colors.onSurfaceVariant, fontSize = 13.sp
        )
        Spacer(Modifier.height(24.dp))
    }

    if (askService) AlertDialog(
        onDismissRequest = { askService = false },
        title = { Text("Turn on payments") },
        text = {
            Text(
                "To fill in M-PESA for you, switch on \"M-PESA Report payments\" under Accessibility, in Downloaded apps.\n\n" +
                    "If the switch is greyed out, tap it once, then go to Settings, Apps, M-PESA Report, the ⋮ menu, Allow restricted settings."
            )
        },
        confirmButton = {
            TextButton(onClick = { askService = false; ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }) {
                Text("Open settings")
            }
        },
        dismissButton = {
            TextButton(onClick = { askService = false; openMpesa(ctx, Dial.MENU, target.orEmpty()) }) { Text("Dial it myself") }
        }
    )
}
