package com.constructioncost.nativeapp.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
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
import java.time.LocalDate

@RunWith(AndroidJUnit4::class)
class LedgerScreenUiTest {
    private val project = "default-project"
    private lateinit var repository: LedgerRepository
    @get:Rule(order = 0) val preferences = TestPreferencesRule()
    @get:Rule(order = 1) val cleanup = object : ExternalResource() {
        override fun after() { if (::repository.isInitialized) repository.close() }
    }
    @get:Rule(order = 2) val compose = createAndroidComposeRule<ComponentActivity>()
    private val actions = UiActions(importDocument = {}, viewDocument = {}, shareDocument = {}, exportDocument = {}, renameDocument = { _, _ -> },
        newRevision = {}, deleteDocument = {}, createBackup = {}, restoreBackup = {}, importLegacy = {}, exportCsv = {}, exportPdf = {}, notifyMessage = {}, setReminders = {})

    private fun seed(records: suspend LedgerRepository.() -> Unit) {
        repository = LedgerRepository.inMemory(InstrumentationRegistry.getInstrumentation().targetContext)
        runBlocking { repository.ensureDefaultProject(); repository.records() }
    }

    private fun await(text: String) = compose.waitUntil(15_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    private fun tab(name: String) = compose.onNode(hasText(name) and hasAnyAncestor(hasTestTag("nav"))).performClick()
    private fun view(name: String) = compose.onNode(hasText(name) and hasAnyAncestor(hasTestTag("books"))).performClick()
    private fun list() = compose.onNode(hasScrollToNodeAction())
    private fun start(content: () -> Unit) {
        content()
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("today").fetchSemanticsNodes().isNotEmpty() }
    }
    private fun openLedger() {
        tab("Ledger")
        await("Group by")
    }

    @Test fun theBillFilterSurvivesARestoreThatStartsBeforeTheProjectIsKnown() {
        seed {
            saveExpense(ExpenseInput(id = "paid", projectId = project, description = "Paid cement", amountPaise = 10_000, paidPaise = 10_000, date = "2026-01-02"))
            saveExpense(ExpenseInput(id = "owed", projectId = project, description = "Owed steel", amountPaise = 20_000, date = "2026-01-03"))
        }
        val restoration = StateRestorationTester(compose)
        start { restoration.setContent { BuildLedgerApp(repository, actions, preferences.preferences.store) } }
        openLedger()
        compose.onNode(hasText("Unpaid") and isSelectable()).performClick()
        await("still to pay")
        compose.onNodeWithText("Paid cement").assertDoesNotExist()

        // A kept ViewModel already knows the project, which hides the fault; process death starts a new one.
        compose.runOnIdle { compose.activity.viewModelStore.clear() }
        restoration.emulateSavedInstanceStateRestore()

        await("Owed steel")
        await("still to pay")
        compose.onNode(hasText("Unpaid") and isSelectable()).assertIsSelected()
        compose.onNodeWithText("Paid cement").assertDoesNotExist()
    }

    @Test fun atDoubleTextTheSwitchStacksAndEveryLineKeepsItsTitleAndAmount() {
        val today = LocalDate.now()
        seed {
            saveVendor(VendorInfo("steel", project, "Sri Balaji Steel"))
            saveExpense(ExpenseInput(id = "steel-bill", projectId = project, description = "TMT steel, 6.2 tonnes", amountPaise = 42_780_050,
                date = today.toString(), vendorId = "steel", paidPaise = 30_000_000))
            saveInstalment(InstalmentInput(id = "plan", projectId = project, title = "Electrician first instalment", amountPaise = 7_500_000, dueDate = today.plusDays(3).toString()))
        }
        start {
            compose.setContent {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) { BuildLedgerApp(repository, actions, preferences.preferences.store) }
            }
        }
        tab("Ledger")
        await("Bills")
        fun segment(name: String) = compose.onNode(hasText(name) and hasAnyAncestor(hasTestTag("books"))).getUnclippedBoundsInRoot()
        assertTrue("The switch did not stack", segment("Cash").top >= segment("Bills").bottom)
        assertTrue("The switch did not stack", segment("All").top >= segment("Plans").bottom)
        fun whole(title: String, paise: Long) {
            compose.waitUntil(15_000) { runCatching { list().performScrollToNode(hasText(title)) }.isSuccess }
            compose.onNode(hasText(title) and hasText(Money.format(paise))).assertIsDisplayed()
            list().performScrollToIndex(0)
        }
        whole("TMT steel, 6.2 tonnes", 42_780_050)
        view("Cash")
        whole("Sri Balaji Steel", 30_000_000)
        view("Plans")
        whole("Electrician first instalment", 7_500_000)
    }

    @Test fun atDoubleTextTheTabLabelsAndDateColumnsKeepOneSizeAndTheControlsAreButtons() {
        seed {
            saveExpense(ExpenseInput(id = "may", projectId = project, description = "May bill", amountPaise = 10_000, date = "2026-05-15"))
            saveExpense(ExpenseInput(id = "jan", projectId = project, description = "Jan bill", amountPaise = 10_000, date = "2026-01-02"))
        }
        start {
            compose.setContent {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) { BuildLedgerApp(repository, actions, preferences.preferences.store) }
            }
        }
        tab("Ledger")
        await("Bills")
        fun labelSize(name: String): TextUnit {
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNode(hasText(name) and hasAnyAncestor(hasTestTag("nav")), useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            return layouts.single().layoutInput.style.fontSize
        }
        assertEquals(1, listOf("Today", "Ledger", "Suppliers", "Files").map(::labelSize).distinct().size)
        fun wordsStart(title: String): Float {
            compose.waitUntil(15_000) { runCatching { list().performScrollToNode(hasText(title)) }.isSuccess }
            return compose.onNodeWithText(title, useUnmergedTree = true).getUnclippedBoundsInRoot().left.value
        }
        assertEquals(wordsStart("May bill"), wordsStart("Jan bill"), 0.5f)
        val button = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        fun isButton(node: SemanticsMatcher) {
            compose.waitUntil(15_000) { runCatching { list().performScrollToNode(node) }.isSuccess }
            compose.onNode(node).assert(button)
        }
        isButton(hasText("Group by") and hasClickAction())
        isButton(hasContentDescription("Filters", substring = true) and hasClickAction())
    }

    @Test fun anOldBillOutsideTheNewest500StillShowsWhatIsDue() {
        seed {
            repeat(501) { saveExpense(ExpenseInput(id = "recent-$it", projectId = project, description = "Paid bill $it", amountPaise = 100, paidPaise = 100, date = "2026-01-01")) }
            // Dated before all of them but entered last, so it heads the list of everything.
            saveExpense(ExpenseInput(id = "old", projectId = project, description = "Old part paid bill", amountPaise = 10_000, paidPaise = 2_500, date = "2020-01-01"))
        }
        start { compose.setContent { BuildLedgerApp(repository, actions, preferences.preferences.store) } }
        openLedger()
        view("All")
        await("Old part paid bill")
        await("${Money.format(7_500)} due")
        compose.onNode(hasText("Old part paid bill") and hasText("${Money.format(7_500)} due")).assertExists()
    }

    @Test fun aPaymentWithoutAReferenceIsTitledByItsBillInTheJournal() {
        seed {
            saveVendor(VendorInfo("cement", project, "Ramesh Cement Traders"))
            saveExpense(ExpenseInput(id = "bricks", projectId = project, description = "Bricks and river sand", amountPaise = 18_250_000, date = "2026-01-02", vendorId = "cement"))
            savePayment(PaymentInput(id = "part", projectId = project, amountPaise = 8_250_000, date = "2026-01-03", vendorId = "cement",
                allocations = listOf(PaymentAllocationInput("bricks", 8_250_000))))
            savePayment(PaymentInput(id = "ahead", projectId = project, amountPaise = 5_000, date = "2026-01-04", vendorId = "cement", reference = "Method: UPI · Reference: 77"))
        }
        start { compose.setContent { BuildLedgerApp(repository, actions, preferences.preferences.store) } }
        openLedger()
        view("All")
        val paid = hasText("Payment, Ramesh Cement Traders")
        compose.waitUntil(15_000) { compose.onAllNodes(hasText("On Bricks and river sand") and paid).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasText("Payment, UPI, 77") and paid).assertExists()
    }

    @Test fun aTabTapAfterManageSuppliersDoesNotBringSettingsBack() {
        seed {}
        start { compose.setContent { BuildLedgerApp(repository, actions, preferences.preferences.store) } }
        tab("Ledger")
        view("All")
        await("Nothing recorded yet")
        tab("Files")
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("files").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Project settings").performClick()
        val settings = hasScrollToNodeAction() and hasAnyAncestor(isDialog())
        compose.waitUntil(15_000) { compose.onAllNodes(settings).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(settings).performScrollToNode(hasText("Manage suppliers"))
        compose.onNodeWithText("Manage suppliers").performClick()
        await("Add a supplier")
        tab("Files")
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("files").fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodes(isDialog()).assertCountEquals(0)
    }

    @Test fun aDeletedBillSaysSoOnItsDayInsteadOfUnpaid() {
        seed {
            saveExpense(ExpenseInput(id = "gone", projectId = project, description = "Returned tiles", amountPaise = 10_000, date = LocalDate.now().toString()))
            deleteExpense("gone", expenseRow("gone")!!.revision)
        }
        start { compose.setContent { BuildLedgerApp(repository, actions, preferences.preferences.store) } }
        openLedger()
        view("Plans")
        await("Month")
        compose.onNode(hasText("Month") and hasAnyAncestor(hasTestTag("plans"))).performClick()
        await("Plan on this day")
        compose.waitUntil(15_000) { runCatching { list().performScrollToNode(hasText("Returned tiles")) }.isSuccess }
        compose.waitUntil(15_000) { runCatching { compose.onNode(hasText("Returned tiles") and hasText("Deleted")).assertExists() }.isSuccess }
        compose.onAllNodesWithText("Unpaid").assertCountEquals(0)
    }

    @Test fun searchInsideASuppliersBillsKeepsTheSupplier() {
        seed {
            saveVendor(VendorInfo("steel", project, "Sri Balaji Steel"))
            saveExpense(ExpenseInput(id = "rods", projectId = project, description = "Steel rods", amountPaise = 20_000, date = "2026-01-02", vendorId = "steel"))
            saveExpense(ExpenseInput(id = "wire", projectId = project, description = "Binding wire", amountPaise = 10_000, date = "2026-01-03", vendorId = "steel"))
            saveExpense(ExpenseInput(id = "shed", projectId = project, description = "Shed rods", amountPaise = 5_000, date = "2026-01-04"))
        }
        start { compose.setContent { BuildLedgerApp(repository, actions, preferences.preferences.store) } }
        val owed = hasText("Sri Balaji Steel") and hasText("2 unpaid bills")
        compose.waitUntil(15_000) { runCatching { list().performScrollToNode(owed) }.isSuccess }
        compose.onNode(owed).performClick()
        await("Binding wire")
        compose.onNode(hasContentDescription("Filters", substring = true) and hasClickAction()).performClick()
        await("Filter bills")
        compose.onNodeWithContentDescription("Search supplier, item, category, invoice or room...").performTextInput("rods")
        compose.onNodeWithText("Show results").performScrollTo().performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithText("Binding wire").fetchSemanticsNodes().isEmpty() }
        await("Steel rods")
        compose.onNodeWithContentDescription("Remove filter: Search: rods").assertExists()
        compose.onNodeWithContentDescription("Remove filter: Sri Balaji Steel").assertExists()
        compose.onNodeWithText("Shed rods").assertDoesNotExist()
    }

    @Test fun theOverdueLineOnTodayOpensAListThatAddsUpToIt() {
        val today = LocalDate.now()
        seed {
            saveInstalment(InstalmentInput(id = "first", projectId = project, title = "Mason first stage", amountPaise = 10_000, dueDate = today.minusDays(3).toString()))
            saveInstalment(InstalmentInput(id = "second", projectId = project, title = "Mason second stage", amountPaise = 25_000, dueDate = today.minusDays(2).toString()))
        }
        start { compose.setContent { BuildLedgerApp(repository, actions, preferences.preferences.store) } }
        compose.onNodeWithText("Also: 2 payments overdue, ${Money.format(35_000)} in all").performClick()
        val sheet = hasAnyAncestor(hasTestTag("figures"))
        compose.waitUntil(15_000) { compose.onAllNodes(hasText("Overdue") and hasText(Money.format(35_000)) and sheet).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasText("Mason first stage") and sheet).assertExists()
        compose.onNode(hasText("Mason second stage") and sheet).assertExists()
    }

    @Test fun sevenCostHeadsWithBillsAreAllListedAndEmptyOnesWaitBehindTheButton() {
        seed {
            (1..7).forEach {
                val paise = (8 - it) * 10_000L
                saveClassification(ClassificationInfo("head-$it", project, "Head $it", "COST_HEAD"))
                saveExpense(ExpenseInput(id = "bill-$it", projectId = project, description = "Bill for head $it", amountPaise = paise, date = "2026-01-01",
                    classifications = listOf(ClassificationPart("head-$it", "COST", paise))))
            }
            saveClassification(ClassificationInfo("empty", project, "Head without bills", "COST_HEAD"))
        }
        start { compose.setContent { BuildLedgerApp(repository, actions, preferences.preferences.store) } }
        openLedger()
        compose.onNodeWithText("Group by").performClick()
        compose.waitUntil(15_000) { runCatching { list().performScrollToNode(hasText("7 groups")) }.isSuccess }
        // The bars are rows of the list, so one off the screen has to be scrolled to.
        (1..7).forEach { list().performScrollToNode(hasText("Head $it")) }
        list().performScrollToNode(hasText("Show 1 cost head with no bills"))
        compose.onNodeWithText("Head without bills").assertDoesNotExist()
        compose.onNodeWithText("Show 1 cost head with no bills").performClick()
        compose.waitUntil(15_000) { runCatching { list().performScrollToNode(hasText("8 groups")) }.isSuccess }
        list().performScrollToNode(hasText("Head without bills"))
        list().performScrollToNode(hasText("Head 7"))
        compose.onNodeWithText("Head 7").performClick()
        await("Bill for head 7")
        compose.onNodeWithContentDescription("Remove filter: Head 7").assertExists()
        compose.onNodeWithText("Bill for head 6").assertDoesNotExist()
    }

    @Test fun aLongListOfMaterialsBuildsOnlyTheBarsOnScreen() {
        seed { repeat(60) { saveExpense(ExpenseInput(id = "m$it", projectId = project, description = "Item $it", amountPaise = 100_000L - it, date = "2026-01-01")) } }
        start { compose.setContent { BuildLedgerApp(repository, actions, preferences.preferences.store) } }
        openLedger()
        compose.onNodeWithText("Group by").performClick()
        val material = hasText("Material") and isSelectable()
        compose.waitUntil(15_000) { compose.onAllNodes(material).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(material).performScrollTo().performClick()
        compose.waitUntil(15_000) { runCatching { list().performScrollToNode(hasText("60 groups")) }.isSuccess }
        compose.onNodeWithText("Item 0").assertExists()
        compose.onNodeWithText("Item 59").assertDoesNotExist()
        list().performScrollToNode(hasText("Item 59"))
        compose.onNodeWithText("Item 59").performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("Remove filter: Item 59").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun theHeaderStaysClearOfSystemButtonsAtTheSideOfThePhone() {
        val side = 48.dp
        seed { }
        start { compose.setContent {
            val pixels = with(LocalDensity.current) { side.roundToPx() }
            val buttons = remember(pixels) { WindowInsetsCompat.Builder().setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, pixels, 0)).build() }
            DeviceConfigurationOverride(DeviceConfigurationOverride.WindowInsets(buttons)) { BuildLedgerApp(repository, actions, preferences.preferences.store) }
        } }
        fun right(node: SemanticsNodeInteraction) = node.getUnclippedBoundsInRoot().right
        // The tab bar itself runs to the edge; only its buttons keep clear.
        compose.waitUntil(5_000) { right(compose.onNodeWithContentDescription("Project settings")) <= right(compose.onNodeWithTag("nav")) - side }
    }

    @Test fun atDoubleTextASearchResultPutsItsAmountUnderTheName() {
        seed { saveExpense(ExpenseInput(id = "cement", projectId = project, description = "Foundation cement", amountPaise = 123_456_750, date = "2026-01-02")) }
        start { compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) { BuildLedgerApp(repository, actions, preferences.preferences.store) }
        } }
        search("cement")
        await("1 match for “cement”")
        val name = compose.onNodeWithText("Foundation cement", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val amount = compose.onNodeWithText(Money.format(123_456_750), useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue("$amount is not under $name", amount.top >= name.bottom)
    }

    private fun head(id: String, name: String, parent: String? = null) =
        ClassificationInfo(id, project, name, if (parent == null) "COST_HEAD" else "COST_SUBHEAD", parent)
    private fun billOn(head: String, id: String, text: String, paise: Long) = ExpenseInput(id = id, projectId = project, description = text, amountPaise = paise,
        date = "2026-01-02", classifications = listOf(ClassificationPart(head, "COST", paise)))
    private fun openBillFilters() {
        compose.onNode(hasContentDescription("Filters", substring = true) and hasClickAction()).performClick()
        await("Filter bills")
    }
    private fun openCostHeads() = compose.onNode(hasContentDescription("Cost head: ", substring = true)).performScrollTo().performClick()
    private fun offered(head: String) = hasText(head) and hasAnyAncestor(isDialog()) and hasClickAction()

    @Test fun pickingAnotherCostHeadTakesDirectOnlyOff() {
        seed {
            listOf(head("electrical", "Electrical"), head("wiring", "Wiring", "electrical"), head("flooring", "Flooring"), head("granite", "Granite", "flooring"))
                .forEach { saveClassification(it) }
            saveExpense(billOn("electrical", "a", "Meter board", 100_000))
            saveExpense(billOn("granite", "b", "Kitchen slab", 200_000))
        }
        start { compose.setContent { BuildLedgerApp(repository, actions, preferences.preferences.store) } }
        openLedger()
        compose.onNodeWithText("Group by").performClick()
        compose.waitUntil(15_000) { runCatching { list().performScrollToNode(hasText("Electrical")) }.isSuccess }
        compose.onNodeWithText("Electrical").performClick()
        await("Direct: Electrical")
        compose.onNodeWithText("Direct: Electrical").performScrollTo().performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("Remove filter: Electrical (direct only)").fetchSemanticsNodes().isNotEmpty() }
        openBillFilters()
        openCostHeads()
        compose.onNode(offered("Flooring")).performClick()
        compose.onNodeWithText("Show results").performScrollTo().performClick()
        // The bill is on Granite, inside Flooring.
        await("Kitchen slab")
        compose.onNodeWithContentDescription("Remove filter: Flooring").assertExists()
        compose.onNodeWithText("Meter board").assertDoesNotExist()
    }

    @Test fun groupsSayWhenTheFiltersOfBillsAreNotUsed() {
        val note = "The filters set on Bills are not used here. These figures cover all bills in the project."
        seed {
            saveExpense(ExpenseInput(id = "old", projectId = project, description = "Old sand", amountPaise = 500_000, date = "2020-01-10"))
            saveExpense(ExpenseInput(id = "new", projectId = project, description = "New sand", amountPaise = 200_000, date = LocalDate.now().toString()))
        }
        start { compose.setContent { BuildLedgerApp(repository, actions, preferences.preferences.store) } }
        openLedger()
        compose.onNodeWithText("Group by").performClick()
        await(Money.format(700_000))
        compose.onNodeWithText(note).assertDoesNotExist()
        view("Bills")
        await("2 bills")
        openBillFilters()
        compose.onNodeWithText("This year").performScrollTo().performClick()
        compose.onNodeWithText("Show results").performScrollTo().performClick()
        await("1 bill")
        compose.onNodeWithText("Group by").performClick()
        await(note)
        await(Money.format(700_000))
    }

    @Test fun aMergedCostHeadIsNoLongerOfferedButAnArchivedOneWithBillsIs() {
        seed {
            listOf(head("a", "Cement A"), head("b", "Cement B"), head("old", "Old roofing")).forEach { saveClassification(it) }
            saveExpense(billOn("a", "bags", "Forty bags", 100_000))
            saveExpense(billOn("old", "sheets", "Roof sheets", 50_000))
            mergeClassification("a", "b")
            val old = classifications(project).first().single { it.id == "old" }
            saveClassification(old.copy(archived = true), old)
        }
        start { compose.setContent { BuildLedgerApp(repository, actions, preferences.preferences.store) } }
        openLedger()
        compose.onNodeWithText("Group by").performClick()
        compose.waitUntil(15_000) { runCatching { list().performScrollToNode(hasText("2 groups")) }.isSuccess }
        compose.onNodeWithText("Old roofing").assertExists()
        compose.onNodeWithText("with no bills", substring = true).assertDoesNotExist()
        view("Bills")
        await("2 bills")
        openBillFilters()
        openCostHeads()
        compose.waitUntil(15_000) { compose.onAllNodes(offered("Old roofing")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(offered("Cement B")).assertExists()
        compose.onNode(offered("Cement A")).assertDoesNotExist()
    }

    private fun search(text: String) {
        compose.onNodeWithContentDescription("Search everything").performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("Search this project").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Search this project").performTextInput(text)
    }

    @Test fun searchLeavesDeletedBillsOut() {
        seed {
            saveExpense(ExpenseInput(id = "gone", projectId = project, description = "Granite slab", amountPaise = 1_000_000, date = "2026-01-02"))
            saveExpense(ExpenseInput(id = "kept", projectId = project, description = "Granite slab", amountPaise = 900_000, date = "2026-01-03"))
            deleteExpense("gone", 0)
        }
        start { compose.setContent { BuildLedgerApp(repository, actions, preferences.preferences.store) } }
        search("Granite slab")
        await("Bills · 1")
        compose.onNode(hasText("Granite slab") and hasText(Money.format(900_000))).assertExists()
        compose.onNodeWithText(Money.format(1_000_000)).assertDoesNotExist()
    }

    @Test fun searchCountsCategoriesUnderAllAndSaysOneMatch() {
        seed { saveClassification(head("granite", "Granite")); saveExpense(billOn("granite", "slab", "Granite slab", 1_000_000)) }
        start { compose.setContent { BuildLedgerApp(repository, actions, preferences.preferences.store) } }
        search("Granite")
        await("2 matches for “Granite”")
        compose.onNodeWithText("All · 2").assertExists()
        compose.onNodeWithContentDescription("Search this project").performTextInput(" slab")
        await("1 match for “Granite slab”")
        compose.onNodeWithText("All · 1").assertExists()
    }

    @Test fun billsWithoutASupplierAreAmongWhatIsOwedMost() {
        seed {
            saveVendor(VendorInfo("ravi", project, "Ravi"))
            saveExpense(ExpenseInput(id = "labour", projectId = project, description = "Site labour", amountPaise = 5_000_000, date = "2026-01-02"))
            saveExpense(ExpenseInput(id = "nails", projectId = project, description = "Nails", amountPaise = 100_000, date = "2026-01-03", vendorId = "ravi"))
        }
        start { compose.setContent { BuildLedgerApp(repository, actions, preferences.preferences.store) } }
        val unnamed = hasText("No supplier named") and hasText("1 unpaid bill") and hasText(Money.format(5_000_000))
        val ravi = hasText("Ravi") and hasText("1 unpaid bill") and hasText(Money.format(100_000))
        compose.waitUntil(15_000) { runCatching { list().performScrollToNode(unnamed) }.isSuccess }
        assertTrue(compose.onNode(unnamed).getUnclippedBoundsInRoot().top < compose.onNode(ravi).getUnclippedBoundsInRoot().top)
        compose.onNode(unnamed).performClick()
        await("Site labour")
        compose.onNodeWithContentDescription("Remove filter: No supplier").assertExists()
        compose.onNodeWithText("Nails").assertDoesNotExist()
    }

    @Test fun overdueDropsTheCostHeadAndOffersNoneInEitherOrderOrAfterRecreation() {
        val today = LocalDate.now()
        seed {
            saveClassification(ClassificationInfo("head", project, "Masonry head", "COST_HEAD"))
            saveExpense(ExpenseInput(id = "bill", projectId = project, description = "Head bill", amountPaise = 10_000, date = today.toString(),
                classifications = listOf(ClassificationPart("head", "COST", 10_000))))
            saveInstalment(InstalmentInput(id = "late", projectId = project, title = "Unrelated late plan", amountPaise = 5_000, dueDate = today.minusDays(2).toString()))
        }
        val restoration = StateRestorationTester(compose)
        start { restoration.setContent { BuildLedgerApp(repository, actions, preferences.preferences.store) } }
        openLedger()
        view("All")
        await("Head bill")
        val costHead = hasContentDescription("Cost head: ", substring = true)
        fun openFilters() { compose.onNode(hasContentDescription("Filters", substring = true) and hasClickAction()).performClick(); await("Filter activity") }
        fun showResults() = compose.onNodeWithText("Show results").performScrollTo().performClick()
        fun chooseHead() {
            compose.onNode(costHead).performScrollTo().performClick()
            compose.onNode(hasText("Masonry head") and hasAnyAncestor(isDialog()) and hasClickAction()).performClick()
        }
        fun overdue() = compose.onNode(hasText("Overdue planned payments") and isSelectable()).performScrollTo().performClick()
        fun onlyTheLatePlan() {
            await("Unrelated late plan")
            compose.waitUntil(15_000) { compose.onAllNodesWithText("Head bill").fetchSemanticsNodes().isEmpty() }
            compose.onNodeWithContentDescription("Remove filter: Overdue planned payments").assertExists()
            compose.onNodeWithContentDescription("Remove filter: Masonry head").assertDoesNotExist()
        }

        // Cost head first, then Overdue.
        openFilters()
        chooseHead()
        overdue()
        compose.onNode(costHead).assertDoesNotExist()
        showResults()
        onlyTheLatePlan()
        restoration.emulateSavedInstanceStateRestore()
        onlyTheLatePlan()

        // Overdue first: there is no cost head to pick until another status is chosen.
        compose.onNodeWithText("Clear filters").performClick()
        await("Head bill")
        openFilters()
        overdue()
        compose.onNode(costHead).assertDoesNotExist()
        showResults()
        onlyTheLatePlan()
    }

    @Test fun moreOverduePlansThanOnePageListTheFirstPageThenTheRestAddingUpToTheTotal() {
        val today = LocalDate.now()
        val plans = 80 // 75 are listed at a time, so five wait behind "Show 75 more"
        // Distinct amounts: the total can only match if every plan was listed once across both pages.
        // The plan that is not overdue is saved first, so it is the oldest and would land on page two if that page lost the filter.
        seed {
            saveInstalment(InstalmentInput(id = "zz-not-due", projectId = project, title = "Not due plan", amountPaise = 99_900, dueDate = today.plusDays(5).toString()))
            repeat(plans) {
                saveInstalment(InstalmentInput(id = "late-$it", projectId = project, title = "Late plan $it", amountPaise = 100L * (it + 1), dueDate = today.minusDays(2).toString()))
            }
        }
        val total = Money.format(100L * plans * (plans + 1) / 2)
        start { compose.setContent { BuildLedgerApp(repository, actions, preferences.preferences.store) } }
        openLedger()
        view("All")
        val filters = hasContentDescription("Filters", substring = true) and hasClickAction()
        compose.waitUntil(15_000) { compose.onAllNodes(filters).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(filters).performClick()
        await("Filter activity")
        compose.onNode(hasText("Overdue planned payments") and isSelectable()).performScrollTo().performClick()
        compose.onNodeWithText("Show results").performScrollTo().performClick()
        compose.waitUntil(15_000) { compose.onAllNodes(hasText("Late plan", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Remove filter: Overdue planned payments").assertExists()
        // Page one is partial, so there is no total over it yet.
        compose.onAllNodesWithText("planned and unpaid").assertCountEquals(0)
        compose.onAllNodesWithText(total).assertCountEquals(0)
        fun listed(text: String) = compose.waitUntil(15_000) { runCatching { list().performScrollToNode(hasText(text)) }.isSuccess }

        listed("Showing 75 records")
        listed("Show 75 more")
        compose.onNodeWithText("Show 75 more").performClick()

        // 81 would mean the second page dropped the Overdue filter and let the plan that is not due in.
        listed("Showing 80 records")
        compose.onAllNodesWithText("Show 75 more").assertCountEquals(0)
        listed("planned and unpaid")
        assertTrue("The headline is not the sum of all $plans plans", compose.onAllNodesWithText(total).fetchSemanticsNodes().isNotEmpty())
        list().performScrollToIndex(0)
        compose.onNodeWithContentDescription("Remove filter: Overdue planned payments").assertExists()
    }

    @Test fun theCashBookKeepsARunningTotalAndSaysWhereEachPaymentWent() {
        seed {
            saveVendor(VendorInfo("steel", project, "Sri Balaji Steel"))
            saveVendor(VendorInfo("ramesh", project, "Ramesh Cement"))
            saveExpense(ExpenseInput(id = "cement", projectId = project, description = "Foundation cement", amountPaise = 13_440_000, date = "2026-09-15", vendorId = "ramesh"))
            saveExpense(ExpenseInput(id = "rods", projectId = project, description = "Steel rods", amountPaise = 9_000_000, date = "2026-12-01", vendorId = "steel"))
            savePayment(PaymentInput(id = "paid", projectId = project, amountPaise = 13_440_000, date = "2026-09-15", vendorId = "ramesh",
                allocations = listOf(PaymentAllocationInput("cement", 13_440_000))))
            savePayment(PaymentInput(id = "binding", projectId = project, amountPaise = 700_000, date = "2026-12-10", reference = "Binding wire"))
            savePayment(PaymentInput(id = "advance", projectId = project, amountPaise = 5_000_000, date = "2026-12-15", vendorId = "steel",
                allocations = listOf(PaymentAllocationInput("rods", 2_000_000))))
            refundPayment("advance", 1_000_000, "Returned by Balaji", "2026-12-16")
        }
        start { compose.setContent { BuildLedgerApp(repository, actions, preferences.preferences.store) } }
        openLedger()
        view("Cash")
        await("Money paid out, less refunds")
        fun line(vararg words: String) = compose.onNode(words.drop(1).fold(hasText(words[0])) { found, word -> found and hasText(word) })
        fun awaitLine(vararg words: String) = compose.waitUntil(15_000) { runCatching { line(*words).assertExists() }.isSuccess }
        // 13,440,000, then 14,140,000, then 19,140,000, then 18,140,000 after the refund.
        awaitLine("Sri Balaji Steel", "Refund, Returned by Balaji", Money.format(-1_000_000), Money.format(18_140_000))
        awaitLine("Sri Balaji Steel", "On Steel rods, ${Money.format(3_000_000)} not on a bill", Money.format(5_000_000), Money.format(19_140_000))
        awaitLine("No supplier", "Advance, not on a bill, Binding wire", Money.format(700_000), Money.format(14_140_000))
        awaitLine("Ramesh Cement", "On Foundation cement", Money.format(13_440_000))
        compose.onNode(hasContentDescription("Total so far ${Money.format(18_140_000)}")).assertExists()
        // The headline is the newest line's total, so the figure is there twice.
        compose.onAllNodesWithText(Money.format(18_140_000)).assertCountEquals(2)

        compose.onNode(hasText("Not on a bill") and isSelectable()).performClick()
        await("Paid, not on a bill")
        compose.onAllNodesWithText(Money.format(3_700_000)).assertCountEquals(2)
        line("Sri Balaji Steel", Money.format(3_000_000)).assertExists()
        compose.onAllNodesWithText("Ramesh Cement", substring = true).assertCountEquals(0)

        compose.onNode(hasText("Refunds") and isSelectable()).performClick()
        await("Refunds and reversals")
        compose.onAllNodesWithText("Binding wire", substring = true).assertCountEquals(0)

        compose.onNode(hasText("Supplier") and isSelectable()).performScrollTo().performClick()
        compose.onAllNodesWithText("Ramesh Cement").onLast().performClick()
        awaitLine("Ramesh Cement", "On Foundation cement", Money.format(13_440_000))
        compose.onAllNodesWithText("Returned by Balaji", substring = true).assertCountEquals(0)

        list().performScrollToNode(hasText("Apply an advance to a bill"))
        compose.onNodeWithText("Apply an advance to a bill").performClick()
        await("Use an advance on a bill")
    }
}
