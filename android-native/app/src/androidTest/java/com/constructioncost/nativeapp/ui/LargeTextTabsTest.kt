package com.constructioncost.nativeapp.ui

import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.constructioncost.nativeapp.data.repository.LedgerRepository
import com.constructioncost.nativeapp.domain.*
import com.constructioncost.nativeapp.platform.UiActions
import com.constructioncost.nativeapp.platform.files.AttachmentStore
import com.constructioncost.nativeapp.platform.files.DocumentPolicy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.junit.runners.model.Statement
import java.io.File

/** Every main screen with the phone's own text size, not one forced inside the test. */
@RunWith(AndroidJUnit4::class)
class LargeTextTabsTest {
    private val project = "default-project"
    private lateinit var repository: LedgerRepository
    private var file: File? = null

    private var name = ""
    /** Sets the system text size (and a tablet screen) before the activity starts, and always puts the old ones back. */
    @get:Rule(order = 0) val screen = TestRule { base, description -> object : Statement() {
        override fun evaluate() {
            name = description.methodName
            val scale = if (name.endsWith("Twice")) 2f else 1f
            val old = shell("settings get system font_scale").trim()
            val app = InstrumentationRegistry.getInstrumentation().targetContext
            fun now() = app.resources.configuration.let { listOf(it.fontScale, it.screenWidthDp, it.screenHeightDp, it.densityDpi) }
            fun reach(what: String, done: () -> Boolean) {
                val until = SystemClock.elapsedRealtime() + 20_000
                while (!done()) {
                    check(SystemClock.elapsedRealtime() < until) { what }
                    Thread.sleep(100)
                }
            }
            val before = now()
            try {
                if (name.startsWith("tablet")) { shell("wm size 2560x1600"); shell("wm density 320") }
                shell("settings put system font_scale $scale")
                reach("The system text size did not change to $scale") { app.resources.configuration.fontScale == scale }
                Thread.sleep(1500)
                base.evaluate()
            } finally {
                if (old == "null") shell("settings delete system font_scale") else shell("settings put system font_scale $old")
                if (name.startsWith("tablet")) { shell("wm size reset"); shell("wm density reset") }
                // The next test must not start on this one's text or screen size.
                reach("The old text and screen size did not come back") { now() == before }
            }
        }
    } }
    @get:Rule(order = 1) val preferences = TestPreferencesRule()
    @get:Rule(order = 2) val cleanup = object : ExternalResource() {
        override fun after() { if (::repository.isInitialized) repository.close(); file?.delete() }
    }
    @get:Rule(order = 3) val compose = createComposeRule()
    private val actions = UiActions(importDocument = {}, viewDocument = {}, shareDocument = {}, exportDocument = {}, renameDocument = { _, _ -> },
        newRevision = {}, deleteDocument = {}, createBackup = {}, restoreBackup = {}, importLegacy = {}, exportCsv = {}, exportPdf = {}, notifyMessage = {}, setReminders = {})

    private fun shell(command: String) =
        ParcelFileDescriptor.AutoCloseInputStream(InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command))
            .use { it.readBytes().decodeToString() }

    /** A line in the run log. */
    private fun say(text: String) = InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply { putString("stream", "\n$text\n") })

    private fun await(matcher: SemanticsMatcher) = try {
        compose.waitUntil(15_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
    } catch (late: ComposeTimeoutException) {
        say(compose.onAllNodes(isRoot()).printToString(Int.MAX_VALUE))
        throw AssertionError("Never appeared: ${matcher.description}", late)
    }
    private fun tab(name: String) = compose.onNode(hasText(name) and hasAnyAncestor(hasTestTag("nav"))).assertIsDisplayed().performClick()
    private fun row(text: String) = hasText(text, substring = true) and hasClickAction()
    private val list = hasScrollToNodeAction() and !hasAnyAncestor(isDialog())
    private val record = hasScrollToNodeAction() and hasAnyAncestor(isDialog())
    private fun reach(matcher: SemanticsMatcher, inside: SemanticsMatcher = list) {
        // A list is not there, or not full, until it has been read; a line below the fold exists only once scrolled to.
        compose.waitUntil("${matcher.description} in a list", 15_000) { runCatching { compose.onNode(inside).performScrollToNode(matcher) }.isSuccess }
        compose.onAllNodes(matcher).onFirst().assertIsDisplayed()
    }

    private fun walk() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        repository = LedgerRepository.inMemory(context)
        val store = AttachmentStore(context, repository)
        runBlocking {
            repository.ensureDefaultProject()
            repository.saveProject(repository.projects.first().single().copy(name = "Riverside house", budgetPaise = 250_000_000))
            repository.saveVendor(VendorInfo("steel", project, "Sri Balaji Steel", "Delivers on Mondays"))
            repository.saveExpense(ExpenseInput(id = "b1", projectId = project, description = "TMT steel, 6.2 tonnes", amountPaise = 42_780_050,
                date = "2026-10-15", vendorId = "steel", paidPaise = 30_000_000))
            repository.saveExpense(ExpenseInput(id = "b2", projectId = project, description = "Foundation cement", amountPaise = 13_440_000, date = "2026-09-15"))
            repository.saveInstalment(InstalmentInput(id = "plan", projectId = project, title = "Masonry work 1", amountPaise = 7_500_000, dueDate = "2026-12-18"))
            val document = DocumentPolicy.safeFile(store.root, "large-text-tabs.pdf")
            file = document
            document.writeText("%PDF-1.4\nlarge text\n")
            repository.insertAttachment(AttachmentInfo("f1", project, "Steel bill from Sri Balaji.pdf", "application/pdf", document.length(),
                DocumentPolicy.sha256(document), document.name, System.currentTimeMillis(), category = "Bills and proof", work = "Ground floor slab"))
        }
        compose.setContent { BuildLedgerApp(repository, actions, preferences.preferences.store) }
        await(hasTestTag("today"))

        val tapped = SystemClock.elapsedRealtime()
        tab("Ledger")
        await(hasTestTag("books"))
        say("$name: Ledger appeared ${SystemClock.elapsedRealtime() - tapped} ms after the tap")
        compose.onNodeWithTag("books").assertIsDisplayed()
        reach(row("TMT steel"))

        compose.onNode(row("TMT steel")).performClick()
        await(hasContentDescription("Close"))
        reach(hasText("Edit bill"), record)
        compose.onNodeWithText("Record payment of", substring = true).assertIsDisplayed()
        reach(hasText("Delete bill"), record)
        Espresso.pressBack()

        tab("Suppliers")
        await(hasTestTag("suppliers"))
        reach(row("Sri Balaji Steel"))
        reach(hasText("Add a supplier"))

        tab("Files")
        await(hasTestTag("files"))
        compose.onNodeWithContentDescription("Add files").assertIsDisplayed()
        reach(row("Steel bill"))

        compose.onNodeWithContentDescription("Project settings").assertIsDisplayed().performClick()
        await(hasText("Name and budget"))
        reach(hasText("Backup and restore"), record)
        Espresso.pressBack()
        compose.waitUntil(15_000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }

        compose.onNode(hasContentDescription("Add Entry") and hasClickAction()).assertIsDisplayed().performClick()
        await(hasText("Bought materials"))
        reach(row("Work log"))
    }

    /** The buttons of the delete box stay on screen whatever the box has to say. */
    @Test fun deletingAProjectAtTwice() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        repository = LedgerRepository.inMemory(context)
        runBlocking {
            repository.ensureDefaultProject()
            repository.saveProject(repository.projects.first().single().copy(name = "Riverside house with a second floor, a garage behind the old well and a store room for the masons"))
        }
        compose.setContent { BuildLedgerApp(repository, actions, preferences.preferences.store) }
        await(hasTestTag("today"))
        compose.onNode(hasContentDescription("Select project", substring = true)).performClick()
        await(hasText("Manage projects"))
        compose.onNodeWithText("Manage projects").performScrollTo().performClick()
        await(hasText("Search projects"))
        reach(hasText("Delete"))
        compose.onNodeWithText("Delete").performClick()
        await(hasText("Delete project permanently?"))
        compose.onNodeWithText("Cancel").assertIsDisplayed()
        compose.onNodeWithText("Delete Permanently").assertIsDisplayed().assertIsNotEnabled()
        compose.onNode(hasText("Confirmation") and hasSetTextAction()).performScrollTo().assertIsDisplayed().performTextInput("Yes")
        Espresso.closeSoftKeyboard()
        compose.onNodeWithText("Delete Permanently").assertIsDisplayed().assertIsEnabled()
    }

    @Test fun phoneAtNormal() = walk()
    @Test fun phoneAtTwice() = walk()
    @Test fun tabletAtTwice() = walk()
}
