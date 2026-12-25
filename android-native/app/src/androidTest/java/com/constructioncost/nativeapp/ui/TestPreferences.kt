package com.constructioncost.nativeapp.ui

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import androidx.test.platform.app.InstrumentationRegistry
import com.constructioncost.nativeapp.data.repository.LedgerRepository
import com.constructioncost.nativeapp.platform.UiActions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.rules.ExternalResource
import java.io.File
import java.util.UUID

class TestPreferences : AutoCloseable {
    private val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir.canonicalFile
    private val directory = File(cache, "preferences-test-${UUID.randomUUID()}").apply { check(mkdirs()) }
    private val job = SupervisorJob()
    val store = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job)) {
        File(directory, "ledger.preferences_pb")
    }

    override fun close() {
        runBlocking { job.cancelAndJoin() }
        check(directory.canonicalFile.parentFile == cache && directory.name.startsWith("preferences-test-"))
        directory.deleteRecursively()
    }
}

class TestPreferencesRule : ExternalResource() {
    lateinit var preferences: TestPreferences
    override fun before() { preferences = TestPreferences() }
    override fun after() { preferences.close() }
}

/** An empty in-memory ledger for each test, closed after it together with the view model opened on it. */
class LedgerRule(private val preferences: TestPreferencesRule) : ExternalResource() {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val models = ViewModelStore()
    var repository = LedgerRepository.inMemory(instrumentation.targetContext)
        set(value) { field.close(); field = value }

    /** A view model that has read its settings. A second one replaces the first, as after a restart. */
    fun model(vararg saved: Pair<String, Any?>): LedgerViewModel {
        lateinit var model: LedgerViewModel
        instrumentation.runOnMainSync {
            models.clear()
            model = LedgerViewModel(instrumentation.targetContext, repository, SavedStateHandle(mapOf(*saved)), preferences.preferences.store)
            models.put("model", model)
        }
        runBlocking { withTimeout(10_000) { model.state.first { it.ready } } }
        return model
    }

    override fun after() {
        instrumentation.runOnMainSync { models.clear() }
        repository.close()
    }
}

/** Every action does nothing; a test copies it with the ones it watches. */
internal val noActions = UiActions(importDocument = {}, viewDocument = {}, shareDocument = {}, exportDocument = {},
    renameDocument = { _, _ -> }, newRevision = {}, deleteDocument = {}, createBackup = {}, restoreBackup = {},
    importLegacy = {}, exportCsv = {}, exportPdf = {}, notifyMessage = {}, setReminders = {})

internal fun ComposeTestRule.await(matcher: SemanticsMatcher) = waitUntil(15_000) { onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
internal fun ComposeTestRule.await(text: String) = await(hasText(text))
internal fun ComposeTestRule.awaitGone(matcher: SemanticsMatcher) = waitUntil(15_000) { onAllNodes(matcher).fetchSemanticsNodes().isEmpty() }

// Screens reuse some of these words on their chips, so each is looked for in its own bar.
internal fun ComposeTestRule.tab(name: String) = onNode(hasText(name) and hasAnyAncestor(hasTestTag("nav"))).performClick()
internal fun ComposeTestRule.view(name: String) = onNode(hasText(name) and hasAnyAncestor(hasTestTag("books"))).performClick()
