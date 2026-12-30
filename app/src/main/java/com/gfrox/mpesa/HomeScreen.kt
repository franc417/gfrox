package com.gfrox.mpesa

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryAlert
import androidx.compose.material.icons.rounded.GppBad
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.ZoneId

@OptIn(ExperimentalMaterial3Api::class)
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

    val now = remember(snap) { wallet(snap.txs, snap.fuliza) }
    val business = remember(snap) { snap.txs.firstOrNull { it.trust != Trust.FLAGGED && it.balance != null && it.business } }
    val startOfDay = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
    val today = remember(snap, startOfDay) { totals(snap.txs, snap.fuliza, startOfDay) }
    val prefs = remember { ctx.getSharedPreferences("ui", android.content.Context.MODE_PRIVATE) }
    var hidden by remember { mutableStateOf(prefs.getBoolean("hideBalance", false)) }
    var showSuspicious by remember { mutableStateOf(false) }
    val suspicious = remember(snap) {
        val since = System.currentTimeMillis() - 60L * 86_400_000L
        snap.txs.filter { it.trust == Trust.FLAGGED && it.txTime >= since }
    }
    val lastSeen = remember(snap) { Store.lastWitness(ctx) }
    val blocked = remember(resumes) { Updater.isAuto(ctx) && !ctx.packageManager.canRequestPackageInstalls() }
    val liveOn = ctx.checkSelfPermission(Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
        item {
            if (snap.loading) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
            else Spacer(Modifier.height(2.dp))
        }
        item {
            BalanceCard(now, today.first, today.second, hidden) {
                hidden = !hidden
                prefs.edit().putBoolean("hideBalance", hidden).apply()
            }
        }
        if (now.from?.trust == Trust.CHECK) item {
            Notice(Icons.Rounded.WarningAmber, signals.warn, "This balance comes from a message that doesn't add up. Check it in *334# before relying on it.")
        }
        business?.balance?.let {
            item {
                val figure = if (hidden) "••••" else fmtMoney(it)
                Text("Business (Pochi) balance: KSh $figure", fontSize = 14.sp, modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
            }
        }
        if (suspicious.isNotEmpty()) item {
            val n = suspicious.size
            val words = "$n suspicious message${if (n == 1) "" else "s"} in the last 60 days, left out of your totals."
            Notice(Icons.Rounded.GppBad, signals.bad, words, "View") { showSuspicious = true }
        }
        if (!awake) item {
            Notice(Icons.Rounded.BatteryAlert, signals.warn, "Let the app stay awake so it sees every message arrive.", "Allow") {
                ctx.startActivity(
                    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }
        if (blocked) item {
            Notice(Icons.Rounded.SystemUpdate, signals.warn, "Allow installs so new versions arrive on their own.", "Allow") {
                ctx.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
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

    if (showSuspicious) ModalBottomSheet(
        onDismissRequest = { showSuspicious = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Text("Suspicious messages", fontWeight = FontWeight.Bold, fontSize = 20.sp, modifier = Modifier.padding(horizontal = 20.dp))
        Text("Not counted in your totals. Tap one to see why.", color = muted, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
        LazyColumn(Modifier.navigationBarsPadding()) {
            items(suspicious) { t -> TxRow(t, showDay = true) { showSuspicious = false; onOpen(t) } }
        }
    }
}

@Composable
private fun BalanceCard(w: Wallet, moneyIn: Double, moneyOut: Double, hidden: Boolean, onHide: () -> Unit) {
    // The card is the inverse of the page: black on light, white on dark.
    val paper = MaterialTheme.colorScheme.onBackground
    val ink = MaterialTheme.colorScheme.background
    val signals = if (LocalSignals.current == LightSignals) DarkSignals else LightSignals
    val faded = ink.copy(alpha = 0.64f)
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).clip(ReceiptShape).background(paper)
            .padding(start = 22.dp, end = 22.dp, top = 14.dp, bottom = 26.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("M-PESA balance", color = faded, fontSize = 14.sp, modifier = Modifier.weight(1f))
            Icon(
                if (hidden) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                contentDescription = if (hidden) "Show balance" else "Hide balance", tint = faded,
                modifier = Modifier.size(36.dp).clip(CircleShape).clickable(onClick = onHide).padding(8.dp)
            )
        }
        Figure(w.balance?.let { "KSh ${fmtMoney(it)}" } ?: "KSh —", hidden, ink, 36.sp, FontWeight.Bold)
        Text(w.from?.let { "As of ${dayOf(it.txTime)}, ${clockOf(it.txTime)}" } ?: "No balance in your messages yet", color = faded, fontSize = 13.sp)
        if (w.took > 0) Figure("After Fuliza took KSh ${fmtMoney(w.took)}", hidden, faded, 13.sp)
        val left = w.balance
        if (left != null && left < 0.005) {   // at zero, what you can still spend is Fuliza
            w.available?.let {
                Figure("Fuliza available: KSh ${fmtMoney(it)}", hidden, ink, 18.sp, FontWeight.SemiBold, Modifier.padding(top = 10.dp))
            }
            w.owed?.takeIf { it > 0 }?.let { Figure("You owe Fuliza KSh ${fmtMoney(it)}", hidden, faded, 13.sp) }
        }
        Perforation(Modifier.padding(vertical = 16.dp), ink.copy(alpha = 0.35f))
        Row {
            Column(Modifier.weight(1f)) {
                Text("In today", color = faded, fontSize = 13.sp)
                Figure("+${fmtMoney(moneyIn)}", hidden, signals.good, 18.sp, FontWeight.SemiBold)
            }
            Column(Modifier.weight(1f)) {
                Text("Out today", color = faded, fontSize = 13.sp)
                Figure("−${fmtMoney(moneyOut)}", hidden, ink, 18.sp, FontWeight.SemiBold)
            }
        }
    }
}

/** A figure on the card, blurred when hidden; before Android 12, which can't blur, dots instead. */
@Composable
private fun Figure(
    text: String, hidden: Boolean, color: Color, size: TextUnit, weight: FontWeight = FontWeight.Normal, modifier: Modifier = Modifier
) {
    val canBlur = Build.VERSION.SDK_INT >= 31
    val veil = if (!hidden) Modifier else Modifier.clearAndSetSemantics { contentDescription = "Hidden" }
        .then(if (canBlur) Modifier.blur(maxOf(size.value / 2, 8f).dp, BlurredEdgeTreatment.Unbounded) else Modifier)
    Text(
        if (hidden && !canBlur) "KSh ••••" else text, modifier = modifier.then(veil),
        color = color, fontSize = size, fontWeight = weight, style = Tabular
    )
}

@Composable
private fun Notice(icon: ImageVector, tint: Color, text: String, action: String? = null, onAction: () -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).clip(RoundedCornerShape(14.dp))
            .clickable(enabled = action != null, onClick = onAction)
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
