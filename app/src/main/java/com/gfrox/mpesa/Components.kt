package com.gfrox.mpesa

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.GppBad
import androidx.compose.material.icons.rounded.NorthEast
import androidx.compose.material.icons.rounded.SouthWest
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Date
import java.util.Locale

/** Digits that line up in columns. */
val Tabular = TextStyle(fontFeatureSettings = "tnum")

private val clockFormat = SimpleDateFormat("h:mm a", Locale.ENGLISH)
private val dayFormat = SimpleDateFormat("EEE d MMM", Locale.ENGLISH)

fun clockOf(ms: Long): String = clockFormat.format(Date(ms))

fun dayOf(ms: Long): String {
    val day = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate()
    val today = LocalDate.now()
    return when (day) {
        today -> "Today"
        today.minusDays(1) -> "Yesterday"
        else -> dayFormat.format(Date(ms))
    }
}

fun signed(t: Tx) = (if (t.kind == Kind.RECEIVED) "+" else "−") + fmtMoney(t.amount)

@Composable
fun TxRow(t: Tx, showDay: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(42.dp).clip(CircleShape).background(colors.surfaceVariant), contentAlignment = Alignment.Center) {
            val received = t.kind == Kind.RECEIVED
            Icon(
                if (received) Icons.Rounded.SouthWest else Icons.Rounded.NorthEast,
                contentDescription = if (received) "Money in" else "Money out", modifier = Modifier.size(19.dp)
            )
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(t.name.ifBlank { t.type.label }, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            val time = if (showDay) "${dayOf(t.txTime)}, ${clockOf(t.txTime)}" else clockOf(t.txTime)
            Text("${t.type.label}, $time", color = colors.onSurfaceVariant, fontSize = 13.sp, maxLines = 1)
        }
        Spacer(Modifier.width(8.dp))
        Column(horizontalAlignment = Alignment.End) {
            Text(
                signed(t), style = Tabular, fontWeight = FontWeight.SemiBold, fontSize = 15.sp,
                color = when {
                    !t.counts -> colors.onSurfaceVariant
                    t.kind == Kind.RECEIVED -> LocalSignals.current.good
                    else -> colors.onSurface
                },
                textDecoration = if (t.reversed || t.trust == Trust.FLAGGED) TextDecoration.LineThrough else null
            )
            TrustTag(t)
        }
    }
}

@Composable
private fun TrustTag(t: Tx) {
    val signals = LocalSignals.current
    val (label, color, icon) = when {
        t.reversed -> Triple("Reversed", MaterialTheme.colorScheme.onSurfaceVariant, Icons.AutoMirrored.Rounded.Undo)
        t.trust == Trust.FLAGGED -> Triple("Suspicious", signals.bad, Icons.Rounded.GppBad)
        t.trust == Trust.CHECK -> Triple("Check", signals.warn, Icons.Rounded.WarningAmber)
        t.witnessed -> Triple("Live", signals.good, Icons.Rounded.Verified)
        else -> return
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(13.dp), tint = color)
        Spacer(Modifier.width(3.dp))
        Text(label, color = color, fontSize = 12.sp)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TxSheet(t: Tx, onDismiss: () -> Unit) {
    val signals = LocalSignals.current
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val stamp = remember { SimpleDateFormat("d MMM yyyy, HH:mm:ss", Locale.ENGLISH) }
    fun ts(ms: Long) = if (ms <= 0) "None" else stamp.format(Date(ms))
    val (verdict, color, icon) = when {
        t.trust == Trust.FLAGGED -> Triple("Suspicious", signals.bad, Icons.Rounded.GppBad)
        t.trust == Trust.CHECK -> Triple("Check this one", signals.warn, Icons.Rounded.WarningAmber)
        t.witnessed -> Triple("Received live", signals.good, Icons.Rounded.Verified)
        else -> Triple("Looks genuine", signals.good, Icons.Rounded.Verified)
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).navigationBarsPadding().padding(bottom = 24.dp)) {
            Text("KSh ${signed(t)}", style = Tabular, fontSize = 32.sp, fontWeight = FontWeight.Bold)
            Text(t.name.ifBlank { t.type.label }, fontSize = 17.sp)
            val number = if (t.account.isNotEmpty()) "account ${t.account}" else t.number
            Text(listOf(t.type.label, number).filter { it.isNotBlank() }.joinToString(", "), color = muted, fontSize = 14.sp)
            Spacer(Modifier.height(18.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, contentDescription = null, tint = color)
                Spacer(Modifier.width(8.dp))
                Text(verdict, color = color, fontWeight = FontWeight.Bold, fontSize = 16.sp)
            }
            t.reasons.forEach { Text(it.drop(2), fontSize = 14.sp, color = muted, modifier = Modifier.padding(top = 6.dp)) }
            HorizontalDivider(Modifier.padding(vertical = 18.dp))
            Text("Original message", fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(6.dp))
            SelectionContainer { Text(t.body, fontSize = 14.sp) }
            HorizontalDivider(Modifier.padding(vertical = 18.dp))
            Text("Details", fontWeight = FontWeight.SemiBold)
            listOf(
                "Code" to t.code,
                "Transaction cost" to fmtMoney(t.fee),
                "Balance after" to (t.balance?.let { fmtMoney(it) } ?: "Not stated"),
                "Sender" to t.sender,
                "Time in message" to ts(t.txTime),
                "Received on phone" to ts(t.receivedTime),
                "Network time" to ts(t.dateSent),
                "Written by app" to t.creator.ifBlank { "Unknown" },
                "SMS centre" to t.serviceCenter.ifBlank { "None" },
                "Inbox row" to (if (t.rowId >= 0) t.rowId.toString() else "Not in inbox"),
                "Protocol id" to (if (t.protocol >= 0) t.protocol.toString() else "None")
            ).forEach { (k, v) ->
                Row(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                    Text(k, color = muted, fontSize = 13.sp, modifier = Modifier.weight(1f))
                    Text(v, fontSize = 13.sp, style = Tabular, textAlign = TextAlign.End, modifier = Modifier.weight(1.4f))
                }
            }
        }
    }
}

/** Counts returns to the screen, to re-read settings changed outside the app. */
@Composable
fun rememberResumes(): Int {
    var count by remember { mutableStateOf(0) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) count++ }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    return count
}
