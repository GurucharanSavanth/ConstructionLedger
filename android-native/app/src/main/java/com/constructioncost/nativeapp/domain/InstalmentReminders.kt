package com.constructioncost.nativeapp.domain

import java.time.LocalDate

internal fun reminderEligible(schedule: InstalmentRow, today: LocalDate): Boolean {
    require(schedule.reminderDays in 0..365) { "Reminder days must be between 0 and 365" }
    return schedule.remind && !schedule.cancelled && schedule.outstandingPaise > 0 &&
        !LocalDate.parse(schedule.dueDate).isAfter(today.plusDays(schedule.reminderDays.toLong()))
}

internal data class ReminderAlert(val id: String, val projectId: String, val text: String, val contentKey: String = text)

internal data class ReminderPlan(val individual: List<ReminderAlert>, val overflow: List<ReminderAlert>)

/**
 * Splits the due schedules, in id order, into [limit] own alerts and the rest for the summary. A refresh after a save
 * ([postedOnly]) only knows what is showing, was sent (a dismissed one keeps its slot) or is [covered] (null: not recorded);
 * a new schedule waits for the daily run.
 */
internal fun planReminders(due: List<ReminderAlert>, showing: Set<String>, sent: Set<String>, summaryShowing: Boolean,
    covered: Set<String>?, postedOnly: Boolean, limit: Int): ReminderPlan {
    val ordered = due.sortedBy { it.id }
    val known = if (!postedOnly) ordered else ordered.filter {
        it.id in showing || it.id in sent || (summaryShowing && (covered == null || it.id in covered))
    }
    return ReminderPlan(known.take(limit), known.drop(limit))
}
