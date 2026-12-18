package com.gfrox.mpesa

import android.content.Context
import android.provider.Telephony
import java.time.LocalDate
import java.time.ZoneId

object SmsReader {
    fun maxSmsId(ctx: Context): Long = runCatching {
        ctx.contentResolver.query(Telephony.Sms.CONTENT_URI, arrayOf("_id"), null, null, "_id DESC LIMIT 1")
            ?.use { c -> if (c.moveToFirst()) c.getLong(0) else 0L } ?: 0L
    }.getOrDefault(0L)

    /** Every M-PESA-looking message on the phone (any sender), each scored by [Verifier]. */
    fun loadAll(ctx: Context): List<Tx> {
        val rows = mutableListOf<Tx>()
        ctx.contentResolver.query(
            Telephony.Sms.Inbox.CONTENT_URI,
            arrayOf("_id", "body", "date", "address", "date_sent", "service_center", "protocol", "creator"),
            "body LIKE ?", arrayOf("%Confirmed%"), "_id ASC"
        )?.use { c ->
            val iId = c.getColumnIndexOrThrow("_id")
            val iBody = c.getColumnIndexOrThrow("body")
            val iDate = c.getColumnIndexOrThrow("date")
            val iAddr = c.getColumnIndexOrThrow("address")
            val iSent = c.getColumnIndex("date_sent")
            val iSc = c.getColumnIndex("service_center")
            val iProto = c.getColumnIndex("protocol")
            val iCreator = c.getColumnIndex("creator")
            while (c.moveToNext()) {
                val addr = c.getString(iAddr) ?: ""
                if (Verifier.norm(addr) == "JUMBE") continue // Jumbe receipts duplicate the MPESA one
                val body = c.getString(iBody) ?: continue
                val tx = MpesaParser.parse(body, c.getLong(iDate), addr) ?: continue
                rows += tx.copy(
                    rowId = c.getLong(iId),
                    dateSent = if (iSent >= 0) c.getLong(iSent) else 0L,
                    serviceCenter = if (iSc >= 0) c.getString(iSc) ?: "" else "",
                    protocol = if (iProto >= 0 && !c.isNull(iProto)) c.getInt(iProto) else -1,
                    creator = if (iCreator >= 0) c.getString(iCreator) ?: "" else ""
                )
            }
        }

        // Messages we saw arrive live that the inbox does not (yet) contain.
        val have = rows.map { it.code + ":" + Ledger.hash(it.body) }.toSet()
        for (e in Ledger.entries(ctx)) {
            if (Verifier.norm(e.sender) == "JUMBE") continue
            if ((e.code + ":" + Ledger.hash(e.body)) in have) continue
            MpesaParser.parse(e.body, e.local, e.sender)?.let {
                rows += it.copy(dateSent = e.smsc, serviceCenter = e.sc, protocol = e.proto)
            }
        }

        val unique = rows.distinctBy { listOf(it.code, Verifier.norm(it.sender), Ledger.hash(it.body)) }
        return Verifier.verify(ctx, unique)
    }

    fun read(ctx: Context, from: LocalDate, to: LocalDate): List<Tx> {
        val zone = ZoneId.systemDefault()
        val fromMs = from.atStartOfDay(zone).toInstant().toEpochMilli()
        val toMs = to.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - 1
        return loadAll(ctx).filter { it.txTime in fromMs..toMs }.sortedBy { it.txTime }
    }
}
