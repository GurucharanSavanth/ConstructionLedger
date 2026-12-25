package com.constructioncost.nativeapp.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.constructioncost.nativeapp.domain.*
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The redrawn payment and contract forms: what they link, what they show before saving and the exact paise they post. */
@RunWith(AndroidJUnit4::class)
class S5bFormsTest {
    @get:Rule(order = 0) val preferences = TestPreferencesRule()
    private val repository get() = ledger.repository
    @get:Rule(order = 1) val ledger = LedgerRule(preferences)
    @get:Rule(order = 2) val compose = createComposeRule()
    private var saved = 0
    private var onScreen by mutableStateOf(true)

    private fun open(kind: String, fontScale: Float = 1f, shrink: Float = 1f, appFont: Boolean = false): LedgerViewModel {
        runBlocking {
            repository.ensureDefaultProject()
            repository.saveExpense(ExpenseInput(id = "bill", projectId = "default-project", description = "Cement, 40 bags",
                amountPaise = 1_680_000, date = "2026-01-05"))
        }
        val vm = ledger.model()
        compose.runOnUiThread { vm.openNewEntry(kind) {} }
        compose.waitUntil(10_000) { vm.state.value.draft.kind == kind }
        compose.setContent {
            // Below 1 the same screen holds more dp, as a tablet does.
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density * shrink, fontScale)) {
                val form = @Composable { if (onScreen) EntryScreen(vm, noActions, { saved++ }) }
                if (appFont) WebTheme(form) else MaterialTheme { form() }
            }
        }
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("pay-form").fetchSemanticsNodes().isNotEmpty() }
        return vm
    }

    private fun show(matcher: SemanticsMatcher) = compose.onNodeWithTag("pay-form").performScrollToNode(matcher)

    /** A new payment starts on "In advance", as it names no bill or plan yet. */
    private fun tab(name: String) {
        show(hasText(name))
        compose.onNodeWithText(name).performClick()
    }

    @Test fun payingPartOfABillShowsWhatRemainsAndPostsExactlyThat() {
        val vm = open("Payment")
        tab("A bill")
        compose.await(hasText("Cement, 40 bags"))
        show(hasText("Cement, 40 bags"))
        compose.onNodeWithText("Cement, 40 bags").performClick()
        compose.waitUntil(10_000) { vm.state.value.draft.get("expense") == "bill" }
        show(hasText("How much did you pay?"))
        compose.onNodeWithText("How much did you pay?").assertTextContains("16,800")
        compose.onNodeWithText("How much did you pay?").performTextReplacement("6800")
        show(hasText("${Money.format(1_000_000)} unpaid"))
        compose.onNodeWithText("Review").performClick()
        compose.onNodeWithTag("slip").assertExists()
        compose.onNodeWithText("Save entry").performClick()
        compose.waitUntil(10_000) { saved == 1 }
        assertEquals(680_000L, runBlocking { repository.summary("default-project").first().paidPaise })
        assertEquals(1_000_000L, runBlocking { repository.summary("default-project").first().outstandingPaise })
    }

    @Test fun aReceiptDeletedInFilesCanBeTakenOffThePayment() {
        val vm = open("Payment")
        compose.runOnUiThread { vm.field("amount", "500"); vm.field("attachments", "gone") }
        show(hasText("Unlink the missing file"))
        compose.onNodeWithText("Unlink the missing file").performClick()
        compose.waitUntil(10_000) { vm.state.value.draft.get("attachments").isBlank() }
        compose.onNodeWithText("Review").performClick()
        compose.onNodeWithText("Save entry").performClick()
        compose.waitUntil(10_000) { saved == 1 }
        assertEquals(50_000L, runBlocking { repository.payments("default-project").first().single().amountPaise })
    }

    @Test fun payingInAdvanceDropsTheChosenBill() {
        val vm = open("Payment")
        tab("A bill")
        compose.await(hasText("Cement, 40 bags"))
        show(hasText("Cement, 40 bags"))
        compose.onNodeWithText("Cement, 40 bags").performClick()
        compose.waitUntil(10_000) { vm.state.value.draft.get("expense") == "bill" }
        show(hasText("In advance"))
        compose.onNodeWithText("In advance").performClick()
        compose.waitUntil(10_000) { vm.state.value.draft.get("expense").isBlank() }
        compose.runOnUiThread { vm.field("note", "Paid at site") }
        compose.onNodeWithText("Review").performClick()
        compose.onNode(hasText("Paid at site") and hasAnyAncestor(hasTestTag("slip"))).assertExists()
        compose.onNodeWithText("Save entry").performClick()
        compose.waitUntil(10_000) { saved == 1 }
        val payment = runBlocking { repository.payments("default-project").first().single() }
        assertEquals(1_680_000L, payment.amountPaise)
        assertEquals(0L, payment.allocatedPaise)
    }

    @Test fun aBillWithoutASupplierKeepsTheSupplierAlreadyChosen() {
        val vm = open("Payment")
        runBlocking {
            repository.saveVendor(VendorInfo("ravi", "default-project", "Ravi Masonry"))
            repository.saveVendor(VendorInfo("tiler", "default-project", "Tile House"))
            repository.saveExpense(ExpenseInput(id = "tiles", projectId = "default-project", description = "Floor tiles",
                amountPaise = 100_000, date = "2026-01-06", vendorId = "tiler"))
        }
        fun pick(name: String, id: String) {
            compose.await(hasText(name))
            show(hasText(name))
            compose.onNodeWithText(name).performClick()
            compose.waitUntil(10_000) { vm.state.value.draft.get("expense") == id }
        }
        fun drop() {
            tab("In advance")
            compose.waitUntil(10_000) { vm.state.value.draft.get("expense").isBlank() }
            tab("A bill")
        }
        compose.runOnUiThread { vm.field("vendor", "ravi"); vm.field("supplierName", "Ravi Masonry") }
        tab("A bill")
        pick("Cement, 40 bags", "bill")
        assertEquals("ravi", vm.state.value.draft.get("vendor"))
        // A bill that names a supplier still brings its own.
        drop()
        pick("Floor tiles", "tiles")
        assertEquals("tiler", vm.state.value.draft.get("vendor"))
        drop()
        compose.runOnUiThread { vm.field("vendor", "ravi"); vm.field("supplierName", "Ravi Masonry") }
        pick("Cement, 40 bags", "bill")
        compose.onNodeWithText("Review").performClick()
        compose.onNodeWithText("Save entry").performClick()
        compose.waitUntil(10_000) { saved == 1 }
        val payment = runBlocking { repository.payments("default-project").first().single() }
        assertEquals("ravi", payment.vendorId)
        assertEquals(1_680_000L, payment.allocatedPaise)
    }

    /** The plan names no supplier and one is typed: a bill of another supplier would be refused only at save. */
    @Test fun onAPlanOnlyTheChosenSuppliersBillsAreOfferedAndTheTabIsKept() {
        val vm = open("Payment")
        runBlocking {
            repository.saveVendor(VendorInfo("x", "default-project", "Supplier X"))
            repository.saveVendor(VendorInfo("y", "default-project", "Supplier Y"))
            repository.saveExpense(ExpenseInput(id = "tiles", projectId = "default-project", description = "Floor tiles",
                amountPaise = 100_000, date = "2026-01-06", vendorId = "y"))
        }
        compose.runOnUiThread { vm.field("vendor", "x"); vm.field("supplierName", "Supplier X") }
        tab("A plan")
        show(hasText("Is there a bill for this work?"))
        compose.onNodeWithText("Is there a bill for this work?").performClick()
        compose.await(hasText("Cement, 40 bags"))
        compose.onNodeWithText("Floor tiles").assertDoesNotExist()
        compose.onNodeWithText("Close").performClick()
        // Leaving the form and coming back to the kept draft stays on the same tab.
        compose.runOnUiThread { onScreen = false }
        compose.waitForIdle()
        compose.runOnUiThread { onScreen = true }
        compose.await(hasTestTag("pay-form"))
        show(hasText("Is there a bill for this work?"))
    }

    /** The shared message goes when it is read, so the field at fault has to say what is missing itself. */
    private fun refused(vm: LedgerViewModel, message: String, vararg marked: Pair<String, String>) {
        compose.onNodeWithText("Review").performClick()
        compose.waitUntil(10_000) { vm.state.value.actionError != null }
        assertEquals(message, vm.state.value.actionError)
        compose.runOnUiThread { vm.dismissActionError() }
        marked.forEach { (label, error) ->
            show(hasText(label))
            compose.onNodeWithText(label).assert(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.Error, error))
        }
    }

    @Test fun aPaymentWithNoAmountMarksTheAmount() =
        refused(open("Payment"), "Enter the amount.", "How much did you pay?" to "Enter the amount")

    @Test fun aPlanWithNoAmountMarksTheAmount() {
        val vm = open("Plan")
        compose.runOnUiThread { vm.field("description", "Masonry") }
        refused(vm, "Enter the amount.", "How much will you pay?" to "Enter the amount")
    }

    @Test fun anEmptyPlanMarksTheAmountAndWhatItIsFor() =
        refused(open("Plan"), "Enter a description.", "How much will you pay?" to "Enter the amount", "What is it for?" to "Enter a description.")

    @Test fun anEmptyContractMarksTheAmountAndWhatWasAgreed() =
        refused(open("Contract"), "Enter a description.", "Agreed amount" to "Enter the amount", "What was agreed?" to "Enter a description.")

    @Test fun aPartPaidPlanSaysWhyItsAmountAndSupplierStay() {
        val vm = open("Plan")
        val slab = InstalmentInput("slab", "default-project", "Slab", 1_000_000, "2030-01-01", vendorId = "ram")
        val plan = runBlocking {
            repository.saveVendor(VendorInfo("ram", "default-project", "Ram"))
            repository.saveVendor(VendorInfo("shyam", "default-project", "Shyam"))
            repository.saveInstalment(slab)
            repository.savePayment(PaymentInput("cash", projectId = "default-project", amountPaise = 400_000, date = "2026-01-10",
                vendorId = "ram", instalmentId = "slab"))
            repository.instalments("default-project").first().single()
        }
        compose.runOnUiThread { vm.editInstalment(plan) {} }
        compose.waitUntil(10_000) { vm.state.value.draft.id == "slab" && !vm.state.value.saving }
        compose.await(hasText("₹4,000 is already paid on this plan."))
        show(hasText("Cannot be changed after a payment."))
        compose.runOnUiThread { vm.field("amount", "3000") }
        compose.onNodeWithText("Review changes").performClick()
        compose.waitUntil(10_000) { vm.state.value.actionError != null }
        val low = "₹4,000 is already paid on this plan. The amount cannot be lower."
        assertEquals(low, vm.state.value.actionError)
        compose.onNodeWithTag("slip").assertDoesNotExist()
        // The save refuses in the same words, whichever form it comes from.
        fun refusal(input: InstalmentInput) = runCatching { runBlocking { repository.saveInstalment(input.copy(revision = plan.revision)) } }.exceptionOrNull()?.message
        assertEquals(low, refusal(slab.copy(amountPaise = 300_000)))
        assertEquals("The supplier of a plan cannot be changed after a payment.", refusal(slab.copy(vendorId = "shyam")))
        assertEquals(1_000_000L, runBlocking { repository.instalments("default-project").first().single().amountPaise })
    }

    private fun reminderDatesStandUnderTheirDots(fontScale: Float) {
        val vm = open("Plan", fontScale)
        val due = LocalDate.now().plusDays(20)
        compose.runOnUiThread { vm.field("date", due.toString()); vm.field("remind", "true") }
        show(hasTestTag("reminder-line"))
        val day = DateTimeFormatter.ofPattern("d MMM")
        fun bounds(matcher: SemanticsMatcher) = compose.onNode(matcher, useUnmergedTree = true).getUnclippedBoundsInRoot()
        val line = bounds(hasTestTag("reminder-line"))
        val width = line.right - line.left
        val start = bounds(hasText(due.minusDays(3).format(day)))
        val last = bounds(hasText("${due.format(day)}, due"))
        val startDot = line.left + width * .66f
        val dueDot = line.left + width * .82f
        // On a narrow screen large words stop at the edge of the line instead of running off it.
        val centred = minOf(dueDot, line.right - (last.right - last.left) / 2)
        assertTrue("$last is not centred on its dot at $dueDot", abs(((last.left + last.right) / 2 - centred).value) < 2)
        assertTrue("$start is not under its dot at $startDot", start.left <= startDot && start.right >= startDot)
        assertTrue("$start covers $last", start.right <= last.left || start.top >= last.bottom)
    }

    @Test fun theReminderDatesStandUnderTheirDots() = reminderDatesStandUnderTheirDots(1f)
    @Test fun atLargerTextTheReminderDatesStillStandUnderTheirDots() = reminderDatesStandUnderTheirDots(2f)

    @Test fun atLargerTextTheBillsAmountGoesUnderItsName() {
        open("Payment", 2f)
        tab("A bill")
        compose.await(hasText("Cement, 40 bags"))
        show(hasText("Cement, 40 bags"))
        val name = compose.onNodeWithText("Cement, 40 bags", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val amount = compose.onNodeWithText(Money.format(1_680_000), useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue("$amount is beside $name", amount.top >= name.bottom)
    }

    @Test fun besideAFilledFormTheEmptySlipSaysWhy() {
        val vm = open("Payment", shrink = .3f)
        tab("A bill")
        compose.await(hasText("Cement, 40 bags"))
        show(hasText("Cement, 40 bags"))
        compose.onNodeWithText("Cement, 40 bags").performClick()
        compose.waitUntil(10_000) { vm.state.value.draft.get("expense") == "bill" }
        show(hasText("How much did you pay?"))
        compose.onNodeWithText("How much did you pay?").performTextReplacement("900000")
        compose.await(hasText("That is more than", substring = true) and hasAnyAncestor(hasTestTag("live-slip")))
    }

    @Test fun onAWideScreenANewEntryIsKeptOnThisDevice() {
        open("Payment", shrink = .3f)
        compose.await(hasText("Kept on this device as you type"))
    }

    @Test fun aContractShowsItsInstalmentsAndRefusesRowsThatDoNotAddUp() {
        val vm = open("Contract")
        compose.runOnUiThread { vm.field("description", "Electrical work"); vm.field("count", "3") }
        show(hasText("Agreed amount"))
        compose.onNodeWithText("Agreed amount").performTextInput("3000")
        show(hasText("Adds up to the agreed ${Money.format(300_000)}"))
        show(hasContentDescription("Instalment 1 amount (₹)"))
        compose.onNodeWithContentDescription("Instalment 1 amount (₹)").assertTextContains("1,000")
        compose.runOnUiThread { vm.field("note", "Old note") }
        show(hasText("Note"))
        compose.onNodeWithText("Note").performTextReplacement("")
        compose.onNodeWithText("Note").assertExists()
        show(hasText("Instalment 2 amount (₹)") or hasContentDescription("Instalment 2 amount (₹)"))
        compose.onNodeWithContentDescription("Instalment 2 amount (₹)").performTextReplacement("900")
        compose.waitUntil(10_000) { vm.state.value.draft.get("schedules").isNotBlank() }
        compose.onNodeWithText("Review").performClick()
        compose.waitUntil(10_000) { vm.state.value.actionError != null }
        compose.onNodeWithTag("slip").assertDoesNotExist()
        compose.onNodeWithContentDescription("Instalment 2 amount (₹)").performTextReplacement("1000")
        compose.onNodeWithText("Review").performClick()
        compose.onNodeWithTag("slip").assertExists()
        compose.onNodeWithText("Save entry").performClick()
        compose.waitUntil(10_000) { saved == 1 }
        val instalments = runBlocking { repository.instalments("default-project").first() }
        assertEquals(listOf(100_000L, 100_000L, 100_000L), instalments.map { it.amountPaise })
        assertEquals(0L, runBlocking { repository.summary("default-project").first().paidPaise })
    }

    @Test fun editingAContractSaysItsCategoryReachesEveryInstalment() {
        val vm = open("Contract")
        val warning = hasText("changed on every instalment", substring = true)
        compose.runOnUiThread { vm.field("COST", "head") }
        compose.waitForIdle()
        compose.onNode(warning).assertDoesNotExist()
        val contract = runBlocking {
            repository.saveClassification(ClassificationInfo("head", "default-project", "Wiring", "COST_HEAD"))
            repository.saveCommitment(CommitmentInput("roof", "default-project", "Roof work", 100_000, "2026-01-01", classificationIds = listOf("head"),
                schedules = listOf(InstalmentInput("one", "default-project", "First", 100_000, "2030-01-01", classificationIds = listOf("head")))))
            repository.commitments("default-project").first().single()
        }
        val plans = runBlocking { repository.instalments("default-project").first() }
        compose.runOnUiThread { vm.editCommitment(contract, plans) {}; vm.confirmDraftReplacement() }
        compose.waitUntil(10_000) { vm.state.value.draft.id == "roof" && !vm.state.value.saving }
        compose.waitUntil(10_000) { runCatching { show(warning) }.isSuccess }
    }

    @Test fun aContractOffersUnitsByTheirNames() {
        val vm = open("Contract")
        compose.runOnUiThread { vm.field("mode", "CALCULATED"); vm.field("quantityUnit", "sqft"); vm.field("rateUnit", "sq100") }
        show(hasContentDescription("Contract quantity unit: sq ft"))
        show(hasContentDescription("Contract rate unit: 100 sq ft"))
    }

    @Test fun instalmentsTooLargeToAddUpSaySoInsteadOfClosingTheApp() {
        val vm = open("Contract")
        compose.runOnUiThread { vm.field("description", "Work"); vm.field("amount", "3000"); vm.field("count", "2") }
        for (row in 1..2) {
            show(hasContentDescription("Instalment $row amount (₹)"))
            compose.onNodeWithContentDescription("Instalment $row amount (₹)").performTextReplacement("60000000000000000")
        }
        show(hasText("Those amounts are too large to add up."))
    }

    @Test fun atLargerTextTheNumberColumnKeepsItsNameOnOneLine() {
        val vm = open("Contract", fontScale = 1.3f, appFont = true) // The width of "No." depends on the font.
        compose.runOnUiThread { vm.field("description", "Work"); vm.field("amount", "3000"); vm.field("count", "2") }
        show(hasText("No."))
        fun height(text: String) = compose.onNodeWithText(text, useUnmergedTree = true).getUnclippedBoundsInRoot().run { bottom - top }
        // A wrapped stop makes the name two lines tall, and the second line is easily lost under what follows.
        assertEquals(height("Due").value, height("No.").value, 1f)
    }

    @Test fun atLargerTextEachInstalmentAmountKeepsItsName() {
        val vm = open("Contract", fontScale = 1.5f)
        compose.runOnUiThread { vm.field("description", "Work"); vm.field("amount", "3000"); vm.field("count", "2") }
        show(hasText("Instalment 2 amount (₹)"))
    }
}
