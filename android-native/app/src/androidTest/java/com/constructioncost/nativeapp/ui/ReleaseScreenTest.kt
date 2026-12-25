package com.constructioncost.nativeapp.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.constructioncost.nativeapp.data.repository.replaceRecords
import com.constructioncost.nativeapp.domain.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReleaseScreenTest {
    @get:Rule(order = 0) val preferences = TestPreferencesRule()
    private val repository get() = ledger.repository
    @get:Rule(order = 1) val ledger = LedgerRule(preferences)
    @get:Rule(order = 2) val compose = createComposeRule()

    private fun model(): LedgerViewModel {
        runBlocking { repository.ensureDefaultProject() }
        return ledger.model()
    }

    /** The name and budget form opens from its row in Settings. */
    private fun openNameAndBudget() {
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Name and budget").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Name and budget").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Project name").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun reminderToggleWaitsForPlatformPermissionResult() {
        val vm = model()
        val requests = mutableListOf<Boolean>()
        compose.setContent { MaterialTheme { SettingsScreen(vm, noActions.copy(setReminders = { requests += it })) } }
        compose.waitUntil(5_000) { compose.onAllNodes(hasScrollToNodeAction()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Remind me before a payment is due"))
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Remind me before a payment is due").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Remind me before a payment is due").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(listOf(true), requests)
            assertEquals(false, vm.state.value.reminders)
        }
    }

    @Test fun projectSettingsKeepUnsavedFieldsAfterRestorationAndResetOnProjectSwitch() {
        val vm = model()
        val original = runBlocking { repository.projects.first().single() }
        runBlocking { repository.saveProject(ProjectInfo("other", "Other project", budgetPaise = 25_000)) }
        val restoration = StateRestorationTester(compose)
        restoration.setContent { MaterialTheme { SettingsScreen(vm, noActions) } }
        openNameAndBudget()
        compose.onNodeWithText("Project name").performTextReplacement("Unsaved house name")
        compose.onNodeWithText("Project budget (₹)").performTextReplacement("1234.56")

        restoration.emulateSavedInstanceStateRestore()

        compose.waitUntil(10_000) { compose.onAllNodesWithText("Unsaved house name").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Project name").assertTextContains("Unsaved house name")
        compose.onNodeWithText("Project budget (₹)").assertTextContains("1,234.56")
        assertEquals(original, runBlocking { repository.projects.first().single { it.id == original.id } })
        compose.onNodeWithText("Save project settings").performScrollTo().performClick()
        compose.waitUntil(5_000) {
            runBlocking { repository.projects.first().single { it.id == original.id }.name == "Unsaved house name" }
        }
        assertEquals(123_456L, runBlocking { repository.projects.first().single { it.id == original.id }.budgetPaise })

        compose.onNodeWithText("Project name").performTextReplacement("Discard on project switch")
        compose.runOnUiThread { vm.selectProject("other") }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Other project").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Project name").assertTextContains("Other project")
        compose.onNodeWithText("Project budget (₹)").assertTextContains("250")
        compose.runOnUiThread { vm.selectProject(original.id) }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Unsaved house name").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Project name").assertTextContains("Unsaved house name")
        compose.onNodeWithText("Project budget (₹)").assertTextContains("1234.56")
    }

    @Test fun settingsDraftCannotOverwriteSameProjectRestoredWithNewerRevision() {
        val vm = model()
        val project = runBlocking { repository.projects.first().single() }
        runBlocking {
            repository.saveExpense(ExpenseInput(id = "restored-cost", projectId = project.id,
                description = "Preserved invoice", amountPaise = 125_050, date = "2026-10-26"))
            repository.savePayment(PaymentInput(id = "restored-payment", projectId = project.id,
                amountPaise = 50_025, date = "2026-10-26", allocations = listOf(PaymentAllocationInput("restored-cost", 50_025))))
        }
        val restoration = StateRestorationTester(compose)
        restoration.setContent { MaterialTheme { SettingsScreen(vm, noActions) } }
        openNameAndBudget()
        compose.onNodeWithText("Project name").performTextReplacement("Stale house edit")
        compose.onNodeWithText("Project budget (₹)").performTextReplacement("1234.56")

        runBlocking {
            val restored = repository.exportRecords()
            restored.getJSONArray("projects").getJSONObject(0).put("name", "Restored house")
            restored.put("budgets", JSONArray().put(JSONObject().put("id", project.id)
                .put("projectId", project.id).put("amountPaise", 250_000)))
            repository.replaceRecords(restored)
        }
        val restored = runBlocking { repository.projects.first().single() }
        compose.waitUntil(5_000) { vm.state.value.projects.single().revision == restored.revision }
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Project name").assertTextContains("Stale house edit")
        compose.onNodeWithText("Save project settings").performScrollTo().performClick()
        compose.waitUntil(5_000) { !vm.state.value.saving && vm.state.value.actionError != null }

        assertTrue(vm.state.value.actionError.orEmpty().contains("Revision conflict"))
        assertEquals(restored, runBlocking { repository.projects.first().single() })
        assertEquals("Restored house", restored.name)
        assertEquals(250_000L, restored.budgetPaise)
        val summary = runBlocking { repository.summary(project.id).first() }
        assertEquals(125_050L, summary.recordedPaise)
        assertEquals(50_025L, summary.paidPaise)
        assertEquals(75_025L, summary.outstandingPaise)
    }

    @Test fun projectManagerDraftKeepsExpectedRevisionAcrossExternalBudgetChangeAndRecreation() {
        val vm = model()
        val project = runBlocking { repository.projects.first().single() }
        val restoration = StateRestorationTester(compose)
        restoration.setContent { MaterialTheme { ProjectsScreen(vm, noActions) } }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Edit", substring = false).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Edit", substring = false).performScrollTo().performClick()
        // Edit itself opens the form and brings it into view.
        compose.onNodeWithText("Edit project", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Project name", substring = false).performTextReplacement("Stale manager edit")
        compose.onNodeWithText("Budget (₹, optional)").performTextReplacement("1234.56")
        runBlocking { repository.saveProject(project.copy(name = "Current house", budgetPaise = 275_000)) }
        val updated = runBlocking { repository.projects.first().single() }
        compose.waitUntil(5_000) { vm.state.value.projects.single().revision == updated.revision }
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Save project", substring = false).performScrollTo().performClick()
        compose.waitUntil(5_000) { !vm.state.value.saving && vm.state.value.actionError != null }

        assertTrue(vm.state.value.actionError.orEmpty().contains("Revision conflict"))
        assertEquals(updated, runBlocking { repository.projects.first().single() })
        assertEquals("Current house", updated.name)
        assertEquals(275_000L, updated.budgetPaise)
        assertEquals(0L, runBlocking { repository.summary(project.id).first().recordedPaise })
        assertEquals(0L, runBlocking { repository.summary(project.id).first().paidPaise })
    }

    @Test fun zeroBudgetShowsUnsetStateWithoutNullPercentage() {
        model()
        runBlocking { repository.saveProject(repository.projects.first().single().copy(budgetPaise = 0)) }
        compose.setContent { BuildLedgerApp(repository, noActions, preferences.preferences.store) }
        compose.waitUntil(5_000) { compose.onAllNodes(hasScrollToNodeAction()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Set a budget"))
        compose.onNodeWithText("Set a budget").assertExists()
        compose.onNodeWithText("null%", substring = true).assertDoesNotExist()
    }

    @Test fun paymentEditCancellationAndConfirmedCorrectionPreserveHistory() {
        val vm = model()
        runBlocking {
            repository.saveExpense(ExpenseInput("bill", projectId = "default-project", description = "Cement", amountPaise = 10_000, date = "2026-01-01"))
            repository.savePayment(PaymentInput("cash", projectId = "default-project", amountPaise = 4_000, date = "2026-01-01",
                allocations = listOf(PaymentAllocationInput("bill", 4_000))))
        }
        var replacement = ""
        compose.setContent { MaterialTheme { DetailScreen(vm, "cash", "PAYMENT", noActions, {}, { id, _ -> replacement = id }) } }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Edit payment").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Edit payment").performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(hasText("What it should be") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("What it should be").performTextReplacement("60")
        compose.onNodeWithText("Cancel").performScrollTo().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("What it should be").fetchSemanticsNodes().isEmpty() }
        compose.runOnIdle { assertEquals(1, runBlocking { repository.payments("default-project").first().size }) }
        compose.onNodeWithText("Edit payment").performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(hasText("What it should be") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("What it should be").performTextReplacement("60")
        compose.onNodeWithText("Why are you correcting it?").performScrollTo().performTextReplacement("Corrected receipt")
        compose.waitUntil(10_000) { compose.onAllNodes(hasText("Review correction") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Review correction").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Save correction").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Save correction").performClick()
        compose.waitUntil(5_000) { replacement.isNotBlank() }
        assertEquals(6_000L, runBlocking { repository.summary("default-project").first().paidPaise })
        assertEquals(4_000L, runBlocking { repository.summary("default-project").first().outstandingPaise })
        assertEquals(3, runBlocking { repository.payments("default-project").first().size })
    }

    @Test fun paymentCorrectionRestoresFieldsOnlyForItsOriginalFingerprint() {
        val vm = model()
        runBlocking { repository.savePayment(PaymentInput("correction", projectId = "default-project",
            amountPaise = 10_000, date = "2026-01-01")) }
        val restoration = StateRestorationTester(compose)
        restoration.setContent { MaterialTheme { DetailScreen(vm, "correction", "PAYMENT", noActions, {}, { _, _ -> }) } }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Edit payment").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Edit payment").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("What it should be").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("What it should be").performTextReplacement("120")
        compose.onNodeWithText("Why are you correcting it?").performScrollTo().performTextReplacement("Corrected invoice reference")
        restoration.emulateSavedInstanceStateRestore()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("What it should be").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("What it should be").assertTextContains("120")
        compose.onNodeWithText("Why are you correcting it?").performScrollTo().assertTextContains("Corrected invoice reference")
        compose.onNodeWithText("Cancel").performScrollTo().performClick()

        compose.onNodeWithText("Edit payment").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("What it should be").fetchSemanticsNodes().isNotEmpty() }
        runBlocking { repository.saveProject(repository.projects.first().single().copy(name = "Updated while editing")) }
        restoration.emulateSavedInstanceStateRestore()
        compose.waitUntil(10_000) { vm.state.value.actionError.orEmpty().contains("Payment changed") }
        compose.onNodeWithText("What it should be").assertDoesNotExist()
        assertEquals(10_000L, runBlocking { repository.payments("default-project").first().single().amountPaise })
    }

    @Test fun reservedPaymentIdOpensDetailAndRejectedActionIsVisibleOverIt() {
        model()
        runBlocking { repository.savePayment(PaymentInput("payment/%?#", projectId = "default-project",
            amountPaise = 10_000, date = "2026-01-01", reference = "Reserved payment route")) }
        compose.setContent { BuildLedgerApp(repository, noActions, preferences.preferences.store) }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Ledger").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Ledger").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Group by").fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasText("Cash") and hasAnyAncestor(hasTestTag("books"))).performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Reserved payment route", substring = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Reserved payment route", substring = true).performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Payment details").fetchSemanticsNodes().isNotEmpty() }
        val modalList = hasScrollToNodeAction() and hasAnyAncestor(isDialog())
        compose.waitUntil(10_000) { compose.onAllNodes(modalList).fetchSemanticsNodes().size == 1 }
        compose.onNode(modalList).performScrollToNode(hasText("Reverse it all"))
        compose.onNode(hasText("Reverse it all") and hasAnyAncestor(isDialog())).performClick()
        compose.onAllNodesWithText("Reverse payment").onLast().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Action failed").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Action failed").assertIsDisplayed()
        compose.onAllNodesWithText("Enter a reason for the reversal.").onLast().assertIsDisplayed()
        assertEquals(10_000L, runBlocking { repository.payments("default-project").first().single().amountPaise })
    }

    @Test fun categorySourceClearsWhenProjectChanges() {
        val vm = model()
        runBlocking {
            repository.saveProject(ProjectInfo("other", "Other project"))
            repository.saveClassification(ClassificationInfo("original", "default-project", "Original category", "STAGE"))
            repository.saveClassification(ClassificationInfo("replacement", "other", "Other category", "STAGE"))
        }
        compose.setContent { MaterialTheme { CategoriesScreen(vm) } }
        fun openStages(category: String) {
            compose.waitUntil(10_000) { compose.onAllNodesWithText("Stages").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Stages").performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("Options for $category").fetchSemanticsNodes().isNotEmpty() }
        }
        openStages("Original category")
        compose.onNodeWithContentDescription("Options for Original category").performClick()
        compose.onNodeWithText("Reassign expenses only").performClick()
        compose.onNodeWithText("Move the bills of Original category to").assertExists()
        compose.runOnUiThread { vm.selectProject("other") }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("Move the bills of Original category to").fetchSemanticsNodes().isEmpty() &&
                compose.onAllNodesWithContentDescription("Options for Original category").fetchSemanticsNodes().isEmpty()
        }
        openStages("Other category")
        compose.onNodeWithText("Reassign expenses only").assertDoesNotExist()
        compose.onNodeWithText("Move the bills of", substring = true).assertDoesNotExist()
    }

    @Test fun advanceCanSettleOldUnpaidCostBeyondLatest500Expenses() {
        val vm = model()
        runBlocking {
            repository.saveExpense(ExpenseInput(id = "old", projectId = "default-project", description = "Old unpaid bill", amountPaise = 10_000, date = "2020-01-01"))
            repeat(501) { index ->
                repository.saveExpense(ExpenseInput(id = "recent-$index", projectId = "default-project", description = "Paid bill $index", amountPaise = 100, paidPaise = 100, date = "2026-01-01"))
            }
            repository.savePayment(PaymentInput(id = "advance", projectId = "default-project", amountPaise = 10_000, date = "2026-01-02"))
        }
        compose.setContent { MaterialTheme { ApplyAdvance(vm) } }
        compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("advance-source") and hasText("available")).fetchSemanticsNodes().isNotEmpty() }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Old unpaid bill").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Old unpaid bill").performClick()
        compose.onNodeWithTag("apply-advance").performScrollToNode(hasText("Amount to apply"))
        compose.onNodeWithText("Amount to apply").performTextReplacement("100")
        compose.onNodeWithTag("apply").performClick()
        compose.waitUntil(5_000) {
            runBlocking { repository.expenses("default-project", ExpenseFilter(query = "Old unpaid bill")).first().single().outstandingPaise == 0L }
        }
        assertEquals(60_100L, runBlocking { repository.summary("default-project").first().paidPaise })
    }

    @Test fun anAdvanceOnABillWithAPlanSaysThePlanStaysDue() {
        val vm = model()
        runBlocking {
            repository.saveInstalment(InstalmentInput(id = "plan", projectId = "default-project", title = "Second slab", amountPaise = 10_000, dueDate = "2026-02-01"))
            repository.saveExpense(ExpenseInput(id = "planned", projectId = "default-project", description = "Slab work", amountPaise = 10_000, date = "2026-01-01", instalmentId = "plan"))
            repository.saveExpense(ExpenseInput(id = "plain", projectId = "default-project", description = "Loose sand", amountPaise = 10_000, date = "2026-01-01"))
            repository.savePayment(PaymentInput(id = "advance", projectId = "default-project", amountPaise = 20_000, date = "2026-01-02"))
        }
        compose.setContent { MaterialTheme { ApplyAdvance(vm) } }
        val warning = hasText("\"Second slab\" stays due", substring = true)
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Slab work").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Slab work").performClick()
        compose.waitUntil(10_000) { runCatching { compose.onNodeWithTag("apply-advance").performScrollToNode(warning) }.isSuccess }
        compose.onNodeWithTag("apply").performClick()
        compose.waitUntil(10_000) { runBlocking { repository.summary("default-project").first().outstandingPaise } == 10_000L }
        // The warning is true: the bill is settled and its plan is not.
        assertEquals(10_000L, runBlocking { repository.instalments("default-project").first().single().outstandingPaise })
    }

    @Test fun advanceCostSelectionSurvivesSearchAndPagination() {
        val vm = model()
        runBlocking {
            repeat(76) { index ->
                repository.saveExpense(ExpenseInput(id = "bill-%03d".format(index), projectId = "default-project",
                    description = "Unpaid bill %03d".format(index), amountPaise = 100, date = "2026-01-01"))
            }
        }
        compose.setContent { MaterialTheme { ApplyAdvance(vm) } }
        // A row, never the search field that holds the same words.
        fun row(name: String) = hasText(name) and !hasSetTextAction() and hasAnyAncestor(isDialog())
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Find an unpaid bill").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("apply-advance").performScrollToNode(hasText("Find an unpaid bill"))
        compose.onNodeWithText("Find an unpaid bill").performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(hasText("Next bills") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Next bills").performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(row("Unpaid bill 075")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(row("Unpaid bill 075")).performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Find another unpaid bill").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Find another unpaid bill").performClick()
        compose.onNodeWithText("Search unpaid bills").performTextInput("Unpaid bill 000")
        compose.waitUntil(10_000) { compose.onAllNodes(row("Unpaid bill 000")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(row("Unpaid bill 075")).assertExists()
        compose.onNode(row("Unpaid bill 000")).assertExists()
    }

    @Test fun aSuppliersBillIsOfferedHoweverManyNewerOnesOthersHave() {
        val vm = model()
        runBlocking {
            listOf("ravi", "other").forEach { repository.saveVendor(VendorInfo(it, "default-project", it)) }
            repository.saveExpense(ExpenseInput(id = "old", projectId = "default-project", description = "Plaster work", amountPaise = 100,
                date = "2020-01-01", vendorId = "ravi"))
            repeat(76) { index ->
                repository.saveExpense(ExpenseInput(id = "other-$index", projectId = "default-project", description = "Other bill $index",
                    amountPaise = 100, date = "2026-01-01", vendorId = "other"))
            }
            repository.savePayment(PaymentInput(id = "advance", projectId = "default-project", amountPaise = 100, date = "2026-01-02", vendorId = "ravi"))
        }
        compose.setContent { MaterialTheme { ApplyAdvance(vm) } }
        // The only advance is already chosen, so its supplier's bill is suggested, and is on the picker's first page.
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Plaster work").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("apply-advance").performScrollToNode(hasText("Find an unpaid bill"))
        compose.onNodeWithText("Find an unpaid bill").performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(hasText("Plaster work") and hasAnyAncestor(isDialog())).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("No unpaid bills match here.").assertDoesNotExist()
        compose.onNodeWithText("Next bills").assertDoesNotExist()
    }

    @Test fun archivedCommitmentDetailKeepsTitleAndSchedules() {
        val vm = model()
        runBlocking {
            repository.saveCommitment(CommitmentInput(id = "contract", projectId = "default-project", title = "Foundation contract",
                amountPaise = 10_000, date = "2026-01-01", schedules = listOf(InstalmentInput(id = "schedule",
                    projectId = "default-project", title = "Foundation instalment", amountPaise = 10_000, dueDate = "2026-02-01"))))
            repository.archiveCommitment("contract", 0)
        }
        compose.setContent { MaterialTheme { DetailScreen(vm, "contract", "COMMITMENT", noActions, {}, { _, _ -> }) } }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Foundation contract").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Foundation contract").assertExists()
        compose.onNodeWithText("1 January 2026 · Archived").assertExists()
        compose.onNodeWithText("Edit contract").assertDoesNotExist()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Foundation instalment"))
        compose.onNodeWithText("Foundation instalment").assertExists()
        compose.onNodeWithText("Archive").assertDoesNotExist()
        compose.onNodeWithText("Cancel contract").assertDoesNotExist()
    }

    @Test fun deleteBillRefreshesVisibleStatusAndActions() {
        val vm = model()
        runBlocking { repository.saveExpense(ExpenseInput(id = "cost", projectId = "default-project", description = "Cost to void",
            amountPaise = 10_000, date = "2026-01-01")) }
        compose.setContent { MaterialTheme { DetailScreen(vm, "cost", "EXPENSE", noActions, {}, { _, _ -> }) } }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Cost to void").fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Delete bill"))
        compose.onNodeWithText("Delete bill").performClick()
        compose.onNode(hasText("Delete bill") and hasAnyAncestor(isDialog())).performClick()
        compose.waitUntil(5_000) { runBlocking { repository.expenseRow("cost")?.voided == true } }
        // The page was scrolled to the delete button; the status is back at the top.
        compose.waitUntil(5_000) { runCatching { compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Voided", substring = true)) }.isSuccess }
        compose.onNodeWithText("Edit bill").assertDoesNotExist()
        compose.onNodeWithText("Cost to void").assertExists()
        compose.onNodeWithText("Record payment of", substring = true).assertDoesNotExist()
        // The delete button sits after the history, so look at the end of the page.
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Saved bill"))
        compose.onNodeWithText("Delete bill").assertDoesNotExist()
    }
}
