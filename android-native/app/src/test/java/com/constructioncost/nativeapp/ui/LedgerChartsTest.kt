package com.constructioncost.nativeapp.ui

import com.constructioncost.nativeapp.domain.MonthlyRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Year
import java.time.YearMonth
import java.util.Locale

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
        // The month text restored dates are stored with, not YearMonth.toString(), which drops the plus.
        assertEquals(listOf("9999-12" to 100L, "+10000-01" to 300L), cumulativeCost(rows).map { monthKey(it.first) to it.second })
    }

    @Test fun aYearIsNamedWhereItChangesEvenWhenMonthsAreMissing() {
        // The chart has no column for a month without records, so December 2026 can stand right after November 2025.
        val months = listOf("2025-10", "2025-11", "2026-12", "2027-01", "2027-03").map(YearMonth::parse)
        assertEquals(listOf("2025", "", "2026", "2027", ""), chartYears(months))
        assertEquals("December 2026", monthWords(YearMonth.of(2026, 12), 2027, Locale.ENGLISH))
        assertEquals("December", monthWords(YearMonth.of(2026, 12), 2026, Locale.ENGLISH))
    }

    @Test fun monthKeyMatchesStoredMonthText() {
        assertEquals("+10000-01", monthKey(YearMonth.of(10000, 1)))
        assertEquals("2026-03", monthKey(YearMonth.of(2026, 3)))
        assertEquals("0999-12", monthKey(YearMonth.of(999, 12)))
        assertEquals("-0001-05", monthKey(YearMonth.of(-1, 5)))
    }

    @Test fun previousMonthIsFoundAcrossTheFiveDigitYearBoundary() {
        val rows = listOf(MonthlyRow("+10000-02", 5, 0), MonthlyRow("+10000-01", 7, 0), MonthlyRow("9999-12", 9, 0))
        assertEquals("+10000-01", previousMonthRow(rows, YearMonth.parse("+10000-02"))?.month)
        assertEquals("9999-12", previousMonthRow(rows, YearMonth.parse("+10000-01"))?.month)
        assertNull(previousMonthRow(rows, YearMonth.parse("9999-12")))
    }

    @Test fun previousMonthOfTheSmallestMonthIsNoneInsteadOfAnError() {
        val smallest = YearMonth.of(Year.MIN_VALUE, 1)
        assertNull(previousMonthRow(listOf(MonthlyRow(monthKey(smallest), 1, 0)), smallest))
    }

    @Test fun farApartMonthsAreNotAllBuilt() {
        // Two restored dates a million years apart used to build every month between them.
        val rows = listOf(MonthlyRow("2026-01", 100, 0), MonthlyRow("+999999999-12", 50, 0), MonthlyRow("0000-01", 25, 0))
        assertEquals(listOf("0000-01" to 25L, "2026-01" to 125L, "+999999999-12" to 175L),
            cumulativeCost(rows).map { monthKey(it.first) to it.second })
    }

    @Test fun largestMonthNeedsNoStepPastItsEnd() {
        val largest = YearMonth.of(Year.MAX_VALUE, 12)
        val rows = listOf(MonthlyRow(monthKey(largest), 40, 0), MonthlyRow(monthKey(largest.minusMonths(2)), 60, 0))
        assertEquals(listOf(60L, 60L, 100L), cumulativeCost(rows).map { it.second })
        assertEquals(largest, cumulativeCost(rows).last().first)
        assertEquals(listOf(largest.minusMonths(2).toString(), largest.minusMonths(1).toString(), largest.toString()), cumulativeCost(rows).map { it.first.toString() })
    }

    @Test fun quietMonthsAreFilledWithinTheSharedBudgetOnly() {
        val start = YearMonth.of(2000, 1)
        fun points(vararg gaps: Long): List<Pair<YearMonth, Long>> {
            var at = start
            val rows = mutableListOf(MonthlyRow(monthKey(at), 10, 0))
            gaps.forEach { at = at.plusMonths(it + 1); rows += MonthlyRow(monthKey(at), 5, 0) }
            return cumulativeCost(rows)
        }
        // A gap of exactly the budget is drawn whole; one more quiet month is skipped.
        assertEquals(MAX_FILLED_MONTHS.toInt() + 2, points(MAX_FILLED_MONTHS).size)
        assertEquals(listOf(10L, 15L), points(MAX_FILLED_MONTHS + 1).map { it.second })
        // Gaps share the budget: the first fits, the second no longer does, and a small one after it still fits.
        val half = MAX_FILLED_MONTHS / 2 + 100
        // Bills, the first gap whole, the second gap skipped, then the three quiet months of the last gap.
        assertEquals(half.toInt() + 7, points(half, half, 3).size)
    }

    @Test fun twoRowsForTheSameMonthAddUp() {
        assertEquals(listOf(300L), cumulativeCost(listOf(MonthlyRow("2026-01", 100, 0), MonthlyRow("2026-01", 200, 0))).map { it.second })
    }
}
