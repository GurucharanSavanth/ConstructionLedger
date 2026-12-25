package com.constructioncost.nativeapp.data.repository

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.constructioncost.nativeapp.data.local.LedgerDatabase
import com.constructioncost.nativeapp.domain.*
import com.constructioncost.nativeapp.ui.EntryDraft
import com.constructioncost.nativeapp.ui.LedgerViewModel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ReadModelsTest {
    @Test fun projectSearchFindsNotesAndInvoiceDetailsWithoutLeakingOtherProjects() = runBlocking<Unit> {
        val repository = LedgerRepository.inMemory(InstrumentationRegistry.getInstrumentation().targetContext)
        try {
            repository.saveProject(ProjectInfo("project", "Build"))
            repository.saveProject(ProjectInfo("other", "Other"))
            repository.saveNote(ActivityNote("note", "project", "Daily work", "2026-11-10", "mesh delivery"))
            repository.saveNote(ActivityNote("private", "other", "Daily work", "2026-11-10", "mesh delivery"))
            repository.saveExpense(ExpenseInput(id="bill",projectId="project",description="Delivery",amountPaise=12345,date="2026-11-10",invoiceNumber="INV-5831",
                lines=listOf(ExpenseLineInput(description="Galvanized mesh",amountPaise=12345))))
            assertEquals(listOf("note"), repository.activity("project",query="mesh delivery").first().map { it.id })
            for (term in listOf("INV-5831", "Galvanized mesh")) {
                val matches = repository.activity("project",query=term,expenseFilter=ExpenseFilter(query=term)).first()
                assertEquals(listOf("bill"), matches.map { it.id })
                assertEquals(12345L, matches.single().amountPaise)
            }
        } finally { repository.close() }
    }
    @Test fun searchReadsImportedEvidenceButNotWhatTheAppWroteOnALine() = runBlocking<Unit> {
        val repository = LedgerRepository.inMemory(InstrumentationRegistry.getInstrumentation().targetContext)
        try {
            repository.saveProject(ProjectInfo("project", "Build"))
            repository.saveClassification(ClassificationInfo("stage", "project", "Electrical", "STAGE"))
            // Quantity and rate, as the form saves it: the line keeps the whole draft, whose keys include "WORK", "rate" and "kind".
            repository.saveExpense(LedgerViewModel.expense(EntryDraft.fresh("project", "Purchase").with("description", "Steel rods")
                .with("mode", "CALCULATED").with("quantity", "10").with("rate", "500").with("WORK", "stage").with("changedWORK", "true")))
            repository.saveExpense(ExpenseInput(id = "carpentry", projectId = "project", description = "Carpentry work", amountPaise = 200_000, date = "2026-01-02"))
            fun imported(id: String, evidence: String) = ExpenseInput(id = id, projectId = "project", description = "Old $id", amountPaise = 90_000, date = "2026-01-03",
                lines = listOf(ExpenseLineInput("legacy:bill:$id:line:0", "Old $id", 90_000, legacyJson = evidence)))
            repository.saveExpense(imported("sand", "{\"label\":\"Old sand\",\"unit\":\"brass\"}"))
            // A category picked in the app is written into the imported line's evidence.
            repository.saveExpense(imported("tiles", "{\"label\":\"Old tiles\",\"_nativeClassifications\":{\"WORK\":\"stage\"}}"))
            val work = ExpenseFilter(query = "work")
            assertEquals(listOf("carpentry"), repository.expenses("project", work).first().map { it.id })
            assertEquals(ExpenseSummary(1, 200_000L, 0L, 200_000L), repository.filteredExpenseSummary("project", work).first())
            for (key in listOf("rate", "purchase", "native")) assertEquals(key, emptyList<String>(), repository.expenses("project", ExpenseFilter(query = key)).first().map { it.id })
            assertEquals(listOf("sand"), repository.expenses("project", ExpenseFilter(query = "brass")).first().map { it.id })
        } finally { repository.close() }
    }
    @Test fun aCorrectedPaymentCountsOnceAmongThePayments() = runBlocking<Unit> {
        val repository = LedgerRepository.inMemory(InstrumentationRegistry.getInstrumentation().targetContext)
        try {
            repository.saveProject(ProjectInfo("project", "Build"))
            repository.saveExpense(ExpenseInput(id = "bill", projectId = "project", description = "Bricks", amountPaise = 500_000, date = "2026-01-01"))
            repository.savePayment(PaymentInput(id = "first", projectId = "project", amountPaise = 100_000, date = "2026-01-02", reference = "Brick transfer",
                allocations = listOf(PaymentAllocationInput("bill", 100_000))))
            repository.replacePayment("first", repository.paymentEditState("first").fingerprint, 120_000, "2026-01-02", null, "Brick transfer", "", "Wrong amount", "edit")
            // The reversal's own words are the reason, so a search has to find it by the payment it takes back.
            for (filter in listOf(ExpenseFilter(fromDate = "2026-01-01", toDate = "2026-01-31"), ExpenseFilter(query = "Brick transfer"))) {
                val rows = repository.journal("project", filter, recordType = "PAYMENT", includeAudits = false).first().map { it.event }
                assertEquals(listOf(-100_000L, 100_000L, 120_000L), rows.mapNotNull { it.amountPaise }.sorted())
                assertEquals(listOf("PAYMENT", "PAYMENT", "REVERSAL"), rows.map { it.type }.sorted())
            }
        } finally { repository.close() }
    }
    @Test fun searchesTreatSqlWildcardsAsLiteralText() = runBlocking<Unit> {
        val repository = LedgerRepository.inMemory(InstrumentationRegistry.getInstrumentation().targetContext)
        try {
            repository.saveProject(ProjectInfo("project", "Build"))
            repository.saveExpense(ExpenseInput(id = "literal", projectId = "project", description = "Tax 5% item_!", amountPaise = 12345, date = "2026-10-23"))
            repository.saveExpense(ExpenseInput(id = "plain", projectId = "project", description = "Tax 50 item other", amountPaise = 67890, date = "2026-10-23"))
            for (search in listOf("%", "_", "!")) {
                assertEquals(listOf("literal"), repository.expenses("project", ExpenseFilter(query = search)).first().map { it.id })
                assertEquals(listOf("literal"), repository.activity("project", query = search).first().filter { it.type == "EXPENSE" }.map { it.id })
            }
            assertEquals(listOf("literal"), repository.projectAudits("project", search = "%").first()
                .filter { it.recordType == "expenses" }.map { it.recordId })
        } finally { repository.close() }
    }
    @Test fun streamedInspectionAndReplacementReportBoundedRecordProgress() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = Room.inMemoryDatabaseBuilder(context, LedgerDatabase::class.java).build()
        val repository = LedgerRepository(database, context)
        val file = File(context.cacheDir, "progress-${UUID.randomUUID()}.json")
        try {
            repository.saveProject(ProjectInfo("project", "Build"))
            database.openHelper.writableDatabase.apply {
                beginTransaction()
                try {
                    repeat(1001) { index -> execSQL("INSERT INTO activity_entries VALUES(?, 'project', 'Work', '2026-10-23', '', 0)", arrayOf("note-$index")) }
                    setTransactionSuccessful()
                } finally { endTransaction() }
            }
            repository.exportRecordsTo(file)
            val inspection = mutableListOf<Int>()
            repository.inspectRecordsFile(file, LedgerRepository.SNAPSHOT_VERSION, inspection::add)
            assertEquals(listOf(1000, 1003), inspection)
            val replacement = mutableListOf<Int>()
            repository.replaceInspectedRecordsFile(file, LedgerRepository.SNAPSHOT_VERSION, onProgress = replacement::add)
            assertEquals(listOf(1000, 1003), replacement)
            assertEquals(1001, repository.notes("project").first().size)
        } finally { repository.close(); file.delete() }
    }

    @Test fun journalUnicodeIdsKeepSqliteOrderWithoutRepeatingNextPage() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = Room.inMemoryDatabaseBuilder(context, LedgerDatabase::class.java).build()
        val repository = LedgerRepository(database, context)
        try {
            repository.saveProject(ProjectInfo("project", "Build"))
            val ids = listOf("\uE000", "\uD83D\uDE00")
            ids.forEach { repository.saveNote(ActivityNote(it, "project", "Work", "2026-10-22", "Fixture")) }
            database.openHelper.writableDatabase.execSQL("UPDATE audit_records SET createdAt=1000")
            val page = repository.journal("project", ExpenseFilter(), includeAudits = false, limit = 2).first()
            assertEquals(ids, page.map { it.event.id })
            val last = page.last().event
            val next = repository.journal("project", ExpenseFilter(), includeAudits = false, limit = 2,
                before = ActivityCursor(last.recordedAt, last.type, last.id)).first()
            assertTrue(next.isEmpty())
        } finally { repository.close() }
    }

    @Test fun lastEnteredSkipsAnyNumberOfFilesAndRanksByFirstSave() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = Room.inMemoryDatabaseBuilder(context, LedgerDatabase::class.java).build()
        val repository = LedgerRepository(database, context)
        val sql = database.openHelper.writableDatabase
        suspend fun entered(project: String = "project") = repository.lastEntered(project).first().map { Triple(it.type, it.id, it.recordedAt) }
        try {
            repository.saveProject(ProjectInfo("project", "Build"))
            repository.saveProject(ProjectInfo("other", "Other"))
            assertEquals(emptyList<Any>(), entered())
            repository.saveNote(ActivityNote("edited", "project", "Edited since", "2026-10-22", ""))
            repository.saveExpense(ExpenseInput(id = "bill", projectId = "project", description = "Bricks", amountPaise = 12_345, date = "2026-10-22"))
            repository.saveExpense(ExpenseInput(id = "deleted", projectId = "project", description = "Deleted", amountPaise = 100, date = "2026-10-22"))
            repository.deleteExpense("deleted", repository.expenseRow("deleted")!!.revision)
            repository.savePayment(PaymentInput(id = "paid", projectId = "project", amountPaise = 500, date = "2026-10-22"))
            repository.saveNote(ActivityNote("elsewhere", "other", "Elsewhere", "2026-10-22", ""))
            sql.execSQL("UPDATE audit_records SET createdAt=CASE recordId WHEN 'edited' THEN 1000 WHEN 'bill' THEN 5000 WHEN 'paid' THEN 5000 ELSE 9000 END")
            // An old entry saved again is still old.
            sql.execSQL("INSERT INTO audit_records VALUES('edit','activity_entries','edited','SAVE','null','null',8000)")
            sql.beginTransaction()
            try {
                repeat(600) { index ->
                    sql.execSQL("INSERT INTO attachments(id,projectId,name,mimeType,size,sha256,storageName,createdAt,revision,parentId) VALUES(?,'project','Photo','image/jpeg',1,?,?,9000,0,NULL)",
                        arrayOf<Any?>("file-$index", "a".repeat(64), "file-$index.bin"))
                    sql.execSQL("INSERT INTO audit_records VALUES(?,'attachments',?,'SAVE','null','null',9000)", arrayOf<Any?>("file-audit-$index", "file-$index"))
                }
                sql.setTransactionSuccessful()
            } finally { sql.endTransaction() }
            assertEquals(listOf(Triple("EXPENSE", "bill", 5000L), Triple("PAYMENT", "paid", 5000L)), entered())
            assertEquals(12_345L, repository.lastEntered("project").first().first().amountPaise)
            assertEquals(listOf(Triple("NOTE", "elsewhere", 9000L)), entered("other"))

            // Entries saved at the same moment follow their ids, however many there are.
            sql.beginTransaction()
            try {
                (599 downTo 0).forEach { index ->
                    val id = "note-%03d".format(index)
                    sql.execSQL("INSERT INTO activity_entries VALUES(?,'project','Work','2026-10-22','',0)", arrayOf<Any?>(id))
                    sql.execSQL("INSERT INTO audit_records VALUES(?,'activity_entries',?,'SAVE','null','null',7000)", arrayOf<Any?>("audit-$id", id))
                }
                sql.setTransactionSuccessful()
            } finally { sql.endTransaction() }
            assertEquals(listOf(Triple("NOTE", "note-000", 7000L), Triple("NOTE", "note-001", 7000L)), entered())

            // A record that was never logged counts from its own date: 2026-10-23 at midnight UTC.
            sql.execSQL("INSERT INTO activity_entries VALUES('unlogged','project','Work','2026-10-23','',0)")
            assertEquals(listOf(Triple("NOTE", "unlogged", 1_792_713_600_000L), Triple("NOTE", "note-000", 7000L)), entered())
        } finally { repository.close() }
    }

    @Test fun upcomingWindowMovesWithoutAnyLedgerWrite() = runBlocking<Unit> {
        val repository = LedgerRepository.inMemory(InstrumentationRegistry.getInstrumentation().targetContext)
        try {
            repository.saveProject(ProjectInfo("project", "Build"))
            repository.saveInstalment(InstalmentInput("today", "project", "Today", 1_000, "2026-10-22"))
            repository.saveInstalment(InstalmentInput("edge", "project", "Thirty days", 2_000, "2026-11-21"))
            repository.saveInstalment(InstalmentInput("tomorrow-edge", "project", "Next edge", 4_000, "2026-11-22"))
            assertEquals(3_000L, repository.summary("project", LocalDate.parse("2026-10-22")).first().upcomingPaise)
            assertEquals(6_000L, repository.summary("project", LocalDate.parse("2026-10-23")).first().upcomingPaise)
        } finally { repository.close() }
    }

    @Test fun journalPagesKeepCombinedTimestampTypeAndIdOrderAcrossTiesAndNewerInserts() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = Room.inMemoryDatabaseBuilder(context, LedgerDatabase::class.java).build()
        val repository = LedgerRepository(database, context)
        try {
            repository.saveProject(ProjectInfo("project", "Build"))
            repository.saveProject(ProjectInfo("other", "Other project"))
            repeat(9) { index ->
                val id = "record-$index"
                repository.saveNote(ActivityNote(id, "project", "Work $index", "2026-10-22", "Fixture"))
                repository.savePayment(PaymentInput(id = id, projectId = "project", amountPaise = 100, date = "2026-10-22"))
            }
            database.openHelper.writableDatabase.execSQL("UPDATE audit_records SET id='audit-'||recordType||'-'||recordId,createdAt=1000")
            val actual = mutableListOf<String>()
            var before: ActivityCursor? = null
            var pageCount = 0
            while (true) {
                val page = repository.journal("project", ExpenseFilter(), limit = 4, before = before).first()
                assertTrue(page.size <= 4)
                if (page.isEmpty()) break
                actual += page.map { "${it.event.type}:${it.event.id}" }
                val last = page.last().event
                before = ActivityCursor(last.recordedAt, last.type, last.id)
                if (pageCount++ == 0) repository.saveNote(ActivityNote("newer", "project", "New work", "2026-10-22", "After first page"))
                check(pageCount < 20) { "Journal cursor did not advance" }
            }
            val expected = (0..8).map { "AUDIT:audit-activity_entries-record-$it" } +
                (0..8).map { "AUDIT:audit-payments-record-$it" } + "AUDIT:audit-projects-project" +
                (0..8).map { "NOTE:record-$it" } + (0..8).map { "PAYMENT:record-$it" }
            assertEquals(37, actual.size)
            assertEquals(expected, actual)
            assertEquals(actual.size, actual.distinct().size)
            val filtered = repository.journal("project", ExpenseFilter(query = "Work 2"), recordType = "NOTE", includeAudits = false).first()
            assertEquals(listOf("record-2"), filtered.map { it.event.id })
        } finally { repository.close() }
    }
}
