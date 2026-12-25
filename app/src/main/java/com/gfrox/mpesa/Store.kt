package com.gfrox.mpesa

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONObject

/** One SMS as stored in the phone's inbox. */
data class Raw(
    val id: Long, val body: String, val date: Long, val address: String,
    val dateSent: Long, val serviceCenter: String, val protocol: Int, val creator: String
)

/** A message our own receiver saw arrive over the network. [key] is "code:hash". */
data class Witness(
    val key: String, val code: String, val sender: String, val body: String,
    val smsc: Long, val local: Long, val serviceCenter: String, val protocol: Int
)

/** A local copy of the M-PESA messages, so the app opens at once, plus the private witness log. */
object Store {
    private class Db(ctx: Context) : SQLiteOpenHelper(ctx, "gfrox.db", null, 1) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE sms(id INTEGER PRIMARY KEY, body TEXT, date INTEGER, address TEXT, date_sent INTEGER, sc TEXT, proto INTEGER, creator TEXT)")
            db.execSQL("CREATE INDEX sms_date ON sms(date)")
            db.execSQL("CREATE TABLE witness(k TEXT PRIMARY KEY, code TEXT, sender TEXT, body TEXT, smsc INTEGER, local INTEGER, sc TEXT, proto INTEGER)")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}
    }

    private var helper: Db? = null

    @Synchronized
    private fun db(ctx: Context): SQLiteDatabase {
        helper?.let { return it.writableDatabase }
        val created = Db(ctx.applicationContext)
        helper = created
        return created.writableDatabase.also { importOldWitnessLog(ctx, it) }
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("ledger", Context.MODE_PRIVATE)

    /** Earlier builds kept the witness log as one JSON string in preferences. */
    private fun importOldWitnessLog(ctx: Context, db: SQLiteDatabase) {
        val json = prefs(ctx).getString("entries", null) ?: return
        runCatching {
            val all = JSONObject(json)
            db.beginTransaction()
            try {
                for (k in all.keys()) {
                    val o = all.getJSONObject(k)
                    insert(db, Witness(k, o.getString("code"), o.optString("sender"), o.optString("body"),
                        o.optLong("smsc"), o.optLong("local"), o.optString("sc"), o.optInt("proto", -1)))
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }.onSuccess { prefs(ctx).edit().remove("entries").apply() }
    }

    fun baseId(ctx: Context): Long = prefs(ctx).getLong("baseId", -1L)
    fun lastWitness(ctx: Context): Long = prefs(ctx).getLong("lastWitness", 0L)

    /** First launch: remember the newest SMS row id. Anything above it was added after install. */
    fun init(ctx: Context, currentMaxSmsId: () -> Long) {
        val p = prefs(ctx)
        if (p.getLong("installedAt", 0L) == 0L) {
            p.edit().putLong("installedAt", System.currentTimeMillis()).putLong("baseId", currentMaxSmsId()).apply()
        }
    }

    private fun insert(db: SQLiteDatabase, w: Witness) {
        db.insertWithOnConflict("witness", null, ContentValues().apply {
            put("k", w.key); put("code", w.code); put("sender", w.sender); put("body", w.body)
            put("smsc", w.smsc); put("local", w.local); put("sc", w.serviceCenter); put("proto", w.protocol)
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun record(ctx: Context, w: Witness) {
        insert(db(ctx), w)
        prefs(ctx).edit().putLong("lastWitness", w.local).apply()
    }

    private inline fun <T> Cursor.rows(row: Cursor.() -> T): List<T> = use {
        val out = ArrayList<T>(count)
        while (moveToNext()) out.add(row())
        out
    }

    private fun Cursor.text(i: Int) = getString(i) ?: ""

    fun witnesses(ctx: Context): List<Witness> =
        db(ctx).rawQuery("SELECT k,code,sender,body,smsc,local,sc,proto FROM witness", null).rows {
            Witness(text(0), text(1), text(2), text(3), getLong(4), getLong(5), text(6), getInt(7))
        }

    fun newest(ctx: Context, limit: Int = -1): List<Raw> =
        db(ctx).rawQuery("SELECT id,body,date,address,date_sent,sc,proto,creator FROM sms ORDER BY date DESC LIMIT $limit", null).rows {
            Raw(getLong(0), text(1), getLong(2), text(3), getLong(4), text(5), getInt(6), text(7))
        }

    /** Row id to date, to see what changed in the inbox. */
    fun index(ctx: Context): Map<Long, Long> =
        db(ctx).rawQuery("SELECT id,date FROM sms", null).rows { getLong(0) to getLong(1) }.toMap()

    fun put(ctx: Context, rows: List<Raw>) {
        val db = db(ctx)
        db.beginTransaction()
        try {
            for (r in rows) db.insertWithOnConflict("sms", null, ContentValues().apply {
                put("id", r.id); put("body", r.body); put("date", r.date); put("address", r.address)
                put("date_sent", r.dateSent); put("sc", r.serviceCenter); put("proto", r.protocol); put("creator", r.creator)
            }, SQLiteDatabase.CONFLICT_REPLACE)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun remove(ctx: Context, ids: Collection<Long>) {
        ids.chunked(500).forEach { db(ctx).delete("sms", "id IN (${it.joinToString(",")})", null) }
    }
}
