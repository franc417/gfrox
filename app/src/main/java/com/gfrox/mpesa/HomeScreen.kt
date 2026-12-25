package com.gfrox.mpesa

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryAlert
import androidx.compose.material.icons.rounded.GppBad
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.ZoneId

@Composable
fun HomeScreen(snap: Snapshot, onOpen: (Tx) -> Unit, onAllowSms: () -> Unit) {
    val ctx = LocalContext.current
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val signals = LocalSignals.current
    val resumes = rememberResumes()
    val awake = remember(resumes) {
        ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName)
    }

    if (!snap.permitted) {
        Column(
            Modifier.fillMaxSize().padding(32.dp),
            verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text("Allow SMS access", fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            Text("Your M-PESA messages are read on this phone and never sent anywhere.", color = muted, textAlign = TextAlign.Center)
            Spacer(Modifier.height(20.dp))
            Button(onClick = onAllowSms) { Text("Allow") }
        }
        return
    }

    val trusted = remember(snap) { snap.txs.filter { it.trust != Trust.FLAGGED } }
    val balance = trusted.firstOrNull { it.balance != null && !it.business }
    val business = trusted.firstOrNull { it.balance != null && it.business }
    val startOfDay = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
    val today = remember(snap, startOfDay) { snap.txs.filter { it.txTime >= startOfDay && it.counts } }
    val suspicious = remember(snap) {
        val since = System.currentTimeMillis() - 60L * 86_400_000L
        snap.txs.count { it.trust == Trust.FLAGGED && it.txTime >= since }
    }
    val lastSeen = remember(snap) { Store.lastWitness(ctx) }
    val liveOn = ctx.checkSelfPermission(Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
        item {
            if (snap.loading) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
            else Spacer(Modifier.height(2.dp))
        }
        item {
            BalanceCard(
                balance,
                today.filter { it.kind == Kind.RECEIVED }.sumOf { it.amount },
                today.filter { it.kind == Kind.SENT }.sumOf { it.amount }
            )
        }
        if (balance?.trust == Trust.CHECK) item {
            Notice(Icons.Rounded.WarningAmber, signals.warn, "This balance comes from a message that doesn't add up. Check it in *334# before relying on it.")
        }
        business?.balance?.let {
            item { Text("Business (Pochi) balance: KSh ${fmtMoney(it)}", fontSize = 14.sp, modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)) }
        }
        if (suspicious > 0) item {
            Notice(Icons.Rounded.GppBad, signals.bad, "$suspicious suspicious message(s) in the last 60 days, left out of your totals.")
        }
        if (!awake) item {
            Notice(Icons.Rounded.BatteryAlert, signals.warn, "Let the app stay awake so it sees every message arrive.", "Allow") {
                ctx.startActivity(
                    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }
        item {
            val status = when {
                !liveOn -> "Live monitor off. Allow SMS access to turn it on."
                lastSeen > 0 -> "Live monitor on. Last message seen ${dayOf(lastSeen)}, ${clockOf(lastSeen)}."
                else -> "Live monitor on. No message seen arriving yet."
            }
            Text(status, color = if (liveOn) muted else signals.bad, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
        }
        item { Text("Recent", fontWeight = FontWeight.Bold, fontSize = 18.sp, modifier = Modifier.padding(start = 20.dp, top = 16.dp, bottom = 4.dp)) }
        if (snap.txs.isEmpty() && !snap.loading) item {
            Text("New M-PESA messages will appear here as they arrive.", color = muted, modifier = Modifier.padding(horizontal = 20.dp))
        }
        items(snap.txs.take(25)) { t -> TxRow(t, showDay = true) { onOpen(t) } }
    }
}

@Composable
private fun BalanceCard(t: Tx?, moneyIn: Double, moneyOut: Double) {
    // The card is the inverse of the page: black on light, white on dark.
    val paper = MaterialTheme.colorScheme.onBackground
    val ink = MaterialTheme.colorScheme.background
    val signals = if (LocalSignals.current == LightSignals) DarkSignals else LightSignals
    val faded = ink.copy(alpha = 0.64f)
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).clip(ReceiptShape).background(paper)
            .padding(start = 22.dp, end = 22.dp, top = 20.dp, bottom = 26.dp)
    ) {
        Text("M-PESA balance", color = faded, fontSize = 14.sp)
        Text(t?.balance?.let { "KSh ${fmtMoney(it)}" } ?: "KSh —", color = ink, fontSize = 36.sp, fontWeight = FontWeight.Bold, style = Tabular)
        Text(t?.let { "As of ${dayOf(it.txTime)}, ${clockOf(it.txTime)}" } ?: "No balance in your messages yet", color = faded, fontSize = 13.sp)
        Canvas(Modifier.fillMaxWidth().padding(vertical = 16.dp).height(1.dp)) {
            drawLine(
                ink.copy(alpha = 0.35f), Offset.Zero, Offset(size.width, 0f), strokeWidth = size.height,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 9f))
            )
        }
        Row {
            Column(Modifier.weight(1f)) {
                Text("In today", color = faded, fontSize = 13.sp)
                Text("+${fmtMoney(moneyIn)}", color = signals.good, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, style = Tabular)
            }
            Column(Modifier.weight(1f)) {
                Text("Out today", color = faded, fontSize = 13.sp)
                Text("−${fmtMoney(moneyOut)}", color = ink, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, style = Tabular)
            }
        }
    }
}

@Composable
private fun Notice(icon: ImageVector, tint: Color, text: String, action: String? = null, onAction: () -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant).padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp), tint = tint)
        Spacer(Modifier.width(12.dp))
        Text(text, Modifier.weight(1f), fontSize = 13.sp)
        if (action != null) TextButton(onClick = onAction) { Text(action, fontWeight = FontWeight.Bold) }
        else Spacer(Modifier.width(8.dp))
    }
}
