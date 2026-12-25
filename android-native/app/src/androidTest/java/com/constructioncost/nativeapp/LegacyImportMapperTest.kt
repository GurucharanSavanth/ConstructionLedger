package com.constructioncost.nativeapp

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.constructioncost.nativeapp.data.repository.LedgerRepository
import com.constructioncost.nativeapp.data.repository.replaceRecords
import com.constructioncost.nativeapp.data.repository.validateRecords
import com.constructioncost.nativeapp.platform.LegacyImportMapper
import com.constructioncost.nativeapp.platform.files.DocumentPolicy
import com.constructioncost.nativeapp.domain.InstalmentInput
import com.constructioncost.nativeapp.domain.Money
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class LegacyImportMapperTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun fixture(): JSONObject = JSONObject().apply {
        put("schema", 1)
        put("project", JSONObject().put("name", "Test house").put("budget", 1000000L).put("currency", "INR"))
        put("settings", JSONObject())
        put("bills", JSONArray().put(JSONObject().put("id", "bill-1").put("title", "Cement and steel")
            .put("vendor", "Supplier").put("date", "2026-01-02").put("total", 11120L)
            .put("extras", 500L).put("tax", 1620L).put("discount", 1000L)
            .put("lines", JSONArray().put(JSONObject().put("label", "Cement").put("mode", "amount")
                .put("directAmountPaise", 5000L).put("value", 5000L).put("work", "Foundation"))
                .put(JSONObject().put("label", "Steel").put("mode", "amount")
                    .put("directAmountPaise", 5000L).put("value", 5000L).put("work", "Foundation")))))
        put("payments", JSONArray().put(JSONObject().put("id", "payment-1").put("amount", 4000L)
            .put("vendor", "Supplier").put("date", "2026-01-03").put("reference", "cash")))
        put("allocations", JSONArray().put(JSONObject().put("id", "allocation-1").put("paymentId", "payment-1")
            .put("billId", "bill-1").put("amount", 4000L)))
        put("plans", JSONArray()); put("contracts", JSONArray()); put("entries", JSONArray())
        put("files", JSONArray()); put("audit", JSONArray())
    }

    @Test fun mappedExpenseAndPaymentReconcileInRoom() = runBlocking {
        val mapped = LegacyImportMapper(context).map(fixture())
        fun total(table: String) = mapped.getJSONArray(table).let { rows -> (0 until rows.length()).sumOf { rows.getJSONObject(it).getLong("amountPaise") } }
        assertEquals(11120L, total("expenses"))
        assertEquals(4000L, total("payments"))
        assertEquals(11120L, total("expense_lines"))
        val repository = LedgerRepository.inMemory(context)
        try { repository.validateRecords(mapped) } finally { repository.close() }
    }

    @Test fun omittedQuantityUnitUsesRateUnitAndRemainsCalculableAfterImport() = runBlocking<Unit> {
        for (quantityUnit in listOf("absent", "null", "blank")) {
            val line = JSONObject().put("label", "Steel").put("mode", "calculated")
                .put("qty", "2").put("rate", "10").put("unitId", "kg").put("value", 2000L)
            when (quantityUnit) {
                "null" -> line.put("quantityUnitId", JSONObject.NULL)
                "blank" -> line.put("quantityUnitId", "")
            }
            val source = fixture().put("payments", JSONArray()).put("allocations", JSONArray())
            source.getJSONArray("bills").getJSONObject(0).put("total", 2000L)
                .put("extras", 0).put("tax", 0).put("discount", 0).put("lines", JSONArray().put(line))
            val repository = LedgerRepository.inMemory(context)
            try {
                repository.replaceRecords(LegacyImportMapper(context).map(source))
                val expense = repository.expense("legacy:bill:bill-1")!!
                val imported = expense.lines.single()
                assertEquals("kg", imported.quantityUnit)
                assertEquals("kg", imported.rateUnit)
                assertEquals(2000L, Money.calculate(imported.quantity!!, imported.rate!!, imported.multiplier,
                    quantityUnit = imported.quantityUnit, rateUnit = imported.rateUnit).totalPaise)
                repository.saveExpense(expense.copy(description = "Edited steel invoice"))
                assertEquals("kg", repository.expense(expense.id)!!.lines.single().quantityUnit)
            } finally { repository.close() }
        }
    }
    @Test fun anEmptyQuantityRateOrMultiplierIsNotReadAsText() {
        // The web app writes null for each of these on a line with a direct amount.
        val source = JSONObject(fixture().apply {
            getJSONArray("bills").getJSONObject(0).getJSONArray("lines").getJSONObject(0)
                .put("qty", JSONObject.NULL).put("rate", JSONObject.NULL).put("multiplier", JSONObject.NULL)
        }.toString())
        val line = LegacyImportMapper(context).map(source).getJSONArray("expense_lines").getJSONObject(0)
        assertEquals(listOf(true, true, "1"), listOf(line.isNull("quantity"), line.isNull("rate"), line.getString("multiplier")))
    }

    @Test fun aJsonNullIsReadAsAbsentAndABlankAuditTargetAsTheEntry() = runBlocking<Unit> {
        val source = fixture().put("audit", JSONArray().put(JSONObject().put("id", "change-1").put("targetId", "").put("type", JSONObject.NULL)))
        source.getJSONArray("bills").getJSONObject(0).put("vendor", JSONObject.NULL).put("notes", JSONObject.NULL).put("invoice", JSONObject.NULL)
        source.getJSONArray("payments").getJSONObject(0).put("vendor", JSONObject.NULL).put("notes", JSONObject.NULL).put("reference", JSONObject.NULL)
        val records = LegacyImportMapper(context).map(source)
        val bill = records.getJSONArray("expenses").getJSONObject(0)
        assertEquals("", bill.getString("note"))
        assertEquals("", bill.getString("invoiceNumber"))
        assertEquals("", records.getJSONArray("payments").getJSONObject(0).getString("reference"))
        assertEquals("", records.getJSONArray("payments").getJSONObject(0).getString("note"))
        assertEquals(0, records.getJSONArray("vendors").length())
        val audit = records.getJSONArray("audit_records").getJSONObject(0)
        assertEquals("change-1", audit.getString("recordId"))
        assertEquals("LOG", audit.getString("action"))
        val repository = LedgerRepository.inMemory(context)
        try { repository.validateRecords(records) } finally { repository.close() }
    }

    @Test fun legacyAuditExportsWithItsKnownProjectWithoutGuessingTargetNamespace() = runBlocking<Unit> {
        val source = fixture().put("audit", JSONArray().put(JSONObject().put("id", "legacy-change")
            .put("targetId", "removed-item").put("type", "delete").put("at", "2026-01-03T10:00:00Z").put("detail", "Original deleted value")))
        val repository = LedgerRepository.inMemory(context)
        try {
            repository.replaceRecords(LegacyImportMapper(context).map(source))
            val rows = mutableListOf<JSONObject>()
            repository.forEachExportRow("legacy-project") { table, row -> if (table == "audit_records" && row.getString("recordType") == "legacy") rows += row }
            assertEquals(1, rows.size)
            assertEquals("Original deleted value", JSONObject(rows.single().getString("afterJson")).getString("detail"))
            assertEquals("legacy-project", JSONObject(rows.single().getString("afterJson")).getString("_auditProjectId"))
        } finally { repository.close() }
    }

    @Test fun legacyDocumentDetailsBecomeEditableNativeFields() {
        val source = fixture().put("files", JSONArray().put(JSONObject().put("id", "drawing")
            .put("name", "Footing.pdf").put("type", "application/pdf").put("size", 123L)
            .put("sha256", "a".repeat(64)).put("importedAt", "2026-01-02T10:00:00Z")
            .put("category", "Drawing").put("status", "Approved for construction").put("revision", "R2")
            .put("work", "Foundation").put("place", "Ground floor").put("notes", "Engineer approval")))
        val document = LegacyImportMapper(context).map(source).getJSONArray("attachments").getJSONObject(0)
        assertEquals("Drawing", document.getString("category"))
        assertEquals("Approved for construction", document.getString("status"))
        assertEquals("R2", document.getString("revisionLabel"))
        assertEquals("Foundation", document.getString("work"))
        assertEquals("Ground floor", document.getString("place"))
        assertEquals("Engineer approval", document.getString("notes"))
    }

    @Test fun blankOrWrongFileTypesBecomeOpaqueOriginals() {
        val webp = File.createTempFile("tile", ".jpg", context.cacheDir).apply { writeText("RIFF0000WEBPsynthetic") }
        try {
            val ids = listOf("blank", "mislabelled", "right")
            val files = ids.zip(listOf("", "image/jpeg", "image/webp")).map { (id, type) -> JSONObject().put("id", id).put("name", "$id.jpg")
                .put("type", type).put("size", webp.length()).put("sha256", DocumentPolicy.sha256(webp)) }
            fun types(originals: Map<String, File>) = LegacyImportMapper(context).map(fixture().put("files", JSONArray(files)), originals)
                .getJSONArray("attachments").let { rows -> List(rows.length()) { rows.getJSONObject(it).getString("mimeType") } }
            assertEquals(listOf("application/octet-stream", "application/octet-stream", "image/webp"), types(ids.associateWith { webp }))
            assertEquals("application/octet-stream", types(emptyMap()).first())
        } finally { webp.delete() }
    }

    @Test fun plansThatDoNotFitTheirContractAreRefusedByName() {
        fun plan(id: String, title: String, amount: Long, vendor: String) = JSONObject().put("id", id).put("title", title)
            .put("amount", amount).put("due", "2026-02-01").put("contractId", "contract-1").put("vendor", vendor)
        val source = fixture().put("contracts", JSONArray().put(JSONObject().put("id", "contract-1").put("title", "Masonry")
            .put("amount", 20000L).put("date", "2026-01-02").put("vendor", "Ravi")))
            .put("plans", JSONArray().put(plan("plan-1", "First", 9000L, "Suresh")).put(plan("plan-2", "Second", 15000L, " ravi ")))
        val refused = assertThrows(IllegalArgumentException::class.java) { LegacyImportMapper(context).map(source) }
        assertEquals("Plan First is for Suresh but its contract Masonry is for Ravi.\n" +
            "The plans of contract Masonry add up to ${Money.format(24000L)}, more than its ${Money.format(20000L)}.\n" +
            "Correct this in the web app and export again.", refused.message)
        source.getJSONArray("plans").getJSONObject(0).put("cancelled", true).put("vendor", "")
        assertEquals(2, LegacyImportMapper(context).map(source).getJSONArray("instalments").length())
    }

    @Test fun contractCalculationsTheWebAcceptsCanBeReadHere() = runBlocking<Unit> {
        val grouped = JSONObject().put("mode", "calculated").put("qty", "200").put("rate", "1,00").put("unitId", "piece").put("multiplier", "1")
        val direct = JSONObject().put("mode", "amount").put("directAmountPaise", 2_000_000L)
        for ((calculation, rate) in listOf(grouped to "100", direct to null)) {
            val source = fixture().put("contracts", JSONArray().put(JSONObject().put("id", "contract-1").put("title", "Masonry")
                .put("amount", 2_000_000L).put("date", "2026-01-02").put("calculation", calculation)))
            val records = LegacyImportMapper(context).map(source)
            val stored = records.getJSONArray("commitments").getJSONObject(0).getString("calculationJson")
            assertEquals(rate, stored.takeIf { it.isNotEmpty() }?.let { JSONObject(it).getString("rate") })
            val repository = LedgerRepository.inMemory(context)
            try { repository.validateRecords(records) } finally { repository.close() }
        }
    }

    @Test fun dueDayReminderAndInvoiceReferenceSurviveLegacyMapping() {
        val source = fixture()
        source.getJSONArray("bills").getJSONObject(0).put("invoice", "INV-204")
        source.put("plans", JSONArray().put(JSONObject().put("id", "plan").put("title", "Engineer instalment")
            .put("amount", 2500000L).put("due", "2026-02-01").put("remind", 0)))
        val mapped = LegacyImportMapper(context).map(source)
        assertEquals("INV-204", mapped.getJSONArray("expenses").getJSONObject(0).getString("invoiceNumber"))
        assertEquals(true, mapped.getJSONArray("instalments").getJSONObject(0).getBoolean("remind"))
        assertEquals(0, mapped.getJSONArray("reminders").getJSONObject(0).getInt("leadDays"))
        assertEquals(true, mapped.getJSONArray("reminders").getJSONObject(0).getBoolean("enabled"))
    }

    @Test fun importedScheduleCanBeEditedAndCancelled() = runBlocking<Unit> {
        val source = fixture().put("plans", JSONArray().put(JSONObject().put("id", "plan").put("title", "Engineer instalment")
            .put("amount", 2500000L).put("due", "2026-02-01").put("remind", 2)))
        val repository = LedgerRepository.inMemory(context)
        try {
            repository.replaceRecords(LegacyImportMapper(context).map(source))
            val plan = repository.instalments("legacy-project").first().single()
            repository.saveInstalment(InstalmentInput(plan.id, "legacy-project", "Engineer instalment", 2400000L, "2026-02-01",
                remind = true, revision = plan.revision, reminderDays = 5))
            val edited = repository.instalments("legacy-project").first().single()
            assertEquals(2400000L, edited.amountPaise)
            assertEquals(5, edited.reminderDays)
            repository.cancelInstalment(edited.id, edited.revision)
            val cancelled = repository.instalments("legacy-project").first().single()
            assertEquals(true, cancelled.cancelled)
            assertEquals(5, cancelled.reminderDays)
        } finally { repository.close() }
    }

    @Test fun aYearOutsideFourDigitsIsRefusedNotSwappedForAnotherDate() {
        for (date in listOf("+10000-01-01", "10000-01-01", "-0001-01-01")) {
            val bad = fixture().apply { getJSONArray("bills").getJSONObject(0).put("date", date).put("recordedAt", "2026-01-02T00:00:00Z") }
            val refused = assertThrows(date, IllegalArgumentException::class.java) { LegacyImportMapper(context).map(bad) }
            assertEquals("Legacy record has a year outside 0000 to 9999", refused.message)
        }
    }

    @Test fun orphanedAllocationCannotReplaceLedger() {
        val bad = fixture().apply { getJSONArray("allocations").getJSONObject(0).put("billId", "missing") }
        assertThrows(IllegalArgumentException::class.java) { LegacyImportMapper(context).map(bad) }
    }

    @Test fun numericOrBlankIdentifiersAreRefusedNotTurnedIntoText() {
        val damage = listOf<(JSONObject) -> Unit>(
            { it.getJSONArray("bills").getJSONObject(0).put("id", 123); it.getJSONArray("allocations").getJSONObject(0).put("billId", "123") },
            { it.getJSONArray("payments").getJSONObject(0).put("id", 456); it.getJSONArray("allocations").getJSONObject(0).put("paymentId", "456") },
            { it.getJSONArray("bills").getJSONObject(0).put("id", "123"); it.getJSONArray("allocations").getJSONObject(0).put("billId", 123) },
            { it.getJSONArray("bills").getJSONObject(0).put("id", "   ") },
            { it.put("entries", JSONArray().put(JSONObject().put("id", 7).put("title", "Note").put("date", "2026-01-04"))) },
            // Cost categories are identifiers too: on a bill, a line, a plan and in the saved catalog.
            { it.getJSONArray("bills").getJSONObject(0).put("costHeadId", 1) },
            { it.getJSONArray("bills").getJSONObject(0).getJSONArray("lines").getJSONObject(0).put("costDetailId", 1) },
            { it.put("plans", JSONArray().put(JSONObject().put("id", "plan-1").put("title", "Slab").put("amount", 100L)
                .put("due", "2026-01-05").put("costHeadId", 1))) },
            { it.put("settings", JSONObject().put("costCatalog", JSONArray().put(JSONObject().put("id", 5).put("label", "Numbered").put("type", "head")))) },
            { it.put("settings", JSONObject().put("costCatalog", JSONArray().put(JSONObject().put("id", "own-sub").put("label", "Numbered parent")
                .put("type", "subhead").put("parentId", 5)))) },
        )
        damage.forEachIndexed { index, change ->
            val bad = fixture().also(change)
            val refused = assertThrows("case $index", IllegalArgumentException::class.java) { LegacyImportMapper(context).map(bad) }
            assertEquals("Legacy record has an identifier that is not text", refused.message)
        }
    }
}
