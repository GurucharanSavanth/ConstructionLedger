package com.constructioncost.nativeapp.ui

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BackupPasswordTest {
    private val repository get() = ledger.repository
    @get:Rule(order = 0) val preferences = TestPreferencesRule()
    @get:Rule(order = 1) val ledger = LedgerRule(preferences)
    @get:Rule(order = 2) val compose = createComposeRule()

    @Test fun encryptedBackupRequiresMatchingConfirmation() {
        runBlocking { repository.ensureDefaultProject() }
        val captured = mutableListOf<String?>()
        val actions = noActions.copy(createBackup = { captured.add(it) })
        val model = ledger.model("project" to "default-project")
        compose.setContent { BackupScreen(model, actions) }
        compose.onNodeWithText("Password").performTextInput("correct horse battery")
        compose.onNodeWithText("Password again").performTextInput("correct horse batery")
        compose.onNodeWithText("Make a backup").performScrollTo().performClick()
        compose.onNodeWithText("The two passwords do not match.").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion))
        compose.onNodeWithText("Password again").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Error))
        compose.onNodeWithText("Password").assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Error))
        assertEquals(emptyList<String?>(), captured)
        compose.onNodeWithText("Password again").performTextClearance()
        compose.onNodeWithText("Password again").performTextInput("correct horse battery")
        compose.onNodeWithText("Make a backup").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf("correct horse battery"), captured) }
    }

    @Test fun legacyImportPassesEnteredPasswordAndClearsIt() {
        runBlocking { repository.ensureDefaultProject() }
        val captured = mutableListOf<String>()
        val actions = noActions.copy(importLegacy = { captured += it })
        val model = ledger.model("project" to "default-project")
        compose.setContent { BackupScreen(model, actions) }
        fun chooseExport() {
            compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Choose legacy export"))
            compose.onNodeWithText("Choose legacy export").performClick()
        }
        // The older web import is behind its own link.
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Bring in an older web backup"))
        compose.onNodeWithText("Bring in an older web backup").performClick()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("legacyRecoveryPassword"))
        compose.onNodeWithTag("legacyRecoveryPassword").performTextInput("short")
        chooseExport()
        assertEquals(emptyList<String>(), captured)
        compose.onNodeWithText("Enter at least 10 characters.").assertExists()

        compose.onNodeWithTag("legacyRecoveryPassword").performTextClearance()
        compose.onNodeWithTag("legacyRecoveryPassword").performTextInput("correct-handoff")
        chooseExport()
        assertEquals(listOf("correct-handoff"), captured)
        assertNotEquals("default-project", captured.single())

        compose.onNodeWithTag("legacyRecoveryPassword").performTextInput("second-handoff")
        chooseExport()
        assertEquals(listOf("correct-handoff", "second-handoff"), captured)
    }
}
