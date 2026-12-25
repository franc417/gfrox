package com.gfrox.mpesa

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

enum class PayKind(val label: String, val menu: String) {
    SEND("Send", "Send Money"),
    TILL("Till", "Lipa na M-PESA, then Buy Goods"),
    PAYBILL("Paybill", "Lipa na M-PESA, then Pay Bill"),
    AIRTIME("Airtime", "Buy Airtime"),
    WITHDRAW("Withdraw", "Withdraw Cash")
}

data class Payee(val name: String, val number: String, val account: String = "")

/** Till and paybill numbers aren't in M-PESA's messages, so the app remembers the ones you pay from here. */
object Payees {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("payees", Context.MODE_PRIVATE)

    private fun saved(ctx: Context): List<Pair<String, Payee>> {
        val a = JSONArray(prefs(ctx).getString("saved", "[]"))
        return (0 until a.length()).map { a.getJSONObject(it) }
            .map { it.getString("kind") to Payee(it.getString("name"), it.getString("number"), it.optString("account")) }
    }

    /** Notes what is about to be paid, so the confirmation SMS can name that number. */
    fun expect(ctx: Context, kind: PayKind, number: String, account: String, amount: Int) {
        val o = JSONObject().put("kind", kind.name).put("number", number).put("account", account)
            .put("amount", amount).put("at", System.currentTimeMillis())
        prefs(ctx).edit().putString("pending", o.toString()).apply()
    }

    /** If this message confirms the pending payment, saves the payee under the name M-PESA gave it. */
    fun learn(ctx: Context, tx: Tx) {
        val pending = prefs(ctx).getString("pending", null) ?: return
        val o = JSONObject(pending)
        val kind = o.getString("kind")
        val number = o.getString("number")
        val confirms = number.isNotEmpty() && tx.kind == Kind.SENT && kindFor(tx.type) == kind &&
            abs(tx.amount - o.getDouble("amount")) < 0.01 && System.currentTimeMillis() - o.getLong("at") < 15 * 60_000
        if (!confirms) return
        val entry = JSONObject().put("kind", kind).put("name", tx.name).put("number", number).put("account", o.optString("account"))
        val list = JSONArray().put(entry)
        val old = JSONArray(prefs(ctx).getString("saved", "[]"))
        for (i in 0 until old.length()) {
            val e = old.getJSONObject(i)
            val same = e.getString("kind") == kind && e.getString("number") == number && e.optString("account") == o.optString("account")
            if (!same && list.length() < 60) list.put(e)
        }
        prefs(ctx).edit().putString("saved", list.toString()).remove("pending").apply()
    }

    private fun kindFor(type: TxType): String = when (type) {
        TxType.SEND_MONEY, TxType.POCHI -> PayKind.SEND.name
        TxType.TILL -> PayKind.TILL.name
        TxType.PAYBILL -> PayKind.PAYBILL.name
        TxType.AIRTIME -> PayKind.AIRTIME.name
        TxType.WITHDRAW -> PayKind.WITHDRAW.name
        else -> ""
    }

    /** Payees to offer: ones saved here first, then full numbers found in the message history. */
    fun suggestions(ctx: Context, kind: PayKind, txs: List<Tx>): List<Payee> {
        val wanted = when (kind) {
            PayKind.SEND -> TxType.SEND_MONEY
            PayKind.AIRTIME -> TxType.AIRTIME
            PayKind.WITHDRAW -> TxType.WITHDRAW
            else -> null
        }
        val history = txs.asSequence()
            .filter { it.type == wanted && it.trust != Trust.FLAGGED && '*' !in it.number }
            .mapNotNull { t ->
                when (kind) {
                    PayKind.WITHDRAW -> Dial.shortcode(t.number)?.let { Payee(t.name.substringAfter("- "), it) }
                    PayKind.AIRTIME -> Dial.phone(t.number)?.let { Payee("", it) }
                    else -> Dial.phone(t.number)?.let { Payee(t.name, it) }
                }
            }
        return (saved(ctx).filter { it.first == kind.name }.map { it.second }.asSequence() + history)
            .distinctBy { it.number + "/" + it.account }.take(8).toList()
    }
}

/** Opens the dialer with the code filled in, after copying [number] for pasting into the menu. */
fun openMpesa(ctx: Context, code: String, number: String) {
    if (number.isNotEmpty()) {
        ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("M-PESA number", number))
    }
    ctx.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(code))))
}
