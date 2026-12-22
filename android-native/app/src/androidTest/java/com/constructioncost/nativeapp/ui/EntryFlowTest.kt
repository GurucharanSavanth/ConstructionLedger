package com.constructioncost.nativeapp.ui

import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.constructioncost.nativeapp.data.repository.LedgerRepository
import com.constructioncost.nativeapp.domain.ExpenseFilter
import com.constructioncost.nativeapp.platform.UiActions
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EntryFlowTest {
    @get:Rule(order = 0) val preferences = TestPreferencesRule()
    private var testRepository: LedgerRepository? = null
    @get:Rule(order = 1) val databaseCleanup = object : ExternalResource() {
        override fun after() { testRepository?.close(); testRepository = null }
    }
    @get:Rule(order = 2) val compose = createComposeRule()

    private fun chooseBoughtMaterials() {
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("What happened?", substring = false).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Bought materials", substring = false))
        compose.onNodeWithText("Bought materials", substring = false).performClick()
    }

    @Test fun directExpensePostsOnceFromThreeFields() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = LedgerRepository.inMemory(context).also { testRepository = it }
        runBlocking { repository.ensureDefaultProject() }
        val actions = UiActions(
            importDocument = {}, viewDocument = {}, shareDocument = {}, exportDocument = {},
            renameDocument = { _, _ -> }, newRevision = {}, deleteDocument = {}, createBackup = {}, restoreBackup = {},
            importLegacy = {}, exportCsv = {}, exportPdf = {}, notifyMessage = {}, setReminders = {}
        )
        compose.setContent { BuildLedgerApp(repository, actions, preferences.preferences.store) }
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("today").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Add Entry").performClick()
        chooseBoughtMaterials()
        compose.waitUntil(30_000) {
            compose.onAllNodes(hasText("How much was it?") and hasSetTextAction()).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("How much was it?").performTextInput("18500")
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("What did you buy?"))
        compose.onNodeWithText("What did you buy?").performTextInput("Cement bags")
        compose.onNodeWithText("Review").performClick()
        compose.onNodeWithText("Save entry").performClick()
        compose.waitUntil(30_000) { runBlocking { repository.expenses("default-project", ExpenseFilter()).first().size == 1 } }
        val rows = runBlocking { repository.expenses("default-project").first() }
        assertEquals(1, rows.size)
        assertEquals(1_850_000L, rows.single().amountPaise)
    }

    @Test fun categoryCanBeCreatedFromPickerAndFoundBySearch() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = LedgerRepository.inMemory(context).also { testRepository = it }
        runBlocking { repository.ensureDefaultProject() }
        val actions = UiActions(
            importDocument = {}, viewDocument = {}, shareDocument = {}, exportDocument = {},
            renameDocument = { _, _ -> }, newRevision = {}, deleteDocument = {}, createBackup = {}, restoreBackup = {},
            importLegacy = {}, exportCsv = {}, exportPdf = {}, notifyMessage = {}, setReminders = {}
        )
        compose.setContent { BuildLedgerApp(repository, actions, preferences.preferences.store) }
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("today").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Add Entry").performClick()
        chooseBoughtMaterials()
        compose.waitUntil(30_000) {
            compose.onAllNodes(hasText("How much was it?") and hasSetTextAction()).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Cost head"))
        compose.onNodeWithText("Cost head").performClick()
        compose.onNodeWithText("Create category…").performClick()
        compose.onNodeWithText("Category name").performTextInput("Pool equipment")
        compose.onNodeWithText("Create and select").performClick()
        compose.waitUntil(30_000) {
            runBlocking { repository.classifications("default-project").first().any { it.name == "Pool equipment" } }
        }
        val filled = hasText("Cost head") and hasText("Pool equipment")
        compose.waitUntil(30_000) { compose.onAllNodes(filled).fetchSemanticsNodes().isNotEmpty() }
        val category = runBlocking { repository.classifications("default-project").first().single { it.name == "Pool equipment" } }
        val storedDraft = runBlocking { withTimeout(10_000) {
            preferences.preferences.store.data.first { values -> values.asMap().values.any { value ->
                value is String && value.contains(category.id) && value.contains("COST")
            } }.asMap().values.filterIsInstance<String>().first { it.contains(category.id) && it.contains("COST") }
        } }
        assertEquals(category.id, EntryDraft.read(storedDraft).get("COST"))
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(filled)
        compose.onNode(filled).performClick()
        compose.onNodeWithText("Search cost heads").performTextInput("Pool equip")
        compose.waitUntil(30_000) { compose.onAllNodes(hasText("Pool equipment") and hasClickAction() and !hasText("Cost head") and !hasSetTextAction()).fetchSemanticsNodes().size == 1 }
        compose.onNodeWithContentDescription("Close").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Search cost heads").fetchSemanticsNodes().isEmpty() }
        assertTrue(runBlocking { repository.classifications("default-project").first().any { it.name == "Pool equipment" } })
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("What did you buy?"))
        compose.onNodeWithText("What did you buy?").performTextInput("Pump")
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("How much was it?"))
        compose.onNodeWithText("How much was it?").performTextInput("50")
        compose.onNodeWithText("Review").performClick()
        compose.onNodeWithText("Save entry").performClick()
        compose.waitUntil(30_000) { runBlocking { repository.expenses("default-project").first().size == 1 } }
        val saved = runBlocking { repository.expense(repository.expenses("default-project").first().single().id)!! }
        assertEquals(5_000L, saved.amountPaise)
        assertEquals(category.id, saved.classifications.single { it.dimension == "COST" }.classificationId)
    }
}
