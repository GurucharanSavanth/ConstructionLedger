package com.constructioncost.nativeapp.domain

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class InstalmentRemindersTest {
    @Test fun remindersRespectLeadDaysUnpaidBalanceAndCancellation() {
        val today = LocalDate.of(2026, 10, 13)
        val plan = InstalmentRow("plan", "project", "Concrete", 2500000, "2026-10-20", remind = true, reminderDays = 7)
        assertTrue(reminderEligible(plan, today))
        assertFalse(reminderEligible(plan.copy(reminderDays = 3), today))
        assertTrue(reminderEligible(plan.copy(dueDate = "2026-10-13", reminderDays = 0), today))
        assertFalse(reminderEligible(plan.copy(dueDate = "2026-10-14", reminderDays = 0), today))
        assertTrue(reminderEligible(plan.copy(dueDate = "2026-10-12", reminderDays = 0), today))
        assertFalse(reminderEligible(plan.copy(remind = false), today))
        assertFalse(reminderEligible(plan.copy(cancelled = true), today))
        assertFalse(reminderEligible(plan.copy(paidPaise = 2500000, outstandingPaise = 0), today))
    }

    private fun due(range: IntRange) = range.map { "due-%02d".format(it) }
    private fun alerts(ids: List<String>) = ids.map { ReminderAlert(it, "project", "Plan $it") }
    private fun refresh(all: List<String>, showing: Set<String>, sent: Set<String> = showing, summary: Boolean = false, covered: Set<String>? = null) =
        planReminders(alerts(all), showing, sent, summary, covered, postedOnly = true, limit = 20)

    @Test fun anEarlierSortingNewScheduleDoesNotPushOutTheTwentiethAlert() {
        val showing = due(0..19).toSet()
        val all = due(0..19) + "due-00a"
        val saved = refresh(all, showing)
        assertEquals(due(0..19), saved.individual.map { it.id })
        assertTrue(saved.overflow.isEmpty())
        // The daily run is what makes room for it.
        val daily = planReminders(alerts(all), showing, showing, false, null, postedOnly = false, limit = 20)
        assertEquals(listOf("due-00", "due-00a") + due(1..18), daily.individual.map { it.id })
        assertEquals(listOf("due-19"), daily.overflow.map { it.id })
    }

    @Test fun aNewScheduleIsNotPromotedFromAnActiveSummary() {
        val showing = due(0..19).toSet()
        val covered = due(20..24).toSet()
        val saved = refresh(due(0..24) + "due-00a", showing, summary = true, covered = covered)
        assertEquals(due(0..19), saved.individual.map { it.id })
        assertEquals(due(20..24), saved.overflow.map { it.id })
        // A slot that opens goes to the schedule the summary covered, not to the new one.
        val opened = refresh(due(1..24) + "due-00a", showing, summary = true, covered = covered)
        assertEquals(due(1..20), opened.individual.map { it.id })
        assertEquals(due(21..24), opened.overflow.map { it.id })
    }

    @Test fun aDismissedAlertKeepsItsSlotAndNothingNewIsPostedWithoutASummary() {
        val showing = due(0..19).toSet() - "due-03"
        val dismissed = refresh(due(0..20), showing, sent = due(0..19).toSet(), summary = true, covered = setOf("due-20"))
        assertEquals(due(0..19), dismissed.individual.map { it.id })
        assertEquals(listOf("due-20"), dismissed.overflow.map { it.id })
        val plain = refresh(due(0..11), due(0..9).toSet())
        assertEquals(due(0..9), plain.individual.map { it.id })
        assertTrue(plain.overflow.isEmpty())
    }

    @Test fun aNewScheduleWithTheSameHashAsACoveredOneIsNotCovered() {
        assertEquals("Aa".hashCode(), "BB".hashCode())
        assertEquals(setOf("BB"), coveredIds(encodeMembers(listOf("BB")), listOf("Aa", "BB")))
        assertEquals(due(20..24).toSet(), coveredIds(encodeMembers(due(20..24)), due(0..24)))
        assertNull(coveredIds(null, due(0..24)))
    }

    @Test fun aSummaryThatRecordedNoMembersAdmitsNothingNew() {
        val saved = refresh(due(0..24) + "due-00a", due(0..19).toSet(), summary = true, covered = null)
        assertEquals(due(0..19), saved.individual.map { it.id })
        assertTrue(saved.overflow.isEmpty())
    }
}
