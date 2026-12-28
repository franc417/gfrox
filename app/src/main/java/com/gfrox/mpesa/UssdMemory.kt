package com.gfrox.mpesa

import android.content.Context

/** What M-PESA showed last time, kept on the phone to share if something goes wrong. Numbers and names are hidden. */
object UssdMemory {
    private fun logs(ctx: Context) = ctx.getSharedPreferences("ussd_log", Context.MODE_PRIVATE)

    fun begin(ctx: Context, what: String) {
        logs(ctx).edit().putString("log", what + "\n").apply()
        // What the last version "learned" is not trusted: one lesson typed amounts into the main menu.
        ctx.deleteSharedPreferences("ussd_learned")
    }

    fun record(ctx: Context, screen: String, action: String) {
        val entry = "\n" + mask(screen).trim() + "\n-> " + mask(action) + "\n"
        logs(ctx).edit().putString("log", (log(ctx) + entry).takeLast(6000)).apply()
    }

    fun log(ctx: Context): String = logs(ctx).getString("log", "").orEmpty()
}
