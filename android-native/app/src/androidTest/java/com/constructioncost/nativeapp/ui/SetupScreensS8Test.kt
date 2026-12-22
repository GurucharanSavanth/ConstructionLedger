package com.constructioncost.nativeapp.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SetupScreensS8Test {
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
    private val project = "default-project"

    private fun model(): LedgerViewModel {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        repository = LedgerRepository.inMemory(context)
        runBlocking { repository.ensureDefaultProject() }
        lateinit var vm: LedgerViewModel
        compose.runOnUiThread {
            vm = LedgerViewModel(context, repository, SavedStateHandle(), preferences.preferences.store)
            models.put("test", vm)
        }
        compose.waitUntil(5_000) { vm.state.value.ready }
        return vm
    }

    private fun await(matcher: SemanticsMatcher) = compose.waitUntil(10_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }

    @Test fun categoryTotalsRollUpOnceAndMergeIsOfferedOnlyForALeaf() {
        val vm = model()
        runBlocking {
            repository.saveClassification(ClassificationInfo("structure", project, "Structure", "COST_HEAD"))
            repository.saveClassification(ClassificationInfo("steel", project, "Steel", "COST_SUBHEAD", "structure"))
            repository.saveExpense(ExpenseInput(id = "rods", projectId = project, description = "Rods", amountPaise = 12_345, date = "2026-10-15",
                classifications = listOf(ClassificationPart("steel", "COST", 12_345))))
            repository.saveExpense(ExpenseInput(id = "survey", projectId = project, description = "Survey", amountPaise = 5_000, date = "2026-10-15",
                classifications = listOf(ClassificationPart("structure", "COST", 5_000))))
        }
        compose.setContent { WebTheme { CategoriesScreen(vm) } }
        await(hasText(Money.format(17_345)))
        compose.onNodeWithText(Money.format(12_345)).assertExists()
        compose.onNode(hasText("Structure") and hasText("2 bills")).assertExists()
        compose.onNode(hasText("Steel") and hasText("1 bill")).assertExists()

        compose.onNodeWithContentDescription("Options for Structure").performClick()
        compose.onNodeWithText("Reassign expenses only").assertExists()
        compose.onNodeWithText("Merge into another cost head").assertDoesNotExist()
        compose.onNodeWithText("Move up or down").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
        compose.onNodeWithText("Edit name").performClick()
        compose.onNodeWithText("Cancel").performClick()

        compose.onNodeWithContentDescription("Options for Steel").performClick()
        compose.onNodeWithText("Moves 1 bill, ${Money.format(12_345)}. You confirm first.").assertExists()
        compose.onNodeWithText("Merge into another cost head").performClick()
        compose.onNode(hasText("Structure") and hasAnyAncestor(isDialog())).performClick()
        compose.onNodeWithText("Merge category?").assertExists()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Merge category?").assertDoesNotExist()
        val totals = runBlocking { repository.insights(project, "structure", "COST").first() }
        assertEquals(12_345L, totals.single { it.id == "steel" && it.kind != "DIRECT_ALLOCATION" }.amountPaise)
    }

    @Test fun projectSheetSaysWhenOverBudgetAndCannotPickAnArchivedProject() {
        val vm = model()
        val projects = runBlocking {
            repository.saveProject(repository.projects.first().single().copy(name = "Riverside house", budgetPaise = 10_000))
            repository.saveProject(ProjectInfo("shop", "Temple road shop"))
            repository.saveProject(ProjectInfo("farm", "Old farmhouse", archived = true))
            repository.saveExpense(ExpenseInput(projectId = project, description = "Cement", amountPaise = 12_345, date = "2026-10-15"))
            repository.projects.first()
        }
        val picked = mutableListOf<String>()
        var managed = 0
        var created = 0
        compose.setContent { WebTheme { ProjectSheet(vm, projects, project, {}, { picked += it }, { managed++ }, { created++ }) } }
        await(hasText("${Money.format(12_345)} billed"))
        compose.onNodeWithText("Over budget by ${Money.format(2_345)}", substring = true).assertExists()
        compose.onNode(hasText("Riverside house") and isSelectable()).assertIsSelected()
        compose.onNodeWithText("No budget set", substring = true).assertExists()
        compose.onNodeWithText("Old farmhouse", substring = true).assertHasNoClickAction()
        compose.onNode(hasText("Temple road shop") and isSelectable()).performClick()
        compose.onNodeWithText("New project").performClick()
        compose.onNodeWithText("Manage projects").performClick()
        compose.runOnIdle {
            assertEquals(listOf("shop"), picked)
            assertEquals(1, managed)
            assertEquals(1, created)
        }
    }

    @Test fun everySettingsRowReachesItsOwnAction() {
        val vm = model()
        val reached = mutableListOf<String>()
        compose.setContent {
            WebTheme {
                SettingsScreen(vm, actions.copy(manageCapturedPhotos = { reached += "photos:$it" }, manageRecoveryCopies = { reached += "originals" }),
                    { reached += "projects" }, { reached += "suppliers" }, { reached += "categories" }) { reached += "backup" }
            }
        }
        await(hasText("Name and budget"))
        compose.onNodeWithText("Name and budget").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
        compose.onNode(hasText("Remind me before a payment is due") and hasText("Off") and isToggleable()).assertExists()
        for (row in listOf("Categories", "Manage projects", "Manage suppliers", "Backup and restore", "Kept camera photos", "Older originals")) {
            compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(row))
            compose.onNodeWithText(row).performClick()
        }
        compose.runOnIdle { assertEquals(listOf("categories", "projects", "suppliers", "backup", "photos:$project", "originals"), reached) }
    }

    @Test fun newProjectOpensTheAddFormAndManageProjectsDoesNot() {
        repository = LedgerRepository.inMemory(InstrumentationRegistry.getInstrumentation().targetContext)
        runBlocking { repository.ensureDefaultProject() }
        compose.setContent { BuildLedgerApp(repository, actions, preferences.preferences.store) }
        await(hasTestTag("today"))
        fun fromSheet(button: String) {
            compose.onNode(hasContentDescription("Select project", substring = true)).performClick()
            await(hasText(button))
            compose.onNodeWithText(button).performClick()
            await(hasText("Add project", substring = true))
        }
        fromSheet("Manage projects")
        compose.onNodeWithText("Project name").assertDoesNotExist()
        // Already on the projects screen: the form still has to open.
        fromSheet("New project")
        compose.onNodeWithText("Project name").assertExists()
    }

    @Test fun categoryAmountMovesUnderTheNameFromTextSizeOnePointThree() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 1.3f)) {
                WebTheme { CategoryLine("Reinforcement", 1, "1 bill", "Amount", false, true, "Reinforcement", {}, {}) }
            }
        }
        val name = compose.onNodeWithText("Reinforcement", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val amount = compose.onNodeWithText("Amount", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue("$amount should be under $name", amount.top >= name.bottom)
    }

    @Test fun restorePasswordIsSubmittedOnlyOnceTyped() {
        val submitted = mutableListOf<String>()
        compose.setContent { WebTheme { RestorePasswordDialog({ submitted += it }, {}) } }
        compose.onNodeWithText("Continue").assertIsNotEnabled()
        compose.onNodeWithText("Backup password").performTextInput("too short")
        compose.onNodeWithText("Continue").assertIsNotEnabled()
        compose.onNodeWithText("Backup password").performTextReplacement("correct horse battery")
        compose.onNodeWithText("Continue").performClick()
        compose.runOnIdle { assertEquals(listOf("correct horse battery"), submitted) }
        compose.onNodeWithText("Continue").assertIsNotEnabled()
    }
}
