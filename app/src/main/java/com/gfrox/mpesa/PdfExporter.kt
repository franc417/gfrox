package com.gfrox.mpesa

import android.content.ContentValues
import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.util.Date
import java.util.Locale

object PdfExporter {
    private const val W = 595
    private const val H = 842
    private const val M = 36f
    private val colX = listOf(M, 150f, 260f, 410f)
    private val fmt = SimpleDateFormat("dd MMM yyyy, h:mm a", Locale.ENGLISH)

    private class Writer(val doc: PdfDocument) {
        var pageNo = 0
        var page: PdfDocument.Page? = null
        var y = 0f
        val text = Paint().apply { textSize = 10f; isAntiAlias = true }
        val bold = Paint(text).apply { typeface = Typeface.DEFAULT_BOLD }
        val heading = Paint(text).apply { textSize = 13f; typeface = Typeface.DEFAULT_BOLD }
        val title = Paint(text).apply { textSize = 18f; typeface = Typeface.DEFAULT_BOLD }
        val rule = Paint().apply { strokeWidth = 0.5f; color = 0xFF999999.toInt() }

        fun newPage() {
            page?.let { doc.finishPage(it) }
            pageNo++
            page = doc.startPage(PdfDocument.PageInfo.Builder(W, H, pageNo).create())
            y = M + 10f
        }

        fun ensure(space: Float) { if (page == null || y + space > H - M) newPage() }

        fun line(s: String, p: Paint, advance: Float = 16f) {
            ensure(advance)
            page!!.canvas.drawText(s, M, y, p)
            y += advance
        }

        fun row(cols: List<String>, p: Paint) {
            ensure(20f)
            val c = page!!.canvas
            cols.forEachIndexed { i, s -> c.drawText(s, colX[i], y, p) }
            y += 5f
            c.drawLine(M, y, W - M, y, rule)
            y += 13f
        }

        fun finish() { page?.let { doc.finishPage(it) } }
    }

    private fun money(v: Double) = String.format(Locale.US, "%,.2f", v)

    fun export(ctx: Context, txs: List<Tx>, from: LocalDate, to: LocalDate): File {
        val dir = File(ctx.cacheDir, "reports").apply { mkdirs() }
        val file = File(dir, "mpesa_report_${from}_to_${to}.pdf")
        val doc = PdfDocument()
        val w = Writer(doc)
        w.newPage()
        w.line("M-PESA Transaction Report", w.title, 24f)
        w.line("Period: $from to $to", w.text)
        w.line("Generated: ${fmt.format(Date())}", w.text, 22f)

        for (kind in listOf(Kind.SENT, Kind.RECEIVED)) {
            val list = txs.filter { it.kind == kind }
            val label = if (kind == Kind.SENT) "SENT" else "RECEIVED"
            w.ensure(70f)
            w.line("$label  (${list.size} transactions, total KES ${money(list.sumOf { it.amount })})", w.heading, 20f)
            w.row(listOf("Code", "Amount (KES)", "Transaction date/time", "Received on phone"), w.bold)
            if (list.isEmpty()) w.line("No transactions in this period.", w.text)
            list.forEach {
                w.row(listOf(it.code, money(it.amount), fmt.format(Date(it.txTime)), fmt.format(Date(it.receivedTime))), w.text)
            }
            w.y += 14f
        }
        w.finish()
        FileOutputStream(file).use { doc.writeTo(it) }
        doc.close()
        return file
    }

    /** Copies the PDF into the public Downloads folder (Android 10+). */
    fun saveToDownloads(ctx: Context, file: File): Uri? {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, file.name)
            put(MediaStore.Downloads.MIME_TYPE, "application/pdf")
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
        }
        val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
        ctx.contentResolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } }
        return uri
    }
}
