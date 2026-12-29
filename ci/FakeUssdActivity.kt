package com.gfrox.mpesa

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.Log
import android.widget.EditText

/** Emulator test only: stands in for the phone app's USSD dialogs, with the menu as a real phone showed it. */
class FakeUssdActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private var scenario = "normal"
    private var flow = "send"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        scenario = Settings.Global.getString(contentResolver, "fake_ussd") ?: "normal"
        val code = intent.getStringExtra("code").orEmpty()
        Log.i("fakeussd", "dialled=$code scenario=$scenario")
        later(
            when {
                code == "*544#" -> "offers"
                scenario == "resume" -> "withdraw"
                else -> "main"
            }
        )
    }

    private fun dialog() = AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert).setCancelable(false)

    private fun later(screen: String, after: Long = 900) {
        val running = dialog().setMessage("USSD code running…").show()
        if (screen == "hang") {   // the network never answers; give up long after the app should have
            main.postDelayed({ if (!isDestroyed) { running.dismiss(); finish() } }, 45_000)
            return
        }
        // Going home can close this stand-in while it still has a screen on the way.
        main.postDelayed({ if (!isDestroyed && !isFinishing) { running.dismiss(); show(screen) } }, after)
    }

    private fun show(screen: String) {
        val text = when (screen) {
            "main" -> "14 Shiriki Pay\n00 Fuliza M-PESA\n1 Send Money\n2 Withdraw Cash\n3 Buy Airtime\n4 Loans and Savings\n" +
                "5 Financial Services\n6 Lipa na M-PESA\n7 My Account\n8 Pochi la Biashara\n98:MORE"
            "sendmenu" -> "Send Money\n1 Send Money\n2 M-PESA Global\n3 Send to Many\n0 Back\n00 Home"
            "phone" -> "Enter Phone No.\n0 Back"
            "amount" -> "Enter Amount\n0 Back"
            "lipa" -> "Lipa na M-PESA\n1 Pay Bill\n2 Buy Goods and Services\n3 Pochi la Biashara\n0 Back"
            "business" -> "Enter Business Number"
            "account" -> "Enter Account Number"
            "till" -> "Enter Till Number"
            "fuliza" -> "You have insufficient funds. Use Fuliza M-PESA?\n1 Yes\n2 No"
            "withdraw" -> "Withdraw Cash\n1 From Agent\n2 From ATM\n0 Back\n00 Home"
            "agent" -> "Enter Agent Number"
            "store" -> "Enter Store Number"
            "airtime" -> "Buy Airtime\n1 My Phone\n2 Other Phone\n0 Back"
            "offers" -> "Safaricom\n1.Data Bundles\n2.Voice Bundles\n98.More"
            "offers2" -> "9.SMS Bundles\n10.Buy for Other Number\n0.Back\n00.Home"
            "otherphone" -> "Enter phone number"
            "bundles" -> "Data Bundles\n1.250MB @ Ksh 20\n2.1GB @ Ksh 99\n0.Back"
            "paywith" -> "Pay with\n1.Airtime\n2.M-PESA"
            "success" -> "Your request is being processed. Please wait for an M-PESA confirmation SMS."
            "connection" -> "Connection problem or invalid MMI code."
            else -> "Enter M-PESA PIN"
        }
        if (screen == "success" || screen == "connection") {
            dialog().setMessage(text).setPositiveButton("OK") { _, _ ->
                Log.i("fakeussd", "$screen=ok")
                // The abandoned session's menu turning up late, as happens on a real line.
                if (screen == "connection") later("main", 4_000) else finish()
            }.show()
            return
        }
        val input = EditText(this)
        if (screen == "pin") input.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        val box = dialog().setMessage(text).setView(input)
            .setPositiveButton("Send") { _, _ ->
                Log.i("fakeussd", "$screen=${if (screen == "pin") "****" else input.text}")
                next(screen, input.text.toString())
            }
            .setNegativeButton("Cancel") { _, _ -> Log.i("fakeussd", "$screen=cancelled"); finish() }
            .show()
        if (screen == "pin") {   // the person typing their PIN
            input.requestFocus()
            input.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    if (s?.length == 4) box.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
                }
            })
        }
    }

    private fun next(screen: String, value: String) {
        if (screen == "pin") return later("success")
        if (value == "00" || (value == "0" && screen != "offers")) return later("main")
        later(
            when (screen) {
                "main" -> when (value) {
                    "1" -> "sendmenu"
                    "2" -> "withdraw"
                    "3" -> { flow = "airtime"; "airtime" }
                    "6" -> "lipa"
                    else -> "connection"
                }
                "sendmenu" -> "phone"
                "phone" -> "amount"
                "lipa" -> if (value == "1") { flow = "bill"; "business" } else { flow = "till"; "till" }
                "business" -> "account"
                "account", "till" -> "amount"
                "withdraw" -> "agent"
                "agent" -> "store"
                "store" -> "amount"
                "airtime" -> if (value == "2") "phone" else "amount"
                "amount" -> when {
                    scenario == "connection" -> "connection"
                    scenario == "hang" -> "hang"
                    flow == "till" -> "fuliza"
                    else -> "pin"
                }
                "offers" -> if (value == "98") "offers2" else "bundles"
                "offers2" -> if (value == "10") "otherphone" else "bundles"
                "otherphone" -> "bundles"
                "bundles" -> "paywith"
                else -> "pin"
            }
        )
    }
}
