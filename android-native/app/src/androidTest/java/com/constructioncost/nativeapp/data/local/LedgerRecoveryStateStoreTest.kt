package com.constructioncost.nativeapp.data.local

import android.content.Context
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteException
import android.net.Uri
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.constructioncost.nativeapp.data.backup.BackupService
import com.constructioncost.nativeapp.data.repository.LedgerRepository
import com.constructioncost.nativeapp.domain.ExpenseInput
import com.constructioncost.nativeapp.domain.ProjectInfo
import com.constructioncost.nativeapp.platform.files.AttachmentStore
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import java.io.File
import java.lang.reflect.Proxy
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class LedgerRecoveryStateStoreTest {
    private fun isolatedContext(base: Context, sandbox: File) = object : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this
        override fun getFilesDir() = File(sandbox, "files").apply { check(mkdirs() || isDirectory) }
        override fun getCacheDir() = File(sandbox, "cache").apply { check(mkdirs() || isDirectory) }
        override fun getDatabasePath(name: String) = File(sandbox, "databases/$name").apply { parentFile?.mkdirs() }
    }

    @Test fun profileCachesPermitFreshStartupButUnknownOriginalsStillRequireRecovery() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val sandbox = File(base.cacheDir, "recovery-profile-${UUID.randomUUID()}").apply { check(mkdirs()) }
        val context = isolatedContext(base, sandbox)
        try {
            val cache = File(context.filesDir, "profileInstalled").apply { writeBytes(byteArrayOf(0, 1, 2, 3)) }
            val skip = File(context.filesDir, "profileinstaller_profileWrittenFor_lastUpdateTime.dat").apply { createNewFile() }
            val state = LedgerRecoveryStateStore(context)
            assertEquals(LedgerRecoveryState.NEW_INSTALL, state.inspectBeforeOpen())
            assertArrayEquals(byteArrayOf(0, 1, 2, 3), cache.readBytes())
            assertTrue(skip.isFile)

            val original = File(context.filesDir, "attachments/profileInstalled").apply {
                parentFile?.mkdirs(); writeBytes(byteArrayOf(42, 0, -1))
            }
            assertEquals(LedgerRecoveryState.DATABASE_MISSING_WITH_EXISTING_USER_ARTIFACTS, state.inspectBeforeOpen())
            assertArrayEquals(byteArrayOf(42, 0, -1), original.readBytes())
        } finally { sandbox.deleteRecursively() }
    }

    @Test fun interruptedMarkersAndNonemptyPreferencesPreventFalseNewInstall() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        for (artifact in listOf("ledger-install-state.bak", "ledger-recovery-state.json.new", "datastore/ledger_ui.preferences_pb")) {
            val sandbox = File(base.cacheDir, "recovery-artifact-${UUID.randomUUID()}").apply { check(mkdirs()) }
            val context = isolatedContext(base, sandbox)
            try {
                val original = File(context.filesDir, artifact).apply { parentFile?.mkdirs(); writeText("prior user state") }
                val state = LedgerRecoveryStateStore(context)
                assertNotEquals(artifact, LedgerRecoveryState.NEW_INSTALL, state.inspectBeforeOpen())
                assertTrue(artifact, state.isRecoveryRequired())
                assertEquals("prior user state", original.readText())
            } finally { sandbox.deleteRecursively() }
        }
    }

    @Test fun aFullPhoneStillKnowsWhyTheLedgerDidNotOpenSoRetryWorksOnceThereIsRoom() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val sandbox = File(base.cacheDir, "recovery-full-${UUID.randomUUID()}").apply { check(mkdirs()) }
        val context = isolatedContext(base, sandbox)
        val files = context.filesDir
        val state = LedgerRecoveryStateStore(context)
        try {
            state.markLedgerValidated()
            // A folder that takes no new file stands for a phone with no room left.
            check(files.setWritable(false))
            state.markLedgerValidated()
            assertTrue("A healthy ledger opens on a full phone", state.isLedgerValidated())
            state.markRecoveryRequired(LedgerRecoveryState.DATABASE_OPEN_FAILURE, "No space left on device")
            assertFalse(File(files, "ledger-recovery-state.json").exists())
            assertEquals(LedgerRecoveryState.DATABASE_OPEN_FAILURE, LedgerRecoveryStateStore(context).state())
            assertTrue(state.clearForSafeOpenRetry())
            assertFalse(state.isRecoveryRequired())
        } finally {
            files.setWritable(true)
            check(sandbox.canonicalFile.parentFile == base.cacheDir.canonicalFile)
            sandbox.deleteRecursively()
        }
    }

    @Test fun aRestoreThatDoesNotFinishLeavesTheOldLedgerOpenableWithRetry() = runBlocking<Unit> {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        // Nothing here puts the ledger back but Retry, as when the app was killed at that point.
        for (stop in listOf("changed archive", "set aside", "rows-imported")) {
            val sandbox = File(base.cacheDir, "recovery-stopped-${UUID.randomUUID()}").apply { check(mkdirs()) }
            val context = isolatedContext(base, sandbox)
            val state = LedgerRecoveryStateStore(context)
            val database = context.getDatabasePath(LedgerRecoveryStateStore.DATABASE_NAME)
            val archive = File(context.cacheDir, "last-week.zip")
            var open = LedgerRepository(context)
            fun service() = BackupService(context, open, AttachmentStore(context, open))
            try {
                open.saveProject(ProjectInfo("project", "House"))
                open.saveExpense(ExpenseInput(id = "backed-up", projectId = "project", description = "Cement", amountPaise = 11_120, date = "2026-01-01"))
                open.validateStorage()
                state.markLedgerValidated()
                service().create(Uri.fromFile(archive))
                open.saveExpense(ExpenseInput(id = "later", projectId = "project", description = "Plumbing", amountPaise = 2_500_000, date = "2026-01-08"))
                val original = File(AttachmentStore(context, open).root, "original.bin").apply { writeText("later original") }
                open.close()
                state.markRecoveryRequired(LedgerRecoveryState.DATABASE_OPEN_FAILURE, "Passing fault")
                if (stop == "changed archive") archive.writeBytes(byteArrayOf(1, 2, 3))
                var touched = false
                val failure = runCatching {
                    service().restore(Uri.fromFile(archive), beforeInstall = {
                        touched = true
                        state.setAsideForRestore()
                        check(!database.exists() && !original.exists())
                        if (stop == "set aside") error("Stopped")
                        open = LedgerRepository(context)
                        open.replacementCheckpoint = { if (it == stop) error("Stopped") }
                        service()
                    })
                }.exceptionOrNull()
                assertNotNull(stop, failure)
                if (touched) assertEquals(stop, "Stopped", failure!!.message)
                assertEquals("The ledger moves only for a backup that can be restored", stop != "changed archive", touched)
                open.close()

                assertTrue(stop, LedgerRecoveryStateStore(context).clearForSafeOpenRetry())
                open = LedgerRepository(context)
                open.validateStorage()
                assertEquals(stop, 2_511_120L, open.summary("project").first().recordedPaise)
                assertEquals(stop, "later original", original.readText())
            } finally {
                open.close()
                check(sandbox.canonicalFile.parentFile == base.cacheDir.canonicalFile)
                sandbox.deleteRecursively()
            }
        }
    }

    @Test fun aRecoveryRestoreStoppedAfterSavingKeepsWhatItRestoredUnderNewRevisions() = runBlocking<Unit> {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val sandbox = File(base.cacheDir, "recovery-saved-${UUID.randomUUID()}").apply { check(mkdirs()) }
        val context = isolatedContext(base, sandbox)
        val state = LedgerRecoveryStateStore(context)
        val archive = File(context.cacheDir, "backup.zip")
        var open = LedgerRepository(context)
        fun service() = BackupService(context, open, AttachmentStore(context, open))
        try {
            open.saveProject(ProjectInfo("project", "House"))
            open.saveExpense(ExpenseInput(id = "backed-up", projectId = "project", description = "Cement", amountPaise = 11_120, date = "2026-01-01"))
            open.validateStorage()
            state.markLedgerValidated()
            service().create(Uri.fromFile(archive))
            open.close()
            state.markRecoveryRequired(LedgerRecoveryState.DATABASE_OPEN_FAILURE, "Passing fault")
            val earliest = System.currentTimeMillis() / 1000
            service().restore(Uri.fromFile(archive), beforeInstall = {
                state.setAsideForRestore()
                open = LedgerRepository(context)
                service()
            })
            open.close()

            // Nothing has checked the restored ledger yet, as after a kill just here.
            assertTrue(state.isRecoveryRequired())
            assertFalse(state.hasSetAside())
            assertTrue(LedgerRecoveryStateStore(context).clearForSafeOpenRetry())
            open = LedgerRepository(context)
            open.validateStorage()
            assertEquals(11_120L, open.summary("project").first().recordedPaise)
            assertTrue(open.projects.first().single().revision >= earliest)
        } finally {
            open.close()
            check(sandbox.canonicalFile.parentFile == base.cacheDir.canonicalFile)
            sandbox.deleteRecursively()
        }
    }

    @Test fun aSecondTryKeepsTheFirstLedgerAndAFinishedRestoreIsNotUndone() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val sandbox = File(base.cacheDir, "recovery-second-${UUID.randomUUID()}").apply { check(mkdirs()) }
        val context = isolatedContext(base, sandbox)
        val state = LedgerRecoveryStateStore(context)
        val database = context.getDatabasePath(LedgerRecoveryStateStore.DATABASE_NAME)
        val log = File(database.path + "-wal")
        val shared = File(database.path + "-shm")
        try {
            database.writeText("old ledger")
            log.writeText("old log")
            state.markRecoveryRequired(LedgerRecoveryState.DATABASE_CORRUPTION, "Damaged")
            // Stopped part way, then tried again with another backup, and that one fails as well.
            repeat(2) {
                state.setAsideForRestore()
                assertFalse(database.exists() || log.exists())
                database.writeText("half a restore")
                shared.writeText("half a restore")
            }
            assertTrue(state.putBackAfterRestore())
            assertEquals("old ledger", database.readText())
            assertEquals("old log", log.readText())
            assertFalse("A leftover of the restore must not be read with the old ledger", shared.exists())
            assertEquals(LedgerRecoveryState.DATABASE_CORRUPTION, state.state())
            // The copies made before anything moved are only duplicates once the ledger is back.
            assertTrue(File(context.filesDir, "recovery-preserved").walkTopDown().none { it.name.startsWith("copy-") })

            state.setAsideForRestore()
            database.writeText("restored ledger")
            state.restoreCommitted()
            assertFalse(state.putBackAfterRestore())
            assertFalse(state.isRecoveryRequired())
            assertEquals("restored ledger", database.readText())

            // Stopped after the restored ledger was saved but before it was checked: Retry opens it.
            state.setAsideForRestore()
            database.writeText("second restored ledger")
            state.keepRestored()
            assertTrue(LedgerRecoveryStateStore(context).clearForSafeOpenRetry())
            assertEquals("second restored ledger", database.readText())
        } finally {
            check(sandbox.canonicalFile.parentFile == base.cacheDir.canonicalFile)
            sandbox.deleteRecursively()
        }
    }

    @Test fun aLedgerAnEarlierVersionSetAsideComesBackWithRetryOnlyWhenItIsTheOnlyOne() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        for (folders in 1..2) {
            val sandbox = File(base.cacheDir, "recovery-earlier-${UUID.randomUUID()}").apply { check(mkdirs()) }
            val context = isolatedContext(base, sandbox)
            val state = LedgerRecoveryStateStore(context)
            val database = context.getDatabasePath(LedgerRecoveryStateStore.DATABASE_NAME)
            try {
                // As the earlier version left a failed restore: everything moved aside, and no record of where.
                repeat(folders) { index ->
                    val aside = File(context.filesDir, "recovery-preserved/$index-aside").apply { check(mkdirs()) }
                    File(aside, "live-ledger.db").writeText("old ledger")
                    File(aside, "attachments").apply { check(mkdirs()); File(this, "bill.bin").writeText("original") }
                }
                database.writeText("half a restore")
                state.markRecoveryRequired(LedgerRecoveryState.RESTORE_IN_PROGRESS, "A user-selected backup is being restored.")
                assertEquals(folders == 1, state.clearForSafeOpenRetry())
                assertEquals(if (folders == 1) "old ledger" else "half a restore", database.readText())
                assertEquals(folders == 1, File(context.filesDir, "attachments/bill.bin").isFile)
                assertEquals(folders != 1, state.isRecoveryRequired())
            } finally {
                check(sandbox.canonicalFile.parentFile == base.cacheDir.canonicalFile)
                sandbox.deleteRecursively()
            }
        }
    }

    @Test fun sameRepositoryCanRetryAfterDisposableCorruptDatabaseIsRepairedWhileClosed() = runBlocking<Unit> {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val sandbox = File(base.cacheDir, "recovery-retry-${UUID.randomUUID()}").apply { check(mkdirs()) }
        val context = isolatedContext(base, sandbox)
        val healthy = LedgerRepository(context)
        try {
            healthy.validateStorage()
            healthy.saveProject(ProjectInfo("retry-project", "Preserved house"))
        } finally { healthy.close() }
        val file = context.getDatabasePath(LedgerRecoveryStateStore.DATABASE_NAME)
        val closedSnapshot = file.readBytes()
        file.writeText("deliberately damaged disposable database")
        val retry = LedgerRepository(context)
        try {
            assertNotNull(runCatching { retry.validateStorage() }.exceptionOrNull())
            assertTrue(LedgerRecoveryStateStore(context).isRecoveryRequired())
            file.writeBytes(closedSnapshot)
            assertTrue(LedgerRecoveryStateStore(context).clearForSafeOpenRetry())
            retry.validateStorage()
            assertEquals("Preserved house", retry.projects.first().single().name)
        } finally {
            retry.close()
            check(sandbox.canonicalFile.parentFile == base.cacheDir.canonicalFile)
            sandbox.deleteRecursively()
        }
    }

    @Test fun freshDatabaseValidatesDurabilityBeforeAnyFinancialWrite() = runBlocking<Unit> {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val sandbox = File(base.cacheDir, "recovery-fresh-db-${UUID.randomUUID()}").apply { check(mkdirs()) }
        val context = isolatedContext(base, sandbox)
        val repository = LedgerRepository(context)
        try {
            repository.validateStorage()
        } finally {
            repository.close()
            assertTrue(sandbox.canonicalFile.parentFile == base.cacheDir.canonicalFile)
            sandbox.deleteRecursively()
        }
    }

    @Test fun corruptionCallbackMarksRecoveryAndNeverDelegatesDatabaseDeletion() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val sandbox = File(base.cacheDir, "recovery-callback-${UUID.randomUUID()}").apply { check(mkdirs()) }
        val context = isolatedContext(base, sandbox)
        val database = context.getDatabasePath(LedgerRecoveryStateStore.DATABASE_NAME)
        val family = listOf(database, File(database.path + "-wal"), File(database.path + "-shm"))
        val expected = family.mapIndexed { index, file -> ByteArray(32) { (index + 1).toByte() }.also(file::writeBytes) }
        val original = object : SupportSQLiteOpenHelper.Callback(5) {
            var corruptionCalls = 0
            override fun onCreate(db: SupportSQLiteDatabase) = Unit
            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            override fun onCorruption(db: SupportSQLiteDatabase) { corruptionCalls++ }
        }
        var wrapped: SupportSQLiteOpenHelper.Callback? = null
        var safeConfiguration: SupportSQLiteOpenHelper.Configuration? = null
        val factory = PreservingSQLiteOpenHelperFactory(context, SupportSQLiteOpenHelper.Factory { configuration ->
            safeConfiguration = configuration
            wrapped = configuration.callback
            FrameworkSQLiteOpenHelperFactory().create(configuration)
        })
        val helper = factory.create(SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(LedgerRecoveryStateStore.DATABASE_NAME).callback(original).build())
        try {
            assertNotNull(wrapped)
            assertFalse(safeConfiguration!!.allowDataLossOnRecovery)
            val fakeDatabase = Proxy.newProxyInstance(SupportSQLiteDatabase::class.java.classLoader,
                arrayOf(SupportSQLiteDatabase::class.java)) { _, method, _ ->
                when (method.returnType) {
                    java.lang.Boolean.TYPE -> false
                    java.lang.Integer.TYPE -> 0
                    java.lang.Long.TYPE -> 0L
                    else -> null
                }
            } as SupportSQLiteDatabase
            assertThrows(SQLiteDatabaseCorruptException::class.java) { wrapped!!.onCorruption(fakeDatabase) }
            assertEquals(0, original.corruptionCalls)
            assertEquals(LedgerRecoveryState.DATABASE_CORRUPTION, LedgerRecoveryStateStore(context).state())
            assertThrows(SQLiteException::class.java) { helper.writableDatabase }
            family.zip(expected).forEach { (file, bytes) -> assertArrayEquals(bytes, file.readBytes()) }
        } finally {
            helper.close()
            assertTrue(sandbox.canonicalFile.parentFile == base.cacheDir.canonicalFile)
            sandbox.deleteRecursively()
        }
    }

    @Test fun missingDatabaseWithOriginalAttachmentsIsRecoveryNotNewInstall() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val sandbox = File(base.cacheDir, "recovery-missing-${UUID.randomUUID()}").apply { check(mkdirs()) }
        val context = isolatedContext(base, sandbox)
        try {
            val original = File(context.filesDir, "attachments/receipt.pdf").apply {
                parentFile?.mkdirs()
                writeText("synthetic receipt bytes")
            }
            val state = LedgerRecoveryStateStore(context)
            assertEquals(LedgerRecoveryState.DATABASE_MISSING_WITH_EXISTING_USER_ARTIFACTS, state.inspectBeforeOpen())
            assertTrue(state.isRecoveryRequired())
            assertEquals("synthetic receipt bytes", original.readText())
        } finally {
            assertTrue(sandbox.canonicalFile.parentFile == base.cacheDir.canonicalFile)
            sandbox.deleteRecursively()
        }
    }

    @Test fun emptyPreferencesDirectoryDoesNotTurnFreshInstallIntoRecovery() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val sandbox = File(base.cacheDir, "recovery-new-install-${UUID.randomUUID()}").apply { check(mkdirs()) }
        val context = isolatedContext(base, sandbox)
        try {
            File(context.filesDir, "datastore/ledger_ui.preferences_pb").apply {
                parentFile?.mkdirs()
                writeBytes(byteArrayOf())
            }
            assertEquals(LedgerRecoveryState.NEW_INSTALL, LedgerRecoveryStateStore(context).inspectBeforeOpen())
        } finally {
            assertTrue(sandbox.canonicalFile.parentFile == base.cacheDir.canonicalFile)
            sandbox.deleteRecursively()
        }
    }

    @Test fun unreadableDisposableLedgerIsNotRecreatedAndAttachmentsRemainUnchanged() = runBlocking<Unit> {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val sandbox = File(base.cacheDir, "recovery-corrupt-${UUID.randomUUID()}").apply { check(mkdirs()) }
        val context = isolatedContext(base, sandbox)
        val attachments = File(context.filesDir, "attachments").apply { check(mkdirs() || isDirectory) }
        val original = File(attachments, "receipt.pdf").apply { writeText("synthetic attachment") }
        val attachmentBytes = original.readBytes()
        val healthy = LedgerRepository(context)
        try {
            healthy.saveProject(ProjectInfo("recovery-fixture", "Disposable corruption fixture"))
            healthy.validateStorage()
        } finally { healthy.close() }

        val database = context.getDatabasePath(LedgerRecoveryStateStore.DATABASE_NAME)
        val deliberatelyCorrupt = "synthetic damaged SQLite bytes".toByteArray()
        database.writeBytes(deliberatelyCorrupt)
        val broken = LedgerRepository(context)
        try {
            val failure = runCatching { broken.validateStorage() }.exceptionOrNull()
            assertNotNull("Corrupt database must fail closed, not open as a new ledger", failure)
            assertTrue(LedgerRecoveryStateStore(context).isRecoveryRequired())
            assertArrayEquals(deliberatelyCorrupt, database.readBytes())
            assertArrayEquals(attachmentBytes, original.readBytes())
        } finally {
            broken.close()
            assertTrue(sandbox.canonicalFile.parentFile == base.cacheDir.canonicalFile)
            sandbox.deleteRecursively()
        }
    }
}
