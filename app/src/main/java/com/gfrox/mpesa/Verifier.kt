package com.gfrox.mpesa

import android.content.Context
import kotlin.math.abs

/**
 * Scores every message. Strongest evidence first:
 *  1. Witnessed live (system broadcast, which a fake-SMS app cannot trigger)
 *  2. Hard failures: wrong sender, known forger app wrote it, code reused with different text, future date
 *  3. Soft signs, judged against this phone's own normal: missing network timestamp / SMS-centre / protocol,
 *     unusual writer app, stored out of order, time mismatches. Two soft signs = flagged, one = check.
 */
object Verifier {
    private val KNOWN_FORGERS = listOf(
        "hitmedland", "faketext", "fakesms", "fake.sms", "fakemessage", "smseditor", "sms.editor", "editsms", "prankmessage"
    )
    private const val MIN = 60_000L

    fun norm(s: String) = s.uppercase().filter { it.isLetterOrDigit() }
    fun isGenuine(sender: String) = norm(sender) == "MPESA"

    fun verify(ctx: Context, list: List<Tx>): List<Tx> {
        val now = System.currentTimeMillis()
        val ledger = Ledger.entries(ctx)
        val witnessedKeys = ledger.map { it.code + ":" + Ledger.hash(it.body) }.toSet()
        val witnessedCodes = ledger.map { it.code }.toSet()
        val baseId = Ledger.baseId(ctx)

        // The phone's own "normal", measured on messages that look genuine.
        val sample = list.filter { it.rowId >= 0 && isGenuine(it.sender) }
        val n = sample.size
        val enough = n >= 5
        fun majority(count: Int) = enough && count >= 0.8 * n
        val expectSent = majority(sample.count { it.dateSent > 0 })
        val expectSc = majority(sample.count { it.serviceCenter.isNotBlank() })
        val expectProto = majority(sample.count { it.protocol >= 0 })
        val creatorCounts = sample.groupingBy { it.creator }.eachCount()
        val topCreator = creatorCounts.maxByOrNull { it.value }?.key
        val outOfOrder = findOutOfOrder(sample, now)
        val expectOrder = enough && outOfOrder.size <= 0.15 * n
        val trailBreaks = balanceTrailBreaks(list)
        val versions = list.groupBy { it.code }.mapValues { e -> e.value.map { Ledger.hash(it.body) }.toSet().size }

        return list.map { t ->
            val hard = mutableListOf<String>()
            val soft = mutableListOf<String>()
            val good = mutableListOf<String>()
            val witnessed = (t.code + ":" + Ledger.hash(t.body)) in witnessedKeys
            val fromInbox = t.rowId >= 0

            if (!isGenuine(t.sender)) hard += "Sender is '${t.sender}', not MPESA"
            val cl = t.creator.lowercase()
            if (cl.isNotEmpty() && KNOWN_FORGERS.any { it in cl }) hard += "Written into the inbox by '${t.creator}', a fake-SMS app"
            if (!witnessed && t.code in witnessedCodes) hard += "Code ${t.code} was received live with different text"
            if (t.receivedTime > now + 5 * MIN) hard += "Dated in the future"
            if (t.code in trailBreaks) hard += "Balance trail skips this message: the messages before and after it add up without it"

            if (fromInbox) {
                if (expectSent && t.dateSent <= 0) soft += "No network timestamp (date_sent); real messages on this phone have one"
                if (t.dateSent > 0) {
                    val d = abs(t.dateSent - t.txTime)
                    if (d > 10 * MIN) soft += "Network timestamp is ${d / MIN} min away from the time written in the message"
                }
                if (expectSc && t.serviceCenter.isBlank()) soft += "No SMS-centre address"
                if (expectProto && t.protocol < 0) soft += "No protocol id"
                if (enough && t.creator != topCreator && (creatorCounts[t.creator] ?: 0) < 0.15 * n) {
                    soft += "Unusual writer app '${t.creator.ifBlank { "unknown" }}'"
                }
                if (expectOrder && t.rowId in outOfOrder) soft += "Stored out of order: older date than messages saved before it"
                val gap = t.receivedTime - t.txTime
                if (gap < -2 * MIN || gap > 5 * MIN) soft += "Phone time and message time are ${abs(gap) / MIN} min apart"
            }
            if ((versions[t.code] ?: 1) > 1 && !witnessed) soft += "Code ${t.code} appears in more than one version"

            if (witnessed) good += "Seen arriving live on this phone"
            else if (fromInbox && baseId >= 0 && t.rowId > baseId) {
                soft += "Added to the inbox but never seen arriving live (our monitor may have been asleep)"
            }
            if (hard.isEmpty() && soft.isEmpty() && !witnessed) good += "No anomalies in its inbox record"

            val trust = when {
                hard.isNotEmpty() -> Trust.FLAGGED
                witnessed -> Trust.VERIFIED
                soft.size >= 2 -> Trust.FLAGGED
                soft.size == 1 -> Trust.CHECK
                else -> Trust.VERIFIED
            }
            t.copy(
                trust = trust,
                witnessed = witnessed,
                note = (hard + soft).joinToString("; "),
                reasons = hard.map { "✗ $it" } + soft.map { "⚠ $it" } + good.map { "✓ $it" }
            )
        }
    }

    /**
     * Every genuine message states the new balance. If the message before and the message after
     * add up perfectly WITHOUT this one, but neither links to it, this one was never part of the account.
     */
    private fun balanceTrailBreaks(list: List<Tx>): Set<String> {
        val chain = list.filter { isGenuine(it.sender) && it.balance != null && it.type != TxType.POCHI }
            .sortedWith(compareBy({ it.txTime }, { it.receivedTime }))
        fun delta(t: Tx) = if (t.kind == Kind.RECEIVED) t.amount else -(t.amount + t.fee)
        fun fits(a: Tx, b: Tx) = abs((a.balance!! + delta(b)) - b.balance!!) < 0.015
        val out = HashSet<String>()
        for (i in 1 until chain.size - 1) {
            val p = chain[i - 1]; val c = chain[i]; val nx = chain[i + 1]
            if (!fits(p, c) && !fits(c, nx) && fits(p, nx)) out += c.code
        }
        return out
    }

    /** Rows whose date is older than rows saved before them: the footprint of a back-dated insert. */
    private fun findOutOfOrder(sample: List<Tx>, now: Long): Set<Long> {
        val bad = HashSet<Long>()
        var maxDate = 0L
        for (t in sample.sortedBy { it.rowId }) {
            if (t.receivedTime > now + 5 * MIN) continue
            if (maxDate - t.receivedTime > 10 * MIN) bad += t.rowId else maxDate = maxOf(maxDate, t.receivedTime)
        }
        return bad
    }
}
