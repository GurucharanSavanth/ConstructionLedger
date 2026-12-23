package com.constructioncost.nativeapp.ui

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.constructioncost.nativeapp.data.repository.LedgerRepository
import com.constructioncost.nativeapp.domain.ExpenseFilter
import com.constructioncost.nativeapp.platform.UiActions
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith

/** Moving between the Add list, the forms, the project switcher and the widget buttons. */
@RunWith(AndroidJUnit4::class)
class FlowFixesTest {
    @get:Rule(order = 0) val preferences = TestPreferencesRule()
    private lateinit var repository: LedgerRepository
    private val models = ViewModelStore()
    @get:Rule(order = 1) val cleanup = object : ExternalResource() {
        override fun after() {
            InstrumentationRegistry.getInstrumentation().runOnMainSync { models.clear() }
            if (::repository.isInitialized) repository.close()
        }
    }
    @get:Rule(order = 2) val compose = createComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val actions = UiActions(importDocument = {}, viewDocument = {}, shareDocument = {}, exportDocument = {},
        renameDocument = { _, _ -> }, newRevision = {}, deleteDocument = {}, createBackup = {}, restoreBackup = {},
        importLegacy = {}, exportCsv = {}, exportPdf = {}, notifyMessage = {}, setReminders = {})

    private fun await(matcher: SemanticsMatcher) =
        compose.waitUntil(15_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
    private fun scrollTo(matcher: SemanticsMatcher) = compose.onNode(hasScrollToNodeAction()).performScrollToNode(matcher)

    private fun app(shortcut: MutableState<String?>? = null) {
        repository = LedgerRepository.inMemory(context)
        runBlocking { repository.ensureDefaultProject() }
        compose.setContent { BuildLedgerApp(repository, actions, preferences.preferences.store, shortcut = shortcut) }
        await(hasTestTag("today"))
    }

    private fun add(title: String) {
        compose.onNodeWithContentDescription("Add Entry").performClick()
        await(hasText("What happened?"))
        scrollTo(hasText(title))
        compose.onNodeWithText(title).performClick()
    }

    private fun boughtMaterials() {
        add("Bought materials")
        await(hasText("How much was it?") and hasSetTextAction())
    }

    private fun openProjectSheet() {
        compose.onNode(hasContentDescription("Select project", substring = true)).performClick()
        await(hasText("Manage projects"))
    }

    @Test fun newProjectWhileEditingAddsOneAndLeavesTheEditedOne() {
        app()
        val before = runBlocking { repository.projects.first().single() }
        openProjectSheet()
        compose.onNodeWithText("Manage projects").performClick()
        await(hasText("Edit"))
        scrollTo(hasText("Edit"))
        compose.onNodeWithText("Edit").performClick()
        openProjectSheet()
        compose.onNodeWithText("New project").performClick()
        await(hasText("Project name"))
        compose.onNodeWithText("Project name").performTextReplacement("Second site")
        compose.onNodeWithText("Save project").performClick()
        compose.waitUntil(15_000) { runBlocking { repository.projects.first().any { it.name == "Second site" } } }
        val after = runBlocking { repository.projects.first() }
        assertEquals(2, after.size)
        assertEquals(before, after.single { it.id == before.id })
    }

    @Test fun aMessageOnAnOpenFormLeavesReviewFree() {
        app()
        boughtMaterials()
        scrollTo(hasText("Who from?"))
        compose.onNodeWithText("Who from?").performTextInput("Ravi")
        val addSupplier = "Add “Ravi” as a new supplier"
        scrollTo(hasText(addSupplier))
        compose.onNodeWithText(addSupplier).performClick()
        await(hasText("Supplier selected"))
        Espresso.closeSoftKeyboard()
        compose.waitForIdle()
        val message = compose.onNodeWithText("Supplier selected").getUnclippedBoundsInRoot()
        val review = compose.onNodeWithText("Review").getUnclippedBoundsInRoot()
        assertTrue("$message covers $review", message.bottom <= review.top || message.top >= review.bottom)
    }

    @Test fun afterASaveTheAddButtonOpensTheListAgain() {
        app()
        boughtMaterials()
        compose.onNodeWithText("How much was it?").performTextInput("18500")
        scrollTo(hasText("What did you buy?"))
        compose.onNodeWithText("What did you buy?").performTextInput("Cement bags")
        compose.onNodeWithText("Review").performClick()
        compose.onNodeWithText("Save entry").performClick()
        compose.waitUntil(30_000) { runBlocking { repository.expenses("default-project", ExpenseFilter()).first().size == 1 } }
        await(hasContentDescription("Add Entry"))
        compose.onNodeWithContentDescription("Add Entry").performClick()
        await(hasText("What happened?") or hasText("How much was it?"))
        compose.onNodeWithText("What happened?").assertExists()
    }

    /** The widget's + button puts the open form away with the Add tab; saving the next one has to drop that too. */
    @Test fun aFormPutAwayEarlierDoesNotComeBackAfterASave() {
        val shortcut = mutableStateOf<String?>(null)
        app(shortcut)
        boughtMaterials()
        compose.runOnIdle { shortcut.value = "add" }
        await(hasText("What happened?"))
        scrollTo(hasText("Bought materials"))
        compose.onNodeWithText("Bought materials").performClick()
        await(hasText("How much was it?") and hasSetTextAction())
        compose.onNodeWithText("How much was it?").performTextInput("18500")
        scrollTo(hasText("What did you buy?"))
        compose.onNodeWithText("What did you buy?").performTextInput("Cement bags")
        compose.onNodeWithText("Review").performClick()
        compose.onNodeWithText("Save entry").performClick()
        compose.waitUntil(30_000) { runBlocking { repository.expenses("default-project", ExpenseFilter()).first().size == 1 } }
        await(hasContentDescription("Add Entry"))
        compose.onNodeWithContentDescription("Add Entry").performClick()
        await(hasText("What happened?") or hasText("How much was it?"))
        compose.onNodeWithText("What happened?").assertExists()

        // The same for a form opened from the Ledger, which is put away with that tab.
        val ledgerTab = hasText("Ledger") and hasClickAction() and hasAnyAncestor(hasTestTag("nav"))
        compose.onNode(ledgerTab).performClick()
        await(hasText("Cement bags", substring = true))
        compose.onNodeWithText("Cement bags", substring = true).performClick()
        await(hasText("Edit bill") or hasScrollToNodeAction())
        compose.onAllNodes(hasScrollToNodeAction()).onLast().performScrollToNode(hasText("Edit bill"))
        compose.onNodeWithText("Edit bill").performClick()
        await(hasText("How much was it?") and hasSetTextAction())
        compose.runOnIdle { shortcut.value = "add" }
        await(hasText("What happened?"))
        scrollTo(hasText("Bought materials"))
        compose.onNodeWithText("Bought materials").performClick()
        await(hasText("Discard it and", substring = true))
        compose.onNodeWithText("Discard it and", substring = true).performClick()
        await(hasText("How much was it?") and hasSetTextAction())
        compose.onNodeWithText("How much was it?").performTextInput("250")
        scrollTo(hasText("What did you buy?"))
        compose.onNodeWithText("What did you buy?").performTextInput("Sand")
        compose.onNodeWithText("Review").performClick()
        compose.onNodeWithText("Save entry").performClick()
        compose.waitUntil(30_000) { runBlocking { repository.expenses("default-project", ExpenseFilter()).first().size == 2 } }
        await(ledgerTab)
        compose.onNode(ledgerTab).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("How much was it?").assertDoesNotExist()
    }

    @Test fun aWidgetButtonDoesNotKeepTheKindTappedEarlier() {
        val shortcut = mutableStateOf<String?>(null)
        app(shortcut)
        boughtMaterials()
        compose.onNodeWithText("How much was it?").performTextInput("125")
        compose.onNodeWithContentDescription("Back").performClick()
        await(hasText("What happened?"))
        scrollTo(hasText("Labour or work"))
        compose.onNodeWithText("Labour or work").performClick()
        await(hasText("Keep it"))
        compose.onNodeWithText("Keep it").performClick()
        compose.runOnIdle { shortcut.value = "pay" }
        await(hasText("You have an unfinished entry"))
        compose.onNodeWithText("Discard it and continue").assertExists()
    }

    @Test fun aWidgetButtonClosesTheProjectSheet() {
        val shortcut = mutableStateOf<String?>(null)
        app(shortcut)
        openProjectSheet()
        compose.runOnIdle { shortcut.value = "add" }
        await(hasText("What happened?"))
        compose.onNodeWithText("Manage projects").assertDoesNotExist()
    }

    @Test fun theUnfinishedEntrySheetSaysWhichWayTheMoneyGoes() {
        repository = LedgerRepository.inMemory(context)
        runBlocking { repository.ensureDefaultProject() }
        val draft = EntryDraft.fresh("default-project", "Payment").with("amount", "5000").with("supplierName", "Ravi")
        lateinit var model: LedgerViewModel
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            model = LedgerViewModel(context, repository,
                SavedStateHandle(mapOf("project" to "default-project", "draft" to draft.json())), preferences.preferences.store)
            models.put("sheet", model)
        }
        compose.setContent { WebTheme { KeepOrDiscard(model, null) } }
        await(hasText("To Ravi", substring = true))
        compose.onNodeWithText("From Ravi", substring = true).assertDoesNotExist()
    }
}
