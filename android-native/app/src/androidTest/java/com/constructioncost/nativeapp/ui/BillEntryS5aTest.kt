package com.constructioncost.nativeapp.ui

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.constructioncost.nativeapp.data.repository.LedgerRepository
import com.constructioncost.nativeapp.domain.ExpenseFilter
import com.constructioncost.nativeapp.domain.Money
import com.constructioncost.nativeapp.domain.ProjectInfo
import com.constructioncost.nativeapp.platform.UiActions
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith

/** The Add list, the question before an unfinished entry is dropped, and the bill form's amount, payment and errors. */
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
        compose.setContent { WebTheme { EntryScreen(model, actions, {}, {}) } }
        await(hasScrollToNodeAction())
        return model
    }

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
        await(hasText("Payment description (optional)"))
        assertEquals(0, runBlocking { ledger.expenses("default-project", ExpenseFilter()).first().size })
    }

    @Test fun aWorkedCostStaysWhenSwitchedToAFinalAmountAndPaidInFullPostsItOnce() {
        val model = form("mode" to "CALCULATED", "quantity" to "40", "rate" to "420", "description" to "Cement, 40 bags")
        await(hasText("Cost, worked out below"))
        compose.onNodeWithText("Final amount").performClick()
        await(hasText("Change to a final amount?"))
        compose.onNodeWithText("Use a final amount").performClick()
        compose.waitUntil(10_000) { model.state.value.draft.get("mode") == "DIRECT_AMOUNT" }
        assertEquals("16800.00", model.state.value.draft.get("amount"))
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
}
