package com.gfrox.mpesa

import java.text.SimpleDateFormat
import java.util.Locale

enum class Kind { SENT, RECEIVED }

enum class TxType(val label: String) {
    SEND_MONEY("Send money"), PAYBILL("Paybill"), TILL("Till"), POCHI("Pochi"),
    WITHDRAW("Withdrawal"), AIRTIME("Airtime"), RECEIVED("Received"), OTHER("Other")
}

/** VERIFIED = genuine sender + times agree; CHECK = genuine sender but something is off; FLAGGED = likely fake/duplicate. */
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
    val fee: Double = 0.0            // "Transaction cost" charged on this message
)

object MpesaParser {
    private val I = RegexOption.IGNORE_CASE
    private const val NUM = "([+\\d][\\d\\s*]{6,}[\\d*])"

    private val codeRe = Regex("^([A-Z0-9]{10})\\b")
    private val amountRe = Regex("Ksh\\s?([\\d,]+(?:\\.\\d+)?)", I)
    private val dateRe = Regex("(\\d{1,2})/(\\d{1,2})/(\\d{2,4})\\s+at\\s+(\\d{1,2}:\\d{2}\\s?[AP]M)", I)

    private val paybillRe = Regex("sent to (.+?) for account (.+?)\\s+on\\s+\\d{1,2}/", I)
    private val sentPersonRe = Regex("sent to (.+?)\\s+$NUM\\s+on\\s+\\d{1,2}/", I)
    private val paidRe = Regex("paid to (.+?)\\.?\\s+on\\s+\\d{1,2}/", I)
    private val withdrawRe = Regex("withdraw\\s+Ksh\\s?[\\d,.]+\\s+from\\s+(.+?)(?:\\s+New\\s+M-?PESA|\\s+Transaction|\\s*$)", I)
    private val airtimeRe = Regex("airtime for $NUM", I)
    private val receivedRe = Regex("received\\s+Ksh\\s?[\\d,.]+\\s+from\\s+(.+?)\\s+$NUM\\s+on\\s+\\d", I)
    private val receivedNoNumRe = Regex("received\\s+Ksh\\s?[\\d,.]+\\s+from\\s+(.+?)\\s+on\\s+\\d{1,2}/", I)

    private val balanceRe = Regex("balance is Ksh\\s?([\\d,]+(?:\\.\\d+)?)", I)

    private val feeRe = Regex("Transaction cost,?\\s*Ksh\\s?([\\d,]+(?:\\.\\d+)?)", I)
    private val genericRe = Regex("(?:to|from)\\s+(.+?)\\s+on\\s+\\d{1,2}/", I)

    private val receivedKeys = listOf("you have received", "received ksh")
    private val sentKeys = listOf("sent to", "paid to", "bought", "withdraw", "give ksh")

    private fun clean(s: String) = s.replace(Regex("\\s+"), "")

    fun parse(rawBody: String, receivedAt: Long, sender: String): Tx? {
        val text = rawBody.replace('\u00a0', ' ').replace('\u202f', ' ').trim()
        val code = codeRe.find(text)?.groupValues?.get(1) ?: return null
        val lower = text.lowercase(Locale.ENGLISH)
        if ("confirmed" !in lower || "reversal" in lower) return null

        val kind = when {
            receivedKeys.any { it in lower } -> Kind.RECEIVED
            sentKeys.any { it in lower } -> Kind.SENT
            else -> return null
        }

        val amount = amountRe.find(text)?.groupValues?.get(1)
            ?.replace(",", "")?.toDoubleOrNull() ?: return null

        val txTime = dateRe.find(text)?.let { m ->
            val d = m.groupValues[1]; val mo = m.groupValues[2]
            val year = m.groupValues[3].toInt().let { if (it < 100) 2000 + it else it }
            val t = m.groupValues[4].uppercase(Locale.ENGLISH).replace(Regex("\\s?([AP]M)"), " \$1")
            val fmt = SimpleDateFormat("d/M/yyyy h:mm a", Locale.ENGLISH)
            runCatching { fmt.parse("$d/$mo/$year $t")?.time }.getOrNull()
        } ?: receivedAt

        var type = TxType.OTHER
        var name = ""
        var number = ""
        var account = ""

        if (kind == Kind.RECEIVED) {
            val withNum = receivedRe.find(text)
            if (withNum != null) {
                name = withNum.groupValues[1]
                number = clean(withNum.groupValues[2])
            } else {
                receivedNoNumRe.find(text)?.let { name = it.groupValues[1] }
            }
            type = if ("business balance" in lower || "pochi" in lower) TxType.POCHI else TxType.RECEIVED
        } else {
            val pb = paybillRe.find(text)
            val wd = withdrawRe.find(text)
            val ph = sentPersonRe.find(text)
            val till = paidRe.find(text)
            when {
                pb != null -> {
                    type = TxType.PAYBILL
                    name = pb.groupValues[1]
                    account = pb.groupValues[2]
                }
                "airtime" in lower -> {
                    type = TxType.AIRTIME
                    name = "Airtime"
                    number = airtimeRe.find(text)?.groupValues?.get(1)?.let { clean(it) } ?: ""
                }
                wd != null -> {
                    type = TxType.WITHDRAW
                    name = wd.groupValues[1]
                    number = Regex("^\\d+").find(name)?.value ?: ""
                }
                ph != null -> {
                    type = if ("pochi" in lower) TxType.POCHI else TxType.SEND_MONEY
                    name = ph.groupValues[1]
                    number = clean(ph.groupValues[2])
                }
                till != null -> {
                    type = TxType.TILL
                    name = till.groupValues[1]
                }
            }
        }

        if (type == TxType.OTHER && name.isBlank()) {
            genericRe.find(text)?.let { name = it.groupValues[1] }
        }
        val fee = feeRe.find(text)?.groupValues?.get(1)?.replace(",", "")?.toDoubleOrNull() ?: 0.0
        val balance = balanceRe.find(text)?.groupValues?.get(1)?.replace(",", "")?.toDoubleOrNull()
        return Tx(
            code, kind, type, amount, txTime, receivedAt, name.trim().trimEnd('.'), number, account.trim(), sender,
            body = text, balance = balance, fee = fee
        )
    }
}
