package com.constructioncost.nativeapp.data.repository

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import com.constructioncost.nativeapp.data.backup.BackupService
import com.constructioncost.nativeapp.platform.files.AttachmentStore
import com.constructioncost.nativeapp.domain.ActivityNote
import com.constructioncost.nativeapp.domain.CommitmentInput
import com.constructioncost.nativeapp.domain.ExpenseFilter
import com.constructioncost.nativeapp.domain.ExpenseInput
import com.constructioncost.nativeapp.domain.InstalmentInput
import com.constructioncost.nativeapp.domain.Money
import com.constructioncost.nativeapp.domain.ProjectInfo
import com.constructioncost.nativeapp.domain.PaymentInput
import com.constructioncost.nativeapp.domain.PaymentAllocationInput
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.math.BigInteger
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class RecordBoundariesTest {
    @Test fun newEntriesNeedFourDigitYearsAndStoredOnesOutsideStayAsSaved() = runBlocking<Unit> {
        // A real file, so that startup validation can run on it.
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(base.cacheDir, "year-range-${UUID.randomUUID()}").apply { check(mkdirs()) }
        val repository = LedgerRepository(object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir() = File(root, "files").apply { check(mkdirs() || isDirectory) }
            override fun getDatabasePath(name: String) = File(root, "databases/$name").apply { parentFile?.mkdirs() }
        })
        try {
            repository.saveProject(ProjectInfo("house", "House"))
            val over = "+10000-01-01"
            fun refused(name: String, result: Result<*>) = assertEquals(name, "Use a year from 0000 to 9999.", result.exceptionOrNull()?.message)
            repository.savePayment(PaymentInput(id = "last", projectId = "house", amountPaise = 100, date = "9999-12-31"))
            refused("bill", runCatching { repository.saveExpense(ExpenseInput(projectId = "house", description = "Bill", amountPaise = 100, date = over)) })
            refused("payment", runCatching { repository.savePayment(PaymentInput(projectId = "house", amountPaise = 100, date = over)) })
            refused("reversal", runCatching { repository.reversePayment("last", "Wrong", over) })
            refused("plan", runCatching { repository.saveInstalment(InstalmentInput(projectId = "house", title = "Plan", amountPaise = 100, dueDate = over)) })
            refused("contract", runCatching { repository.saveCommitment(CommitmentInput(projectId = "house", title = "Contract", amountPaise = 100, date = over)) })
            refused("work log", runCatching { repository.saveNote(ActivityNote("note", "house", "Note", over, "")) })

            // A row saved before the rule comes back from a restore exactly as it was.
            repository.savePayment(PaymentInput(id = "old", projectId = "house", amountPaise = 100, date = "2026-01-01"))
            repository.saveInstalment(InstalmentInput(id = "far", projectId = "house", title = "Far plan", amountPaise = 100, dueDate = "2026-01-01"))
            val records = repository.exportRecords()
            val plans = records.getJSONArray("instalments")
            (0 until plans.length()).map(plans::getJSONObject).single { it.getString("id") == "far" }.put("dueDate", over)
            val payments = records.getJSONArray("payments")
            (0 until payments.length()).map(payments::getJSONObject).single { it.getString("id") == "old" }.put("date", over)
            repository.replaceRecords(records)
            repository.validateStorage()
            assertEquals(over, repository.payments("house").first().single { it.id == "old" }.date)
            // The month keeps the whole year, and a plan that far ahead is not overdue.
            assertEquals(setOf("9999-12", "+10000-01"), repository.monthly("house").first().map { it.month }.toSet())
            assertEquals(emptyList<String>(), repository.activity("house", settlementStatus = "OVERDUE").first().map { it.id })
            // As text "2026" sorts after "+10000"; as dates it is earlier, so the money cannot come back before it left.
            assertEquals("A refund or reversal can't be dated before the payment",
                runCatching { repository.reversePayment("old", "Wrong", "2026-12-17") }.exceptionOrNull()?.message)
            // Correcting it reverses the stored date and posts the replacement in range.
            val state = repository.paymentEditState("old")
            val replacement = repository.replacePayment("old", state.fingerprint, 100, "2026-12-17", null, "", "", "Fix the year", "fix-year")
            val after = repository.payments("house").first()
            assertEquals("2026-12-17", after.single { it.id == replacement }.date)
            assertEquals(over, after.single { it.originalPaymentId == "old" }.date)
        } finally { repository.close(); root.deleteRecursively() }
    }

    @Test fun listsOrderRestoredFiveDigitYearsByTheCalendar() = runBlocking<Unit> {
        val repository = LedgerRepository.inMemory(InstrumentationRegistry.getInstrumentation().targetContext)
        try {
            repository.saveProject(ProjectInfo("house", "House"))
            // Each pair is saved in range; a restore then moves one far ahead, where text order puts it before 2026.
            for (id in listOf("near", "far")) {
                repository.saveExpense(ExpenseInput(id = "bill-$id", projectId = "house", description = "Bill", amountPaise = 100, date = "2026-01-01"))
                repository.savePayment(PaymentInput(id = "cash-$id", projectId = "house", amountPaise = 100, date = "2026-01-01"))
                repository.saveCommitment(CommitmentInput(id = "contract-$id", projectId = "house", title = "Contract", amountPaise = 100, date = "2026-01-01"))
                repository.saveInstalment(InstalmentInput(id = "plan-$id", projectId = "house", title = "Plan", amountPaise = 100, dueDate = "2026-01-01"))
            }
            val records = repository.exportRecords()
            for ((table, key) in listOf("expenses" to "date", "payments" to "date", "commitments" to "date", "instalments" to "dueDate")) {
                val rows = records.getJSONArray(table)
                (0 until rows.length()).map(rows::getJSONObject).single { it.getString("id").endsWith("-far") }.put(key, "+10000-01-01")
            }
            repository.replaceRecords(records)
            assertEquals(listOf("bill-far", "bill-near"), repository.expenses("house").first().map { it.id })
            assertEquals(listOf("bill-near", "bill-far"), repository.expenses("house", ExpenseFilter(sort = "DATE_ASC")).first().map { it.id })
            assertEquals(listOf("cash-far", "cash-near"), repository.payments("house").first().map { it.id })
            assertEquals(listOf("contract-far", "contract-near"), repository.commitments("house").first().map { it.id })
            assertEquals(listOf("plan-near", "plan-far"), repository.instalments("house").first().map { it.id })
            assertEquals(List(4) { true } + List(4) { false }, repository.activity("house").first().map { it.id.endsWith("-far") })

            // The From and To filters follow the calendar too, in the rows and in the totals.
            val upTo = ExpenseFilter(toDate = "2026-12-31")
            val since = ExpenseFilter(fromDate = "2026-01-01")
            assertEquals(listOf("bill-near"), repository.expenses("house", upTo).first().map { it.id })
            assertEquals(100L, repository.filteredExpenseSummary("house", upTo).first().recordedPaise)
            assertEquals(100L, repository.filteredExpenseSummary("house", upTo).first().outstandingPaise)
            assertEquals(listOf("bill-far", "bill-near"), repository.expenses("house", since).first().map { it.id })
            assertEquals(200L, repository.filteredExpenseSummary("house", since).first().recordedPaise)
            assertEquals(200L, repository.filteredExpenseSummary("house", since).first().outstandingPaise)
            assertEquals(List(4) { false }, repository.activity("house", toDate = "2026-12-31").first().map { it.id.endsWith("-far") })
            assertEquals(List(4) { true } + List(4) { false }, repository.activity("house", fromDate = "2026-01-01").first().map { it.id.endsWith("-far") })
            val within = ExpenseFilter(fromDate = "2026-01-01", toDate = "2026-12-31")
            assertEquals(listOf("bill-near"), repository.expenses("house", within).first().map { it.id })
            assertEquals(100L, repository.filteredExpenseSummary("house", within).first().recordedPaise)
            // A day picked on the calendar is both ends, and may itself be past year 9999.
            assertEquals(List(4) { true }, repository.activity("house", fromDate = "+10000-01-01", toDate = "+10000-01-01").first().map { it.id.endsWith("-far") })
        } finally { repository.close() }
    }

    @Test fun crossProjectTotalsRemainValidThroughStartupAndBackupRestore() = runBlocking<Unit> {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        fun sandbox(label: String): Pair<Context, File> {
            val root = File(base.cacheDir, "$label-${UUID.randomUUID()}").apply { check(mkdirs()) }
            val context = object : ContextWrapper(base) {
                override fun getApplicationContext(): Context = this
                override fun getFilesDir() = File(root, "files").apply { check(mkdirs() || isDirectory) }
                override fun getCacheDir() = File(root, "cache").apply { check(mkdirs() || isDirectory) }
                override fun getDatabasePath(name: String) = File(root, "databases/$name").apply { parentFile?.mkdirs() }
            }
            return context to root
        }
        val (sourceContext, sourceRoot) = sandbox("v7-cross-project-source")
        val (targetContext, targetRoot) = sandbox("v7-cross-project-target")
        var source: LedgerRepository? = null
        var target: LedgerRepository? = null
        try {
            val sourceRepo = LedgerRepository(sourceContext).also { source = it }
            sourceRepo.saveProject(ProjectInfo("max-project", "Maximum project"))
            sourceRepo.saveProject(ProjectInfo("small-project", "Small project"))
            sourceRepo.saveExpense(ExpenseInput(id = "max-expense", projectId = "max-project", description = "Maximum invoice",
                amountPaise = Long.MAX_VALUE, date = "2026-10-22"))
            sourceRepo.saveExpense(ExpenseInput(id = "small-expense", projectId = "small-project", description = "One paise invoice",
                amountPaise = 1, date = "2026-10-22"))
            sourceRepo.savePayment(PaymentInput(id = "max-payment", projectId = "max-project", amountPaise = Long.MAX_VALUE,
                date = "2026-10-22", allocations = listOf(PaymentAllocationInput("max-expense", Long.MAX_VALUE))))
            sourceRepo.savePayment(PaymentInput(id = "small-payment", projectId = "small-project", amountPaise = 1,
                date = "2026-10-22", allocations = listOf(PaymentAllocationInput("small-expense", 1))))
            assertTrue(sourceRepo.instalments("max-project").first().isEmpty() && sourceRepo.instalments("small-project").first().isEmpty())

            val archive = File(sourceContext.cacheDir, "cross-project.blbackup")
            val sourceStore = AttachmentStore(sourceContext, sourceRepo)
            val sourceBackups = BackupService(sourceContext, sourceRepo, sourceStore)
            val validationFailure = runCatching { sourceRepo.validateStorage() }.exceptionOrNull()
            val backupAttempt = runCatching { sourceBackups.create(Uri.fromFile(archive)) }
            assertTrue("Valid per-project records must survive global checks and backup; validation=$validationFailure, backup=${backupAttempt.exceptionOrNull()}",
                validationFailure == null && backupAttempt.isSuccess)

            val expectedTotal = BigInteger.valueOf(Long.MAX_VALUE).add(BigInteger.ONE)
            assertEquals(expectedTotal, backupAttempt.getOrThrow().financials.recordedPaise)
            assertEquals(expectedTotal, backupAttempt.getOrThrow().financials.paidPaise)
            assertEquals(BigInteger.ZERO, backupAttempt.getOrThrow().financials.outstandingPaise)
            assertTrue(Money.format(expectedTotal).endsWith("758.08"))
            val preview = sourceBackups.inspect(Uri.fromFile(archive))
            assertEquals(expectedTotal, preview.financials.recordedPaise)
            assertEquals(expectedTotal, preview.financials.paidPaise)

            val restoredRepo = LedgerRepository(targetContext).also { target = it }
            val restoredStore = AttachmentStore(targetContext, restoredRepo)
            val restoredReport = BackupService(targetContext, restoredRepo, restoredStore).restore(Uri.fromFile(archive))
            restoredRepo.validateStorage()
            assertEquals(expectedTotal, restoredReport.financials.recordedPaise)
            assertEquals(expectedTotal, restoredReport.financials.paidPaise)
            assertEquals(Long.MAX_VALUE, restoredRepo.summary("max-project").first().paidPaise)
            assertEquals(1L, restoredRepo.summary("small-project").first().paidPaise)
            assertEquals("Maximum invoice", restoredRepo.expense("max-expense")?.description)
            assertEquals("One paise invoice", restoredRepo.expense("small-expense")?.description)
        } finally {
            source?.close()
            target?.close()
            check(sourceRoot.canonicalFile.parentFile == base.cacheDir.canonicalFile && sourceRoot.name.startsWith("v7-cross-project-source-"))
            check(targetRoot.canonicalFile.parentFile == base.cacheDir.canonicalFile && targetRoot.name.startsWith("v7-cross-project-target-"))
            sourceRoot.deleteRecursively()
            targetRoot.deleteRecursively()
        }
    }

    @Test fun maximumPaymentCanBeRefundedAndReversedWithoutOverflowingHistory() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        for (allocated in listOf(false, true)) {
            val repository = LedgerRepository.inMemory(context)
            val restored = LedgerRepository.inMemory(context)
            try {
                repository.saveProject(ProjectInfo("project", "House"))
                if (allocated) repository.saveExpense(ExpenseInput(id = "invoice", projectId = "project",
                    description = "Maximum invoice", amountPaise = Long.MAX_VALUE, date = "2026-01-01"))
                repository.savePayment(PaymentInput(id = "cash", projectId = "project", amountPaise = Long.MAX_VALUE,
                    date = "2026-01-02", allocations = if (allocated) listOf(PaymentAllocationInput("invoice", Long.MAX_VALUE)) else emptyList()))
                assertEquals(Long.MAX_VALUE, repository.summary("project").first().paidPaise)
                if (allocated) {
                    repository.refundPayment("cash", 1, "One paise returned", "2026-01-03")
                    assertEquals(Long.MAX_VALUE - 1, repository.summary("project").first().paidPaise)
                    assertEquals(1L, repository.summary("project").first().outstandingPaise)
                }
                repository.reversePayment("cash", "Remaining payment reversed", "2026-01-04")
                val summary = repository.summary("project").first()
                assertEquals(0L, summary.paidPaise)
                assertEquals(0L, summary.advancePaise)
                assertEquals(if (allocated) Long.MAX_VALUE else 0L, summary.outstandingPaise)
                assertEquals(if (allocated) 3 else 2, repository.payments("project").first().size)
                restored.replaceRecords(repository.exportRecords())
                assertEquals(summary, restored.summary("project").first())
            } finally { repository.close(); restored.close() }
        }
    }

    @Test fun originalPaymentOverflowRollsBackWithoutBlockingReversal() = runBlocking<Unit> {
        val repository = LedgerRepository.inMemory(InstrumentationRegistry.getInstrumentation().targetContext)
        try {
            repository.saveProject(ProjectInfo("project", "House"))
            repository.savePayment(PaymentInput(id = "cash", projectId = "project", amountPaise = Long.MAX_VALUE, date = "2026-01-01"))
            val before = repository.exportRecords().toString()
            assertThrows(android.database.sqlite.SQLiteException::class.java) { runBlocking {
                repository.savePayment(PaymentInput(id = "overflow", projectId = "project", amountPaise = 1, date = "2026-01-02"))
            } }
            assertEquals(before, repository.exportRecords().toString())
            repository.reversePayment("cash", "Reverse maximum payment", "2026-01-03")
            assertEquals(0L, repository.summary("project").first().paidPaise)
            val corrected = repository.exportRecords().toString()
            assertThrows(android.database.sqlite.SQLiteException::class.java) { runBlocking {
                repository.savePayment(PaymentInput(id = "overflow", projectId = "project", amountPaise = 1, date = "2026-01-04"))
            } }
            assertEquals(corrected, repository.exportRecords().toString())
        } finally { repository.close() }
    }

    /** A contract's instalments are added up once, at the end of the save; that one check still refuses a sum too large to hold. */
    @Test fun aContractWhoseInstalmentsOverflowTheProjectIsRefusedWhole() = runBlocking<Unit> {
        val repository = LedgerRepository.inMemory(InstrumentationRegistry.getInstrumentation().targetContext)
        try {
            repository.saveProject(ProjectInfo("project", "House"))
            repository.saveInstalment(InstalmentInput("maximum", "project", "Maximum plan", Long.MAX_VALUE, "2026-01-01"))
            val before = repository.exportRecords().toString()
            assertThrows(android.database.sqlite.SQLiteException::class.java) { runBlocking {
                repository.saveCommitment(CommitmentInput("contract", "project", "Contract", 2, "2026-01-01", schedules = listOf(
                    InstalmentInput("one", "project", "One", 1, "2026-02-01"), InstalmentInput("two", "project", "Two", 1, "2026-03-01"))))
            } }
            assertEquals(before, repository.exportRecords().toString())
        } finally { repository.close() }
    }

    @Test fun extremeBackupRevisionCannotExhaustLaterRestores() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val databaseName = "restore-extreme-revision-${java.util.UUID.randomUUID()}.db"
        val repository = LedgerRepository(androidx.room.Room.databaseBuilder(context,
            com.constructioncost.nativeapp.data.local.LedgerDatabase::class.java, databaseName).build(), context)
        val marker = File(context.getDatabasePath(databaseName).path + ".restore-revision")
        try {
            repository.saveProject(ProjectInfo("project", "House"))
            val valid = repository.exportRecords()
            val extreme = org.json.JSONObject(valid.toString()).apply {
                getJSONArray("projects").getJSONObject(0).put("revision", Long.MAX_VALUE - 1)
            }
            repository.replaceRecords(extreme)
            assertTrue(marker.readText().toLong() < Long.MAX_VALUE)
            repository.replaceRecords(valid)
            assertEquals("House", repository.projects.first().single().name)
        } finally {
            repository.close(); context.deleteDatabase(databaseName)
            android.util.AtomicFile(marker).delete()
        }
    }

    @Test fun failedVerificationAfterWatermarkPublicationRetainsGenerationAcrossReopen() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        for (streamed in listOf(false, true)) {
            val databaseName = "restore-published-${java.util.UUID.randomUUID()}.db"
            fun open() = LedgerRepository(androidx.room.Room.databaseBuilder(context,
                com.constructioncost.nativeapp.data.local.LedgerDatabase::class.java, databaseName).build(), context)
            var repository = open()
            val marker = File(context.getDatabasePath(databaseName).path + ".restore-revision")
            val file = File.createTempFile("restore-published-", ".json", context.cacheDir)
            try {
                val empty = repository.exportRecords()
                repository.saveProject(ProjectInfo("project", "House"))
                repository.saveExpense(ExpenseInput(id = "invoice", projectId = "project", description = "Original",
                    amountPaise = 10_000, date = "2026-01-01"))
                val original = repository.exportRecords()
                suspend fun restore(records: org.json.JSONObject) {
                    if (streamed) {
                        file.writeText(records.toString())
                        repository.replaceRecordsFile(file, LedgerRepository.SNAPSHOT_VERSION)
                    } else repository.replaceRecords(records)
                }
                restore(original)
                val stale = repository.expense("invoice")!!
                restore(empty)
                val previousMarker = marker.readText().toLong()
                repository.replacementCheckpoint = { phase ->
                    if (phase == "watermark-published") throw java.io.IOException("Injected verification failure")
                }
                assertThrows(java.io.IOException::class.java) { runBlocking { restore(original) } }
                assertTrue(marker.isFile)
                assertTrue(marker.readText().toLong() > previousMarker)
                assertEquals(empty.toString(), repository.exportRecords().toString())
                repository.close(); repository = open()
                restore(original)
                assertThrows(IllegalArgumentException::class.java) { runBlocking {
                    repository.saveExpense(stale.copy(note = "Stale edit"))
                } }
                assertEquals("", repository.expense("invoice")!!.note)
                assertEquals(10_000L, repository.summary("project").first().recordedPaise)
            } finally {
                repository.close(); file.delete(); context.deleteDatabase(databaseName)
                android.util.AtomicFile(marker).delete()
            }
        }
    }

    @Test fun malformedRestoreWatermarkRejectsReplacementWithoutChangingLiveLedger() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        for (streamed in listOf(false, true)) for (invalid in listOf("not-a-revision", "-1")) {
            val databaseName = "restore-invalid-watermark-${java.util.UUID.randomUUID()}.db"
            fun open() = LedgerRepository(androidx.room.Room.databaseBuilder(context,
                com.constructioncost.nativeapp.data.local.LedgerDatabase::class.java, databaseName).build(), context)
            var repository = open()
            val watermark = android.util.AtomicFile(File(context.getDatabasePath(databaseName).path + ".restore-revision"))
            val file = File.createTempFile("restore-invalid-watermark-", ".json", context.cacheDir)
            try {
                repository.saveProject(ProjectInfo("project", "House"))
                repository.saveExpense(ExpenseInput(id = "invoice", projectId = "project", description = "Original",
                    amountPaise = 10_000, date = "2026-01-01"))
                val before = repository.exportRecords().toString()
                val candidate = org.json.JSONObject(before)
                candidate.getJSONArray("expenses").getJSONObject(0).put("amountPaise", 20_000)
                repository.validateRecords(candidate)
                file.writeText(candidate.toString())
                watermark.baseFile.writeText(invalid)
                var replacementStarted = false
                repository.replacementCheckpoint = { replacementStarted = true }
                assertThrows(IllegalArgumentException::class.java) { runBlocking {
                    if (streamed) repository.replaceRecordsFile(file, LedgerRepository.SNAPSHOT_VERSION)
                    else repository.replaceRecords(candidate)
                } }
                assertFalse(replacementStarted)
                assertEquals(before, repository.exportRecords().toString())
                assertEquals(invalid, watermark.baseFile.readText())
                repository.close(); repository = open()
                assertEquals(before, repository.exportRecords().toString())
                assertEquals(10_000L, repository.summary("project").first().recordedPaise)
            } finally {
                repository.close(); file.delete(); context.deleteDatabase(databaseName); watermark.delete()
            }
        }
    }

    @Test fun inaccessibleRestoreWatermarkCannotPublishOrReplaceLiveLedger() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        for (streamed in listOf(false, true)) {
            val databaseName = "restore-unwritable-watermark-${java.util.UUID.randomUUID()}.db"
            val blocker = File.createTempFile("restore-watermark-parent-", ".blocker", context.cacheDir)
            val unavailablePath = File(blocker, databaseName)
            val failingContext = object : android.content.ContextWrapper(context) {
                override fun getDatabasePath(name: String): File = if (name == databaseName) unavailablePath else super.getDatabasePath(name)
            }
            fun open(repositoryContext: android.content.Context) = LedgerRepository(androidx.room.Room.databaseBuilder(context,
                com.constructioncost.nativeapp.data.local.LedgerDatabase::class.java, databaseName).build(), repositoryContext)
            var repository = open(failingContext)
            val file = File.createTempFile("restore-unwritable-watermark-", ".json", context.cacheDir)
            try {
                repository.saveProject(ProjectInfo("project", "House"))
                repository.saveExpense(ExpenseInput(id = "invoice", projectId = "project", description = "Original",
                    amountPaise = 10_000, date = "2026-01-01"))
                val before = repository.exportRecords().toString()
                val candidate = org.json.JSONObject(before)
                candidate.getJSONArray("expenses").getJSONObject(0).put("amountPaise", 20_000)
                repository.validateRecords(candidate)
                file.writeText(candidate.toString())
                var replacementStarted = false
                repository.replacementCheckpoint = { replacementStarted = true }
                // A regular-file parent forces publication failure without relying on root or filesystem permissions.
                assertThrows(java.io.IOException::class.java) { runBlocking {
                    if (streamed) repository.replaceRecordsFile(file, LedgerRepository.SNAPSHOT_VERSION)
                    else repository.replaceRecords(candidate)
                } }
                assertFalse(replacementStarted)
                assertEquals(before, repository.exportRecords().toString())
                assertFalse(File(unavailablePath.path + ".restore-revision").exists())
                assertTrue(blocker.isFile)
                repository.close(); repository = open(context)
                assertEquals(before, repository.exportRecords().toString())
                assertEquals(10_000L, repository.summary("project").first().recordedPaise)
            } finally {
                repository.close(); file.delete(); blocker.delete(); context.deleteDatabase(databaseName)
                android.util.AtomicFile(File(context.getDatabasePath(databaseName).path + ".restore-revision")).delete()
            }
        }
    }

    @Test fun restoredAllocationRejectsPreRestoreCorrection() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        for (streamed in listOf(false, true)) {
            val repository = LedgerRepository.inMemory(context)
            val file = File.createTempFile("restore-allocation-", ".json", context.cacheDir)
            try {
                repository.saveProject(ProjectInfo("project", "House"))
                repository.saveExpense(ExpenseInput(id = "invoice", projectId = "project", description = "Invoice",
                    amountPaise = 10_000, date = "2026-01-01"))
                repository.savePayment(PaymentInput(id = "cash", projectId = "project", amountPaise = 4_000,
                    date = "2026-01-01", allocations = listOf(PaymentAllocationInput("invoice", 4_000))))
                val stale = repository.paymentAllocationStates("cash").single()
                val records = repository.exportRecords()
                if (streamed) {
                    file.writeText(records.toString())
                    repository.replaceRecordsFile(file, LedgerRepository.SNAPSHOT_VERSION)
                } else repository.replaceRecords(records)
                val before = repository.exportRecords().toString()
                assertThrows(IllegalArgumentException::class.java) { runBlocking {
                    repository.correctAllocation(stale.allocationId, stale.fingerprint, 1_000, null, "stale")
                } }
                assertEquals(before, repository.exportRecords().toString())
                val current = repository.paymentAllocationStates("cash").single()
                assertNotEquals(stale.fingerprint, current.fingerprint)
                repository.correctAllocation(current.allocationId, current.fingerprint, 1_000, null, "current")
                assertEquals(4_000L, repository.summary("project").first().paidPaise)
                assertEquals(1_000L, repository.summary("project").first().advancePaise)
            } finally { repository.close(); file.delete() }
        }
    }

    @Test fun sameRevisionRestoreRejectsPreRestoreEdit() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        for (streamed in listOf(false, true)) {
            val repository = LedgerRepository.inMemory(context)
            val file = File.createTempFile("restore-revision-", ".json", context.cacheDir)
            try {
                repository.saveProject(ProjectInfo("project", "House"))
                repository.saveExpense(ExpenseInput(id = "invoice", projectId = "project", description = "Original",
                    amountPaise = 10_000, date = "2026-01-01"))
                val stale = repository.expense("invoice")!!
                val records = repository.exportRecords()
                records.getJSONArray("expenses").getJSONObject(0).put("description", "Restored invoice")
                if (streamed) {
                    file.writeText(records.toString())
                    repository.replaceRecordsFile(file, LedgerRepository.SNAPSHOT_VERSION)
                } else repository.replaceRecords(records)
                assertThrows(IllegalArgumentException::class.java) { runBlocking {
                    repository.saveExpense(stale.copy(note = "Stale edit"))
                } }
                assertEquals("Restored invoice", repository.expense("invoice")!!.description)
                assertEquals(10_000L, repository.summary("project").first().recordedPaise)
                val current = repository.expense("invoice")!!
                repository.saveExpense(current.copy(note = "Fresh edit"))
                assertEquals("Fresh edit", repository.expense("invoice")!!.note)
            } finally { repository.close(); file.delete() }
        }
    }

    @Test fun repeatedRestoreAfterEmptyLedgerRejectsRetainedEdit() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        for (streamed in listOf(false, true)) for (persistent in listOf(false, true)) {
            val databaseName = "restore-empty-${java.util.UUID.randomUUID()}.db"
            fun open() = if (persistent) LedgerRepository(androidx.room.Room.databaseBuilder(context,
                com.constructioncost.nativeapp.data.local.LedgerDatabase::class.java, databaseName).build(), context)
                else LedgerRepository.inMemory(context)
            var repository = open()
            val file = File.createTempFile("restore-empty-revision-", ".json", context.cacheDir)
            try {
                val empty = repository.exportRecords()
                repository.saveProject(ProjectInfo("project", "House"))
                repository.saveExpense(ExpenseInput(id = "invoice", projectId = "project", description = "Original",
                    amountPaise = 10_000, date = "2026-01-01"))
                val original = repository.exportRecords()
                suspend fun restore(records: org.json.JSONObject) {
                    if (streamed) {
                        file.writeText(records.toString())
                        repository.replaceRecordsFile(file, LedgerRepository.SNAPSHOT_VERSION)
                    } else repository.replaceRecords(records)
                }
                restore(original)
                val stale = repository.expense("invoice")!!
                restore(empty)
                if (persistent) { repository.close(); repository = open() }
                restore(original)
                assertThrows(IllegalArgumentException::class.java) { runBlocking {
                    repository.saveExpense(stale.copy(note = "Stale edit"))
                } }
                assertEquals("", repository.expense("invoice")!!.note)
                assertEquals(10_000L, repository.summary("project").first().recordedPaise)
            } finally {
                repository.close(); file.delete()
                context.deleteDatabase(databaseName)
                android.util.AtomicFile(File(context.getDatabasePath(databaseName).path + ".restore-revision")).delete()
            }
        }
    }

    @Test fun wideUtf8RestoreAndOversizedAuditCannotCommit() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = LedgerRepository.inMemory(context)
        val file = File.createTempFile("oversized-record-", ".json", context.cacheDir)
        try {
            repository.saveProject(ProjectInfo("project", "House"))
            assertThrows(IllegalArgumentException::class.java) { runBlocking {
                repository.saveExpense(ExpenseInput(id = "oversized", projectId = "project", description = "Invoice", amountPaise = 100, date = "2026-01-01", note = "\"".repeat(500_000)))
            } }
            assertTrue(repository.expenses("project").first().isEmpty())
            assertEquals(1, repository.exportRecords().getJSONArray("audit_records").length())
            repository.saveExpense(ExpenseInput(id = "retained", projectId = "project", description = "Original", amountPaise = 100, date = "2026-01-01"))
            val malicious = repository.exportRecords()
            malicious.getJSONArray("expenses").getJSONObject(0).put("note", "अ".repeat(400_000))
            file.writeText(malicious.toString())
            assertThrows(IllegalArgumentException::class.java) { runBlocking { repository.replaceRecordsFile(file, LedgerRepository.SNAPSHOT_VERSION) } }
            assertEquals("Original", repository.expense("retained")!!.description)
            assertEquals(100L, repository.summary("project").first().recordedPaise)
        } finally { repository.close(); file.delete() }
    }
}
