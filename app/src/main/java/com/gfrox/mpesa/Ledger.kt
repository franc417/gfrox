package com.gfrox.mpesa

import android.content.Context
import org.json.JSONObject
import java.security.MessageDigest

/**
 * Private "witness" log. Every M-PESA-looking SMS that arrives over the real network triggers
 * the system SMS_RECEIVED broadcast; only the phone's telephony stack can send that broadcast.
 * A fake-SMS app only writes rows into the inbox database, so it can never appear here.
 */
object Ledger {
    private const val PREF = "ledger"
    private fun sp(ctx: Context) = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    data class Entry(
        val code: String, val sender: String, val body: String,
        val smsc: Long, val local: Long, val sc: String, val proto: Int
    )

    fun hash(body: String): String {
        val norm = body.replace('\u00a0', ' ').replace('\u202f', ' ').trim().replace(Regex("\\s+"), " ")
        return MessageDigest.getInstance("SHA-256").digest(norm.toByteArray())
            .joinToString("") { "%02x".format(it) }.take(24)
    }

    fun installedAt(ctx: Context): Long = sp(ctx).getLong("installedAt", 0L)
    fun baseId(ctx: Context): Long = sp(ctx).getLong("baseId", -1L)
    fun lastWitness(ctx: Context): Long = sp(ctx).getLong("lastWitness", 0L)

    /** First launch: remember the highest SMS row id. Anything with a higher id was added later. */
    fun init(ctx: Context, currentMaxSmsId: Long) {
        val p = sp(ctx)
        if (p.getLong("installedAt", 0L) == 0L) {
            p.edit().putLong("installedAt", System.currentTimeMillis()).putLong("baseId", currentMaxSmsId).apply()
        }
    }

    @Synchronized
    fun record(ctx: Context, code: String, sender: String, body: String, smscTs: Long, localTs: Long, sc: String, proto: Int) {
        val p = sp(ctx)
        val all = JSONObject(p.getString("entries", "{}") ?: "{}")
        all.put(
            code + ":" + hash(body),
            JSONObject().put("code", code).put("sender", sender).put("body", body)
                .put("smsc", smscTs).put("local", localTs).put("sc", sc).put("proto", proto)
        )
        p.edit().putString("entries", all.toString()).putLong("lastWitness", localTs).apply()
    }

    @Synchronized
    fun entries(ctx: Context): List<Entry> {
        val all = JSONObject(sp(ctx).getString("entries", "{}") ?: "{}")
        val out = mutableListOf<Entry>()
        val keys = all.keys()
        while (keys.hasNext()) {
            val o = all.getJSONObject(keys.next())
            out += Entry(
                o.getString("code"), o.optString("sender"), o.optString("body"),
                o.optLong("smsc"), o.optLong("local"), o.optString("sc"), o.optInt("proto", -1)
            )
        }
        return out
    }
}
