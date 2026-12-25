package com.constructioncost.nativeapp

import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.constructioncost.nativeapp.data.backup.BackupReport
import com.constructioncost.nativeapp.data.local.LedgerRecoveryStateStore
import com.constructioncost.nativeapp.data.repository.SnapshotFinancials
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.math.BigInteger

@RunWith(AndroidJUnit4::class)
class LedgerCheckOnceTest {
    @Test fun aCheckedLedgerIsCheckedAgainOnlyAfterARestoreReplacedIt() = runBlocking<Unit> {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as ConstructionApplication
        check(app.packageName.endsWith(".verification")) { "Use the disposable verification application" }
        val recovery = app.recoveryState
        val operations = LedgerOperations(app)
        fun raw(statement: String) = SQLiteDatabase.openDatabase(app.getDatabasePath(LedgerRecoveryStateStore.DATABASE_NAME).path,
            null, SQLiteDatabase.OPEN_READWRITE).use { it.execSQL(statement) }
        suspend fun verify() = app.ledgerLifecycleMutex.withLock { app.repository.validateStorage(); recovery.markLedgerValidated() }
        verify()
        try {
            // The full check refuses a budget without a project and nothing else reads one, so it shows whether the check ran.
            raw("INSERT INTO budgets(id,projectId,amountPaise) VALUES('check-once','no-such-project',100)")

            ReminderScheduler.notifyDue(app)
            assertFalse("The reminder job checked the ledger again", recovery.isRecoveryRequired())

            app.startupCompleted = false
            ActivityScenario.launch(MainActivity::class.java).use {
                withTimeout(30_000) { while (!app.startupCompleted && !recovery.isRecoveryRequired()) delay(20) }
                assertFalse("A second opening checked the ledger again", recovery.isRecoveryRequired())
            }

            val report = BackupReport(emptyMap(), 0, 0, 1,
                financials = SnapshotFinancials(BigInteger.ZERO, BigInteger.ZERO, BigInteger.ZERO))
            instrumentation.runOnMainSync { operations.run("Restore completion fixture") { finishRestore(report, settings = {}) } }
            withTimeout(30_000) { operations.state.first { !it.busy && it.refreshLedger } }
            ReminderScheduler.notifyDue(app)
            assertTrue("A replaced ledger was not checked", recovery.isRecoveryRequired())
        } finally {
            raw("DELETE FROM budgets WHERE id='check-once'")
            operations.acknowledge()
            recovery.clearForSafeOpenRetry()
            verify()
        }
    }
}
