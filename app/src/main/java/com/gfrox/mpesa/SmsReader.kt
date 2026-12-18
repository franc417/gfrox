package com.gfrox.mpesa

import android.content.Context
import android.provider.Telephony
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs

object SmsReader {
    // Real M-PESA SMS normally arrive within seconds of the time written in the message.
    private const val OK_BEFORE_MS = 2 * 60_000L   // phone got it up to 2 min BEFORE the stated time (clock skew)
    private const val OK_AFTER_MS = 5 * 60_000L    // phone got it up to 5 min AFTER the stated time

    private fun norm(sender: String) = sender.uppercase().filter { it.isLetterOrDigit() }
    private fun isGenuine(sender: String) = norm(sender) == "MPESA"

    /** Reads M-PESA style messages from ANY sender, then checks each one for authenticity. */
    fun read(ctx: Context, from: LocalDate, to: LocalDate): List<Tx> {
        val zone = ZoneId.systemDefault()
        val fromMs = from.atStartOfDay(zone).toInstant().toEpochMilli()
        val toMs = to.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - 1

        val raw = mutableListOf<Tx>()
        ctx.contentResolver.query(
            Telephony.Sms.Inbox.CONTENT_URI,
            arrayOf(Telephony.Sms.BODY, Telephony.Sms.DATE, Telephony.Sms.ADDRESS),
            "${Telephony.Sms.BODY} LIKE ?",
            arrayOf("%Confirmed%"),
            "${Telephony.Sms.DATE} DESC"
        )?.use { c ->
            val bodyIdx = c.getColumnIndexOrThrow(Telephony.Sms.BODY)
            val dateIdx = c.getColumnIndexOrThrow(Telephony.Sms.DATE)
            val addrIdx = c.getColumnIndexOrThrow(Telephony.Sms.ADDRESS)
            while (c.moveToNext()) {
                val addr = c.getString(addrIdx) ?: ""
                if (norm(addr) == "JUMBE") continue // Jumbe receipts duplicate the MPESA one; not counted
                val body = c.getString(bodyIdx) ?: continue
                MpesaParser.parse(body, c.getLong(dateIdx), addr)?.let { raw.add(it) }
            }
        }

        val unique = raw.distinctBy { listOf(it.code, norm(it.sender), it.amount, it.txTime, it.name, it.number) }
        val out = mutableListOf<Tx>()

        for ((code, group) in unique.groupBy { it.code }) {
            val genuine = group.filter { isGenuine(it.sender) }
            val others = group.filter { !isGenuine(it.sender) }

            if (genuine.isEmpty()) {
                group.forEach {
                    out += it.copy(trust = Trust.FLAGGED, note = "Sent by '${it.sender}', not MPESA.")
                }
                continue
            }

            val best = genuine.minByOrNull { abs(it.receivedTime - it.txTime) }!!
            val gap = best.receivedTime - best.txTime
            var trust = Trust.VERIFIED
            var note = ""
            if (gap < -OK_BEFORE_MS) {
                trust = Trust.CHECK
                note = "Message says a time ${(-gap) / 60_000} min later than when the phone received it."
            } else if (gap > OK_AFTER_MS) {
                trust = Trust.CHECK
                note = "Phone received it ${gap / 60_000} min after the time in the message."
            }
            if (genuine.size > 1) {
                trust = Trust.CHECK
                note = (note + " Another MPESA message uses code $code.").trim()
            }
            out += best.copy(trust = trust, note = note)

            genuine.filter { it !== best }.forEach {
                out += it.copy(trust = Trust.FLAGGED, note = "Same code as another MPESA message; its time fits less well.")
            }
            others.forEach {
                out += it.copy(trust = Trust.FLAGGED, note = "Sent by '${it.sender}', not MPESA, and reuses a genuine code.")
            }
        }

        return out.filter { it.txTime in fromMs..toMs }.sortedBy { it.txTime }
    }
}
