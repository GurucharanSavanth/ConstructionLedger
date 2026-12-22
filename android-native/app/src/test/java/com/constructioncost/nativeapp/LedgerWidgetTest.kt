package com.constructioncost.nativeapp

import com.constructioncost.nativeapp.domain.InstalmentRow
import com.constructioncost.nativeapp.domain.LedgerSummary
import com.constructioncost.nativeapp.domain.Money
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

class LedgerWidgetTest {
    private val today = LocalDate.of(2026, 12, 21) // a Monday
    private fun plan(id: String, title: String, paise: Long, due: String, paid: Long = 0, cancelled: Boolean = false) =
        InstalmentRow(id, "house", title, paise, due, paidPaise = paid, outstandingPaise = paise - paid, cancelled = cancelled)
    private val summary = LedgerSummary(recordedPaise = 88_570_050L, paidPaise = 61_190_000L, outstandingPaise = 32_380_050L)
    private val plans = listOf(plan("far", "Second instalment", 15_000_000L, "2027-01-08"), plan("late", "Masonry work 1", 7_500_000L, "2026-12-17"),
        plan("paid", "Already paid", 100L, "2026-12-01", paid = 100L), plan("gone", "Cancelled", 900L, "2026-12-02", cancelled = true))

    @Test fun hiddenAmountsCarryNoFigureAtAll() {
        val model = widgetModel("house", summary, plans, today, amounts = false)
        assertEquals(WidgetModel("house", "late", "Masonry work 1", "4 days overdue", "4 days overdue", true), model)
        assertNull(model.money)
        assertFalse("₹" in model.toString())
    }

    @Test fun shownAmountsAreTheLedgersPaise() {
        val money = widgetModel("house", summary, plans, today, amounts = true).money!!
        assertEquals(Money.format(32_380_050L), money.unpaid)
        assertEquals("${Money.format(7_500_000L)} late", money.late)
        assertEquals(634, money.settledPerMille)
        assertEquals("${Money.format(56_190_000L)} settled, ${Money.format(32_380_050L)} unpaid", money.spoken)
    }

    @Test fun nothingPlannedAndNothingRecorded() {
        val model = widgetModel("house", LedgerSummary(), emptyList(), today, amounts = true)
        assertEquals(WidgetModel("house", null, "No payments planned", "Nothing due", "Nothing due", false, model.money), model)
        assertEquals(WidgetMoney(Money.format(0L), null, null, "${Money.format(0L)} settled, ${Money.format(0L)} unpaid"), model.money)
    }

    @Test fun theNextDrawIsAtTheNextLocalMidnight() {
        val zone = ZoneId.of("Asia/Kolkata")
        assertEquals(ZonedDateTime.of(2026, 12, 22, 0, 0, 0, 0, zone).toInstant().toEpochMilli(), nextMidnight(today, zone))
    }

    @Test fun aDayOfSeveralWordsIsCutIntoTwoEvenLines() {
        assertEquals("Wednesday", twoLines("Wednesday"))
        assertEquals("Due\ntomorrow", twoLines("Due tomorrow"))
        assertEquals("Due in\n7 days", twoLines("Due in 7 days"))
        assertEquals("4 days\noverdue", twoLines("4 days overdue"))
    }

    @Test fun aWeekdayOnlyWhileItCanMeanOneDay() {
        fun day(due: String) = widgetModel("house", summary, listOf(plan("p", "Plan", 1L, due)), today, amounts = false).day
        assertEquals("1 day overdue", day("2026-12-20"))
        assertEquals("Due today", day("2026-12-21"))
        assertEquals("Due tomorrow", day("2026-12-22"))
        assertEquals("Wednesday", day("2026-12-23"))
        assertEquals("Sunday", day("2026-12-27"))
        assertEquals("Due in 7 days", day("2026-12-28"))
    }
}
