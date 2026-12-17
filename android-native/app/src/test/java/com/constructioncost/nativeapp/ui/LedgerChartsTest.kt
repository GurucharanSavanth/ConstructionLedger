package com.constructioncost.nativeapp.ui

import com.constructioncost.nativeapp.domain.MonthlyRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LedgerChartsTest {
    @Test fun cashMonthsKeepOnlyLastTwelveRecordedMonthsIncludingZeroAndReturns() {
        val rows = (1..12).map { MonthlyRow("2024-${it.toString().padStart(2, '0')}", 0, it * 100L) } +
            listOf(MonthlyRow("2025-04", 0, -501), MonthlyRow("2025-08", 0, 0))
        val selected = cashChartMonths(rows.reversed())
        assertEquals(12, selected.size)
        assertEquals("2024-03", selected.first().month)
        assertEquals(listOf("2025-04", "2025-08"), selected.takeLast(2).map { it.month })
        assertEquals(listOf(-501L, 0L), selected.takeLast(2).map { it.paidPaise })
        assertTrue(cashChartMonths(emptyList()).isEmpty())
    }

    @Test fun cashPlotUsesSharedZeroBaselineForSignedNetCashWithoutOverflow() {
        assertEquals(0f, cashChartY(200, -100, 200), 0f)
        assertEquals(2f / 3f, cashChartY(0, -100, 200), .00001f)
        assertEquals(1f, cashChartY(-100, -100, 200), 0f)
        assertEquals(1f, cashChartY(0, 0, 0), 0f)
        assertEquals(0f, cashChartY(0, -100, 0), 0f)
        assertEquals(.5f, cashChartY(0, Long.MIN_VALUE, Long.MAX_VALUE), .00001f)
    }

    @Test fun cumulativeCostFillsQuietMonthsAndKeepsExactPaise() {
        val rows = listOf(MonthlyRow("2026-03", 250, 0), MonthlyRow("2025-12", 100, 40), MonthlyRow("2026-01", 0, 60))
        assertEquals(listOf("2025-12" to 100L, "2026-01" to 100L, "2026-02" to 100L, "2026-03" to 350L),
            cumulativeCost(rows).map { it.first.toString() to it.second })
        assertTrue(cumulativeCost(emptyList()).isEmpty())
    }

    @Test fun fiveDigitYearMonthsComeAfterFourDigitOnes() {
        val rows = listOf(MonthlyRow("+10000-01", 200, 20), MonthlyRow("9999-12", 100, 10))
        assertEquals(listOf("9999-12", "+10000-01"), cashChartMonths(rows).map { it.month })
        assertEquals(listOf("9999-12" to 100L, "+10000-01" to 300L), cumulativeCost(rows).map { it.first.toString() to it.second })
    }
}
