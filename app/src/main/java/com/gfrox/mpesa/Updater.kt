package com.gfrox.mpesa

import android.app.DownloadManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.provider.Settings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

data class Release(val build: Long, val file: String, val size: Long, val sha256: String)

sealed class UpdateState {
    object Idle : UpdateState()
    object Checking : UpdateState()
    object UpToDate : UpdateState()
    data class Available(val release: Release) : UpdateState()
    data class Downloading(val release: Release, val done: Long, val note: String) : UpdateState()
    data class Ready(val release: Release) : UpdateState()     // downloaded, waiting to install
    data class Installing(val release: Release) : UpdateState()
    data class Failed(val message: String, val release: Release?) : UpdateState()
}

/**
 * Updates from the "latest" GitHub release. Android's DownloadManager does the transfer, so it carries on in the
 * background and resumes after a dropped connection; the file is checked against the release's SHA-256 before
 * the installer sees it.
 */
object Updater {
    private const val BASE = "https://github.com/franc417/gfrox/releases/download/latest/"
    private val flow = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = flow
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    @Volatile private var reached = 0L   // when GitHub last answered, in time since boot

    fun currentBuild(ctx: Context): Long = ctx.packageManager.getPackageInfo(ctx.packageName, 0).longVersionCode

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("update", Context.MODE_PRIVATE)

    fun isAuto(ctx: Context): Boolean = prefs(ctx).getBoolean("auto", true)
    fun setAuto(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("auto", on).apply()

    /** Installing kills the app, so never do it while it's on screen or a payment is under way. */
    private fun inUse() = Repo.visible || Ussd.busy()

    /** A connection has come up while the app is open: check, unless GitHub answered in the last few minutes. */
    fun checkIfDue(ctx: Context) {
        if (reached == 0L || SystemClock.elapsedRealtime() - reached > 5 * 60_000) check(ctx)
    }

    /**
     * Looks for a newer build. With automatic updates on, downloads it and, on Android 12 or newer, installs it
     * without asking once nobody is using the app. If GitHub can't be reached, [retryWhenOnline] queues another
     * check for when there's a connection. [done] runs when this check is over.
     */
    fun check(ctx: Context, retryWhenOnline: Boolean = true, done: () -> Unit = {}) {
        if (job?.isActive == true || flow.value is UpdateState.Installing) return done()
        val app = ctx.applicationContext
        if (flow.value !is UpdateState.Ready) flow.value = UpdateState.Checking
        job = scope.launch {
            var found: Release? = null
            try {
                val r = latest()
                reached = SystemClock.elapsedRealtime()
                if (r == null || r.build <= currentBuild(app)) flow.value = UpdateState.UpToDate
                else {
                    found = r
                    flow.value = UpdateState.Available(r)
                    val stopped = prefs(app).getLong("stopped", -1L) == r.build
                    if (isAuto(app) && !stopped) {
                        if (app.packageManager.canRequestPackageInstalls()) {
                            val file = download(app, r)
                            if (Build.VERSION.SDK_INT >= 31 && !inUse()) install(app, file, r)
                            else flow.value = UpdateState.Ready(r)
                        } else if (!Repo.visible) {
                            askToAllow(app, r)
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val message = if (found == null) "Couldn't reach GitHub. Check your connection and try again." else e.message
                flow.value = UpdateState.Failed(message ?: "Update failed", found)
                if (found == null && retryWhenOnline) UpdateJob.whenOnline(app)
            } finally {
                done()
            }
        }
    }

    /** Without the install permission nothing can arrive on its own: say so, once for each build. */
    private fun askToAllow(ctx: Context, r: Release) {
        if (prefs(ctx).getLong("asked", -1L) == r.build) return
        prefs(ctx).edit().putLong("asked", r.build).apply()
        val allow = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        Notifier.note(
            ctx, "Update ready", "Tap to let M-PESA Report install its own updates.",
            PendingIntent.getActivity(ctx, 3, allow, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        )
    }

    /** A plain release file rather than GitHub's API, which rate-limits shared mobile IP addresses. */
    private fun latest(): Release? {
        val conn = URL(BASE + "version.json").openConnection() as HttpURLConnection
        conn.connectTimeout = 10_000
        conn.readTimeout = 10_000
        conn.useCaches = false
        if (conn.responseCode == 404) return null
        val j = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
        return Release(j.getLong("build"), j.getString("file"), j.getLong("size"), j.getString("sha256"))
    }

    fun start(ctx: Context, r: Release) {
        val app = ctx.applicationContext
        // Ask before downloading, so a missing permission never costs a second download.
        if (!app.packageManager.canRequestPackageInstalls()) {
            app.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${app.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            flow.value = UpdateState.Failed("Turn on \"Allow from this source\", come back, then tap Retry.", r)
            return
        }
        job?.cancel()
        flow.value = UpdateState.Downloading(r, 0, "Starting")
        job = scope.launch {
            runCatching { install(app, download(app, r), r) }
                .onFailure { if (isActive) flow.value = UpdateState.Failed(it.message ?: "Update failed", r) }
        }
    }

    fun cancel(ctx: Context) {
        val r = (flow.value as? UpdateState.Downloading)?.release
        job?.cancel()
        val id = prefs(ctx).getLong("id", -1L)
        if (id != -1L) ctx.getSystemService(DownloadManager::class.java).remove(id)
        // Stopping a download also tells the automatic updater to leave that build alone.
        prefs(ctx).edit().remove("id").remove("file").putLong("stopped", r?.build ?: -1L).apply()
        flow.value = if (r != null) UpdateState.Available(r) else UpdateState.Idle
    }

    fun finished() {
        flow.value = UpdateState.Idle
    }

    fun failed(message: String) {
        flow.value = UpdateState.Failed(message, (flow.value as? UpdateState.Installing)?.release)
    }

    private data class Transfer(val status: Int, val reason: Int, val done: Long)

    private fun transfer(dm: DownloadManager, id: Long): Transfer? =
        dm.query(DownloadManager.Query().setFilterById(id))?.use { c ->
            if (!c.moveToFirst()) null else Transfer(
                c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)),
                c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON)),
                c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
            )
        }

    private suspend fun download(ctx: Context, r: Release): File {
        val dir = ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: error("Phone storage is unavailable.")
        val file = File(dir, r.file)
        if (matches(file, r)) return file
        val dm = ctx.getSystemService(DownloadManager::class.java)
        var id = prefs(ctx).getLong("id", -1L)
        val existing = if (id != -1L && prefs(ctx).getString("file", "") == r.file) transfer(dm, id) else null
        if (existing == null || existing.status == DownloadManager.STATUS_FAILED ||
            existing.status == DownloadManager.STATUS_SUCCESSFUL
        ) {
            if (id != -1L) dm.remove(id)
            dir.listFiles()?.forEach { it.delete() }   // older downloads
            id = dm.enqueue(
                DownloadManager.Request(Uri.parse(BASE + r.file))
                    .setTitle("M-PESA Report build ${r.build}")
                    .setMimeType("application/vnd.android.package-archive")
                    .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
                    .setDestinationInExternalFilesDir(ctx, Environment.DIRECTORY_DOWNLOADS, r.file)
            )
            prefs(ctx).edit().putLong("id", id).putString("file", r.file).apply()
        }
        while (true) {
            val t = transfer(dm, id) ?: error("The download was cancelled.")
            if (t.status == DownloadManager.STATUS_SUCCESSFUL) break
            if (t.status == DownloadManager.STATUS_FAILED) error("Download failed (code ${t.reason}). Tap Retry.")
            val note = when {
                t.status == DownloadManager.STATUS_PENDING -> "Starting"
                t.status != DownloadManager.STATUS_PAUSED -> "Downloading"
                t.reason == DownloadManager.PAUSED_WAITING_FOR_NETWORK -> "Waiting for a network"
                t.reason == DownloadManager.PAUSED_QUEUED_FOR_WIFI -> "Waiting for Wi-Fi"
                else -> "Connection dropped, retrying"
            }
            currentCoroutineContext().ensureActive()
            flow.value = UpdateState.Downloading(r, t.done, note)
            delay(500)
        }
        if (!matches(file, r)) {
            file.delete()
            error("The download was damaged. Tap Retry.")
        }
        return file
    }

    private fun matches(f: File, r: Release): Boolean {
        if (!f.exists() || f.length() != r.size) return false
        val digest = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) } == r.sha256
    }

    private fun install(ctx: Context, file: File, r: Release) {
        val installer = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(ctx.packageName)
        // Once the app has installed one update itself, Android 12+ can apply later ones without asking.
        if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite("update.apk", 0, file.length()).use { out ->
                file.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val result = PendingIntent.getBroadcast(ctx, id, Intent(ctx, InstallReceiver::class.java), flags)
            flow.value = UpdateState.Installing(r)
            session.commit(result.intentSender)
        }
    }
}

/** Receives the installer's progress, so a failed update says why instead of just sitting there. */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val detail = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                if (confirm == null) return
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                // Android won't let a closed app open the installer, so offer it in a notification.
                if (Repo.visible) context.startActivity(confirm)
                else Notifier.note(
                    context, "Update ready", "Tap to install the new version of M-PESA Report.",
                    PendingIntent.getActivity(context, 1, confirm, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                )
            }
            PackageInstaller.STATUS_SUCCESS -> Updater.finished()
            else -> Updater.failed(
                when (status) {
                    PackageInstaller.STATUS_FAILURE_ABORTED -> "The install was cancelled. Tap Retry."
                    PackageInstaller.STATUS_FAILURE_CONFLICT -> "This build is signed differently from the one installed."
                    PackageInstaller.STATUS_FAILURE_STORAGE -> "Not enough free storage."
                    else -> "Android didn't install it: ${detail ?: "code $status"}"
                }
            )
        }
    }
}
