package com.gfrox.mpesa

/** What a USSD dialog currently shows. */
data class UssdScreen(val text: String, val hasInput: Boolean, val password: Boolean = false, val hasButtons: Boolean = true)

/**
 * What the user asked for. A null [kind] is browsing the *544# offers. For airtime and offers an empty [number]
 * means the user's own line.
 */
data class Goal(
    val kind: PayKind?, val number: String = "", val account: String = "", val amount: String = "", val store: String = ""
) {
    /** The purchase is for a number the user typed rather than their own line. */
    val forOther: Boolean get() = (kind == null || kind == PayKind.AIRTIME) && number.isNotBlank()
}

data class Option(val key: String, val label: String)

/** What to do with the dialog in front of us. */
sealed class Step {
    /** Type [reply] into the dialog. [what] names it for the log, never the value itself. */
    data class Send(val reply: String, val what: String) : Step()
    /** Only the user can decide: which offer, agreeing to something, using Fuliza. */
    data class Choose(val title: String, val options: List<Option>, val extras: List<Option> = emptyList()) : Step()
    /** The purchase would not reach the number typed; ask before going on. */
    data class Warn(val message: String) : Step()
    object Wait : Step()
    /** The PIN, or M-PESA's own last check: Safaricom's dialog is the user's from here. */
    object Yours : Step()
    /** M-PESA's closing message. */
    data class Done(val message: String) : Step()
    data class Problem(val message: String) : Step()
}

private fun re(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)

private val BREAKS = Regex("\\r\\n?|[\\u000B\\u000C\\u0085\\u2028\\u2029]")
private val ODD_SPACES = Regex("[\\t\\u00A0\\u1680\\u2000-\\u200B\\u202F\\u205F\\u3000]")

/** Line breaks and spaces as different phones send them, made plain. */
fun tidy(text: String): String = text.replace(BREAKS, "\n").replace(ODD_SPACES, " ").trim()

private val PROBLEM = re(
    "invalid|wrong|incorrect|not valid|si sahihi|sio sahihi|connection problem|unknown application|not available|" +
        "unavailable|try again|failed|unable|insufficient|timed? ?out|system (is )?busy|tatizo|haijafaulu|imeshindwa|" +
        "\\berror\\b|declined|not registered|blocked|denied|cannot|could not|not allowed|exceed"
)
private val WAITING = re("(ussd|mmi) (code )?(is )?(running|started)|code running|^\\W*(please wait|processing|loading)|unaendeshwa")

fun isProblem(text: String) = PROBLEM.containsMatchIn(text)
fun isWaiting(text: String) = WAITING.containsMatchIn(text)

private val NAVIGATION = re("^(back|home|main ?menu|exit|cancel|more|next|previous|prev|rudi|zaidi|mwanzo|menu kuu|toka|ghairi)\\b")
private val SHORTCUT = re("search|phone ?book|contacts?\\b|favou?rites?|frequent|recent|saved")
private val ASKING = re("\\b(enter|weka|ingiza|type)\\b")

/** A dialog's text read as a title and numbered choices, however the phone punctuates them. */
class Menu(val title: String, val options: List<Option>) {
    /** Choices that lead somewhere: not Back, Home, More or Exit. */
    val content = options.filterNot { NAVIGATION.containsMatchIn(it.label) }

    /** A question wanting a typed answer, even one that also offers a shortcut such as searching contacts. */
    val isPrompt = content.isEmpty() || (ASKING.containsMatchIn(title) && content.all { SHORTCUT.containsMatchIn(it.label) })

    /** The same screen, whatever numbers are on it. */
    val id = (title + " " + options.joinToString(" ") { it.label }).lowercase().filterNot { it.isDigit() }

    companion object {
        // "1 Send Money", "1. Send Money", "1:Send Money", "00 Home", "98MORE"
        private val OPTION = re("^(\\d{1,3})(?:\\s*[.):\\-·•]\\s*|\\s+|(?=(?:more|back|home|next|exit)\\b))(\\S.*)$")
        private val MONEY = re("^\\d+[.,]\\d{2}(?:\\s*(?:ksh|kes)\\b.*)?$")     // "500.00" is not choice 500
        private val CLOCK = re("^\\d{1,2}:\\d{2}(?:\\s*[ap]\\.?m\\b.*)?$")      // nor "10:30 AM" choice 10
        private val MARKER = Regex("(?:^|(?<=\\s))(\\d{1,2})\\s*[.):]\\s*(?=\\p{L})")

        private fun option(line: String): Option? {
            if (MONEY.matches(line) || CLOCK.matches(line)) return null
            val m = OPTION.find(line) ?: return null
            val label = m.groupValues[2].trim()
            return if (label.any { it.isLetter() }) Option(m.groupValues[1], label) else null
        }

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

        fun read(text: String): Menu {
            val options = ArrayList<Option>()
            val title = ArrayList<String>()
            for (line in tidy(text).lines().flatMap { split(it) }.map { it.trim() }.filter { it.isNotEmpty() }) {
                val choice = option(line)
                if (choice != null) options.add(choice) else title.add(line)
            }
            return Menu(title.joinToString("\n"), options)
        }
    }
}

private val OWN = re("\\bmy (own )?(phone|number|no\\b|line)|\\bself\\b|\\bown (phone|number|line)\\b|\\bfor me\\b|(namba|nambari|simu|laini) yangu")
private val OTHER = re(
    "\\b(other|another|different) (phone|mobile|number|line|no\\b)|\\bfor (another|other|someone|a friend)|" +
        "(namba|nambari|simu|laini) (nyingine|ingine)|\\bmwingine"
)
private val OTHERS = re("^others?$")
private val MORE = re("^(more|next|zaidi|see more|view more)\\b")
private val HOME = re("^(home|main ?menu|mwanzo|menu kuu)\\b")
private val DECISION = re("^(confirm|accept|agree|yes|ok|okay|proceed|continue|ndio|ndiyo|kubali|thibitisha|use fuliza|pay with fuliza)\\b|^(no|hapana)$")
private val PIN_PROMPT = re("\\b(enter|input|type|weka|ingiza)\\b[^\\n]{0,40}\\b(pin|siri)\\b")
private val PIN = re("\\bpin\\b|namba(ri)?( yako)? ya siri")
private val AGAIN = re("confirm|re-?enter|again|thibitisha|tena")
private val REJECTED = re(
    "invalid|incorrect|not valid|si sahihi|sio sahihi|failed|unable|insufficient|declined|" +
        "wrong (number|pin|amount|account|entry|input|till|format|agent|store)"
)
private val PHONE_WORD = re("phone|mobile|simu")
private val FIELDS = listOf(
    "amount|kiasi" to "amount", "store|duka" to "store", "agent|wakala" to "agent", "till" to "till",
    "business|pay ?bill|biashara" to "business", "account|akaunti|meter|reference|member|admission|invoice" to "account"
).map { (words, field) -> re("\\b($words)") to field }
private val SOME_NUMBER = re("\\b(phone|mobile|number|simu|namba|nambari)")

private const val NUMBER = "number"
private const val AMOUNT = "amount"
private const val ACCOUNT = "account number"
private const val STORE = "store number"
private const val MAX_ANSWERS = 14
private const val MAX_PAGES = 3

private class Rule(wanted: String, except: String? = null) {
    private val wanted = re(wanted)
    private val except = except?.let { re(it) }
    fun matches(label: String) = wanted.containsMatchIn(label) && except?.containsMatchIn(label) != true
}

/**
 * Walks M-PESA's menus by the words on each screen, never by their numbers, which Safaricom moves around.
 * It types only what was entered on the Pay screen, only where that detail is asked for, never a PIN, and
 * never a number or amount into a menu. Anything that agrees to something is left to the user.
 */
class UssdSession(val goal: Goal) {
    private val used = HashSet<String>()          // menu choices already taken, per screen
    private val typed = HashMap<String, Int>()    // how often each detail was sent
    private var answers = 0
    private var pages = 0
    private var wentHome = false
    private var searched = false                  // looked past page one for "other number"
    private var forOtherGiven = false             // M-PESA was told the purchase is for the typed number

    fun next(screen: UssdScreen): Step {
        val text = tidy(screen.text)
        if (!screen.hasInput) return closing(text, screen.hasButtons)
        val menu = Menu.read(text)
        if (screen.password || PIN_PROMPT.containsMatchIn(text) || (menu.content.isEmpty() && PIN.containsMatchIn(text))) {
            return pin()
        }
        if (++answers > MAX_ANSWERS) return Step.Problem("M-PESA asked more questions than this should take, so the app stopped.")
        return if (menu.isPrompt) prompt(menu) else navigate(menu)
    }

    /** The user chose [option] in the app. */
    fun picked(option: Option) {
        if (goal.forOther && OTHER.containsMatchIn(option.label)) forOtherGiven = true
    }

    private fun closing(text: String, hasButtons: Boolean): Step = when {
        text.isEmpty() -> Step.Wait
        isProblem(text) -> Step.Problem(text)
        isWaiting(text) || !hasButtons -> Step.Wait
        else -> Step.Done(text)
    }

    private fun needed(): List<String> = when (goal.kind) {
        PayKind.SEND, PayKind.TILL, PayKind.WITHDRAW -> listOf(NUMBER, AMOUNT)
        PayKind.PAYBILL -> listOf(NUMBER, ACCOUNT, AMOUNT)
        PayKind.AIRTIME -> listOf(AMOUNT)
        null -> emptyList()
    }

    private fun pin(): Step {
        // A PIN box before the details went in belongs to something else, such as an earlier unfinished payment.
        needed().firstOrNull { it !in typed }?.let {
            return Step.Problem("M-PESA asked for your PIN before the $it was filled in, so the app stopped.")
        }
        if (goal.forOther && !forOtherGiven) {
            return Step.Warn("M-PESA didn't ask who this is for, so it would go to your own line, not ${goal.number}.")
        }
        return Step.Yours
    }

    private fun take(option: Option): Step {
        if (goal.forOther && OTHER.containsMatchIn(option.label)) forOtherGiven = true
        return Step.Send(option.key, option.label)
    }

    private fun path(): List<Rule> = when (goal.kind) {
        PayKind.SEND -> listOf(
            Rule("(enter|weka).*(phone|mobile|namba)|(phone|mobile) (no\\b|number)|namba ya simu"),
            Rule("any network|mtandao wowote"),
            Rule("send to one|single"),
            Rule("send money|tuma pesa", except = "abroad|global|many|request|other network|pochi|international")
        )
        PayKind.TILL -> listOf(Rule("(enter|weka).*till|\\btill (no\\b|number)"), Rule("buy goods|\\btill\\b|nunua bidhaa"), Rule("lipa"))
        PayKind.PAYBILL -> listOf(
            Rule("(enter|weka).*(business|pay ?bill)|(business|pay ?bill) (no\\b|number)"), Rule("pay ?bill|lipa bili"), Rule("lipa")
        )
        PayKind.AIRTIME -> listOf(
            Rule(if (goal.number.isBlank()) OWN.pattern else OTHER.pattern),
            Rule("(enter|weka).*(phone|mobile)|(phone|mobile) (no\\b|number)"),
            Rule("airtime|muda wa maongezi")
        )
        PayKind.WITHDRAW -> listOf(Rule("from agent|^agent\\b|wakala"), Rule("withdraw|toa pesa", except = "atm"))
        null -> emptyList()
    }

    private fun navigate(menu: Menu): Step {
        if (goal.kind == null) return offer(menu)
        if (menu.content.any { DECISION.containsMatchIn(it.label) }) return Step.Choose(menu.title, menu.content)
        path().forEachIndexed { i, rule ->
            val match = menu.content.firstOrNull { rule.matches(it.label) }
            if (match != null && used.add("${menu.id}|$i")) return take(match)
        }
        // Not here. It may be on the next page, or M-PESA may have opened on some other menu.
        val more = menu.options.firstOrNull { MORE.containsMatchIn(it.label) }
        if (more != null && pages < MAX_PAGES && used.add("${menu.id}|more")) {
            pages++
            return take(more)
        }
        val home = menu.options.firstOrNull { HOME.containsMatchIn(it.label) }
        if (home != null && !wentHome) {
            wentHome = true
            pages = 0
            return take(home)
        }
        return Step.Problem(if (isProblem(menu.title)) menu.title else "M-PESA showed a menu the app doesn't recognise, so it stopped.")
    }

    /** *544#: the user picks the offer; who it is for is answered from the Pay screen. */
    private fun offer(menu: Menu): Step {
        val content = menu.content
        val own = content.firstOrNull { OWN.containsMatchIn(it.label) }
        val other = content.firstOrNull { OTHER.containsMatchIn(it.label) }
            ?: own?.let { content.firstOrNull { o -> OTHERS.matches(o.label) } }
        if (goal.forOther && !forOtherGiven) {
            if (other != null) return take(other).also { forOtherGiven = true }
            if (!searched) {
                // "Buy for other number" often sits a page or two in: look before showing the offers.
                val more = menu.options.firstOrNull { MORE.containsMatchIn(it.label) }
                if (more != null && pages < MAX_PAGES && used.add("${menu.id}|more")) {
                    pages++
                    return take(more)
                }
                searched = true
                val home = menu.options.firstOrNull { HOME.containsMatchIn(it.label) }
                if (pages > 0 && home != null) return take(home)
            }
        }
        if (own != null && other != null) return take(if (goal.forOther) other else own)
        return Step.Choose(menu.title, content, menu.options.filterNot { it in content })
    }

    private fun prompt(menu: Menu): Step {
        val asked = menu.title
        if (REJECTED.containsMatchIn(asked)) return Step.Problem(asked)
        val field = field(asked)
        val value = field?.let { valueFor(it, asked) }
        if (field == null || value == null) return cannotAnswer(field, asked)
        val name = when (field) { "amount" -> AMOUNT; "account" -> ACCOUNT; "store" -> STORE; else -> NUMBER }
        val times = typed[name] ?: 0
        // Asked twice only to confirm; a third time, or an unexplained repeat, means it was not accepted.
        if (times >= 2 || (times == 1 && !AGAIN.containsMatchIn(asked))) {
            return Step.Problem("M-PESA asked for the $name again. Check it and try again.")
        }
        typed[name] = times + 1
        if (name == NUMBER && goal.forOther) forOtherGiven = true
        return Step.Send(value, name)
    }

    private fun cannotAnswer(field: String?, asked: String): Step {
        // With every detail in, this is M-PESA's own check (a name to confirm, say): the user's to answer.
        if (goal.kind != null && needed().all { it in typed }) return Step.Yours
        return when {
            field == "store" && goal.kind == PayKind.WITHDRAW ->
                Step.Problem("M-PESA asked for the agent's store number. Add it and try again.")
            field == "number" && goal.number.isBlank() -> Step.Problem("M-PESA asked for a phone number. Type it in and try again.")
            // Offers have no amount box: that question is answered in Safaricom's own prompt.
            field == "amount" && goal.amount.isBlank() && goal.kind != null ->
                Step.Problem("M-PESA asked for an amount. Type it in and try again.")
            goal.kind == null && (!goal.forOther || forOtherGiven) -> Step.Yours
            else -> Step.Problem("M-PESA asked something the app can't answer: “$asked”")
        }
    }

    /** Which detail a screen asks for: the first specific word after "enter", else some phone-like number. */
    private fun field(asked: String): String? {
        val lower = asked.lowercase()
        val wanted = lower.substring(ASKING.find(lower)?.range?.first ?: 0)
        return FIELDS.mapNotNull { (word, field) -> word.find(wanted)?.let { it.range.first to field } }
            .minByOrNull { it.first }?.second
            ?: if (SOME_NUMBER.containsMatchIn(wanted)) "number" else null
    }

    private fun valueFor(field: String, asked: String): String? = when (field) {
        "amount" -> goal.amount
        "account" -> goal.account.takeIf { goal.kind == PayKind.PAYBILL }
        "business" -> goal.number.takeIf { goal.kind == PayKind.PAYBILL || goal.kind == PayKind.TILL }
        "till" -> goal.number.takeIf { goal.kind == PayKind.TILL }
        "agent" -> goal.number.takeIf { goal.kind == PayKind.WITHDRAW }
        "store" -> goal.store.takeIf { goal.kind == PayKind.WITHDRAW }
        // "Enter number" without saying whose: the till, paybill or agent number, if that hasn't gone in yet.
        else -> goal.number.takeIf {
            goal.kind == null || goal.kind == PayKind.SEND || goal.kind == PayKind.AIRTIME ||
                (NUMBER !in typed && !PHONE_WORD.containsMatchIn(asked))
        }
    }?.takeIf { it.isNotBlank() }
}

private val PHONE_IN_TEXT = Regex("(?<!\\d)(\\+?254|0)\\d{9}(?!\\d)")
private val AFTER_ACCOUNT = re("\\b(account|acc\\.?|a/c|akaunti)([ \\t]*(?:no\\.?|number)?[ \\t]*:?[ \\t]*)([\\w/\\-]*\\d[\\w/\\-]*)")
private val NAME_BEFORE_PHONE = Regex("\\b((?i:to|from|kwa))[ \\t]+([\\p{L}'’.\\-]+(?:[ \\t]+[\\p{L}'’.\\-]+)*?)(?=[ \\t]+07xxxxxxxx)")
private val CAPITALS = Regex("\\b((?i:to|from|kwa|for))[ \\t]+(?!M-PESA\\b|KSH\\b|NAME\\b)(\\p{Lu}[\\p{Lu}'’.\\-]+(?:[ \\t]+\\p{Lu}[\\p{Lu}'’.\\-]*)*)")
private val LONG_NUMBER = Regex("(?<![\\d,.])\\d{5,}(?![\\d,.])")

/** Hides phone numbers, account numbers, till and agent numbers and names in the log that can be shared. */
fun mask(text: String): String = text.replace(PHONE_IN_TEXT, "07xxxxxxxx").replace(AFTER_ACCOUNT, "$1$2####")
    .replace(NAME_BEFORE_PHONE, "$1 NAME").replace(CAPITALS, "$1 NAME").replace(LONG_NUMBER, "#####")
