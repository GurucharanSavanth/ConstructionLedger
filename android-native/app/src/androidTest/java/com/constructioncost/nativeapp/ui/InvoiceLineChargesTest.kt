package com.constructioncost.nativeapp.ui

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.constructioncost.nativeapp.domain.ExpenseLineInput
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class InvoiceLineChargesTest {
    /**
     * 10 x ₹100 less ₹100, plus 18% tax, is ₹1,062. It becomes line 1 with those charges already in it.
     * Turning invoice charges on afterwards must not take the discount or add the tax a second time.
     */
    @Test fun chargesInTheFirstLineAreNotAppliedAgain() {
        var draft = EntryDraft.fresh("project", "Purchase")
        mapOf("description" to "Steel", "mode" to "CALCULATED", "quantity" to "10", "rate" to "100",
            "discountAmount" to "100", "taxPercent" to "18").forEach { (key, value) -> draft = draft.with(key, value) }
        assertEquals(106_200L, LedgerViewModel.amount(draft))

        LedgerViewModel.keepInvoiceLine(draft, ExpenseLineInput("second", "Wire", 5_000L), null)
            .forEach { (key, value) -> draft = draft.with(key, value) }
        assertEquals(111_200L, LedgerViewModel.amount(draft))

        draft = draft.with("invoiceCharges", "true")
        assertEquals(111_200L, LedgerViewModel.amount(draft))
    }

    /** "Part" of the whole bill can be more than line 1, or not typed yet; neither is a reason to refuse line 2. */
    @Test fun aPartPaymentDoesNotStopTheFirstLine() {
        listOf("700", "").forEach { paid ->
            val draft = EntryDraft.fresh("project", "Purchase").with("description", "Cement").with("amount", "500")
                .with("paidStatus", "Partial").with("paid", paid)
            val changes = LedgerViewModel.keepInvoiceLine(draft, ExpenseLineInput("second", "Sand", 70_000L), null)
            assertEquals("1200", changes["amount"])
        }
    }

    /** Tax typed before quantity and rate is in no line when nothing is carried over, so it must not be wiped. */
    @Test fun chargesTypedOnABillThatIsNotCarriedAreKept() {
        val draft = EntryDraft.fresh("project", "Purchase").with("description", "Invoice").with("mode", "CALCULATED")
            .with("taxPercent", "18").with("transport", "500")
        val changes = LedgerViewModel.keepInvoiceLine(draft, ExpenseLineInput("first", "Cement", 100_000L), null)
        assertEquals(null, changes["taxPercent"])
        assertEquals(null, changes["transport"])
    }
}
