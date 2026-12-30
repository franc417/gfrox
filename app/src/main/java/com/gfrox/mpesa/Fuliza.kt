package com.gfrox.mpesa

/** What M-PESA's messages say about Fuliza, its overdraft. [asOf] is when the latest of them arrived. */
data class Fuliza(val available: Double?, val owed: Double?, val draws: List<Pair<Long, Double>> = emptyList(), val asOf: Long = 0)

private fun re(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)
private const val KSH = "Ksh\\.?\\s?([\\d,]+(?:\\.\\d+)?)"
private val AVAILABLE = re("available\\s+(?:Fuliza(?:\\s+M-?PESA)?\\s+)?limit\\s+is\\s+$KSH")
private val USED = re("Fuliza\\s+M-?PESA\\s+amount\\s+is\\s+$KSH")
private val FEE = re("(?:access fee|interest)\\s+charged\\s+$KSH")
private val OWED = re("outstanding\\s+amount\\s+is\\s+$KSH")
private val PAID_OFF = re("fully\\s+pay")
private val PART_PAID = re("partially\\s+pay")
private val REPAID = re("$KSH\\s+from\\s+your\\s+M-?PESA\\s+has\\s+been\\s+used")

private fun amount(m: MatchResult?) = m?.groupValues?.get(1)?.replace(",", "")?.toDoubleOrNull()

/** [messages] are genuine M-PESA texts mentioning Fuliza, with their arrival times, oldest first. */
fun fulizaStatus(messages: List<Pair<Long, String>>): Fuliza? {
    var available: Double? = null
    var owed: Double? = null
    val draws = ArrayList<Pair<Long, Double>>()   // what Fuliza lent, and when
    for ((at, m) in messages) {
        val used = amount(USED.find(m))
        if (used != null) draws.add(at to used)
        val stated = amount(AVAILABLE.find(m))
        if (stated != null) available = stated
        else used?.let { u -> available = available?.let { (it - u - (amount(FEE.find(m)) ?: 0.0)).coerceAtLeast(0.0) } }
        amount(OWED.find(m))?.let { owed = it }
        if (PART_PAID.containsMatchIn(m)) amount(REPAID.find(m))?.let { paid -> owed = owed?.let { (it - paid).coerceAtLeast(0.0) } }
        if (PAID_OFF.containsMatchIn(m)) owed = 0.0
    }
    return if (available == null && owed == null && draws.isEmpty()) null
    else Fuliza(available, owed, draws, messages.lastOrNull()?.first ?: 0L)
}
