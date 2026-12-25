package com.constructioncost.nativeapp.ui

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import com.constructioncost.nativeapp.domain.Money
import com.constructioncost.nativeapp.domain.epochDay
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale

// Wording and review slips for payments, plans, contracts and work logs. Pure: figures come in as posted paise
// and nothing here decides what is saved.

/** What a payment is for. Held on screen only, so the saved draft never records it. */
internal enum class PayTab { BILL, PLAN, ADVANCE }

/** The tab a draft already belongs on: a linked bill first, then a linked plan, otherwise an advance. */
internal fun payTabFor(expense: String, instalment: String): PayTab = when {
    expense.isNotBlank() -> PayTab.BILL
    instalment.isNotBlank() -> PayTab.PLAN
    else -> PayTab.ADVANCE
}

internal data class LinkedBill(val description: String, val outstandingPaise: Long)
internal data class LinkedPlan(val title: String, val outstandingPaise: Long)

internal fun longDateWords(iso: String, locale: Locale = Locale.getDefault()): String =
    runCatching { LocalDate.parse(iso).format(DateTimeFormatter.ofPattern("d MMMM yyyy", locale)) }.getOrDefault(iso)

/** An amount the app puts in a field itself: no ".00", which the same figure beside it does not show. Parses to the same paise. */
internal fun filledAmount(paise: Long): String = Money.input(paise).removeSuffix(".00")

/** Commas in the whole rupees as [Money.format] puts them; anything that is not a plain number is left as typed. */
internal fun groupedAmount(text: String): String {
    val whole = text.substringBefore('.')
    if (whole.length < 4 || !whole.all { it in '0'..'9' }) return text
    val head = whole.dropLast(3).reversed().chunked(2).joinToString(",").reversed()
    return head + "," + whole.takeLast(3) + text.substring(whole.length)
}

/**
 * What a grouped amount field keeps. A pasted "1,50,000" loses its commas, or editing it would leave them in the wrong places and
 * it would be refused. One typed character, and anything that is not a well grouped number, is kept as it is.
 */
internal fun keptAmount(before: String, after: String): String =
    if (after.length != before.length + 1 && ',' in after && runCatching { Money.decimal(after) }.isSuccess) after.replace(",", "") else after

/** Draws an amount field with [groupedAmount]; what is typed and saved stays as it is. */
internal val groupRupees = VisualTransformation { typed ->
    val shown = groupedAmount(typed.text)
    var next = 0
    // Where each typed character sits once the commas are in.
    val at = IntArray(typed.text.length) { index -> while (shown[next] != typed.text[index]) next++; next++ }
    TransformedText(AnnotatedString(shown), object : OffsetMapping {
        override fun originalToTransformed(offset: Int) = if (offset == 0) 0 else at[offset - 1] + 1
        override fun transformedToOriginal(offset: Int) = at.count { it < offset }
    })
}

/** Dates compare as text only up to the year 9999, so a plan is late by its day. */
internal fun planIsLate(dueDate: String, today: LocalDate): Boolean = epochDay(dueDate) < today.toEpochDay()

private fun dayMonthWords(date: LocalDate, locale: Locale) = date.format(DateTimeFormatter.ofPattern("d MMMM", locale))

/** "4 days overdue", "Due today", "Tomorrow", "In 3 days"; past two months it is the date. */
internal fun planDueWords(due: String, today: LocalDate, locale: Locale = Locale.getDefault()): String {
    val days = runCatching { ChronoUnit.DAYS.between(today, LocalDate.parse(due)) }.getOrNull() ?: return due
    return when {
        days == -1L -> "1 day overdue"
        days < 0 -> "${-days} days overdue"
        days == 0L -> "Due today"
        days == 1L -> "Tomorrow"
        days <= 60 -> "In $days days"
        else -> longDateWords(due, locale)
    }
}

/** "Saturday, in 18 days": the weekday and how far off the date is, worded for past dates too. */
internal fun dueHint(due: String, today: LocalDate, locale: Locale = Locale.getDefault()): String? {
    val date = runCatching { LocalDate.parse(due) }.getOrNull() ?: return null
    val days = ChronoUnit.DAYS.between(today, date)
    val away = when {
        days == 0L -> "today"
        days == 1L -> "tomorrow"
        days == -1L -> "yesterday"
        days > 1 -> "in $days days"
        else -> "${-days} days ago"
    }
    return date.dayOfWeek.getDisplayName(TextStyle.FULL, locale) + ", " + away
}

/** Where reminders start: "From 30 December", or the due date itself when the lead time is nought. */
internal fun reminderStartWords(due: String, leadDays: Int, locale: Locale = Locale.getDefault()): String? {
    val date = runCatching { LocalDate.parse(due) }.getOrNull() ?: return null
    return if (leadDays <= 0) "On the due date, ${dayMonthWords(date, locale)}" else "From ${dayMonthWords(date.minusDays(leadDays.toLong()), locale)}"
}

/** 0, 1, 3 and 7 days, plus a saved lead time of any other whole number so it stays selectable and is kept as saved. */
internal fun leadOptions(saved: String): List<Pair<String, String>> {
    val base = listOf("0" to "On the day", "1" to "1 day", "3" to "3 days", "7" to "7 days")
    val extra = saved.trim().takeIf { it.toIntOrNull() != null && base.none { option -> option.first == it } }
    return base + listOfNotNull(extra?.let { it to "$it days" })
}

internal fun durationWords(seconds: Long): String {
    val hours = seconds / 3600
    val minutes = (seconds / 60) % 60
    return listOfNotNull(hours.takeIf { it > 0 }?.let { "$it h" }, (if (hours > 0 || minutes > 0) "$minutes min" else null), "${seconds % 60} s").joinToString(" ")
}

internal fun clockWords(seconds: Long) = "%02d:%02d:%02d".format(seconds / 3600, (seconds / 60) % 60, seconds % 60)

private fun methodWords(method: String) = if (method.equals("UPI", true)) "UPI" else method.lowercase()

// ---- limits -------------------------------------------------------------------------------------------------

/** The most one payment can be: a bill's unpaid part and a plan's due part both cap it. */
internal fun paymentLimit(bill: LinkedBill?, plan: LinkedPlan?): Long? =
    listOfNotNull(bill?.outstandingPaise, plan?.outstandingPaise).minOrNull()

/** The line under the amount. "All that is due" is said only when the amount really is the plan's whole due part. */
internal fun paymentLimitWords(amount: Long?, bill: LinkedBill?, plan: LinkedPlan?): String? {
    val limit = paymentLimit(bill, plan) ?: return null
    val planIsLimit = plan != null && plan.outstandingPaise == limit
    return when {
        planIsLimit && amount == limit -> "All that is due on ${plan!!.title}"
        planIsLimit -> "Up to ${Money.format(limit)} for this plan"
        else -> "Up to ${Money.format(limit)} for this bill"
    }
}

/** "all of this advance" only when the advance is the smaller figure (or ties); otherwise the bill is what limits it. */
internal fun applyLimitWords(availablePaise: Long, billOutstandingPaise: Long?): String =
    if (billOutstandingPaise == null || availablePaise <= billOutstandingPaise) "Up to ${Money.format(availablePaise)}, all of this advance"
    else "Up to ${Money.format(billOutstandingPaise)}, all that is unpaid on this bill"

/** The most a linked plan lets a corrected payment be: what is due plus this payment; a cancelled plan only takes it back. */
internal fun planRoom(outstandingPaise: Long, cancelled: Boolean, originalPaise: Long): Long =
    if (cancelled) originalPaise else Math.addExact(outstandingPaise, originalPaise)

/** The plan is named when it allows less than the bill; "the full bill" only when the limit is literally the bill's whole amount. */
internal fun correctionLimitWords(billLimit: Long?, billAmount: Long?, planLimit: Long? = null): String? = when {
    planLimit != null && (billLimit == null || planLimit < billLimit) -> "Up to ${Money.format(planLimit)} for this plan"
    billLimit == null -> null
    billLimit == billAmount -> "Up to ${Money.format(billLimit)}, the full bill"
    else -> "Up to ${Money.format(billLimit)} on this bill"
}

/** A bill after a payment: settled grows and unpaid shrinks by the same paise. */
internal data class BillAfter(val settledPaise: Long, val unpaidPaise: Long, val totalPaise: Long)

internal fun billAfter(totalPaise: Long, settledPaise: Long, outstandingPaise: Long, paymentPaise: Long) =
    BillAfter(Math.addExact(settledPaise, paymentPaise), Math.subtractExact(outstandingPaise, paymentPaise), totalPaise)

internal data class ContractTotals(val sumPaise: Long, val paidPaise: Long, val leftPaise: Long, val leftCount: Int)

/**
 * Left is each instalment's own amount less what is paid on it, so it stays true when the amounts do not add up to the total.
 * [cancelledPaid] is cash on instalments since cancelled: paid already, and nothing more is planned for them.
 */
internal fun contractTotals(amounts: List<Long>, paid: List<Long>, cancelledPaid: Long = 0): ContractTotals {
    val left = amounts.indices.map { Math.subtractExact(amounts[it], paid.getOrElse(it) { 0L }) }
    return ContractTotals(Money.sum(amounts), Money.sum(paid + cancelledPaid), Money.sum(left), left.count { it > 0 })
}

// ---- slips --------------------------------------------------------------------------------------------------

internal data class PaySlipRow(val kind: MoneyKind, val title: String, val note: String, val paise: Long)

internal data class PaySlip(val title: String, val mark: RecordKind, val big: String, val sub: String, val rows: List<PaySlipRow>, val note: String,
    val facts: List<Pair<String, String>>, val save: String = "Save entry", val bigSize: Int = 44) {
    fun plus(more: List<Pair<String, String>>) = copy(facts = facts + more)
}

/** A bill payment's row names the bill, so how it was paid is a fact of its own; elsewhere the row already says how. */
private fun howFact(tab: PayTab, method: String, reference: String): List<Pair<String, String>> =
    listOf(method, reference).filter { it.isNotBlank() }.takeIf { it.isNotEmpty() && (tab == PayTab.BILL || reference.isNotBlank()) }
        ?.let { listOf("How" to it.joinToString(", ")) }.orEmpty()

internal fun paymentSlip(tab: PayTab, amount: Long, supplier: String, method: String, reference: String, what: String, dateText: String,
    bill: LinkedBill?, plan: LinkedPlan?): PaySlip {
    val billLeft = bill?.let { Math.subtractExact(it.outstandingPaise, amount) }
    val cash = PaySlipRow(MoneyKind.CASH, "Cash out", if (tab == PayTab.BILL && bill != null) "For ${bill.description}"
        else if (method.isBlank()) "Paid" else (if (tab == PayTab.ADVANCE) "By " else "Paid by ") + methodWords(method), amount)
    val planRow = plan?.let { PaySlipRow(MoneyKind.PLAN, it.title, if (amount == it.outstandingPaise) "Paid in full" else "${Money.format(it.outstandingPaise - amount)} still due", amount) }
    val rows = when (tab) {
        PayTab.BILL -> listOfNotNull(cash, billLeft?.takeIf { it > 0 }?.let { PaySlipRow(MoneyKind.UNPAID, "Still unpaid", "On this bill", it) }, planRow)
        PayTab.PLAN -> listOfNotNull(cash, planRow, if (bill != null) PaySlipRow(MoneyKind.CASH, "On the bill",
            "${bill.description}, " + if (billLeft!! > 0) "${Money.format(billLeft)} still unpaid" else "paid in full", amount)
            else PaySlipRow(MoneyKind.FREE, "Not on a bill yet", "Stays an advance until you apply it to a bill", amount))
        PayTab.ADVANCE -> listOf(cash, PaySlipRow(MoneyKind.FREE, "Not on a bill yet", "Stays an advance until you apply it to a bill", amount))
    }
    val total = Money.format(amount)
    val note = when (tab) {
        PayTab.BILL -> "One payment of $total${if (billLeft == 0L) " that pays this bill in full" else ""}. Your cost does not change."
        PayTab.PLAN -> "This is one payment of $total, shown ${rows.size.let { if (it == 3) "three" else it.toString() }} ways. Your cost does not change."
        PayTab.ADVANCE -> "This is one payment of $total. Your cost does not change."
    }
    return PaySlip("Review entry", RecordKind.CASH, total, if (supplier.isBlank()) "Paid, no supplier named" else "Paid to $supplier", rows, note,
        listOf("Date" to dateText) + howFact(tab, method, reference) + listOfNotNull(what.takeIf { it.isNotBlank() }?.let { "What for" to it }))
}

internal fun planSlip(amount: Long, title: String, supplier: String, dueText: String, reminder: String?, editing: Boolean) =
    PaySlip(if (editing) "Review changes" else "Review entry", RecordKind.PLAN, Money.format(amount), title,
        listOf(PaySlipRow(MoneyKind.PLAN, "Plan", "Due $dueText", amount)), "A plan only. Cost and cash do not change.",
        listOfNotNull(supplier.takeIf { it.isNotBlank() }?.let { "Who" to it }, reminder?.let { "Reminders" to "$it, until it is paid" }))

/** What is saved besides the figures, so the slip shows the whole entry. */
internal fun noteFacts(note: String, files: Int = 0): List<Pair<String, String>> = listOfNotNull(
    note.trim().takeIf { it.isNotEmpty() }?.let { "Note" to it }, files.takeIf { it > 0 }?.let { "Receipt" to "$it attached" })

internal data class ContractLine(val title: String, val dateText: String, val paise: Long)

internal fun contractSlip(total: Long, title: String, supplier: String, lines: List<ContractLine>, reminder: String?, ownRows: Boolean = false): PaySlip {
    // Only an untouched equal split is folded: rows the person changed are all shown before saving.
    val shown = if (ownRows) lines.size else 8
    val rows = lines.take(shown).map { PaySlipRow(MoneyKind.PLAN, it.title, it.dateText, it.paise) } +
        lines.drop(shown).takeIf { it.isNotEmpty() }?.let { rest ->
            listOf(PaySlipRow(MoneyKind.PLAN, "${rest.size} more instalments", "${rest.first().dateText} to ${rest.last().dateText}", Money.sum(rest.map { it.paise })))
        }.orEmpty()
    return PaySlip("Review entry", RecordKind.PLAN, Money.format(total), if (supplier.isBlank()) title else "$title, with $supplier", rows,
        "A plan only. Cost and cash do not change.", listOfNotNull(reminder?.let { "Reminders" to it }))
}

/** [amounts] is each instalment's saved amount beside the one about to be saved, in schedule order. */
internal fun contractEditSlip(total: Long, was: Long, totals: ContractTotals, title: String, supplier: String, dateText: String,
    amounts: List<Pair<Long?, Long>>, datesChanged: Boolean): PaySlip {
    // One "Each" line when every instalment moves from one figure to another; otherwise the changed ones by number.
    val before = amounts.map { it.first }.distinct().singleOrNull()
    val after = amounts.map { it.second }.distinct().singleOrNull()
    val changed = if (before != null && after != null && before != after) listOf("Each" to "${Money.format(after)}, was ${Money.format(before)}")
        else amounts.mapIndexedNotNull { index, (old, new) ->
            old?.takeIf { it != new }?.let { "Instalment ${index + 1}" to "${Money.format(new)}, was ${Money.format(it)}" }
        }
    return PaySlip("Review changes", RecordKind.PLAN, Money.format(total), if (supplier.isBlank()) title else "$title, with $supplier",
        listOf(PaySlipRow(MoneyKind.PLAN, "Agreed", "Was ${Money.format(was)}", total),
            PaySlipRow(MoneyKind.CASH, "Already paid", "Not changed", totals.paidPaise),
            PaySlipRow(MoneyKind.PLAN, "Left to pay", "Over ${totals.leftCount} instalment${if (totals.leftCount == 1) "" else "s"}", totals.leftPaise)),
        "A plan only. Cost and cash do not change.",
        changed + listOf("Contract date" to dateText, "Instalment dates" to if (datesChanged) "Changed" else "Not changed"))
}

/** What a correction changes besides the money. Words that were there and are now gone are said to be removed. */
internal fun correctionFacts(reference: String, oldReference: String, note: String, oldNote: String,
    supplier: String, oldSupplier: String, supplierChanged: Boolean): List<Pair<String, String>> {
    fun words(label: String, now: String, was: String) =
        if (now.isNotBlank()) label to now else if (was.isNotBlank()) label to "Removed" else null
    return listOfNotNull(words("How", reference, oldReference), words("Note", note, oldNote),
        ("Paid to" to "${supplier.ifBlank { "No supplier" }}, was ${oldSupplier.ifBlank { "no supplier" }}").takeIf { supplierChanged })
}

internal fun correctionSlip(newAmount: Long, oldAmount: Long, oldDate: String, newDate: String, supplier: String, why: String,
    billDescription: String?, thenUnpaid: Long?, locale: Locale = Locale.getDefault()) =
    PaySlip("Review correction", RecordKind.CASH, Money.format(newAmount), supplier.ifBlank { "No supplier named" },
        listOf(PaySlipRow(MoneyKind.REVERSED, "Old payment reversed", longDateWords(oldDate, locale), Math.negateExact(oldAmount)),
            PaySlipRow(MoneyKind.CASH, "New payment", longDateWords(newDate, locale), newAmount)), "",
        listOfNotNull("Why" to why, billDescription?.let { "On the bill" to it }, thenUnpaid?.let { "Then unpaid" to Money.format(it) }), "Save correction")

internal fun workSlip(seconds: Long, what: String, dateText: String, notes: String, editing: Boolean) =
    PaySlip(if (editing) "Review changes" else "Review entry", RecordKind.WORK, if (seconds > 0) durationWords(seconds) else "Work log", what, emptyList(),
        "Time and notes only. No cost, no cash.", listOfNotNull("Date" to dateText, notes.trim().takeIf { it.isNotBlank() }?.let { "Notes" to it }),
        bigSize = if (seconds > 0) 36 else 30)
