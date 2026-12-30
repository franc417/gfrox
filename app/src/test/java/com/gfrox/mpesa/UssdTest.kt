package com.gfrox.mpesa

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [MAIN] is the *334# menu as a phone showed it in December 2026. The deeper screens are written after
 * Safaricom's published steps and were not captured from a live line.
 */
class UssdTest {
    private val main = "14 Shiriki Pay\n00 Fuliza M-PESA\n1 Send Money\n2 Withdraw Cash\n3 Buy Airtime\n4 Loans and Savings\n" +
        "5 Financial Services\n6 Lipa na M-PESA\n7 My Account\n8 Pochi la Biashara\n98:MORE"
    private val sendMenu = "Send Money\n1 Send Money\n2 M-PESA Global\n3 Send to Many\n0 Back\n00 Home"
    private val lipa = "Lipa na M-PESA\n1 Pay Bill\n2 Buy Goods and Services\n3 Pochi la Biashara\n0 Back"
    private val airtime = "Buy Airtime\n1 My Phone\n2 Other Phone\n0 Back"
    private val withdraw = "Withdraw Cash\n1 From Agent\n2 From ATM\n0 Back\n00 Home"
    private val pin = "Enter M-PESA PIN"

    private fun UssdSession.reply(text: String) = next(UssdScreen(text, hasInput = true))
    private fun UssdSession.message(text: String) = next(UssdScreen(text, hasInput = false))
    private fun typed(step: Step) = (step as Step.Send).reply
    private fun send(amount: String = "2") = UssdSession(Goal(PayKind.SEND, "0712345678", amount = amount))

    @Test fun readsTheRealMenuHoweverItIsPunctuated() {
        val variants = listOf(
            main, main.replace(Regex("(?m)^(\\d+) "), "$1. "), main.replace(Regex("(?m)^(\\d+) "), "$1:"),
            main.replace("98:MORE", "98MORE"), main.replace("\n", "\u2028"), main.replace(" ", "\u00a0"), main.replace("\n", "\r")
        )
        for (v in variants) {
            val m = Menu.read(v)
            assertEquals(v, 11, m.options.size)
            assertEquals("Send Money", m.options.first { it.key == "1" }.label)
            assertFalse(m.content.any { it.label == "MORE" })
            assertFalse(m.isPrompt)
        }
        assertTrue(Menu.read("Balance\n500.00\n10:30 AM").options.isEmpty())
    }

    @Test fun sendGoesStraightToThePin() {
        val s = send("500")
        assertEquals("1", typed(s.reply(main)))
        assertEquals("1", typed(s.reply(sendMenu)))
        assertEquals("0712345678", typed(s.reply("Enter Phone No.\n0 Back")))
        assertEquals("500", typed(s.reply("Enter Amount")))
        assertEquals(Step.Yours, s.reply(pin))
    }

    // v4 took this menu for a question and typed the amount into it: "2" is Withdraw Cash.
    @Test fun anAmountIsNeverTypedIntoAMenu() {
        for (amount in listOf("1", "2", "3", "6", "98")) {
            assertEquals("1", typed(send(amount).reply(main)))
            assertEquals("1", typed(send(amount).reply("Enter amount or choose\n$main")))
        }
    }

    @Test fun findsItsWayHomeFromAMenuMpesaReopened() {
        val s = send()
        assertEquals("00", typed(s.reply(withdraw)))
        assertEquals("1", typed(s.reply(main)))
    }

    @Test fun looksOnTheNextPageThenGivesUpWithoutLooping() {
        val s = send()
        val first = "3 Buy Airtime\n6 Lipa na M-PESA\n98 MORE"
        assertEquals("98", typed(s.reply(first)))
        assertEquals("1", typed(s.reply("1 Send Money\n0 Back\n00 Home")))
        val stuck = send()
        assertEquals("98", typed(stuck.reply(first)))
        assertEquals("00", typed(stuck.reply("9 Services\n0 Back\n00 Home")))
        assertTrue(stuck.reply(first) is Step.Problem)
    }

    @Test fun paysATill() {
        val s = UssdSession(Goal(PayKind.TILL, "5123456", amount = "90"))
        assertEquals("6", typed(s.reply(main)))
        assertEquals("2", typed(s.reply(lipa)))
        assertEquals("5123456", typed(s.reply("Enter Till Number")))
        assertEquals("90", typed(s.reply("Enter Amount")))
        assertEquals(Step.Yours, s.reply(pin))
    }

    @Test fun paysABill() {
        val s = UssdSession(Goal(PayKind.PAYBILL, "888880", "54321", "100"))
        assertEquals("6", typed(s.reply(main)))
        assertEquals("1", typed(s.reply(lipa)))
        assertEquals("888880", typed(s.reply("Enter Business Number")))
        assertEquals("54321", typed(s.reply("Enter Account Number")))
        assertEquals("100", typed(s.reply("Enter Amount")))
        assertEquals(Step.Yours, s.reply("Enter PIN:"))
    }

    @Test fun withdrawsWithTheStoreNumber() {
        val s = UssdSession(Goal(PayKind.WITHDRAW, "123456", amount = "200", store = "654321"))
        assertEquals("2", typed(s.reply(main)))
        assertEquals("1", typed(s.reply(withdraw)))
        assertEquals("123456", typed(s.reply("Enter Agent Number")))
        assertEquals("654321", typed(s.reply("Enter Store Number")))
        assertEquals("200", typed(s.reply("Enter Amount")))
        assertEquals(Step.Yours, s.reply(pin))

        val missing = UssdSession(Goal(PayKind.WITHDRAW, "123456", amount = "200"))
        missing.reply("Enter Agent Number")
        assertTrue((missing.reply("Enter Store Number") as Step.Problem).message.contains("store number"))
    }

    @Test fun buysAirtimeForYourLineOrTheNumberTyped() {
        val own = UssdSession(Goal(PayKind.AIRTIME, amount = "50"))
        assertEquals("3", typed(own.reply(main)))
        assertEquals("1", typed(own.reply(airtime)))
        assertEquals("50", typed(own.reply("Enter Amount")))
        assertEquals(Step.Yours, own.reply(pin))

        val other = UssdSession(Goal(PayKind.AIRTIME, "0712345678", amount = "50"))
        assertEquals("3", typed(other.reply(main)))
        assertEquals("2", typed(other.reply(airtime)))
        assertEquals("0712345678", typed(other.reply("Enter Phone No.\n1 Search SIM Contacts")))
        assertEquals("50", typed(other.reply("Enter Amount")))
        assertEquals(Step.Yours, other.reply(pin))
    }

    @Test fun aPinBoxBeforeTheDetailsIsRefused() {
        assertTrue(send().reply(pin) is Step.Problem)
        val s = send()
        s.reply("Enter Phone No.")
        assertTrue(s.next(UssdScreen("Enter Amount", hasInput = true, password = true)) is Step.Problem)
    }

    @Test fun errorsStopThePayment() {
        assertTrue(send().message("Connection problem or invalid MMI code.") is Step.Problem)
        assertEquals(Step.Wait, send().message("USSD code running…"))
        assertEquals(Step.Wait, send().next(UssdScreen("USSD code running…", hasInput = false, hasButtons = false)))
        assertTrue(send().message("M-PESA cannot process your request. Please try again later.") is Step.Problem)
        val s = send()
        s.reply("Enter Phone No.")
        assertTrue(s.reply("Invalid number. Enter Phone No.") is Step.Problem)
    }

    @Test fun aRepeatedQuestionIsAnsweredOnlyWhenItAsksToConfirm() {
        val s = send()
        s.reply("Enter Phone No.")
        assertEquals("0712345678", typed(s.reply("Re-enter Phone No. to confirm")))
        assertTrue(s.reply("Re-enter Phone No. to confirm") is Step.Problem)
    }

    @Test fun agreeingIsAlwaysYours() {
        val s = send("500")
        assertTrue(s.reply("Send Ksh500.00 to JOHN DOE 0712345678?\n1 Accept\n2 Cancel") is Step.Choose)
        assertTrue(s.reply("You have insufficient funds. Use Fuliza?\n1 Yes\n2 No") is Step.Choose)
        // "Fuliza" in the main menu is a place to go, not something to agree to.
        assertEquals("1", typed(send().reply(main)))
    }

    @Test fun aCheckAfterEveryDetailIsLeftToYou() {
        val s = send()
        s.reply("Enter Phone No.")
        s.reply("Enter Amount")
        assertEquals(Step.Yours, s.reply("JOHN DOE 0712345678. If this is wrong, send any key to cancel."))
    }

    @Test fun offersForAnotherNumberFindTheirWayThere() {
        val s = UssdSession(Goal(null, "0712345678"))
        assertEquals("98", typed(s.reply("Safaricom\n1.Data Bundles\n2.Voice Bundles\n98.More")))
        assertEquals("10", typed(s.reply("9.SMS Bundles\n10.Buy for Other Number\n0.Back\n00.Home")))
        assertEquals("0712345678", typed(s.reply("Enter phone number")))
        val offers = s.reply("Data for 0712345678\n1.1GB @ Ksh 99\n2.2.5GB @ Ksh 200\n0.Back") as Step.Choose
        assertEquals(listOf("1GB @ Ksh 99", "2.5GB @ Ksh 200"), offers.options.map { it.label })
        assertEquals(listOf("Back"), offers.extras.map { it.label })
        s.picked(offers.options[0])
        assertEquals(Step.Yours, s.reply(pin))
    }

    @Test fun offersAnswerWhoTheyAreForThemselves() {
        val mine = UssdSession(Goal(null))
        assertEquals("1", typed(mine.reply("Buy for:\n1 My number\n2 Other number")))
        val theirs = UssdSession(Goal(null, "0712345678"))
        assertEquals("2", typed(theirs.reply("Buy for:\n1 My number\n2 Other number")))
    }

    @Test fun anOfferThatIgnoresTheNumberIsNotPaidSilently() {
        val s = UssdSession(Goal(null, "0712345678"))
        val step = s.reply("Offers\n1 1GB @ Ksh 99\n2 Daily talk") as Step.Choose
        s.picked(step.options[0])
        assertTrue(s.reply(pin) is Step.Warn)
    }

    @Test fun offersAreShownThenFinished() {
        val s = UssdSession(Goal(null))
        val step = s.reply("Safaricom\n1.Daily Bundles\n2.Weekly Bundles\n3.My Account\n4.Change PIN\n0.Back")
        assertTrue(step is Step.Choose && step.options.size == 4 && step.title == "Safaricom")
        assertTrue(s.message("Your bundle is active.") is Step.Done)
    }

    @Test fun offersAskingForAnAmountAreLeftToYou() {
        assertEquals(Step.Yours, UssdSession(Goal(null)).reply("Enter amount"))
    }

    @Test fun followsSwahiliMenus() {
        val s = send("500")
        assertEquals("1", typed(s.reply("1 Tuma Pesa\n2 Toa Pesa\n3 Lipa na M-PESA\n7 Akaunti yangu")))
        assertEquals("0712345678", typed(s.reply("Weka namba ya simu")))
        assertEquals("500", typed(s.reply("Weka kiasi")))
        assertEquals(Step.Yours, s.reply("Weka namba ya siri ya M-PESA"))
    }

    @Test fun theSharedLogHidesNumbersAndNames() {
        assertEquals(
            "Send Ksh500.00 to NAME 07xxxxxxxx for account #### / #####?",
            mask("Send Ksh500.00 to JOHN DOE 0712345678 for account HSE-12B / 445566?")
        )
        assertEquals("To 07xxxxxxxx Ksh1,000.00 account ####", mask("To 0712345678 Ksh1,000.00 account 5123456789"))
        assertEquals("Pay to NAME till #####", mask("Pay to MAMA MBOGA till 512345"))
    }
}
