package com.gfrox.mpesa

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Menu texts written after Safaricom's *334# and *544# layouts; not captured from a live line. */
class UssdTest {
    private val menu = "M-PESA\n1. Send Money\n2. Withdraw Cash\n3. Buy Airtime\n4. Loans and Savings\n5. Lipa na M-PESA\n6. My Account"
    private val lipa = "Lipa na M-PESA\n1:Pay Bill\n2:Buy Goods and Services\n3:Pochi la Biashara"
    private fun screen(text: String) = UssdScreen(text, hasInput = true)
    private fun UssdSession.reply(text: String) = next(screen(text))
    private fun send() = UssdSession(Goal(PayKind.SEND, "0712345678", amount = "500"))

    @Test fun sendsThroughTheAnyNetworkMenuUpToThePin() {
        val s = send()
        assertEquals(Step.Send("1"), s.reply(menu))
        assertEquals(Step.Send("2"), s.reply("Send Money\n1. Search SIM Contacts\n2. Send to Any Network\n0. Back"))
        assertEquals(Step.Send("0712345678"), s.reply("Enter phone no."))
        assertEquals(Step.Send("500"), s.reply("Enter amount"))
        assertTrue(s.reply("Send Ksh500.00 to JOHN DOE 0712345678\n1. Accept\n2. Cancel") is Step.Choose)
        assertEquals(Step.Yours, s.reply("Enter M-PESA PIN\n0. Back"))
    }

    @Test fun readsAMenuThatArrivesOnOneLine() {
        val s = UssdSession(Goal(PayKind.TILL, "5123456", amount = "90"))
        assertEquals(Step.Send("5"), s.reply("M-PESA 1. Send Money 2. Withdraw 3. Airtime 4. Loans 5. Lipa na M-PESA"))
        assertEquals(Step.Send("2"), s.reply("1. Pay Bill 2. Buy Goods and Services"))
    }

    @Test fun followsASwahiliMenuAndNeverTypesIntoThePin() {
        val s = send()
        assertEquals(Step.Send("1"), s.reply("M-PESA\n1. Tuma Pesa\n2. Toa Pesa\n3. Lipa na M-PESA"))
        assertEquals(Step.Send("0712345678"), s.reply("Weka namba ya simu"))
        assertEquals(Step.Send("500"), s.reply("Weka kiasi"))
        assertEquals(Step.Yours, s.reply("Weka namba ya siri ya M-PESA"))
    }

    @Test fun anythingUnknownIsAskedInTheAppAndRemembered() {
        val goal = Goal(PayKind.PAYBILL, "888880", "54321", "100")
        val first = UssdSession(goal)
        val question = first.reply("Enter your customer reference") as Step.Ask
        val choice = first.reply("Choose a service\n1. Pay Now\n2. Standing Order") as Step.Choose
        val again = UssdSession(goal, mapOf(first.key(question.id) to "field:account", first.key(choice.id) to "pick:pay now"))
        assertEquals(Step.Send("54321"), again.reply("Enter your customer reference"))
        assertEquals(Step.Send("1"), again.reply("Choose a service\n1. Pay Now\n2. Standing Order"))
    }

    @Test fun nothingThatAgreesIsRemembered() {
        assertFalse(learnable("Accept"))
        assertFalse(learnable("Use Fuliza"))
        assertTrue(learnable("Send to Any Network"))
    }

    @Test fun retypesTheNumberOnceWhenAskedToConfirm() {
        val s = send()
        s.reply("Enter phone no.")
        assertEquals(Step.Send("0712345678"), s.reply("Confirm phone no."))
        assertTrue(s.reply("Confirm phone no.") is Step.Ask)
    }

    @Test fun aRejectedValueIsNotSentAgain() {
        val s = send()
        s.reply("Enter phone no.")
        assertTrue(s.reply("Invalid number. Enter phone no.") is Step.Ask)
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

    @Test fun withdrawsAndAsksForAStoreNumber() {
        val s = UssdSession(Goal(PayKind.WITHDRAW, "123456", amount = "200"))
        assertEquals(Step.Send("2"), s.reply(menu))
        assertEquals(Step.Send("1"), s.reply("Withdraw\n1. From Agent\n2. From ATM"))
        assertEquals(Step.Send("123456"), s.reply("Enter agent no."))
        assertTrue(s.reply("Enter store number") is Step.Ask)
    }

    @Test fun aPasswordBoxIsAlwaysTheUsers() {
        assertEquals(Step.Yours, send().next(UssdScreen("Enter amount", hasInput = true, password = true)))
    }

    @Test fun offersAreListedThenFinished() {
        val s = UssdSession(Goal(null))
        val step = s.reply("Safaricom\n1.Daily Bundles\n2.Weekly Bundles\n3.My Account\n4.Change PIN\n0.Back")
        assertTrue(step is Step.Choose && step.options.size == 5 && step.title == "Safaricom")
        assertEquals(Step.Wait, s.next(UssdScreen("USSD code running...", hasInput = false)))
        assertTrue(s.next(UssdScreen("You will receive an M-PESA prompt.", hasInput = false)) is Step.Finished)
    }

    @Test fun theSharedLogHidesNumbers() {
        assertEquals("To 07xxxxxxxx Ksh1,000.00 account #######", mask("To 0712345678 Ksh1,000.00 account 5123456789"))
    }
}
