package com.gfrox.mpesa

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GppBad
import androidx.compose.material.icons.rounded.NorthEast
import androidx.compose.material.icons.rounded.SouthWest
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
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
    // A message the app can't read has no amount to show, only the balance it states.
    val unread = t.type == TxType.UNKNOWN
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(42.dp).clip(CircleShape).background(colors.surfaceVariant), contentAlignment = Alignment.Center) {
            val received = t.kind == Kind.RECEIVED
            Icon(
                if (unread) Icons.Rounded.SwapVert else if (received) Icons.Rounded.SouthWest else Icons.Rounded.NorthEast,
                contentDescription = if (unread) "Message" else if (received) "Money in" else "Money out",
                modifier = Modifier.size(19.dp)
            )
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(t.name.ifBlank { t.type.label }, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            val time = if (showDay) "${dayOf(t.txTime)}, ${clockOf(t.txTime)}" else clockOf(t.txTime)
            Text(if (unread) time else "${t.type.label}, $time", color = colors.onSurfaceVariant, fontSize = 13.sp, maxLines = 1)
        }
        Spacer(Modifier.width(8.dp))
        Column(horizontalAlignment = Alignment.End) {
            if (unread) Text(
                "Bal. ${(t.wallet ?: t.balance)?.let { fmtMoney(it) } ?: "—"}", style = Tabular, fontSize = 13.sp, color = colors.onSurfaceVariant
            ) else Text(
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
            val headline = if (t.type == TxType.UNKNOWN) "Balance KSh ${fmtMoney(t.wallet ?: t.balance ?: 0.0)}" else "KSh ${signed(t)}"
            Text(headline, style = Tabular, fontSize = 32.sp, fontWeight = FontWeight.Bold)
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
                // With Fuliza's share taken off, which the money-in text itself doesn't do.
                "Balance after" to ((t.wallet ?: t.balance)?.let { fmtMoney(it) + if (t.fulizaTook > 0) " (after Fuliza)" else "" } ?: "Not stated"),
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

/** The tear-off line across a receipt. */
@Composable
fun Perforation(modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.outline) {
    Canvas(modifier.fillMaxWidth().height(1.dp)) {
        drawLine(
            color, Offset.Zero, Offset(size.width, 0f), strokeWidth = size.height,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 9f))
        )
    }
}

/** A few choices in one track, the chosen one filled. */
@Composable
fun <T> Segmented(
    options: List<T>, selected: T, onSelect: (T) -> Unit, label: (T) -> String,
    modifier: Modifier = Modifier, icon: ((T) -> ImageVector)? = null
) {
    val colors = MaterialTheme.colorScheme
    Row(modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(colors.surfaceVariant).padding(3.dp)) {
        options.forEach { option ->
            val on = option == selected
            val ink = if (on) colors.onPrimary else colors.onSurfaceVariant
            Column(
                Modifier.weight(1f).clip(RoundedCornerShape(11.dp)).background(if (on) colors.primary else Color.Transparent)
                    .selectable(selected = on, role = Role.Tab) { onSelect(option) }
                    .padding(vertical = if (icon == null) 9.dp else 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                if (icon != null) Icon(icon(option), contentDescription = null, tint = ink, modifier = Modifier.padding(bottom = 2.dp).size(17.dp))
                Text(label(option), color = ink, fontSize = 11.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium, maxLines = 1)
            }
        }
    }
}

/** A line to fill in on a slip: a small label over large writing, with no box around it. */
@Composable
fun SlipField(
    label: String, value: String, onChange: (String) -> Unit, placeholder: String,
    modifier: Modifier = Modifier, keyboard: KeyboardType = KeyboardType.Text, error: String? = null
) {
    val colors = MaterialTheme.colorScheme
    val style = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Medium, color = colors.onSurface, fontFeatureSettings = "tnum")
    Column(modifier.fillMaxWidth()) {
        Text(label, fontSize = 11.sp, color = colors.onSurfaceVariant)
        Row(verticalAlignment = Alignment.CenterVertically) {
            BasicTextField(
                value = value, onValueChange = onChange, singleLine = true, textStyle = style,
                cursorBrush = SolidColor(colors.onSurface),
                keyboardOptions = KeyboardOptions(keyboardType = keyboard, imeAction = ImeAction.Next),
                modifier = Modifier.weight(1f).padding(vertical = 6.dp),
                decorationBox = { inner ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (value.isEmpty()) Text(placeholder, style = style.copy(color = colors.outline, fontWeight = FontWeight.Normal))
                        inner()
                    }
                }
            )
            if (value.isNotEmpty()) Icon(
                Icons.Rounded.Close, contentDescription = "Clear $label", tint = colors.onSurfaceVariant,
                modifier = Modifier.size(32.dp).clip(CircleShape).clickable { onChange("") }.padding(8.dp)
            )
        }
        if (error != null) Text(error, color = colors.error, fontSize = 11.sp)
    }
}
