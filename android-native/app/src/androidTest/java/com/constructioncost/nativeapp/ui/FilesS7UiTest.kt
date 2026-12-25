package com.constructioncost.nativeapp.ui

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.constructioncost.nativeapp.data.repository.LedgerRepository
import com.constructioncost.nativeapp.domain.*
import com.constructioncost.nativeapp.platform.UiActions
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith

/** The Files grid and one file's page. No file is a photo, so no original has to exist on the device. */
@RunWith(AndroidJUnit4::class)
class FilesS7UiTest {
    private val project = "default-project"
    private lateinit var repository: LedgerRepository
    @get:Rule(order = 0) val preferences = TestPreferencesRule()
    @get:Rule(order = 1) val cleanup = object : ExternalResource() {
        override fun after() { if (::repository.isInitialized) repository.close() }
    }
    @get:Rule(order = 2) val compose = createComposeRule()
    private val photographed = mutableListOf<String>()
    private val opened = mutableListOf<String>()
    private val deletions = mutableListOf<String>()
    private val actions = UiActions(importDocument = {}, viewDocument = { opened += it.id }, shareDocument = {}, exportDocument = {}, renameDocument = { _, _ -> },
        newRevision = {}, deleteDocument = { deletions += it.id }, createBackup = {}, restoreBackup = {}, importLegacy = {}, exportCsv = {}, exportPdf = {},
        notifyMessage = {}, setReminders = {})

    private fun await(matcher: SemanticsMatcher) = compose.waitUntil(15_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
    private fun list() = compose.onNode(hasScrollToNodeAction() and !hasAnyAncestor(isDialog()))
    private fun page() = compose.onNode(hasScrollToNodeAction() and hasAnyAncestor(isDialog()))
    private val inPage = hasAnyAncestor(isDialog())

    private fun openFiles(withCamera: Boolean, actions: UiActions = this.actions) {
        repository = LedgerRepository.inMemory(InstrumentationRegistry.getInstrumentation().targetContext)
        runBlocking {
            repository.ensureDefaultProject()
            repository.saveVendor(VendorInfo("steel", project, "Sri Balaji Steel"))
            repository.saveExpense(ExpenseInput(id = "bill", projectId = project, description = "TMT steel", amountPaise = 42_780_050, date = "2026-10-15",
                vendorId = "steel", paidPaise = 30_000_000))
            fun file(id: String, name: String, category: String, parent: String? = null) = AttachmentInfo(id, project, name,
                "application/pdf", 1_800_000, "0".repeat(64), "$id.pdf", 1_760_000_000_000, parentId = parent, category = category)
            repository.insertAttachment(file("receipt", "Steel bill.pdf", "Bills and proof"))
            repository.insertAttachment(file("note", "Wall note.pdf", ""))
            repository.insertAttachment(file("plan", "Ground floor plan.pdf", "Architectural drawings"))
            repository.insertAttachment(file("plan2", "Ground floor plan R2.pdf", "Architectural drawings", parent = "plan"))
            repository.linkAttachment("receipt", expenseId = "bill")
        }
        val used = if (withCamera) actions.copy(capturePhoto = { photographed += it }) else actions
        compose.setContent { BuildLedgerApp(repository, used, preferences.preferences.store) }
        await(hasTestTag("today"))
        compose.onNode(hasText("Files") and hasAnyAncestor(hasTestTag("nav"))).performClick()
        await(hasTestTag("files"))
    }

    private fun showsOnGrid(name: String) = list().performScrollToNode(hasText(name))

    @Test fun badgesSayWhetherAFileIsLinkedAndTheCameraUsesTheExistingCapture() {
        openFiles(withCamera = true)
        compose.onNodeWithContentDescription("Take a photo").assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(listOf(project), photographed)

        showsOnGrid("Steel bill.pdf")
        compose.onNode(hasText("Steel bill.pdf") and hasContentDescription("Linked to 1 entry")).assertExists()
        compose.onNode(hasText("Wall note.pdf") and hasContentDescription("Not linked")).assertExists()
        // Drawings are a list under the grid, each saying how big its revision family is.
        showsOnGrid("Ground floor plan.pdf")
        compose.onNode(hasText("Ground floor plan.pdf") and hasText("PDF, 2 revisions")).assertExists()

        list().performScrollToNode(hasText("Not linked, 3"))
        compose.onNodeWithText("Not linked, 3").performClick()
        compose.onNodeWithText("3 of 4 files").assertExists()
        compose.onNodeWithText("Steel bill.pdf").assertDoesNotExist()
        compose.onNodeWithText("All").performClick()
        showsOnGrid("Steel bill.pdf")
    }

    @Test fun aFilesPageClosesOnceTheFileIsDeleted() {
        // The activity asks and deletes the original too; the page only sees the saved row go.
        openFiles(withCamera = false, actions.copy(deleteDocument = { file -> runBlocking { repository.deleteAttachmentMetadata(file.id) } }))
        showsOnGrid("Wall note.pdf")
        compose.onNodeWithText("Wall note.pdf").performClick()
        await(hasContentDescription("More actions") and inPage)
        compose.onNodeWithContentDescription("More actions").performClick()
        compose.onNodeWithText("Delete original").performClick()
        compose.waitUntil(15_000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
        assertEquals(listOf("plan", "plan2", "receipt"), runBlocking { repository.attachments(project).first() }.map { it.id }.sorted())
    }

    @Test fun aDeletedBillIsNotOfferedForAFile() {
        openFiles(withCamera = false)
        runBlocking {
            for (id in listOf("deleted", "entered-again")) repository.saveExpense(ExpenseInput(id = id, projectId = project, description = "Cement",
                amountPaise = 500_000, date = "2026-12-24", vendorId = "steel"))
            repository.deleteExpense("deleted", 0)
        }
        compose.onNodeWithContentDescription("Add files").performClick()
        compose.onNodeWithContentDescription("Related invoice (optional): None").performScrollTo().performClick()
        await(hasText("Sri Balaji Steel · Cement"))
        compose.onAllNodesWithText("Sri Balaji Steel · Cement").assertCountEquals(1)
        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithText("Cancel").performClick()

        showsOnGrid("Wall note.pdf")
        compose.onNodeWithText("Wall note.pdf").performClick()
        await(hasScrollToNodeAction() and inPage)
        page().performScrollToNode(hasText("Link to another entry"))
        compose.onNodeWithText("Link to another entry").performScrollTo().performClick()
        // The words typed must still narrow the list.
        compose.onNode(hasText("Search records") and hasSetTextAction()).performScrollTo().performTextInput("Cement")
        compose.onNodeWithContentDescription("Ledger entry: None").performScrollTo().performClick()
        val bill = hasText("Cement · 2026-12-24 · ${Money.format(500_000)}")
        // The search starts once typing has paused, so the other records leave the list a moment later.
        compose.waitUntil(15_000) { compose.onAllNodes(hasText("TMT steel", substring = true)).fetchSemanticsNodes().isEmpty() }
        await(bill)
        compose.onAllNodes(bill).assertCountEquals(1)
    }

    @Test fun aFilesPageShowsItsProofAndKeepsEveryActionReachable() {
        openFiles(withCamera = false)
        compose.onNodeWithContentDescription("Take a photo").assertDoesNotExist()
        showsOnGrid("Steel bill.pdf")
        compose.onNodeWithText("Steel bill.pdf").performClick()
        await(hasText("Open") and inPage)

        // The bill's recorded amount, not what is still to pay.
        page().performScrollToNode(hasText("Proof for"))
        await(hasText("TMT steel", substring = true) and inPage)
        compose.onNode(hasText(Money.format(42_780_050)) and inPage, useUnmergedTree = true).assertExists()
        compose.onNode(hasText("Open") and inPage).performClick()
        assertEquals(listOf("receipt"), opened)
        page().performScrollToNode(hasContentDescription("More actions"))
        compose.onNodeWithContentDescription("More actions").performClick()
        compose.onNodeWithText("Import new revision").assertExists()
        compose.onNodeWithText("Rename").assertExists()
        compose.onNodeWithText("Delete original").performClick()
        assertEquals(listOf("receipt"), deletions)

        page().performScrollToNode(hasText("Unlink"))
        compose.onNode(hasText("Unlink") and inPage).performClick()
        compose.onNodeWithText("Unlink document").performClick()
        await(hasText("Not linked to any entry yet.", substring = true))
        assertEquals(emptyList<Pair<String, String>>(), runBlocking { repository.attachmentLinks("receipt") })
        assertEquals(4, runBlocking { repository.attachments(project).first().size })
    }
}
