package com.constructioncost.nativeapp.ui

import com.constructioncost.nativeapp.domain.Money
import java.time.LocalDate
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PaySlipsTest {
    private val bill = LinkedBill("TMT steel", 12_780_050L)
    private val plan = LinkedPlan("Masonry work 1", 7_500_000L)

    @Test fun aDraftOpensOnTheTabItsLinksSayItIsFor() {
        assertEquals(PayTab.BILL, payTabFor("bill", "plan"))
        assertEquals(PayTab.PLAN, payTabFor("", "plan"))
        assertEquals(PayTab.ADVANCE, payTabFor("", ""))
    }

    @Test fun thePaymentLimitIsTheSmallerOfTheBillAndThePlan() {
        assertEquals(7_500_000L, paymentLimit(bill, plan))
        assertEquals(12_780_050L, paymentLimit(bill, null))
        assertNull(paymentLimit(null, null))
        assertEquals("All that is due on Masonry work 1", paymentLimitWords(7_500_000L, null, plan))
        assertEquals("Up to ${Money.format(7_500_000L)} for this plan", paymentLimitWords(7_499_999L, null, plan))
        assertEquals("Up to ${Money.format(12_780_050L)} for this bill", paymentLimitWords(6_000_000L, bill, null))
        assertNull(paymentLimitWords(100L, null, null))
    }

    @Test fun applyingSaysAllOfTheAdvanceOnlyWhenTheAdvanceIsTheSmallerFigure() {
        assertEquals("Up to ${Money.format(5_000_000L)}, all of this advance", applyLimitWords(5_000_000L, 12_780_050L))
        assertEquals("Up to ${Money.format(12_780_050L)}, all that is unpaid on this bill", applyLimitWords(20_000_000L, 12_780_050L))
        assertEquals("Up to ${Money.format(5_000_000L)}, the full bill", correctionLimitWords(5_000_000L, 5_000_000L))
        assertEquals("Up to ${Money.format(4_999_999L)} on this bill", correctionLimitWords(4_999_999L, 5_000_000L))
    }

    @Test fun aBillAfterPayingMovesTheSamePaiseFromUnpaidToSettled() {
        val after = billAfter(42_780_050L, 30_000_000L, 12_780_050L, 6_000_000L)
        assertEquals(36_000_000L, after.settledPaise)
        assertEquals(6_780_050L, after.unpaidPaise)
        assertEquals(42_780_050L, after.totalPaise)
    }

    @Test fun leftOnAContractIsEachAmountLessWhatIsPaidOnIt() {
        val totals = contractTotals(listOf(8_250_000L, 8_250_000L, 8_250_000L, 8_250_000L), listOf(7_500_000L, 0L, 0L, 0L))
        assertEquals(33_000_000L, totals.sumPaise)
        assertEquals(7_500_000L, totals.paidPaise)
        assertEquals(25_500_000L, totals.leftPaise)
        assertEquals(4, totals.leftCount)
        assertEquals(3, contractTotals(listOf(1L, 1L, 1L, 1L), listOf(1L)).leftCount)
    }

    @Test fun aBillSlipShowsTheCashAndWhatStaysUnpaidOnly() {
        val slip = paymentSlip(PayTab.BILL, 6_000_000L, "Sri Balaji Steel", "Bank transfer", "NEFT 88213", "Payment for TMT steel",
            "15 December 2026", bill, null)
        assertEquals(listOf(MoneyKind.CASH to 6_000_000L, MoneyKind.UNPAID to 6_780_050L), slip.rows.map { it.kind to it.paise })
        assertEquals("For TMT steel", slip.rows[0].note)
        assertEquals("Paid to Sri Balaji Steel", slip.sub)
        assertEquals("One payment of ${Money.format(6_000_000L)}. Your cost does not change.", slip.note)
        assertEquals(listOf("Date" to "15 December 2026", "How" to "Bank transfer, NEFT 88213", "What for" to "Payment for TMT steel"), slip.facts)
    }

    @Test fun payingABillInFullLeavesNoUnpaidRow() {
        val slip = paymentSlip(PayTab.BILL, 12_780_050L, "", "", "", "", "15 December 2026", bill, null)
        assertEquals(listOf(MoneyKind.CASH), slip.rows.map { it.kind })
        assertEquals("Paid, no supplier named", slip.sub)
        assertEquals(listOf("Date" to "15 December 2026"), slip.facts)
    }

    @Test fun aPlanWithoutABillIsOnePaymentShownThreeWaysAndClaimsNoBill() {
        val slip = paymentSlip(PayTab.PLAN, 7_500_000L, "Suresh, mason", "UPI", "", "Payment for Masonry work 1", "15 December 2026", null, plan)
        assertEquals(listOf(MoneyKind.CASH, MoneyKind.PLAN, MoneyKind.FREE), slip.rows.map { it.kind })
        assertEquals("Paid by UPI", slip.rows[0].note)
        assertEquals("Paid in full", slip.rows[1].note)
        assertEquals("This is one payment of ${Money.format(7_500_000L)}, shown three ways. Your cost does not change.", slip.note)
        assertEquals(listOf("Date" to "15 December 2026", "What for" to "Payment for Masonry work 1"), slip.facts)
        val part = paymentSlip(PayTab.PLAN, 7_000_000L, "", "", "", "", "d", bill, plan)
        assertEquals("${Money.format(500_000L)} still due", part.rows[1].note)
        assertEquals("TMT steel, ${Money.format(5_780_050L)} still unpaid", part.rows[2].note)
    }

    @Test fun anAdvanceSlipSaysTheMoneyIsNotOnABill() {
        val slip = paymentSlip(PayTab.ADVANCE, 5_000_000L, "Sri Balaji Steel", "Bank transfer", "", "Advance for steel", "15 December 2026", null, null)
        assertEquals(listOf(MoneyKind.CASH to 5_000_000L, MoneyKind.FREE to 5_000_000L), slip.rows.map { it.kind to it.paise })
        assertEquals("By bank transfer", slip.rows[0].note)
        assertEquals(listOf("Date" to "15 December 2026", "What for" to "Advance for steel"), slip.facts)
    }

    @Test fun aLongScheduleFoldsItsTailIntoOneRowThatStillAddsUp() {
        val lines = (1..12).map { ContractLine("Work $it", "date $it", 2_500_000L) }
        val slip = contractSlip(30_000_000L, "Work", "", lines, "From 3 days before each")
        assertEquals(9, slip.rows.size)
        assertEquals("4 more instalments", slip.rows.last().title)
        assertEquals(10_000_000L, slip.rows.last().paise)
        assertEquals(30_000_000L, slip.rows.sumOf { it.paise })
        assertEquals("date 9 to date 12", slip.rows.last().note)
    }

    @Test fun aCorrectionShowsTheReversalAndTheNewPayment() {
        val slip = correctionSlip(8_000_000L, 8_250_000L, "2026-11-15", "2026-11-15", "Ramesh", "Receipt says so", "Bricks", 10_250_000L, Locale.ENGLISH)
        assertEquals(listOf(MoneyKind.REVERSED to -8_250_000L, MoneyKind.CASH to 8_000_000L), slip.rows.map { it.kind to it.paise })
        assertEquals("15 November 2026", slip.rows[0].note)
        assertEquals("Save correction", slip.save)
        assertEquals(listOf("Why" to "Receipt says so", "On the bill" to "Bricks", "Then unpaid" to Money.format(10_250_000L)), slip.facts)
    }

    @Test fun dueDatesAreWordedForPastAndFuture() {
        val today = LocalDate.of(2026, 12, 15)
        assertEquals("4 days overdue", planDueWords("2026-12-11", today, Locale.ENGLISH))
        assertEquals("In 3 days", planDueWords("2026-12-18", today, Locale.ENGLISH))
        assertEquals("Due today", planDueWords("2026-12-15", today, Locale.ENGLISH))
        assertEquals("Saturday, in 18 days", dueHint("2027-01-02", today, Locale.ENGLISH))
        assertEquals("Monday, yesterday", dueHint("2026-12-14", today, Locale.ENGLISH))
        assertEquals("From 30 December", reminderStartWords("2027-01-02", 3, Locale.ENGLISH))
        assertEquals("On the due date, 2 January", reminderStartWords("2027-01-02", 0, Locale.ENGLISH))
        assertNull(dueHint("soon", today, Locale.ENGLISH))
    }

    @Test fun aSavedLeadTimeStaysSelectableAndUntouched() {
        assertEquals(listOf("0", "1", "3", "7"), leadOptions("3").map { it.first })
        assertEquals(listOf("0", "1", "3", "7", "14"), leadOptions("14").map { it.first })
        assertEquals(listOf("0", "1", "3", "7"), leadOptions("").map { it.first })
    }

    @Test fun durationsReadAsHoursMinutesAndSeconds() {
        assertEquals("2 h 40 min 16 s", durationWords(9_616L))
        assertEquals("1 h 0 min 5 s", durationWords(3_605L))
        assertEquals("9 s", durationWords(9L))
        assertEquals("02:40:16", clockWords(9_616L))
    }
}
