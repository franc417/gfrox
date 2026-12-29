package com.gfrox.mpesa

import android.accessibilityservice.AccessibilityButtonController
import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.Toast

/** The payment or offer search in progress, if any. Phone dialogs are only touched while there is one. */
object Ussd {
    enum class Phase {
        IDLE,
        /** Filling in M-PESA's menus behind the cover. */
        WALKING,
        /** Safaricom's PIN prompt is yours; only its closing message is brought into the app. */
        AFTER_PIN,
        /** After a problem: anything that turns up late from the abandoned session is cancelled. */
        SWEEP
    }

    class Request(val code: String, val goal: Goal, val summary: Summary)

    var phase = Phase.IDLE
        private set
    var since = 0L
        private set
    var session: UssdSession? = null
        private set
    var request: Request? = null
        private set
    @Volatile private var started = 0L

    /** Set when the app sends you to switch the service on, so it can bring you back. */
    @Volatile var returnUntil = 0L

    private fun now() = SystemClock.elapsedRealtime()

    fun move(to: Phase) {
        phase = to
        since = now()
        if (to != Phase.WALKING) session = null
    }

    /** A payment was started in the last few minutes: not the moment to install an update. */
    fun busy(): Boolean = started > 0 && now() - started < 5 * 60_000

    fun isOn(ctx: Context): Boolean {
        val on = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
        return on.split(':').any { it.startsWith("${ctx.packageName}/") && it.endsWith("UssdService") }
    }

    fun start(ctx: Context, code: String, goal: Goal, summary: Summary) {
        request = Request(code, goal, summary)
        session = UssdSession(goal)
        phase = Phase.WALKING
        since = now()
        started = now()
        UssdMemory.begin(ctx, goal.kind?.name ?: "OFFERS")
        UssdService.instance?.began()
        ctx.startActivity(Intent(Intent.ACTION_CALL, Uri.parse("tel:" + Uri.encode(code))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

/**
 * Fills in M-PESA's USSD dialogs for a payment started in the app, behind a cover, and steps aside at the PIN.
 * It reads only the phone app's dialogs, and only while a payment is in progress.
 */
class UssdService : AccessibilityService() {
    private val main = Handler(Looper.getMainLooper())
    private var cover: Cover? = null
    private var seen = ""
    private val read = Runnable { look() }
    private val stall = Runnable { stalled() }
    private val again = Runnable { dialAgain() }
    private val sweeper = object : Runnable {
        override fun run() {
            if (Ussd.phase != Ussd.Phase.SWEEP) return
            look()
            main.postDelayed(this, SWEEP_EVERY)
        }
    }

    /** The floating or navigation-bar accessibility button, if you gave it to this app, opens the app. */
    private val button = object : AccessibilityButtonController.AccessibilityButtonCallback() {
        override fun onClicked(controller: AccessibilityButtonController) {
            openApp(false)
        }
    }

    private val actions = CoverActions(
        pick = { choose(it) },
        proceed = { hand() },
        cancel = { leave(goHome = false) },
        retry = { retry() },
        home = { leave(goHome = true) }
    )

    override fun onServiceConnected() {
        instance = this
        accessibilityButtonController.registerAccessibilityButtonCallback(button)
        if (SystemClock.elapsedRealtime() >= Ussd.returnUntil) return
        Ussd.returnUntil = 0
        openApp(false)
        Toast.makeText(this, "Payments are on. Tap Pay to continue.", Toast.LENGTH_LONG).show()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        accessibilityButtonController.unregisterAccessibilityButtonCallback(button)
        instance = null
        main.removeCallbacks(again)
        main.removeCallbacks(sweeper)
        close()
        Ussd.move(Ussd.Phase.IDLE)
        return super.onUnbind(intent)
    }

    override fun onInterrupt() = Unit

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (Ussd.phase == Ussd.Phase.IDLE) return
        main.removeCallbacks(read)
        main.postDelayed(read, 80)
    }

    /** A payment was just started. */
    fun began() {
        seen = ""
        main.removeCallbacks(stall)
        main.postDelayed(stall, START_WAIT)
    }

    private fun age() = SystemClock.elapsedRealtime() - Ussd.since

    private fun look() {
        when (Ussd.phase) {
            Ussd.Phase.IDLE -> Unit
            Ussd.Phase.WALKING -> walk()
            Ussd.Phase.AFTER_PIN -> if (age() > AFTER_PIN_WAIT) Ussd.move(Ussd.Phase.IDLE) else closing()
            Ussd.Phase.SWEEP -> if (age() > SWEEP_WAIT) Ussd.move(Ussd.Phase.IDLE) else sweep()
        }
    }

    private fun walk() {
        val session = Ussd.session ?: return
        val dialog = dialog() ?: return
        val screen = dialog.screen()
        if (screen.text.isEmpty()) return
        val signature = "${screen.hasInput}|${screen.text}"
        if (signature == seen) return
        seen = signature
        main.removeCallbacks(stall)

        val step = session.next(screen)
        record(screen, step)
        when (step) {
            is Step.Send -> {
                show(CoverState.Working)
                if (dialog.type(step.reply)) main.postDelayed(stall, STEP_WAIT) else fail("The app couldn't fill in M-PESA's screen.")
            }
            Step.Wait -> {
                show(CoverState.Working)
                main.postDelayed(stall, STEP_WAIT)
            }
            is Step.Choose -> show(CoverState.Choose(step.title, step.options, step.extras))
            is Step.Warn -> show(CoverState.Warn(step.message))
            Step.Yours -> hand()
            // A closing message with two buttons is a question: leave it to you.
            is Step.Done -> if (dialog.buttons > 1) hand() else finish(dialog, step.message)
            is Step.Problem -> fail(step.message)
        }
    }

    private fun stalled() {
        if (Ussd.phase != Ussd.Phase.WALKING) return
        // No dialog ever came: a cancelled SIM picker, say. Nothing to report unless the screen is covered.
        if (cover == null) Ussd.move(Ussd.Phase.IDLE) else fail("M-PESA took too long to answer.")
    }

    /** Safaricom's own dialog is yours from here: the PIN, or a last check. */
    private fun hand() {
        close()
        Ussd.move(Ussd.Phase.AFTER_PIN)
    }

    private fun finish(dialog: Dialog, message: String) {
        dialog.dismiss()
        show(CoverState.Result("M-PESA says", message, problem = false, retry = false))
        Ussd.move(Ussd.Phase.IDLE)
    }

    /** Ends the attempt, closes M-PESA's dialog and says why, with a way back. */
    private fun fail(message: String) {
        main.removeCallbacks(stall)
        val dialog = dialog()
        if (dialog != null && !dialog.screen().hasInput && dialog.buttons > 1) return hand()
        dialog?.dismiss()
        val paying = Ussd.request?.goal?.kind != null
        show(CoverState.Result(if (paying) "Not paid" else "That didn't work", message, problem = true, retry = true))
        startSweep()
    }

    /** Watches for anything late from an abandoned session, without waiting for the phone to say it appeared. */
    private fun startSweep() {
        Ussd.move(Ussd.Phase.SWEEP)
        main.removeCallbacks(sweeper)
        main.postDelayed(sweeper, SWEEP_EVERY)
    }

    /** After the PIN: bring M-PESA's closing message into the app. Questions are left alone. */
    private fun closing() {
        val dialog = dialog() ?: return
        val screen = dialog.screen()
        if (screen.hasInput || dialog.buttons != 1 || screen.text.isEmpty() || isWaiting(screen.text)) return
        val problem = isProblem(screen.text)
        record(screen, null)
        dialog.dismiss()
        // No "try again" here: the PIN went in, so a second attempt could pay twice.
        val message = if (problem) "${screen.text}\n\nCheck for an M-PESA message before paying again." else screen.text
        show(CoverState.Result(if (problem) "M-PESA reported a problem" else "M-PESA says", message, problem, retry = false))
        if (problem) startSweep() else Ussd.move(Ussd.Phase.IDLE)
    }

    /** A menu or PIN box that turns up late from an abandoned attempt is cancelled, while you're in the app. */
    private fun sweep() {
        if (cover == null && !Repo.visible) return   // gone elsewhere: that may be your own dialling
        val dialog = dialog() ?: return
        val screen = dialog.screen()
        if (screen.hasInput || (dialog.buttons == 1 && isProblem(screen.text))) dialog.dismiss()
    }

    private fun choose(option: Option) {
        val session = Ussd.session ?: return
        session.picked(option)
        UssdMemory.record(this, "", "you chose ${option.label}")
        show(CoverState.Working)
        val dialog = dialog()
        if (dialog != null && dialog.type(option.key)) main.postDelayed(stall, STEP_WAIT)
        else fail("M-PESA closed the menu before your choice reached it.")
    }

    private fun retry() {
        dialog()?.dismiss()
        show(CoverState.Working)
        Ussd.move(Ussd.Phase.IDLE)
        main.postDelayed(again, REDIAL_DELAY)
    }

    private fun dialAgain() {
        val request = Ussd.request ?: return
        runCatching { Ussd.start(this, request.code, request.goal, request.summary) }
            .onFailure { fail("The phone wouldn't dial. Try again from the app.") }
    }

    /** Cancel or Home on the cover. */
    private fun leave(goHome: Boolean) {
        main.removeCallbacks(again)
        val walking = Ussd.phase == Ussd.Phase.WALKING
        if (walking) dialog()?.dismiss()
        close()
        if (walking) startSweep()
        if (goHome) openApp(true)
    }

    private fun show(state: CoverState) {
        val summary = Ussd.request?.summary ?: return
        (cover ?: Cover(this, actions).also { cover = it }).show(summary, state)
    }

    private fun close() {
        main.removeCallbacks(stall)
        main.removeCallbacks(read)
        cover?.remove()
        cover = null
    }

    private fun openApp(home: Boolean) {
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(MainActivity.EXTRA_HOME, home)
        )
    }

    private fun record(screen: UssdScreen, step: Step?) {
        val action = when (step) {
            null -> "closing message"
            is Step.Send -> "filled in: ${step.what}"
            is Step.Choose -> "asked you to choose"
            is Step.Warn -> "warned that it isn't for the typed number"
            Step.Wait -> return
            Step.Yours -> "left to you"
            is Step.Done -> "finished"
            is Step.Problem -> "stopped: ${step.message}"
        }
        Log.i("gfrox", "ussd ${mask(action)}")
        UssdMemory.record(this, screen.text, action)
    }

    private class Dialog {
        val texts = ArrayList<String>()
        var input: AccessibilityNodeInfo? = null
        var send: AccessibilityNodeInfo? = null
        var cancel: AccessibilityNodeInfo? = null
        var buttons = 0

        fun screen() = UssdScreen(texts.joinToString("\n"), input != null, input?.isPassword == true, buttons > 0)

        fun type(value: String): Boolean {
            val box = input ?: return false
            val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value) }
            return box.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) &&
                send?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
        }

        /** Cancel on a question, never Send; OK on a message. */
        fun dismiss() {
            val target = if (input != null) cancel else send ?: cancel
            target?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }
    }

    private fun dialog(): Dialog? {
        val roots = windows.filter { it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }
            .mapNotNull { it.root }
            .ifEmpty { listOfNotNull(rootInActiveWindow) }
        val root = roots.firstOrNull { it.packageName?.toString() in PHONE_APPS } ?: return null
        return Dialog().also { collect(root, it, 0) }
    }

    private fun collect(node: AccessibilityNodeInfo, into: Dialog, depth: Int) {
        if (depth > 12) return
        val type = node.className?.toString().orEmpty()
        val text = node.text?.toString()?.trim().orEmpty()
        val word = text.lowercase()
        when {
            type.endsWith("EditText") || node.isEditable -> into.input = node
            type.endsWith("Button") || (node.isClickable && word in BUTTON_WORDS) -> {
                into.buttons++
                val id = node.viewIdResourceName.orEmpty()
                if (id.endsWith("button2") || word in CANCEL_WORDS) into.cancel = node
                else if (id.endsWith("button1") || word in SEND_WORDS) into.send = node
            }
            text.isNotEmpty() -> into.texts.add(text)
        }
        for (i in 0 until node.childCount) node.getChild(i)?.let { collect(it, into, depth + 1) }
    }

    companion object {
        var instance: UssdService? = null
            private set
        private const val START_WAIT = 45_000L
        private const val STEP_WAIT = 35_000L
        private const val AFTER_PIN_WAIT = 150_000L
        private const val SWEEP_WAIT = 60_000L
        private const val SWEEP_EVERY = 1_000L
        private const val REDIAL_DELAY = 1_500L
        private val PHONE_APPS = setOf("com.android.phone")
        private val SEND_WORDS = setOf("send", "ok", "reply", "tuma", "jibu", "sawa")
        private val CANCEL_WORDS = setOf("cancel", "ghairi", "close", "dismiss", "funga")
        private val BUTTON_WORDS = SEND_WORDS + CANCEL_WORDS
    }
}
