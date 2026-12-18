package com.gfrox.mpesa

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class UpdateInfo(val build: Long, val url: String)

object Updater {
    private const val API = "https://api.github.com/repos/franc417/gfrox/releases/tags/latest"
    private val buildRe = Regex("mpesa-report-(\\d+)\\.apk")

    fun currentBuild(ctx: Context): Long =
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).longVersionCode

    /** Returns the newest build on GitHub if it is newer than the installed one, else null. */
    fun check(ctx: Context): UpdateInfo? {
        val conn = URL(API).openConnection() as HttpURLConnection
        conn.setRequestProperty("Accept", "application/vnd.github+json")
        conn.connectTimeout = 15000; conn.readTimeout = 15000
        val json = conn.inputStream.bufferedReader().use { it.readText() }
        val assets = JSONObject(json).getJSONArray("assets")
        for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i)
            val n = buildRe.find(a.getString("name"))?.groupValues?.get(1)?.toLongOrNull() ?: continue
            if (n > currentBuild(ctx)) return UpdateInfo(n, a.getString("browser_download_url"))
        }
        return null
    }

    fun download(ctx: Context, info: UpdateInfo): File {
        val dir = File(ctx.cacheDir, "updates").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        val file = File(dir, "update-${info.build}.apk")
        val conn = URL(info.url).openConnection() as HttpURLConnection
        conn.instanceFollowRedirects = true
        conn.connectTimeout = 15000; conn.readTimeout = 60000
        conn.inputStream.use { i -> file.outputStream().use { o -> i.copyTo(o) } }
        return file
    }

    /** Opens the system installer. Returns false if the user must first allow installs from this app. */
    fun install(ctx: Context, file: File): Boolean {
        if (!ctx.packageManager.canRequestPackageInstalls()) {
            ctx.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            return false
        }
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
        ctx.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        return true
    }
}
