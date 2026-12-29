package com.gfrox.mpesa

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ReceiptLong
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.LocalAtm
import androidx.compose.material.icons.rounded.SimCard
import androidx.compose.material.icons.rounded.Storefront
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

/** Accessibility settings, scrolled to this app's switch and highlighting it where the phone supports that. */
private fun openAccessibility(ctx: Context) {
    val me = ComponentName(ctx, UssdService::class.java).flattenToString()
    ctx.startActivity(
        Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            .putExtra(":settings:fragment_args_key", me)
            .putExtra(":settings:show_fragment_args", Bundle().apply { putString(":settings:fragment_args_key", me) })
    )
}

private fun openAppInfo(ctx: Context) {
    ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}")))
}

private fun iconOf(kind: PayKind) = when (kind) {
    PayKind.SEND -> Icons.AutoMirrored.Rounded.Send
    PayKind.TILL -> Icons.Rounded.Storefront
    PayKind.PAYBILL -> Icons.AutoMirrored.Rounded.ReceiptLong
    PayKind.AIRTIME -> Icons.Rounded.SimCard
    PayKind.WITHDRAW -> Icons.Rounded.LocalAtm
}

/** "0712 345 678", easier to check at a glance. */
private fun spaced(phone: String) =
    if (phone.length == 10) "${phone.take(4)} ${phone.substring(4, 7)} ${phone.drop(7)}" else phone

private fun shillings(amount: Int) = "KSh " + String.format(Locale.US, "%,d", amount)

private const val PIN_NEXT = "Your PIN prompt comes next. Only you type it."

private fun summaryOf(kind: PayKind, number: String, account: String, store: String, amount: Int) = when (kind) {
    PayKind.SEND -> Summary("Sending", shillings(amount), "to ${spaced(number)}", PIN_NEXT)
    PayKind.TILL -> Summary("Paying", shillings(amount), "to till $number", PIN_NEXT)
    PayKind.PAYBILL -> Summary("Paying", shillings(amount), "to paybill $number, account $account", PIN_NEXT)
    PayKind.AIRTIME -> Summary("Buying airtime", shillings(amount), if (number.isEmpty()) "for your line" else "for ${spaced(number)}", PIN_NEXT)
    PayKind.WITHDRAW -> Summary("Withdrawing", shillings(amount), "at agent $number, store $store", PIN_NEXT)
}

@Composable
fun PayScreen(snap: Snapshot) {
    val ctx = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val muted = colors.onSurfaceVariant
    var kind by rememberSaveable { mutableStateOf(PayKind.SEND) }
    var number by rememberSaveable { mutableStateOf("") }
    var account by rememberSaveable { mutableStateOf("") }
    var store by rememberSaveable { mutableStateOf("") }
    var amount by rememberSaveable { mutableStateOf("") }
    val resumes = rememberResumes()
    val screens = remember(resumes, snap) { UssdMemory.log(ctx) }
    val suggestions = remember(kind, snap, resumes) { Payees.suggestions(ctx, kind, snap.txs) }

    var askService by remember { mutableStateOf<Pair<String, String>?>(null) }   // code to dial by hand, number to copy
    var sharing by remember { mutableStateOf<Pair<Int, String>?>(null) }          // airtime share waiting for a yes
    var waiting by remember { mutableStateOf<(() -> Unit)?>(null) }
    val callPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) waiting?.invoke()
        waiting = null
    }

    fun run(code: String, goal: Goal, summary: Summary, copy: String) {
        val go = { if (Ussd.isOn(ctx)) Ussd.start(ctx, code, goal, summary) else askService = code to copy }
        if (ctx.checkSelfPermission(Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED) go()
        else {
            waiting = go
            callPermission.launch(Manifest.permission.CALL_PHONE)
        }
    }

    val phone = kind == PayKind.SEND || kind == PayKind.AIRTIME
    val target: String? = when (kind) {
        PayKind.SEND -> Dial.phone(number)
        PayKind.AIRTIME -> if (number.isBlank()) "" else Dial.phone(number)
        else -> Dial.shortcode(number)
    }
    val value = amount.toIntOrNull()?.takeIf { it > 0 }
    val storeNumber = Dial.shortcode(store)
    val ready = target != null && value != null && (kind != PayKind.PAYBILL || account.isNotBlank()) &&
        (kind != PayKind.WITHDRAW || storeNumber != null)
    val wrong = when {
        target != null -> null
        phone && number.count { it.isDigit() } >= 10 -> "That isn't a Kenyan mobile number"
        !phone && (number.length > 8 || number.any { !it.isDigit() }) -> "Digits only, 4 to 8 of them"
        else -> null
    }
    val (numberLabel, hint) = when (kind) {
        PayKind.SEND -> "Phone number" to "07XX XXX XXX"
        PayKind.TILL -> "Till number" to "Buy Goods till"
        PayKind.PAYBILL -> "Paybill number" to "Business number"
        PayKind.AIRTIME -> "Phone number" to "Empty for your line"
        PayKind.WITHDRAW -> "Agent number" to "From the agent"
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).imePadding().padding(horizontal = 16.dp)) {
        Segmented(
            PayKind.values().toList(), kind,
            onSelect = { k -> if (k != kind) { kind = k; number = ""; account = ""; store = "" } },
            label = { it.label }, modifier = Modifier.padding(top = 4.dp), icon = { iconOf(it) }
        )
        if (suggestions.isNotEmpty()) Recent(suggestions) { p ->
            number = p.number
            if (kind == PayKind.WITHDRAW) store = p.account else account = p.account
        } else Spacer(Modifier.height(12.dp))

        Column(
            Modifier.fillMaxWidth().border(1.dp, colors.outlineVariant, RoundedCornerShape(16.dp))
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            SlipField(numberLabel, number, { number = it }, hint, keyboard = KeyboardType.Phone, error = wrong)
            if (kind == PayKind.PAYBILL) {
                HorizontalDivider(Modifier.padding(vertical = 8.dp), color = colors.outlineVariant)
                SlipField("Account number", account, { account = it }, "Your account there")
            }
            if (kind == PayKind.WITHDRAW) {
                HorizontalDivider(Modifier.padding(vertical = 8.dp), color = colors.outlineVariant)
                SlipField("Store number", store, { store = it.filter(Char::isDigit).take(8) }, "Next to the agent number", keyboard = KeyboardType.Number)
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = colors.outlineVariant)
            Text("Amount", fontSize = 11.sp, color = muted)
            AmountField(amount) { amount = it }
            val quick = if (kind == PayKind.AIRTIME) listOf(20, 50, 100, 200, 500) else listOf(100, 200, 500, 1000, 2000)
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                quick.forEach { q ->
                    val on = amount == q.toString()
                    Text(
                        String.format(Locale.US, "%,d", q),
                        Modifier.weight(1f).clip(RoundedCornerShape(9.dp)).background(if (on) colors.primary else Color.Transparent)
                            .border(1.dp, if (on) colors.primary else colors.outlineVariant, RoundedCornerShape(9.dp))
                            .clickable { amount = q.toString() }.padding(vertical = 6.dp),
                        color = if (on) colors.onPrimary else muted, textAlign = TextAlign.Center,
                        fontSize = 12.sp, fontWeight = FontWeight.Medium, style = Tabular
                    )
                }
            }
        }

        Spacer(Modifier.height(16.dp))
        val verb = when (kind) {
            PayKind.SEND -> "Send"
            PayKind.TILL, PayKind.PAYBILL -> "Pay"
            PayKind.AIRTIME -> "Buy"
            PayKind.WITHDRAW -> "Withdraw"
        }
        Button(
            onClick = {
                val n = target.orEmpty()
                val a = value ?: return@Button
                val acc = account.trim()
                val st = storeNumber.orEmpty()
                Payees.expect(ctx, kind, n, if (kind == PayKind.WITHDRAW) st else acc, a)
                run(Dial.MENU, Goal(kind, n, acc, a.toString(), st), summaryOf(kind, n, acc, st, a), n)
            },
            enabled = ready, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth().height(48.dp)
        ) {
            val words = if (value == null) verb else "$verb ${shillings(value)}" + (if (kind == PayKind.AIRTIME) " airtime" else "")
            Text(words, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
        }

        if (kind == PayKind.AIRTIME) {
            OutlinedButton(
                onClick = {
                    val n = target.orEmpty()
                    val whom = if (n.isEmpty()) "for your line" else "for ${spaced(n)}"
                    run("*544#", Goal(null, n, amount = amount), Summary("Safaricom offers", detail = whom, next = "Pick one when they appear."), n)
                },
                enabled = target != null, shape = RoundedCornerShape(12.dp), border = BorderStroke(1.dp, colors.outlineVariant),
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp).height(48.dp)
            ) { Text("See all offers", fontWeight = FontWeight.Medium, fontSize = 14.sp) }
            Text(
                "Offers go to the number above, or your own line if it's empty.",
                color = muted, fontSize = 11.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 6.dp)
            )
            if (!target.isNullOrEmpty() && value != null) TextButton(
                onClick = { sharing = value to target },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Send from my airtime balance", fontSize = 13.sp) }
        }
        Spacer(Modifier.height(14.dp))
        Text(
            "M-PESA's menus are filled in for you. Only Safaricom sees your PIN.",
            color = muted, fontSize = 11.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()
        )
        if (screens.isNotEmpty()) TextButton(onClick = {
            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, screens)
            ctx.startActivity(Intent.createChooser(send, "Share M-PESA screens"))
        }, modifier = Modifier.align(Alignment.CenterHorizontally)) { Text("Share what M-PESA showed last time", fontSize = 12.sp, color = muted) }
        Spacer(Modifier.height(24.dp))
    }

    sharing?.let { (shillingsValue, to) ->
        AlertDialog(
            onDismissRequest = { sharing = null },
            title = { Text("Send airtime?") },
            text = { Text("${shillings(shillingsValue)} leaves your airtime balance for ${spaced(to)}. M-PESA may not ask for a PIN.") },
            confirmButton = {
                TextButton(onClick = {
                    sharing = null
                    val summary = Summary("Sharing airtime", shillings(shillingsValue), "to ${spaced(to)}")
                    run(Dial.sambaza(shillingsValue, to), Goal(null), summary, to)
                }) { Text("Send airtime") }
            },
            dismissButton = { TextButton(onClick = { sharing = null }) { Text("Cancel") } }
        )
    }

    askService?.let { (code, copy) ->
        AlertDialog(
            onDismissRequest = { askService = null },
            title = { Text("Turn on payments") },
            text = {
                Column {
                    Text("Switch on \"M-PESA Report payments\". The app brings you back once it's on.")
                    Text(
                        "Switch greyed out? Tap it once, then open App info, the ⋮ menu, Allow restricted settings.",
                        fontSize = 13.sp, color = muted, modifier = Modifier.padding(top = 12.dp)
                    )
                    TextButton(onClick = {
                        Ussd.returnUntil = SystemClock.elapsedRealtime() + 10 * 60_000
                        openAppInfo(ctx)
                    }) { Text("App info") }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    askService = null
                    Ussd.returnUntil = SystemClock.elapsedRealtime() + 10 * 60_000
                    openAccessibility(ctx)
                }) { Text("Open settings") }
            },
            dismissButton = { TextButton(onClick = { askService = null; openMpesa(ctx, code, copy) }) { Text("Dial it myself") } }
        )
    }
}

/** The amount, written large. */
@Composable
private fun AmountField(value: String, onChange: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val style = TextStyle(fontSize = 26.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface, fontFeatureSettings = "tnum")
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("KSh", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = colors.onSurfaceVariant, modifier = Modifier.padding(end = 8.dp))
        BasicTextField(
            value = value, onValueChange = { onChange(it.filter(Char::isDigit).take(6)) }, singleLine = true, textStyle = style,
            cursorBrush = SolidColor(colors.onSurface),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
            decorationBox = { inner ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty()) Text("0", style = style.copy(color = colors.outline))
                    inner()
                }
            }
        )
    }
}

/** People and places paid before, one tap away. */
@Composable
private fun Recent(payees: List<Payee>, onPick: (Payee) -> Unit) {
    Row(
        Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        payees.forEach { p ->
            val short = if (p.name.isBlank()) "…${p.number.takeLast(4)}" else p.name.trim().substringBefore(' ')
            Column(
                Modifier.width(56.dp).clip(RoundedCornerShape(12.dp)).clickable { onPick(p) }.padding(vertical = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    Modifier.size(34.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center
                ) { Text(p.name.firstOrNull { it.isLetter() }?.uppercase() ?: "#", fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
                Text(short, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 3.dp))
            }
        }
    }
}
