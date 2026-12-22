package com.constructioncost.nativeapp.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.constructioncost.nativeapp.data.repository.LedgerRepository
import com.constructioncost.nativeapp.domain.*
import com.constructioncost.nativeapp.platform.UiActions
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith

/** The bill, payment and contract screens: what each shows and its one main action. */
@RunWith(AndroidJUnit4::class)
class RecordDetailUiTest {
    @get:Rule(order = 0) val preferences = TestPreferencesRule()
    private lateinit var repository: LedgerRepository
    private val models = ViewModelStore()
    @get:Rule(order = 1) val cleanup = object : ExternalResource() {
        override fun after() { models.clear(); if (::repository.isInitialized) repository.close() }
    }
    @get:Rule(order = 2) val compose = createComposeRule()
    private val project = "default-project"
    private val actions = UiActions(importDocument = {}, viewDocument = {}, shareDocument = {}, exportDocument = {},
        renameDocument = { _, _ -> }, newRevision = {}, deleteDocument = {}, createBackup = {}, restoreBackup = {},
        importLegacy = {}, exportCsv = {}, exportPdf = {}, notifyMessage = {}, setReminders = {})

    private fun show(type: String, id: String, seed: suspend LedgerRepository.() -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        repository = LedgerRepository.inMemory(context)
        runBlocking { repository.ensureDefaultProject(); repository.seed() }
        lateinit var vm: LedgerViewModel
        compose.runOnUiThread {
            vm = LedgerViewModel(context, repository, SavedStateHandle(), preferences.preferences.store)
            models.put("test", vm)
        }
        compose.waitUntil(5_000) { vm.state.value.ready }
        compose.setContent { MaterialTheme { DetailScreen(vm, id, type, actions, {}, { _, _ -> }, showTitle = false) } }
    }

    private fun await(matcher: SemanticsMatcher) =
        compose.waitUntil(10_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }

    private fun scrollTo(matcher: SemanticsMatcher) = compose.onNode(hasScrollToNodeAction()).performScrollToNode(matcher)

    @Test fun partPaidBillSaysWhatIsSettledAndUnpaidAndPinsThePayment() {
        show("EXPENSE", "bill") {
            saveExpense(ExpenseInput(id = "bill", projectId = project, description = "Cement", amountPaise = 10_000,
                date = "2026-01-01", paidPaise = 4_000, invoiceNumber = "INV-7"))
        }
        await(hasText("Record payment of ${Money.format(6_000)}"))
        compose.onNodeWithText("Edit bill").assertIsDisplayed()
        compose.onNodeWithText("${Money.format(4_000)} settled").assertExists()
        compose.onNodeWithText("${Money.format(6_000)} unpaid").assertExists()
        scrollTo(hasText("INV-7"))
        compose.onNodeWithText("1 January 2026").assertExists()
        // The change log opens in place.
        scrollTo(hasText("Saved bill"))
        compose.onNodeWithText("Saved bill").assert(SemanticsMatcher.expectValue(
            androidx.compose.ui.semantics.SemanticsProperties.StateDescription, "Collapsed")).performClick()
        scrollTo(hasText("Field"))
        scrollTo(hasText("Delete bill"))
    }

    @Test fun paymentShowsWhereTheCashWentAndWhatCanComeBack() {
        show("PAYMENT", "cash") {
            saveExpense(ExpenseInput(id = "bill", projectId = project, description = "Bricks", amountPaise = 10_000, date = "2026-01-01"))
            savePayment(PaymentInput("cash", projectId = project, amountPaise = 5_000, date = "2026-01-01",
                allocations = listOf(PaymentAllocationInput("bill", 4_000))))
        }
        await(hasText("Edit payment"))
        scrollTo(hasText("Where this cash went"))
        scrollTo(hasContentDescription("Move it: ${Money.format(4_000)} on Bricks"))
        scrollTo(hasText("${Money.format(1_000)} not on a bill"))
        scrollTo(hasText("Refund, up to ${Money.format(4_000)}"))
        compose.onNodeWithText("Reverse it all").assertExists()
    }

    @Test fun longBillLineKeepsItsAmountInTheMoneyColumn() {
        val long = "TMT steel bars of grade Fe550 delivered to the north site yard in two lorries"
        show("EXPENSE", "bill") {
            saveExpense(ExpenseInput(id = "bill", projectId = project, description = "Steel", amountPaise = 3_000, date = "2026-01-01",
                lines = listOf(ExpenseLineInput("a", "Binding wire", 1_000), ExpenseLineInput("b", long, 2_000))))
        }
        await(hasText("Edit bill"))
        scrollTo(hasText("Bill total"))
        fun right(paise: Long) = compose.onNodeWithText(Money.format(paise), useUnmergedTree = true).getUnclippedBoundsInRoot().right
        right(2_000).assertIsEqualTo(right(1_000), "right edge of the long line's amount", 1.dp)
    }

    @Test fun contractAddsUpItsSchedulesAndPaysTheEarliestOpenOne() {
        show("COMMITMENT", "contract") {
            saveCommitment(CommitmentInput(id = "contract", projectId = project, title = "Masonry work", amountPaise = 30_000,
                date = "2026-01-01", schedules = listOf(
                    InstalmentInput(id = "first", projectId = project, title = "Instalment 1", amountPaise = 15_000, dueDate = "2026-01-11"),
                    InstalmentInput(id = "second", projectId = project, title = "Instalment 2", amountPaise = 15_000, dueDate = "2026-02-11"))))
            savePayment(PaymentInput("cash", projectId = project, amountPaise = 15_000, date = "2026-01-11", instalmentId = "first"))
        }
        await(hasText("Pay instalment 2"))
        compose.onNodeWithText("Agreed amount").assertExists()
        scrollTo(hasText("Scheduled"))
        compose.onNode(hasText("Paid") and hasText(Money.format(15_000)) and !hasClickAction()).assertExists()
        compose.onNode(hasText("Remaining") and hasText(Money.format(15_000))).assertExists()
        scrollTo(hasText("Instalment 2"))
        scrollTo(hasText("Cancel contract"))
        compose.onNodeWithText("Archive").assertExists()
    }
}
