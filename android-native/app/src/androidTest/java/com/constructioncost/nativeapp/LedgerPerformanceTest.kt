package com.constructioncost.nativeapp

import android.content.ContextWrapper
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.constructioncost.nativeapp.data.export.ProjectWorkbookExport
import com.constructioncost.nativeapp.data.local.LedgerDatabase
import com.constructioncost.nativeapp.data.repository.LedgerRepository
import com.constructioncost.nativeapp.data.backup.BackupReport
import com.constructioncost.nativeapp.data.backup.BackupService
import com.constructioncost.nativeapp.platform.files.AttachmentStore
import com.constructioncost.nativeapp.platform.files.DocumentPolicy
import com.constructioncost.nativeapp.domain.ExpenseFilter
import com.constructioncost.nativeapp.domain.ExpenseInput
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
@SeparateVerification
class LedgerPerformanceTest {
    @Test fun tenThousandExpenses() = exercise(10000, backup = true)
    @Test fun hundredThousandExpenses() = exercise(100000, backup = true)

    private fun exercise(count: Int, backup: Boolean) = runBlocking(Dispatchers.IO) {
        val expectedPaise = when (count) { 10000 -> 1_000_000L; 100000 -> 10_000_000L; else -> error("Unknown fixture size") }
        val original = InstrumentationRegistry.getInstrumentation().targetContext
        val sandbox = File(original.cacheDir, "stress-${UUID.randomUUID()}").apply { check(mkdirs()) }
        val context = object : ContextWrapper(original) {
            override fun getFilesDir() = File(sandbox, "files").apply { mkdirs() }
            override fun getCacheDir() = File(sandbox, "cache").apply { mkdirs() }
        }
        // On disk with the production journal and sync settings; an in-memory database hides both costs.
        val database = Room.databaseBuilder(context, LedgerDatabase::class.java, File(sandbox, "ledger.db").absolutePath)
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING).addCallback(LedgerDatabase.DURABILITY_CALLBACK).build()
        val repo = LedgerRepository(database, context)
        try {
            val sql = database.openHelper.writableDatabase
            val started = SystemClock.elapsedRealtime()
            sql.beginTransaction()
            try {
                sql.execSQL("INSERT INTO projects VALUES('stress','Synthetic house',0,0)")
                repeat(1000) { index ->
                    sql.execSQL("INSERT INTO classifications VALUES(?, 'stress', ?, 'STAGE', NULL, ?, 0, '')",
                        arrayOf<Any?>("stage-$index", "Stage $index", index))
                }
                val expense = sql.compileStatement("INSERT INTO expenses(id,projectId,description,amountPaise,date,vendorId,note,mode,calculationJson,revision,voided,commitmentId,instalmentId,idempotencyKey,requestJson) VALUES(?, 'stress', ?, 100, '2026-01-01', NULL, '', 'DIRECT_AMOUNT', '', 0, 0, NULL, NULL, ?, '{}')")
                val line = sql.compileStatement("INSERT INTO expense_lines VALUES(?, ?, 'Synthetic item', 100, 'DIRECT_AMOUNT', NULL, NULL, '1', 'unit', 'unit', '', 'Material')")
                val allocation = sql.compileStatement("INSERT INTO classification_allocations VALUES(?, ?, ?, 'WORK', 100)")
                // As long as a real saved bill's entry: short rows hide what reading the change log costs.
                val note = "x".repeat(1150)
                val audit = sql.compileStatement("INSERT INTO audit_records VALUES(?, 'expenses', ?, 'SAVE', 'null', '{\"amountPaise\":100,\"projectId\":\"stress\",\"note\":\"$note\"}', ?)")
                try {
                    repeat(count) { index ->
                        val id = "expense-$index"
                        expense.bindString(1, id); expense.bindString(2, "Expense $index"); expense.bindString(3, id); expense.executeInsert()
                        line.bindString(1, "line-$index"); line.bindString(2, id); line.executeInsert()
                        allocation.bindString(1, "class-$index"); allocation.bindString(2, id); allocation.bindString(3, "stage-${index % 1000}"); allocation.executeInsert()
                        audit.bindString(1, "audit-$index"); audit.bindString(2, id); audit.bindLong(3, index.toLong()); audit.executeInsert()
                    }
                } finally { expense.close(); line.close(); allocation.close(); audit.close() }
                sql.setTransactionSuccessful()
            } finally { sql.endTransaction() }
            Log.i("BuildLedgerPerformance", "$count expenses | insert | ${SystemClock.elapsedRealtime() - started} ms")
            suspend fun measure(label: String, action: suspend () -> Unit): Long {
                val time = SystemClock.elapsedRealtime(); action()
                val elapsed = SystemClock.elapsedRealtime() - time
                Log.i("BuildLedgerPerformance", "$count expenses | $label | $elapsed ms")
                return elapsed
            }
            fun logMillis(label: String, millis: Long) { Log.i("BuildLedgerPerformance", "$count expenses | $label | $millis ms") }
            // One output's own time: opening it, the writes and the close. Reading the source is not counted.
            class Writes { var nanos = 0L; fun <T> timed(action: () -> T): T { val start = System.nanoTime(); return action().also { nanos += System.nanoTime() - start } } }
            fun Writes.copy(source: InputStream, out: OutputStream) {
                val buffer = ByteArray(8192)
                while (true) { val read = source.read(buffer); if (read < 0) break; timed { out.write(buffer, 0, read) } }
            }
            // BackupReport.phaseMillis times each stage inside the service; a missing stage fails the run instead of dropping the evidence.
            fun phases(operation: String, report: BackupReport, vararg required: String) {
                assertTrue("$operation did not report ${required.toList()}: ${report.phaseMillis}, warnings ${report.warnings}", report.phaseMillis.keys.containsAll(required.toList()))
                report.phaseMillis.forEach { (phase, ms) -> logMillis("$operation phase: $phase", ms) }
            }
            measure("startup validateStorage") { repo.validateStorage() }
            measure("journal first page") { repo.journal("stress", ExpenseFilter()).first() }
            measure("dashboard") { val summary = repo.summary("stress").first(); assertEquals(expectedPaise, summary.recordedPaise); assertEquals(0L, summary.paidPaise); assertEquals(expectedPaise, summary.outstandingPaise); assertEquals(0L, summary.advancePaise) }
            measure("last history page") { assertEquals(75, repo.expenses("stress", limit = 75, offset = count - 75).first().size) }
            measure("search") { assertEquals("expense-${count - 1}", repo.expenses("stress", ExpenseFilter(query = "Expense ${count - 1}")).first().single().id) }
            measure("1000-node drilldown") { assertEquals(expectedPaise, repo.insights("stress").first().sumOf { it.amountPaise }) }
            var csvHash = ""
            measure("streamed CSV") {
                val file = File(context.cacheDir, "ledger.csv")
                LedgerExports.csv(context.contentResolver, Uri.fromFile(file), repo, "stress")
                assertTrue(file.length() > 0)
                csvHash = DocumentPolicy.sha256(file)
            }
            val repeatedCsv = File(context.cacheDir, "ledger-repeat.csv")
            // The export announces each phase as it starts, so the gaps between announcements are the phase times (this run is warm).
            val csvMarks = mutableMapOf<String, Long>()
            LedgerExports.csv(context.contentResolver, Uri.fromFile(repeatedCsv), repo, "stress") { message -> if (message !in csvMarks) csvMarks[message] = SystemClock.elapsedRealtime() }
            val csvEnd = SystemClock.elapsedRealtime()
            assertEquals(csvHash, DocumentPolicy.sha256(repeatedCsv))
            val csvFlushStart = csvMarks.getValue("Flushing CSV file")
            val csvRowsMillis = csvFlushStart - csvMarks.getValue("Exporting CSV rows")
            logMillis("CSV phase: rows (database walk + formatting + buffered writes)", csvRowsMillis)
            logMillis("CSV phase: flush and close the destination", csvEnd - csvFlushStart)
            // The same database walk on the same rows, straight after and as warm.
            val rowsOnlyMillis = measure("export rows only") { repo.forEachExportRow("stress") { _, _ -> } }
            // The same bytes written to a destination alone, opened and filled as the export does.
            val csvCopy = File(context.cacheDir, "ledger-copy.csv")
            val csvWrites = Writes()
            csvWrites.run {
                val out = timed { context.contentResolver.openOutputStream(Uri.fromFile(csvCopy), "wt")!! }
                repeatedCsv.inputStream().use { copy(it, out) }
                timed { out.close() }
            }
            val csvWriteMillis = csvWrites.nanos / 1_000_000
            logMillis("CSV bytes to the destination alone", csvWriteMillis)
            assertEquals(repeatedCsv.length(), csvCopy.length())
            assertTrue(csvCopy.delete())
            // What is left of the CSV rows phase after the database walk and the destination write are taken out.
            logMillis("CSV formatting (derived: rows phase - export rows only - destination write)", csvRowsMillis - rowsOnlyMillis - csvWriteMillis)
            if (backup) {
                val store = AttachmentStore(context, repo)
                val originals = mutableMapOf<String, String>()
                repeat(1000) { index ->
                    val file = File(store.root, "document-$index.bin").apply { writeText("Synthetic receipt $index") }
                    originals[file.name] = DocumentPolicy.sha256(file)
                    sql.execSQL("INSERT INTO attachments(id,projectId,name,mimeType,size,sha256,storageName,createdAt,revision,parentId) VALUES(?, 'stress', ?, 'text/plain', ?, ?, ?, 1, 0, NULL)",
                        arrayOf<Any?>("document-$index", "Receipt $index", file.length(), originals.getValue(file.name), file.name))
                }
                measure("verified project XLSX export with 1000 originals") {
                    // This export only announces each step, so the stages are the gaps between announcements.
                    val steps = mutableListOf<Pair<String, Long>>()
                    val begin = SystemClock.elapsedRealtime()
                    val projectArchive = ProjectWorkbookExport.create(context.cacheDir, repo, store, "stress") { steps += it to SystemClock.elapsedRealtime() }
                    val end = SystemClock.elapsedRealtime()
                    val workbook = File(context.cacheDir, "workbook-only.xlsx")
                    try {
                        val workbookDone = steps.first { it.first.startsWith("Verifying original ") }.second
                        val originalsDone = steps.first { it.first == "Verifying completed project package" }.second
                        logMillis("project XLSX stage: workbook (database walk + formatting, then the workbook zipped and hashed)", workbookDone - begin)
                        logMillis("project XLSX stage: originals (ZIP + hashing)", originalsDone - workbookDone)
                        logMillis("project XLSX stage: package verification (read-back + hashing)", end - originalsDone)
                        val entries = ZipFile(projectArchive).use { zip -> zip.entries().asSequence().count() }
                        assertEquals(1005, entries)
                        // The workbook stage again, one part at a time, on the rows and the workbook it has just produced.
                        ZipFile(projectArchive).use { zip -> zip.getInputStream(zip.getEntry("workbook.xlsx")).use { input -> workbook.outputStream().use { input.copyTo(it) } } }
                        val walk = measure("workbook part: database walk") { repo.forEachExportRow("stress") { _, _ -> } }
                        fun deflated(label: String, sources: List<Pair<String, () -> InputStream>>): Long {
                            val target = File(context.cacheDir, "part.zip")
                            val writes = Writes()
                            val out = writes.timed { ZipOutputStream(target.outputStream().buffered(64 * 1024)) }
                            sources.forEach { (name, open) ->
                                writes.timed { out.putNextEntry(ZipEntry(name)) }
                                open().use { writes.copy(it, out) }
                                writes.timed { out.closeEntry() }
                            }
                            writes.timed { out.close() }
                            assertTrue(target.delete())
                            return (writes.nanos / 1_000_000).also { logMillis(label, it) }
                        }
                        val compression = ZipFile(workbook).use { sheets ->
                            deflated("workbook part: compressing its sheets", sheets.entries().asSequence().toList().map { entry -> entry.name to { sheets.getInputStream(entry) } })
                        }
                        val packaging = deflated("workbook part: zipping it into the package", listOf("workbook.xlsx" to { workbook.inputStream() }))
                        val hashing = measure("workbook part: hashing it") { DocumentPolicy.sha256(workbook) }
                        logMillis("workbook part: formatting (derived: workbook stage - walk - compression - zipping - hashing)",
                            workbookDone - begin - walk - compression - packaging - hashing)
                        Log.i("BuildLedgerPerformance", "$count expenses | project XLSX package | ${projectArchive.length()} bytes | $entries entries")
                    } finally { workbook.delete(); assertTrue(projectArchive.delete()) }
                }
                fun expenseAuditCount(): Long = sql.query("SELECT COUNT(*) FROM audit_records a JOIN expenses e ON e.id=a.recordId WHERE a.recordType='expenses' AND e.projectId='stress'").use { cursor ->
                    assertTrue(cursor.moveToFirst()); cursor.getLong(0)
                }
                assertEquals(count.toLong(), expenseAuditCount())
                val service = BackupService(context, repo, store)
                val archive = Uri.fromFile(File(context.cacheDir, "backup.zip"))
                measure("backup with1000 originals") {
                    val report = service.create(archive); assertEquals(count, report.counts["expenses"]); assertEquals(1000, report.fileCount)
                    // Records read, originals hashed, archive zipped, destination written, destination read back and hashed.
                    phases("backup", report, "Reading ledger records", "Verifying original documents", "Writing backup archive", "Saving backup file", "Verifying saved backup")
                }
                measure("verified restore with1000 originals") {
                    val report = service.restore(archive); assertEquals(count, report.counts["expenses"]); assertEquals(1000, report.fileCount)
                    phases("restore", report, "Extracting backup", "Verifying restored documents", "Installing original documents")
                }
                val restored = repo.summary("stress").first()
                assertEquals(expectedPaise, restored.recordedPaise)
                assertEquals(0L, restored.paidPaise)
                assertEquals(expectedPaise, restored.outstandingPaise)
                assertEquals(0L, restored.advancePaise)
                assertEquals(count.toLong(), expenseAuditCount())
                originals.forEach { (name, hash) -> assertEquals(name, hash, DocumentPolicy.sha256(File(store.root, name))) }
                measure("save one expense") { repo.saveExpense(ExpenseInput(id = "extra", projectId = "stress", description = "Extra", amountPaise = 100, date = "2026-01-01")) }
                // Diagnostics, last so they cannot skew the phases above: the originals on their own,
                // and how long a save waits while a slow destination holds the export's transaction open.
                measure("hashing the 1000 originals alone") { originals.keys.forEach { DocumentPolicy.sha256(File(store.root, it)) } }
                measure("ZIP of the 1000 originals alone") {
                    val zipFile = File(context.cacheDir, "originals-only.zip")
                    ZipOutputStream(zipFile.outputStream().buffered(64 * 1024)).use { zip ->
                        originals.keys.forEach { name -> zip.putNextEntry(ZipEntry(name)); File(store.root, name).inputStream().use { it.copyTo(zip) }; zip.closeEntry() }
                    }
                    assertTrue(zipFile.delete())
                }
                if (count == 10000) {
                    val reading = CompletableDeferred<Unit>()
                    var first = true
                    // The consumer runs on Room's transaction thread: signal and sleep, never call back into Room.
                    val slowExport = async { repo.forEachExportRow("stress") { _, _ -> if (first) { first = false; reading.complete(Unit); Thread.sleep(3000) } } }
                    withTimeout(60_000) {
                        reading.await()
                        measure("save during an export stalled for 3 s") { repo.saveExpense(ExpenseInput(projectId = "stress", description = "Saved during export", amountPaise = 100, date = "2026-01-01")) }
                        slowExport.await()
                    }
                }
            }
        } finally { repo.close(); sandbox.deleteRecursively() }
    }
}
