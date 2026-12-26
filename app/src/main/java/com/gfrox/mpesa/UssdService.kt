package com.gfrox.mpesa

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/** The one payment or offer search in progress, if any. Phone dialogs are only touched while this is set. */
object Ussd {
    private var session: UssdSession? = null
    @Volatile private var touched = 0L
    @Volatile private var started = 0L
    var heading = ""
        private set

    /** The session, unless nothing has happened for a minute: a stale one must never fill in a later dial. */
    fun live(): UssdSession? = session?.takeIf { SystemClock.elapsedRealtime() - touched < 60_000 }
    fun touch() { touched = SystemClock.elapsedRealtime() }
    fun end() { session = null }

    /** A payment was started in the last five minutes, so its confirmation may still be on the way. */
    fun busy(): Boolean = started > 0 && SystemClock.elapsedRealtime() - started < 5 * 60_000

    fun isOn(ctx: Context): Boolean {
        val me = ComponentName(ctx, UssdService::class.java)
        val on = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        return on.split(':').any { ComponentName.unflattenFromString(it) == me }
    }

    /** Dials [code] and lets the service fill in what it recognises. Needs CALL_PHONE and the service on. */
    fun start(ctx: Context, code: String, goal: Goal, title: String) {
        session = UssdSession(goal)
        heading = title
        started = SystemClock.elapsedRealtime()
        touch()
        UssdService.instance?.began()
        ctx.startActivity(Intent(Intent.ACTION_CALL, Uri.parse("tel:" + Uri.encode(code))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

/** Fills in M-PESA's USSD dialogs for a payment started in the app. The PIN is always typed by you. */
class UssdService : AccessibilityService() {
    private val main = Handler(Looper.getMainLooper())
    private var cover: Cover? = null
    private var seen = ""
    private val read = Runnable { look() }
    private val giveUp = Runnable { handBack("M-PESA is taking too long. Finish or cancel on this screen.") }

    override fun onServiceConnected() { instance = this }

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        close()
        return super.onUnbind(intent)
    }

    override fun onInterrupt() {}

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (Ussd.live() == null) return
        main.removeCallbacks(read)
        main.postDelayed(read, 60)
    }

    fun began() {
        seen = ""
        main.removeCallbacks(giveUp)
        main.postDelayed(giveUp, 30_000)
    }

    private class Dialog {
        val texts = ArrayList<String>()
        var input: AccessibilityNodeInfo? = null
        var send: AccessibilityNodeInfo? = null
        var cancel: AccessibilityNodeInfo? = null
        var buttons = 0
    }

    private fun dialog(): Dialog? {
        val root = windows.filter { it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }
            .mapNotNull { it.root }
            .firstOrNull { it.packageName?.toString() in PHONE_APPS } ?: return null
        return Dialog().also { collect(root, it) }
    }

    private fun collect(node: AccessibilityNodeInfo, into: Dialog) {
        val type = node.className?.toString().orEmpty()
        val id = node.viewIdResourceName.orEmpty()
        val text = node.text?.toString()?.trim().orEmpty()
        when {
            type.endsWith("EditText") -> into.input = node
            type.endsWith("Button") -> {
                into.buttons++
                if (id.endsWith("button1") || text.equals("send", true) || text.equals("ok", true)) into.send = node
                else if (id.endsWith("button2") || text.equals("cancel", true)) into.cancel = node
            }
            text.isNotEmpty() -> into.texts.add(text)
        }
        for (i in 0 until node.childCount) node.getChild(i)?.let { collect(it, into) }
    }

    private fun reply(d: Dialog, value: String): Boolean {
        val input = d.input ?: return false
        val send = d.send ?: return false
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value) }
        return input.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) &&
            send.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    private fun look() {
        val session = Ussd.live() ?: return close()
        val d = dialog() ?: return
        val screen = UssdScreen(d.texts.joinToString("\n"), d.input != null, d.input?.isPassword == true, d.buttons > 0)
        if (screen.text.isEmpty()) return
        val signature = "${screen.hasInput}|${screen.text}"
        if (signature == seen) return
        seen = signature
        Ussd.touch()
        main.removeCallbacks(giveUp)
        main.postDelayed(giveUp, 30_000)

        val step = session.next(screen)
        Log.i(   // the step only, never what is on screen
            "gfrox", "ussd " + when (step) {
                is Step.Send -> "send"
                is Step.Choose -> "choose"
                Step.Wait -> "wait"
                Step.Yours -> "yours"
                is Step.Finished -> "finished"
            }
        )
        when (step) {
            is Step.Send -> {
                cover().busy()
                if (!reply(d, step.reply)) handBack("Couldn't fill this in. Please continue here.")
            }
            is Step.Choose -> cover().choose(step.title, step.options) { option ->
                cover().busy()
                Ussd.touch()
                main.removeCallbacks(giveUp)
                main.postDelayed(giveUp, 30_000)
                val fresh = dialog()
                if (fresh == null || !reply(fresh, option.key)) handBack("Please continue on this screen.")
            }
            Step.Wait -> cover().busy()
            Step.Yours, is Step.Finished -> handBack(null)
        }
    }

    /** Uncovers Safaricom's own dialog and stops touching it. */
    private fun handBack(message: String?) {
        Ussd.end()
        close()
        if (message != null) Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private fun close() {
        main.removeCallbacks(giveUp)
        main.removeCallbacks(read)
        cover?.remove()
        cover = null
    }

    private fun cover(): Cover = cover ?: Cover(this, Ussd.heading) {
        dialog()?.cancel?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        handBack(null)
    }.also { cover = it }

    companion object {
        @Volatile var instance: UssdService? = null
        private val PHONE_APPS = setOf("com.android.phone")
    }
}

/** A full page over the USSD dialogs while they are filled in; it also lists menu choices to tap. */
private class Cover(private val ctx: Context, title: String, onCancel: () -> Unit) {
    private val windows = ctx.getSystemService(WindowManager::class.java)
    private val dark = ctx.getSharedPreferences("ui", Context.MODE_PRIVATE).getInt("theme", 0).let {
        val night = ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        it == 2 || (it == 0 && night == Configuration.UI_MODE_NIGHT_YES)
    }
    private val ink = if (dark) Color.WHITE else Color.BLACK
    private val paper = if (dark) Color.BLACK else Color.WHITE
    private val body = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val page = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(paper)
        setPadding(dp(24), dp(56), dp(24), dp(40))
    }

    init {
        page.addView(label(title, 22f).apply { paint.isFakeBoldText = true })
        page.addView(ScrollView(ctx).apply { addView(body) }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        page.addView(button("Cancel") { onCancel() })
        windows.addView(
            page,
            WindowManager.LayoutParams(
                MATCH_PARENT, MATCH_PARENT, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.OPAQUE
            )
        )
        busy()
    }

    private fun dp(v: Int) = (v * ctx.resources.displayMetrics.density).toInt()

    private fun label(value: String, size: Float) = TextView(ctx).apply {
        text = value
        textSize = size
        setTextColor(ink)
    }

    private fun button(value: String, onClick: () -> Unit) = label(value, 16f).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(18), dp(15), dp(18), dp(15))
        background = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setStroke(dp(1), ink) }
        setOnClickListener { onClick() }
    }

    private fun spaced(top: Int) = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(top) }

    fun busy() {
        body.removeAllViews()
        val spinner = ProgressBar(ctx).apply { indeterminateTintList = ColorStateList.valueOf(ink) }
        body.addView(spinner, LinearLayout.LayoutParams(dp(48), dp(48)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(120) })
        body.addView(label("Talking to M-PESA", 15f).apply { gravity = Gravity.CENTER }, spaced(16))
    }

    fun choose(title: String, options: List<Option>, onPick: (Option) -> Unit) {
        body.removeAllViews()
        if (title.isNotEmpty()) body.addView(label(title, 16f), spaced(16))
        options.forEach { option -> body.addView(button(option.label) { onPick(option) }, spaced(10)) }
    }

    fun remove() {
        runCatching { windows.removeView(page) }
    }
}
