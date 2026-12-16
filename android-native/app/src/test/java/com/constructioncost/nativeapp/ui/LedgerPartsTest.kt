package com.constructioncost.nativeapp.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class LedgerPartsTest {
    @Test fun settledMoneyBelongsToBothBillsAndCash() {
        // ₹8,85,700.50 of bills, ₹3,23,800.50 unpaid, ₹6,11,900 cash out.
        val split = moneySplit(88_570_050L, 32_380_050L, 61_190_000L)
        assertEquals(56_190_000L, split.settledPaise)
        assertEquals(32_380_050L, split.unpaidPaise)
        assertEquals(5_000_000L, split.notOnBillPaise)
        assertEquals(split.recordedPaise, split.settledPaise + split.unpaidPaise)
        assertEquals(split.cashPaise, split.settledPaise + split.notOnBillPaise)
        assertEquals(0.63441, split.settledFraction, 0.00001)
        assertEquals(0.15442, split.notOnBillFraction, 0.00001)
    }

    @Test fun cashBeforeAnyBillIsAllNotOnABill() {
        val split = moneySplit(0L, 0L, 5_000_001L)
        assertEquals(0L, split.settledPaise)
        assertEquals(5_000_001L, split.notOnBillPaise)
        assertEquals(0.0, split.settledFraction, 0.0)
        assertEquals(0.0, split.notOnBillFraction, 0.0)
    }

    @Test fun refundsBelowSettledKeepTheFigureAndClampOnlyTheDrawing() {
        val split = moneySplit(100_000L, 25_000L, 74_999L)
        assertEquals(75_000L, split.settledPaise)
        assertEquals(-1L, split.notOnBillPaise)
        assertEquals(0.75, split.settledFraction, 0.0)
        assertEquals(0.0, split.notOnBillFraction, 0.0)
        assertEquals(1.0, moneySplit(100L, 100L, 900L).notOnBillFraction, 0.0)
    }

    @Test fun emptyLedgerDrawsNothing() {
        assertEquals(MoneySplit(0L, 0L, 0L, 0L, 0L, 0.0, 0.0), moneySplit(0L, 0L, 0L))
    }

    @Test(expected = ArithmeticException::class) fun overflowIsAnErrorRatherThanAWrongFigure() {
        moneySplit(1L, 0L, Long.MIN_VALUE)
    }
}
