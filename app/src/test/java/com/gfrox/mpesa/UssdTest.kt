package com.gfrox.mpesa

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Menu texts written after Safaricom's *334# and *544# layouts; not captured from a live line. */
class UssdTest {
    private val menu = "M-PESA\n1. Send Money\n2. Withdraw Cash\n3. Buy Airtime\n4. Loans and Savings\n5. Lipa na M-PESA\n6. My Account"
    private val lipa = "Lipa na M-PESA\n1:Pay Bill\n2:Buy Goods and Services\n3:Pochi la Biashara"
    private fun screen(text: String) = UssdScreen(text, hasInput = true)
    private fun UssdSession.reply(text: String) = next(screen(text))

    @Test fun sendsMoneyUpToThePin() {
        val s = UssdSession(Goal(PayKind.SEND, "0712345678", amount = "500"))
        assertEquals(Step.Send("1"), s.reply(menu))
        assertEquals(Step.Send("2"), s.reply("Send Money\n1. Search SIM Phonebook\n2. Enter phone no.\n0. Back"))
        assertEquals(Step.Send("0712345678"), s.reply("Enter phone no."))
        assertEquals(Step.Send("500"), s.reply("Enter amount"))
        assertEquals(Step.Yours, s.reply("Enter M-PESA PIN\n0. Back"))
    }

    @Test fun paysABillByLabelNotByNumber() {
        val s = UssdSession(Goal(PayKind.PAYBILL, "888880", "54321", "100"))
        assertEquals(Step.Send("5"), s.reply(menu))
        assertEquals(Step.Send("1"), s.reply(lipa))
        assertEquals(Step.Send("888880"), s.reply("Enter business no."))
        assertEquals(Step.Send("54321"), s.reply("Enter account no."))
        assertEquals(Step.Send("100"), s.reply("Enter amount"))
        assertEquals(Step.Yours, s.reply("Enter PIN:"))
    }

    @Test fun paysATill() {
        val s = UssdSession(Goal(PayKind.TILL, "5123456", amount = "90"))
        assertEquals(Step.Send("5"), s.reply(menu))
        assertEquals(Step.Send("2"), s.reply(lipa))
        assertEquals(Step.Send("5123456"), s.reply("Enter till no."))
        assertEquals(Step.Send("90"), s.reply("Enter amount"))
    }

    @Test fun withdrawsAndHandsOverForAStoreNumber() {
        val s = UssdSession(Goal(PayKind.WITHDRAW, "123456", amount = "200"))
        assertEquals(Step.Send("2"), s.reply(menu))
        assertEquals(Step.Send("1"), s.reply("Withdraw\n1. From Agent\n2. From ATM"))
        assertEquals(Step.Send("123456"), s.reply("Enter agent no."))
        assertEquals(Step.Yours, s.reply("Enter store number"))
    }

    @Test fun neverAnswersTheSameQuestionTwice() {
        val s = UssdSession(Goal(PayKind.SEND, "0712345678", amount = "500"))
        s.reply("Enter phone no.")
        assertEquals(Step.Yours, s.reply("Invalid number. Enter phone no."))
    }

    @Test fun aPasswordBoxIsAlwaysTheUsers() {
        val s = UssdSession(Goal(PayKind.SEND, "0712345678", amount = "500"))
        assertEquals(Step.Yours, s.next(UssdScreen("Enter amount", hasInput = true, password = true)))
    }

    @Test fun offersAreListedThenFinished() {
        val s = UssdSession(Goal(null))
        val step = s.reply("Safaricom\n1.Daily Bundles\n2.Weekly Bundles\n3.My Account\n4.Change PIN\n0.Back")
        assertTrue(step is Step.Choose && step.options.size == 5 && step.title == "Safaricom")
        assertEquals(Step.Wait, s.next(UssdScreen("USSD code running...", hasInput = false)))
        assertTrue(s.next(UssdScreen("You will receive an M-PESA prompt.", hasInput = false)) is Step.Finished)
    }
}
