package com.gfrox.mpesa

import kotlin.math.abs

/**
 * Scores every message. Strongest evidence first:
 *  1. Hard failures: wrong sender, known forger app, code reused with different text, future date,
 *     or a balance that the messages either side of it add up without.
 *  2. Money warning: the newest message's balance does not follow, or a receipt states none.
 *  3. Witnessed live (system broadcast, which a fake-SMS app cannot trigger).
 *  4. Soft signs, judged against this phone's own normal. Two faults in a message's inbox record flag it, as
 *     does one beside a money warning or beside never being seen arriving. A balance that doesn't follow on a
 *     message the monitor missed is only a check: a text the app can't read and a sleeping phone cause both.
 */
object Verifier {
    private val KNOWN_FORGERS = listOf(
        "hitmedland", "faketext", "fakesms", "fake.sms", "fakemessage", "smseditor", "sms.editor", "editsms", "prankmessage"
    )
    private const val MIN = 60_000L
    private const val PAIR = 10 * MIN   // a repayment's text arrives within minutes of the money it takes

    /** Ordinary SMS apps. A phone that switched between them is not suspicious. */
    private val SMS_APPS = setOf(
        "com.google.android.apps.messaging", "com.samsung.android.messaging",
        "com.android.messaging", "com.android.mms", "com.android.mms.service"
    )

    /** Newest first; messages sharing a minute follow the order their balances give. */
    val NEWEST_FIRST: Comparator<Tx> =
        compareByDescending<Tx> { it.txTime / MIN }.thenByDescending { it.position }.thenByDescending { it.txTime }

    fun norm(s: String) = s.uppercase().filter { it.isLetterOrDigit() }

    /** M-PESA's sender id exactly: look-alikes such as "M-PESA" or "MPESA." are not it. */
    fun isGenuine(sender: String) = sender.trim().equals("MPESA", ignoreCase = true)

    /** Drops exact copies; bodies are only hashed where code and sender collide. */
    fun dedupe(list: List<Tx>): List<Tx> = list.groupBy { it.code to norm(it.sender) }.values
        .flatMap { g -> if (g.size == 1) g else g.distinctBy { it.hash } }

    /** [liveKeys] are "code:hash" of messages this app saw arrive; rows above [baseId] were added after install. */
    fun verify(
        list: List<Tx>, liveKeys: Set<String>, baseId: Long, now: Long = System.currentTimeMillis(), defaultSmsApp: String = ""
    ): List<Tx> {
        // M-PESA reuses a payment's code on the Fuliza it takes out of it, so that notice isn't a second version.
        val own = list.filter { it.type != TxType.FULIZA }
        val liveCodes = own.filter { (it.code + ":" + it.hash) in liveKeys }.mapTo(HashSet()) { it.code }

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
        val trail = balanceTrail(list)
        val edited = own.groupBy { it.code }
            .filterValues { v -> v.size > 1 && v.mapTo(HashSet()) { it.hash }.size > 1 }.keys

        val scored = list.map { t ->
            val hard = mutableListOf<String>()
            val soft = mutableListOf<String>()
            val good = mutableListOf<String>()
            val repayment = t.type == TxType.FULIZA
            val witnessed = (t.code + ":" + t.hash) in liveKeys
            val fromInbox = t.rowId >= 0

            if (!isGenuine(t.sender)) hard += "Sender is '${t.sender}', not MPESA"
            val cl = t.creator.lowercase()
            if (cl.isNotEmpty() && KNOWN_FORGERS.any { it in cl }) hard += "Written into the inbox by '${t.creator}', a fake-SMS app"
            if (!witnessed && !repayment && t.code in liveCodes) hard += "Code ${t.code} was received live with different text"
            if (t.receivedTime > now + 5 * MIN) hard += "Dated in the future"
            val step = trail.keyOf(t)
            if (step in trail.skipped) hard += "The balances before and after this message add up without it"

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
            if (t.code in edited && !witnessed && !repayment) soft += "Code ${t.code} appears in more than one version"

            val unseen = !witnessed && fromInbox && baseId >= 0 && t.rowId > baseId
            if (witnessed) good += "Received live by this phone"
            val money = when {
                !isGenuine(t.sender) -> null
                step == trail.unexplained ->
                    "Balance doesn't follow from the message before it. Check your M-PESA balance before relying on this."
                t.balance == null && (t.type == TxType.RECEIVED || t.type == TxType.DEPOSIT) ->
                    "States no balance, which real M-PESA receipts do"
                else -> null
            }
            if (hard.isEmpty() && soft.isEmpty() && money == null && !witnessed && !unseen) good += "Nothing unusual in its inbox record"

            val trust = when {
                hard.isNotEmpty() -> Trust.FLAGGED
                !witnessed && (soft.size >= 2 || (soft.size == 1 && (unseen || money != null))) -> Trust.FLAGGED
                money != null -> Trust.CHECK
                witnessed || (soft.isEmpty() && !unseen) -> Trust.VERIFIED
                else -> Trust.CHECK
            }
            val warnings = listOfNotNull(money) + soft +
                listOfNotNull("Added to the inbox but never seen arriving (the monitor may have been asleep)".takeIf { unseen })
            t.copy(
                trust = trust,
                witnessed = witnessed,
                note = (hard + warnings).joinToString("; "),
                reasons = hard.map { "✗ $it" } + warnings.map { "⚠ $it" } + good.map { "✓ $it" },
                position = trail.position[step] ?: -1,
                wallet = trail.links[step]?.after,
                fulizaTook = trail.links[step]?.took ?: 0.0,
                // A repayment happens with the money it takes from; its own text carries no time.
                txTime = trail.joinedAt[t.code + ":" + t.hash] ?: t.txTime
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

    /** One step of the wallet: the money moved ([delta], null if unreadable), what was left, and Fuliza's share. */
    private class Link(
        val code: String, val delta: Double?, val after: Double, val took: Double, val time: Long, val received: Long, val row: Long
    )

    private class Trail(
        val skipped: Set<String>, val unexplained: String?, val position: Map<String, Int>, val links: Map<String, Link>,
        val keyOf: (Tx) -> String, val joinedAt: Map<String, Long>
    )

    private fun effect(t: Tx): Double? = when {
        t.type == TxType.UNKNOWN -> null
        t.kind == Kind.RECEIVED -> t.amount
        else -> -(t.amount + t.fee)
    }

    /** Money and the Fuliza repaid out of it are one step, ending on what is actually left in the wallet. */
    private fun link(key: String, txs: List<Tx>): Link {
        val main = txs.firstOrNull { it.type != TxType.FULIZA }
        val repayment = txs.firstOrNull { it.type == TxType.FULIZA }
        val first = main ?: txs.first()
        if (main == null || repayment == null) {
            val took = if (main == null) first.amount else 0.0
            return Link(key, effect(first), first.balance ?: 0.0, took, first.txTime, first.receivedTime, first.rowId)
        }
        // The money-in message states the balance before Fuliza takes its share; the repayment states it after.
        val stated = main.balance ?: 0.0
        val after = repayment.balance ?: if (stated < main.amount) stated else maxOf(0.0, stated - repayment.amount)
        val delta = effect(main)?.let { it + (effect(repayment) ?: 0.0) }
        return Link(key, delta, after, repayment.amount, main.txTime, main.receivedTime, main.rowId)
    }

    private fun fits(a: Link, b: Link): Boolean {
        val delta = b.delta ?: return true   // an unread message: its balance is taken as stated
        // Fuliza covers a shortfall and leaves the balance at zero.
        return abs(a.after + delta - b.after) < 0.015 || (delta < 0 && b.after == 0.0 && a.after + delta < 0)
    }

    /** M-PESA times are to the minute, so messages sharing one are put in the order their balances give. */
    private fun inBalanceOrder(links: List<Link>): List<Link> {
        val out = ArrayList<Link>(links.size)
        var i = 0
        while (i < links.size) {
            var j = i + 1
            while (j < links.size && links[j].time / MIN == links[i].time / MIN) j++
            val group = links.subList(i, j)
            out.addAll(if (group.size in 2..7) bestOrder(out.lastOrNull(), group.toList(), links.getOrNull(j)) else group)
            i = j
        }
        return out
    }

    /** The ordering of [group] whose neighbours add up most often; the order of arrival wins a tie. */
    private fun bestOrder(before: Link?, group: List<Link>, after: Link?): List<Link> {
        fun score(order: List<Link>) =
            (listOfNotNull(before) + order + listOfNotNull(after)).zipWithNext().count { (a, b) -> fits(a, b) }
        var best = group
        var bestScore = score(group)
        val placed = ArrayList<Link>(group.size)
        fun search(rest: List<Link>) {
            if (rest.isEmpty()) {
                val s = score(placed)
                if (s > bestScore) {
                    bestScore = s
                    best = placed.toList()
                }
                return
            }
            for (next in rest) {
                placed.add(next)
                search(rest - next)
                placed.removeAt(placed.size - 1)
            }
        }
        search(group)
        return best
    }

    /** Codes the balance trail skips over, the newest code if its balance does not follow, and the trail's order. */
    private fun balanceTrail(list: List<Tx>): Trail {
        val own = list.filter { !it.business && isGenuine(it.sender) }
        val moneyIn = own.filter { it.kind == Kind.RECEIVED && it.type != TxType.FULIZA && it.balance != null }
        // A repayment belongs to the money it was taken from: the same code, else the money in nearest to it.
        val joined = HashMap<String, Tx>()
        for (r in own) if (r.type == TxType.FULIZA) {
            val from = moneyIn.firstOrNull { it.code == r.code }
                ?: moneyIn.filter { abs(it.receivedTime - r.receivedTime) <= PAIR }.minByOrNull { abs(it.receivedTime - r.receivedTime) }
            if (from != null) joined[r.code + ":" + r.hash] = from
        }
        val keyOf = { t: Tx -> if (t.type == TxType.FULIZA) joined[t.code + ":" + t.hash]?.code ?: t.code else t.code }
        val links = own.filter { it.balance != null || (it.type == TxType.FULIZA && (it.code + ":" + it.hash) in joined) }
            .sortedWith(compareBy<Tx>({ it.txTime }, { it.receivedTime }, { it.rowId }))
            .groupBy(keyOf).map { (key, txs) -> link(key, txs) }
            .sortedWith(compareBy<Link>({ it.time }, { it.received }, { it.row }))
        val chain = inBalanceOrder(links)
        val skipped = HashSet<String>()
        for (i in 1 until chain.size - 1) {
            val p = chain[i - 1]; val c = chain[i]; val nx = chain[i + 1]
            if (!fits(p, c) && !fits(c, nx) && fits(p, nx)) skipped += c.code
        }
        val newest = chain.lastOrNull()
        val before = chain.dropLast(1).lastOrNull { it.code !in skipped }
        val unexplained = newest?.takeIf { before != null && !fits(before, it) }?.code
        return Trail(
            skipped, unexplained, chain.withIndex().associate { (i, l) -> l.code to i }, chain.associateBy { it.code },
            keyOf, joined.mapValues { it.value.txTime }
        )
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
