package com.constructioncost.nativeapp.ui

import com.constructioncost.nativeapp.domain.ExpenseFilter
import com.constructioncost.nativeapp.domain.InstalmentRow
import com.constructioncost.nativeapp.domain.PaymentRow
import com.constructioncost.nativeapp.domain.typedDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.time.LocalDate

class LedgerScreenTest {
    @Test fun aStoredReferenceReadsWithoutItsLabels() {
        assertEquals("UPI, 1234", plainReference("Method: UPI · Reference: 1234"))
        assertEquals("UPI", plainReference("Method: UPI"))
        assertEquals("1234", plainReference("Reference: 1234"))
        assertEquals("Cheque 55", plainReference("Cheque 55"))
    }

    private fun cash(id: String, paise: Long, kind: String = "PAYMENT", vendor: String? = null, allocated: Long = 0, original: String? = null) =
        PaymentRow(id, "p", paise, "2026-03-01", vendorId = vendor, kind = kind, allocatedPaise = allocated, originalPaymentId = original)

    // Newest first, as the repository returns them.
    private val payments = listOf(cash("refund", 1_000_000, "REFUND", "steel", original = "advance"), cash("reversal", 45_000, "REVERSAL", original = "wrong"),
        cash("advance", 5_000_000, vendor = "steel", allocated = 2_000_000), cash("cement", 13_440_000, vendor = "ramesh", allocated = 13_440_000), cash("wrong", 45_000))

    @Test fun runningTotalIsNetOfRefundsAndReversalsAndTheNewestLineCarriesTheSum() {
        val lines = cashLines(cashRows(payments, advanceBalances(payments), "ALL"))
        assertEquals(listOf("refund", "reversal", "advance", "cement", "wrong"), lines.map { it.payment.id })
        assertEquals(listOf(-1_000_000L, -45_000L, 5_000_000L, 13_440_000L, 45_000L), lines.map { it.paise })
        assertEquals(listOf(17_440_000L, 18_440_000L, 18_485_000L, 13_485_000L, 45_000L), lines.map { it.totalPaise })
    }

    @Test fun eachCashChipTotalsOnlyWhatItLists() {
        val balances = advanceBalances(payments)
        fun lines(chip: String) = cashLines(cashRows(payments, balances, chip)).map { it.payment.id to it.paise }
        // 5,000,000 less 2,000,000 on a bill and the 1,000,000 returned; the reversed payment has nothing left.
        assertEquals(listOf("advance" to 2_000_000L), lines("FREE"))
        assertEquals(listOf("refund" to -1_000_000L, "reversal" to -45_000L), lines("REFUNDS"))
        assertEquals(listOf("refund" to -1_000_000L, "advance" to 5_000_000L), lines("v:steel"))
        assertEquals(listOf("reversal" to -45_000L, "wrong" to 45_000L), lines("v:"))
        assertEquals(4_000_000L, cashLines(cashRows(payments, balances, "v:steel")).first().totalPaise)
        assertEquals(emptyList<Pair<String, Long>>(), lines("v:nobody"))
    }

    @Test fun aSameDayRefundSitsAboveItsPaymentSoTheTotalNeverDips() {
        // The payment is listed first and the refund's id sorts after it, as a random id can.
        val rows = listOf(cash("a-paid", 100_000), cash("z-refund", 40_000, "REFUND", original = "a-paid"))
        val lines = cashLines(cashRows(rows, advanceBalances(rows), "ALL"))
        assertEquals(listOf("z-refund", "a-paid"), lines.map { it.payment.id })
        assertEquals(listOf(60_000L, 100_000L), lines.map { it.totalPaise })
    }

    @Test fun aNewDurationReplacesTheOldOneAndKeepsWhatWasWrittenAroundIt() {
        assertEquals("Slab\nLeft early\nWork duration: 5 seconds", timedNote("Slab\nWork duration: 600 seconds\nLeft early", 5))
        assertEquals("\nWork duration: 5 seconds", timedNote("Work duration: 600 seconds", 5))
        assertEquals("Slab", timedNote("Slab\nWork duration: 600 seconds", null))
        assertEquals("Work duration: about 5 seconds", timedNote("Work duration: about 5 seconds", null))
        assertEquals(600L, workSeconds("Slab\nWork duration: 600 seconds\nLeft early"))
    }

    @Test fun aWorkLogSaysItsTimedDurationOnceItIsAMinute() {
        assertEquals("Work log, 2 h 40 min", workSays("Slab curing\nWork duration: 9600 seconds"))
        assertEquals("Work log, 40 min", workSays("Work duration: 2459 seconds"))
        assertEquals("Work log", workSays("Work duration: 59 seconds"))
        assertEquals("Work log", workSays("Water twice a day"))
        assertEquals("Work log", workSays(null))
    }

    @Test fun askingAllForOverduePlansDropsWhatOnlyBillsHave() {
        val narrowed = ExpenseFilter(query = "cement", fromDate = "2026-01-01", toDate = "2026-02-01", classificationId = "head", vendorId = "steel",
            status = "OVERDUE", sort = "DATE_ASC", directClassification = true, materialName = "Sand", missingVendor = true, postedOnly = true, costNature = "Labour")
        assertEquals(ExpenseFilter(query = "cement", fromDate = "2026-01-01", toDate = "2026-02-01", status = "OVERDUE", sort = "DATE_ASC"), allFilter(narrowed))
        // Settled lists bills as well, so their cost head still narrows it.
        assertEquals(narrowed.copy(status = "SETTLED"), allFilter(narrowed.copy(status = "SETTLED")))
    }

    @Test fun aTypedDateNeedsAFourDigitYear() {
        assertNull(filterError(ExpenseFilter(fromDate = "0000-01-01", toDate = "9999-12-31")))
        assertEquals("Enter a valid from date.", filterError(ExpenseFilter(fromDate = "+10000-01-01")))
        assertEquals("Enter a valid to date.", filterError(ExpenseFilter(toDate = "-0001-12-31")))
        assertEquals(LocalDate.of(2024, 2, 29), typedDate("2024-02-29"))
        assertThrows(IllegalArgumentException::class.java) { typedDate("+10000-01-01") }
    }

    private val today = LocalDate.of(2026, 3, 1)
    private fun plan(id: String, due: String, paise: Long, paid: Long = 0, cancelled: Boolean = false, remind: Boolean = false) =
        InstalmentRow(id, "p", id, paise, due, paidPaise = paid, outstandingPaise = paise - paid, cancelled = cancelled, remind = remind)

    @Test fun schedulesHoldEveryPlanOnceWithPaidAndCancelledOnesClosed() {
        val plans = listOf(plan("late", "2026-02-25", 100), plan("today", "2026-03-01", 200), plan("day30", "2026-03-31", 300), plan("day31", "2026-04-01", 400),
            plan("paid", "2026-02-01", 500, paid = 500), plan("cancelled", "2026-03-05", 600, cancelled = true), plan("part", "2026-03-02", 700, paid = 200))
        val groups = scheduleGroups(plans, today)
        assertEquals(listOf("Overdue" to listOf("late"), "Due in 30 days" to listOf("today", "part", "day30"), "Later" to listOf("day31"),
            "Closed" to listOf("cancelled", "paid")), groups.map { (label, rows) -> label to rows.map { it.id } })
        assertEquals(plans.size, groups.sumOf { it.second.size })
        assertEquals(emptyList<Any>(), scheduleGroups(emptyList(), today))
    }

    @Test fun scheduleNotesSayWhenAndWhetherAReminderIsOn() {
        assertEquals("4 days overdue", scheduleNote(plan("a", "2026-02-25", 1), today, true))
        assertEquals("Today", scheduleNote(plan("a", "2026-03-01", 1), today, true))
        assertEquals("Tomorrow", scheduleNote(plan("a", "2026-03-02", 1), today, true))
        assertEquals("In 3 days, reminder on", scheduleNote(plan("a", "2026-03-04", 1, remind = true), today, true))
        // A plan's own reminder does nothing while reminders are off.
        assertEquals("In 58 days", scheduleNote(plan("a", "2026-04-28", 1, remind = true), today, false))
        assertEquals("Paid", scheduleNote(plan("a", "2026-03-04", 1, paid = 1, remind = true), today, true))
        assertEquals("Cancelled", scheduleNote(plan("a", "2026-03-04", 1, cancelled = true), today, true))
    }

    @Test fun everyCriterionOpensTheViewThatAnswersIt() {
        listOf("BILLS", "OUTSTANDING", "UNPAID", "PARTIAL", "PAID", "UNCLASSIFIED", "UNCLASSIFIED_WORK", "UNCLASSIFIED_PLACE").forEach {
            assertEquals(it, "BILLS", ledgerView(ExpenseFilter(status = it)))
        }
        listOf(ExpenseFilter(classificationId = "c"), ExpenseFilter(vendorId = "v"), ExpenseFilter(missingVendor = true),
            ExpenseFilter(materialName = "Sand"), ExpenseFilter(costNature = "Labour")).forEach { assertEquals("BILLS", ledgerView(it)) }
        // After a save, and for plans, the list of everything.
        listOf("ALL", "OVERDUE", "SETTLED").forEach { assertEquals("ALL", ledgerView(ExpenseFilter(status = it))) }
        assertEquals("CASH", ledgerView(ExpenseFilter(status = "PAYMENT")))
    }

    @Test fun billQueriesOnlyEverSeeStatusesTheyUnderstandAndOnlyPostedBills() {
        fun asked(status: String) = billsFilter(ExpenseFilter(status = status))
        assertEquals(listOf("ALL", "ALL", "ALL", "PAID", "OUTSTANDING", "UNCLASSIFIED_WORK"),
            listOf("BILLS", "PAYMENT", "OVERDUE", "SETTLED", "OUTSTANDING", "UNCLASSIFIED_WORK").map { asked(it).status })
        assertEquals(true, asked("ALL").postedOnly)
    }

    @Test fun onlyAFilterThatLeavesBillsOutIsSaidToBeUnusedByTheGroups() {
        listOf(ExpenseFilter(), ExpenseFilter(sort = "AMOUNT_DESC"), ExpenseFilter(status = "BILLS"), ExpenseFilter(postedOnly = true)).forEach {
            assertEquals("$it", false, narrowsBills(it))
        }
        listOf(ExpenseFilter(query = "sand"), ExpenseFilter(fromDate = "2026-12-01"), ExpenseFilter(toDate = "2026-12-24"), ExpenseFilter(status = "OUTSTANDING"),
            ExpenseFilter(vendorId = "v"), ExpenseFilter(classificationId = "c")).forEach { assertEquals("$it", true, narrowsBills(it)) }
    }

    @Test fun aDayNamesItsYearOnlyWhenItIsNotThisYear() {
        val month = java.time.format.DateTimeFormatter.ofPattern("MMM").format(LocalDate.of(2026, 1, 5))
        assertEquals("5 $month", dayWords("2026-01-05", today))
        assertEquals("5 $month 2025", dayWords("2025-01-05", today))
        assertEquals("5 $month\n2027", dayWords("2027-01-05", today, "\n"))
        assertEquals("not a date", dayWords("not a date", today))
    }

    @Test fun theFilterWaitsForItsProjectAndIsDroppedForAnother() {
        val saved = LedgerNav(owner = "house", view = "BILLS", parent = "walls", recents = "sand", filter = ExpenseFilter(vendorId = "v"))
        // After process death the project is blank until the ledger has loaded.
        assertEquals(saved, saved.forProject(""))
        assertEquals(saved, saved.forProject("house"))
        val other = saved.forProject("shop")
        assertEquals("shop", other.owner)
        assertEquals(ExpenseFilter(), other.filter)
        assertNull(other.parent)
        assertEquals("", other.recents)
        // Going back does not bring the old filter with it.
        assertEquals(ExpenseFilter(), other.forProject("house").filter)
    }

    @Test fun leavingAViewKeepsSearchDatesAndSortButNothingThatOnlyDescribesBills() {
        val bills = LedgerNav(view = "BILLS", grouped = true, filter = ExpenseFilter("sand", "2026-01-01", "2026-02-01", "c", "v", "OUTSTANDING", "AMOUNT_DESC"))
        assertEquals(bills.copy(grouped = false), bills.switchTo("BILLS"))
        val all = bills.switchTo("ALL")
        assertEquals("ALL", all.view)
        assertEquals(ExpenseFilter("sand", "2026-01-01", "2026-02-01", sort = "AMOUNT_DESC"), all.filter)
    }

    @Test fun invalidDatesAreReportedInsteadOfQueried() {
        assertNull(filterError(ExpenseFilter(fromDate = "2026-01-01", toDate = "2026-01-01")))
        assertEquals("Enter a valid from date.", filterError(ExpenseFilter(fromDate = "1 Jan")))
        assertEquals("From date must be before to date.", filterError(ExpenseFilter(fromDate = "2026-02-01", toDate = "2026-01-01")))
        assertEquals("Search must be 200 characters or less.", filterError(ExpenseFilter(query = "x".repeat(201))))
    }

    @Test fun restoredFiveDigitYearsAreOrderedAsDaysNotAsText() {
        // As text "+10000" sorts before every four-digit year.
        val plans = listOf(plan("far", "+10000-01-01", 100), plan("late", "2026-02-25", 200), plan("soon", "2026-03-05", 300),
            plan("far-paid", "+10000-01-01", 400, paid = 400), plan("old-paid", "2026-02-01", 500, paid = 500))
        assertEquals(listOf("late", "soon", "far"), openPlans(plans).map { it.id })
        assertEquals(listOf("Overdue" to listOf("late"), "Due in 30 days" to listOf("soon"), "Later" to listOf("far"), "Closed" to listOf("far-paid", "old-paid")),
            scheduleGroups(plans, today).map { (label, rows) -> label to rows.map { it.id } })
        val lines = cashLines(listOf(PaymentRow("far", "p", 100, "+10000-01-01") to 100L, cash("now", 200) to 200L))
        assertEquals(listOf("far", "now"), lines.map { it.payment.id })
        assertEquals(listOf(300L, 200L), lines.map { it.totalPaise })
    }
}
