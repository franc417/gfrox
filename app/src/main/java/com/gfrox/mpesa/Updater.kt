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
import android.provider.Settings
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

    fun currentBuild(ctx: Context): Long = ctx.packageManager.getPackageInfo(ctx.packageName, 0).longVersionCode

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("update", Context.MODE_PRIVATE)

    fun check(ctx: Context) {
        val now = flow.value
        if (now is UpdateState.Checking || now is UpdateState.Downloading || now is UpdateState.Installing) return
        val app = ctx.applicationContext
        flow.value = UpdateState.Checking
        scope.launch {
            flow.value = runCatching<UpdateState> {
                // A plain release file rather than GitHub's API, which rate-limits shared mobile IP addresses.
                val conn = URL(BASE + "version.json").openConnection() as HttpURLConnection
                conn.connectTimeout = 10_000
                conn.readTimeout = 10_000
                conn.useCaches = false
                if (conn.responseCode == 404) UpdateState.UpToDate
                else {
                    val j = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                    val r = Release(j.getLong("build"), j.getString("file"), j.getLong("size"), j.getString("sha256"))
                    if (r.build > currentBuild(app)) UpdateState.Available(r) else UpdateState.UpToDate
                }
            }.getOrElse { UpdateState.Failed("Couldn't reach GitHub. Check your connection and try again.", null) }
        }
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
        prefs(ctx).edit().clear().apply()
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
                if (confirm != null) context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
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
