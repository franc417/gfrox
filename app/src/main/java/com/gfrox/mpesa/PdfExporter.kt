package com.gfrox.mpesa

import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.time.ZoneId
import java.util.Date
import java.util.Locale

object PdfExporter {
    // A4 landscape so all columns fit
    private const val W = 842
    private const val H = 595
    private const val M = 36f
    private val colX = listOf(36f, 112f, 170f, 320f, 405f, 475f, 580f, 685f)
    private val colW = listOf(72f, 54f, 146f, 81f, 66f, 101f, 101f, 120f)
    private val fmt = SimpleDateFormat("dd MMM yy, h:mm a", Locale.ENGLISH)

    private class Writer(val doc: PdfDocument) {
        var pageNo = 0
        var page: PdfDocument.Page? = null
        var y = 0f
        val text = Paint().apply { textSize = 8f; isAntiAlias = true }
        val bold = Paint(text).apply { typeface = Typeface.DEFAULT_BOLD }
        val heading = Paint(text).apply { textSize = 12f; typeface = Typeface.DEFAULT_BOLD }
        val title = Paint(text).apply { textSize = 16f; typeface = Typeface.DEFAULT_BOLD }
        val warn = Paint(text).apply { color = 0xFFC62828.toInt() }
        val rule = Paint().apply { strokeWidth = 0.5f; color = 0xFF999999.toInt() }

        fun newPage() {
            page?.let { doc.finishPage(it) }
            pageNo++
            page = doc.startPage(PdfDocument.PageInfo.Builder(W, H, pageNo).create())
            y = M + 6f
        }

        fun ensure(space: Float) { if (page == null || y + space > H - M) newPage() }

        fun line(s: String, p: Paint, advance: Float = 14f) {
            ensure(advance)
            page!!.canvas.drawText(s, M, y, p)
            y += advance
        }

        fun fit(s: String, p: Paint, max: Float): String {
            if (p.measureText(s) <= max) return s
            var t = s
            while (t.isNotEmpty() && p.measureText("$t..") > max) t = t.dropLast(1)
            return "$t.."
        }

        fun row(cols: List<String>, p: Paint, note: String? = null) {
            ensure(if (note != null) 30f else 18f)
            val c = page!!.canvas
            cols.forEachIndexed { i, s -> c.drawText(fit(s, p, colW[i] - 4f), colX[i], y, p) }
            y += 4f
            if (note != null) {
                y += 7f
                c.drawText(fit("   > $note", warn, W - 2 * M), colX[0], y, warn)
                y += 3f
            }
            c.drawLine(M, y, W - M, y, rule)
            y += 11f
        }

        fun finish() { page?.let { doc.finishPage(it) } }
    }

    private fun money(v: Double) = String.format(Locale.US, "%,.2f", v)

    private fun status(t: Tx) = when {
        t.reversed -> "Reversed"
        t.trust == Trust.FLAGGED -> "FLAGGED"
        t.trust == Trust.CHECK -> "Check"
        t.witnessed -> "Live-verified"
        else -> "Verified"
    }

    private fun numOrAcct(t: Tx) = if (t.account.isNotEmpty()) "acct ${t.account}" else t.number

    private val header = listOf("Code", "Type", "Name", "Number / Account", "Amount (KES)", "Transaction time", "Received on phone", "Status")

    private fun cells(t: Tx) = listOf(
        t.code, t.type.label, t.name, numOrAcct(t), money(t.amount),
        fmt.format(Date(t.txTime)), fmt.format(Date(t.receivedTime)), status(t)
    )

    fun export(ctx: Context, txs: List<Tx>, from: LocalDate, to: LocalDate, fuliza: Fuliza?): File {
        val dir = File(ctx.cacheDir, "reports").apply { mkdirs() }
        val file = File(dir, "mpesa_report_${from}_to_${to}.pdf")
        val doc = PdfDocument()
        val w = Writer(doc)
        val good = txs.filter { it.trust != Trust.FLAGGED && it.type != TxType.UNKNOWN }   // no amount to list
        val flagged = txs.filter { it.trust == Trust.FLAGGED }

        w.newPage()
        w.line("M-PESA Transaction Report", w.title, 22f)
        w.line("Period: $from to $to      Generated: ${fmt.format(Date())}", w.text)
        w.line("Status: Live-verified = seen arriving on this phone.  Verified = no anomalies.  Check = one warning sign.  FLAGGED = likely fake. Flagged, reversed and savings transfers are not counted in totals.", w.text, 18f)

        w.line("Summary", w.heading, 16f)
        val zone = ZoneId.systemDefault()
        val (moneyIn, moneyOut) = totals(
            good, fuliza, from.atStartOfDay(zone).toInstant().toEpochMilli(), to.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        )
        val fees = good.filter { it.counts }.sumOf { it.fee }
        w.line("Money in KES ${money(moneyIn)}     Money out KES ${money(moneyOut)}     Transaction costs KES ${money(fees)}", w.bold, 14f)
        for (k in listOf(Kind.RECEIVED, Kind.SENT)) {
            for (t in TxType.values()) {
                val l = good.filter { it.kind == k && it.type == t && it.counts }
                if (l.isNotEmpty()) {
                    w.line("${if (k == Kind.SENT) "Out" else "In"} - ${t.label}: ${l.size} transaction(s), KES ${money(l.sumOf { it.amount })}", w.text, 12f)
                }
            }
        }
        w.y += 8f

        for (kind in listOf(Kind.RECEIVED, Kind.SENT)) {
            val list = good.filter { it.kind == kind }
            val label = if (kind == Kind.SENT) "MONEY OUT" else "MONEY IN"
            val counted = list.filter { it.counts }
            w.ensure(60f)
            w.line("$label  (${counted.size} counted, total KES ${money(counted.sumOf { it.amount })})", w.heading, 16f)
            w.row(header, w.bold)
            if (list.isEmpty()) w.line("No transactions in this period.", w.text)
            list.forEach { w.row(cells(it), w.text, it.note.ifEmpty { null }) }
            w.y += 10f
        }

        if (flagged.isNotEmpty()) {
            w.ensure(60f)
            w.line("FLAGGED MESSAGES (${flagged.size}) - not counted in totals", w.heading, 16f)
            w.row(header, w.bold)
            flagged.forEach { w.row(cells(it), w.text, it.note.ifEmpty { null }) }
        }

        w.finish()
        FileOutputStream(file).use { doc.writeTo(it) }
        doc.close()
        return file
    }
}
