package com.constructioncost.nativeapp.ui

import com.constructioncost.nativeapp.domain.ActivityNote
import com.constructioncost.nativeapp.domain.AttachmentInfo
import com.constructioncost.nativeapp.domain.ExpenseRow
import com.constructioncost.nativeapp.domain.Money
import com.constructioncost.nativeapp.domain.PaymentRow

// The rules of the Files screen, kept apart from drawing. Nothing here changes what is saved.

internal const val FILES_ALL = "ALL"
internal const val FILES_UNLINKED = "UNLINKED"
internal const val FILES_PHOTOS = "PHOTOS"
internal const val FILES_RECEIPTS = "RECEIPTS"
internal const val FILES_DRAWINGS = "DRAWINGS"
/** A category chip: this prefix and the category, which is empty for "Unclassified". */
internal const val FILES_CATEGORY = "CAT:"

/** The categories a drawing is saved under (the first six of DocumentPolicy.categories). */
private val drawingCategories = setOf("Architectural drawings", "Structural drawings", "Sump and underground", "Survey / CAD",
    "Lift and equipment", "MEP drawings")

internal fun AttachmentInfo.isDrawing() = category in drawingCategories
internal fun AttachmentInfo.isPhoto() = mimeType.startsWith("image/")
internal fun AttachmentInfo.isReceipt() = category == "Bills and proof"

/** Whether [file] belongs under the chosen chip and contains the search words (saved fields only). */
internal fun fileMatches(file: AttachmentInfo, filter: String, query: String): Boolean {
    val chip = when {
        filter == FILES_UNLINKED -> file.referenceCount == 0
        filter == FILES_PHOTOS -> file.isPhoto()
        filter == FILES_RECEIPTS -> file.isReceipt()
        filter == FILES_DRAWINGS -> file.isDrawing()
        filter.startsWith(FILES_CATEGORY) -> file.category == filter.removePrefix(FILES_CATEGORY)
        else -> true
    }
    val needle = query.trim()
    return chip && listOf(file.name, file.mimeType, file.category, file.status, file.revisionLabel, file.work, file.place, file.notes)
        .any { it.contains(needle, ignoreCase = true) }
}

/** Files in each revision family, by the family's first file: a root file is its own family, a revision names its root. */
internal fun revisionCounts(files: List<AttachmentInfo>): Map<String, Int> = files.groupingBy { it.parentId ?: it.id }.eachCount()

/** "PDF", "DOCX" ... from the name; the stored type of an unknown file is "BIN", which says nothing. */
internal fun fileTypeLabel(file: AttachmentInfo): String =
    file.name.substringAfterLast('.', "").takeIf { it.isNotBlank() && it.length <= 5 }?.uppercase() ?: "File"

/** "PDF, R2, 3 revisions": the line under a drawing's name. Only the family's first file says how many there are. */
internal fun drawingSummary(file: AttachmentInfo, counts: Map<String, Int>): String =
    listOfNotNull(fileTypeLabel(file), file.revisionLabel.trim().takeIf { it.isNotEmpty() }, counts[file.id]?.takeIf { it > 1 }?.let { "$it revisions" })
        .joinToString(", ")

/** What a file badge says in words, so it never rests on colour or the icon alone. */
internal fun linkWords(referenceCount: Int) = when (referenceCount) {
    0 -> "Not linked"
    1 -> "Linked to 1 entry"
    else -> "Linked to $referenceCount entries"
}

/**
 * One entry a file is proof for. [paise] is the entry's own stored amount (a bill's recorded amount, a payment's cash);
 * the lines are never added together, because one file can prove both a bill and the payment for it.
 * Money back is negative, as in the Ledger.
 */
internal data class ProofLine(val type: String, val id: String, val kind: RecordKind, val title: String, val subtitle: String,
    val paise: Long?, val status: String = "")

/** [bills] holds each linked bill's row, or null where it cannot be found. Every link gets a line, in the order given. */
internal fun proofLines(links: List<Pair<String, String>>, bills: Map<String, ExpenseRow?>, payments: List<PaymentRow>, notes: List<ActivityNote>): List<ProofLine> {
    val paymentsById = payments.associateBy { it.id }
    val notesById = notes.associateBy { it.id }
    return links.map { (type, id) ->
        when (type) {
            "EXPENSE" -> bills[id]?.let { bill ->
                ProofLine(type, id, RecordKind.BILL, bill.description, listOf("Bill", bill.vendorName, shortDate(bill.date)).filter(String::isNotBlank).joinToString(", "),
                    bill.amountPaise, if (bill.voided) "Voided" else "")
            } ?: ProofLine(type, id, RecordKind.BILL, "Bill", "Not found in this project", null)
            "PAYMENT" -> paymentsById[id]?.let { payment ->
                val paid = payment.kind == "PAYMENT"
                // A corrected payment keeps its receipt, so say what came back or it reads as paid twice.
                val back = payments.filter { it.originalPaymentId == payment.id }
                val status = when {
                    back.isEmpty() -> ""
                    back.any { it.kind == "REVERSAL" } -> "Reversed"
                    else -> "${Money.format(Money.sum(back.map { it.amountPaise }))} returned"
                }
                ProofLine(type, id, if (paid) RecordKind.CASH else RecordKind.REFUND, payment.vendorName.ifBlank { "No supplier" },
                    listOf(eventLabel(payment.kind), shortDate(payment.date)).joinToString(", "),
                    if (paid) payment.amountPaise else Math.negateExact(payment.amountPaise), status)
            } ?: ProofLine(type, id, RecordKind.CASH, "Payment", "Not found in this project", null)
            else -> notesById[id]?.let { note ->
                ProofLine(type, id, RecordKind.WORK, note.title, listOf("Work log", shortDate(note.date)).joinToString(", "), null)
            } ?: ProofLine(type, id, RecordKind.WORK, "Work log", "Not found in this project", null)
        }
    }
}
