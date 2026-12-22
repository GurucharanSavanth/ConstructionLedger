package com.constructioncost.nativeapp.ui

import com.constructioncost.nativeapp.domain.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FilesS7Test {
    private fun file(id: String, name: String = "$id.jpg", mime: String = "image/jpeg", category: String = "", links: Int = 0,
        parent: String? = null, status: String = "", label: String = "", notes: String = "") =
        AttachmentInfo(id, "p", name, mime, 10, "0".repeat(64), "$id.bin", 0, parentId = parent, referenceCount = links,
            category = category, status = status, revisionLabel = label, notes = notes)

    private val files = listOf(
        file("photo", links = 1),
        file("receipt", category = "Bills and proof", mime = "application/pdf", name = "receipt.pdf"),
        file("plan", category = "Survey / CAD", mime = "application/octet-stream", name = "plot.dwg", status = "Approved", notes = "East side"),
    )

    private fun under(filter: String, query: String = "") = files.filter { fileMatches(it, filter, query) }.map { it.id }

    @Test fun everyFileIsUnderAllAndEachChipUsesSavedFieldsOnly() {
        assertEquals(listOf("photo", "receipt", "plan"), under(FILES_ALL))
        assertEquals(listOf("receipt", "plan"), under(FILES_UNLINKED))
        assertEquals(listOf("photo"), under(FILES_PHOTOS))
        assertEquals(listOf("receipt"), under(FILES_RECEIPTS))
        assertEquals(listOf("plan"), under(FILES_DRAWINGS))
        assertEquals(listOf("receipt"), under(FILES_CATEGORY + "Bills and proof"))
        assertEquals("Unclassified", listOf("photo"), under(FILES_CATEGORY))
    }

    @Test fun searchStillMatchesStatusTypeAndNotesAndKeepsTheChip() {
        assertEquals(listOf("plan"), under(FILES_ALL, " approved "))
        assertEquals(listOf("receipt"), under(FILES_ALL, "application/pdf"))
        assertEquals(listOf("plan"), under(FILES_ALL, "east"))
        assertEquals(emptyList<String>(), under(FILES_PHOTOS, "east"))
    }

    @Test fun aDrawingLineNamesItsTypeRevisionLabelAndFamilySize() {
        val family = listOf(file("a", "Ground floor plan.pdf", label = "R2"), file("b", parent = "a"), file("c", parent = "a"), file("d", "scan"))
        assertEquals(mapOf("a" to 3, "d" to 1), revisionCounts(family))
        assertEquals("PDF, R2, 3 revisions", drawingSummary(family[0], revisionCounts(family)))
        assertEquals("A later revision does not repeat the family size", "JPG", drawingSummary(family[1], revisionCounts(family)))
        assertEquals("File", drawingSummary(family[3], revisionCounts(family)))
        assertEquals("Not linked", linkWords(0))
        assertEquals("Linked to 1 entry", linkWords(1))
        assertEquals("Linked to 2 entries", linkWords(2))
    }

    @Test fun proofForShowsEachEntrysOwnStoredAmountAndNeverATotal() {
        val bills = mapOf("bill" to ExpenseRow("bill", "p", "TMT steel", 42_780_050L, "2026-10-15", vendorName = "Sri Balaji Steel",
            settledPaise = 30_000_000L, outstandingPaise = 12_780_050L), "gone" to null,
            "void" to ExpenseRow("void", "p", "Old sand", 100L, "2026-10-01", voided = true))
        val payments = listOf(PaymentRow("paid", "p", 30_000_000L, "2026-10-16", vendorName = "Sri Balaji Steel"),
            PaymentRow("back", "p", 1_000_000L, "2026-10-17", kind = "REFUND", originalPaymentId = "paid"))
        val notes = listOf(ActivityNote("note", "p", "Slab poured", "2026-10-18", ""))
        val links = listOf("EXPENSE" to "bill", "PAYMENT" to "paid", "PAYMENT" to "back", "NOTE" to "note", "EXPENSE" to "gone", "EXPENSE" to "void")

        val lines = proofLines(links, bills, payments, notes)

        assertEquals("Every link has a line, in the order given", links.map { it.second }, lines.map { it.id })
        assertEquals(listOf(42_780_050L, 30_000_000L, -1_000_000L, null, null, 100L), lines.map { it.paise })
        assertEquals(listOf(RecordKind.BILL, RecordKind.CASH, RecordKind.REFUND, RecordKind.WORK, RecordKind.BILL, RecordKind.BILL), lines.map { it.kind })
        assertEquals("TMT steel", lines[0].title)
        assertTrue(lines[0].subtitle, lines[0].subtitle.startsWith("Bill, Sri Balaji Steel, "))
        assertTrue(lines[2].subtitle, lines[2].subtitle.startsWith("Refund, "))
        assertEquals("Slab poured", lines[3].title)
        assertEquals("Not found in this project", lines[4].subtitle)
        assertEquals("Voided", lines[5].status)
        assertEquals("${Money.format(1_000_000L)} returned", lines[1].status)
    }

    @Test fun aCorrectedPaymentsReceiptSaysWhichOfItsTwoPaymentsWasReversed() {
        val payments = listOf(PaymentRow("old", "p", 30_000_000L, "2026-10-16"),
            PaymentRow("undo", "p", 30_000_000L, "2026-10-16", kind = "REVERSAL", originalPaymentId = "old"),
            PaymentRow("new", "p", 25_000_000L, "2026-10-16"))

        val lines = proofLines(listOf("PAYMENT" to "old", "PAYMENT" to "new"), emptyMap(), payments, emptyList())

        assertEquals(listOf("Reversed", ""), lines.map { it.status })
        assertEquals("The stored amounts stay as they are", listOf(30_000_000L, 25_000_000L), lines.map { it.paise })
    }
}
