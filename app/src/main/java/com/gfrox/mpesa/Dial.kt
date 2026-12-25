package com.gfrox.mpesa

enum class PayKind(val label: String, val menu: String) {
    SEND("Send", "Send Money"),
    TILL("Till", "Lipa na M-PESA, then Buy Goods"),
    PAYBILL("Paybill", "Lipa na M-PESA, then Pay Bill"),
    AIRTIME("Airtime", "Buy Airtime"),
    WITHDRAW("Withdraw", "Withdraw Cash")
}

/** Number checks and dial strings. Money only moves inside Safaricom's own screens, where you enter your PIN. */
object Dial {
    const val MENU = "*334#"

    /** A Kenyan mobile number as 07XXXXXXXX or 01XXXXXXXX, or null. */
    fun phone(s: String): String? {
        var d = s.filter { it.isDigit() }
        if (d.startsWith("254")) d = "0" + d.drop(3)
        if (d.length == 9 && (d[0] == '7' || d[0] == '1')) d = "0$d"
        return d.takeIf { it.length == 10 && it[0] == '0' && (it[1] == '7' || it[1] == '1') }
    }

    /** A till, paybill or agent number. */
    fun shortcode(s: String): String? = s.trim().takeIf { it.length in 4..8 && it.all(Char::isDigit) }

    /** Safaricom's airtime share, paid from airtime balance rather than M-PESA. */
    fun sambaza(amount: Int, phone: String) = "*140*$amount*$phone#"
}
