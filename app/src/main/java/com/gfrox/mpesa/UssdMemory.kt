package com.gfrox.mpesa

import android.content.Context

/** The screens M-PESA showed last time (to share if something goes wrong) and the choices you taught Pay. */
object UssdMemory {
    private fun logs(ctx: Context) = ctx.getSharedPreferences("ussd_log", Context.MODE_PRIVATE)
    private fun lessons(ctx: Context) = ctx.getSharedPreferences("ussd_learned", Context.MODE_PRIVATE)

    fun learned(ctx: Context): Map<String, String> =
        lessons(ctx).all.mapNotNull { (k, v) -> (v as? String)?.let { k to it } }.toMap()

    fun learn(ctx: Context, key: String, value: String) = lessons(ctx).edit().putString(key, value).apply()
    fun forget(ctx: Context) = lessons(ctx).edit().clear().apply()

    fun begin(ctx: Context, title: String) = logs(ctx).edit().putString("log", mask(title) + "\n").apply()

    fun record(ctx: Context, screen: String, action: String) {
        val log = log(ctx)
        if (log.length > 8000) return
        val shown = if (screen.isEmpty()) "" else "\n" + mask(screen)
        logs(ctx).edit().putString("log", log + shown + "\n-> " + mask(action) + "\n").apply()
    }

    fun log(ctx: Context): String = logs(ctx).getString("log", "").orEmpty()
}
