package com.gfrox.mpesa

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Notifier.ensureChannel(this)
        setContent { MaterialTheme { Surface(Modifier.fillMaxSize()) { Root() } } }
    }
}

private val uiFmt = SimpleDateFormat("dd/MM/yy h:mm a", Locale.ENGLISH)
private val green = Color(0xFF2E7D32)
private val amber = Color(0xFFEF6C00)
private val red = Color(0xFFC62828)
private fun money(v: Double) = fmtMoney(v)
private fun toast(ctx: Context, msg: String) = Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
private fun hasSms(ctx: Context) =
    ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED
private fun who(t: Tx): String {
    val num = if (t.account.isNotEmpty()) "acct ${t.account}" else t.number
    return listOf(t.name, num).filter { it.isNotBlank() }.joinToString(" · ")
}
private fun dayMillis(d: LocalDate) = d.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

@Composable
fun Root() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    var screen by remember { mutableStateOf("home") }
    var update by remember { mutableStateOf<UpdateInfo?>(null) }
    var updating by remember { mutableStateOf(false) }
    var permTick by remember { mutableStateOf(0) }

    val perms = remember {
        buildList {
            add(Manifest.permission.READ_SMS)
            add(Manifest.permission.RECEIVE_SMS)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }.toTypedArray()
    }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        permTick++
        TxBus.ping()
    }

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

    LaunchedEffect(Unit) {
        val missing = perms.filter { ContextCompat.checkSelfPermission(ctx, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) permLauncher.launch(missing.toTypedArray())
        checkUpdate(false)
    }
    LaunchedEffect(permTick) {
        if (hasSms(ctx)) withContext(Dispatchers.IO) { Ledger.init(ctx, SmsReader.maxSmsId(ctx)) }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ModalDrawerSheet {
                Spacer(Modifier.height(16.dp))
                Text("M-PESA Monitor", Modifier.padding(horizontal = 24.dp), fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Text("Build ${Updater.currentBuild(ctx)}", Modifier.padding(horizontal = 24.dp, vertical = 2.dp), fontSize = 11.sp)
                Spacer(Modifier.height(12.dp))
                NavigationDrawerItem(
                    label = { Text("Home · live updates") }, selected = screen == "home",
                    onClick = { screen = "home"; scope.launch { drawerState.close() } },
                    modifier = Modifier.padding(horizontal = 12.dp)
                )
                NavigationDrawerItem(
                    label = { Text("Generate report") }, selected = screen == "report",
                    onClick = { screen = "report"; scope.launch { drawerState.close() } },
                    modifier = Modifier.padding(horizontal = 12.dp)
                )
                NavigationDrawerItem(
                    label = { Text("Check for updates") }, selected = false,
                    onClick = { scope.launch { drawerState.close() }; checkUpdate(true) },
                    modifier = Modifier.padding(horizontal = 12.dp)
                )
            }
        }
    ) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { scope.launch { drawerState.open() } }) { Text("☰", fontSize = 22.sp) }
                Text(if (screen == "home") "Live updates" else "Generate report", fontSize = 20.sp, fontWeight = FontWeight.Bold)
            }
            Box(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
                if (screen == "home") HomeScreen() else ReportScreen()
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
}

@Composable
fun HomeScreen() {
    val ctx = LocalContext.current
    val tick by TxBus.ticks.collectAsState()
    var all by remember { mutableStateOf<List<Tx>>(emptyList()) }
    var inspect by remember { mutableStateOf<Tx?>(null) }
    var resumeTick by remember { mutableStateOf(0) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) resumeTick++ }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    LaunchedEffect(tick) {
        suspend fun load() {
            if (hasSms(ctx)) all = withContext(Dispatchers.IO) { SmsReader.loadAll(ctx) }
        }
        load()
        if (tick != 0L) { delay(1500); load() }  // the inbox row can land a moment after the broadcast
    }

    val clean = all.filter { it.trust != Trust.FLAGGED }.sortedByDescending { it.txTime }
    val last3 = all.sortedByDescending { it.txTime }.take(3)
    val balTx = clean.firstOrNull { it.balance != null }
    val startToday = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
    val today = clean.filter { it.txTime >= startToday }
    val inToday = today.filter { it.kind == Kind.RECEIVED }.sumOf { it.amount }
    val outToday = today.filter { it.kind == Kind.SENT }.sumOf { it.amount }
    val recentFlagged = all.count { it.trust == Trust.FLAGGED && it.txTime >= System.currentTimeMillis() - 60L * 86_400_000L }
    val liveOn = ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED
    val lastSeen = Ledger.lastWitness(ctx)

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        if (!hasSms(ctx)) {
            Text("Allow SMS access so M-PESA messages can be read.", color = red, fontSize = 13.sp)
            Spacer(Modifier.height(8.dp))
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Text("M-PESA balance", fontSize = 12.sp)
                Text(balTx?.balance?.let { "KES ${money(it)}" } ?: "—", fontSize = 30.sp, fontWeight = FontWeight.Bold)
                Text(
                    balTx?.let { "as of ${uiFmt.format(Date(it.txTime))} · ${it.code}" } ?: "No balance found in your messages yet",
                    fontSize = 11.sp
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            Card(Modifier.weight(1f)) {
                Column(Modifier.padding(12.dp)) {
                    Text("Received today", fontSize = 11.sp)
                    Text("KES ${money(inToday)}", fontWeight = FontWeight.Bold, color = green)
                }
            }
            Card(Modifier.weight(1f)) {
                Column(Modifier.padding(12.dp)) {
                    Text("Sent today", fontSize = 11.sp)
                    Text("KES ${money(outToday)}", fontWeight = FontWeight.Bold, color = red)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            if (liveOn) "● Live monitor on · last message seen arriving: " +
                (if (lastSeen > 0) uiFmt.format(Date(lastSeen)) else "none yet")
            else "○ Live monitor off – allow SMS permission",
            fontSize = 11.sp, color = if (liveOn) green else red
        )
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
        val ignoringBattery = resumeTick >= 0 && pm.isIgnoringBatteryOptimizations(ctx.packageName)
        if (!ignoringBattery) {
            Spacer(Modifier.height(8.dp))
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Text("Keep the live monitor awake", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    Text(
                        "Phones often put apps to sleep, and a sleeping app misses messages as they arrive. Exempt this app so every message is confirmed live.",
                        fontSize = 11.sp
                    )
                    TextButton(onClick = {
                        ctx.startActivity(
                            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}"))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }) { Text("Allow") }
                }
            }
        }
        if (recentFlagged > 0) {
            Spacer(Modifier.height(6.dp))
            Text("⚠ $recentFlagged suspicious message(s) in the last 60 days. Tap a message to see why.", fontSize = 12.sp, color = red)
        }
        Spacer(Modifier.height(16.dp))
        Text("Latest 3 transactions", fontWeight = FontWeight.Bold, fontSize = 16.sp)
        HorizontalDivider()
        if (last3.isEmpty()) Text("Nothing yet. New M-PESA messages will appear here the moment they arrive.", fontSize = 12.sp)
        last3.forEach { TxCard(it) { inspect = it } }
    }
    inspect?.let { InspectDialog(it) { inspect = null } }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReportScreen() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var from by remember { mutableStateOf(LocalDate.now()) }
    var to by remember { mutableStateOf(LocalDate.now()) }
    var picking by remember { mutableStateOf(0) } // 0 none, 1 from, 2 to
    var txs by remember { mutableStateOf<List<Tx>?>(null) }
    var loading by remember { mutableStateOf(false) }
    var inspect by remember { mutableStateOf<Tx?>(null) }
    var pendingFile by remember { mutableStateOf<File?>(null) }

    fun generate() {
        if (from.isAfter(to)) { toast(ctx, "'From' must be before 'To'"); return }
        scope.launch {
            loading = true
            txs = withContext(Dispatchers.IO) { SmsReader.read(ctx, from, to) }
            loading = false
        }
    }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) generate() else toast(ctx, "SMS permission is required to build the report")
    }
    val saveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        val f = pendingFile
        if (uri != null && f != null) {
            runCatching {
                ctx.contentResolver.openOutputStream(uri)?.use { o -> f.inputStream().use { it.copyTo(o) } }
            }.onSuccess { toast(ctx, "Saved") }.onFailure { toast(ctx, "Could not save the file") }
        }
    }
    LaunchedEffect(Unit) { if (hasSms(ctx)) generate() } // today's report straight away

    Column(Modifier.fillMaxSize()) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { picking = 1 }, modifier = Modifier.weight(1f)) { Text("From: $from") }
            OutlinedButton(onClick = { picking = 2 }, modifier = Modifier.weight(1f)) { Text("To: $to") }
        }
        Spacer(Modifier.height(8.dp))
        Button(
            onClick = {
                if (hasSms(ctx)) generate() else permLauncher.launch(Manifest.permission.READ_SMS)
            },
            modifier = Modifier.fillMaxWidth()
        ) { Text("Generate report") }

        if (loading) { Spacer(Modifier.height(16.dp)); CircularProgressIndicator() }

        txs?.let { list ->
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    onClick = {
                        val file = PdfExporter.export(ctx, list, from, to)
                        pendingFile = file
                        saveLauncher.launch(file.name)
                    },
                    modifier = Modifier.weight(1f)
                ) { Text("Save to Files") }
                OutlinedButton(
                    onClick = {
                        val file = PdfExporter.export(ctx, list, from, to)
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
                            "⚠ Flagged (${flagged.size}) – likely fake or duplicate. Not counted in totals.",
                            fontWeight = FontWeight.Bold, fontSize = 14.sp, color = red
                        )
                        HorizontalDivider()
                    }
                    items(flagged) { TxCard(it) { inspect = it } }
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
                    items(rows) { TxCard(it) { inspect = it } }
                }
            }
        }
    }

    if (picking != 0) {
        val state = rememberDatePickerState(initialSelectedDateMillis = dayMillis(if (picking == 1) from else to))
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
    inspect?.let { InspectDialog(it) { inspect = null } }
}

@Composable
private fun TxCard(t: Tx, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable { onClick() }.padding(vertical = 6.dp)) {
        Row(Modifier.fillMaxWidth()) {
            Text(t.code, Modifier.weight(1f), fontWeight = FontWeight.Bold, fontSize = 13.sp)
            Text("KES ${money(t.amount)}", fontWeight = FontWeight.Bold, fontSize = 13.sp)
        }
        Text("${t.type.label}  ·  ${who(t)}", fontSize = 12.sp)
        Text("Message time: ${uiFmt.format(Date(t.txTime))}", fontSize = 11.sp)
        Text("Phone received: ${uiFmt.format(Date(t.receivedTime))}", fontSize = 11.sp)
        when (t.trust) {
            Trust.VERIFIED ->
                if (t.witnessed) Text("● Confirmed live: seen arriving on this phone", fontSize = 11.sp, color = green)
                else Text("✓ Looks genuine (no anomalies in its inbox record)", fontSize = 11.sp, color = green)
            Trust.CHECK -> Text("⚠ Check: ${t.note}", fontSize = 11.sp, color = amber)
            Trust.FLAGGED -> Text("✗ Suspicious: ${t.note}", fontSize = 11.sp, color = red)
        }
    }
    HorizontalDivider()
}

@Composable
private fun InspectDialog(t: Tx, onDismiss: () -> Unit) {
    val fmt = SimpleDateFormat("dd/MM/yy HH:mm:ss", Locale.ENGLISH)
    fun ts(ms: Long) = if (ms <= 0) "— none —" else fmt.format(Date(ms))
    val verdict = when (t.trust) {
        Trust.VERIFIED -> if (t.witnessed) "CONFIRMED LIVE" else "LOOKS GENUINE"
        Trust.CHECK -> "CHECK"
        Trust.FLAGGED -> "SUSPICIOUS"
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        title = { Text("${t.code} · ${t.type.label}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "Verdict: $verdict", fontWeight = FontWeight.Bold,
                    color = when (t.trust) { Trust.VERIFIED -> green; Trust.CHECK -> amber; Trust.FLAGGED -> red }
                )
                t.reasons.forEach { Text(it, fontSize = 12.sp) }
                Spacer(Modifier.height(10.dp))
                Text("Raw message", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                SelectionContainer { Text(t.body, fontSize = 12.sp) }
                Spacer(Modifier.height(10.dp))
                Text("Technical record", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                listOf(
                    "Sender (address)" to t.sender,
                    "Written by app (creator)" to t.creator.ifBlank { "—" },
                    "Inbox row id" to (if (t.rowId >= 0) t.rowId.toString() else "not in inbox"),
                    "Time in message" to ts(t.txTime),
                    "Network time (date_sent)" to ts(t.dateSent),
                    "Phone received (date)" to ts(t.receivedTime),
                    "SMS centre" to t.serviceCenter.ifBlank { "—" },
                    "Protocol id" to (if (t.protocol >= 0) t.protocol.toString() else "—"),
                    "Seen arriving live" to (if (t.witnessed) "Yes" else "No")
                ).forEach { (k, v) -> Text("$k: $v", fontSize = 12.sp) }
            }
        }
    )
}
