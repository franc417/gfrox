package com.gfrox.mpesa

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.util.Log
import android.widget.EditText

/** Emulator test only: stands in for the phone app's USSD dialogs. */
class FakeUssdActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        later(if (intent.getStringExtra("code") == "*544#") "offers" else "main")
    }

    private fun later(screen: String) {
        val running = AlertDialog.Builder(this).setMessage("USSD code running...").setCancelable(false).show()
        Handler(Looper.getMainLooper()).postDelayed({ running.dismiss(); show(screen) }, 900)
    }

    private var flow = "send"

    private fun show(screen: String) {
        val text = when (screen) {
            "main" -> "M-PESA\n1. Send Money\n2. Withdraw Cash\n3. Buy Airtime\n4. Loans and Savings\n5. Lipa na M-PESA\n6. My Account"
            "sendmenu" -> "Send Money\n1. Search SIM Contacts\n2. Send to Any Network\n0. Back"
            "phone" -> "Enter phone no."
            "amount" -> "Enter amount"
            "confirm" -> "Send Ksh500.00 to JOHN DOE 0722000000?\n1. Accept\n2. Cancel"
            "lipa" -> "Lipa na M-PESA 1. Pay Bill 2. Buy Goods and Services"
            "business" -> "Enter business no."
            "custref" -> "Enter your customer reference"
            "till" -> "Enter till no."
            "fuliza" -> "You have insufficient funds. Fuliza Ksh 90.00?\n1. Yes\n2. No"
            "offers" -> "Safaricom\n1.Daily Bundles\n2.Weekly Bundles\n0.Back"
            "daily" -> "Daily Bundles\n1.250MB @ Ksh 20\n2.1GB @ Ksh 99"
            "paywith" -> "Pay with\n1.Airtime\n2.M-PESA"
            else -> "Enter M-PESA PIN"
        }
        val input = EditText(this)
        if (screen == "pin") input.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        val shown = SystemClock.uptimeMillis()
        AlertDialog.Builder(this).setMessage(text).setView(input).setCancelable(false)
            .setPositiveButton("Send") { _, _ ->
                if (screen != "pin") {
                    Log.i("fakeussd", "$screen=${input.text} (${SystemClock.uptimeMillis() - shown}ms)")
                    next(screen, input.text.toString())
                } else finish()
            }
            .setNegativeButton("Cancel") { _, _ -> finish() }
            .show()
    }

    private fun next(screen: String, value: String) = later(
        when (screen) {
            "main" -> if (value == "1") "sendmenu" else "lipa"
            "sendmenu" -> "phone"
            "phone" -> "amount"
            "lipa" -> if (value == "1") { flow = "bill"; "business" } else { flow = "till"; "till" }
            "business" -> "custref"
            "custref", "till" -> "amount"
            "amount" -> when (flow) { "send" -> "confirm"; "till" -> "fuliza"; else -> "pin" }
            "offers" -> "daily"
            "daily" -> "paywith"
            else -> "pin"
        }
    )
}
