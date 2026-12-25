package com.constructioncost.nativeapp.data.repository

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.constructioncost.nativeapp.domain.*
import com.constructioncost.nativeapp.ui.supplierBooks
import com.constructioncost.nativeapp.ui.supplierTotalBooks
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SupplierStatementTest {
    private fun repository() = LedgerRepository.inMemory(InstrumentationRegistry.getInstrumentation().targetContext)

    private suspend fun LedgerRepository.bill(id: String, paise: Long, vendor: String?, project: String = "p") =
        saveExpense(ExpenseInput(id = id, projectId = project, description = "Bill $id", amountPaise = paise, date = "2026-01-01", vendorId = vendor))

    private suspend fun LedgerRepository.pay(id: String, paise: Long, vendor: String?, vararg on: Pair<String, Long>, plan: String? = null, project: String = "p") =
        savePayment(PaymentInput(id = id, projectId = project, amountPaise = paise, date = "2026-01-02", vendorId = vendor, reference = id,
            instalmentId = plan, allocations = on.map { PaymentAllocationInput(it.first, it.second) }))

    /** Every way money can meet a bill, across suppliers. */
    private suspend fun seed(repository: LedgerRepository) = with(repository) {
        saveProject(ProjectInfo("p", "Build"))
        saveProject(ProjectInfo("other", "Other build"))
        saveVendor(VendorInfo("a", "p", "Alpha"))
        saveVendor(VendorInfo("b", "p", "Beta"))
        saveVendor(VendorInfo("x", "other", "Elsewhere"))
        bill("a1", 100_000, "a"); bill("a2", 20_000, "a"); bill("b1", 50_000, "b"); bill("n1", 30_000, null)
        bill("ox", 99_999, "x", "other")

        pay("own", 40_000, "a", "a1" to 40_000)
        pay("advance", 15_000, "a")
        pay("unnamed-on-b", 10_000, null, "b1" to 10_000)
        pay("b-on-unnamed", 12_000, "b", "n1" to 7_000)
        pay("b-all-unnamed", 1_000, "b", "n1" to 1_000)
        pay("loose", 3_000, null)
        pay("refunded", 8_000, "a", "a1" to 8_000)
        refundPayment("refunded", 2_000, "Short load", "2026-01-03")
        saveInstalment(InstalmentInput(id = "plan", projectId = "p", title = "Milestone", amountPaise = 1_000, dueDate = "2026-02-01", vendorId = "a"))
        pay("planned", 1_000, "a", plan = "plan")
        pay("b-advance", 4_000, "b")
        reversePayment("b-advance", "Entered twice", "2026-01-03")
        // A bill that was paid, had the money taken back, and was then deleted.
        pay("on-deleted", 20_000, "a", "a2" to 20_000)
        reversePayment("on-deleted", "Wrong bill", "2026-01-03")
        deleteExpense("a2", expenseRow("a2")!!.revision)
        pay("elsewhere", 1_000, "x", project = "other")
    }

    /** Every supplier's own lines, each read by that supplier's statement. */
    private suspend fun LedgerRepository.allLines() = listOf("a", "b", null).flatMap { vendor -> supplierLines("p", vendor).first().filter { it.vendorId == vendor } }

    private fun figures(lines: List<SupplierLine>, vendor: String?): List<Long> {
        val money = supplierBooks(lines).getValue(vendor).money
        return listOf(money.recordedPaise, money.settledPaise, money.unpaidPaise, money.cashPaise, money.notOnBillPaise)
    }

    @Test fun billedPaidAndOwedPerSupplierCountEveryPaiseOnce() = runBlocking<Unit> {
        val repository = repository()
        try {
            seed(repository)
            val lines = repository.allLines()
            // Billed, settled, unpaid, paid, not on a bill.
            assertEquals(listOf(100_000L, 46_000L, 54_000L, 62_000L, 16_000L), figures(lines, "a"))
            assertEquals(listOf(50_000L, 10_000L, 40_000L, 15_000L, 5_000L), figures(lines, "b"))
            assertEquals(listOf(30_000L, 8_000L, 22_000L, 11_000L, 3_000L), figures(lines, null))
            assertEquals(setOf("a", "b", null), supplierBooks(lines).keys)
            // The list of suppliers is totalled without reading the lines, and says the same.
            assertEquals(setOf(SupplierTotal("a", 100_000, 46_000, 16_000), SupplierTotal("b", 50_000, 10_000, 5_000), SupplierTotal(null, 30_000, 8_000, 3_000)),
                repository.supplierTotals("p").first().toSet())
            assertEquals(supplierBooks(lines).mapValues { it.value.money }, supplierTotalBooks(repository.supplierTotals("p").first()).mapValues { it.value.money })

            // All suppliers together are exactly the project's books.
            val summary = repository.summary("p").first()
            val books = supplierBooks(lines).values.map { it.money }
            assertEquals(180_000L, summary.recordedPaise)
            assertEquals(116_000L, summary.outstandingPaise)
            assertEquals(88_000L, summary.paidPaise)
            assertEquals(summary.recordedPaise, Money.sum(books.map { it.recordedPaise }))
            assertEquals(summary.outstandingPaise, Money.sum(books.map { it.unpaidPaise }))
            assertEquals(summary.paidPaise, Money.sum(books.map { it.cashPaise }))
            // And each supplier owes what Today says it does.
            repository.vendors("p").first().forEach {
                assertEquals(it.name, it.outstandingPaise, supplierBooks(lines).getValue(it.id).money.unpaidPaise)
            }
        } finally { repository.close() }
    }

    @Test fun eachLineSaysWhereItsMoneyIsCounted() = runBlocking<Unit> {
        val repository = repository()
        try {
            seed(repository)
            val lines = repository.allLines()
            fun of(vendor: String?, id: String) = lines.single { it.vendorId == vendor && it.id == id }

            // Beta's payment settled a bill that names nobody: that part sits with the bill, the rest stays Beta's.
            assertEquals(0L to 5_000L, of("b", "b-on-unnamed").let { it.settledPaise to it.freePaise })
            assertEquals(7_000L to 0L, of(null, "b-on-unnamed").let { it.settledPaise to it.freePaise })
            // Nothing of this one is Beta's to count, yet Beta still shows the payment.
            assertEquals(0L to 0L, of("b", "b-all-unnamed").let { it.settledPaise to it.freePaise })
            // A payment with no supplier that settled Beta's bill is Beta's.
            assertEquals(10_000L, of("b", "unnamed-on-b").settledPaise)
            assertTrue(lines.none { it.vendorId == null && it.id == "unnamed-on-b" })
            assertEquals(-2_000L, lines.single { it.type == "REFUND" }.let { assertEquals("a", it.vendorId); assertEquals("Short load", it.title); it.settledPaise })
            assertEquals(mapOf("a" to -20_000L, "b" to 0L), lines.filter { it.type == "REVERSAL" }.associate { it.vendorId!! to it.settledPaise })
            assertEquals(mapOf("a" to 0L, "b" to -4_000L), lines.filter { it.type == "REVERSAL" }.associate { it.vendorId!! to it.freePaise })
            assertTrue(of("a", "planned").planned)
            assertTrue(!of("a", "advance").planned)
            // A deleted bill is not billed, and the money on it nets to nothing.
            assertTrue(lines.none { it.type == "EXPENSE" && it.id == "a2" })
            assertEquals(20_000L, of("a", "on-deleted").settledPaise)
            // Bills lead their day, and a payment counted under two suppliers is there with both parts, but no other supplier's records are.
            assertEquals(listOf("a" to "a1", "a" to "advance", "a" to "on-deleted", "a" to "own", "a" to "planned", "a" to "refunded"),
                repository.supplierLines("p", "a").first().filter { it.type in setOf("EXPENSE", "PAYMENT") }.map { it.vendorId to it.id })
            assertEquals(listOf("b" to "b1", "b" to "b-advance", null to "b-all-unnamed", "b" to "b-all-unnamed", null to "b-on-unnamed", "b" to "b-on-unnamed", "b" to "unnamed-on-b"),
                repository.supplierLines("p", "b").first().filter { it.type != "REVERSAL" }.map { it.vendorId to it.id })
            // Nothing from another project is read.
            assertTrue(lines.none { it.vendorId == "x" || it.id == "elsewhere" })
            assertEquals(listOf("ox" to 99_999L, "elsewhere" to 0L), repository.supplierLines("other", "x").first().map { it.id to it.billedPaise })
        } finally { repository.close() }
    }

    @Test fun unnamedMoneyTakenBackInFullStillHasItsRow() = runBlocking<Unit> {
        val repository = repository()
        try {
            repository.saveProject(ProjectInfo("p", "Build"))
            assertEquals(emptyList<SupplierTotal>(), repository.supplierTotals("p").first())
            repository.pay("loose", 3_000, null)
            repository.reversePayment("loose", "Entered twice", "2026-01-03")
            assertEquals(listOf(SupplierTotal(null, 0, 0, 0)), repository.supplierTotals("p").first())
            assertEquals(listOf(3_000L, -3_000L), repository.supplierLines("p", null).first().map { it.freePaise })
        } finally { repository.close() }
    }
}
