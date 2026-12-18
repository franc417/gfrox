package com.gfrox.mpesa

import android.content.Context
import android.provider.Telephony
import java.time.LocalDate
import java.time.ZoneId

object SmsReader {
    /** Reads M-PESA messages whose transaction date falls between [from] and [to] (inclusive). */
    fun read(ctx: Context, from: LocalDate, to: LocalDate): List<Tx> {
        val zone = ZoneId.systemDefault()
        val fromMs = from.atStartOfDay(zone).toInstant().toEpochMilli()
        val toMs = to.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - 1

        val result = LinkedHashMap<String, Tx>()
        ctx.contentResolver.query(
            Telephony.Sms.Inbox.CONTENT_URI,
            arrayOf(Telephony.Sms.BODY, Telephony.Sms.DATE),
            "(UPPER(${Telephony.Sms.ADDRESS}) LIKE ? OR UPPER(${Telephony.Sms.ADDRESS}) LIKE ?)",
            arrayOf("%MPESA%", "%M-PESA%"),
            "${Telephony.Sms.DATE} DESC"
        )?.use { c ->
            val bodyIdx = c.getColumnIndexOrThrow(Telephony.Sms.BODY)
            val dateIdx = c.getColumnIndexOrThrow(Telephony.Sms.DATE)
            while (c.moveToNext()) {
                val tx = MpesaParser.parse(c.getString(bodyIdx) ?: continue, c.getLong(dateIdx)) ?: continue
                if (tx.txTime in fromMs..toMs) result.putIfAbsent(tx.code, tx)
            }
        }
        return result.values.sortedBy { it.txTime }
    }
}
