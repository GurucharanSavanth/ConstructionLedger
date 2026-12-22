package com.constructioncost.nativeapp

import android.net.Uri
import android.system.Os
import android.system.OsConstants
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.constructioncost.nativeapp.data.backup.BackupService
import com.constructioncost.nativeapp.platform.files.AttachmentStore
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID

/** The picked file comes first: only a locked one asks for a password. Nothing here confirms a restore. */
@RunWith(AndroidJUnit4::class)
class RestorePickTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as ConstructionApplication
    private val locked = "This backup is locked"

    private fun await(text: String) = compose.waitUntil(60_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    private fun launch(block: (ActivityScenario<MainActivity>) -> Unit) = ActivityScenario.launch(MainActivity::class.java).use { scenario ->
        runBlocking { withTimeout(30_000) { while (!app.recoveryState.isLedgerValidated()) kotlinx.coroutines.delay(20) } }
        try { block(scenario) } finally { app.operations.acknowledge() }
    }

    @Test fun onlyALockedBackupAsksForItsPasswordAndKeepsAskingAcrossRecreation() {
        val plain = File(app.cacheDir, "pick-plain-${UUID.randomUUID()}.zip")
        val secret = File(app.cacheDir, "pick-locked-${UUID.randomUUID()}.blbackup")
        try {
            launch { scenario ->
                runBlocking {
                    val service = BackupService(app, app.repository, AttachmentStore(app, app.repository))
                    service.create(Uri.fromFile(plain))
                    service.create(Uri.fromFile(secret), password = "correct horse battery")
                }
                scenario.onActivity { it.checkRestoreFile(Uri.fromFile(plain)) }
                await("Replace local ledger?")
                compose.onNodeWithText(locked).assertDoesNotExist()
                compose.onNodeWithText("Cancel").performClick()

                scenario.onActivity { it.checkRestoreFile(Uri.fromFile(secret)) }
                await(locked)
                compose.onNodeWithText("Backup password").performTextInput("wrong password")
                compose.onNodeWithText("Continue").performClick()
                compose.waitForIdle()
                await(locked)

                scenario.recreate()
                await(locked)
                compose.onNodeWithText("Backup password").performTextInput("correct horse battery")
                compose.onNodeWithText("Continue").performClick()
                await("Replace local ledger?")
                compose.onNodeWithText("Cancel").performClick()
            }
        } finally { plain.delete(); secret.delete() }
    }

    /** A pipe nobody has written to yet stands for a provider that is still fetching the file. */
    @Test fun aPickStillBeingCheckedSurvivesRecreation() {
        val pipe = File(app.cacheDir, "pick-pipe-${UUID.randomUUID()}")
        Os.mkfifo(pipe.path, OsConstants.S_IRUSR or OsConstants.S_IWUSR)
        var writer: RandomAccessFile? = null
        // Enough copies of the first bytes of a locked backup for every reader still waiting.
        fun answer() = RandomAccessFile(pipe, "rw").also { it.write("BLNENC01".repeat(64).toByteArray(Charsets.US_ASCII)) }
        try {
            launch { scenario ->
                scenario.onActivity { it.checkRestoreFile(Uri.fromFile(pipe)) }
                await("Checking the file")
                scenario.recreate()
                await("Checking the file")
                writer = answer()
                await(locked)
                compose.onNodeWithText("Cancel").performClick()
            }
        } finally {
            (writer ?: answer()).close()
            pipe.delete()
        }
    }
}
