package com.constructioncost.nativeapp.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.constructioncost.nativeapp.data.repository.LedgerRepository
import com.constructioncost.nativeapp.domain.*
import com.constructioncost.nativeapp.platform.CatalogSeeder
import com.constructioncost.nativeapp.platform.UiActions
import com.constructioncost.nativeapp.platform.files.AttachmentStore
import com.constructioncost.nativeapp.platform.files.DocumentPolicy
import com.constructioncost.nativeapp.platform.files.previewImage
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDate

@RunWith(AndroidJUnit4::class)
class DashboardTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val project = "default-project"
    private val originals = mutableListOf<File>()
    private lateinit var repository: LedgerRepository
    @get:Rule(order = 0) val preferences = TestPreferencesRule()
    @get:Rule(order = 1) val cleanup = object : ExternalResource() {
        override fun after() { originals.forEach { it.delete() }; if (::repository.isInitialized) repository.close() }
    }
    @get:Rule(order = 2) val compose = createComposeRule()
    private val actions = UiActions(importDocument = {}, viewDocument = {}, shareDocument = {}, exportDocument = {}, renameDocument = { _, _ -> },
        newRevision = {}, deleteDocument = {}, createBackup = {}, restoreBackup = {}, importLegacy = {}, exportCsv = {}, exportPdf = {}, notifyMessage = {}, setReminders = {})

    private suspend fun photo(name: String, background: Int) {
        val store = AttachmentStore(context, repository)
        val file = DocumentPolicy.safeFile(store.root, "${newId()}.bin").also { originals += it }
        val bitmap = Bitmap.createBitmap(1600, 1200, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).apply { drawColor(background); drawRect(500f, 450f, 1100f, 1200f, Paint().apply { color = Color.DKGRAY }) }
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        bitmap.recycle()
        repository.insertAttachment(AttachmentInfo(newId(), project, name, "image/jpeg", file.length(), DocumentPolicy.sha256(file), file.name, System.currentTimeMillis()))
    }

    private fun start(budgetPaise: Long = 250_000_000, fontScale: Float? = null) {
        repository = LedgerRepository.inMemory(context)
        val today = LocalDate.now()
        runBlocking {
            repository.ensureDefaultProject()
            CatalogSeeder(context, repository).seed(project)
            repository.saveProject(repository.projects.first().single().copy(name = "Riverside house", budgetPaise = budgetPaise))
            repository.saveVendor(VendorInfo("ramesh", project, "Ramesh Cement Traders"))
            repository.saveVendor(VendorInfo("steel", project, "Sri Balaji Steel"))
            val heads = repository.classifications(project).first().filter { it.kind == "COST_HEAD" }
            fun bill(id: String, text: String, paise: Long, monthsAgo: Long, vendor: String?, head: Int?, paid: Long = 0) = ExpenseInput(id = id, projectId = project,
                description = text, amountPaise = paise, date = today.minusMonths(monthsAgo).toString(), vendorId = vendor, paidPaise = paid,
                classifications = head?.let { listOf(ClassificationPart(heads[it].id, "COST", paise)) }.orEmpty())
            listOf(bill("b1", "Soil testing and site survey", 4_500_000, 4, null, 0, 4_500_000), bill("b2", "Foundation cement, 320 bags", 13_440_000, 3, "ramesh", 2, 13_440_000),
                bill("b3", "TMT steel, 6.2 tonnes", 42_780_050, 2, "steel", 3, 30_000_000), bill("b4", "Bricks and river sand", 18_250_000, 1, "ramesh", 4, 8_250_000),
                bill("b5", "Slab shuttering labour", 9_600_000, 0, null, null)).forEach { repository.saveExpense(it) }
            repository.savePayment(PaymentInput(id = "advance", projectId = project, amountPaise = 5_000_000, date = today.toString(), vendorId = "steel", reference = "Advance to steel supplier"))
            listOf(Triple("late", "Contractor milestone 2", today.minusDays(4)), Triple("soon", "Electrician first instalment", today.plusDays(3)),
                Triple("later", "Window frames balance", today.plusDays(21))).forEach { (id, title, due) ->
                repository.saveInstalment(InstalmentInput(id = id, projectId = project, title = title, amountPaise = 7_500_000, dueDate = due.toString())) }
            repository.saveNote(ActivityNote("note", project, "Slab curing started", today.toString(), "Water twice a day"))
            photo("Slab reinforcement.jpg", Color.rgb(196, 140, 92))
            photo("North wall brickwork.jpg", Color.rgb(120, 160, 190))
        }
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale ?: density.fontScale)) {
                BuildLedgerApp(repository, actions, preferences.preferences.store)
            }
        }
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("today").fetchSemanticsNodes().isNotEmpty() }
    }

    private fun list() = compose.onNode(hasScrollToNodeAction())
    private fun awaitDescription(value: String) = compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription(value).fetchSemanticsNodes().isNotEmpty() }
    private fun awaitText(value: String) = compose.waitUntil(10_000) { compose.onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty() }
    private fun screenshot(name: String) {
        compose.waitForIdle()
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: error("Screenshot unavailable")
        try { File(context.cacheDir, "dashboard-$name.png").outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) } } finally { bitmap.recycle() }
    }

    private fun awaitNode(matcher: SemanticsMatcher) = compose.waitUntil(10_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
    private val inFigures = hasAnyAncestor(hasTestTag("figures"))
    private fun awaitFigures(title: String, paise: Long) = awaitNode(hasText(title) and hasText(Money.format(paise)) and inFigures)
    private fun closeFigures() {
        compose.onNodeWithContentDescription("Close list").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("figures").fetchSemanticsNodes().isEmpty() }
    }
    // Screens reuse some of these words on their chips, so each is looked for in its own bar.
    private fun tab(name: String) = compose.onNode(hasText(name) and hasAnyAncestor(hasTestTag("nav"))).performClick()
    private fun view(name: String) = compose.onNode(hasText(name) and hasAnyAncestor(hasTestTag("books"))).performClick()
    private val inSheet = hasAnyAncestor(hasTestTag("filters"))
    private fun openFilters() {
        // A view switch can still show "Loading saved records"; the Filters button only exists once the content has loaded.
        val filters = hasContentDescription("Filters", substring = true)
        awaitNode(filters)
        compose.onNode(filters).performClick()
        awaitText("Filter activity")
    }
    private fun showResults() = compose.onNodeWithText("Show results").performScrollTo().performClick()
    private fun openGroups() {
        tab("Ledger")
        awaitText("Group by")
        compose.onNodeWithText("Group by").performClick()
        awaitDescription("Sort by: Highest cost")
    }
    private fun home() {
        tab("Today")
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("today").fetchSemanticsNodes().isNotEmpty() }
    }
    private fun scrollTo(text: String) = list().performScrollToNode(hasText(text))

    @Test fun homeLeadsWithTheNextStepAndShowsTheExactBudgetPosition() {
        start()
        compose.onNodeWithText("Two things need you today").assertIsDisplayed()
        compose.onNodeWithText("Also: ${Money.format(9_600_000)} has no cost category").assertIsDisplayed()
        screenshot("home-1")
        // 88,570,050 of 250,000,000 paise, of which 56,190,000 is settled on bills.
        scrollTo("Cash out")
        compose.onNode(hasText("Bills") and hasText(Money.format(88_570_050))).assertExists()
        compose.onNode(hasText("Settled") and hasText(Money.format(56_190_000))).assertExists()
        compose.onNode(hasText("Unpaid") and hasText(Money.format(32_380_050))).assertExists()
        compose.onNodeWithText("${Money.format(5_000_000)} paid, not on a bill").assertExists()
        compose.onNode(hasText("Cash out") and hasText(Money.format(61_190_000))).assertExists()
        compose.onNodeWithText("${Money.format(161_429_950)} left").assertExists()
        compose.onNodeWithText("35% of ${Money.format(250_000_000)}").assertExists()
        screenshot("home-2")
        scrollTo("Open plans")
        compose.onNodeWithText("${Money.format(15_000_000)} due in 30 days").assertExists()
        compose.onNodeWithContentDescription("Late now: ${Money.format(7_500_000)}").assertExists()
        screenshot("home-3")
        scrollTo("You owe most")
        awaitNode(hasText("Sri Balaji Steel") and hasText("1 unpaid bill") and hasText(Money.format(12_780_050)))
        awaitNode(hasText("Ramesh Cement Traders") and hasText("1 unpaid bill") and hasText(Money.format(10_000_000)))
        scrollTo("Last entered")
        awaitText("Slab curing started")
        compose.onNodeWithText("Window frames balance").assertExists()
        screenshot("home-4")
        // The month chart and running total live under Bills, grouped.
        openGroups()
        scrollTo("By month")
        compose.onNodeWithText("${Money.format(8_650_000)} less than", substring = true).performScrollTo()
        screenshot("explore-month")
        scrollTo("Running total")
        compose.onNodeWithText("Running total").performScrollTo().performClick()
        awaitText("Cost over time")
        screenshot("explore-running-total")
        tab("Files")
        awaitText("North wall brickwork.jpg")
    }

    @Test fun everyFigureOpensAListThatAddsUpToIt() {
        start()
        val today = LocalDate.now().toString()
        runBlocking {
            // Part of the advance goes onto the unpaid labour bill, then some of that comes back as a refund.
            repository.allocateAdvance("advance", "b5", 2_000_000, "apply-part")
            repository.refundPayment("advance", 1_000_000, "Returned by Balaji", today)
        }
        // Cash is 61,190,000 less the refund; settled is 56,190,000 + 2,000,000 - 1,000,000; the rest of the advance is on no bill.
        scrollTo("Cash out")
        awaitNode(hasText("Cash out") and hasText(Money.format(60_190_000)))
        compose.onNode(hasText("Cash out") and hasText(Money.format(60_190_000))).performClick()
        awaitFigures("Cash out", 60_190_000)
        compose.onNodeWithTag("figures").performScrollToNode(hasText("Returned by Balaji", substring = true))
        compose.onNode(hasText(Money.format(-1_000_000)) and inFigures).assertExists()
        screenshot("figure-cash")
        closeFigures()

        compose.onNodeWithText("${Money.format(3_000_000)} paid, not on a bill").performClick()
        awaitFigures("Paid, not on a bill", 3_000_000)
        compose.onNodeWithText("Apply an advance to a bill").assertExists()
        screenshot("figure-free")
        closeFigures()

        scrollTo("Open plans")
        compose.onNodeWithText("${Money.format(15_000_000)} due in 30 days").performClick()
        awaitFigures("Due in 30 days", 15_000_000)
        compose.onNode(hasText("Electrician first instalment") and inFigures).assertExists()
        compose.onNode(hasText("Contractor milestone 2") and inFigures).assertDoesNotExist()
        closeFigures()
        compose.onNodeWithContentDescription("Late now: ${Money.format(7_500_000)}").performClick()
        awaitFigures("Late now", 7_500_000)
        compose.onNode(hasText("Contractor milestone 2") and inFigures).assertExists()
        closeFigures()

        scrollTo("Cash out")
        compose.onNode(hasText("Unpaid") and hasText(Money.format(31_380_050))).performClick()
        awaitText("still to pay")
        compose.onNodeWithText(Money.format(31_380_050)).assertIsDisplayed()
        home()
        scrollTo("Cash out")
        // Settled lists the paid part of each bill: 1,000,000 of the 9,600,000 labour bill is left after the refund.
        compose.onNode(hasText("Settled") and hasText(Money.format(57_190_000))).performClick()
        awaitFigures("Settled", 57_190_000)
        compose.onNodeWithTag("figures").performScrollToNode(hasText("Slab shuttering labour"))
        compose.onNode(hasText("Slab shuttering labour") and hasText("of a ${Money.format(9_600_000)} bill") and
            hasText(Money.format(1_000_000)) and inFigures).assertExists()
        screenshot("figure-settled")
        closeFigures()
        compose.onNode(hasText("Bills") and hasText(Money.format(88_570_050))).performClick()
        awaitText("${Money.format(57_190_000)} settled")
        compose.onNodeWithText(Money.format(88_570_050)).assertIsDisplayed()
        compose.onNodeWithText("${Money.format(31_380_050)} unpaid").assertExists()
        compose.onNodeWithText("5 bills").assertExists()
        home()
        scrollTo("You owe most")
        compose.onNode(hasText("Sri Balaji Steel") and hasText("1 unpaid bill")).performClick()
        awaitText("still to pay")
        compose.onNodeWithText(Money.format(12_780_050)).assertIsDisplayed()
        home()
        scrollTo("Also: ${Money.format(9_600_000)} has no cost category")
        compose.onNodeWithText("Also: ${Money.format(9_600_000)} has no cost category").performClick()
        // Only the labour bill: 9,600,000 with 1,000,000 of the advance left on it.
        awaitText("${Money.format(8_600_000)} unpaid")
        compose.onNodeWithText("1 bill").assertExists()
        compose.onNode(hasText("No category") and isSelectable()).assertIsSelected()
        home()

        // The newest money records say where they stand.
        runBlocking {
            repository.savePayment(PaymentInput(id = "late-advance", projectId = project, amountPaise = 700_000, date = today, vendorId = "steel", reference = "Advance for binding wire"))
            repository.saveExpense(ExpenseInput(id = "late-bill", projectId = project, description = "Sand, one load", amountPaise = 800_000, date = today))
        }
        // A batch of site photos after them must not push the entries off the card.
        runBlocking { repeat(21) { photo("Site $it.jpg", Color.GRAY) } }
        scrollTo("Last entered")
        awaitNode(hasText("Advance for binding wire") and hasText("Sri Balaji Steel") and hasText("Not on a bill") and hasContentDescription("Payment"))
        awaitNode(hasText("Sand, one load") and hasText("Bill, no supplier") and hasText("Unpaid"))
        scrollTo("Sand, one load")
        compose.onNode(hasText("Sand, one load") and hasText("Unpaid")).assertIsDisplayed()
        screenshot("home-entered")
    }

    @Test fun atVeryLargeTextTheFiguresStackAndStillOpenTheirLists() {
        start(fontScale = 2f)
        screenshot("large-1")
        scrollTo("Cash out")
        compose.onNode(hasText("Paid, not on a bill") and hasText(Money.format(5_000_000))).assertExists()
        scrollTo("Open plans")
        // Six pegs cannot stay readable side by side, so each bucket with money in it is a row.
        compose.onNode(hasText("Late now") and hasText(Money.format(7_500_000))).performScrollTo().performClick()
        awaitFigures("Late now", 7_500_000)
        screenshot("large-2")
        closeFigures()
        screenshot("large-3")
    }

    @Test fun aNewProjectOffersThreeWaysInAndAnEmptyPicture() {
        repository = LedgerRepository.inMemory(context)
        runBlocking { repository.ensureDefaultProject() }
        compose.setContent { BuildLedgerApp(repository, actions, preferences.preferences.store) }
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("today").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Start with your first bill").assertIsDisplayed()
        compose.onNodeWithText("Bills you have paid").assertExists()
        compose.onNodeWithText("Planned, not paid yet").assertDoesNotExist()
        scrollTo("Set a budget")
        screenshot("home-empty")
        scrollTo("Add a bill")
        compose.onNodeWithText("Add a bill").performClick()
        awaitText("What did you buy?")
        // A form has no bottom bar and no project bar; Back returns to Today.
        fun back() {
            compose.onAllNodesWithTag("nav").assertCountEquals(0)
            compose.onNode(hasContentDescription("Select project", substring = true)).assertDoesNotExist()
            compose.onNodeWithContentDescription("Back").performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithTag("today").fetchSemanticsNodes().isNotEmpty() }
        }
        back()
        compose.onNodeWithText("Paid someone").performClick()
        awaitText("What is this payment for?")
        back()
        compose.onNodeWithText("Plan a payment").performClick()
        awaitText("When is it due?")
        back()
        compose.onNodeWithText("Start with your first bill").assertIsDisplayed()
        assertEquals(0, runBlocking { repository.summary(project).first().billCount })
    }

    @Test fun aReversedFirstPaymentStillHasItsCashList() {
        repository = LedgerRepository.inMemory(context)
        val today = LocalDate.now().toString()
        runBlocking {
            repository.ensureDefaultProject()
            repository.savePayment(PaymentInput(id = "wrong", projectId = project, amountPaise = 100_000, date = today))
            repository.reversePayment("wrong", "Entered twice", today)
        }
        compose.setContent { BuildLedgerApp(repository, actions, preferences.preferences.store) }
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("today").fetchSemanticsNodes().isNotEmpty() }
        awaitNode(hasText("Cash out") and hasText(Money.format(0)) and hasClickAction())
        compose.onNodeWithText("Start with your first bill").assertDoesNotExist()
        scrollTo("Cash out")
        compose.onNode(hasText("Cash out") and hasText(Money.format(0))).performClick()
        awaitFigures("Cash out", 0)
        compose.onNode(hasText("Reversal, Entered twice") and hasText(Money.format(-100_000)) and inFigures).assertExists()
    }

    @Test fun recordThePaymentOpensAPaymentFilledInForTheOverduePlan() {
        start()
        compose.onNodeWithText("Record the payment").performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(hasText("How much did you pay?") and hasText("75,000")).fetchSemanticsNodes().isNotEmpty() }
        assertEquals("Opening the form must not record money", 61_190_000L, runBlocking { repository.summary(project).first().paidPaise })
        screenshot("payment-form")
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithContentDescription("Add Entry").performClick()
        awaitText("What happened?")
        screenshot("add")
    }

    @Test fun overspentBudgetIsStatedInWords() {
        start(budgetPaise = 80_000_000)
        compose.onNodeWithText("Three things need you today").assertIsDisplayed()
        compose.onNodeWithText("Also: ${Money.format(8_570_050)} over budget").assertExists()
        scrollTo("Cash out")
        compose.onNodeWithText("${Money.format(8_570_050)} over").assertExists()
        compose.onNodeWithText("111% of ${Money.format(80_000_000)}").assertExists()
        screenshot("home-over")
    }

    @Test fun ledgerShowsAndRemovesEveryActiveFilter() {
        start()
        tab("Ledger")
        awaitText("5 bills")
        view("All")
        awaitText("Entered today")
        compose.onNodeWithText("Entered today").assert(SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.Heading))
        compose.onNodeWithText("Saved bill").assertDoesNotExist()
        screenshot("activity-all")

        view("Bills")
        compose.onNode(hasText("Unpaid") and isSelectable()).performClick()
        awaitText("still to pay")
        compose.onNodeWithText(Money.format(32_380_050)).assertIsDisplayed()
        awaitText("${Money.format(12_780_050)} due")
        screenshot("activity-unpaid")

        view("Plans")
        awaitText(Money.format(22_500_000))
        compose.onNodeWithText("Promised, not paid. Not part of cost or cash.").assertIsDisplayed()
        scrollTo("Overdue")
        scrollTo("Due in 30 days")
        screenshot("plans")
        list().performScrollToIndex(0)

        view("All")
        openFilters()
        compose.onNodeWithText("Unclassified bills").performScrollTo().performClick()
        compose.onNodeWithText("This year").performScrollTo().performClick()
        compose.waitForIdle()
        screenshot("activity-filters")
        showResults()
        // Status, both dates, and the bill type that the status implies.
        awaitDescription("Filters, 4 active")
        compose.onNodeWithContentDescription("Remove filter: Unclassified bills").assertIsDisplayed()
        compose.onNodeWithContentDescription("Filter activities: Bills and purchases").assertIsDisplayed()
        screenshot("activity-filtered")
        // Payments carry no bill status, so choosing them drops it and keeps the dates.
        openFilters()
        compose.onNode(hasText("Payments") and isSelectable()).performScrollTo().performClick()
        showResults()
        awaitDescription("Filter activities: Payments")
        awaitDescription("Filters, 3 active")
        awaitText("paid, less refunds")
        compose.onNodeWithContentDescription("Remove filter: Unclassified bills").assertDoesNotExist()
        compose.onNodeWithText("Clear filters").performClick()
        awaitDescription("Filters")
        // Planned payments alone read by due date.
        openFilters()
        compose.onNode(hasText("Plans") and isSelectable() and inSheet).performScrollTo().performClick()
        showResults()
        awaitDescription("Filter activities: Planned payments")
        awaitText("Due next")
        compose.onNode(hasText("planned and unpaid")).assertExists()
        compose.onNode(hasText(Money.format(22_500_000))).assertExists()
        // The late plan says so on its own line too, so look for the group's heading.
        compose.onNode(hasText("Overdue") and SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.Heading)).assertIsDisplayed()
        tab("Files")
        awaitNode(hasTestTag("files"))
        screenshot("files")
    }

    @Test fun changeLogStaysReachableFromTheAllView() {
        start()
        tab("Ledger")
        view("All")
        awaitText("Entered today")
        compose.onNode(hasText("Changes") and isSelectable()).performClick()
        compose.waitUntil(10_000) { runCatching { list().performScrollToNode(hasText("Saved bill")) }.isSuccess }
        compose.onAllNodesWithText("Saved bill").onFirst().performClick()
        awaitText("Change log")
    }

    @Test fun sharedStyleKeepsSecondaryScreensReachable() {
        start()
        list().performScrollToNode(hasText("Open plans"))
        compose.onNodeWithText("Open plans").performScrollTo().performClick()
        awaitText("Promised, not paid. Not part of cost or cash.")
        screenshot("schedules")
        compose.onNode(hasText("Month") and hasAnyAncestor(hasTestTag("plans"))).performClick()
        awaitText("Plan on this day")
        screenshot("calendar")
        compose.onNodeWithContentDescription("Project settings").performClick()
        awaitText("Name and budget")
        screenshot("settings")
        compose.onNodeWithContentDescription("Close").performClick()
        tab("Ledger")
        view("Bills")
        compose.onNode(hasText("Unpaid") and isSelectable()).performClick()
        awaitText("TMT steel, 6.2 tonnes")
        compose.onNodeWithText("TMT steel, 6.2 tonnes").performClick()
        awaitText("Bill details")
        screenshot("bill")
    }

    @Test fun searchGroupsResultsAndBreadcrumbReturnsToTheTop() {
        start()
        compose.onNodeWithContentDescription("Search everything").performClick()
        awaitDescription("Search this project")
        screenshot("search-1")
        compose.onNodeWithContentDescription("Search this project").performTextInput("cement")
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Bills · 2").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Bills · 2").performScrollTo().performClick()
        awaitText("2 matches for “cement”")
        list().performScrollToNode(hasText("Foundation cement, 320 bags"))
        screenshot("search-results")
        compose.onNodeWithContentDescription("Search this project").performImeAction()
        compose.onNodeWithContentDescription("Clear search").performClick()
        awaitText("cement")
        openGroups()
        list().performScrollToNode(hasText("cost heads with no bills", substring = true))
        compose.onNodeWithText("cost heads with no bills", substring = true).performScrollTo().performClick()
        list().performScrollToNode(hasText("Plumbing and Sanitary"))
        compose.onNodeWithText("Plumbing and Sanitary").performScrollTo().performClick()
        awaitText("‹ Back to previous level")
        screenshot("groups-level")
        compose.onNodeWithText("All cost heads").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("‹ Back to previous level").fetchSemanticsNodes().isEmpty() }
        // A recent search outlives leaving the search screen.
        compose.onNodeWithContentDescription("Search everything").performClick()
        awaitText("cement")
        compose.onNodeWithText("cement").performClick()
        // Run again from the chip: the same two bills are found.
        awaitText("Bills · 2")
        // A tap on the tab the search was opened from closes it instead of bringing it straight back.
        tab("Ledger")
        awaitText("Recorded bills only. Cash and plans are not in this total.")
        compose.onNodeWithContentDescription("Search this project").assertDoesNotExist()
    }

    @Test fun thumbnailsDecodeNearTheirDisplaySize() {
        repository = LedgerRepository.inMemory(context)
        runBlocking { repository.ensureDefaultProject(); photo("Large photo.jpg", Color.GRAY) }
        val thumbnail = previewImage(originals.single(), 4L * 140 * 140)
        assertTrue("${thumbnail.width}x${thumbnail.height}", thumbnail.width.toLong() * thumbnail.height <= 4L * 140 * 140)
        assertTrue(minOf(thumbnail.width, thumbnail.height) >= 140)
        assertEquals(listOf("Large photo.jpg"), runBlocking { repository.photos(project, 6).first() }.map { it.name })
    }
}
