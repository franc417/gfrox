package com.gfrox.mpesa

/** What M-PESA's messages say about Fuliza, its overdraft. */
data class Fuliza(val available: Double?, val owed: Double?)

private fun re(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)
private const val KSH = "Ksh\\.?\\s?([\\d,]+(?:\\.\\d+)?)"
private val AVAILABLE = re("available\\s+(?:Fuliza(?:\\s+M-?PESA)?\\s+)?limit\\s+is\\s+$KSH")
private val USED = re("Fuliza\\s+M-?PESA\\s+amount\\s+is\\s+$KSH")
private val FEE = re("(?:access fee|interest)\\s+charged\\s+$KSH")
private val OWED = re("outstanding\\s+amount\\s+is\\s+$KSH")
private val PAID_OFF = re("fully\\s+pay")

private fun amount(m: MatchResult?) = m?.groupValues?.get(1)?.replace(",", "")?.toDoubleOrNull()

/** [messages] are genuine M-PESA texts mentioning Fuliza, oldest first. */
fun fulizaStatus(messages: List<String>): Fuliza? {
    var available: Double? = null
    var owed: Double? = null
    for (m in messages) {
        val stated = amount(AVAILABLE.find(m))
        if (stated != null) available = stated
        else amount(USED.find(m))?.let { used ->
            available = available?.let { (it - used - (amount(FEE.find(m)) ?: 0.0)).coerceAtLeast(0.0) }
        }
        amount(OWED.find(m))?.let { owed = it }
        if (PAID_OFF.containsMatchIn(m)) owed = 0.0
    }
    return if (available == null && owed == null) null else Fuliza(available, owed)
}
