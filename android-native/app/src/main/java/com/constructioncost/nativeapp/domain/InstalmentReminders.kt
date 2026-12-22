package com.constructioncost.nativeapp.domain

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.time.LocalDate

internal fun reminderEligible(schedule: InstalmentRow, today: LocalDate): Boolean {
    require(schedule.reminderDays in 0..365) { "Reminder days must be between 0 and 365" }
    return schedule.remind && !schedule.cancelled && schedule.outstandingPaise > 0 &&
        !LocalDate.parse(schedule.dueDate).isAfter(today.plusDays(schedule.reminderDays.toLong()))
}

internal data class ReminderAlert(val id: String, val projectId: String, val text: String, val contentKey: String = text)

internal data class ReminderPlan(val individual: List<ReminderAlert>, val overflow: List<ReminderAlert>)

private const val MEMBER_BYTES = 16

/** 16 bytes of SHA-256 per id: small enough for the summary and, unlike String.hashCode, two ids never share them. */
private fun member(id: String) = MessageDigest.getInstance("SHA-256").digest(id.toByteArray(Charsets.UTF_8)).copyOf(MEMBER_BYTES)

/** What a summary records about the schedules it covers. */
internal fun encodeMembers(ids: List<String>): ByteArray =
    ByteBuffer.allocate(ids.size * MEMBER_BYTES).apply { ids.forEach { put(member(it)) } }.array()

/** Which of [due] a summary's [members] cover; null when it recorded none. */
internal fun coveredIds(members: ByteArray?, due: List<String>): Set<String>? {
    if (members == null) return null
    val recorded = (0..members.size - MEMBER_BYTES step MEMBER_BYTES).mapTo(HashSet()) { ByteBuffer.wrap(members, it, MEMBER_BYTES) }
    return due.filterTo(HashSet()) { ByteBuffer.wrap(member(it)) in recorded }
}

/**
 * Splits the due schedules, in id order, into [limit] own alerts and the rest for the summary. A refresh after a save
 * ([postedOnly]) only knows what is showing, was sent (a dismissed one keeps its slot) or is [covered] (null: not recorded);
 * a new schedule waits for the daily run.
 */
internal fun planReminders(due: List<ReminderAlert>, showing: Set<String>, sent: Set<String>, summaryShowing: Boolean,
    covered: Set<String>?, postedOnly: Boolean, limit: Int): ReminderPlan {
    val ordered = due.sortedBy { it.id }
    val known = if (!postedOnly) ordered else ordered.filter {
        it.id in showing || it.id in sent || (summaryShowing && covered?.contains(it.id) == true)
    }
    return ReminderPlan(known.take(limit), known.drop(limit))
}
