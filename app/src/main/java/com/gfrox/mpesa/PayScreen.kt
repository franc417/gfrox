package com.gfrox.mpesa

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
                Payees.expect(ctx, kind, target.orEmpty(), account.trim(), value ?: 0)
                openMpesa(ctx, Dial.MENU, target.orEmpty())
            },
            enabled = ready, modifier = Modifier.fillMaxWidth().height(52.dp)
        ) { Text("Continue in M-PESA", fontWeight = FontWeight.Bold) }
        if (kind == PayKind.AIRTIME && !target.isNullOrEmpty()) OutlinedButton(
            onClick = { openMpesa(ctx, Dial.sambaza(value ?: 0, target), "") },
            enabled = value != null, modifier = Modifier.fillMaxWidth().padding(top = 8.dp).height(52.dp)
        ) { Text("Send from my airtime balance") }
        Spacer(Modifier.height(16.dp))
        Text(
            "Your dialer opens with *334#. Press call, choose ${kind.menu}, and paste the number. " +
                "You enter your PIN only on Safaricom's screen; this app never sees it.",
            color = colors.onSurfaceVariant, fontSize = 13.sp
        )
        Spacer(Modifier.height(24.dp))
    }
}
