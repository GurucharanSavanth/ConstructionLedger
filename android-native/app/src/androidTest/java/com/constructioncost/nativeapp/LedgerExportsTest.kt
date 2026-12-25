package com.constructioncost.nativeapp

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.constructioncost.nativeapp.data.repository.LedgerRepository
import com.constructioncost.nativeapp.domain.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.math.BigDecimal
import java.io.File
import java.util.UUID
import android.net.Uri
import android.graphics.Bitmap
import android.graphics.Paint
import android.text.TextPaint
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor

@RunWith(AndroidJUnit4::class)
class LedgerExportsTest {
    @Test fun refundedSettlementRowsNetToTheBillsSettledAmount() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = LedgerRepository.inMemory(context)
        val file = File(context.cacheDir, "csv-${UUID.randomUUID()}.csv")
        try {
            repository.saveProject(ProjectInfo("house", "House"))
            repository.saveExpense(ExpenseInput(id = "bill", projectId = "house", description = "Cement", amountPaise = 10_000, date = "2026-01-01"))
            repository.savePayment(PaymentInput(id = "cash", projectId = "house", amountPaise = 10_000, date = "2026-01-02", allocations = listOf(PaymentAllocationInput("bill", 10_000))))
            repository.refundPayment("cash", 4_000, "Returned bags", "2026-01-03")
            LedgerExports.csv(context.contentResolver, Uri.fromFile(file), repository, "house")
            val rows = file.readLines().drop(1).map { line -> Regex("\"((?:[^\"]|\"\")*)\"(?:,|$)").findAll(line).map { it.groupValues[1] }.toList() }
            val settlements = rows.filter { it[0] == "Payment allocation" }.map { BigDecimal(it[LedgerExports.csvHeader.indexOf("Allocation Amount INR")]) }
            assertEquals(BigDecimal("60.00"), settlements.fold(BigDecimal.ZERO, BigDecimal::add))
            assertTrue(settlements.contains(BigDecimal("-40.00")))
        } finally { file.delete(); repository.close() }
    }

    private suspend fun csvRows(repository: LedgerRepository): List<List<String>> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.cacheDir, "csv-${UUID.randomUUID()}.csv")
        return try {
            LedgerExports.csv(context.contentResolver, Uri.fromFile(file), repository, "house")
            file.readLines().drop(1).map { line -> Regex("\"((?:[^\"]|\"\")*)\"(?:,|$)").findAll(line).map { it.groupValues[1] }.toList() }
        } finally { file.delete() }
    }
    private fun List<String>.at(column: String) = this[LedgerExports.csvHeader.indexOf(column)]

    @Test fun aDeletedBillsCategoryIsLabelledVoidedAndAddsNothingToTheCategorySum() = runBlocking<Unit> {
        val repository = LedgerRepository.inMemory(InstrumentationRegistry.getInstrumentation().targetContext)
        try {
            repository.saveProject(ProjectInfo("house", "House"))
            repository.saveClassification(ClassificationInfo("head", "house", "Cement", "COST_HEAD"))
            listOf("gone" to 1_000_000L, "kept" to 250_000L).forEach { (id, paise) ->
                repository.saveExpense(ExpenseInput(id = id, projectId = "house", description = "Cement bags", amountPaise = paise, date = "2026-01-01",
                    classifications = listOf(ClassificationPart("head", "COST", paise))))
            }
            repository.deleteExpense("gone", 0)
            assertEquals(mapOf("Voided classification allocation" to "", "Classification allocation" to "2500.00"),
                csvRows(repository).filter { it.at("Classification") == "Cement" }.associate { it.at("Record Type") to it.at("Allocation Amount INR") })
        } finally { repository.close() }
    }

    @Test fun aCancelledContractIsMarkedArchivedAndCommitsNothing() = runBlocking<Unit> {
        val repository = LedgerRepository.inMemory(InstrumentationRegistry.getInstrumentation().targetContext)
        try {
            repository.saveProject(ProjectInfo("house", "House"))
            repository.saveCommitment(CommitmentInput(id = "roof", projectId = "house", title = "Roof work", amountPaise = 10_000_000, date = "2026-01-01"))
            repository.saveCommitment(CommitmentInput(id = "tiles", projectId = "house", title = "Tile work", amountPaise = 2_500_000, date = "2026-01-02"))
            repository.cancelCommitment("roof", 0, emptyMap())
            assertEquals(mapOf("roof" to ("" to "Archived"), "tiles" to ("25000.00" to "Active")),
                csvRows(repository).filter { it.at("Record Type") == "Commitment" }.associate { it.at("Source ID") to (it.at("Commitment INR") to it.at("Status")) })
        } finally { repository.close() }
    }

    @Test fun longProjectNamesThatShareTheirFirstWordsStayTellableApartInThePdf() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val shared = "Residential tower and commercial podium at the old market site, phase two, "
        suspend fun pages(name: String, project: String = "house", recorded: Long = 10_000): List<Bitmap> {
            val file = File(context.cacheDir, "pdf-${UUID.randomUUID()}.pdf")
            try {
                LedgerExports.pdf(context.contentResolver, Uri.fromFile(file), LedgerSummary(recordedPaise = recorded), project, name)
                return PdfRenderer(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)).use { renderer ->
                    (0 until renderer.pageCount).map { index -> renderer.openPage(index).use { page ->
                        Bitmap.createBitmap(595, 842, Bitmap.Config.ARGB_8888)
                            .also { page.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY) } } }
                }
            } finally { file.delete() }
        }
        fun same(a: List<Bitmap>, b: List<Bitmap>) = a.size == b.size && a.indices.all { a[it].sameAs(b[it]) }
        assertTrue(shared.length > 44)
        assertFalse(same(pages(shared + "north block"), pages(shared + "south block")))
        // Far longer than a page: every part of it is printed, and the figures follow it.
        val endless = "Survey plot ".repeat(800)
        val north = pages(endless + "north")
        assertTrue(north.size > 1)
        assertFalse(same(north, pages(endless + "south")))
        assertFalse(same(north, pages(endless + "north", recorded = 20_000)))
        val faces = "a" + "\uD83D\uDE00".repeat(600)
        assertFalse(same(pages(faces), pages(faces, recorded = 20_000)))
        // The same name under two projects, and names that differ only in the middle: both stay tellable apart.
        assertFalse(same(pages("House", "first"), pages("House", "second")))
        val half = "Survey plot ".repeat(80)
        assertFalse(same(pages(half + "north" + half), pages(half + "south" + half)))
    }

    @Test fun aPdfProjectNameIsPrintedWholeAndNeverOverAFigure() {
        val body = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 13f }
        val figures = List(7) { "Figure $it: 100.00 INR" }
        // Unbroken names, emoji pairs and ordinary words, from one line to several pages.
        for (name in listOf("Tower A", "W".repeat(10_000), "a" + "\uD83D\uDE00".repeat(2_000), "Survey plot ".repeat(250)) +
            (1..60).map { "M".repeat(it * 60) }) {
            val heading = "Generated 2026-01-01  |  ID house  |  $name"
            val lines = LedgerExports.pdfLines(heading, figures, body)
            assertEquals(heading, lines.dropLast(figures.size).joinToString("") { it.text })
            assertEquals(figures, lines.takeLast(figures.size).map { it.text })
            assertEquals("The figures stay on one page", 1, lines.takeLast(figures.size).map { it.page }.distinct().size)
            // Down each page without touching, none off the bottom or the right edge.
            lines.groupBy { it.page }.values.forEach { page ->
                page.zipWithNext().forEach { (above, below) -> assertTrue("$above over $below", below.baseline - above.baseline >= body.textSize) }
            }
            assertTrue(lines.all { it.baseline <= 800f && body.measureText(it.text.trimEnd()) <= 512f })
        }
    }

    @Test fun aBudgetOfZeroIsPrintedAsNotSet() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        suspend fun page(budget: Long?): Bitmap {
            val file = File(context.cacheDir, "pdf-${UUID.randomUUID()}.pdf")
            try {
                LedgerExports.pdf(context.contentResolver, Uri.fromFile(file), LedgerSummary(recordedPaise = 50_000_000, budgetPaise = budget), "house", "House")
                return PdfRenderer(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)).use { renderer -> renderer.openPage(0).use { page ->
                    Bitmap.createBitmap(595, 842, Bitmap.Config.ARGB_8888).also { page.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY) }
                } }
            } finally { file.delete() }
        }
        val notSet = page(null)
        assertTrue(page(0).sameAs(notSet))
        assertFalse(page(100).sameAs(notSet))
    }

    @Test fun failedCsvLeavesNoPartialFileBehind() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = LedgerRepository.inMemory(context)
        repository.saveProject(ProjectInfo("house", "House"))
        repository.close()
        val file = File(context.cacheDir, "csv-${UUID.randomUUID()}.csv").apply { writeText("") }
        try {
            assertTrue(runCatching { LedgerExports.csv(context.contentResolver, Uri.fromFile(file), repository, "house") }.isFailure)
            assertFalse(file.exists())
        } finally { file.delete() }
    }
    @Test fun exportKeepsCostCashSchedulesAndAuditSeparate() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = LedgerRepository.inMemory(context)
        try {
            repository.saveProject(ProjectInfo("house", "House"))
            repository.saveProject(ProjectInfo("other", "Other project"))
            repository.saveExpense(ExpenseInput(id = "cement", projectId = "house", description = "Cement", amountPaise = 1850000,
                date = "2026-01-02", lines = listOf(ExpenseLineInput("cement-line", "Cement", 1850000, nature = "Material"))))
            repository.saveExpense(ExpenseInput(id = "private", projectId = "other", description = "Other project expense", amountPaise = 9900, date = "2026-01-02"))
            repository.savePayment(PaymentInput(id = "payment", projectId = "house", amountPaise = 400000, date = "2026-01-03",
                allocations = listOf(PaymentAllocationInput("cement", 400000))))
            repository.saveCommitment(CommitmentInput(id = "agreement", projectId = "house", title = "Labour agreement", amountPaise = 2500000, date = "2026-02-01",
                schedules = listOf(InstalmentInput("future", "house", "Future work", 2500000, "2026-02-01", "agreement"))))
            val file = File(context.cacheDir, "csv-${UUID.randomUUID()}.csv")
            val progress = mutableListOf<String>()
            val rows = try {
                LedgerExports.csv(context.contentResolver, Uri.fromFile(file), repository, "house", progress::add)
                file.readLines().drop(1).map { line ->
                    Regex("\"((?:[^\"]|\"\")*)\"(?:,|$)").findAll(line).map { it.groupValues[1].replace("\"\"", "\"") }.toList()
                }
            } finally { file.delete() }
            assertEquals("Exporting CSV rows", progress.first())
            assertTrue(progress.contains("Exporting CSV rows: ${rows.size}"))
            assertEquals("Flushing CSV file", progress.last())
            fun values(column: String) = rows.map { it[LedgerExports.csvHeader.indexOf(column)] }.filter(String::isNotBlank).map(::BigDecimal)
            assertEquals(BigDecimal("18500.00"), values("Recorded Cost INR").fold(BigDecimal.ZERO, BigDecimal::add))
            assertEquals(BigDecimal("4000.00"), values("Cash Outflow INR").fold(BigDecimal.ZERO, BigDecimal::add))
            assertEquals(BigDecimal("14500.00"), values("Outstanding INR").single())
            assertEquals(BigDecimal("25000.00"), values("Planned Amount INR").single())
            assertEquals(BigDecimal("25000.00"), values("Commitment INR").single())
            assertTrue(rows.any { it.first() == "Audit" })
            assertTrue(rows.any { it.first() == "Payment allocation" })
            assertFalse(rows.any { it[1] == "private" })
        } finally { repository.close() }
    }

    @Test fun spreadsheetFormulaTextIsEscaped() {
        assertEquals("\"'=SUM(A1:A2)\"", LedgerExports.csvCell("=SUM(A1:A2)"))
        assertEquals("\"'  @command\"", LedgerExports.csvCell("  @command"))
        assertEquals("\"a\"\"b\"", LedgerExports.csvCell("a\"b"))
        assertEquals("\"-4000.00\"", LedgerExports.csvCell("-4000.00"))
    }
}
