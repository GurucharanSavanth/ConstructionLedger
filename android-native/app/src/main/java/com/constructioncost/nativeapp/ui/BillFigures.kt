package com.constructioncost.nativeapp.ui

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import com.constructioncost.nativeapp.domain.*
import java.math.BigDecimal
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/** Draft kinds with their own forms; every other kind is a bill. */
internal val otherEntryKinds = listOf("Payment", "Plan", "Contract", "Allocate advance", "Work log")

/** The amount of an unfinished entry, or null while it does not parse or the kind has none. */
internal fun draftAmount(draft: EntryDraft): Long? = when (draft.kind) {
    "Work log" -> null
    "Payment", "Plan", "Allocate advance" -> runCatching { Money.parse(draft.get("amount")) }.getOrNull()
    else -> runCatching { LedgerViewModel.amount(draft) }.getOrNull()
}

/** The words that differ between the kinds of bill. The saved data does not. */
internal data class BillWords(val title: String, val amount: String, val what: String, val who: String, val fact: String)

internal fun billWords(kind: String, editing: Boolean): BillWords = when {
    editing -> BillWords("Edit bill", "How much was it?", "What is it?", "Who from?", "From")
    kind == "Purchase" -> BillWords("Bought materials", "How much was it?", "What did you buy?", "Who from?", "From")
    kind == "Labour" -> BillWords("Labour or work", "How much was it?", "What work was done?", "Who did the work?", "Done by")
    kind == "Other cost" -> BillWords("Other expense", "How much was it?", "What was it for?", "Who was it paid to?", "Paid to")
    kind == "Received bill" -> BillWords("Received a bill", "How much is the bill?", "What was billed?", "Who sent it?", "From")
    else -> BillWords("Add a bill", "How much was it?", "What is it?", "Who from?", "From")
}

internal fun natureLabel(key: String) = when (key) {
    "" -> "Not set"
    "Professional Service" -> "Professional service"
    "Equipment Purchase" -> "Equipment purchase"
    "Equipment Hire" -> "Equipment hire"
    "Utility / Connection" -> "Utility or connection"
    "Fee / Approval" -> "Fee or approval"
    else -> key
}

/** Draws a typed 134400 as 1,34,400. Only the picture changes: the draft keeps the text exactly as typed. */
internal val indianGrouping = VisualTransformation { typed ->
    val text = typed.text
    val whole = text.substringBefore('.').length
    // Where the commas go: before the last three digits, then before every two. Anything but plain digits is left alone.
    val commas = if (!text.matches(Regex("\\d+(\\.\\d*)?"))) emptyList()
        else (1 until whole).filter { val left = whole - it; left >= 3 && left % 2 == 1 }
    TransformedText(AnnotatedString(buildString { text.forEachIndexed { index, digit -> if (index in commas) append(','); append(digit) } }),
        object : OffsetMapping {
            override fun originalToTransformed(offset: Int) = offset + commas.count { it < offset }
            override fun transformedToOriginal(offset: Int) = offset - commas.indices.count { commas[it] + it < offset }
        })
}

internal val billUnits = listOf("unit", "sqft", "sq100", "kg", "tonne")

internal fun unitName(unit: String) = when (unit) { "sqft" -> "sq ft"; "sq100" -> "100 sq ft"; else -> unit }

/** The conversions [Money.calculate] knows; anything else is rejected there. */
private fun unitFactor(from: String, to: String): BigDecimal? = when {
    from == to -> BigDecimal.ONE
    from == "sqft" && to == "sq100" -> BigDecimal("0.01")
    from == "kg" && to == "tonne" -> BigDecimal("0.001")
    from == "tonne" && to == "kg" -> BigDecimal("1000")
    else -> null
}

internal fun unitsConvert(from: String, to: String) = unitFactor(from, to) != null

/** "40 × ₹420", with the units and the multiplier that the amount beside it needs. Null while the rate does not parse. */
internal fun workingNote(quantity: String, quantityUnit: String, rate: String, rateUnit: String, multiplier: String): String? {
    val price = runCatching { Money.format(Money.parse(rate, allowZero = true)) }.getOrNull() ?: return null
    val words = if (quantityUnit == "unit" && rateUnit == "unit") "$quantity × $price"
        else "$quantity ${unitName(quantityUnit)} at $price per ${unitName(rateUnit)}"
    return words + if (multiplier == "1" || multiplier.isBlank()) "" else " × $multiplier"
}

/** The quantity and rate kept beside a final amount, or null when neither is typed. */
internal fun referenceQuantity(draft: EntryDraft): String? {
    val from = draft.get("quantityUnit", "unit")
    val to = draft.get("rateUnit", "unit")
    return listOfNotNull(
        draft.get("quantity").takeIf { it.isNotBlank() }?.let { if (from == "unit") it else "$it ${unitName(from)}" },
        draft.get("rate").takeIf { it.isNotBlank() }?.let { "at ₹$it" + if (to == "unit") "" else " per ${unitName(to)}" },
    ).joinToString(" ").ifBlank { null }
}

/** "850 kg is 0.85 tonne", or null when there is nothing to convert or the quantity does not parse. */
internal fun unitHint(quantity: String, from: String, to: String): String? {
    val factor = unitFactor(from, to)?.takeIf { from != to } ?: return null
    val value = runCatching { Money.decimal(quantity) }.getOrNull() ?: return null
    return "${value.toPlainString()} ${unitName(from)} is ${value.multiply(factor).stripTrailingZeros().toPlainString()} ${if (to == "sq100") "hundred sq ft" else unitName(to)}"
}

/** Money.calculate rounds each part and the total on their own, so the listed parts can be a paisa off the cost. */
internal fun roundingPaise(value: Calculation): Long =
    value.totalPaise - (value.basePaise - value.discountPaise + value.taxPaise + value.transportPaise + value.adjustmentPaise)

private fun chargeSet(text: String) = text.isNotBlank() && runCatching { Money.decimal(text).signum() != 0 }.getOrDefault(true)

/**
 * Whether a discount or tax is typed as a percentage. Money.calculate rejects both at once, which only an old draft can
 * hold; then this is null and both are shown, so that neither is silently dropped.
 */
internal fun chargeByPercent(amount: String, percent: String, fallback: Boolean): Boolean? = when {
    chargeSet(amount) && chargeSet(percent) -> null
    chargeSet(percent) -> true
    chargeSet(amount) -> false
    else -> fallback
}

/** What saving will post. A part is null while the inputs do not add up; [unpaidPaise] is never clamped. */
internal data class BillMoney(val costPaise: Long?, val paidPaise: Long?) {
    val unpaidPaise: Long? get() = if (costPaise == null || paidPaise == null) null else costPaise - paidPaise
}

/** [settledPaise] is what a saved bill has already been paid; editing posts no cash. */
internal fun billMoney(draft: EntryDraft, settledPaise: Long? = null): BillMoney {
    val cost = runCatching { LedgerViewModel.amount(draft) }.getOrNull()
    val paid = if (draft.get("revision").isNotBlank()) settledPaise
        else cost?.let { runCatching { LedgerViewModel.paidAmount(draft, it) }.getOrNull() }
    return BillMoney(cost, paid)
}

internal enum class BillPart { DATE, SUPPLIER, DESCRIPTION, AMOUNT, PAID, OTHER }

internal data class BillProblem(val part: BillPart, val message: String) {
    /** The few words shown beside the Review button; the full message is shown next to its field. */
    val short get() = when (part) {
        BillPart.DATE -> "Check the date"
        BillPart.SUPPLIER -> "Choose who this is from"
        BillPart.DESCRIPTION -> "Say what this was"
        BillPart.AMOUNT -> "Check the amount"
        BillPart.PAID -> "Check the amount paid"
        BillPart.OTHER -> message
    }
}

/** The checks behind the Review button, in their order, saying which field the first failure belongs to. */
internal fun billProblem(draft: EntryDraft): BillProblem? {
    fun check(part: BillPart, run: () -> Unit): BillProblem? =
        try { run(); null } catch (error: Exception) { BillProblem(part, error.message ?: "Check the amount and date.") }
    return check(BillPart.DATE) { typedDate(draft.date) }
        ?: check(BillPart.SUPPLIER) { require(draft.get("supplierName").isBlank() || draft.get("vendor").isNotBlank()) { "Pick a saved supplier, or add a new one, before reviewing." } }
        ?: check(BillPart.DESCRIPTION) { require(draft.get("description").isNotBlank()) { "Enter a description." } }
        ?: check(BillPart.AMOUNT) { LedgerViewModel.amount(draft) }
        ?: check(BillPart.OTHER) { LedgerViewModel.expense(draft) }?.let { problem ->
            val paid = runCatching { LedgerViewModel.paidAmount(draft) }.exceptionOrNull()?.message
            if (paid == problem.message) problem.copy(part = BillPart.PAID) else problem
        }
}

private val longBillDate = DateTimeFormatter.ofPattern("d MMMM yyyy")
private val dayMonth = DateTimeFormatter.ofPattern("d MMMM")

internal fun billDate(iso: String): String = runCatching { LocalDate.parse(iso).format(longBillDate) }.getOrDefault(iso)
internal fun billDay(iso: String): String = runCatching { LocalDate.parse(iso).format(dayMonth) }.getOrDefault(iso)

/** How the cash of a new bill is described, e.g. "Paid by UPI, 15 December". */
internal fun paidNote(method: String, reference: String, date: String): String {
    val how = when (method) {
        "" -> "Paid now"
        "Cash" -> "Paid in cash"
        "UPI" -> "Paid by UPI"
        else -> "Paid by ${method.lowercase()}"
    }
    return "$how, ${reference.trim().ifBlank { billDay(date) }}"
}
