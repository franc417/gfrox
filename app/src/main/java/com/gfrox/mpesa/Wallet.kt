package com.gfrox.mpesa

import kotlin.math.min

/** What's in M-PESA now, once Fuliza has had its share. [from] is the message it comes from. */
data class Wallet(val balance: Double?, val from: Tx?, val took: Double, val owed: Double?, val available: Double?)

/** [txs] newest first, as verified. */
fun wallet(txs: List<Tx>, fuliza: Fuliza?): Wallet {
    val mine = txs.filter { it.trust != Trust.FLAGGED && !it.business }
    val latest = mine.firstOrNull { it.wallet != null }
    var balance = latest?.wallet
    var took = latest?.fulizaTook ?: 0.0
    var owed = fuliza?.owed
    val since = fuliza?.asOf ?: 0L
    // Paying out of a positive balance only happens once Fuliza is cleared, so then nothing is owed.
    if (mine.any { it.kind == Kind.SENT && it.type != TxType.FULIZA && it.receivedTime > since && (it.balance ?: 0.0) > 0 }) {
        owed = owed?.let { 0.0 }
    }
    // Money in while owing, before Fuliza's own message arrives: Fuliza takes its share first.
    val due = owed ?: 0.0
    if (latest != null && balance != null && due > 0 && took == 0.0 && latest.kind == Kind.RECEIVED &&
        latest.receivedTime > since && balance >= latest.amount
    ) {
        took = min(balance, due)
        balance -= took
        owed = due - took
    }
    return Wallet(balance, latest, took, owed, fuliza?.available)
}

/**
 * Money in and out of M-PESA over [from, until). What Fuliza takes is money out, but what it lent and took
 * back within the same span is counted once, as the payment it paid for.
 */
fun totals(txs: List<Tx>, fuliza: Fuliza?, from: Long, until: Long = Long.MAX_VALUE): Pair<Double, Double> {
    val span = txs.filter { it.counts && it.txTime >= from && it.txTime < until }
    val moneyIn = span.filter { it.kind == Kind.RECEIVED }.sumOf { it.amount }
    val sent = span.filter { it.kind == Kind.SENT }.sumOf { it.amount }
    val repaid = span.filter { it.type == TxType.FULIZA }.sumOf { it.amount }
    val lent = fuliza?.draws.orEmpty().filter { it.first >= from && it.first < until }.sumOf { it.second }
    return moneyIn to sent - min(lent, repaid)
}
