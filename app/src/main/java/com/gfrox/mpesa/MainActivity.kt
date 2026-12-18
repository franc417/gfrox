package com.gfrox.mpesa

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { Surface(Modifier.fillMaxSize()) { App() } } }
    }
}

private val uiFmt = SimpleDateFormat("dd/MM/yy h:mm a", Locale.ENGLISH)
private fun money(v: Double) = String.format(Locale.US, "%,.2f", v)
private fun who(t: Tx): String {
    val num = if (t.account.isNotEmpty()) "acct ${t.account}" else t.number
    return listOf(t.name, num).filter { it.isNotBlank() }.joinToString(" · ")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun App() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var from by remember { mutableStateOf<LocalDate?>(null) }
    var to by remember { mutableStateOf<LocalDate?>(null) }
    var picking by remember { mutableStateOf(0) } // 0 none, 1 from, 2 to
    var txs by remember { mutableStateOf<List<Tx>?>(null) }
    var loading by remember { mutableStateOf(false) }
    var update by remember { mutableStateOf<UpdateInfo?>(null) }
    var updating by remember { mutableStateOf(false) }

    fun checkUpdate(manual: Boolean) {
        scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { Updater.check(ctx) } }
            update = r.getOrNull()
            if (manual) {
                if (r.isFailure) toast(ctx, "Could not check for updates")
                else if (r.getOrNull() == null) toast(ctx, "You have the latest version")
            }
        }
    }
    LaunchedEffect(Unit) { checkUpdate(false) }

    fun generate() {
        val f = from; val t = to
        if (f == null || t == null) { toast(ctx, "Pick both dates first"); return }
        if (f.isAfter(t)) { toast(ctx, "'From' must be before 'To'"); return }
        scope.launch {
            loading = true
            txs = withContext(Dispatchers.IO) { SmsReader.read(ctx, f, t) }
            loading = false
        }
    }

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) generate() else toast(ctx, "SMS permission is required to build the report")
    }

    var pendingFile by remember { mutableStateOf<File?>(null) }
    val saveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        val f = pendingFile
        if (uri != null && f != null) {
            runCatching {
                ctx.contentResolver.openOutputStream(uri)?.use { o -> f.inputStream().use { it.copyTo(o) } }
            }.onSuccess { toast(ctx, "Saved") }.onFailure { toast(ctx, "Could not save the file") }
        }
    }

    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("M-PESA Report", fontSize = 22.sp, fontWeight = FontWeight.Bold)
                Text("Build ${Updater.currentBuild(ctx)}", fontSize = 11.sp)
            }
            TextButton(onClick = { checkUpdate(true) }) { Text("Check for updates") }
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { picking = 1 }, modifier = Modifier.weight(1f)) {
                Text("From: ${from ?: "select"}")
            }
            OutlinedButton(onClick = { picking = 2 }, modifier = Modifier.weight(1f)) {
                Text("To: ${to ?: "select"}")
            }
        }
        Spacer(Modifier.height(8.dp))
        Button(
            onClick = {
                if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED)
                    generate() else permLauncher.launch(Manifest.permission.READ_SMS)
            },
            modifier = Modifier.fillMaxWidth()
        ) { Text("Generate report") }

        if (loading) { Spacer(Modifier.height(16.dp)); CircularProgressIndicator() }

        txs?.let { list ->
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    onClick = {
                        val file = PdfExporter.export(ctx, list, from!!, to!!)
                        pendingFile = file
                        saveLauncher.launch(file.name)
                    },
                    modifier = Modifier.weight(1f)
                ) { Text("Save to Files") }
                OutlinedButton(
                    onClick = {
                        val file = PdfExporter.export(ctx, list, from!!, to!!)
                        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "application/pdf"
                            putExtra(Intent.EXTRA_STREAM, uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        ctx.startActivity(Intent.createChooser(send, "Share report"))
                    },
                    modifier = Modifier.weight(1f)
                ) { Text("Share PDF") }
            }

            val good = list.filter { it.trust != Trust.FLAGGED }
            val flagged = list.filter { it.trust == Trust.FLAGGED }
            LazyColumn(Modifier.fillMaxSize()) {
                if (flagged.isNotEmpty()) {
                    item {
                        Spacer(Modifier.height(14.dp))
                        Text(
                            "⚠ Flagged (${flagged.size}) – not from the MPESA sender, or reuses a code. Not counted in totals.",
                            fontWeight = FontWeight.Bold, fontSize = 14.sp, color = Color(0xFFC62828)
                        )
                        HorizontalDivider()
                    }
                    items(flagged) { TxCard(it) }
                }
                for (kind in listOf(Kind.SENT, Kind.RECEIVED)) {
                    val rows = good.filter { it.kind == kind }
                    item {
                        Spacer(Modifier.height(14.dp))
                        Text(
                            "${if (kind == Kind.SENT) "Sent" else "Received"} (${rows.size}) – KES ${money(rows.sumOf { it.amount })}",
                            fontWeight = FontWeight.Bold, fontSize = 16.sp
                        )
                        if (rows.isNotEmpty()) {
                            Text(
                                rows.groupBy { it.type }.entries.joinToString("  ·  ") { "${it.key.label} ${it.value.size}" },
                                fontSize = 11.sp
                            )
                        }
                        HorizontalDivider()
                    }
                    if (rows.isEmpty()) item { Text("No transactions", fontSize = 12.sp) }
                    items(rows) { TxCard(it) }
                }
            }
        }
    }

    update?.let { u ->
        AlertDialog(
            onDismissRequest = { if (!updating) update = null },
            title = { Text("Update available") },
            text = { Text(if (updating) "Downloading…" else "Build ${u.build} is ready. Download and install it now?") },
            confirmButton = {
                TextButton(enabled = !updating, onClick = {
                    scope.launch {
                        updating = true
                        val f = withContext(Dispatchers.IO) { runCatching { Updater.download(ctx, u) } }
                        updating = false
                        f.getOrNull()?.let {
                            if (!Updater.install(ctx, it)) toast(ctx, "Allow installs from this app, then tap Update again")
                            else update = null
                        } ?: toast(ctx, "Download failed")
                    }
                }) { Text("Update") }
            },
            dismissButton = { TextButton(enabled = !updating, onClick = { update = null }) { Text("Later") } }
        )
    }

    if (picking != 0) {
        val state = rememberDatePickerState()
        DatePickerDialog(
            onDismissRequest = { picking = 0 },
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let {
                        val d = Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()
                        if (picking == 1) from = d else to = d
                    }
                    picking = 0
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { picking = 0 }) { Text("Cancel") } }
        ) { DatePicker(state = state) }
    }
}

@Composable
private fun TxCard(t: Tx) {
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Row(Modifier.fillMaxWidth()) {
            Text(t.code, Modifier.weight(1f), fontWeight = FontWeight.Bold, fontSize = 13.sp)
            Text("KES ${money(t.amount)}", fontWeight = FontWeight.Bold, fontSize = 13.sp)
        }
        Text("${t.type.label}  ·  ${who(t)}", fontSize = 12.sp)
        Text("Message time: ${uiFmt.format(Date(t.txTime))}", fontSize = 11.sp)
        Text("Phone received: ${uiFmt.format(Date(t.receivedTime))}", fontSize = 11.sp)
        when (t.trust) {
            Trust.VERIFIED -> Text("✓ Verified (sent by MPESA, times match)", fontSize = 11.sp, color = Color(0xFF2E7D32))
            Trust.CHECK -> Text("⚠ Check: ${t.note}", fontSize = 11.sp, color = Color(0xFFEF6C00))
            Trust.FLAGGED -> Text("✗ Suspicious: ${t.note}", fontSize = 11.sp, color = Color(0xFFC62828))
        }
    }
    HorizontalDivider()
}

private fun toast(ctx: Context, msg: String) = Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
