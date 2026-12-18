package com.gfrox.mpesa

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Telephony
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.Locale

fun fmtMoney(v: Double): String = String.format(Locale.US, "%,.2f", v)

/** In-process "something arrived" signal so the open screen refreshes instantly. */
object TxBus {
    val ticks = MutableStateFlow(0L)
    fun ping() { ticks.value = System.nanoTime() }
}

object Notifier {
    private const val CH = "mpesa_live"

    fun ensureChannel(ctx: Context) {
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CH, "Live M-PESA updates", NotificationManager.IMPORTANCE_HIGH))
        }
    }

    fun show(ctx: Context, tx: Tx, genuineSender: Boolean) {
        ensureChannel(ctx)
        if (Build.VERSION.SDK_INT >= 33 &&
            ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return

        val who = listOf(tx.name, if (tx.account.isNotEmpty()) "acct ${tx.account}" else tx.number)
            .filter { it.isNotBlank() }.joinToString(" · ")
        val title = when {
            !genuineSender -> "⚠ Suspicious M-PESA message from '${tx.sender}'"
            tx.kind == Kind.RECEIVED -> "Received KES ${fmtMoney(tx.amount)}"
            else -> "Sent KES ${fmtMoney(tx.amount)}"
        }
        val text = buildString {
            append(tx.type.label)
            if (who.isNotEmpty()) append(" · ").append(who)
            append("\n").append(tx.code)
            tx.balance?.let { append(" · Balance KES ").append(fmtMoney(it)) }
        }
        val pi = PendingIntent.getActivity(
            ctx, 0,
            Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = NotificationCompat.Builder(ctx, CH)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle(title)
            .setContentText(text.replace("\n", " · "))
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
        NotificationManagerCompat.from(ctx).notify(tx.code.hashCode(), n)
    }
}

/** Fires only for SMS that really came over the mobile network (system broadcast). */
class SmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val msgs = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return
        if (msgs.isEmpty()) return
        val first = msgs[0]
        val sender = first.originatingAddress ?: ""
        val body = msgs.joinToString("") { it.messageBody ?: "" }
        val now = System.currentTimeMillis()

        // Keyword detection: an M-PESA confirmation has a 10-char code, "Confirmed" and a Ksh amount.
        val tx = MpesaParser.parse(body, now, sender) ?: return
        if (Verifier.norm(sender) == "JUMBE") return

        Ledger.record(
            context, tx.code, sender, body,
            first.timestampMillis, now, first.serviceCenterAddress ?: "", first.protocolIdentifier
        )
        Notifier.show(context, tx, Verifier.isGenuine(sender))
        TxBus.ping()
    }
}
