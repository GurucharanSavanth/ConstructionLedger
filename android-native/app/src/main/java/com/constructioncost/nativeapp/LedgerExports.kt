package com.constructioncost.nativeapp

import android.content.ContentResolver
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.provider.DocumentsContract
import android.text.StaticLayout
import android.text.TextPaint
import com.constructioncost.nativeapp.domain.Money
import com.constructioncost.nativeapp.domain.LedgerSummary
import com.constructioncost.nativeapp.data.repository.LedgerRepository
import com.constructioncost.nativeapp.platform.OperationProgress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate

object LedgerExports {
    suspend fun csv(resolver: ContentResolver, target: Uri, repository: LedgerRepository, projectId: String, onProgress: (String) -> Unit = {}) = withContext(Dispatchers.IO) {
        val progress = OperationProgress("CSV export", onProgress)
        progress.phase("Exporting CSV rows")
        var count = 0
        writing(resolver, target) { stream -> stream.bufferedWriter(Charsets.UTF_8).use { output ->
            output.write("\uFEFF")
            output.appendLine(csvHeader.joinToString(",", transform = ::csvCell))
            repository.forEachExportRow(projectId) { table, row ->
                val label = when (table) {
                    "expenses" -> "Expense settlement"; "expense_lines" -> if (row.optBoolean("_voided")) "Voided expense line" else "Expense line"; "payments" -> row.getString("kind")
                    "instalments" -> "Instalment"; "commitments" -> "Commitment"; "payment_allocations" -> "Payment allocation"
                    "classification_allocations" -> if (row.optBoolean("_voided")) "Voided classification allocation" else "Classification allocation"; "audit_records" -> "Audit"; "import_records" -> "Migration evidence"
                    else -> table
                }
                val fields = mutableMapOf("Record Type" to label, "Source ID" to row.getString("id"),
                    "Date" to row.optString("date", row.optString("dueDate", row.optString("_expenseDate"))),
                    "Description" to row.optString("description", row.optString("title", row.optString("name"))),
                    "Supplier" to row.optString("_vendorName"), "Evidence JSON" to row.toString())
                when (table) {
                    "expenses" -> {
                        val settled = row.getLong("_settledPaise")
                        if (!row.getBoolean("voided")) {
                            if (!row.getBoolean("_hasLines")) fields["Recorded Cost INR"] = Money.input(row.getLong("amountPaise"))
                            fields["Outstanding INR"] = Money.input(row.getLong("amountPaise") - settled)
                        }
                        fields["Settled INR"] = Money.input(settled)
                        fields["Status"] = if (row.getBoolean("voided")) "Voided" else "Recorded"
                    }
                    "expense_lines" -> {
                        if (!row.getBoolean("_voided")) fields["Recorded Cost INR"] = Money.input(row.getLong("amountPaise"))
                        fields["Quantity"] = if (row.isNull("quantity")) "" else row.getString("quantity")
                        fields["Unit Rate INR"] = if (row.isNull("rate")) "" else row.getString("rate")
                        fields["Cost Nature"] = row.getString("nature")
                    }
                    "payments" -> {
                        fields["Cash Outflow INR"] = Money.input(if (row.getString("kind") == "PAYMENT") row.getLong("amountPaise") else -row.getLong("amountPaise"))
                        fields["Reference"] = row.getString("reference"); fields["Status"] = row.getString("kind")
                    }
                    "instalments" -> fields["Planned Amount INR"] = Money.input(if (row.getBoolean("cancelled")) 0 else row.getLong("amountPaise") - row.getLong("_paidPaise"))
                    "commitments" -> {
                        if (!row.getBoolean("archived")) fields["Commitment INR"] = Money.input(row.getLong("amountPaise"))
                        fields["Status"] = if (row.getBoolean("archived")) "Archived" else "Active"
                    }
                    "payment_allocations", "classification_allocations" -> {
                        val returned = table == "payment_allocations" && row.optString("_paymentKind") in setOf("REFUND", "REVERSAL")
                        if (!row.optBoolean("_voided")) fields["Allocation Amount INR"] = Money.input(if (returned) -row.getLong("amountPaise") else row.getLong("amountPaise"))
                        fields["Classification"] = row.optString("_classificationName")
                    }
                }
                output.appendLine(csvHeader.map { fields[it].orEmpty() }.joinToString(",", transform = ::csvCell))
                count++
                if (count % 250 == 0) progress.count(count)
            }
            progress.count(count)
            progress.phase("Flushing CSV file")
        } }
        progress.finish()
        Unit
    }

    /** Opens the destination and runs [write]; a failure after opening removes the partial file so it can't pass for a complete export. */
    internal inline fun <T> writing(resolver: ContentResolver, target: Uri, write: (java.io.OutputStream) -> T): T {
        val output = resolver.openOutputStream(target, "wt") ?: error("Cannot create export destination")
        return try { output.use(write) } catch (failure: Throwable) { discard(resolver, target); throw failure }
    }
    /** Removes a file this app has just written and cannot stand by. */
    internal fun discard(resolver: ContentResolver, target: Uri) {
        runCatching { if (target.scheme == "file") java.io.File(target.path!!).delete() else DocumentsContract.deleteDocument(resolver, target) }
    }
    /** Removes the file the save screen made when nothing will be written to it. One that holds anything is somebody's own and stays. */
    internal fun discardEmpty(resolver: ContentResolver, target: Uri) {
        if (runCatching { resolver.openInputStream(target)?.use { it.read() == -1 } }.getOrNull() == true) discard(resolver, target)
    }
    internal val csvHeader = listOf("Record Type", "Source ID", "Date", "Description", "Supplier", "Recorded Cost INR",
        "Cash Outflow INR", "Outstanding INR", "Settled INR", "Planned Amount INR", "Commitment INR",
        "Allocation Amount INR", "Quantity", "Unit Rate INR", "Cost Nature", "Classification", "Reference", "Status", "Evidence JSON")

    private val plainNumber = Regex("-?[0-9]+(?:\\.[0-9]+)?")
    internal fun csvCell(value: String): String {
        val safe = if (value.trimStart().firstOrNull() in listOf('=', '+', '-', '@') && !plainNumber.matches(value)) "'$value" else value
        return "\"${safe.replace("\"", "\"\"")}\""
    }

    internal data class PdfLine(val page: Int, val baseline: Float, val text: String)

    /**
     * Where the report's text goes below its title: the heading wrapped whole, then the figures 29 apart. A very long
     * project name runs onto further pages; nothing is cut and no two lines share room.
     */
    internal fun pdfLines(heading: String, figures: List<String>, paint: TextPaint): List<PdfLine> {
        val wrapped = StaticLayout.Builder.obtain(heading, 0, heading.length, paint, 511).setIncludePad(false).build()
        var page = 1
        var shift = 86f - wrapped.getLineBaseline(0)
        val lines = (0 until wrapped.lineCount).mapTo(mutableListOf()) { index ->
            if (shift + wrapped.getLineBaseline(index) > 800f) { page++; shift = 55f - wrapped.getLineBaseline(index) }
            PdfLine(page, shift + wrapped.getLineBaseline(index), heading.substring(wrapped.getLineStart(index), wrapped.getLineEnd(index)))
        }
        // The figures stay together, on a further page if this one has no room for all of them.
        var first = lines.last().baseline + 49f
        if (first + 29f * (figures.size - 1) > 800f) { page++; first = 55f }
        figures.forEachIndexed { index, text -> lines += PdfLine(page, first + 29f * index, text) }
        return lines
    }

    suspend fun pdf(resolver: ContentResolver, target: Uri, summary: LedgerSummary, projectId: String, projectName: String, onProgress: (String) -> Unit = {}) = withContext(Dispatchers.IO) {
        val progress = OperationProgress("PDF export", onProgress)
        progress.phase("Drawing project summary")
        val document = PdfDocument()
        try {
            val title = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 21f; typeface = Typeface.DEFAULT_BOLD }
            val body = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 13f }
            // The ID comes first, so no two projects share a heading.
            val heading = "Generated ${LocalDate.now()}  |  ID $projectId  |  ${projectName.replace(Regex("\\s+"), " ")}"
            val figures = listOf("Recorded expenditure: ${Money.input(summary.recordedPaise)} INR",
                "Actual payments: ${Money.input(summary.paidPaise)} INR",
                "Outstanding incurred cost: ${Money.input(summary.outstandingPaise)} INR",
                "Available advances: ${Money.input(summary.advancePaise)} INR",
                "Upcoming instalments: ${Money.input(summary.upcomingPaise)} INR",
                // As on screen, a budget of 0 is none.
                "Budget: ${summary.budgetPaise?.takeIf { it > 0 }?.let { Money.input(it) + " INR" } ?: "Not set"}",
                "Agreed commitments: ${Money.input(summary.commitmentPaise)} INR")
            pdfLines(heading, figures, body).groupBy { it.page }.forEach { (number, lines) ->
                val page = document.startPage(PdfDocument.PageInfo.Builder(595, 842, number).create())
                if (number == 1) page.canvas.drawText("BuildLedger project report", 42f, 55f, title)
                lines.forEach { page.canvas.drawText(it.text, 42f, it.baseline, body) }
                document.finishPage(page)
            }
            progress.phase("Saving PDF report")
            writing(resolver, target) { document.writeTo(it) }
        } finally { document.close() }
        progress.finish()
        Unit
    }
}
