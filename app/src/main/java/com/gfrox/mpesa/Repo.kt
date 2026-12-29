package com.gfrox.mpesa

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Process
import android.os.SystemClock
import android.provider.Telephony
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Verified transactions, newest first. */
data class Snapshot(
    val txs: List<Tx> = emptyList(), val loading: Boolean = true, val permitted: Boolean = true, val fuliza: Fuliza? = null
)

object Repo {
    private val flow = MutableStateFlow(Snapshot())
    val state: StateFlow<Snapshot> = flow

    /** Screens of the app that are started. Counted: a new one starts before the old one stops. */
    @Volatile var screens = 0

    /** True while the app is on screen; messages arriving otherwise are picked up on return. */
    val visible: Boolean get() = screens > 0

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private val parsed = HashMap<Long, Tx?>()   // each inbox row is parsed once per process

    fun refresh(ctx: Context) {
        val app = ctx.applicationContext
        scope.launch {
            lock.withLock {
                runCatching { load(app) }.onFailure { flow.value = flow.value.copy(loading = false) }
            }
        }
    }

    private fun load(ctx: Context) {
        if (ctx.checkSelfPermission(Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED) {
            flow.value = Snapshot(loading = false, permitted = false)
            return
        }
        Store.init(ctx) { maxSmsId(ctx) }
        // Show cached messages straight away, newest few hundred first, then check the inbox.
        if (flow.value.txs.isEmpty()) {
            val head = Store.newest(ctx, 400)
            if (head.isNotEmpty()) publish(ctx, head, loading = true)
        }
        sync(ctx)
        publish(ctx, Store.newest(ctx), loading = false)
    }

    /** Brings the cache in line with the inbox: adds new rows, newest first, and drops deleted ones. */
    private fun sync(ctx: Context) {
        val inbox = LinkedHashMap<Long, Long>()
        ctx.contentResolver.query(
            Telephony.Sms.Inbox.CONTENT_URI, arrayOf("_id", "date"), "body LIKE ?", arrayOf("%Confirmed%"), "date DESC"
        )?.use { c -> while (c.moveToNext()) inbox[c.getLong(0)] = c.getLong(1) } ?: return
        val cached = Store.index(ctx)
        val gone = cached.keys - inbox.keys
        val fresh = inbox.keys.filter { cached[it] != inbox[it] }
        if (gone.isNotEmpty()) Store.remove(ctx, gone)
        gone.forEach { parsed.remove(it) }
        fresh.forEach { parsed.remove(it) }
        fresh.chunked(400).forEachIndexed { i, ids ->
            val rows = fetch(ctx, ids)
            Store.put(ctx, rows)
            // Very first run: show the newest batch while the older ones are still being read.
            if (i == 0 && flow.value.txs.isEmpty()) publish(ctx, rows, loading = true)
        }
    }

    private fun fetch(ctx: Context, ids: List<Long>): List<Raw> {
        val columns = arrayOf("_id", "body", "date", "address", "date_sent", "service_center", "protocol", "creator")
        val out = ArrayList<Raw>(ids.size)
        ctx.contentResolver.query(
            Telephony.Sms.Inbox.CONTENT_URI, columns, "_id IN (${ids.joinToString(",")})", null, "date DESC"
        )?.use { c ->
            while (c.moveToNext()) {
                out.add(
                    Raw(
                        c.getLong(0), c.getString(1) ?: "", c.getLong(2), c.getString(3) ?: "", c.getLong(4),
                        c.getString(5) ?: "", if (c.isNull(6)) -1 else c.getInt(6), c.getString(7) ?: ""
                    )
                )
            }
        }
        return out
    }

    private fun publish(ctx: Context, rows: List<Raw>, loading: Boolean) {
        val txs = ArrayList<Tx>(rows.size)
        for (r in rows) {
            if (!parsed.containsKey(r.id)) parsed[r.id] = toTx(r)
            parsed[r.id]?.let { txs.add(it) }
        }
        // Messages we saw arrive that the inbox does not (yet) contain.
        val witnesses = Store.witnesses(ctx)
        val byCode = txs.groupBy { it.code }
        for (w in witnesses) {
            if (Verifier.norm(w.sender) == "JUMBE") continue
            if (byCode[w.code]?.any { it.code + ":" + it.hash == w.key } == true) continue
            MpesaParser.parse(w.body, w.local, w.sender)?.let {
                txs.add(it.copy(dateSent = w.smsc, serviceCenter = w.serviceCenter, protocol = w.protocol))
            }
        }
        val verified = Verifier.verify(
            Verifier.dedupe(txs), witnesses.mapTo(HashSet()) { it.key }, Store.baseId(ctx),
            defaultSmsApp = Telephony.Sms.getDefaultSmsPackage(ctx).orEmpty()
        )
        val fuliza = fulizaStatus(
            (rows.filter { Verifier.isGenuine(it.address) && it.body.contains("fuliza", true) }.map { it.date to it.body } +
                witnesses.filter { Verifier.isGenuine(it.sender) && it.body.contains("fuliza", true) }.map { it.local to it.body })
                .distinctBy { Hash.of(it.second) }.sortedBy { it.first }.map { it.second }
        )
        flow.value = Snapshot(verified.sortedWith(Verifier.NEWEST_FIRST), loading, fuliza = fuliza)
        Log.i("gfrox", "${verified.size} messages ready ${SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime()} ms after start")
    }

    private fun toTx(r: Raw): Tx? =
        if (Verifier.norm(r.address) == "JUMBE") null   // Jumbe receipts duplicate the MPESA one
        else MpesaParser.parse(r.body, r.date, r.address)?.copy(
            rowId = r.id, dateSent = r.dateSent, serviceCenter = r.serviceCenter, protocol = r.protocol, creator = r.creator
        )

    private fun maxSmsId(ctx: Context): Long = runCatching {
        ctx.contentResolver.query(Telephony.Sms.CONTENT_URI, arrayOf("_id"), null, null, "_id DESC LIMIT 1")
            ?.use { c -> if (c.moveToFirst()) c.getLong(0) else 0L } ?: 0L
    }.getOrDefault(0L)
}
