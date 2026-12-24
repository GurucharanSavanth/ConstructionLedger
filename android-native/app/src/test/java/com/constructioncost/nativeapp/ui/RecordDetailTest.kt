package com.constructioncost.nativeapp.ui

import com.constructioncost.nativeapp.domain.*
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

class RecordDetailTest {
    private fun bill(amount: Long, lines: List<ExpenseLineInput> = emptyList(), calculation: DetailedAmount? = null,
        parts: List<ClassificationPart> = emptyList()) = ExpenseInput(id = "bill", projectId = "p", description = "Steel",
        amountPaise = amount, date = "2026-10-15", lines = lines, calculation = calculation, classifications = parts)

    // Amounts are formatted by the platform, so labels are built with the same formatter.
    private fun rupees(paise: Long) = Money.format(paise)

    @Test fun calculatedBillListsItsQuantityAndChargesThatAddUpToTheSavedTotal() {
        val calculation = DetailedAmount("6.2", "68000", transport = "6200.50", quantityUnit = "tonne", rateUnit = "tonne")
        val line = ExpenseLineInput("line", "Steel", 42_780_050, "CALCULATED", "6.2", "68000", quantityUnit = "tonne", rateUnit = "tonne")
        assertEquals(listOf(BillRow("6.2 tonnes at ${rupees(6_800_000)}", 42_160_000), BillRow("Transport", 620_050)),
            billRows(bill(42_780_050, listOf(line), calculation)))
    }

    @Test fun roundedPartsThatDoNotAddUpAreNotShownAsAmounts() {
        // 1.5 at one paisa plus 50% tax posts 2 paise, while the rounded parts are 2 and 1.
        val calculation = DetailedAmount("1.5", "0.01", taxPercent = "50")
        assertEquals(listOf(BillRow("1.5 units at ${rupees(1)}", null)), billRows(bill(2, calculation = calculation)))
    }

    @Test fun savedLinesKeepTheirAmountsAndOnlyNameTheChargesTheyAlreadyHold() {
        val lines = listOf(ExpenseLineInput("a", "Sand", 6_240), ExpenseLineInput("b", "Gravel", 4_160))
        assertEquals(listOf(BillRow("Sand", 6_240), BillRow("Gravel", 4_160), BillRow("Line amounts include transport ${rupees(400)}", null)),
            billRows(bill(10_400, lines, DetailedAmount("1", "100.00", transport = "4.00"))))
    }

    @Test fun oneInvoiceLineWithChargesNamesTheLineNotTheStandInUnit() {
        // Saved as the entry form saves it: the line holds its share, the calculation is "1 × sum of line bases".
        val line = ExpenseLineInput("a", "Binding wire", 590_000, quantity = "10", rate = "500",
            legacyJson = "{\"_nativeInvoiceBasePaise\":\"500000\"}")
        assertEquals(listOf(BillRow("Binding wire · 10 units at ${rupees(50_000)}", 500_000), BillRow("Tax", 90_000)),
            billRows(bill(590_000, listOf(line), DetailedAmount("1", "5000.00", taxAmount = "900"))))
    }

    @Test fun quantityOfOneStaysSingular() {
        assertEquals(listOf(BillRow("1.0 tonne at ${rupees(100)}", 100)),
            billRows(bill(100, calculation = DetailedAmount("1.0", "1", quantityUnit = "tonne", rateUnit = "tonne"))))
    }

    @Test fun savedUnitCodesAreReadAsUnitNames() {
        assertEquals(listOf(BillRow("250 sq ft at ${rupees(450_000)} per 100 sq ft", 1_125_000)),
            billRows(bill(1_125_000, calculation = DetailedAmount("250", "4500", quantityUnit = "sqft", rateUnit = "sq100"))))
    }

    @Test fun plainFinalAmountHasNothingToBreakDownAndUnreadableValuesDoNotThrow() {
        assertEquals(emptyList<BillRow>(), billRows(bill(5_000, listOf(ExpenseLineInput("a", "Steel", 5_000)))))
        assertEquals(listOf(BillRow("old unit at ₹rate", null)), billRows(bill(5_000, calculation = DetailedAmount("old", "rate"))))
    }

    @Test fun everyCategoryAndKindOfCostIsListedWithItsShare() {
        val nodes = listOf(ClassificationInfo("structure", "p", "Structure", "COST_HEAD"),
            ClassificationInfo("steel", "p", "Steel", "COST_SUBHEAD", "structure", archived = true),
            ClassificationInfo("cement", "p", "Cement", "COST_HEAD"), ClassificationInfo("slab", "p", "Ground floor slab", "STAGE"))
        val saved = bill(20_000, listOf(ExpenseLineInput("a", "Bars", 12_000, nature = "Material"), ExpenseLineInput("b", "Binding", 8_000, nature = "Equipment Hire")),
            parts = listOf(ClassificationPart("steel", "COST", 12_000), ClassificationPart("cement", "COST", 8_000),
                ClassificationPart("slab", "WORK", 20_000)))
        assertEquals(listOf("Cost head" to "Structure / Steel · ${rupees(12_000)}\nCement · ${rupees(8_000)}",
            "Stage" to "Ground floor slab",
            "Kind of cost" to "Material · ${rupees(12_000)}\nEquipment hire · ${rupees(8_000)}"), billCategories(saved, nodes))
        // A blank kind reads as it does on the form.
        assertEquals(listOf("Kind of cost" to "Not set"), billCategories(bill(100, listOf(ExpenseLineInput("c", "Sand", 100))), nodes))
    }

    private fun payment(id: String, amount: Long, allocated: Long, kind: String = "PAYMENT", original: String? = null) =
        PaymentRow(id, "p", amount, "2026-11-15", kind = kind, originalPaymentId = original, allocatedPaise = allocated)

    @Test fun cashTrailSeparatesReturnedMoneyFromWhatIsStillOnBills() {
        val paid = payment("cash", 10_000, 8_000)
        val refund = payment("refund", 3_000, 3_000, "REFUND", "cash")
        val other = payment("other", 500, 0, "REFUND", "someone else")
        assertEquals(CashTrail(0, 8_000, 2_000), cashTrail(paid, listOf(paid, other)))
        assertEquals(CashTrail(3_000, 5_000, 2_000), cashTrail(paid, listOf(paid, refund, other)))
        assertEquals(CashTrail(10_000, 0, 0), cashTrail(paid, listOf(paid, payment("reversal", 10_000, 8_000, "REVERSAL", "cash"))))
    }

    private fun plan(id: String, due: String, paid: Long = 0, cancelled: Boolean = false) = InstalmentRow(id, "p", id, 7_500_000, due,
        commitmentId = "contract", paidPaise = paid, outstandingPaise = 7_500_000 - paid, cancelled = cancelled)

    @Test fun aCancelledScheduleIsNoLongerPlannedButWhatWasPaidOnItStillCounts() {
        assertEquals(ContractMoney(15_000_000, 2_500_100, 12_500_000), contractMoney(listOf(plan("a", "2026-12-11"),
            plan("b", "2027-01-11", paid = 2_500_000), plan("c", "2027-02-11", paid = 100, cancelled = true))))
        // Cancelling the whole contract cancels its paid instalments too.
        assertEquals(ContractMoney(0, 7_500_000, 0), contractMoney(listOf(plan("a", "2026-12-11", paid = 7_500_000, cancelled = true),
            plan("b", "2027-01-11", cancelled = true))))
    }

    @Test fun schedulesRunByDateAndSayWhereTheyStand() {
        val far = plan("far", "+10000-01-01")
        val near = plan("near", "9999-12-31")
        assertEquals(listOf("near", "far"), orderedSchedules(listOf(far, near, far.copy(id = "x", commitmentId = null)), "contract").map { it.id })
        val today = LocalDate.parse("2026-12-15")
        assertEquals(PlanState.LATE, planState(plan("a", "2026-12-14", paid = 100), today))
        assertEquals(PlanState.OPEN, planState(plan("a", "2026-12-15"), today))
        assertEquals(PlanState.PART, planState(plan("a", "2026-12-16", paid = 100), today))
        assertEquals(PlanState.PAID, planState(plan("a", "2026-12-01", paid = 7_500_000), today))
        assertEquals(PlanState.CANCELLED, planState(plan("a", "2026-12-01", cancelled = true), today))
    }
}
