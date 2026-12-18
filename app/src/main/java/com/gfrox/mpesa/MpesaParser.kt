package com.gfrox.mpesa

import java.text.SimpleDateFormat
import java.util.Locale

enum class Kind { SENT, RECEIVED }

data class Tx(
    val code: String,
    val kind: Kind,
    val amount: Double,
    val txTime: Long,        // time written inside the M-PESA message
    val receivedTime: Long   // time the SMS arrived on the phone
)

object MpesaParser {
    private val codeRe = Regex("^([A-Z0-9]{10})\\b")
    private val amountRe = Regex("Ksh\\s?([\\d,]+(?:\\.\\d+)?)", RegexOption.IGNORE_CASE)
    private val dateRe = Regex(
        "(\\d{1,2})/(\\d{1,2})/(\\d{2,4})\\s+at\\s+(\\d{1,2}:\\d{2}\\s?[AP]M)",
        RegexOption.IGNORE_CASE
    )

    private val receivedKeys = listOf("you have received", "received ksh")
    private val sentKeys = listOf("sent to", "paid to", "bought", "withdraw", "give ksh")

    fun parse(rawBody: String, receivedAt: Long): Tx? {
        val text = rawBody.replace('\u00a0', ' ').replace('\u202f', ' ').trim()
        val code = codeRe.find(text)?.groupValues?.get(1) ?: return null
        val lower = text.lowercase(Locale.ENGLISH)
        if ("confirmed" !in lower || "reversal" in lower) return null

        val kind = when {
            receivedKeys.any { it in lower } -> Kind.RECEIVED
            sentKeys.any { it in lower } -> Kind.SENT
            else -> return null
        }

        val amount = amountRe.find(text)?.groupValues?.get(1)
            ?.replace(",", "")?.toDoubleOrNull() ?: return null

        val txTime = dateRe.find(text)?.let { m ->
            val (d, mo, y, t) = m.destructured
            val year = y.toInt().let { if (it < 100) 2000 + it else it }
            val fmt = SimpleDateFormat("d/M/yyyy h:mm a", Locale.ENGLISH)
            runCatching { fmt.parse("$d/$mo/$year ${t.uppercase(Locale.ENGLISH)}")?.time }.getOrNull()
        } ?: receivedAt

        return Tx(code, kind, amount, txTime, receivedAt)
    }
}
