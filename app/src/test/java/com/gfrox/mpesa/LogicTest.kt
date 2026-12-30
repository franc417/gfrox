package com.gfrox.mpesa

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

/** Sample messages written in M-PESA's format; they are not real transactions. */
class LogicTest {
    private var row = 0L
    private val live = mutableSetOf<String>()
    private val day = "on 1/12/26 at"
    private val fake = "ZZZ9999999 Confirmed.You have received Ksh5,000.00 from PETER K 0700000000 " +
        "on 1/12/26 at 10:30 AM New M-PESA balance is Ksh20,000.00."

    private fun sms(body: String, sender: String = "MPESA", seenLive: Boolean = false): Tx {
        val p = MpesaParser.parse(body, 0L, sender) ?: error("not parsed: $body")
        if (seenLive) live += p.code + ":" + p.hash
        return p.copy(
            rowId = ++row, receivedTime = p.txTime + 20_000, dateSent = p.txTime + 5_000,
            serviceCenter = "+254700000001", protocol = 0, creator = "messages"
        )
    }

    // Balance trail: 1000, -107, -100, -93, -50, -229, +500 = 921
    private fun history() = listOf(
        sms("AAA0000001 Confirmed.You have received Ksh1,000.00 from JOHN DOE 0712345678 $day 8:00 AM New M-PESA balance is Ksh1,000.00."),
        sms("AAA0000002 Confirmed. Ksh100.00 sent to MARY W 0722000000 $day 8:30 AM. New M-PESA balance is Ksh893.00. Transaction cost, Ksh7.00."),
        sms("AAA0000003 Confirmed. Ksh100.00 sent to KPLC PREPAID for account 14250000000 $day 9:00 AM New M-PESA balance is Ksh793.00. Transaction cost, Ksh0.00."),
        sms("AAA0000004 Confirmed. Ksh93.00 paid to CORNER SHOP. $day 9:30 AM.New M-PESA balance is Ksh700.00. Transaction cost, Ksh0.00."),
        sms("AAA0000005 confirmed.You bought Ksh50.00 of airtime $day 9:45 AM.New M-PESA balance is Ksh650.00. Transaction cost, Ksh0.00."),
        sms("AAA0000006 Confirmed.$day 10:00 AMWithdraw Ksh200.00 from 123456 - ABC AGENCY New M-PESA balance is Ksh421.00. Transaction cost, Ksh29.00."),
        sms("AAA0000007 Confirmed. $day 10:15 AM Give Ksh500.00 cash to ABC AGENCY New M-PESA balance is Ksh921.00.")
    )

    private fun check(list: List<Tx>) = Verifier.verify(list, live, 1_000L, 4_000_000_000_000L)

    @Test fun readsEveryKindOfMessage() {
        val t = history()
        assertEquals(
            listOf(TxType.RECEIVED, TxType.SEND_MONEY, TxType.PAYBILL, TxType.TILL, TxType.AIRTIME, TxType.WITHDRAW, TxType.DEPOSIT),
            t.map { it.type }
        )
        assertEquals("MARY W", t[1].name)
        assertEquals("0722000000", t[1].number)
        assertEquals("14250000000", t[2].account)
        assertEquals("CORNER SHOP", t[3].name)
        assertEquals("123456", t[5].number)
        assertEquals(29.0, t[5].fee, 0.001)
        assertTrue(check(t).all { it.trust == Trust.VERIFIED })
    }

    @Test fun aCashDepositIsMoneyIn() {
        assertEquals(Kind.RECEIVED, history().last().kind)
    }

    @Test fun aFakeNewestMessageIsNotTrustedEvenIfSeenLive() {
        val h = history()
        val r = check(h + sms(fake, seenLive = true)).last()
        assertEquals(Trust.CHECK, r.trust)
        assertTrue(r.note.contains("Balance"))
    }

    @Test fun aFakeIsFlaggedOnceTheNextRealMessageArrives() {
        val h = history()
        val f = sms(fake, seenLive = true)
        val next = sms("AAA0000008 Confirmed. Ksh21.00 sent to MARY W 0722000000 $day 11:00 AM. New M-PESA balance is Ksh900.00. Transaction cost, Ksh0.00.", seenLive = true)
        val r = check(h + f + next).associateBy { it.code }
        assertEquals(Trust.FLAGGED, r.getValue("ZZZ9999999").trust)
        assertEquals(Trust.VERIFIED, r.getValue("AAA0000008").trust)
    }

    @Test fun aMessageFromAPhoneNumberIsFlagged() {
        val h = history()
        assertEquals(Trust.FLAGGED, check(h + sms(fake, sender = "+254700000000", seenLive = true)).last().trust)
    }

    @Test fun aBusinessReceiptLeavesTheMpesaBalanceAlone() {
        val h = history()
        val r = check(h + sms("AAA0000009 Confirmed.You have received Ksh200.00 from JAMES O $day 11:30 AM New business balance is Ksh200.00.", seenLive = true))
        assertTrue(r.last().business)
        assertEquals(TxType.POCHI, r.last().type)
        assertTrue(r.all { it.trust == Trust.VERIFIED })
        assertEquals(921.0, r.last { !it.business && it.balance != null }.balance!!, 0.001)
    }

    @Test fun aReversalCancelsBothSides() {
        val h = history()
        val rev = sms("AAA0000010 Confirmed. Reversal of transaction AAA0000004 has been successfully reversed $day 11:00 AM and Ksh93.00 is credited to your M-PESA account. New M-PESA account balance is Ksh1,014.00.")
        val r = check(h + rev).associateBy { it.code }
        assertTrue(r.getValue("AAA0000004").reversed)
        assertFalse(r.getValue("AAA0000004").counts)
        assertFalse(r.getValue("AAA0000010").counts)
        assertEquals(Trust.VERIFIED, r.getValue("AAA0000010").trust)
    }

    @Test fun fulizaCoveringAShortfallIsNotABreak() {
        val h = history()
        val r = check(h + sms("AAA0000011 Confirmed. Ksh1,000.00 sent to MARY W 0722000000 $day 11:00 AM. New M-PESA balance is Ksh0.00. Transaction cost, Ksh13.00.", seenLive = true))
        assertEquals(Trust.VERIFIED, r.last().trust)
    }

    @Test fun savingsTransfersKeepTheTrailButNotTheTotals() {
        val h = history()
        val r = check(h + sms("AAA0000012 Confirmed.Ksh400.00 transferred to M-Shwari account $day 11:00 AM. M-PESA balance is Ksh521.00, new M-Shwari saving account balance is Ksh400.00.", seenLive = true)).last()
        assertEquals(TxType.SAVINGS, r.type)
        assertEquals(521.0, r.balance!!, 0.001)
        assertEquals(Trust.VERIFIED, r.trust)
        assertFalse(r.counts)
    }

    @Test fun messageTimesAreKenyanWhateverZoneThePhoneIsIn() {
        val was = TimeZone.getDefault()
        try {
            val body = "AAA0000001 Confirmed.You have received Ksh1.00 from A B 0712345678 $day 8:00 AM New M-PESA balance is Ksh1.00."
            TimeZone.setDefault(TimeZone.getTimeZone("Africa/Nairobi"))
            val home = MpesaParser.parse(body, 0L, "MPESA")!!.txTime
            TimeZone.setDefault(TimeZone.getTimeZone("Europe/London"))
            assertEquals(home, MpesaParser.parse(body, 0L, "MPESA")!!.txTime)
        } finally {
            TimeZone.setDefault(was)
        }
    }

    private fun paid(code: String, at: String, left: String, seenLive: Boolean = true) = sms(
        "$code Confirmed. Ksh100.00 sent to MARY W 0722000000 $day $at. New M-PESA balance is Ksh$left. Transaction cost, Ksh7.00.",
        seenLive = seenLive
    )

    @Test fun twoPaymentsInOneMinuteDeliveredOutOfOrderAreBothGenuine() {
        val h = history()
        // Paid in this order: BBB1 (leaves 814), then BBB2 (leaves 707). The second text arrived first.
        val second = paid("BBB0000002", "11:00 AM", "707.00")
        val first = paid("BBB0000001", "11:00 AM", "814.00").copy(receivedTime = second.receivedTime + 30_000)
        assertTrue(check(h + second + first).all { it.trust == Trust.VERIFIED })
        assertTrue(check(h + second + first + paid("BBB0000003", "11:30 AM", "600.00")).all { it.trust == Trust.VERIFIED })
        assertEquals(707.0, check(h + second + first).sortedWith(Verifier.NEWEST_FIRST).first().balance!!, 0.001)
    }

    @Test fun aFulizaRepaymentCarryingItsDepositsCodeIsNotABreak() {
        val h = history()
        val out = sms("CCC0000001 Confirmed. Ksh921.00 sent to MARY W 0722000000 $day 11:00 AM. New M-PESA balance is Ksh0.00. Transaction cost, Ksh0.00.", seenLive = true)
        val got = sms("CCC0000002 Confirmed.You have received Ksh500.00 from JOHN DOE 0712345678 $day 11:10 AM New M-PESA balance is Ksh500.00.", seenLive = true)
        val repaid = sms("CCC0000002 Confirmed. Ksh101.00 from your M-PESA has been used to fully pay your outstanding Fuliza M-PESA. M-PESA balance is Ksh399.00.", seenLive = true)
            .copy(txTime = got.txTime + 30_000, receivedTime = got.txTime + 30_000, dateSent = got.txTime + 31_000)
        assertTrue(check(h + out + got + repaid + paid("CCC0000003", "11:30 AM", "292.00")).all { it.trust == Trust.VERIFIED })
        // Seeing only the deposit arrive doesn't make the repayment an edited copy of it.
        live.remove(repaid.code + ":" + repaid.hash)
        assertEquals(Trust.VERIFIED, check(h + out + got + repaid).last().trust)
    }

    @Test fun anUnrecognisedMessageThatStatesTheBalanceKeepsTheTrail() {
        val h = history()
        val other = sms("DDD0000001 Confirmed. You have invested Ksh500.00 in a fund $day 11:00 AM. New M-PESA balance is Ksh421.00.", seenLive = true)
        assertEquals(TxType.UNKNOWN, other.type)
        val r = check(h + other + paid("DDD0000002", "11:30 AM", "314.00"))
        assertTrue(r.all { it.trust == Trust.VERIFIED })
        assertFalse(r.first { it.type == TxType.UNKNOWN }.counts)
    }

    @Test fun aMovementTheAppNeverSawDoesNotHideARealPayment() {
        // 500 left the wallet with no message the app has, and this payment's text arrived while it slept.
        val h = history()
        val r = Verifier.verify(h + paid("EEE0000001", "11:30 AM", "314.00", seenLive = false), live, 7L, 4_000_000_000_000L).last()
        assertEquals(Trust.CHECK, r.trust)
        assertTrue(r.counts)
    }

    @Test fun aLookalikeSenderIsNotMpesa() {
        for (sender in listOf("M-PESA", "MPESA.", "M PESA", "MPESA1")) {
            assertEquals(sender, Trust.FLAGGED, check(history() + sms(fake, sender = sender, seenLive = true)).last().trust)
        }
        assertTrue(Verifier.isGenuine("MPESA"))
    }

    @Test fun aReceiptThatStatesNoBalanceNeedsChecking() {
        val bare = sms("FFF0000001 Confirmed.You have received Ksh5,000.00 from PETER K 0700000000 $day 11:30 AM.", seenLive = true)
        assertEquals(Trust.CHECK, check(history() + bare).last().trust)
    }

    @Test fun numbersAndDialStrings() {
        assertEquals("0712345678", Dial.phone("+254 712 345 678"))
        assertEquals("0112345678", Dial.phone("112345678"))
        assertNull(Dial.phone("0712****678"))
        assertNull(Dial.phone("12345"))
        assertEquals("*140*50*0712345678#", Dial.sambaza(50, "0712345678"))
    }

    @Test fun switchingSmsAppIsNotSuspicious() {
        val old = history().map { it.copy(creator = "com.samsung.android.messaging") }
        val next = sms("AAA0000013 Confirmed. Ksh21.00 sent to MARY W 0722000000 $day 11:00 AM. New M-PESA balance is Ksh900.00.")
            .copy(creator = "com.google.android.apps.messaging")
        assertEquals(Trust.VERIFIED, check(old + next).last().trust)
    }

    @Test fun fulizaLimitFollowsRepaymentsAndUse() {
        val status = fulizaStatus(
            listOf(
                "A Confirmed. Ksh 50.00 from your M-PESA has been used to fully pay your outstanding Fuliza M-PESA. " +
                    "Your available Fuliza M-PESA limit is Ksh 1,000.00. M-PESA balance is Ksh0.00.",
                "B Confirmed. Fuliza M-PESA amount is Ksh 150.00. Access Fee charged Ksh 1.50. " +
                    "Total Fuliza M-PESA outstanding amount is Ksh151.50 due on 25/01/27."
            ).mapIndexed { i, m -> i.toLong() to m }
        )!!
        assertEquals(848.5, status.available!!, 0.001)
        assertEquals(151.5, status.owed!!, 0.001)
    }

    @Test fun hashMatchesTheWitnessLogFromEarlierBuilds() {
        val norm = "AAA0000001 Confirmed. Ksh1.00"
        val old = java.security.MessageDigest.getInstance("SHA-256").digest(norm.toByteArray())
            .joinToString("") { "%02x".format(it) }.take(24)
        assertEquals(old, Hash.of("AAA0000001  Confirmed.\u00a0Ksh1.00"))
    }
}
