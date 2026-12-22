package com.constructioncost.nativeapp.ui

import androidx.compose.ui.text.AnnotatedString
import com.constructioncost.nativeapp.domain.ExpenseLineInput
import com.constructioncost.nativeapp.domain.Money
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BillFiguresTest {
    private fun draft(vararg fields: Pair<String, String>) =
        fields.fold(EntryDraft.fresh("project", "Purchase").with("date", "2026-12-15")) { draft, (key, value) -> draft.with(key, value) }

    @Test fun partsRoundedOnTheirOwnShowTheMissingPaisaAsRounding() {
        // 1 × ₹0.05 less 10%: base 5 paise, a discount of 0.5 posts as 1, and the total of 4.5 posts as 5.
        val value = Money.calculate("1", "0.05", discountPercent = "10")
        assertEquals(5L, value.basePaise)
        assertEquals(1L, value.discountPaise)
        assertEquals(5L, value.totalPaise)
        assertEquals(1L, roundingPaise(value))
        val exact = Money.calculate("850", "62000", taxPercent = "18", quantityUnit = "kg", rateUnit = "tonne")
        assertEquals(6_218_600L, exact.totalPaise)
        assertEquals(0L, roundingPaise(exact))
    }

    @Test fun unitHintSaysWhatAKnownConversionDoes() {
        assertEquals("850 kg is 0.85 tonne", unitHint("850", "kg", "tonne"))
        assertEquals("250 sq ft is 2.5 hundred sq ft", unitHint("250", "sqft", "sq100"))
        assertNull(unitHint("850", "kg", "kg"))
        assertNull(unitHint("", "kg", "tonne"))
        assertNull(unitHint("5", "kg", "sqft"))
        assertTrue(unitsConvert("tonne", "kg"))
        assertFalse(unitsConvert("sq100", "sqft"))
    }

    @Test fun percentOrAmountFollowsWhatWasTypedAndNeverDropsOne() {
        assertEquals(true, chargeByPercent("0", "18", false))
        assertEquals(false, chargeByPercent("1700", "0", true))
        assertEquals(true, chargeByPercent("", "0", true))
        assertEquals(false, chargeByPercent("0", "", false))
        assertNull(chargeByPercent("10", "5", true))
    }

    @Test fun theWorkingBesideAnAmountAddsUpToIt() {
        val tripled = ExpenseLineInput(id = "line", description = "Blocks", amountPaise = 60_000, mode = "CALCULATED",
            quantity = "2", rate = "100", multiplier = "3")
        assertEquals("2 × ₹100 × 3", lineNote(tripled))
        assertEquals("850 kg at ₹62,000 per tonne", workingNote("850", "kg", "62000", "tonne", "1"))
        assertNull(workingNote("2", "unit", "abc", "unit", "1"))
        // The rate's unit is said too, or 850 kg at ₹62,000 reads as fifty times the bill.
        assertEquals("850 kg at ₹62000 per tonne",
            referenceQuantity(draft("quantity" to "850", "quantityUnit" to "kg", "rate" to "62000", "rateUnit" to "tonne")))
        assertEquals("40 at ₹420", referenceQuantity(draft("quantity" to "40", "rate" to "420")))
        assertNull(referenceQuantity(draft()))
    }

    @Test fun aTypedAmountIsGroupedTheIndianWayAndTheCursorStaysOnItsDigit() {
        fun shown(text: String) = indianGrouping.filter(AnnotatedString(text))
        assertEquals("16,800", shown("16800").text.text)
        assertEquals("1,23,45,678.50", shown("12345678.50").text.text)
        assertEquals("800.5", shown("800.5").text.text)
        // Anything that is not plain digits is drawn as typed.
        assertEquals("12,000", shown("12,000").text.text)
        val cursor = shown("134400").offsetMapping
        assertEquals(listOf(0, 1, 3, 4, 6, 7, 8), (0..6).map(cursor::originalToTransformed))
        assertEquals(listOf(0, 1, 1, 2, 3, 3, 4, 5, 6), (0..8).map(cursor::transformedToOriginal))
    }

    @Test fun costCashAndUnpaidStaySeparate() {
        val part = billMoney(draft("amount" to "16800", "paidStatus" to "Partial", "paid" to "6800"))
        assertEquals(1_680_000L, part.costPaise)
        assertEquals(680_000L, part.paidPaise)
        assertEquals(1_000_000L, part.unpaidPaise)
        val unreadable = billMoney(draft("amount" to "abc"))
        assertNull(unreadable.costPaise)
        assertNull(unreadable.unpaidPaise)
        // Editing posts no cash: paid is what was already settled, and a cost below it is shown as it is.
        val edited = billMoney(draft("revision" to "1", "amount" to "50"), settledPaise = 6_000L)
        assertEquals(5_000L, edited.costPaise)
        assertEquals(6_000L, edited.paidPaise)
        assertEquals(-1_000L, edited.unpaidPaise)
    }

    @Test fun theFirstFailedCheckNamesItsField() {
        assertEquals(BillPart.DATE, billProblem(draft("date" to "tomorrow"))?.part)
        val unpicked = billProblem(draft("supplierName" to "Someone", "description" to "Cement", "amount" to "1"))
        assertEquals(BillPart.SUPPLIER, unpicked?.part)
        assertEquals("Pick a saved supplier, or add a new one, before reviewing.", unpicked?.message)
        assertEquals("Enter a description.", billProblem(draft("amount" to "1"))?.message)
        assertEquals(BillPart.AMOUNT, billProblem(draft("description" to "Cement", "amount" to ""))?.part)
        assertEquals(BillPart.PAID,
            billProblem(draft("description" to "Cement", "amount" to "100", "paidStatus" to "Partial", "paid" to "100"))?.part)
        assertNull(billProblem(draft("description" to "Cement", "amount" to "100")))
    }

    @Test fun datesAndPaymentNotesReadAsWords() {
        assertEquals("15 December 2026", billDate("2026-12-15"))
        assertEquals("Paid by UPI, 15 December", paidNote("UPI", "", "2026-12-15"))
        assertEquals("Paid in cash, receipt 9", paidNote("Cash", " receipt 9 ", "2026-12-15"))
    }
}
