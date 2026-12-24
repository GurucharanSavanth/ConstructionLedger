package com.constructioncost.nativeapp.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.constructioncost.nativeapp.data.repository.LedgerRepository
import com.constructioncost.nativeapp.domain.*
import com.constructioncost.nativeapp.platform.UiActions
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith

/** A wide screen shows the chosen record beside its list; a narrow one does what it always did. */
@RunWith(AndroidJUnit4::class)
class TabletLayoutTest {
    private val project = "default-project"
    private lateinit var repository: LedgerRepository
    @get:Rule(order = 0) val preferences = TestPreferencesRule()
    @get:Rule(order = 1) val cleanup = object : ExternalResource() {
        override fun after() { if (::repository.isInitialized) repository.close() }
    }
    @get:Rule(order = 2) val compose = createComposeRule()
    private val actions = UiActions(importDocument = {}, viewDocument = {}, shareDocument = {}, exportDocument = {}, renameDocument = { _, _ -> },
        newRevision = {}, deleteDocument = {}, createBackup = {}, restoreBackup = {}, importLegacy = {}, exportCsv = {}, exportPdf = {}, notifyMessage = {}, setReminders = {})
    private val restoration = StateRestorationTester(compose)
    /** Below 1 the same screen holds more dp, as a tablet does. */
    private var shrink by mutableStateOf(1f)

    private fun start(wide: Boolean) {
        shrink = if (wide) .3f else 1f
        repository = LedgerRepository.inMemory(InstrumentationRegistry.getInstrumentation().targetContext)
        runBlocking {
            repository.ensureDefaultProject()
            repository.saveVendor(VendorInfo("steel", project, "Sri Balaji Steel"))
            repository.saveExpense(ExpenseInput(id = "b1", projectId = project, description = "TMT steel", amountPaise = 42_780_050,
                date = "2026-10-15", vendorId = "steel", paidPaise = 30_000_000))
            repository.saveExpense(ExpenseInput(id = "b2", projectId = project, description = "Foundation cement", amountPaise = 13_440_000, date = "2026-09-15"))
            repository.savePayment(PaymentInput(id = "advance", projectId = project, amountPaise = 5_000_000, date = "2026-12-15", vendorId = "steel"))
        }
        restoration.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density * shrink, 1f)) {
                BuildLedgerApp(repository, actions, preferences.preferences.store)
            }
        }
        await(hasTestTag("today"))
    }

    private fun await(matcher: SemanticsMatcher) = compose.waitUntil(15_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
    private fun gone(matcher: SemanticsMatcher) = compose.waitUntil(15_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isEmpty() }
    private fun tab(name: String) = compose.onNode(hasText(name) and hasAnyAncestor(hasTestTag("nav"))).performClick()
    private fun row(text: String) = hasText(text) and hasClickAction()
    private fun open(matcher: SemanticsMatcher) { await(matcher); compose.onNode(matcher).performClick() }
    private fun title(text: String) = hasText(text) and SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.Heading)

    @Test fun aBillOpensBesideTheLedgerAndBackClosesItFirst() {
        start(wide = true)
        tab("Ledger")
        open(row("TMT steel"))
        await(title("Bill details"))
        compose.onAllNodes(isDialog()).assertCountEquals(0)
        compose.onNode(row("TMT steel")).assertIsDisplayed().assertIsSelected()
        // At this width the list is the drawn table.
        compose.onNodeWithText("Amount").assertExists()
        compose.onNode(row("Foundation cement")).performClick()
        compose.waitUntil(15_000) { compose.onAllNodes(row("Foundation cement") and isSelected()).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodes(title("Bill details")).assertCountEquals(1)
        Espresso.pressBack()
        gone(title("Bill details"))
        compose.onNode(row("TMT steel")).assertIsDisplayed()
        Espresso.pressBack()
        await(hasTestTag("today"))
    }

    @Test fun theOpenRecordAndWhatWasTypedSurviveANarrowWindowAndRestoration() {
        start(wide = true)
        tab("Ledger")
        open(hasText("Cash") and hasAnyAncestor(hasTestTag("books")))
        open(row("Sri Balaji Steel") and hasText(Money.format(5_000_000), substring = true))
        await(title("Payment details"))
        val reason = hasText("Refund or reversal reason") and hasSetTextAction()
        val pane = hasScrollToNodeAction() and !hasAnyDescendant(hasTestTag("books"))
        await(pane)
        compose.onNode(pane).performScrollToNode(reason)
        compose.onNode(reason).performTextInput("Wrong supplier")
        Espresso.closeSoftKeyboard()

        shrink = 1f
        compose.waitForIdle()
        // It covers the list now; nothing of the list is left for TalkBack behind it.
        compose.onAllNodesWithTag("books").assertCountEquals(0)
        compose.onNode(hasText("Wrong supplier")).assertExists()
        restoration.emulateSavedInstanceStateRestore()
        await(title("Payment details"))
        // The title is drawn at once and the record a moment later, once it is read: wait for it before looking.
        await(hasText("Wrong supplier"))
        Espresso.pressBack()
        await(hasTestTag("books"))
    }

    @Test fun theBackupReminderAtTheFootOfTheRailIsOnScreen() {
        start(wide = true)
        compose.onNodeWithText("Back up your project regularly.", substring = true).assertIsDisplayed()
    }

    @Test fun aSupplierAccountOpensBesideTheList() {
        start(wide = true)
        tab("Suppliers")
        open(row("Sri Balaji Steel"))
        await(hasContentDescription("Edit supplier"))
        compose.onNodeWithTag("suppliers").assertIsDisplayed()
        compose.onNode(row("Sri Balaji Steel") and hasAnyAncestor(hasTestTag("suppliers"))).assertIsSelected()
        Espresso.pressBack()
        gone(hasContentDescription("Edit supplier"))
        compose.onNodeWithTag("suppliers").assertIsDisplayed()
        // It closes as a record beside the Ledger does: by a cross, not a back arrow.
        open(row("Sri Balaji Steel"))
        await(hasContentDescription("Edit supplier"))
        compose.onNodeWithContentDescription("Back").assertDoesNotExist()
        compose.onNodeWithContentDescription("Close").performClick()
        gone(hasContentDescription("Edit supplier"))
    }

    @Test fun reviewSitsAtTheFootOfTheSlipColumn() {
        start(wide = true)
        compose.onNodeWithContentDescription("Add Entry").performClick()
        open(hasText("Bought materials"))
        await(hasTestTag("live-slip"))
        val slip = compose.onNodeWithTag("live-slip").getUnclippedBoundsInRoot()
        val review = compose.onNode(hasText("Review") and hasClickAction()).assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue("$review is not under $slip", review.left >= slip.left && review.top >= slip.bottom)
    }

    @Test fun theRailsLedgerReturnsFromAnOpenFormToTheLedger() {
        start(wide = true)
        tab("Ledger")
        open(row("TMT steel"))
        await(title("Bill details"))
        val pane = hasScrollToNodeAction() and !hasAnyDescendant(hasTestTag("books"))
        await(pane)
        compose.onNode(pane).performScrollToNode(hasText("Edit bill"))
        compose.onNodeWithText("Edit bill").performClick()
        await(hasTestTag("live-slip"))
        tab("Ledger")
        await(hasTestTag("books"))
        gone(hasTestTag("live-slip"))
    }

    @Test fun aNarrowScreenStillOpensARecordOverTheLedger() {
        start(wide = false)
        tab("Ledger")
        open(row("TMT steel"))
        await(isDialog())
    }
}
