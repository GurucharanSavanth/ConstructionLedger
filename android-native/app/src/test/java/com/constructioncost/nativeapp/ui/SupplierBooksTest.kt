package com.constructioncost.nativeapp.ui

import com.constructioncost.nativeapp.domain.SupplierLine
import com.constructioncost.nativeapp.domain.SupplierTotal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SupplierBooksTest {
    private fun line(vendor: String?, id: String, billed: Long = 0, settled: Long = 0, free: Long = 0, type: String = if (billed != 0L) "EXPENSE" else "PAYMENT") =
        SupplierLine(vendor, type, id, "2026-01-01", id, billed, settled, free, false)

    private fun check(book: SupplierBook, billed: Long, settled: Long, unpaid: Long, paid: Long, free: Long) {
        assertEquals(billed, book.money.recordedPaise)
        assertEquals(settled, book.money.settledPaise)
        assertEquals(unpaid, book.money.unpaidPaise)
        assertEquals(paid, book.money.cashPaise)
        assertEquals(free, book.money.notOnBillPaise)
    }

    @Test fun eachSupplierIsBilledPaidAndOwedOnItsOwnLines() {
        val books = supplierBooks(listOf(
            line("steel", "bill", billed = 42_780_050), line("steel", "cash", settled = 30_000_000), line("steel", "advance", free = 5_000_000),
            line("ramesh", "cement", billed = 31_690_000), line("ramesh", "part", settled = 21_690_000),
            line(null, "survey", billed = 14_100_000), line(null, "survey-cash", settled = 4_500_000)))
        assertEquals(setOf("steel", "ramesh", null), books.keys)
        check(books.getValue("steel"), 42_780_050, 30_000_000, 12_780_050, 35_000_000, 5_000_000)
        check(books.getValue("ramesh"), 31_690_000, 21_690_000, 10_000_000, 21_690_000, 0)
        check(books.getValue(null), 14_100_000, 4_500_000, 9_600_000, 4_500_000, 0)
        assertEquals(listOf("bill", "cash", "advance"), books.getValue("steel").lines.map { it.id })
    }

    @Test fun refundsAndReversalsTakeTheMoneyBack() {
        val books = supplierBooks(listOf(line("a", "bill", billed = 10_001), line("a", "cash", settled = 6_000, free = 2_000),
            line("a", "refund", settled = -1_001, type = "REFUND"), line("a", "reversal", free = -2_000, type = "REVERSAL")))
        check(books.getValue("a"), 10_001, 4_999, 5_002, 4_999, 0)
    }

    @Test fun aPaymentThatAddsNothingStaysWithItsNamedSupplierOnly() {
        // Supplier a paid a bill that names nobody: the money is counted under the bill.
        val books = supplierBooks(listOf(line(null, "bill", billed = 500), line(null, "cash", settled = 500), line("a", "cash")))
        check(books.getValue("a"), 0, 0, 0, 0, 0)
        assertEquals(listOf("cash"), books.getValue("a").lines.map { it.id })
        // The same empty line under no supplier named would only be noise.
        val empty = supplierBooks(listOf(line("a", "bill", billed = 500), line("a", "cash", settled = 500), line(null, "cash")))
        assertNull(empty[null])
    }

    @Test fun totalsReadWithoutTheirLinesGiveTheSameFigures() {
        val books = supplierTotalBooks(listOf(SupplierTotal("a", 10_001, 4_999, 700), SupplierTotal(null, 0, 0, 0)))
        check(books.getValue("a"), 10_001, 4_999, 5_002, 5_699, 700)
        // No supplier named keeps its row even when its money nets to nothing.
        assertEquals(listOf<String?>(null), supplierRows(emptyList(), books).map { it.id })
    }

    @Test fun unnamedMoneyThatNetsToNothingKeepsItsRowAndItsHistory() {
        val books = supplierBooks(listOf(line(null, "cash", free = 3_000), line(null, "refund", free = -3_000, type = "REFUND")))
        val row = supplierRows(emptyList(), books).single()
        assertNull(row.id)
        assertEquals(0L, row.money.cashPaise)
        assertEquals(listOf("cash", "refund"), books.getValue(null).lines.map { it.id })
        // With nothing recorded under no supplier named there is no such row.
        assertEquals(0, supplierRows(emptyList(), supplierBooks(emptyList())).size)
    }
}
