package com.constructioncost.nativeapp.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.constructioncost.nativeapp.data.repository.replaceRecords
import com.constructioncost.nativeapp.domain.ActivityNote
import com.constructioncost.nativeapp.domain.AttachmentInfo
import com.constructioncost.nativeapp.domain.ProjectInfo
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WorkLogLifecycleTest {
    @get:Rule(order = 0) val preferences = TestPreferencesRule()
    private val repository get() = ledger.repository
    @get:Rule(order = 1) val ledger = LedgerRule(preferences)
    @get:Rule(order = 2) val compose = createComposeRule()

    @Test fun deletedSourceKeepsEditedInputsThroughRestorationAndRejectedUiSave() = exercise(false)
    @Test fun restoredAwaySourceKeepsPersistedDraftThroughViewModelRestartAndRejectedUiSave() = exercise(true)

    @Test fun aSavedLogGoesOnFromItsTimeAndResetTakesTheTimeOutOfTheNote() {
        val log = ActivityNote("work-log", "project", "Slab", "2026-11-11", "Cured\nWork duration: 9600 seconds\nTwo masons left early")
        runBlocking { repository.saveProject(ProjectInfo("project", "Build")); repository.saveNote(log) }
        val vm = ledger.model()
        compose.runOnUiThread { vm.editNote(log) {} }
        compose.waitUntil(10_000) { vm.state.value.draft.get("timerSeconds") == "9600" }
        val running = vm.state.value.draft.with("timerStarted", "10000")
        assertEquals("Cured\nTwo masons left early\nWork duration: 9605 seconds", LedgerViewModel.finishTimer(running, TimerClock(15_000)).get("note"))
        compose.setContent { MaterialTheme { EntryScreen(vm, noActions, {}) } }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Reset").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Reset").performClick()
        compose.waitUntil(10_000) { vm.state.value.draft.get("timerSeconds") == "0" }
        assertEquals("Cured\nTwo masons left early", vm.state.value.draft.get("note"))
    }

    private fun showWhatWasDone() {
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("pay-form").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("pay-form").performScrollToNode(hasText("What was done?"))
    }

    private fun exercise(restore: Boolean) {
        val original = ActivityNote("work-log", "project", "Site visit", "2026-11-11", "Original notes")
        val beforeNote = runBlocking {
            repository.saveProject(ProjectInfo("project", "Build"))
            repository.insertAttachment(AttachmentInfo("file", "project", "site.txt", "text/plain", 1, "a".repeat(64), "site.bin", 1))
            val snapshot = repository.exportRecords()
            repository.saveNote(original)
            repository.linkAttachment("file", noteId = original.id)
            snapshot
        }
        var vm = ledger.model()
        compose.runOnUiThread { vm.editNote(original) {} }
        val restoration = StateRestorationTester(compose)
        var successfulSaves = 0
        restoration.setContent { MaterialTheme { EntryScreen(vm, noActions, { successfulSaves++ }) } }
        showWhatWasDone()
        compose.onNodeWithText("What was done?").performTextReplacement("Retained site edit")
        val retained = vm.state.value.draft
        compose.waitUntil(10_000) {
            runBlocking { preferences.preferences.store.data.first()[androidx.datastore.preferences.core.stringPreferencesKey("entry_draft")] == retained.json() }
        }
        runBlocking {
            if (restore) repository.replaceRecords(beforeNote) else repository.deleteNote(original.id, 0)
        }
        if (restore) vm = ledger.model()
        restoration.emulateSavedInstanceStateRestore()
        showWhatWasDone()
        compose.onNodeWithText("What was done?").assertTextContains("Retained site edit")
        assertEquals(retained, vm.state.value.draft)
        val beforeSave = runBlocking { repository.exportRecords().toString() }
        compose.onNodeWithText("Review changes").performClick()
        compose.onNodeWithText("Save entry").performClick()
        compose.waitUntil(10_000) { !vm.state.value.saving && vm.state.value.actionError != null }
        assertEquals("Note changed or missing; reload this record", vm.state.value.actionError)
        compose.onNode(hasText("Note changed or missing; reload this record") and hasAnyAncestor(isDialog())).assertIsDisplayed()
        compose.onNodeWithText("Back to edit").performClick()
        showWhatWasDone()
        compose.onNodeWithText("What was done?").assertTextContains("Retained site edit")
        assertEquals(retained, vm.state.value.draft)
        assertEquals(0, successfulSaves)
        assertEquals(beforeSave, runBlocking { repository.exportRecords().toString() })
        assertEquals(0, runBlocking { repository.exportRecords().getJSONArray("activity_entries").length() })
        assertEquals(0, runBlocking { repository.exportRecords().getJSONArray("attachment_links").length() })
    }
}
