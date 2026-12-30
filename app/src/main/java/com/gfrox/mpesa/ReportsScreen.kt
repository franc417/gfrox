package com.gfrox.mpesa

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

private enum class Range(val label: String) { TODAY("Today"), WEEK("7 days"), MONTH("Month"), CUSTOM("Custom") }

private val DATE = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)

private fun utcMillis(d: LocalDate) = d.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
private fun toast(ctx: Context, msg: String) = Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()

private fun share(ctx: Context, file: File) {
    val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
    val send = Intent(Intent.ACTION_SEND).setType("application/pdf").putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    ctx.startActivity(Intent.createChooser(send, "Share report"))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReportsScreen(snap: Snapshot, onOpen: (Tx) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    var range by rememberSaveable { mutableStateOf(Range.TODAY) }
    var fromDay by rememberSaveable { mutableStateOf(LocalDate.now().toEpochDay()) }
    var toDay by rememberSaveable { mutableStateOf(LocalDate.now().toEpochDay()) }
    var side by rememberSaveable { mutableStateOf(0) }   // 0 all, 1 money in, 2 money out
    var picking by remember { mutableStateOf(0) }        // 0 none, 1 from, 2 to
    var busy by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<File?>(null) }

    val today = LocalDate.now()
    val from = when (range) {
        Range.TODAY -> today
        Range.WEEK -> today.minusDays(6)
        Range.MONTH -> today.withDayOfMonth(1)
        Range.CUSTOM -> LocalDate.ofEpochDay(fromDay)
    }
    val to = if (range == Range.CUSTOM) LocalDate.ofEpochDay(toDay) else today
    val list = remember(snap, from, to) {
        val zone = ZoneId.systemDefault()
        val start = from.atStartOfDay(zone).toInstant().toEpochMilli()
        val end = to.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        snap.txs.filter { it.txTime >= start && it.txTime < end }
    }
    val zone = ZoneId.systemDefault()
    val (moneyIn, moneyOut) = totals(
        list, snap.fuliza, from.atStartOfDay(zone).toInstant().toEpochMilli(), to.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    )
    val flagged = if (side == 0) list.filter { it.trust == Trust.FLAGGED } else emptyList()
    val days = remember(list, side) {
        val wanted = if (side == 1) Kind.RECEIVED else Kind.SENT
        list.filter { it.trust != Trust.FLAGGED && (side == 0 || (it.kind == wanted && it.type != TxType.UNKNOWN)) }
            .groupBy { dayOf(it.txTime) }.entries.toList()
    }

    val saveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        val file = pending
        if (uri != null && file != null) {
            runCatching { ctx.contentResolver.openOutputStream(uri)?.use { o -> file.inputStream().use { it.copyTo(o) } } }
                .onSuccess { toast(ctx, "Saved") }.onFailure { toast(ctx, "Could not save the file") }
        }
    }

    fun makePdf(then: (File) -> Unit) {
        busy = true
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { PdfExporter.export(ctx, list.sortedWith(Verifier.NEWEST_FIRST).reversed(), from, to, snap.fuliza) } }
            busy = false
            result.onSuccess(then).onFailure { toast(ctx, "Could not create the PDF") }
        }
    }

    Column(Modifier.fillMaxSize()) {
        Segmented(Range.values().toList(), range, onSelect = { range = it }, label = { it.label }, modifier = Modifier.padding(horizontal = 16.dp))
        if (range == Range.CUSTOM) Row(
            Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            DateTile("From", from, Modifier.weight(1f)) { picking = 1 }
            DateTile("To", to, Modifier.weight(1f)) { picking = 2 }
        }
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 10.dp)) {
            Column(Modifier.weight(1f)) {
                Text("Money in", color = muted, fontSize = 13.sp)
                Text("+${fmtMoney(moneyIn)}", color = LocalSignals.current.good, fontSize = 22.sp, fontWeight = FontWeight.Bold, style = Tabular)
            }
            Column(Modifier.weight(1f)) {
                Text("Money out", color = muted, fontSize = 13.sp)
                Text("−${fmtMoney(moneyOut)}", fontSize = 22.sp, fontWeight = FontWeight.Bold, style = Tabular)
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            val enabled = !busy && list.isNotEmpty()
            Button(onClick = { makePdf { f -> pending = f; saveLauncher.launch(f.name) } }, enabled = enabled, modifier = Modifier.weight(1f)) {
                Icon(Icons.Rounded.PictureAsPdf, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Save PDF")
            }
            FilledTonalButton(onClick = { makePdf { f -> share(ctx, f) } }, enabled = enabled, modifier = Modifier.weight(1f)) {
                Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Share")
            }
        }
        Segmented(
            listOf(0, 1, 2), side, onSelect = { side = it }, label = { listOf("All", "Money in", "Money out")[it] },
            modifier = Modifier.padding(horizontal = 16.dp)
        )
        LazyColumn(Modifier.fillMaxSize()) {
            if (flagged.isNotEmpty()) {
                item { DayHeader("Suspicious, not counted", LocalSignals.current.bad) }
                items(flagged) { t -> TxRow(t, showDay = true) { onOpen(t) } }
            }
            days.forEach { (day, rows) ->
                item { DayHeader(day) }
                items(rows) { t -> TxRow(t, showDay = false) { onOpen(t) } }
            }
            if (flagged.isEmpty() && days.isEmpty()) item {
                Text(if (snap.loading) "Loading your messages" else "No transactions in this period.", color = muted, modifier = Modifier.padding(20.dp))
            }
        }
    }

    if (picking != 0) {
        val picker = rememberDatePickerState(initialSelectedDateMillis = utcMillis(if (picking == 1) from else to))
        DatePickerDialog(
            onDismissRequest = { picking = 0 },
            confirmButton = {
                TextButton(onClick = {
                    picker.selectedDateMillis?.let {
                        val d = Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate().toEpochDay()
                        if (picking == 1) { fromDay = d; if (toDay < d) toDay = d }
                        else { toDay = d; if (fromDay > d) fromDay = d }
                    }
                    picking = 0
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { picking = 0 }) { Text("Cancel") } }
        ) { DatePicker(state = picker) }
    }
}

@Composable
private fun DateTile(label: String, day: LocalDate, modifier: Modifier, onClick: () -> Unit) {
    Column(
        modifier.clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceVariant).clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp)
    ) {
        Text(label, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(day.format(DATE), fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun DayHeader(text: String, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Text(text, color = color, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, modifier = Modifier.padding(start = 20.dp, top = 14.dp, bottom = 4.dp))
}
