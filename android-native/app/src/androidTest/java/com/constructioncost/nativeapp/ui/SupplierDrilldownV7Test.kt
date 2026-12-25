package com.constructioncost.nativeapp.ui

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.constructioncost.nativeapp.domain.ExpenseInput
import com.constructioncost.nativeapp.domain.InstalmentInput
import com.constructioncost.nativeapp.domain.PaymentInput
import com.constructioncost.nativeapp.domain.VendorInfo
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SupplierDrilldownV7Test {
    @get:Rule(order = 0) val preferences = TestPreferencesRule()
    private val repository get() = ledger.repository
    @get:Rule(order = 1) val ledger = LedgerRule(preferences)
    @get:Rule(order = 2) val compose = createComposeRule()

    @Test fun unknownSupplierDrilldownShowsOnlyItsInvoices() {
        runBlocking {
            repository.ensureDefaultProject()
            repository.saveVendor(VendorInfo("supplier", "default-project", "Known supplier"))
            repository.saveExpense(ExpenseInput(id = "unknown-bill", projectId = "default-project",
                description = "No supplier invoice", amountPaise = 10_000, date = "2026-10-22"))
            repository.saveExpense(ExpenseInput(id = "supplier-bill", projectId = "default-project",
                description = "Known supplier invoice", amountPaise = 20_000, date = "2026-10-22", vendorId = "supplier"))
            repository.savePayment(PaymentInput(id = "unrelated-payment", projectId = "default-project",
                amountPaise = 5_000, date = "2026-10-22", reference = "Unrelated transfer"))
            repository.saveInstalment(InstalmentInput(id = "unrelated-plan", projectId = "default-project",
                title = "Unrelated planned payment", amountPaise = 7_000, dueDate = "2026-10-22"))
            assertTrue(repository.projectAudits("default-project").first().isNotEmpty())
        }
        compose.setContent { BuildLedgerApp(repository, noActions, preferences.preferences.store) }
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("today").fetchSemanticsNodes().isNotEmpty() }
        compose.tab("Ledger")
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Group by").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Group by").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Kind of cost").fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasText("Supplier") and isSelectable()).performScrollTo().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Unknown supplier").fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Unknown supplier", substring = false))
        compose.onAllNodesWithText("Unknown supplier", substring = false).onFirst().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("1 bill").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Remove filter: No supplier").assertExists()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("No supplier invoice", substring = false))
        compose.onNodeWithText("No supplier invoice", substring = false).assertExists()
        compose.onNodeWithText("Known supplier invoice", substring = false).assertDoesNotExist()
        compose.onNodeWithText("Unrelated transfer", substring = false).assertDoesNotExist()
        compose.onNodeWithText("Unrelated planned payment", substring = false).assertDoesNotExist()
        compose.onAllNodesWithText("Change log", substring = false).assertCountEquals(0)
    }
}
