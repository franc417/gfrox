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
import android.os.Handler
import android.os.Looper
import android.provider.Telephony
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import java.util.Locale

fun fmtMoney(v: Double): String = String.format(Locale.US, "%,.2f", v)

object Notifier {
    private const val CHANNEL = "mpesa_live"

    fun ensureChannel(ctx: Context) {
        ctx.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Live M-PESA updates", NotificationManager.IMPORTANCE_HIGH)
        )
    }

    fun note(ctx: Context, title: String, text: String, open: PendingIntent? = null) {
        ctx.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("updates", "App updates", NotificationManager.IMPORTANCE_DEFAULT)
        )
        if (Build.VERSION.SDK_INT >= 33 &&
            ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val tap = open ?: PendingIntent.getActivity(
            ctx, 2, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE
        )
        NotificationManagerCompat.from(ctx).notify(
            7, NotificationCompat.Builder(ctx, "updates").setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(title).setContentText(text).setContentIntent(tap).setAutoCancel(true).build()
        )
    }

    fun show(ctx: Context, tx: Tx) {
        ensureChannel(ctx)
        if (Build.VERSION.SDK_INT >= 33 &&
            ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val who = listOf(tx.name, if (tx.account.isNotEmpty()) "account ${tx.account}" else tx.number)
            .filter { it.isNotBlank() }.joinToString(", ")
        val title = when {
            !Verifier.isGenuine(tx.sender) -> "Suspicious M-PESA message from ${tx.sender}"
            tx.kind == Kind.RECEIVED -> "Received KSh ${fmtMoney(tx.amount)}"
            else -> "Sent KSh ${fmtMoney(tx.amount)}"
        }
        val text = buildString {
            append(tx.type.label)
            if (who.isNotEmpty()) append(": ").append(who)
            append('\n').append(tx.code)
            tx.balance?.let { append(", balance KSh ").append(fmtMoney(it)) }
        }
        val open = PendingIntent.getActivity(
            ctx, 0,
            Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notification = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text.replace('\n', ' '))
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
        NotificationManagerCompat.from(ctx).notify(tx.code.hashCode(), notification)
    }
}

/** Fires only for SMS that really came over the mobile network (system broadcast). */
class SmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val parts = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return
        if (parts.isEmpty()) return
        val first = parts[0]
        val sender = first.originatingAddress ?: ""
        val body = parts.joinToString("") { it.messageBody ?: "" }
        val now = System.currentTimeMillis()

        val tx = MpesaParser.parse(body, now, sender) ?: return
        if (Verifier.norm(sender) == "JUMBE") return

        Store.record(
            context,
            Witness(tx.code + ":" + tx.hash, tx.code, sender, body, first.timestampMillis, now,
                first.serviceCenterAddress ?: "", first.protocolIdentifier)
        )
        if (tx.type != TxType.UNKNOWN) Notifier.show(context, tx)   // nothing to announce but a balance
        if (Verifier.isGenuine(sender)) Payees.learn(context, tx)
        if (Repo.visible) {
            val app = context.applicationContext
            Repo.refresh(app)
            // The inbox row can land a moment after the broadcast.
            Handler(Looper.getMainLooper()).postDelayed({ Repo.refresh(app) }, 1500)
        }
    }
}
