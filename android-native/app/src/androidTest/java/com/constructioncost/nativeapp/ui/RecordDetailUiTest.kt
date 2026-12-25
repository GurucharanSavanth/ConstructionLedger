package com.constructioncost.nativeapp.ui

import android.content.Context
import java.time.LocalDate
import java.util.concurrent.Executor
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.constructioncost.nativeapp.data.local.LedgerDatabase
import com.constructioncost.nativeapp.data.repository.LedgerRepository
import com.constructioncost.nativeapp.domain.*
import com.constructioncost.nativeapp.platform.UiActions
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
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

    private fun show(type: String, id: String, open: (Context) -> LedgerRepository = { LedgerRepository.inMemory(it) }, seed: suspend LedgerRepository.() -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        repository = open(context)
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

    @Test fun aBillOpensWithoutReadingTheProjectsPaymentsAndStillSeesItsOwn() {
        val statements = java.util.concurrent.CopyOnWriteArrayList<String>()
        show("EXPENSE", "bill", { context ->
            LedgerRepository(Room.inMemoryDatabaseBuilder(context, LedgerDatabase::class.java)
                .setQueryCallback(RoomDatabase.QueryCallback { sql, _ -> statements += sql }, Executor { it.run() }).build(), context)
        }) { saveExpense(ExpenseInput(id = "bill", projectId = project, description = "Cement", amountPaise = 10_000, date = "2026-01-01")) }
        await(hasText("Record payment of ${Money.format(10_000)}"))
        assertTrue(statements.isNotEmpty())
        assertTrue("Every payment was read", statements.none { "FROM payments p LEFT JOIN vendors v ON v.id=p.vendorId WHERE p.projectId=?" in it })
        runBlocking { repository.savePayment(PaymentInput("cash", projectId = project, amountPaise = 4_000, date = "2026-01-02",
            allocations = listOf(PaymentAllocationInput("bill", 4_000)))) }
        await(hasText("Record payment of ${Money.format(6_000)}"))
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
        scrollTo(hasContentDescription("Refund or reversal date: ${longDateWords(LocalDate.now().toString())}"))
        scrollTo(hasText("Refund, up to ${Money.format(4_000)}"))
        compose.onNodeWithText("Reverse it all").assertExists()
    }

    @Test fun correctingAPaymentKeepsTheStatusIconsDarkOnItsPalePage() {
        show("PAYMENT", "cash") { savePayment(PaymentInput("cash", projectId = project, amountPaise = 5_000, date = "2026-01-01")) }
        await(hasText("Edit payment"))
        scrollTo(hasText("Edit payment"))
        compose.onNodeWithText("Edit payment").performClick()
        await(isDialog())
        val view = (compose.onNode(isDialog()).fetchSemanticsNode().root as androidx.compose.ui.platform.ViewRootForTest).view
        val window = (view.parent as androidx.compose.ui.window.DialogWindowProvider).window
        compose.runOnIdle {
            assertTrue("White status icons on a pale page",
                androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars)
        }
    }

    @Test fun theMoveFieldIsFilledAsMoneyReads() {
        show("PAYMENT", "cash") {
            saveExpense(ExpenseInput(id = "bill", projectId = project, description = "Bricks", amountPaise = 8_250_000, date = "2026-01-01"))
            savePayment(PaymentInput("cash", projectId = project, amountPaise = 8_250_000, date = "2026-01-01",
                allocations = listOf(PaymentAllocationInput("bill", 8_250_000))))
        }
        await(hasText("Edit payment"))
        scrollTo(hasText("Where this cash went"))
        compose.onAllNodesWithText("Move it").onFirst().performClick()
        await(hasText("Move this cash"))
        scrollTo(hasText("Amount to move (₹)"))
        compose.onNodeWithText("Amount to move (₹)").assertTextContains("82,500")
    }

    @Test fun movingCashFromAnUpperBillBringsTheFormIntoView() {
        show("PAYMENT", "cash") {
            (1..12).forEach { saveExpense(ExpenseInput(id = "bill$it", projectId = project, description = "Bill $it",
                amountPaise = 500, date = "2026-01-01")) }
            savePayment(PaymentInput("cash", projectId = project, amountPaise = 6_000, date = "2026-01-01",
                allocations = (1..12).map { PaymentAllocationInput("bill$it", 500) }))
        }
        await(hasText("Edit payment"))
        scrollTo(hasText("Where this cash went"))
        compose.onAllNodesWithText("Move it").onFirst().performClick()
        await(hasText("Move this cash"))
        compose.onNodeWithText("Move this cash").assertIsDisplayed()
        compose.onNodeWithText("Keep it as an advance").assertExists()
    }

    @Test fun longContractKeepsItsColumnsAndNamesTheInstalmentItPays() {
        show("COMMITMENT", "contract") {
            saveCommitment(CommitmentInput(id = "contract", projectId = project, title = "Masonry", amountPaise = 12_000,
                date = "2026-01-01", calculation = DetailedAmount("1", "120", quantityUnit = "tonne", rateUnit = "tonne"),
                // Entered out of date order: "Masonry 1" is due last.
                schedules = (1..12).map { InstalmentInput(id = "s$it", projectId = project, title = "Masonry $it", amountPaise = 1_000,
                    dueDate = "2099-${(if (it == 1) 12 else it - 1).toString().padStart(2, '0')}-28") }))
        }
        await(hasText("Pay Masonry 2"))
        compose.onNodeWithText("Agreed calculation: 1 tonne at ${Money.format(12_000)}").assertExists()
        scrollTo(hasText("Scheduled"))
        compose.onNodeWithText("28 Jan\n2099", useUnmergedTree = true).assertExists()
        val circles = (1..12).map { compose.onNodeWithText("$it", useUnmergedTree = true).getUnclippedBoundsInRoot() }
        val across = circles.count { it.top == circles[0].top }
        assertTrue("one row only", across < 12)
        circles.drop(across).forEachIndexed { index, below ->
            (below.left + below.right).assertIsEqualTo(circles[index].left + circles[index].right, "column of ${index + across + 1}", 2.dp)
        }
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
        await(hasText("Pay Instalment 2"))
        compose.onNodeWithText("Agreed amount").assertExists()
        scrollTo(hasText("Scheduled"))
        compose.onNode(hasText("Paid") and hasText(Money.format(15_000)) and !hasClickAction()).assertExists()
        compose.onNode(hasText("Remaining") and hasText(Money.format(15_000))).assertExists()
        scrollTo(hasText("Instalment 2"))
        compose.onNodeWithText("Paid · due 11 Jan 2026", substring = true).assertExists()
        scrollTo(hasText("Cancel contract"))
        compose.onNodeWithText("Archive").assertExists()
    }
}
