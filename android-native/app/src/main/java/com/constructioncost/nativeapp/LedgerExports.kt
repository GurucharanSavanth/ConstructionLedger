package com.constructioncost.nativeapp

import android.content.ContentResolver
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.provider.DocumentsContract
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.graphics.withTranslation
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
                    "classification_allocations" -> "Classification allocation"; "audit_records" -> "Audit"; "import_records" -> "Migration evidence"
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
                    "commitments" -> fields["Commitment INR"] = Money.input(row.getLong("amountPaise"))
                    "payment_allocations", "classification_allocations" -> {
                        val returned = table == "payment_allocations" && row.optString("_paymentKind") in setOf("REFUND", "REVERSAL")
                        fields["Allocation Amount INR"] = Money.input(if (returned) -row.getLong("amountPaise") else row.getLong("amountPaise"))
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
        return try { output.use(write) } catch (failure: Throwable) {
            runCatching { if (target.scheme == "file") java.io.File(target.path!!).delete() else DocumentsContract.deleteDocument(resolver, target) }
            throw failure
        }
    }
    internal val csvHeader = listOf("Record Type", "Source ID", "Date", "Description", "Supplier", "Recorded Cost INR",
        "Cash Outflow INR", "Outstanding INR", "Settled INR", "Planned Amount INR", "Commitment INR",
        "Allocation Amount INR", "Quantity", "Unit Rate INR", "Cost Nature", "Classification", "Reference", "Status", "Evidence JSON")

    private val plainNumber = Regex("-?[0-9]+(?:\\.[0-9]+)?")
    internal fun csvCell(value: String): String {
        val safe = if (value.trimStart().firstOrNull() in listOf('=', '+', '-', '@') && !plainNumber.matches(value)) "'$value" else value
        return "\"${safe.replace("\"", "\"\"")}\""
    }

    /** Whitespace collapsed; beyond 1,000 UTF-16 units the middle goes, cut so no surrogate pair is split. */
    internal fun pdfProjectName(raw: String): String {
        val name = raw.replace(Regex("\\s+"), " ")
        if (name.length <= 1_000) return name
        val headEnd = if (Character.isHighSurrogate(name[699])) 699 else 700
        var tailStart = name.length - 300
        if (Character.isLowSurrogate(name[tailStart])) tailStart++
        return name.substring(0, headEnd) + " ... " + name.substring(tailStart)
    }

    suspend fun pdf(resolver: ContentResolver, target: Uri, summary: LedgerSummary, projectId: String, projectName: String, onProgress: (String) -> Unit = {}) = withContext(Dispatchers.IO) {
        val progress = OperationProgress("PDF export", onProgress)
        progress.phase("Drawing project summary")
        val document = PdfDocument()
        try {
            val page = document.startPage(PdfDocument.PageInfo.Builder(595, 842, 1).create())
            val canvas = page.canvas
            val title = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 21f; typeface = Typeface.DEFAULT_BOLD }
            val body = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 13f }
            canvas.drawText("BuildLedger project report", 42f, 55f, title)
            // The ID comes first, so no two projects share a heading. The name is wrapped whole, or a very long one without its middle.
            val name = pdfProjectName(projectName)
            val heading = "Generated ${LocalDate.now()}  |  ID $projectId  |  $name"
            val wrapped = StaticLayout.Builder.obtain(heading, 0, heading.length, TextPaint(body), 511).setIncludePad(false).build()
            canvas.withTranslation(42f, 86f - wrapped.getLineBaseline(0)) { wrapped.draw(this) }
            // The figures move down by however many extra lines the name took.
            canvas.translate(0f, (wrapped.getLineBottom(wrapped.lineCount - 1) - wrapped.getLineBottom(0)).toFloat())
            canvas.drawText("Recorded expenditure: ${Money.input(summary.recordedPaise)} INR", 42f, 135f, body)
            canvas.drawText("Actual payments: ${Money.input(summary.paidPaise)} INR", 42f, 164f, body)
            canvas.drawText("Outstanding incurred cost: ${Money.input(summary.outstandingPaise)} INR", 42f, 193f, body)
            canvas.drawText("Available advances: ${Money.input(summary.advancePaise)} INR", 42f, 222f, body)
            canvas.drawText("Upcoming instalments: ${Money.input(summary.upcomingPaise)} INR", 42f, 251f, body)
            canvas.drawText("Budget: ${summary.budgetPaise?.let { Money.input(it) + " INR" } ?: "Not set"}", 42f, 280f, body)
            canvas.drawText("Agreed commitments: ${Money.input(summary.commitmentPaise)} INR", 42f, 309f, body)
            document.finishPage(page)
            progress.phase("Saving PDF report")
            writing(resolver, target) { document.writeTo(it) }
        } finally { document.close() }
        progress.finish()
        Unit
    }
}
