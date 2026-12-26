package com.gfrox.mpesa

/** What a USSD dialog currently shows. */
data class UssdScreen(val text: String, val hasInput: Boolean, val password: Boolean = false, val hasButtons: Boolean = true)

/** What the user asked for. A null [kind] means "show me the menu", as for the *544# offers. */
data class Goal(val kind: PayKind?, val number: String = "", val account: String = "", val amount: String = "") {
    fun value(field: String): String? = when (field) { "number" -> number; "account" -> account; "amount" -> amount; else -> null }
}

data class Option(val key: String, val label: String)

sealed class Step {
    data class Send(val reply: String) : Step()
    data class Choose(val title: String, val options: List<Option>, val id: String) : Step()  // a menu shown in the app
    data class Ask(val text: String, val id: String) : Step()                                 // a question asked in the app
    object Wait : Step()
    object Yours : Step()                       // the PIN: typed on Safaricom's own prompt
    data class Finished(val message: String) : Step()
}

private val SPACES = Regex("\\s+")

/** A label or screen with numbers removed, so the same screen matches next time. */
fun normal(text: String): String = text.lowercase().filterNot { it.isDigit() }.replace(SPACES, " ").trim()

private val CONFIRMING = Regex("^(confirm|accept|yes|ok|okay|proceed|continue|cancel|no|ndio|hapana|kubali|thibitisha|ghairi)\\b|fuliza", RegexOption.IGNORE_CASE)

/** Whether the app may repeat this choice on its own next time. Anything that agrees to something may not. */
fun learnable(label: String): Boolean = !CONFIRMING.containsMatchIn(label.trim())

private val PHONE_IN_TEXT = Regex("(?<!\\d)(\\+?254|0)\\d{9}(?!\\d)")
private val LONG_NUMBER = Regex("(?<![\\d,.])\\d{7,}(?![\\d,.])")

/** Hides phone and account numbers in the log that can be shared. */
fun mask(text: String): String = text.replace(PHONE_IN_TEXT, "07xxxxxxxx").replace(LONG_NUMBER, "#######")

/**
 * Walks an M-PESA menu by the words on each screen, not by menu numbers, which Safaricom moves around.
 * It answers what it recognises or was taught, never the same thing twice, and never touches a PIN.
 * Everything else is put to the user inside the app.
 */
class UssdSession(val goal: Goal, private val learned: Map<String, String> = emptyMap()) {
    private val done = HashSet<String>()
    private var answers = 0

    fun key(id: String) = "${goal.kind}|$id"

    fun next(screen: UssdScreen): Step {
        val text = screen.text.trim()
        if (!screen.hasInput) {
            return if (!screen.hasButtons || WAITING.containsMatchIn(text)) Step.Wait else Step.Finished(text)
        }
        val options = options(text)
        val content = options.filterNot { NAVIGATION.containsMatchIn(it.label) }
        if (screen.password || PIN_PROMPT.containsMatchIn(text) || (content.isEmpty() && PIN.containsMatchIn(text))) {
            return Step.Yours
        }
        val id = normal(text).take(160)
        if (content.isNotEmpty()) {
            val pick = if (goal.kind == null || answers >= MAX_ANSWERS) null else pick(id, content)
            if (pick == null) return Step.Choose(title(text), options, id)
            answers++
            return Step.Send(pick.key)
        }
        if (goal.kind == null || answers >= MAX_ANSWERS || PROBLEM.containsMatchIn(text)) return Step.Ask(text, id)
        val taught = learned[key(id)]?.takeIf { it.startsWith("field:") }?.removePrefix("field:")
        val field = taught ?: field(text) ?: return Step.Ask(text, id)
        val value = if (taught != null) goal.value(taught) else valueFor(field)
        val once = if (AGAIN.containsMatchIn(text)) "again-$field" else field   // "confirm the number" is asked twice
        if (value.isNullOrBlank() || !done.add(once)) return Step.Ask(text, id)
        answers++
        return Step.Send(value)
    }

    private fun pick(id: String, content: List<Option>): Option? {
        val taught = learned[key(id)]?.takeIf { it.startsWith("pick:") }?.removePrefix("pick:")
        if (taught != null) {
            val match = content.firstOrNull { normal(it.label) == taught }
            if (match != null && done.add("taught|$id")) return match
        }
        path().forEachIndexed { i, wanted ->
            val match = content.firstOrNull { wanted.containsMatchIn(it.label) }
            if (match != null && done.add("menu$i")) return match
        }
        return null
    }

    /** Menu labels to pick, in English and Swahili, most specific first so the deeper choice wins. */
    private fun path(): List<Regex> = when (goal.kind) {
        PayKind.SEND -> listOf(
            "enter.*(phone|mobile)|(phone|mobile) (no|number)|namba ya simu", "any network|mtandao wowote", "send to one",
            "send money|tuma pesa"
        )
        PayKind.WITHDRAW -> listOf("agent|wakala", "withdraw|toa pesa")
        PayKind.TILL -> listOf("buy goods|till|nunua bidhaa", "lipa")
        PayKind.PAYBILL -> listOf("pay ?bill|lipa bili", "lipa")
        PayKind.AIRTIME -> listOf(
            if (goal.number.isBlank()) "\\b(my (phone|number|line)|self|own|yangu)\\b" else "other|nyingine", "airtime|muda wa maongezi"
        )
        null -> emptyList()
    }.map { Regex(it, RegexOption.IGNORE_CASE) }

    /** Which detail a screen asks for: the first specific word after "enter", else a phone-like number. */
    private fun field(text: String): String? {
        val lower = text.lowercase()
        val asked = lower.substring(ENTER.find(lower)?.range?.first ?: 0)
        val first = SPECIFIC.map { (word, field) -> field to asked.indexOf(word) }.filter { it.second >= 0 }.minByOrNull { it.second }
        return first?.first ?: if (GENERIC.any { it in asked }) "number" else null
    }

    private fun valueFor(field: String): String? {
        val kind = goal.kind
        return when (field) {
            "amount" -> goal.amount
            "account" -> goal.account.takeIf { kind == PayKind.PAYBILL }
            "business" -> goal.number.takeIf { kind == PayKind.PAYBILL || kind == PayKind.TILL }
            "till" -> goal.number.takeIf { kind == PayKind.TILL }
            "agent" -> goal.number.takeIf { kind == PayKind.WITHDRAW }
            "number" -> goal.number.takeIf { kind == PayKind.SEND || kind == PayKind.AIRTIME }
            else -> null     // e.g. a store number, which the app doesn't have
        }
    }

    companion object {
        private const val MAX_ANSWERS = 10
        private fun re(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)
        private val SPECIFIC = listOf(
            "amount" to "amount", "kiasi" to "amount", "account" to "account", "akaunti" to "account", "business" to "business",
            "paybill" to "business", "pay bill" to "business", "biashara" to "business", "till" to "till", "agent" to "agent",
            "wakala" to "agent", "store" to "store", "duka" to "store"
        )
        private val GENERIC = listOf("phone", "mobile", "number", "simu", "namba")
        private val ENTER = re("\\b(enter|weka|ingiza)\\b")
        private val WAITING = re("running|please wait|processing")
        private val PROBLEM = re("invalid|wrong|incorrect|not valid|si sahihi|sio sahihi")
        private val AGAIN = re("confirm|re-?enter|again|thibitisha|tena")
        private val NAVIGATION = re("^(back|home|main menu|exit|cancel|more|next|previous|rudi|zaidi)\\b")
        private val PIN_PROMPT = re("\\b(enter|input|type|weka|ingiza)\\b[^\\n]{0,40}\\b(pin|siri)\\b")
        private val PIN = re("\\bpin\\b|namba(ri)?( yako)? ya siri")
        private val MARKER = Regex("(?:^|(?<=\\s))(\\d{1,2})\\s*[.):]\\s*(?=\\p{L})")
        private val NUMBERED = Regex("^(\\d{1,3})\\s*[.):\\-]\\s*(\\S.*)$")
        private val BARE = Regex("^(\\d{1,3})\\s+(\\S.*)$")

        /** Splits "1. Yes 2. No" sent as one line. Only consecutive numbers count, so amounts don't. */
        private fun split(line: String): List<String> {
            var next = 1
            var start = 0
            val parts = ArrayList<String>()
            for (m in MARKER.findAll(line)) {
                if (m.groupValues[1].toInt() != next) continue
                if (m.range.first > start) parts.add(line.substring(start, m.range.first))
                start = m.range.first
                next++
            }
            parts.add(line.substring(start))
            return parts
        }

        private fun lines(text: String) = text.lines().flatMap { split(it) }.map { it.trim() }.filter { it.isNotEmpty() }

        fun options(text: String): List<Option> {
            val lines = lines(text)
            var found = lines.mapNotNull { NUMBERED.find(it) }
            if (found.isEmpty()) found = lines.mapNotNull { BARE.find(it) }.takeIf { it.size >= 2 }.orEmpty()
            return found.map { Option(it.groupValues[1], it.groupValues[2].trim()) }
        }

        private fun title(text: String): String {
            val keys = options(text).map { it.key }.toSet()
            return lines(text).filterNot { line -> (NUMBERED.find(line) ?: BARE.find(line))?.groupValues?.get(1) in keys }
                .joinToString("\n")
        }
    }
}
