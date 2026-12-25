package com.constructioncost.nativeapp

import android.graphics.Bitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.constructioncost.nativeapp.domain.AttachmentInfo
import com.constructioncost.nativeapp.domain.ProjectInfo
import com.constructioncost.nativeapp.domain.newId
import com.constructioncost.nativeapp.platform.files.AttachmentStore
import com.constructioncost.nativeapp.platform.files.CameraCaptures
import com.constructioncost.nativeapp.platform.files.DocumentPolicy
import com.constructioncost.nativeapp.ui.LedgerViewModel
import com.constructioncost.nativeapp.ui.ledgerPreferences
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DocumentNavigationTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val repository get() = (context.applicationContext as ConstructionApplication).repository
    private val operations get() = (context.applicationContext as ConstructionApplication).operations
    private val projectKey = stringPreferencesKey("project")
    private var previousProject: String? = null
    private lateinit var attachment: AttachmentInfo
    private val store get() = AttachmentStore(context, repository)
    @get:Rule(order = 0) val fixture = object : ExternalResource() {
        override fun before() = runBlocking<Unit> {
            previousProject = context.ledgerPreferences.data.first()[projectKey]
            repository.ensureDefaultProject()
            context.ledgerPreferences.edit { it[projectKey] = "default-project" }
            val id = newId()
            val file = DocumentPolicy.safeFile(store.root, "$id.png")
            val image = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
            file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
            image.recycle()
            attachment = AttachmentInfo(id, "default-project", "Viewer fixture $id", "image/png", file.length(),
                DocumentPolicy.sha256(file), file.name, System.currentTimeMillis())
            repository.insertAttachment(attachment)
        }
        override fun after() = runBlocking<Unit> {
            if (::attachment.isInitialized) {
                repository.deleteAttachmentMetadata(attachment.id)
                store.fileFor(attachment).delete()
            }
            context.ledgerPreferences.edit { saved -> previousProject?.let { saved[projectKey] = it } ?: saved.remove(projectKey) }
        }
    }
    @get:Rule(order = 1) val compose = createAndroidComposeRule<MainActivity>()

    /** Files is one lazy list; the file is found once the saved records have loaded. */
    private fun showSavedDocument(name: String) = compose.waitUntil(10_000) {
        compose.onAllNodes(hasScrollToNodeAction()).fetchSemanticsNodes().size == 1 &&
            runCatching { compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(name)) }.isSuccess
    }

    private fun awaitFileOperation(timeoutMillis: Long = 10_000) {
        // Check the operation state before asking Espresso to idle an indeterminate progress dialog.
        compose.waitUntil(timeoutMillis) { !operations.state.value.busy }
    }

    @Test fun keptPhotoCanBeKeptThenImportedAfterRecreation() = runBlocking<Unit> {
        val captures = CameraCaptures(context)
        val photo = captures.create("photo-${java.util.UUID.randomUUID()}.jpg")
        val image = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        photo.outputStream().use { image.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        image.recycle()
        val originalBytes = photo.readBytes()
        val originalHash = DocumentPolicy.sha256(photo)
        val number = captures.list().indexOfFirst { it.name == photo.name } + 1
        var imported: AttachmentInfo? = null
        try {
            compose.waitUntil(30_000) { compose.onAllNodesWithTag("today").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Files").performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithText("Kept camera photos").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Kept camera photos").performClick()
            awaitFileOperation()
            compose.waitUntil(10_000) { compose.onAllNodesWithText("Discard photo $number").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Discard photo $number").performScrollTo().performClick()
            compose.onNodeWithText("Cancel").performClick()
            org.junit.Assert.assertTrue(photo.isFile)
            org.junit.Assert.assertEquals(originalHash, DocumentPolicy.sha256(photo))
            compose.onNodeWithText("Kept camera photos").performClick()
            awaitFileOperation()
            org.junit.Assert.assertTrue(operations.state.value.capturedPhotos.orEmpty().any { it.name == photo.name })
            compose.waitUntil(10_000) { compose.onAllNodesWithText("Import photo $number into selected project").fetchSemanticsNodes().isNotEmpty() }
            compose.activityRule.scenario.recreate()
            compose.waitUntil(10_000) { compose.onAllNodesWithText("Import photo $number into selected project").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Import photo $number into selected project").performScrollTo().performClick()
            awaitFileOperation(30_000)
            compose.waitUntil(30_000) { !photo.exists() }
            val saved = repository.attachments("default-project").first().single { it.name == photo.name }
            imported = saved
            org.junit.Assert.assertEquals(originalHash, saved.sha256)
            org.junit.Assert.assertEquals(originalBytes.size.toLong(), saved.size)
            org.junit.Assert.assertArrayEquals(originalBytes, store.fileFor(saved).readBytes())
            org.junit.Assert.assertEquals(1, repository.attachments("default-project").first().count { it.name == photo.name })
            compose.onAllNodesWithText("Keep for later").fetchSemanticsNodes().takeIf { it.isNotEmpty() }?.let {
                compose.onNodeWithText("Keep for later").performClick()
            }
            showSavedDocument(photo.name)
            compose.waitUntil(10_000) { compose.onAllNodesWithText(photo.name, substring = false).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(hasText("Today") and hasAnyAncestor(hasTestTag("nav"))).performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithTag("today").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Files", substring = false).performClick()
            showSavedDocument(photo.name)
            compose.waitUntil(10_000) { compose.onAllNodesWithText(photo.name, substring = false).fetchSemanticsNodes().isNotEmpty() }
            compose.activityRule.scenario.recreate()
            showSavedDocument(photo.name)
            compose.waitUntil(10_000) { compose.onAllNodesWithText(photo.name, substring = false).fetchSemanticsNodes().isNotEmpty() }
            org.junit.Assert.assertEquals(originalHash, DocumentPolicy.sha256(store.fileFor(saved)))
            org.junit.Assert.assertEquals(saved, repository.attachments("default-project").first().single { it.id == saved.id })
            org.junit.Assert.assertArrayEquals(originalBytes, store.fileFor(saved).readBytes())
            org.junit.Assert.assertEquals(1, repository.attachments("default-project").first().count { it.name == photo.name })
        } finally {
            awaitFileOperation()
            val saved = imported ?: repository.attachments("default-project").first().singleOrNull { it.name == photo.name }
            saved?.let { repository.deleteAttachmentMetadata(it.id); store.fileFor(it).delete() }
            if (photo.exists()) captures.discard(photo)
        }
    }

    @Test fun aKeptPhotoIsImportedIntoTheProjectSelectedNow() = runBlocking<Unit> {
        val shop = "kept-photo-${newId()}"
        val captures = CameraCaptures(context)
        val photo = captures.create("photo-${java.util.UUID.randomUUID()}.jpg")
        photo.writeBytes(byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte(), 1, 2, 3))
        val offer = "Import photo ${captures.list().indexOfFirst { it.name == photo.name } + 1} into selected project"
        fun awaitOffer() = compose.waitUntil(10_000) { compose.onAllNodesWithText(offer).fetchSemanticsNodes().isNotEmpty() }
        suspend fun savedIn(project: String) = repository.attachments(project).first().filter { it.name == photo.name }
        try {
            repository.saveProject(ProjectInfo(shop, "Shop"))
            compose.waitUntil(30_000) { compose.onAllNodesWithTag("today").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Files").performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithText("Kept camera photos").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Kept camera photos").performClick()
            awaitFileOperation()
            awaitOffer()
            compose.onNodeWithText("Keep for later").performClick()
            lateinit var model: LedgerViewModel
            compose.activityRule.scenario.onActivity { model = ViewModelProvider(it)[LedgerViewModel::class.java] }
            compose.waitUntil(10_000) { model.state.value.projects.any { it.id == shop } }
            // Importing the next photo opens this list by itself while an older one is still kept.
            compose.runOnUiThread { model.selectProject(shop); operations.reviewCapturedPhotos() }
            awaitFileOperation()
            awaitOffer()
            compose.onNodeWithText(offer).performScrollTo().performClick()
            awaitFileOperation(30_000)
            compose.waitUntil(30_000) { !photo.exists() }
            org.junit.Assert.assertEquals(1, savedIn(shop).size)
            org.junit.Assert.assertEquals(0, savedIn("default-project").size)
        } finally {
            awaitFileOperation()
            savedIn("default-project").forEach { store.delete(it.id) }
            store.deleteProject(shop)
            if (photo.exists()) captures.discard(photo)
        }
    }

    @Test fun aLongResultStaysInABoxUntilItIsReadAlsoAfterRecreation() {
        compose.waitUntil(30_000) { compose.onAllNodesWithTag("today").fetchSemanticsNodes().isNotEmpty() }
        val result = "A previous Creating and verifying backup operation was interrupted. Review the ledger and destination files before retrying."
        compose.runOnUiThread { operations.run("Long result fixture") { error(result) } }
        fun shown() = compose.onAllNodesWithText(result).fetchSemanticsNodes().isNotEmpty()
        compose.waitUntil(10_000) { shown() }
        compose.activityRule.scenario.recreate()
        compose.waitUntil(10_000) { shown() }
        compose.onNodeWithText("OK").performClick()
        compose.waitUntil(5_000) { !shown() }
        org.junit.Assert.assertNull("It was handed over to be read once", operations.state.value.message)
    }

    @Test fun anotherAppIsGivenAFilesOwnNameAndASavedCopyKeepsItsEnding() = runBlocking<Unit> {
        val sent = compose.activity.viewIntent(attachment)
        context.contentResolver.query(sent.data!!, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)!!.use {
            org.junit.Assert.assertTrue(it.moveToFirst())
            org.junit.Assert.assertEquals(attachment.name, it.getString(0))
        }
        // Android numbers a second copy before the ending only when the type asked for is the ending's own.
        fun type(name: String) = SaveCopy().createIntent(context, name).also {
            org.junit.Assert.assertEquals(name, it.getStringExtra(android.content.Intent.EXTRA_TITLE))
        }.type
        org.junit.Assert.assertEquals("application/pdf", type("scan.pdf"))
        org.junit.Assert.assertEquals("image/jpeg", type("Site photo.JPG"))
        listOf("Ground floor.unknown-ending", "Document").forEach { org.junit.Assert.assertEquals("application/octet-stream", type(it)) }
    }

    /** From Android 15 the app's own pale ground is behind the bars; this shows the difference only on an older version. */
    @Test fun theSystemBarsArePaleUnderTheAppsDarkIcons() {
        compose.waitUntil(30_000) { compose.onAllNodesWithTag("today").fetchSemanticsNodes().isNotEmpty() }
        compose.activityRule.scenario.onActivity { activity ->
            val window = activity.window
            val icons = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
            org.junit.Assert.assertTrue(icons.isAppearanceLightStatusBars && icons.isAppearanceLightNavigationBars)
            @Suppress("DEPRECATION")
            if (android.os.Build.VERSION.SDK_INT < 35) listOf(window.statusBarColor, window.navigationBarColor).forEach {
                org.junit.Assert.assertTrue(androidx.core.graphics.ColorUtils.calculateLuminance(it) > .7)
            }
        }
    }

    @Test fun viewerReturnsToDocumentDetailAfterToolbarBackBackDispatcherAndRecreation() {
        compose.waitUntil(30_000) { compose.onAllNodesWithTag("today").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Files").performClick()
        showSavedDocument(attachment.name)
        compose.waitUntil(5_000) { compose.onAllNodesWithText(attachment.name).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(attachment.name).performClick()
        val draft = listOf("Category" to "Custom category", "Status" to "Draft status", "Revision label" to "Draft revision",
            "Work" to "Draft work", "Place" to "Draft place", "Notes" to "Unsaved viewer notes")
        val modalList = hasScrollToNodeAction() and hasAnyAncestor(isDialog())
        fun documentControl(text: String): SemanticsNodeInteraction {
            compose.waitUntil(10_000) { compose.onAllNodes(modalList).fetchSemanticsNodes().size == 1 }
            compose.onNode(modalList).performScrollToNode(hasText(text))
            return compose.onNode(hasText(text) and hasAnyAncestor(isDialog()))
        }
        documentControl("▸ Edit details").performClick()
        // The facts card above also says "Category", so ask for the text box.
        fun box(label: String) = compose.onNode(hasText(label) and hasSetTextAction())
        draft.forEach { (label, value) -> box(label).performScrollTo().performTextReplacement(value) }
        compose.onNodeWithText("▾ Edit details").performScrollTo().performClick()
        fun assertDraft() {
            documentControl("▸ Edit details").performClick()
            draft.forEach { (label, value) -> box(label).performScrollTo().assertTextContains(value) }
            compose.onNodeWithText("▾ Edit details").performScrollTo().performClick()
        }
        fun openViewer() {
            val open = hasText("Open") and hasAnyAncestor(isDialog())
            compose.waitUntil(10_000) { compose.onAllNodes(open).fetchSemanticsNodes().size == 1 }
            compose.onNode(open).performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithContentDescription(attachment.name).fetchSemanticsNodes().isNotEmpty() }
        }
        fun assertDocumentDetail() {
            compose.waitUntil(5_000) { compose.onAllNodesWithText("Document details").fetchSemanticsNodes().size == 1 }
            compose.onNodeWithText("Document details").assertExists()
        }
        openViewer()
        compose.onNodeWithText("Back").performClick()
        assertDocumentDetail()
        assertDraft()
        openViewer()
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        assertDocumentDetail()
        assertDraft()
        openViewer()
        compose.activityRule.scenario.recreate()
        compose.waitUntil(5_000) { compose.onAllNodesWithContentDescription(attachment.name).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Back").performClick()
        assertDocumentDetail()
        assertDraft()
        compose.onNode(modalList).performScrollToNode(hasText(attachment.name))
        compose.onNode(hasText(attachment.name, substring = false) and hasAnyAncestor(isDialog())).assertExists()
    }
}
