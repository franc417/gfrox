package com.gfrox.mpesa

import java.security.MessageDigest
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale

enum class Kind { SENT, RECEIVED }

enum class TxType(val label: String) {
    SEND_MONEY("Send money"), PAYBILL("Paybill"), TILL("Till"), POCHI("Pochi"),
    WITHDRAW("Withdrawal"), AIRTIME("Airtime"), RECEIVED("Received"), DEPOSIT("Deposit"),
    SAVINGS("Savings transfer"), FULIZA("Fuliza repayment"), REVERSAL("Reversal"), OTHER("Other"),
    UNKNOWN("Other M-PESA message")   // not read, kept only for the balance it states
}

/** VERIFIED = genuine sender and nothing contradicts it; CHECK = something is off; FLAGGED = likely fake or duplicate. */
enum class Trust { VERIFIED, CHECK, FLAGGED }

data class Tx(
    val code: String,
    val kind: Kind,
    val type: TxType,
    val amount: Double,
    val txTime: Long,        // time written inside the M-PESA message
    val receivedTime: Long,  // time the SMS arrived on the phone
    val name: String,
    val number: String,      // may be masked, e.g. 0712****678
    val account: String,     // paybill account number
    val sender: String,      // SMS sender id as stored on the phone
    val trust: Trust = Trust.VERIFIED,
    val note: String = "",
    val body: String = "",
    val balance: Double? = null,
    val rowId: Long = -1,            // _id in the SMS database (-1 = not in inbox)
    val dateSent: Long = 0,          // network (SMSC) timestamp; forgers usually leave it 0
    val serviceCenter: String = "",
    val protocol: Int = -1,
    val creator: String = "",        // app that wrote the row into the inbox
    val witnessed: Boolean = false,  // seen arriving live by our receiver
    val reasons: List<String> = emptyList(),
    val fee: Double = 0.0,           // "Transaction cost" charged on this message
    val business: Boolean = false,   // the balance is the business (Pochi) wallet, not M-PESA
    val reverses: String = "",       // for a reversal: the code it undoes
    val reversed: Boolean = false,
    val position: Int = -1,          // place in the balance trail, to order messages that share a minute
    val wallet: Double? = null,      // M-PESA balance once this message and any Fuliza repayment from it applied
    val fulizaTook: Double = 0.0     // what Fuliza took out of this money
) {
    val hash: String by lazy { Hash.of(body) }

    /** Whether this belongs in money-in / money-out totals. */
    val counts: Boolean get() = trust != Trust.FLAGGED && !reversed && type != TxType.SAVINGS && type != TxType.UNKNOWN
}

object Hash {
    private val spaces = Regex("\\s+")
    private const val HEX = "0123456789abcdef"

    /** First 24 hex characters of SHA-256, the same value earlier builds stored in the witness log. */
    fun of(body: String): String {
        val norm = body.replace('\u00a0', ' ').replace('\u202f', ' ').trim().replace(spaces, " ")
        val d = MessageDigest.getInstance("SHA-256").digest(norm.toByteArray())
        val out = CharArray(24)
        for (i in 0 until 12) {
            val b = d[i].toInt() and 0xff
            out[2 * i] = HEX[b ushr 4]
            out[2 * i + 1] = HEX[b and 15]
        }
        return String(out)
    }
}

object MpesaParser {
    private val I = RegexOption.IGNORE_CASE
    private const val NUM = "([+\\d][\\d\\s*]{6,}[\\d*])"
    private const val KSH = "Ksh\\s?([\\d,]+(?:\\.\\d+)?)"
    // M-PESA writes Kenyan time into its messages, whatever zone the phone is set to.
    private val KENYA = ZoneId.of("Africa/Nairobi")

    // Compiled once: building these per message is what made loading slow.
    private val codeRe = Regex("^([A-Z0-9]{10})\\b")
    private val amountRe = Regex(KSH, I)
    private val dateRe = Regex("(\\d{1,2})/(\\d{1,2})/(\\d{2,4})\\s+at\\s+(\\d{1,2}):(\\d{2})\\s?([AP])M", I)
    private val spaces = Regex("\\s+")
    private val leadingDigits = Regex("^\\d+")
    private val paybillRe = Regex("sent to (.+?) for account (.+?)\\s+on\\s+\\d{1,2}/", I)
    private val sentPersonRe = Regex("sent to (.+?)\\s+$NUM\\s+on\\s+\\d{1,2}/", I)
    private val sentNameRe = Regex("sent to (.+?)\\.?\\s+on\\s+\\d{1,2}/", I)
    private val paidRe = Regex("paid to (.+?)\\.?\\s+on\\s+\\d{1,2}/", I)
    private val withdrawRe = Regex("withdraw\\s+Ksh\\s?[\\d,.]+\\s+from\\s+(.+?)(?:\\s+New\\s+M-?PESA|\\s+Transaction|\\s*$)", I)
    private val depositRe = Regex("cash to\\s+(.+?)(?:\\s+New\\s+M-?PESA|\\s*$)", I)
    private val airtimeRe = Regex("airtime for $NUM", I)
    private val receivedRe = Regex("received\\s+Ksh\\s?[\\d,.]+\\s+from\\s+(.+?)\\s+$NUM\\s+on\\s+\\d", I)
    private val receivedNoNumRe = Regex("received\\s+Ksh\\s?[\\d,.]+\\s+from\\s+(.+?)\\s+on\\s+\\d{1,2}/", I)
    private val savingsRe = Regex("transferred (to|from) (?:your )?(M-?Shwari|KCB M-?PESA|Lock Savings)", I)
    private val fulizaRe = Regex("from your M-?PESA has been used to (?:fully|partially) pay", I)
    private val reversalOfRe = Regex("(?i:reversal of (?:transaction )?)([A-Z0-9]{10})\\b")
    private val reversedRe = Regex("(?i:transaction )([A-Z0-9]{10})(?i: (?:has been )?(?:successfully )?reversed)")
    private val mainBalanceRe = Regex("(?:(?<!KCB )M-?PESA(?: account)?|business) balance is $KSH", I)
    private val anyBalanceRe = Regex("balance is $KSH", I)
    private val feeRe = Regex("Transaction cost,?\\s*Ksh\\s?([\\d,]+(?:\\.\\d+)?)", I)

    private fun num(s: String?) = s?.replace(",", "")?.toDoubleOrNull()

    fun parse(rawBody: String, receivedAt: Long, sender: String): Tx? {
        val text = rawBody.replace('\u00a0', ' ').replace('\u202f', ' ').trim()
        val code = codeRe.find(text)?.groupValues?.get(1) ?: return null
        val lower = text.lowercase(Locale.ENGLISH)
        if ("confirmed" !in lower) return null

        // Cheap substring checks first, so most messages never run most patterns.
        val reverses = if ("revers" in lower) (reversalOfRe.find(text) ?: reversedRe.find(text))?.groupValues?.get(1) ?: "" else ""
        val savings = if ("transferred" in lower) savingsRe.find(text) else null
        val business = "business balance" in lower
        val kind: Kind
        var type = TxType.OTHER
        var name = ""
        var number = ""
        var account = ""

        when {
            reverses.isNotEmpty() -> {
                kind = if ("debited" in lower || "deducted" in lower) Kind.SENT else Kind.RECEIVED
                type = TxType.REVERSAL
                name = "Reversal of $reverses"
            }
            // Cash handed to an agent: money coming IN to the wallet.
            "give ksh" in lower && "cash to" in lower -> {
                kind = Kind.RECEIVED
                type = TxType.DEPOSIT
                name = depositRe.find(text)?.groupValues?.get(1) ?: ""
            }
            savings != null -> {
                kind = if (savings.groupValues[1].equals("to", true)) Kind.SENT else Kind.RECEIVED
                type = TxType.SAVINGS
                name = savings.groupValues[2]
            }
            "fuliza" in lower && fulizaRe.containsMatchIn(text) -> {
                kind = Kind.SENT
                type = TxType.FULIZA
                name = "Fuliza"
            }
            "you have received" in lower || "received ksh" in lower -> {
                kind = Kind.RECEIVED
                type = if (business || "pochi" in lower) TxType.POCHI else TxType.RECEIVED
                val m = receivedRe.find(text)
                if (m != null) {
                    name = m.groupValues[1]
                    number = m.groupValues[2].replace(spaces, "")
                } else name = receivedNoNumRe.find(text)?.groupValues?.get(1) ?: ""
            }
            "sent to" in lower || "paid to" in lower || "bought" in lower || "withdraw" in lower -> {
                kind = Kind.SENT
                val pb = if ("for account" in lower) paybillRe.find(text) else null
                val wd = if ("withdraw" in lower) withdrawRe.find(text) else null
                val ph = if ("sent to" in lower) sentPersonRe.find(text) else null
                val till = if ("paid to" in lower) paidRe.find(text) else null
                if (pb != null) {
                    type = TxType.PAYBILL
                    name = pb.groupValues[1]
                    account = pb.groupValues[2]
                } else if ("of airtime" in lower) {
                    type = TxType.AIRTIME
                    name = "Airtime"
                    number = airtimeRe.find(text)?.groupValues?.get(1)?.replace(spaces, "") ?: ""
                } else if (wd != null) {
                    type = TxType.WITHDRAW
                    name = wd.groupValues[1]
                    number = leadingDigits.find(name)?.value ?: ""
                } else if (ph != null) {
                    type = if ("pochi" in lower) TxType.POCHI else TxType.SEND_MONEY
                    name = ph.groupValues[1]
                    number = ph.groupValues[2].replace(spaces, "")
                } else if (till != null) {
                    type = TxType.TILL
                    name = till.groupValues[1]
                } else {
                    sentNameRe.find(text)?.let { type = TxType.SEND_MONEY; name = it.groupValues[1] }
                }
            }
            else -> {
                // Not a kind this reads, but one that states the wallet balance keeps the balance trail whole.
                if (business || !Verifier.isGenuine(sender) || mainBalanceRe.find(text) == null) return null
                kind = Kind.SENT
                type = TxType.UNKNOWN
            }
        }

        val amount = if (type == TxType.UNKNOWN) 0.0 else num(amountRe.find(text)?.groupValues?.get(1)) ?: return null
        val balanceMatch = mainBalanceRe.find(text) ?: if (savings == null) anyBalanceRe.find(text) else null
        return Tx(
            code, kind, type, amount, dateRe.find(text)?.let(::time) ?: receivedAt, receivedAt,
            name.trim().trimEnd('.'), number, account.trim(), sender,
            body = text, balance = num(balanceMatch?.groupValues?.get(1)),
            fee = num(feeRe.find(text)?.groupValues?.get(1)) ?: 0.0,
            business = business, reverses = reverses
        )
    }

    private fun time(m: MatchResult): Long? {
        val (d, mo, y, h, min, ap) = m.destructured
        val year = y.toInt().let { if (it < 100) 2000 + it else it }
        val hour = h.toInt() % 12 + if (ap.equals("p", ignoreCase = true)) 12 else 0
        return runCatching {
            LocalDateTime.of(year, mo.toInt(), d.toInt(), hour, min.toInt())
                .atZone(KENYA).toInstant().toEpochMilli()
        }.getOrNull()
    }
}
