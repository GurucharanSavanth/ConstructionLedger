package com.constructioncost.nativeapp.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.constructioncost.nativeapp.data.local.LedgerRecoveryStateStore
import com.constructioncost.nativeapp.data.repository.LedgerRepository
import com.constructioncost.nativeapp.domain.ProjectInfo
import com.constructioncost.nativeapp.domain.VendorInfo
import com.constructioncost.nativeapp.domain.ExpenseInput
import com.constructioncost.nativeapp.domain.CommitmentInput
import com.constructioncost.nativeapp.domain.InstalmentInput
import com.constructioncost.nativeapp.domain.Money
import com.constructioncost.nativeapp.domain.PaymentInput
import com.constructioncost.nativeapp.platform.UiActions
import com.constructioncost.nativeapp.platform.files.AttachmentStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import java.time.LocalDate

class VendorNavigationTest {
    @get:Rule(order = 0) val preferences = TestPreferencesRule()
    private lateinit var repository: LedgerRepository
    @get:Rule(order = 1) val cleanup = object : ExternalResource() {
        override fun after() { if (::repository.isInitialized) repository.close() }
    }
    @get:Rule(order = 2) val compose = createAndroidComposeRule<ComponentActivity>()
    private val actions = UiActions(importDocument = {}, viewDocument = {}, shareDocument = {}, exportDocument = {},
        renameDocument = { _, _ -> }, newRevision = {}, deleteDocument = {}, createBackup = {}, restoreBackup = {},
        importLegacy = {}, exportCsv = {}, exportPdf = {}, notifyMessage = {}, setReminders = {})

    private fun openSettings() {
        compose.onNodeWithContentDescription("Project settings").performClick()
        // On a slow emulator the panel is not in the tree yet when the click returns.
        compose.waitUntil(5_000) { compose.onAllNodes(hasScrollToNodeAction() and hasAnyAncestor(isDialog())).fetchSemanticsNodes().isNotEmpty() }
    }
    private fun tab(name: String) = compose.onNode(hasText(name) and hasAnyAncestor(hasTestTag("nav"))).performClick()
    private fun part(tag: String, name: String) = compose.onNode(hasText(name) and hasAnyAncestor(hasTestTag(tag)))
    private fun openPlans() {
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Open plans"))
        compose.onNodeWithText("Open plans").performScrollTo().performClick()
        // Only the switch is certain to be composed: in a short window at large text it fills the list.
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText("Plans") and hasAnyAncestor(hasTestTag("books"))).fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodes(hasScrollToNodeAction()).fetchSemanticsNodes().size == 1
        }
    }
    private fun openProjects() {
        if(compose.onAllNodesWithText("Settings",substring=false).fetchSemanticsNodes().isEmpty()) openSettings()
        compose.onNode(hasScrollToNodeAction() and hasAnyAncestor(isDialog())).performScrollToNode(hasText("Manage projects"))
        compose.onNodeWithText("Manage projects").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Projects", substring = false).fetchSemanticsNodes().isNotEmpty() }
    }
    private fun openSuppliers() {
        openSettings()
        compose.onNode(hasScrollToNodeAction() and hasAnyAncestor(isDialog())).performScrollToNode(hasText("Manage suppliers"))
        compose.onNodeWithText("Manage suppliers").performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("suppliers").fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodes(hasScrollToNodeAction()).fetchSemanticsNodes().size == 1
        }
    }

    /** The open add form can push every project card out of the lazy list, so it is scrolled to first. */
    private fun askToDeleteFirstProject() {
        // The manager may still be opening: there is no list to scroll until its projects are read.
        compose.waitUntil(30_000) { runCatching { compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Delete")) }.isSuccess }
        compose.onAllNodesWithText("Delete", substring = false).onFirst().performScrollTo().performClick()
    }

    @Test fun projectManagerCreatesSwitchesAndCancelsDeletionInAnEmptyLedger() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        repository = LedgerRepository.inMemory(context)
        LedgerRecoveryStateStore(context).markLedgerValidated()
        val store = AttachmentStore(context, repository)
        val projectActions = actions.copy(deleteProject = { projectId -> runBlocking { store.deleteProject(projectId) } })
        compose.setContent { BuildLedgerApp(repository, projectActions, preferences.preferences.store) }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(CREATE_PROJECT_MESSAGE, substring = false).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(CREATE_PROJECT_MESSAGE, substring = false).assertExists()
        compose.onAllNodes(hasSetTextAction(), useUnmergedTree = true).onFirst().performTextInput("North house")
        compose.onNodeWithText("Create Project", substring = false).performScrollTo().performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithContentDescription("Select project. Current project: North house").fetchSemanticsNodes().isNotEmpty()
        }

        compose.onNodeWithContentDescription("Select project. Current project: North house").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Projects", substring = false).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Manage projects").performClick()
        // The header names the first project before its default categories are written, and the in-memory database reads only after that write.
        compose.waitUntil(30_000) { compose.onAllNodesWithText("Add project", substring = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Add project", substring = true).performClick()
        compose.onAllNodes(hasSetTextAction(), useUnmergedTree = true).onFirst().performTextInput("South house")
        compose.onNodeWithText("Save project", substring = false).performScrollTo().performClick()
        // A second project is selected only once its default categories are written.
        compose.waitUntil(30_000) {
            compose.onAllNodesWithContentDescription("Select project. Current project: South house").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription("Select project. Current project: South house").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Projects", substring = false).fetchSemanticsNodes().isNotEmpty() }
        // The sheet's row is the selectable one; the manager's card behind it is not.
        compose.onNode(hasText("North house") and isSelectable()).performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithContentDescription("Select project. Current project: North house").fetchSemanticsNodes().isNotEmpty()
        }

        compose.onNodeWithContentDescription("Select project. Current project: North house").performClick()
        compose.onNodeWithText("Manage projects").performClick()
        askToDeleteFirstProject()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Delete project permanently?", substring = false).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Export Project as Excel", substring = false).assertExists()
        compose.onNodeWithText("What stays", substring = true).assertExists()
        assertTrue("every new backup" in projectDeletionKeeps("legacy-project"))
        compose.onNodeWithText("Type Yes to confirm deletion", substring = false).assertExists()
        compose.onNodeWithText("Delete Permanently", substring = false).assertIsNotEnabled()
        compose.onAllNodes(hasSetTextAction(), useUnmergedTree = true).onLast().performTextInput("No")
        compose.onNodeWithText("Delete Permanently", substring = false).assertIsNotEnabled()
        compose.onAllNodes(hasSetTextAction(), useUnmergedTree = true).onLast().performTextReplacement("Yes")
        compose.onNodeWithText("Delete Permanently", substring = false).assertIsEnabled()
        compose.onNodeWithText("Cancel", substring = false).performClick()
        compose.onNodeWithText("Delete project permanently?", substring = false).assertDoesNotExist()
        compose.onNodeWithContentDescription("Select project. Current project: North house").assertExists()

        val projects = runBlocking { repository.projects.first() }
        assertEquals(listOf("North house", "South house"), projects.map { it.name })
        val expenses = runBlocking { projects.map { repository.expenses(it.id).first() } }
        assertTrue(expenses.all { it.isEmpty() })

        askToDeleteFirstProject()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Delete project permanently?", substring = false).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodes(hasSetTextAction(), useUnmergedTree = true).onLast().performTextInput("Yes")
        compose.onNodeWithText("Delete Permanently", substring = false).performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithContentDescription("Select project. Current project: South house").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(listOf("South house"), runBlocking { repository.projects.first() }.map { it.name })

        askToDeleteFirstProject()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Delete project permanently?", substring = false).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodes(hasSetTextAction(), useUnmergedTree = true).onLast().performTextInput("Yes")
        compose.onNodeWithText("Delete Permanently", substring = false).performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(CREATE_PROJECT_MESSAGE, substring = false).fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(runBlocking { repository.projects.first() }.isEmpty())
        compose.onNodeWithContentDescription("Select project. Current project: No project selected").assertExists()
    }

    @Test fun vendorFilterDoesNotHideTheNextProjectsExpensesAfterNavigation() {
        repository = LedgerRepository.inMemory(InstrumentationRegistry.getInstrumentation().targetContext)
        runBlocking {
            repository.ensureDefaultProject()
            repository.saveProject(ProjectInfo("other-house", "Other house"))
            repository.saveVendor(VendorInfo("original-vendor", "default-project", "Original supplier", ""))
            repository.saveExpense(ExpenseInput(projectId = "default-project", description = "First house cement",
                amountPaise = 10_000, date = "2026-01-01", vendorId = "original-vendor"))
            repository.saveExpense(ExpenseInput(projectId = "other-house", description = "Other house bricks",
                amountPaise = 20_000, date = "2026-01-02"))
        }
        compose.setContent { BuildLedgerApp(repository, actions, preferences.preferences.store) }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("today").fetchSemanticsNodes().isNotEmpty() }
        openSuppliers()
        compose.onNodeWithText("Original supplier", substring = false).performScrollTo().performClick()
        // The supplier's statement comes first; its Billed edge opens those bills in Ledger.
        val billed = hasText("Billed") and hasClickAction()
        compose.waitUntil(5_000) { compose.onAllNodes(billed).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(billed).performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("1 bill").fetchSemanticsNodes().isNotEmpty() ||
                compose.onAllNodesWithText("No matching bills").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("First house cement"))
        compose.onNodeWithText("First house cement").assertExists()
        openProjects()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Other house", substring = false))
        compose.onNodeWithText("Other house", substring = false).performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Other house").fetchSemanticsNodes().size == 2 }
        compose.onNodeWithContentDescription("Back").performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("1 bill").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Other house bricks"))
        compose.onNodeWithText("Other house bricks").assertExists()
        compose.onNodeWithText("First house cement").assertDoesNotExist()
        compose.onNodeWithText("Clear filters").assertDoesNotExist()
    }

    @Test fun projectSettingsDraftDoesNotOverwriteAnotherProjectAfterNavigation() {
        repository = LedgerRepository.inMemory(InstrumentationRegistry.getInstrumentation().targetContext)
        runBlocking {
            repository.ensureDefaultProject()
            repository.saveProject(ProjectInfo("other-house", "Other house", budgetPaise = 25_000))
        }
        val original = runBlocking { repository.projects.first().single { it.id == "default-project" } }
        compose.setContent { BuildLedgerApp(repository, actions, preferences.preferences.store) }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("today").fetchSemanticsNodes().isNotEmpty() }
        openSettings()
        compose.onNodeWithText("Name and budget").performClick()
        compose.onNodeWithText("Project name", substring = false).performTextReplacement("Unsaved first house")
        compose.onNodeWithText("Project budget (₹)").performTextReplacement("1234.56")
        openProjects()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Other house", substring = false))
        compose.onNodeWithText("Other house", substring = false).performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Other house").fetchSemanticsNodes().size == 2 }
        compose.onNodeWithContentDescription("Back").performClick()
        openSettings()
        compose.onNodeWithText("Name and budget").performClick()
        compose.onNodeWithText("Project name", substring = false).assertTextContains("Other house")
        compose.onNodeWithText("Project budget (₹)").assertTextContains("250")
        compose.onNodeWithText("Save project settings").performScrollTo().performClick()
        compose.waitUntil(5_000) { runBlocking { repository.projects.first().single { it.id == "other-house" }.revision > 0 } }
        val other = runBlocking { repository.projects.first().single { it.id == "other-house" } }
        assertEquals("Other house", other.name)
        assertEquals(25_000L, other.budgetPaise)
        assertEquals(original, runBlocking { repository.projects.first().single { it.id == original.id } })
    }

    @Test fun vendorEditDoesNotFollowNavigationIntoAnotherProject() {
        repository = LedgerRepository.inMemory(InstrumentationRegistry.getInstrumentation().targetContext)
        runBlocking {
            repository.ensureDefaultProject()
            repository.saveProject(ProjectInfo("other-house", "Other house"))
            repository.saveVendor(VendorInfo("original-vendor", "default-project", "Original supplier", "Original note"))
        }
        compose.setContent { BuildLedgerApp(repository, actions, preferences.preferences.store) }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("today").fetchSemanticsNodes().isNotEmpty() }
        openSuppliers()
        fun addSupplier() {
            compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Add a supplier"))
            compose.onNodeWithText("Add a supplier").performClick()
        }
        // The dialog is modal, so what was typed is left behind by cancelling and moving on.
        addSupplier()
        compose.onNodeWithText("Supplier name").performTextInput("Unsaved supplier")
        compose.onNodeWithText("Notes").performTextInput("Unsaved note")
        compose.onNodeWithText("Cancel").performClick()
        openProjects()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Other house", substring = false))
        compose.onNodeWithText("Other house", substring = false).performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Other house").fetchSemanticsNodes().size == 2 }
        compose.onNodeWithContentDescription("Back").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Add a supplier").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Original supplier").assertDoesNotExist()
        addSupplier()
        compose.onNodeWithText("Supplier name").assertTextEquals("Supplier name", "")
        compose.onNodeWithText("Notes").assertTextEquals("Notes", "")
        compose.onNodeWithText("Supplier name").performTextReplacement("Other supplier")
        compose.onNodeWithText("Save supplier").performClick()
        compose.waitUntil(5_000) { runBlocking { repository.vendors("other-house").first().size == 1 } }
        assertEquals("Other supplier", runBlocking { repository.vendors("other-house").first().single().name })
        assertEquals("Original supplier", runBlocking { repository.vendors("default-project").first().single().name })
        assertEquals("Original note", runBlocking { repository.vendors("default-project").first().single().note })
    }

    @Test fun relatedPlansAndCommitmentsOpenTheirDetailsFromPlans() {
        repository = LedgerRepository.inMemory(InstrumentationRegistry.getInstrumentation().targetContext)
        runBlocking {
            repository.ensureDefaultProject()
            repository.saveCommitment(CommitmentInput(id = "agreement", projectId = "default-project", title = "Foundation agreement", amountPaise = 10_000, date = "2026-01-01",
                schedules = listOf(InstalmentInput(id = "schedule", projectId = "default-project", title = "Foundation milestone", amountPaise = 10_000, dueDate = "2026-02-01"))))
        }
        compose.setContent { BuildLedgerApp(repository, actions, preferences.preferences.store) }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("today").fetchSemanticsNodes().isNotEmpty() }
        tab("Ledger")
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Group by").fetchSemanticsNodes().isNotEmpty() }
        part("books", "Plans").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Schedules").fetchSemanticsNodes().isNotEmpty() &&
            compose.onAllNodes(hasScrollToNodeAction()).fetchSemanticsNodes().size == 1 }
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Foundation milestone"))
        compose.onNodeWithText("Foundation milestone").performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithText("Edit schedule").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Edit schedule").assertExists()
        compose.onNodeWithContentDescription("Close").performClick()
        compose.waitUntil(15_000) {
            compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() &&
                compose.onAllNodesWithText("Foundation milestone").fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodes(hasScrollToNodeAction()).fetchSemanticsNodes().size == 1
        }
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Contracts"))
        part("plans", "Contracts").performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithText("Add contract and instalments").fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Foundation agreement"))
        compose.onNodeWithText("Foundation agreement").performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithText("Edit contract").fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasScrollToNodeAction() and hasAnyAncestor(isDialog())).performScrollToNode(hasText("Archive"))
        compose.onNodeWithText("Archive").assertExists()
    }

    @Test fun calendarMarksEventDaysAndLabelsFullyPaidInstalments() {
        repository = LedgerRepository.inMemory(InstrumentationRegistry.getInstrumentation().targetContext)
        val now = LocalDate.now()
        val today = now.toString()
        // Another day of this month with money still to pay: yesterday, or tomorrow on the first.
        val other = if (now.dayOfMonth > 1) now.minusDays(1) else now.plusDays(1)
        runBlocking {
            repository.ensureDefaultProject()
            repository.saveExpense(ExpenseInput(id = "today-cost", projectId = "default-project", description = "Today cost", amountPaise = 100, date = today))
            repository.saveInstalment(InstalmentInput(id = "today-plan", projectId = "default-project", title = "Today schedule", amountPaise = 1_000, dueDate = today))
            repository.savePayment(PaymentInput(id = "today-payment", projectId = "default-project", amountPaise = 1_000, date = today, instalmentId = "today-plan"))
            repository.saveInstalment(InstalmentInput(id = "open-plan", projectId = "default-project", title = "Open schedule", amountPaise = 7_500_000, dueDate = other.toString()))
        }
        compose.setContent { BuildLedgerApp(repository, actions, preferences.preferences.store) }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("today").fetchSemanticsNodes().isNotEmpty() }
        openPlans()
        // The Plans switch arrives with the plans themselves.
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("Month") and hasAnyAncestor(hasTestTag("plans"))).fetchSemanticsNodes().isNotEmpty() }
        part("plans", "Month").performClick()
        val dayDescription = "$today, 3 events, selected"
        compose.waitUntil(5_000) { compose.onAllNodes(hasContentDescription(dayDescription)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasContentDescription(dayDescription)).assertExists()
        compose.onNodeWithContentDescription("$other, 1 event, ${Money.format(7_500_000)} ${if (other < now) "overdue" else "planned"}").assertExists()
        compose.onNodeWithText("Plan on this day").assertExists()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Today schedule"))
        compose.onNodeWithText("Completed instalment").assertExists()
        compose.onNodeWithText("Today schedule").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Edit schedule").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Edit schedule").assertExists()
    }

    @Test fun leavingForATabClearsEverySearchAndProjectsScreenLeftBehindOnIt() {
        repository = LedgerRepository.inMemory(InstrumentationRegistry.getInstrumentation().targetContext)
        runBlocking { repository.ensureDefaultProject() }
        compose.setContent { BuildLedgerApp(repository, actions, preferences.preferences.store) }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("today").fetchSemanticsNodes().isNotEmpty() }
        fun await(matcher: SemanticsMatcher) = compose.waitUntil(15_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        val search = hasContentDescription("Search this project")
        val projects = hasText("Projects")
        fun openSearch() { compose.onNodeWithContentDescription("Search everything").performClick(); await(search) }

        // Files, Search, Projects, Search, Ledger, Files: one pop removes only the nearest Search.
        tab("Files")
        await(hasTestTag("files"))
        openSearch()
        compose.onNode(hasContentDescription("Select project", substring = true)).performClick()
        await(hasText("Manage projects"))
        compose.onNodeWithText("Manage projects").performClick()
        await(projects)
        openSearch()
        tab("Ledger")
        await(hasText("Group by"))
        tab("Files")
        // The earlier Search and Projects were saved with Files, so restoring it would have shown Projects instead.
        await(hasTestTag("files"))
        compose.onAllNodes(search).assertCountEquals(0)
        compose.onAllNodes(projects).assertCountEquals(0)
    }

    @Test fun aTabsButtonClosesManageProjectsAndNoTabComesBackToIt() {
        repository = LedgerRepository.inMemory(InstrumentationRegistry.getInstrumentation().targetContext)
        runBlocking { repository.ensureDefaultProject() }
        compose.setContent { BuildLedgerApp(repository, actions, preferences.preferences.store) }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("today").fetchSemanticsNodes().isNotEmpty() }
        fun await(matcher: SemanticsMatcher) = compose.waitUntil(15_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        val manager = hasText("Search projects")
        fun manageProjects() {
            compose.onNode(hasContentDescription("Select project", substring = true)).performClick()
            await(hasText("Manage projects"))
            compose.onNodeWithText("Manage projects").performClick()
            await(manager)
        }
        tab("Ledger")
        await(hasText("Group by"))
        manageProjects()
        tab("Ledger")
        await(hasText("Group by"))
        compose.onAllNodes(manager).assertCountEquals(0)

        manageProjects()
        tab("Files")
        await(hasTestTag("files"))
        tab("Ledger")
        await(hasText("Group by"))
        compose.onAllNodes(manager).assertCountEquals(0)
    }

    @Test fun planHeaderScrollsAndRemindersRemainReachableAtLargeFontInShortWindow() {
        repository = LedgerRepository.inMemory(InstrumentationRegistry.getInstrumentation().targetContext)
        runBlocking {
            repository.ensureDefaultProject()
            repository.saveInstalment(InstalmentInput(projectId = "default-project", title = "Roof milestone", amountPaise = 1_000, dueDate = LocalDate.now().plusDays(3).toString()))
        }
        var reminderRequests = 0
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                Box(Modifier.height(480.dp)) {
                    BuildLedgerApp(repository, actions.copy(setReminders = { if (it) reminderRequests++ }), preferences.preferences.store)
                }
            }
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("today").fetchSemanticsNodes().isNotEmpty() }
        openPlans()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Enable reminders"))
        compose.onNode(hasText("Bills") and hasAnyAncestor(hasTestTag("books"))).assertIsNotDisplayed()
        compose.onNodeWithText("Enable reminders").performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, reminderRequests) }
    }
}
