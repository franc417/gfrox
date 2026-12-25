package com.gfrox.mpesa

import kotlin.math.abs

/**
 * Scores every message. Strongest evidence first:
 *  1. Hard failures: wrong sender, known forger app, code reused with different text, future date,
 *     or a balance that the messages either side of it add up without.
 *  2. Money warning: the newest message's balance does not follow from the one before it.
 *  3. Witnessed live (system broadcast, which a fake-SMS app cannot trigger).
 *  4. Soft signs, judged against this phone's own normal. Two = flagged, one = check.
 */
object Verifier {
    private val KNOWN_FORGERS = listOf(
        "hitmedland", "faketext", "fakesms", "fake.sms", "fakemessage", "smseditor", "sms.editor", "editsms", "prankmessage"
    )
    private const val MIN = 60_000L

    /** Ordinary SMS apps. A phone that switched between them is not suspicious. */
    private val SMS_APPS = setOf(
        "com.google.android.apps.messaging", "com.samsung.android.messaging",
        "com.android.messaging", "com.android.mms", "com.android.mms.service"
    )

    fun norm(s: String) = s.uppercase().filter { it.isLetterOrDigit() }
    fun isGenuine(sender: String) = norm(sender) == "MPESA"

    /** Drops exact copies; bodies are only hashed where code and sender collide. */
    fun dedupe(list: List<Tx>): List<Tx> = list.groupBy { it.code to norm(it.sender) }.values
        .flatMap { g -> if (g.size == 1) g else g.distinctBy { it.hash } }

    /** [liveKeys] are "code:hash" of messages this app saw arrive; rows above [baseId] were added after install. */
    fun verify(
        list: List<Tx>, liveKeys: Set<String>, baseId: Long, now: Long = System.currentTimeMillis(), defaultSmsApp: String = ""
    ): List<Tx> {
        val liveCodes = liveKeys.mapTo(HashSet()) { it.substringBefore(':') }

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
        val (skipped, unexplained) = balanceTrail(list)
        val edited = list.groupBy { it.code }
            .filterValues { v -> v.size > 1 && v.mapTo(HashSet()) { it.hash }.size > 1 }.keys

        val scored = list.map { t ->
            val hard = mutableListOf<String>()
            val soft = mutableListOf<String>()
            val good = mutableListOf<String>()
            val witnessed = t.code in liveCodes && (t.code + ":" + t.hash) in liveKeys
            val fromInbox = t.rowId >= 0

            if (!isGenuine(t.sender)) hard += "Sender is '${t.sender}', not MPESA"
            val cl = t.creator.lowercase()
            if (cl.isNotEmpty() && KNOWN_FORGERS.any { it in cl }) hard += "Written into the inbox by '${t.creator}', a fake-SMS app"
            if (!witnessed && t.code in liveCodes) hard += "Code ${t.code} was received live with different text"
            if (t.receivedTime > now + 5 * MIN) hard += "Dated in the future"
            if (t.code in skipped) hard += "The balances before and after this message add up without it"

            if (fromInbox) {
                if (expectSent && t.dateSent <= 0) soft += "No network timestamp; real messages on this phone have one"
                if (t.dateSent > 0) {
                    val d = abs(t.dateSent - t.txTime)
                    if (d > 10 * MIN) soft += "Network timestamp is ${d / MIN} min away from the time in the message"
                }
                if (expectSc && t.serviceCenter.isBlank()) soft += "No SMS-centre address"
                if (expectProto && t.protocol < 0) soft += "No protocol id"
                if (enough && t.creator != topCreator && (creatorCounts[t.creator] ?: 0) < 0.15 * n &&
                    t.creator !in SMS_APPS && t.creator != defaultSmsApp
                ) {
                    soft += "Unusual writer app '${t.creator.ifBlank { "unknown" }}'"
                }
                if (expectOrder && t.rowId in outOfOrder) soft += "Stored out of order: older date than messages saved before it"
                val gap = t.receivedTime - t.txTime
                if (gap < -2 * MIN || gap > 5 * MIN) soft += "Phone time and message time are ${abs(gap) / MIN} min apart"
            }
            if (t.code in edited && !witnessed) soft += "Code ${t.code} appears in more than one version"

            if (witnessed) good += "Received live by this phone"
            else if (fromInbox && baseId >= 0 && t.rowId > baseId) {
                soft += "Added to the inbox but never seen arriving (the monitor may have been asleep)"
            }
            val money = if (t.code == unexplained && isGenuine(t.sender))
                "Balance doesn't follow from the message before it. Check your M-PESA balance before relying on this."
            else null
            if (hard.isEmpty() && soft.isEmpty() && money == null && !witnessed) good += "Nothing unusual in its inbox record"

            val trust = when {
                hard.isNotEmpty() -> Trust.FLAGGED
                !witnessed && soft.size + (if (money != null) 1 else 0) >= 2 -> Trust.FLAGGED
                money != null -> Trust.CHECK
                witnessed || soft.isEmpty() -> Trust.VERIFIED
                else -> Trust.CHECK
            }
            val warnings = listOfNotNull(money) + soft
            t.copy(
                trust = trust,
                witnessed = witnessed,
                note = (hard + warnings).joinToString("; "),
                reasons = hard.map { "✗ $it" } + warnings.map { "⚠ $it" } + good.map { "✓ $it" }
            )
        }
        return applyReversals(scored)
    }

    /** A reversed payment and the reversal that undid it both drop out of the totals. */
    private fun applyReversals(list: List<Tx>): List<Tx> {
        val undone = list.filter { it.type == TxType.REVERSAL && it.trust != Trust.FLAGGED }.mapTo(HashSet()) { it.reverses }
        if (undone.isEmpty()) return list
        val present = list.filter { it.type != TxType.REVERSAL && it.trust != Trust.FLAGGED }.mapTo(HashSet()) { it.code }
        return list.map { t ->
            when {
                t.type == TxType.REVERSAL && t.reverses in present -> t.copy(reversed = true)
                t.type != TxType.REVERSAL && t.code in undone ->
                    t.copy(reversed = true, reasons = listOf("⚠ This transaction was reversed later") + t.reasons)
                else -> t
            }
        }
    }

    /** Codes the balance trail skips over, and the newest code if its balance does not follow. */
    private fun balanceTrail(list: List<Tx>): Pair<Set<String>, String?> {
        val chain = list.filter { it.balance != null && !it.business && isGenuine(it.sender) }
            .sortedWith(compareBy<Tx>({ it.txTime }, { it.receivedTime }, { it.rowId }))
            .distinctBy { it.code }
        fun fits(a: Tx, b: Tx): Boolean {
            val before = a.balance ?: return true
            val after = b.balance ?: return true
            val cost = b.amount + b.fee
            val delta = if (b.kind == Kind.RECEIVED) b.amount else -cost
            // Fuliza covers a shortfall and leaves the balance at zero.
            return abs(before + delta - after) < 0.015 || (b.kind == Kind.SENT && after == 0.0 && before < cost)
        }
        val skipped = HashSet<String>()
        for (i in 1 until chain.size - 1) {
            val p = chain[i - 1]; val c = chain[i]; val nx = chain[i + 1]
            if (!fits(p, c) && !fits(c, nx) && fits(p, nx)) skipped += c.code
        }
        val newest = chain.lastOrNull()
        val before = chain.dropLast(1).lastOrNull { it.code !in skipped }
        return skipped to newest?.takeIf { before != null && !fits(before, it) }?.code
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
