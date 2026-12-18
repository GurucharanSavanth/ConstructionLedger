package com.constructioncost.nativeapp.data.repository

import com.constructioncost.nativeapp.domain.SupplierLine
import org.junit.Assert.assertEquals
import org.junit.Test

class StatementOrderTest {
    private fun line(id: String, date: String, type: String = "EXPENSE") = SupplierLine("v", type, id, date, id, 0, 0, 0, false)

    @Test fun datesOutsideFourDigitYearsOrderByDayNotByText() {
        val lines = listOf(line("far", "+10000-01-01"), line("now", "2026-03-01"), line("old", "0001-01-01"), line("bc", "-0001-06-01"), line("edge", "9999-12-31"))
        assertEquals(listOf("bc", "old", "now", "edge", "far"), statementOrder(lines).map { it.id })
    }

    @Test fun sameDayShowsBillFirstThenIdsInSqliteByteOrder() {
        val lines = listOf(line("b", "2026-03-01", "PAYMENT"), line("z", "2026-03-01"), line("a", "2026-03-01", "REFUND"), line("m", "2026-03-01"), line("\uD83D\uDE00", "2026-03-01"), line("\uFF5E", "2026-03-01"))
        // U+FF5E has the smaller UTF-8 bytes but the larger UTF-16 unit.
        assertEquals(listOf("m", "z", "\uFF5E", "\uD83D\uDE00", "a", "b"), statementOrder(lines).map { it.id })
    }
}
