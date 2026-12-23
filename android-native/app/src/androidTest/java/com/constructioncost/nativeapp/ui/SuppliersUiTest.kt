package com.constructioncost.nativeapp.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.constructioncost.nativeapp.data.repository.LedgerRepository
import com.constructioncost.nativeapp.domain.*
import com.constructioncost.nativeapp.platform.UiActions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class SuppliersUiTest {
    private val project = "default-project"
    private lateinit var repository: LedgerRepository
    @get:Rule(order = 0) val preferences = TestPreferencesRule()
    @get:Rule(order = 1) val cleanup = object : ExternalResource() {
        override fun after() { if (::repository.isInitialized) repository.close() }
    }
    @get:Rule(order = 2) val compose = createComposeRule()
    private val actions = UiActions(importDocument = {}, viewDocument = {}, shareDocument = {}, exportDocument = {}, renameDocument = { _, _ -> },
        newRevision = {}, deleteDocument = {}, createBackup = {}, restoreBackup = {}, importLegacy = {}, exportCsv = {}, exportPdf = {}, notifyMessage = {}, setReminders = {})

    /** The bills and cash drawn on the Suppliers and Statement boards. [widthScale] below 1 makes the window wide enough for the rail. */
    private fun start(fontScale: Float? = null, widthScale: Float = 1f, restoring: StateRestorationTester? = null) {
        repository = LedgerRepository.inMemory(InstrumentationRegistry.getInstrumentation().targetContext)
        runBlocking {
            repository.ensureDefaultProject()
            repository.saveVendor(VendorInfo("ramesh", project, "Ramesh Cement Traders"))
            repository.saveVendor(VendorInfo("steel", project, "Sri Balaji Steel", "Delivers on Mondays"))
            fun bill(id: String, text: String, paise: Long, vendor: String?, paid: Long = 0) = ExpenseInput(id = id, projectId = project,
                description = text, amountPaise = paise, date = "2026-10-15", vendorId = vendor, paidPaise = paid)
            listOf(bill("b1", "Soil testing and site survey", 4_500_000, null, 4_500_000), bill("b2", "Foundation cement, 320 bags", 13_440_000, "ramesh", 13_440_000),
                bill("b3", "TMT steel, 6.2 tonnes", 42_780_050, "steel", 30_000_000), bill("b4", "Bricks and river sand", 18_250_000, "ramesh", 8_250_000),
                bill("b5", "Slab shuttering labour", 9_600_000, null)).forEach { repository.saveExpense(it) }
            repository.savePayment(PaymentInput(id = "advance", projectId = project, amountPaise = 5_000_000, date = "2026-12-15", vendorId = "steel", reference = "Method: bank"))
        }
        val app: @Composable () -> Unit = {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density * widthScale, fontScale ?: density.fontScale)) {
                BuildLedgerApp(repository, actions, preferences.preferences.store)
            }
        }
        if (restoring == null) compose.setContent(app) else restoring.setContent(app)
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("today").fetchSemanticsNodes().isNotEmpty() }
    }

    private fun await(matcher: SemanticsMatcher) = compose.waitUntil(15_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
    private fun list() = compose.onNode(hasScrollToNodeAction())
    private fun scrollTo(matcher: SemanticsMatcher) = list().performScrollToNode(matcher)
    private val edit = hasContentDescription("Edit supplier")
    private fun money(label: String, paise: Long) = hasText(label) and hasText(Money.format(paise))
    private fun row(name: String) = hasText(name) and hasClickAction()
    private fun openSuppliers() {
        compose.onNode(hasText("Suppliers") and hasAnyAncestor(hasTestTag("nav"))).performClick()
        await(hasTestTag("suppliers"))
        await(row("Sri Balaji Steel"))
    }
    private fun openStatement(name: String) {
        scrollTo(row(name))
        compose.onNode(row(name)).performClick()
        await(hasText("Billed") and hasClickAction())
    }
    private fun addSupplier() {
        // The "Supplier saved" message sits over the foot of the list.
        compose.waitUntil(15_000) { compose.onAllNodesWithText("Supplier saved").fetchSemanticsNodes().isEmpty() }
        scrollTo(hasText("Add a supplier"))
        compose.onNodeWithText("Add a supplier").performClick()
    }
    private fun back() {
        compose.onNodeWithContentDescription("Back").performClick()
        await(hasTestTag("suppliers"))
    }
    private fun top(matcher: SemanticsMatcher) = compose.onNode(matcher).getUnclippedBoundsInRoot().top

    @Test fun theListShowsWhatEachSupplierIsOwedAndSortsThreeWays() {
        start()
        openSuppliers()
        compose.onNode(money("You owe", 32_380_050)).assertIsDisplayed()
        compose.onNode(row("Sri Balaji Steel") and hasText(Money.format(12_780_050)) and hasText("unpaid") and
            hasText("Billed ${Money.format(42_780_050)}, paid ${Money.format(35_000_000)}") and
            hasText("${Money.format(5_000_000)} paid, not on a bill")).assertExists()
        compose.onNode(row("Ramesh Cement Traders") and hasText(Money.format(10_000_000)) and
            hasText("Billed ${Money.format(31_690_000)}, paid ${Money.format(21_690_000)}")).assertExists()
        scrollTo(row("No supplier named"))
        compose.onNode(row("No supplier named") and hasText(Money.format(9_600_000)) and
            hasText("Billed ${Money.format(14_100_000)}, paid ${Money.format(4_500_000)}")).assertExists()
        // TalkBack hears one sentence per supplier.
        compose.onNodeWithContentDescription("Sri Balaji Steel, unpaid ${Money.format(12_780_050)}, billed ${Money.format(42_780_050)}, " +
            "paid ${Money.format(35_000_000)}, ${Money.format(5_000_000)} paid, not on a bill").assertExists()

        scrollTo(hasText("Owe most"))
        compose.onNode(hasText("Owe most") and isSelectable()).assertIsSelected()
        assertTrue(top(row("Sri Balaji Steel")) < top(row("Ramesh Cement Traders")))
        assertTrue(top(row("Ramesh Cement Traders")) < top(row("No supplier named")))
        compose.onNodeWithText("Name").performClick()
        compose.waitUntil(5_000) { top(row("Ramesh Cement Traders")) < top(row("Sri Balaji Steel")) }
        assertTrue(top(row("Sri Balaji Steel")) < top(row("No supplier named")))
        compose.onNodeWithText("Paid ahead").performClick()
        compose.waitUntil(5_000) { top(row("Sri Balaji Steel")) < top(row("Ramesh Cement Traders")) }
        scrollTo(hasText("Add a supplier"))
        compose.onNodeWithText("Not on a bill").assertExists()
    }

    @Test fun theStatementTotalsMatchThePictureAndItsRecordsOpen() {
        start()
        openSuppliers()
        openStatement("Sri Balaji Steel")
        // Its own header, with no app bars.
        compose.onAllNodesWithTag("nav").assertCountEquals(0)
        compose.onAllNodesWithContentDescription("Project settings").assertCountEquals(0)
        compose.onNode(edit).assertExists()
        compose.onNodeWithText("Delivers on Mondays").assertExists()
        compose.onNode(money("Billed", 42_780_050)).assertExists()
        scrollTo(money("Paid", 35_000_000))
        compose.onNode(money("Paid", 35_000_000)).assertExists()
        scrollTo(hasText("TMT steel, 6.2 tonnes"))
        compose.onNode(hasText("TMT steel, 6.2 tonnes") and hasText("15 Oct 2026") and hasText(Money.format(42_780_050))).assertExists()
        scrollTo(hasText("Advance, bank"))
        compose.onNode(hasText("Advance, bank") and hasText(Money.format(5_000_000))).assertExists()
        scrollTo(hasText("Total"))
        compose.onNode(hasText("Total") and hasText(Money.format(42_780_050)) and hasText(Money.format(35_000_000))).assertExists()

        scrollTo(hasText("Payment") and hasText(Money.format(30_000_000)))
        compose.onNode(hasText("Payment") and hasText(Money.format(30_000_000))).performClick()
        await(hasText("Payment details"))
        // The bars stay away behind the record too.
        compose.onAllNodesWithTag("nav").assertCountEquals(0)
        compose.onNodeWithContentDescription("Close").performClick()
        compose.waitUntil(15_000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
        compose.onNode(edit).assertExists()

        back()
        compose.onNode(hasText("Suppliers") and hasAnyAncestor(hasTestTag("nav"))).assertIsSelected()
    }

    @Test fun billedOpensThatSuppliersBillsAndTheTabComesBackToTheStatement() {
        start()
        openSuppliers()
        openStatement("Sri Balaji Steel")
        compose.onNode(money("Billed", 42_780_050) and hasClickAction()).performClick()
        await(hasText("1 bill"))
        compose.onNodeWithContentDescription("Remove filter: Sri Balaji Steel").assertExists()
        compose.onNode(hasText("Suppliers") and hasAnyAncestor(hasTestTag("nav"))).performClick()
        await(edit)
    }

    @Test fun payABillListsWhatMakesUpUnpaidAndOpensThePayment() {
        start()
        openSuppliers()
        openStatement("Sri Balaji Steel")
        scrollTo(hasText("Pay a bill"))
        compose.onNodeWithText("Pay a bill").performClick()
        val figures = hasAnyAncestor(hasTestTag("figures"))
        await(hasText("Choose a bill to pay") and hasText(Money.format(12_780_050)) and figures)
        compose.onNode(hasText("TMT steel, 6.2 tonnes") and figures).performClick()
        await(hasText("Paid someone"))
        await(hasSetTextAction() and hasText("127800.50"))
        compose.onNodeWithContentDescription("Back").performClick()
        await(edit)

        scrollTo(hasText("Apply ${Money.format(5_000_000)}"))
        compose.onNodeWithText("Apply ${Money.format(5_000_000)}").performClick()
        await(hasText("You already paid this money. No new cash leaves."))
        compose.onNodeWithContentDescription("Back").performClick()
        await(edit)
    }

    @Test fun applyOpensTheFormForThatSuppliersAdvanceAndPostsExactlyWhatItShowed() {
        start()
        // Another supplier's advance, which Sri Balaji Steel's Apply must not offer.
        runBlocking { repository.savePayment(PaymentInput(id = "other-advance", projectId = project, amountPaise = 2_000_000, date = "2026-12-17", vendorId = "ramesh")) }
        openSuppliers()
        openStatement("Sri Balaji Steel")
        scrollTo(hasText("Apply ${Money.format(5_000_000)}"))
        compose.onNodeWithText("Apply ${Money.format(5_000_000)}").performClick()
        // Its only advance is already chosen, and the amount is the one on the button.
        await(hasTestTag("advance-source") and hasText("Paid ${longDateWords("2026-12-15")}"))
        compose.onAllNodesWithTag("advance-source").assertCountEquals(1)
        compose.onAllNodes(hasTestTag("advance-source") and hasText("Ramesh Cement Traders")).assertCountEquals(0)
        compose.onNodeWithTag("apply-advance").performScrollToNode(hasSetTextAction())
        await(hasSetTextAction() and hasText(filledAmount(5_000_000)))

        await(hasText("Find an unpaid bill"))
        compose.onNodeWithTag("apply-advance").performScrollToNode(hasText("Find an unpaid bill"))
        compose.onNodeWithText("Find an unpaid bill").performClick()
        await(hasText("TMT steel, 6.2 tonnes") and hasAnyAncestor(isDialog()))
        compose.onNode(hasText("TMT steel, 6.2 tonnes") and hasAnyAncestor(isDialog())).performClick()
        compose.onNodeWithTag("apply").performClick()
        compose.waitUntil(15_000) { runBlocking { repository.payments(project).first().single { it.id == "advance" }.allocatedPaise } == 5_000_000L }
        assertEquals(0L, runBlocking { repository.payments(project).first().single { it.id == "other-advance" }.allocatedPaise })
    }

    @Test fun withSeveralAdvancesTheFormOffersOnlyThisSuppliersAndFitsTheAmountToTheOneChosen() {
        start()
        runBlocking {
            repository.savePayment(PaymentInput(id = "second-advance", projectId = project, amountPaise = 3_000_000, date = "2026-12-16", vendorId = "steel"))
            repository.savePayment(PaymentInput(id = "other-advance", projectId = project, amountPaise = 2_000_000, date = "2026-12-17", vendorId = "ramesh"))
        }
        openSuppliers()
        openStatement("Sri Balaji Steel")
        scrollTo(hasText("Apply ${Money.format(8_000_000)}"))
        compose.onNodeWithText("Apply ${Money.format(8_000_000)}").performClick()
        // Neither advance can cover the total on its own, so none is chosen yet and the button's amount waits.
        await(hasTestTag("advance-source"))
        compose.onAllNodesWithTag("advance-source").assertCountEquals(2)
        compose.onAllNodes(hasTestTag("advance-source") and hasText("Ramesh Cement Traders")).assertCountEquals(0)
        compose.onNodeWithTag("apply-advance").performScrollToNode(hasSetTextAction())
        await(hasSetTextAction() and hasText(filledAmount(8_000_000)))
        val second = hasTestTag("advance-source") and hasText("Paid ${longDateWords("2026-12-16")}")
        compose.onNodeWithTag("apply-advance").performScrollToNode(second)
        compose.onNode(second).performClick()
        compose.onNodeWithTag("apply-advance").performScrollToNode(hasSetTextAction())
        await(hasSetTextAction() and hasText(filledAmount(3_000_000)))
    }

    @Test fun anApplyOpenedInOneProjectCarriesNothingIntoAnother() {
        start()
        runBlocking {
            repository.saveProject(ProjectInfo("other", "Second site"))
            repository.savePayment(PaymentInput(id = "elsewhere", projectId = "other", amountPaise = 2_000_000, date = "2026-12-17"))
        }
        openSuppliers()
        openStatement("Sri Balaji Steel")
        scrollTo(hasText("Apply ${Money.format(5_000_000)}"))
        compose.onNodeWithText("Apply ${Money.format(5_000_000)}").performClick()
        await(hasSetTextAction() and hasText(filledAmount(5_000_000)))
        // The form has no project bar: leave it and the statement, then change project.
        compose.onNodeWithContentDescription("Back").performClick()
        await(edit)
        compose.onNodeWithContentDescription("Back").performClick()
        await(hasTestTag("suppliers"))
        compose.onNodeWithContentDescription("Select project. Current project:", substring = true).performClick()
        await(hasText("Second site"))
        compose.onNodeWithText("Second site").performClick()
        await(hasContentDescription("Current project: Second site", substring = true))
        compose.onNodeWithContentDescription("Add Entry").performClick()
        await(hasText("What happened?"))
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Use an advance on a bill"))
        compose.onNodeWithText("Use an advance on a bill").performClick()
        // Second site's own unnamed advance is offered, and no amount comes over from the first project.
        await(hasTestTag("advance-source") and hasText("Paid ${longDateWords("2026-12-17")}"))
        compose.onAllNodes(hasSetTextAction() and hasText(filledAmount(5_000_000))).assertCountEquals(0)
    }

    @Test fun moneyWithNoSupplierHasItsOwnStatement() {
        start()
        openSuppliers()
        openStatement("No supplier named")
        compose.onAllNodes(edit).assertCountEquals(0)
        scrollTo(hasText("Total"))
        compose.onNode(hasText("Total") and hasText(Money.format(14_100_000)) and hasText(Money.format(4_500_000))).assertExists()
        scrollTo(hasText("Pay a bill"))
        compose.onAllNodesWithText("Apply", substring = true).assertCountEquals(0)
        compose.onNodeWithText("Pay a bill").performClick()
        await(hasText("Choose a bill to pay") and hasText(Money.format(9_600_000)) and hasAnyAncestor(hasTestTag("figures")))
    }

    @Test fun suppliersAreAddedAndEditedWithoutLosingWhatWasTyped() {
        start()
        openSuppliers()
        addSupplier()
        compose.onNodeWithText("Notes").performTextInput("Tiles and grout")
        compose.onNodeWithText("Save supplier").performClick()
        // A refused save keeps the dialog and what was typed.
        await(hasText("Action failed"))
        compose.onNodeWithText("OK").performClick()
        compose.onNodeWithText("Notes").assertTextContains("Tiles and grout")
        compose.onNodeWithText("Cancel").performClick()
        addSupplier()
        compose.onNodeWithText("Notes").assertTextContains("Tiles and grout")
        compose.onNodeWithText("Supplier name").performTextInput("Zed Tiles")
        compose.onNodeWithText("Save supplier").performClick()
        compose.waitUntil(15_000) { runBlocking { repository.vendors(project).first().any { it.name == "Zed Tiles" && it.note == "Tiles and grout" } } }
        compose.waitUntil(15_000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
        addSupplier()
        compose.onNodeWithText("Supplier name").assertTextEquals("Supplier name", "")
        compose.onNodeWithText("Cancel").performClick()

        openStatement("Sri Balaji Steel")
        compose.onNode(edit).performClick()
        compose.onNodeWithText("Supplier name").performTextReplacement("Unsaved name")
        compose.onNodeWithText("Cancel").performClick()
        compose.onNode(edit).performClick()
        compose.onNodeWithText("Supplier name").assertTextContains("Sri Balaji Steel")
        compose.onNodeWithText("Supplier name").performTextReplacement("Balaji Steels")
        compose.onNodeWithText("Save supplier").performClick()
        compose.waitUntil(15_000) { runBlocking { repository.vendors(project).first().any { it.name == "Balaji Steels" } } }
        compose.waitUntil(15_000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
        await(hasText("Balaji Steels"))
        val saved = runBlocking { repository.vendors(project).first().single { it.id == "steel" } }
        assertEquals("Balaji Steels" to "Delivers on Mondays", saved.name to saved.note)
    }

    @Test fun veryLargeTextStacksTheTableAndTheButtons() {
        start(fontScale = 2f)
        openSuppliers()
        openStatement("Sri Balaji Steel")
        scrollTo(hasText("TMT steel, 6.2 tonnes"))
        compose.onNode(hasText("TMT steel, 6.2 tonnes") and hasText("Billed ${Money.format(42_780_050)}")).assertExists()
        scrollTo(hasText("Total"))
        compose.onNode(hasText("Total") and hasText("Billed ${Money.format(42_780_050)}") and hasText("Paid ${Money.format(35_000_000)}")).assertExists()
        scrollTo(hasText("Apply ${Money.format(5_000_000)}"))
        val pay = compose.onNode(hasText("Pay a bill")).getUnclippedBoundsInRoot()
        assertTrue(top(hasText("Apply ${Money.format(5_000_000)}")) >= pay.bottom)
    }

    @Test fun theRailsSuppliersReturnsFromAStatementToTheList() {
        start(widthScale = .5f)
        openSuppliers()
        openStatement("Sri Balaji Steel")
        // A wide window keeps the rail beside the statement.
        compose.onNode(hasText("Suppliers") and hasAnyAncestor(hasTestTag("nav"))).assertIsSelected().performClick()
        await(hasTestTag("suppliers"))
    }

    /**
     * Taps Save while another transaction holds the database, rebuilds the screen as a rotation does, then lets the save
     * finish. [loaded] is something only the reloaded screen shows.
     */
    private fun saveAcrossRotation(restoration: StateRestorationTester, loaded: SemanticsMatcher) {
        val holding = CountDownLatch(1)
        val release = CountDownLatch(1)
        val export = CoroutineScope(Dispatchers.IO).launch {
            var first = true
            repository.forEachExportRow(project) { _, _ -> if (first) { first = false; holding.countDown(); release.await(30, TimeUnit.SECONDS) } }
        }
        try {
            assertTrue(holding.await(10, TimeUnit.SECONDS))
            compose.onNodeWithText("Save supplier").performClick()
            compose.onNodeWithText("Supplier name").assertIsNotEnabled()
            compose.onNodeWithText("Notes").assertIsNotEnabled()
            restoration.emulateSavedInstanceStateRestore()
        } finally { release.countDown() }
        runBlocking { export.join() }
        await(loaded)
        compose.waitUntil(15_000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
    }

    @Test fun aSaveThatOutlivesARotationClosesItsDialogAndIsNotRepeated() {
        val restoration = StateRestorationTester(compose)
        start(restoring = restoration)
        openSuppliers()
        addSupplier()
        compose.onNodeWithText("Supplier name").performTextInput("Zed Tiles")
        saveAcrossRotation(restoration, hasTestTag("suppliers"))
        assertEquals(1, runBlocking { repository.vendors(project).first().count { it.name == "Zed Tiles" } })
        addSupplier()
        compose.onNodeWithText("Supplier name").assertTextEquals("Supplier name", "")
        compose.onNodeWithText("Cancel").performClick()

        openStatement("Sri Balaji Steel")
        compose.onNode(edit).performClick()
        compose.onNodeWithText("Supplier name").performTextReplacement("Balaji Steels")
        saveAcrossRotation(restoration, edit)
        assertEquals("Balaji Steels", runBlocking { repository.vendors(project).first().single { it.id == "steel" }.name })
    }

    @Test fun anAmountTooWideForItsColumnStacksInsteadOfClipping() {
        start(widthScale = 1.4f)
        runBlocking {
            repository.saveExpense(ExpenseInput(id = "land", projectId = project, description = "Land purchase",
                amountPaise = 9_000_000_000_000_000, date = "2026-10-16", vendorId = "steel"))
        }
        openSuppliers()
        openStatement("Sri Balaji Steel")
        scrollTo(hasText("Land purchase"))
        compose.onNode(hasText("Land purchase") and hasText("Billed ${Money.format(9_000_000_000_000_000)}")).assertExists()
        // A line whose figure fits keeps its columns.
        scrollTo(hasText("TMT steel, 6.2 tonnes"))
        compose.onNode(hasText("TMT steel, 6.2 tonnes") and hasText(Money.format(42_780_050))).assertExists()
    }
}
