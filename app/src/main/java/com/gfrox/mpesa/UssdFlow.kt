package com.gfrox.mpesa

/** What a USSD dialog currently shows. */
data class UssdScreen(val text: String, val hasInput: Boolean, val password: Boolean = false, val hasButtons: Boolean = true)

/** What the user asked for. A null [kind] means "show me the menu", as for the *544# offers. */
data class Goal(val kind: PayKind?, val number: String = "", val account: String = "", val amount: String = "")

data class Option(val key: String, val label: String)

sealed class Step {
    data class Send(val reply: String) : Step()
    data class Choose(val title: String, val options: List<Option>) : Step()
    object Wait : Step()
    object Yours : Step()                       // the PIN, or anything unexpected: the user takes over
    data class Finished(val message: String) : Step()
}

/**
 * Walks an M-PESA menu by the words on each screen, not by menu numbers, which Safaricom moves around.
 * It answers only what it recognises, never answers the same thing twice and never touches a PIN.
 */
class UssdSession(private val goal: Goal) {
    private val done = HashSet<String>()
    private var steps = 0

    fun next(screen: UssdScreen): Step {
        val text = screen.text.trim()
        if (!screen.hasInput) {
            return if (!screen.hasButtons || WAITING.containsMatchIn(text)) Step.Wait else Step.Finished(text)
        }
        if (++steps > 15) return Step.Yours
        val options = options(text)
        val content = options.filterNot { NAVIGATION.containsMatchIn(it.label) }
        if (screen.password || PIN_PROMPT.containsMatchIn(text) || (content.isEmpty() && PIN.containsMatchIn(text))) {
            return Step.Yours
        }
        if (content.isNotEmpty()) {
            path().forEachIndexed { i, wanted ->
                val match = content.firstOrNull { wanted.containsMatchIn(it.label) }
                if (match != null && done.add("menu$i")) return Step.Send(match.key)
            }
            return Step.Choose(title(text), options)
        }
        val field = field(text) ?: return Step.Yours
        val value = valueFor(field)
        return if (value.isNullOrBlank() || !done.add(field)) Step.Yours else Step.Send(value)
    }

    /** Menu labels to pick, most specific first, so the deeper choice wins when both are listed. */
    private fun path(): List<Regex> = when (goal.kind) {
        PayKind.SEND -> listOf("enter.*(phone|mobile)|(phone|mobile) (no|number)", "send to one", "send money")
        PayKind.WITHDRAW -> listOf("agent", "withdraw")
        PayKind.TILL -> listOf("buy goods|till", "lipa")
        PayKind.PAYBILL -> listOf("pay ?bill", "lipa")
        PayKind.AIRTIME -> listOf(if (goal.number.isBlank()) "\\b(my (phone|number|line)|self|own)\\b" else "other", "airtime")
        null -> emptyList()
    }.map { Regex(it, RegexOption.IGNORE_CASE) }

    /** Which detail an "Enter ..." screen is asking for: the first of these words after "enter". */
    private fun field(text: String): String? {
        val lower = text.lowercase()
        val asked = lower.substringAfter("enter", lower)
        return FIELDS.map { it to asked.indexOf(it) }.filter { it.second >= 0 }.minByOrNull { it.second }?.first
    }

    private fun valueFor(field: String): String? {
        val kind = goal.kind ?: return null
        val wanted = when (field) {
            "amount" -> return goal.amount
            "account" -> return if (kind == PayKind.PAYBILL) goal.account else null
            "business", "paybill", "pay bill" -> setOf(PayKind.PAYBILL, PayKind.TILL)
            "till" -> setOf(PayKind.TILL)
            "agent" -> setOf(PayKind.WITHDRAW)
            "phone", "mobile", "number" -> setOf(PayKind.SEND, PayKind.AIRTIME)
            else -> return null     // e.g. a store number, which we don't have
        }
        return if (kind in wanted) goal.number else null
    }

    companion object {
        private val FIELDS = listOf("amount", "account", "business", "paybill", "pay bill", "till", "agent", "store", "phone", "mobile", "number")
        private val WAITING = Regex("running|please wait|processing", RegexOption.IGNORE_CASE)
        private val NAVIGATION = Regex("^(back|home|main menu|exit|cancel|more|next|previous)\\b", RegexOption.IGNORE_CASE)
        private val PIN_PROMPT = Regex("\\b(enter|input|type)\\b[^\\n]{0,40}\\bpin\\b", RegexOption.IGNORE_CASE)
        private val PIN = Regex("\\bpin\\b", RegexOption.IGNORE_CASE)
        private val NUMBERED = Regex("^\\s*(\\d{1,3})\\s*[.):\\-]\\s*(\\S.*)$")
        private val BARE = Regex("^\\s*(\\d{1,3})\\s+(\\S.*)$")

        fun options(text: String): List<Option> {
            val lines = text.lines()
            var found = lines.mapNotNull { NUMBERED.find(it) }
            if (found.isEmpty()) found = lines.mapNotNull { BARE.find(it) }.takeIf { it.size >= 2 }.orEmpty()
            return found.map { Option(it.groupValues[1], it.groupValues[2].trim()) }
        }

        private fun title(text: String): String {
            val keys = options(text).map { it.key }.toSet()
            return text.lines().filterNot { line -> (NUMBERED.find(line) ?: BARE.find(line))?.groupValues?.get(1) in keys }
                .joinToString("\n").trim()
        }
    }
}
