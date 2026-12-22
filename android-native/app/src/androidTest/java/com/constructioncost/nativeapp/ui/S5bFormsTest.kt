package com.constructioncost.nativeapp.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.constructioncost.nativeapp.data.repository.LedgerRepository
import com.constructioncost.nativeapp.domain.*
import com.constructioncost.nativeapp.platform.UiActions
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith

/** The redrawn payment and contract forms: what they link, what they show before saving and the exact paise they post. */
@RunWith(AndroidJUnit4::class)
class S5bFormsTest {
    @get:Rule(order = 0) val preferences = TestPreferencesRule()
    private lateinit var repository: LedgerRepository
    private val models = ViewModelStore()
    @get:Rule(order = 1) val cleanup = object : ExternalResource() {
        override fun after() { models.clear(); if (::repository.isInitialized) repository.close() }
    }
    @get:Rule(order = 2) val compose = createComposeRule()
    private val actions = UiActions(importDocument = {}, viewDocument = {}, shareDocument = {}, exportDocument = {},
        renameDocument = { _, _ -> }, newRevision = {}, deleteDocument = {}, createBackup = {}, restoreBackup = {},
        importLegacy = {}, exportCsv = {}, exportPdf = {}, notifyMessage = {}, setReminders = {})
    private var saved = 0

    private fun open(kind: String): LedgerViewModel {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        repository = LedgerRepository.inMemory(context)
        runBlocking {
            repository.ensureDefaultProject()
            repository.saveExpense(ExpenseInput(id = "bill", projectId = "default-project", description = "Cement, 40 bags",
                amountPaise = 1_680_000, date = "2026-01-05"))
        }
        lateinit var vm: LedgerViewModel
        compose.runOnUiThread {
            vm = LedgerViewModel(context, repository, SavedStateHandle(), preferences.preferences.store)
            models.put("forms", vm)
        }
        compose.waitUntil(10_000) { vm.state.value.ready }
        compose.runOnUiThread { vm.openNewEntry(kind) {} }
        compose.waitUntil(10_000) { vm.state.value.draft.kind == kind }
        compose.setContent { MaterialTheme { EntryScreen(vm, actions, { saved++ }, {}) } }
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("pay-form").fetchSemanticsNodes().isNotEmpty() }
        return vm
    }

    private fun await(matcher: SemanticsMatcher) =
        compose.waitUntil(10_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }

    private fun show(matcher: SemanticsMatcher) = compose.onNodeWithTag("pay-form").performScrollToNode(matcher)

    @Test fun payingPartOfABillShowsWhatRemainsAndPostsExactlyThat() {
        val vm = open("Payment")
        await(hasText("Cement, 40 bags"))
        show(hasText("Cement, 40 bags"))
        compose.onNodeWithText("Cement, 40 bags").performClick()
        compose.waitUntil(10_000) { vm.state.value.draft.get("expense") == "bill" }
        show(hasText("How much did you pay?"))
        compose.onNodeWithText("How much did you pay?").assertTextContains("16800", substring = true)
        compose.onNodeWithText("How much did you pay?").performTextReplacement("6800")
        show(hasText("${Money.format(1_000_000)} unpaid"))
        compose.onNodeWithText("Review").performClick()
        compose.onNodeWithTag("slip").assertExists()
        compose.onNodeWithText("Save entry").performClick()
        compose.waitUntil(10_000) { saved == 1 }
        assertEquals(680_000L, runBlocking { repository.summary("default-project").first().paidPaise })
        assertEquals(1_000_000L, runBlocking { repository.summary("default-project").first().outstandingPaise })
    }

    @Test fun payingInAdvanceDropsTheChosenBill() {
        val vm = open("Payment")
        await(hasText("Cement, 40 bags"))
        show(hasText("Cement, 40 bags"))
        compose.onNodeWithText("Cement, 40 bags").performClick()
        compose.waitUntil(10_000) { vm.state.value.draft.get("expense") == "bill" }
        show(hasText("In advance"))
        compose.onNodeWithText("In advance").performClick()
        compose.waitUntil(10_000) { vm.state.value.draft.get("expense").isBlank() }
        compose.onNodeWithText("Review").performClick()
        compose.onNodeWithText("Save entry").performClick()
        compose.waitUntil(10_000) { saved == 1 }
        val payment = runBlocking { repository.payments("default-project").first().single() }
        assertEquals(1_680_000L, payment.amountPaise)
        assertEquals(0L, payment.allocatedPaise)
    }

    @Test fun aContractShowsItsInstalmentsAndRefusesRowsThatDoNotAddUp() {
        val vm = open("Contract")
        compose.runOnUiThread { vm.field("description", "Electrical work"); vm.field("count", "3") }
        show(hasText("Agreed amount"))
        compose.onNodeWithText("Agreed amount").performTextInput("3000")
        show(hasText("Adds up to the agreed ${Money.format(300_000)}"))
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
}
