package com.constructioncost.nativeapp.ui

import com.constructioncost.nativeapp.domain.ActivityRow
import com.constructioncost.nativeapp.domain.ExpenseFilter
import com.constructioncost.nativeapp.domain.InstalmentRow
import com.constructioncost.nativeapp.domain.JournalRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

class HomeActivityTest {
    private val today = LocalDate.of(2026, 3, 1)
    private val zone = ZoneId.of("Asia/Kolkata")

    @Test fun dueLabelsCountCalendarDaysAcrossMonthEnds() {
        assertEquals("1 day overdue", dueLabel("2026-02-28", today))
        assertEquals("29 days overdue", dueLabel("2026-01-31", today))
        assertEquals("Due today", dueLabel("2026-03-01", today))
        assertEquals("Due tomorrow", dueLabel("2026-03-02", today))
        assertEquals("Due in 30 days", dueLabel("2026-03-31", today))
        assertTrue(dueLabel("2026-04-01", today).startsWith("Due 1 "))
        assertEquals("not a date", dueLabel("not a date", today))
    }

    @Test fun removingOneActiveFilterKeepsTheOthers() {
        val filter = ExpenseFilter(query = "sand", fromDate = "2026-01-01", classificationId = "c", vendorId = "v", status = "OVERDUE", directClassification = true, postedOnly = true)
        val active = activeFilters(filter, { "Masonry" }, { "Ramesh" })
        assertEquals(listOf("Overdue planned payments", "Masonry (direct only)", "Ramesh"), active.take(3).map { it.first })
        assertEquals(4, active.size)
        assertEquals(filter.copy(classificationId = null, directClassification = false), active[1].second)
        assertEquals(ExpenseFilter(query = "sand", postedOnly = true),
            generateSequence(filter) { current -> activeFilters(current, { it }, { it }).firstOrNull()?.second }.last())
        for (shownByTab in listOf("PAYMENT", "BILLS", "OUTSTANDING")) assertTrue(activeFilters(ExpenseFilter(query = "sand", status = shownByTab), { it }, { it }).isEmpty())
    }

    private fun plan(id: String, due: String, paise: Long, paid: Long = 0, cancelled: Boolean = false) =
        InstalmentRow(id, "p", id, paise, due, paidPaise = paid, outstandingPaise = paise - paid, cancelled = cancelled)

    @Test fun dueBucketsHoldEveryOpenPlanOnceAndThirtyDaysStopsOnDayThirty() {
        val plans = listOf(plan("late", "2026-02-28", 100), plan("today", "2026-03-01", 1_000), plan("sixth", "2026-03-07", 10_000), plan("seventh", "2026-03-08", 100_000),
            plan("last", "2026-03-28", 1_000_000), plan("beyond", "2026-03-29", 10_000_000), plan("thirtieth", "2026-03-31", 20_000_000), plan("after", "2026-04-01", 40_000_000),
            plan("cancelled", "2026-03-02", 7, cancelled = true), plan("paid", "2026-03-02", 9, paid = 9), plan("part", "2026-03-15", 500, paid = 200))
        val buckets = dueBuckets(plans, today)
        assertEquals(listOf(100L, 11_000L, 100_000L, 300L, 1_000_000L, 70_000_000L), buckets.map { it.amountPaise })
        assertEquals(listOf(true, false, false, false, false, false), buckets.map { it.late })
        assertEquals("Late now" to "later on", buckets.first().label to buckets.last().label)
        // The heading's figure: today to day thirty, without the late, settled or cancelled ones.
        val soon = dueWithin(plans, today)
        assertEquals(listOf("today", "sixth", "seventh", "part", "last", "beyond", "thirtieth"), soon.map { it.id })
        assertEquals(31_111_300L, soon.sumOf { it.outstandingPaise })
    }

    @Test fun compactRupeesUseIndianUnits() {
        assertEquals(listOf("₹0", "₹950", "₹75K", "₹1.3L", "₹25L", "₹2.4Cr", "-₹1.5K"),
            listOf(0L, 95_000L, 7_500_000L, 12_780_050L, 250_000_000L, 2_400_000_000L, -150_000L).map(::compactRupees))
    }

    @Test fun plansGroupByDueDateWithSettledOnesLast() {
        fun row(id: String, due: String, paise: Long) = JournalRow(ActivityRow(id, "INSTALMENT", id, due, paise))
        val groups = planGroups(listOf(row("next", "2026-03-09", 5), row("closed", "2026-01-01", 0), row("late2", "2026-02-20", 5), row("late1", "2026-01-05", 5), row("today", "2026-03-01", 5)), today)
        assertEquals(listOf("Overdue" to listOf("late1", "late2"), "Due next" to listOf("today", "next"), "Closed" to listOf("closed")),
            groups.map { (label, rows) -> label to rows.map { it.event.id } })
    }

    @Test fun olderEntryDaysNameTheMonthAndTheYearOnlyWhenItDiffers() {
        fun row(id: String, year: Int) = JournalRow(ActivityRow(id, "NOTE", id, "2026-01-01",
            recordedAt = ZonedDateTime.of(year, 1, 15, 9, 0, 0, 0, zone).toInstant().toEpochMilli()))
        val month = java.time.format.DateTimeFormatter.ofPattern("MMMM").format(LocalDate.of(2026, 1, 15))
        assertEquals(listOf("Entered 15 $month", "Entered 15 $month 2025"), journalDays(listOf(row("a", 2026), row("b", 2025)), LedgerDate(today, zone)).map { it.first })
    }

    @Test fun journalGroupsByEntryDayInLocalTimeNotByBillDate() {
        fun row(id: String, billDate: String, day: Int, hour: Int, month: Int = 3) = JournalRow(ActivityRow(id, "EXPENSE", id, billDate,
            recordedAt = ZonedDateTime.of(2026, month, day, hour, 0, 0, 0, zone).toInstant().toEpochMilli()))
        // 01:00 in Kolkata is still the previous day in UTC.
        val rows = listOf(row("backdated", "2025-06-01", 1, 9), row("early", "2026-03-01", 1, 1), row("late", "2026-03-01", 28, 23, 2))
        val days = journalDays(rows, LedgerDate(today, zone))
        assertEquals(listOf("Entered today", "Entered yesterday"), days.map { it.first })
        assertEquals(listOf(listOf("backdated", "early"), listOf("late")), days.map { (_, entries) -> entries.map { it.event.id } })
    }

    @Test fun aRestoredFiveDigitYearIsNotOverdueInThePlanList() {
        fun row(id: String, due: String) = JournalRow(ActivityRow(id, "INSTALMENT", id, due, 5))
        val groups = planGroups(listOf(row("far", "+10000-01-01"), row("next", "2026-03-09"), row("late", "2026-01-05")), today)
        assertEquals(listOf("Overdue" to listOf("late"), "Due next" to listOf("next", "far")),
            groups.map { (label, rows) -> label to rows.map { it.event.id } })
    }

    @Test fun theCalendarHidesACancelledPlanButNotARecordThatSharesItsId() {
        fun event(id: String, type: String) = ActivityRow(id, type, id, "2026-03-01", 100)
        val events = listOf(event("shared", "EXPENSE"), event("shared", "PAYMENT"), event("shared", "INSTALMENT"), event("open", "INSTALMENT"))
        val plans = listOf(plan("shared", "2026-03-01", 100, cancelled = true), plan("open", "2026-03-01", 100))
        assertEquals(listOf("EXPENSE" to "shared", "PAYMENT" to "shared", "INSTALMENT" to "open"),
            calendarEvents(events, plans).map { it.type to it.id })
    }
}
