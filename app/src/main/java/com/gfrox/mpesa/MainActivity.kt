package com.gfrox.mpesa

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.SwapHorizontalCircle
import androidx.compose.material.icons.outlined.BrightnessAuto
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.SwapHorizontalCircle
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

private class Destination(val title: String, val selected: ImageVector, val idle: ImageVector)

private val DESTINATIONS = listOf(
    Destination("Home", Icons.Filled.Home, Icons.Outlined.Home),
    Destination("Pay", Icons.Filled.SwapHorizontalCircle, Icons.Outlined.SwapHorizontalCircle),
    Destination("Reports", Icons.Filled.Description, Icons.Outlined.Description)
)

/** Set when something outside the app, such as the cover's Home button, asks for the Home tab. */
object Nav {
    var home by mutableStateOf(false)
}

class MainActivity : ComponentActivity() {
    /** While the app is open, a connection coming up is a reason to look for an update. */
    private val online = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            runOnUiThread { Updater.checkIfDue(applicationContext) }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Notifier.ensureChannel(this)
        UpdateJob.schedule(this)
        if (savedInstanceState == null) goHomeIfAsked(intent)
        setContent { App(this) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        goHomeIfAsked(intent)
    }

    private fun goHomeIfAsked(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_HOME, false) == true) Nav.home = true
    }

    override fun onStart() {
        super.onStart()
        Repo.visible = true
        Repo.refresh(this)
        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(online)
        // Back from allowing installs with an update waiting: carry straight on.
        if (Updater.state.value is UpdateState.Available && Updater.isAuto(this) && packageManager.canRequestPackageInstalls()) {
            Updater.check(this)
        }
    }

    override fun onStop() {
        getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(online)
        Repo.visible = false
        if (Updater.state.value is UpdateState.Ready) UpdateJob.soon(this)
        super.onStop()
    }

    companion object {
        const val EXTRA_HOME = "home"
    }
}

@Composable
private fun App(activity: ComponentActivity) {
    val prefs = remember { activity.getSharedPreferences("ui", Context.MODE_PRIVATE) }
    var theme by remember { mutableStateOf(prefs.getInt("theme", 0)) }   // 0 follow phone, 1 light, 2 dark
    val dark = when (theme) { 1 -> false; 2 -> true; else -> isSystemInDarkTheme() }
    DisposableEffect(dark) {
        val style = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT) { dark }
        activity.enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
        onDispose {}
    }
    AppTheme(dark) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Shell(theme) {
                theme = (theme + 1) % 3
                prefs.edit().putInt("theme", theme).apply()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun Shell(theme: Int, onTheme: () -> Unit) {
    val ctx = LocalContext.current
    val snap by Repo.state.collectAsState()
    val update by Updater.state.collectAsState()
    var tab by rememberSaveable { mutableStateOf(0) }
    var inspect by remember { mutableStateOf<Tx?>(null) }
    var showUpdate by rememberSaveable { mutableStateOf(false) }
    var offered by rememberSaveable { mutableStateOf(false) }
    val screens = rememberSaveableStateHolder()

    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { Repo.refresh(ctx) }
    val askPermissions: () -> Unit = {
        val wanted = buildList {
            add(Manifest.permission.READ_SMS)
            add(Manifest.permission.RECEIVE_SMS)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }
        val missing = wanted.filter { ctx.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) permissions.launch(missing.toTypedArray())
    }

    LaunchedEffect(Unit) {
        askPermissions()
        Updater.check(ctx)
    }
    LaunchedEffect(Nav.home) {
        if (Nav.home) {
            tab = 0
            inspect = null
            showUpdate = false
            Nav.home = false
        }
    }
    // Only interrupt, once per launch, when an update needs a tap.
    LaunchedEffect(update) {
        val u = update
        val needsTap = (u is UpdateState.Available && (!Updater.isAuto(ctx) || !ctx.packageManager.canRequestPackageInstalls())) ||
            (u is UpdateState.Ready && Build.VERSION.SDK_INT < 31)
        if (!offered && needsTap) {
            offered = true
            showUpdate = true
        }
    }

    val ink = MaterialTheme.colorScheme.onBackground
    val page = MaterialTheme.colorScheme.background
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (tab == 0) "M-PESA" else DESTINATIONS[tab].title, fontWeight = FontWeight.ExtraBold) },
                actions = {
                    IconButton(onClick = onTheme) {
                        Icon(
                            when (theme) { 1 -> Icons.Outlined.LightMode; 2 -> Icons.Outlined.DarkMode; else -> Icons.Outlined.BrightnessAuto },
                            contentDescription = "Change theme"
                        )
                    }
                    IconButton(onClick = { Updater.check(ctx); showUpdate = true }) {
                        BadgedBox(badge = { if (update is UpdateState.Available || update is UpdateState.Ready) Badge() }) {
                            Icon(Icons.Outlined.SystemUpdate, contentDescription = "Check for updates")
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = page, scrolledContainerColor = page)
            )
        },
        bottomBar = {
            Column {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                NavigationBar(containerColor = page, tonalElevation = 0.dp) {
                    DESTINATIONS.forEachIndexed { i, d ->
                        NavigationBarItem(
                            selected = tab == i,
                            onClick = { tab = i },
                            icon = { Icon(if (tab == i) d.selected else d.idle, contentDescription = d.title, modifier = Modifier.size(28.dp)) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = ink, unselectedIconColor = ink, indicatorColor = Color.Transparent
                            )
                        )
                    }
                }
            }
        }
    ) { pad ->
        Box(Modifier.fillMaxSize().padding(pad).consumeWindowInsets(pad)) {
            screens.SaveableStateProvider(tab) {
                when (tab) {
                    0 -> HomeScreen(snap, { inspect = it }, askPermissions)
                    1 -> PayScreen(snap)
                    else -> ReportsScreen(snap) { inspect = it }
                }
            }
        }
    }
    inspect?.let { TxSheet(it) { inspect = null } }
    if (showUpdate) UpdateDialog(update) { showUpdate = false }
}
