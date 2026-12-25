package com.constructioncost.nativeapp.ui

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.constructioncost.nativeapp.data.repository.LedgerRepository
import com.constructioncost.nativeapp.domain.ClassificationPart
import com.constructioncost.nativeapp.domain.ExpenseInput
import com.constructioncost.nativeapp.domain.ExpenseLineInput
import com.constructioncost.nativeapp.domain.ExpenseFilter
import com.constructioncost.nativeapp.domain.Money
import com.constructioncost.nativeapp.domain.ProjectInfo
import com.constructioncost.nativeapp.platform.UiActions
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith

/** The Add list, the question before an unfinished entry is dropped, and the bill form's amount, payment, lines, categories and errors. */
@RunWith(AndroidJUnit4::class)
class BillEntryS5aTest {
    @get:Rule(order = 0) val preferences = TestPreferencesRule()
    private var repository: LedgerRepository? = null
    private val models = ViewModelStore()
    @get:Rule(order = 1) val cleanup = object : ExternalResource() {
        override fun after() {
            InstrumentationRegistry.getInstrumentation().runOnMainSync { models.clear() }
            repository?.close()
        }
    }
    @get:Rule(order = 2) val compose = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val actions = UiActions(importDocument = {}, viewDocument = {}, shareDocument = {}, exportDocument = {},
        renameDocument = { _, _ -> }, newRevision = {}, deleteDocument = {}, createBackup = {}, restoreBackup = {},
        importLegacy = {}, exportCsv = {}, exportPdf = {}, notifyMessage = {}, setReminders = {})

    private fun await(matcher: SemanticsMatcher) =
        compose.waitUntil(15_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
    private fun awaitGone(matcher: SemanticsMatcher) =
        compose.waitUntil(15_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isEmpty() }
    private fun scrollTo(matcher: SemanticsMatcher) = compose.onNode(hasScrollToNodeAction()).performScrollToNode(matcher)

    private fun form(vararg fields: Pair<String, String>): LedgerViewModel {
        val model = model(*fields)
        compose.setContent { WebTheme { EntryScreen(model, actions, {}) } }
        await(hasScrollToNodeAction())
        return model
    }

    private fun model(vararg fields: Pair<String, String>): LedgerViewModel {
        val ledger = LedgerRepository.inMemory(context).also { repository = it }
        runBlocking { ledger.saveProject(ProjectInfo("s5a", "Riverside house")) }
        val draft = fields.fold(EntryDraft.fresh("s5a", "Purchase")) { draft, (key, value) -> draft.with(key, value) }
        lateinit var model: LedgerViewModel
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            model = LedgerViewModel(context, ledger,
                SavedStateHandle(mapOf("project" to "s5a", "draft" to draft.json())), preferences.preferences.store)
            models.put("s5a", model)
        }
        runBlocking { withTimeout(10_000) { model.state.first { it.ready } } }
        return model
    }

    private fun lines(vararg items: ExpenseLineInput) = JSONArray(items.map { LedgerViewModel.lineJson(it) }).toString()
    private fun onMain(run: () -> Unit) = InstrumentationRegistry.getInstrumentation().runOnMainSync(run)

    @Test fun theAddListKeepsOneUnfinishedEntryAndAsksBeforeDroppingIt() {
        val ledger = LedgerRepository.inMemory(context).also { repository = it }
        runBlocking { ledger.ensureDefaultProject() }
        compose.setContent { BuildLedgerApp(ledger, actions, preferences.preferences.store) }
        await(hasTestTag("today"))
        compose.onNodeWithContentDescription("Add Entry").performClick()
        await(hasText("What happened?"))
        compose.onNodeWithText("Bought materials").performClick()
        await(hasText("How much was it?") and hasSetTextAction())
        compose.onNodeWithText("How much was it?").performTextInput("16800")
        scrollTo(hasText("What did you buy?"))
        compose.onNodeWithText("What did you buy?").performTextInput("Cement, 40 bags")
        compose.onNodeWithContentDescription("Back").performClick()

        val unfinished = hasText("Continue: Cement, 40 bags") and hasText("Bought materials, ${Money.format(1_680_000)}, not saved yet")
        await(unfinished)
        scrollTo(hasText("Paid someone"))
        compose.onNodeWithText("Paid someone").performClick()
        await(hasText("You have an unfinished entry"))
        compose.onNodeWithText("Keep it").performClick()
        awaitGone(hasText("You have an unfinished entry"))
        scrollTo(unfinished)
        compose.onNode(unfinished).performClick()
        await(hasText("Cement, 40 bags") and hasSetTextAction())

        compose.onNodeWithContentDescription("Back").performClick()
        await(hasText("What happened?"))
        scrollTo(hasText("Paid someone"))
        compose.onNodeWithText("Paid someone").performClick()
        await(hasText("Discard it and start Paid someone"))
        compose.onNodeWithText("Discard it and start Paid someone").performClick()
        await(hasText("What is this payment for?"))
        assertEquals(0, runBlocking { ledger.expenses("default-project", ExpenseFilter()).first().size })
    }

    @Test fun aWorkedCostStaysWhenSwitchedToAFinalAmountAndPaidInFullPostsItOnce() {
        val model = form("mode" to "CALCULATED", "quantity" to "40", "rate" to "420", "description" to "Cement, 40 bags")
        await(hasText("Cost, worked out below"))
        compose.onNodeWithText("Final amount").performClick()
        await(hasText("Change to a final amount?"))
        compose.onNodeWithText("Use a final amount").performClick()
        compose.waitUntil(10_000) { model.state.value.draft.get("mode") == "DIRECT_AMOUNT" }
        assertEquals("16800", model.state.value.draft.get("amount"))
        // The quantity typed earlier stays with the bill, shown as a row.
        scrollTo(hasText("Quantity, for reference"))

        scrollTo(hasContentDescription("Paid already: In full"))
        compose.onNodeWithContentDescription("Paid already: In full").performClick()
        compose.onNodeWithText("Review").performClick()
        await(hasText("Review entry"))
        // The note tells the slip row apart from the same figure in the bar behind it.
        compose.onNode(hasText("Cash out") and hasText("Paid now", substring = true) and hasText(Money.format(1_680_000))).assertExists()
        compose.onNodeWithText("Nothing paid yet").assertDoesNotExist()
        compose.onNodeWithText("Save entry").performClick()
        val ledger = repository!!
        compose.waitUntil(30_000) { runBlocking { ledger.expenses("s5a").first().size == 1 } }
        assertEquals(1_680_000L, runBlocking { ledger.summary("s5a").first().recordedPaise })
        assertEquals(1_680_000L, runBlocking { ledger.summary("s5a").first().paidPaise })
    }

    @Test fun aBillNumberThatIsNotAcceptedIsRefusedWithoutRecovery() {
        val model = form("amount" to "125", "description" to "Sand", "invoiceNumber" to "7".repeat(201))
        compose.onNodeWithText("Review").performClick()
        compose.waitUntil(10_000) { model.state.value.actionError != null || model.state.value.recoveryRequired }
        assertEquals(false, model.state.value.recoveryRequired)
        assertEquals("Invalid invoice number", model.state.value.actionError)
    }

    @Test fun thePartPaidFieldGroupsItsDigits() {
        form("description" to "Cement", "amount" to "16800", "paidStatus" to "Partial", "paid" to "6800")
        scrollTo(hasText("How much was paid?"))
        compose.onNodeWithText("How much was paid?").assertTextContains("6,800")
    }

    @Test fun aRateGroupsItsDigitsAndAQuantityDoesNot() {
        form("description" to "Steel", "mode" to "CALCULATED", "quantity" to "1700", "rate" to "62000")
        scrollTo(hasText("Rate (₹)"))
        compose.onNodeWithText("Rate (₹)").assertTextContains("62,000")
        compose.onNodeWithText("Quantity").assertTextContains("1700")
    }

    @Test fun aMissingDescriptionIsSaidBesideItsFieldAndNothingOpens() {
        val model = form("amount" to "125")
        compose.onNodeWithText("Review").performClick()
        await(hasText("Say what this was"))
        scrollTo(hasText("What did you buy?"))
        compose.onNode(hasText("What did you buy?") and hasSetTextAction())
            .assert(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.Error, "Enter a description."))
        compose.onNodeWithText("Review entry").assertDoesNotExist()
        compose.onNodeWithText("What did you buy?").performTextInput("Sand")
        awaitGone(hasText("Say what this was"))
        assertEquals("125", model.state.value.draft.get("amount"))
    }

    @Test fun aChargeClearedForRetypingKeepsItsKindAndItsBox() {
        val model = form("revision" to "1", "mode" to "CALCULATED", "quantity" to "10", "rate" to "100",
            "discountPercent" to "5", "description" to "Cement", "originalAmount" to "95000")
        scrollTo(hasContentDescription("Discount percentage"))
        compose.onNodeWithContentDescription("Discount percentage").performTextReplacement("")
        compose.onNodeWithContentDescription("Discount percentage").performTextInput("10")
        compose.waitUntil(10_000) { model.state.value.draft.get("discountPercent") == "10" }
        assertTrue(model.state.value.draft.get("discountAmount") in listOf("", "0"))
    }

    @Test fun reviewListsEachLineAndLeavesOutChargesThatAreSwitchedOff() {
        form("description" to "Materials", "amount" to "28000.00", "invoiceCharges" to "false", "taxPercent" to "18",
            "invoiceLines" to lines(ExpenseLineInput("one", "Cement", 1_680_000), ExpenseLineInput("two", "River sand", 840_000),
                ExpenseLineInput("three", "Binding wire", 280_000)))
        compose.onNodeWithText("Review").performClick()
        await(hasText("Review entry"))
        val slip = hasAnyAncestor(isDialog())
        compose.onNode(hasText("River sand") and hasText(Money.format(840_000)) and slip).assertExists()
        compose.onNode(hasText("Tax, 18%") and slip).assertDoesNotExist()
        compose.onNode(hasText(Money.format(3_304_000), substring = true) and slip).assertDoesNotExist()
        compose.onNode(hasText("with tax", substring = true) and slip).assertDoesNotExist()
    }

    @Test fun theSlipNamesTheCategoryItsLinesStoreAndNotAnUnusedPick() {
        form("description" to "Shop bill", "amount" to "3000", "COST" to "steel", "invoiceLines" to lines(
            LedgerViewModel.withLineClasses(ExpenseLineInput("one", "Cement bags", 300_000), mapOf("COST" to "cement"))))
        compose.onNodeWithText("Review").performClick()
        await(hasText("Review entry"))
        val slip = hasAnyAncestor(isDialog())
        compose.onNode(hasText("Cost head") and hasText("cement") and slip).assertExists()
        compose.onNode(hasText("steel") and slip).assertDoesNotExist()
    }

    @Test fun anOldDraftWhoseAmountIsNotItsLinesTotalOffersTheTotal() {
        val model = form("description" to "Materials", "amount" to "350",
            "invoiceLines" to lines(ExpenseLineInput("one", "Cement", 10_000), ExpenseLineInput("two", "Sand", 20_000)))
        assertEquals("350", model.state.value.draft.get("amount"))
        scrollTo(hasText("Use the lines total"))
        compose.onNodeWithText("Use the lines total").performClick()
        compose.waitUntil(10_000) { model.state.value.draft.get("amount") == "300" }
        awaitGone(hasText("Use the lines total"))
    }

    @Test fun aReferenceQuantityStaysInSightOnTheEmptyLinesTab() {
        form("description" to "Steel", "amount" to "52700", "quantity" to "850", "quantityUnit" to "kg",
            "rate" to "62000", "rateUnit" to "tonne")
        compose.onNodeWithText("Invoice lines").performClick()
        scrollTo(hasText("850 kg at ₹62000 per tonne"))
    }

    @Test fun anUnfinishedChangeToAPlanIsNotCalledABill() {
        val model = model("kind" to "Plan", "revision" to "2", "amount" to "5000", "description" to "Second stage")
        compose.setContent { WebTheme { AddList(model, {}, {}) } }
        await(hasText("Edit: Plan a payment, ${Money.format(500_000)}, not saved yet"))
    }

    @Test fun aReceiptDeletedInFilesCanBeTakenOffTheBill() {
        val model = form("description" to "Cement", "amount" to "18500", "attachments" to "gone")
        val ledger = repository!!
        onMain { model.saveDraft {} }
        compose.waitUntil(10_000) { model.state.value.actionError != null }
        assertEquals("A chosen file is no longer in Files. Unlink it here and save again.", model.state.value.actionError)
        scrollTo(hasText("1 attached"))
        compose.onNodeWithText("1 attached").performClick()
        scrollTo(hasText("File no longer available"))
        compose.onNodeWithContentDescription("Unlink the missing file").performClick()
        compose.waitUntil(10_000) { model.state.value.draft.get("attachments").isBlank() }
        onMain { model.saveDraft {} }
        compose.waitUntil(10_000) { runBlocking { ledger.expenses("s5a").first().singleOrNull()?.amountPaise == 1_850_000L } }
    }

    /** Line 1 has no cost head of its own. Only the stored split still says the bill's, which stays when the other line goes. */
    @Test fun removingTheLineWithItsOwnCategoryKeepsTheBillsOnTheRest() {
        val saved = ExpenseInput(id = "part", projectId = "s5a", description = "Shop bill", amountPaise = 100_000, date = "2026-12-10", revision = 0,
            lines = listOf(ExpenseLineInput("a", "Cement", 60_000),
                LedgerViewModel.withLineClasses(ExpenseLineInput("b", "Mason", 40_000), mapOf("COST" to "labour"))),
            classifications = listOf(ClassificationPart("material", "COST", 60_000), ClassificationPart("labour", "COST", 40_000)))
        val model = form(*LedgerViewModel.draftForExpense(saved).fields.toList().toTypedArray())
        scrollTo(hasText("Edit invoice lines"))
        compose.onNodeWithText("Edit invoice lines").performClick()
        scrollTo(hasText("Mason"))
        compose.onNodeWithText("Mason").performClick()
        await(hasText("Keep line"))
        compose.onNode(hasScrollToNodeAction() and hasAnyAncestor(isDialog())).performScrollToNode(hasText("Remove this line"))
        compose.onNodeWithText("Remove this line").performClick()
        compose.waitUntil(10_000) { model.state.value.draft.get("amount") == "600" }
        assertEquals(listOf(ClassificationPart("material", "COST", 60_000)), LedgerViewModel.expense(model.state.value.draft).classifications)
    }

    @Test fun aSavedSplitStaysWhenAnotherCategoryIsChanged() {
        val saved = ExpenseInput(id = "split", projectId = "s5a", description = "Cement and steel", amountPaise = 3_000_000,
            date = "2026-12-10", lines = listOf(ExpenseLineInput("a", "Cement", 1_000_000), ExpenseLineInput("b", "Steel", 2_000_000)),
            classifications = listOf(ClassificationPart("cement", "COST", 1_000_000), ClassificationPart("steel", "COST", 2_000_000)))
        val model = form(*LedgerViewModel.draftForExpense(saved).fields.toList().toTypedArray())
        fun parts() = LedgerViewModel.expense(model.state.value.draft).classifications.toSet()
        onMain { model.field("WORK", "ground"); model.field("classesChanged", "true") }
        assertEquals(saved.classifications.toSet() + ClassificationPart("ground", "WORK", 3_000_000), parts())
        scrollTo(hasText("Split across 2"))
        // "Not set" picked for the split itself does clear it.
        onMain { model.field("COST", "") }
        assertEquals(setOf(ClassificationPart("ground", "WORK", 3_000_000)), parts())
        // A category given to one line is a change to that dimension too.
        val line = LedgerViewModel.withLineClasses(ExpenseLineInput("c", "Lime", 100), mapOf("PLACE" to "roof"))
        val changes = LedgerViewModel.keepInvoiceLine(EntryDraft.fresh("s5a", "Purchase"), line, null)
        assertEquals("true", changes["changedPLACE"])
        assertNull(changes["changedCOST"])
    }
}
