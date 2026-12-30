package com.gfrox.mpesa

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/** Fuliza and the wallet, with messages worded as M-PESA sends them. You owe 372 and 400 comes in. */
class WalletTest {
    private val day = "on 1/12/26 at"
    private val paid = "AAA0000001 Confirmed. Ksh500.00 sent to MARY W 0722000000 $day 9:00 AM. New M-PESA balance is Ksh0.00. Transaction cost, Ksh0.00."
    private val lent = "AAA0000001 Confirmed. Fuliza M-Pesa amount is Ksh 370.00. Access Fee charged Ksh 2.00. Total Fuliza M-Pesa outstanding amount is Ksh 372.00 due on 25/01/27. To check daily charges, Dial *000*0#OK Select Query Charges"
    private val got = "BBB0000002 Confirmed.You have received Ksh400.00 from JOHN DOE 0712345678 $day 10:00 AM New M-PESA balance is Ksh400.00."
    private val repaid = "BBB0000002 Confirmed. Ksh 372.00 from your M-PESA has been used to fully pay your outstanding Fuliza M-PESA. Available Fuliza M-PESA limit is Ksh 2,000.00. M-PESA balance is Ksh28.00."

    private var row = 0L
    private fun at(h: Int, m: Int, s: Int = 0) =
        LocalDateTime.of(2026, 12, 1, h, m, s).atZone(ZoneId.of("Africa/Nairobi")).toInstant().toEpochMilli()

    /** A message as it lands on the phone at [arrived]. */
    private fun sms(body: String, arrived: Long) = MpesaParser.parse(body, arrived, "MPESA")!!.let {
        it.copy(rowId = ++row, receivedTime = arrived, dateSent = it.txTime, serviceCenter = "+254700000001", protocol = 0, creator = "messages")
    }

    private fun check(vararg list: Tx) = Verifier.verify(list.toList(), list.mapTo(HashSet()) { it.code + ":" + it.hash }, 0, at(23, 0))
        .sortedWith(Verifier.NEWEST_FIRST)

    private fun debtAndRepayment(borrowed: Long = at(9, 0, 5)) = fulizaStatus(listOf(borrowed to lent, at(10, 0, 9) to repaid))

    @Test fun whatFulizaTakesComesOffTheBalance() {
        val list = check(sms(paid, at(9, 0, 5)), sms(got, at(10, 0, 8)), sms(repaid, at(10, 0, 9)))
        assertTrue(list.all { it.trust == Trust.VERIFIED })
        val w = wallet(list, debtAndRepayment())
        assertEquals(28.0, w.balance!!, 0.001)
        assertEquals(372.0, w.took, 0.001)
        assertEquals(0.0, w.owed!!, 0.001)
        // The 370 lent for the payment isn't counted again when it's paid back the same day.
        val (into, out) = totals(list, debtAndRepayment(), at(0, 0))
        assertEquals(400.0, into, 0.001)
        assertEquals(502.0, out, 0.001)   // 500 paid, plus 372 repaid, less 370 lent
    }

    @Test fun anOlderDebtTakenFromTodaysMoneyIsMoneyOutToday() {
        val list = check(sms(got, at(10, 0, 8)), sms(repaid, at(10, 0, 9)))
        val (into, out) = totals(list, debtAndRepayment(borrowed = at(9, 0) - 86_400_000), at(0, 0))
        assertEquals(400.0, into, 0.001)
        assertEquals(372.0, out, 0.001)
    }

    @Test fun theBalanceHoldsHoweverTheRepaymentArrives() {
        val noBalance = repaid.substringBefore(" M-PESA balance is")
        val ownCode = repaid.replace("BBB0000002", "CCC0000003")
        val cases = listOf(
            "same code" to check(sms(paid, at(9, 0, 5)), sms(got, at(10, 0, 8)), sms(repaid, at(10, 0, 9))),
            "its own code" to check(sms(paid, at(9, 0, 5)), sms(got, at(10, 0, 8)), sms(ownCode, at(10, 0, 9))),
            "phone clock behind" to check(sms(paid, at(8, 57)), sms(got, at(9, 57)), sms(repaid, at(9, 57, 1))),
            "phone clock ahead" to check(sms(paid, at(9, 3)), sms(got, at(10, 3)), sms(repaid, at(10, 3, 1))),
            "its text first" to check(sms(paid, at(9, 0, 5)), sms(repaid, at(10, 0, 7)), sms(got, at(10, 0, 8))),
            "no balance in it" to check(sms(paid, at(9, 0, 5)), sms(got, at(10, 0, 8)), sms(noBalance, at(10, 0, 9))),
            "no balance, own code" to check(sms(paid, at(9, 0, 5)), sms(got, at(10, 0, 8)), sms(noBalance.replace("BBB0000002", "CCC0000003"), at(10, 0, 9)))
        )
        for ((case, list) in cases) {
            assertEquals(case, 28.0, wallet(list, null).balance!!, 0.001)
            assertTrue(case, list.all { it.trust == Trust.VERIFIED })
        }
    }

    @Test fun thePaymentAfterARepaymentWithNoBalanceStillAddsUp() {
        val next = "DDD0000004 Confirmed. Ksh20.00 sent to MARY W 0722000000 $day 11:00 AM. New M-PESA balance is Ksh8.00. Transaction cost, Ksh0.00."
        val list = check(
            sms(paid, at(9, 0, 5)), sms(got, at(10, 0, 8)), sms(repaid.substringBefore(" M-PESA balance is"), at(10, 0, 9)),
            sms(next, at(11, 0, 5))
        )
        assertEquals(Trust.VERIFIED, list.first().trust)
        assertEquals(8.0, wallet(list, null).balance!!, 0.001)
    }

    @Test fun moneyInWhileOwingIsShownAfterFulizaEvenBeforeItsText() {
        val w = wallet(check(sms(paid, at(9, 0, 5)), sms(got, at(10, 0, 8))), fulizaStatus(listOf(at(9, 0, 5) to lent)))
        assertEquals(28.0, w.balance!!, 0.001)
        assertEquals(372.0, w.took, 0.001)
        assertEquals(0.0, w.owed!!, 0.001)
    }

    @Test fun aPartRepaymentLeavesNothingAndTheRestOwed() {
        val got300 = got.replace("400.00", "300.00")
        val part = "BBB0000002 Confirmed. Ksh 300.00 from your M-PESA has been used to partially pay your outstanding Fuliza M-PESA amount. Available Fuliza M-PESA limit is Ksh 1,050.00. M-PESA balance is Ksh0.00."
        val w = wallet(
            check(sms(paid, at(9, 0, 5)), sms(got300, at(10, 0, 8)), sms(part, at(10, 0, 9))),
            fulizaStatus(listOf(at(9, 0, 5) to lent, at(10, 0, 9) to part))
        )
        assertEquals(0.0, w.balance!!, 0.001)
        assertEquals(72.0, w.owed!!, 0.001)
    }

    @Test fun payingFromAPositiveBalanceMeansNothingIsOwed() {
        val spent = "EEE0000005 Confirmed. Ksh10.00 sent to MARY W 0722000000 $day 11:00 AM. New M-PESA balance is Ksh18.00. Transaction cost, Ksh0.00."
        val w = wallet(check(sms(spent, at(11, 0, 5))), fulizaStatus(listOf(at(9, 0, 5) to lent)))
        assertEquals(18.0, w.balance!!, 0.001)
        assertEquals(0.0, w.owed!!, 0.001)
    }
}
