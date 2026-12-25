package com.constructioncost.nativeapp.ui

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.constructioncost.nativeapp.data.repository.LedgerRepository
import com.constructioncost.nativeapp.data.repository.replaceRecords
import com.constructioncost.nativeapp.domain.*
import com.constructioncost.nativeapp.platform.LegacyImportMapper
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LedgerDraftTest {
    private val target get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun onMain(run: () -> Unit) = InstrumentationRegistry.getInstrumentation().runOnMainSync(run)
    private suspend fun LedgerViewModel.settled() = withTimeout(10_000) { state.first { !it.saving } }
    private fun EntryDraft.with(changes: Map<String, String>) = changes.entries.fold(this) { all, (key, value) -> all.with(key, value) }

    /** A [seed]ed ledger and the view model the screens would use, both closed afterwards. */
    private fun withModel(seed: suspend LedgerRepository.() -> Unit, body: suspend (LedgerRepository, LedgerViewModel) -> Unit) = runBlocking<Unit> {
        val repository = LedgerRepository.inMemory(target)
        val preferences = TestPreferences()
        val models = ViewModelStore()
        try {
            repository.seed()
            val model = LedgerViewModel(target, repository, SavedStateHandle(), preferences.store)
            models.put("ledger", model)
            withTimeout(10_000) { model.state.first { it.ready } }
            body(repository, model)
        } finally {
            onMain { models.clear() }
            preferences.close()
            repository.close()
        }
    }

    @Test fun aSavedEntryIsNotReportedAsFailedByAScreenThatIsGone() = withModel({ saveProject(ProjectInfo("project", "Build")) }) { repository, model ->
        onMain {
            model.openNewEntry("Purchase") {}
            model.field("description", "Cement")
            model.field("amount", "18500")
            // As navigation does when the phone was turned while saving: the callback belongs to the old screen.
            model.saveDraft { throw IllegalStateException("State must be at least 'CREATED' to be moved to 'DESTROYED'") }
        }
        model.settled()
        onMain { }
        val after = model.state.value
        assertEquals(null, after.actionError)
        assertEquals("Saved successfully", after.message)
        assertEquals("", after.draft.get("description"))
        assertEquals(1_850_000L, repository.summary("project").first().recordedPaise)
    }

    @Test fun anEntrySentAgainAfterItWasStoredIsAnsweredAsSaved() = withModel({
        saveProject(ProjectInfo("project", "Build"))
        saveVendor(VendorInfo("ravi", "project", "Ravi"))
        saveClassification(ClassificationInfo("stage", "project", "Plumbing", "STAGE"))
    }) { repository, _ ->
        fun entry(kind: String) = EntryDraft.fresh("project", kind).with(mapOf("description" to "Plumbing", "amount" to "100000", "vendor" to "ravi",
            "WORK" to "stage", "note" to "As agreed", "remind" to "true"))
        suspend fun send(draft: EntryDraft) {
            when (draft.kind) {
                "Contract" -> repository.saveCommitment(LedgerViewModel.commitment(draft))
                "Plan" -> repository.saveInstalment(LedgerViewModel.instalment(draft))
                else -> repository.saveNote(ActivityNote(draft.id, "project", draft.get("description"), draft.date, draft.get("note")))
            }
        }
        listOf(entry("Contract").with("count", "3"), entry("Plan").with("reminderDays", "7"), entry("Work log")).forEach { draft ->
            send(draft)
            val stored = repository.exportRecords().toString()
            send(draft)
            assertEquals(stored, repository.exportRecords().toString())
            assertEquals("This entry is already saved, with other details. Open the saved entry to change it, and discard this one.",
                runCatching { send(draft.with("note", "Changed since")) }.exceptionOrNull()?.message)
            assertEquals(stored, repository.exportRecords().toString())
        }
    }

    @Test fun aKeptEditOfABillChangedOrDeletedSinceIsNotResumed() = withModel({
        saveProject(ProjectInfo("project", "Build"))
        saveClassification(ClassificationInfo("cement", "project", "Cement", "COST_HEAD"))
        saveClassification(ClassificationInfo("materials", "project", "Materials", "COST_HEAD"))
        saveExpense(ExpenseInput("bill", projectId = "project", description = "Cement", amountPaise = 1_850_000, date = "2026-01-01",
            classifications = listOf(ClassificationPart("cement", "COST", 1_850_000))))
    }) { repository, model ->
        onMain { model.editExpense("bill", 0) {} }
        model.settled()
        onMain { model.field("note", "Delivered") }
        repository.mergeClassification("cement", "materials")
        onMain { model.saveDraft {} }
        assertEquals("This entry was changed after you began editing it. Open the saved entry and tap its Edit button to start again from it.",
            model.settled().actionError)
        // Edit on the saved bill asks before it replaces the old edit, and then loads the bill as it is now.
        onMain {
            model.editExpense("bill", 1) {}
            assertTrue(model.state.value.pendingDraftReplacement)
            model.confirmDraftReplacement()
        }
        val reloaded = model.settled().draft
        assertEquals(listOf("1", "materials", ""), listOf("revision", "COST", "note").map { reloaded.get(it) })
        // One of the bill as it is now is still resumed.
        onMain {
            model.field("note", "Delivered")
            model.editExpense("bill", 1) {}
            assertFalse(model.state.value.pendingDraftReplacement)
            assertEquals("Delivered", model.state.value.draft.get("note"))
        }
        repository.deleteExpense("bill", 1)
        onMain { model.saveDraft {} }
        assertEquals("This bill was deleted, so it cannot be changed. Discard this edit.", model.settled().actionError)
    }

    @Test fun payingABillSavedAgainstAPlanPaysBothWhicheverItIsStartedFrom() = withModel({
        saveProject(ProjectInfo("project", "Build"))
        saveVendor(VendorInfo("ravi", "project", "Ravi"))
        for (n in 1..2) {
            saveInstalment(InstalmentInput("slab$n", "project", "Slab work $n", 2_500_000, "2026-01-10", vendorId = "ravi"))
            saveExpense(ExpenseInput("work$n", projectId = "project", description = "Slab labour $n", amountPaise = 3_000_000, date = "2026-01-05",
                vendorId = "ravi", instalmentId = "slab$n"))
        }
    }) { repository, model ->
        val bill = repository.expenseRow("work1")!!
        val plan = repository.instalments("project").first().single { it.id == "slab2" }
        suspend fun pay(billId: String, planId: String, start: () -> Unit) {
            onMain(start)
            val draft = withTimeout(10_000) { model.state.first { it.draft.get("expense") == billId && it.draft.get("instalment") == planId } }.draft
            // The smaller of the two balances: more than the plan is due would be refused.
            assertEquals("25000", draft.get("amount"))
            assertEquals("ravi", draft.get("vendor"))
            onMain { model.saveDraft {} }
            assertEquals(null, model.settled().actionError)
        }
        pay("work1", "slab1") { model.preparePayment(expense = bill) }
        pay("work2", "slab2") { model.preparePayment(instalment = plan) }
        assertEquals(listOf(0L, 0L), repository.instalments("project").first().map { it.outstandingPaise })
        assertEquals(listOf(500_000L, 500_000L), listOf("work1", "work2").map { repository.expenseRow(it)!!.outstandingPaise })
    }

    @Test fun aKeptContractEditIsNotResumedOnceAnInstalmentAloneHasChanged() = withModel({
        saveProject(ProjectInfo("project", "Build"))
        saveCommitment(CommitmentInput("house", "project", "House work", 5_000_000, "2026-01-01", schedules = (1..2).map {
            InstalmentInput("i$it", "project", "House work $it", 2_500_000, "2030-0$it-01") }))
    }) { repository, model ->
        suspend fun plans() = repository.instalments("project").first()
        val contract = repository.commitments("project").first().single()
        var opened = 0
        suspend fun edit() {
            val current = plans()
            onMain { model.editCommitment(contract, current) { opened++ } }
            model.settled()
            onMain { }
        }
        edit()
        onMain { model.field("description", "Changed") }
        edit()
        assertEquals("An unchanged contract resumes the kept edit", 2, opened)
        val second = plans().single { it.id == "i2" }
        repository.saveInstalment(InstalmentInput("i2", "project", second.title, second.amountPaise, "2030-05-01", "house", revision = second.revision))
        assertEquals(contract.revision, repository.commitments("project").first().single().revision)
        edit()
        assertEquals("The stale edit is offered for replacement instead", 2, opened)
    }

    @Test fun cashOnACancelledInstalmentCountsTowardsTheAgreedAmount() = withModel({
        saveProject(ProjectInfo("project", "Build"))
        saveCommitment(CommitmentInput("house", "project", "House work", 10_000_000, "2026-01-01", schedules = (1..4).map {
            InstalmentInput("i$it", "project", "House work $it", 2_500_000, "2026-0${it + 1}-01") }))
        savePayment(PaymentInput("cash", projectId = "project", amountPaise = 1_000_000, date = "2026-01-15", instalmentId = "i4"))
        cancelInstalment("i4", 0)
    }) { repository, _ ->
        suspend fun plans() = repository.instalments("project").first()
        suspend fun draft() = LedgerViewModel.draftForCommitment(repository.commitments("project").first().single(), plans())
        fun refusal(run: suspend () -> Unit) = runCatching { runBlocking { run() } }.exceptionOrNull()?.message.orEmpty()
        // ₹75,000 is planned and ₹10,000 is paid for good, so ₹15,000 of the ₹1,00,000 is left to plan.
        val more = InstalmentInput("more", "project", "Extra", 1_500_001, "2026-06-01", "house")
        assertTrue(refusal { repository.saveInstalment(more) }.startsWith("${Money.format(1_000_000)} is already paid on cancelled instalments."))
        assertEquals(4, plans().size)

        val lowered = LedgerViewModel.commitment(draft().with("amount", "90000"))
        assertEquals(listOf(2_666_666L, 2_666_667L, 2_666_667L), lowered.schedules.map { it.amountPaise })
        repository.saveCommitment(lowered)
        assertEquals(9_000_000L, plans().sumOf { if (it.cancelled) it.paidPaise else it.amountPaise })
        // Three of ₹30,000 are the agreed ₹90,000 again, without the ₹10,000 that is paid already.
        val over = JSONArray(draft().get("originalSchedules")).also { rows -> repeat(3) { rows.getJSONObject(it).put("amount", "30000") } }
        assertEquals("Instalment amounts and the ${Money.format(1_000_000)} paid on cancelled instalments must equal the contract.",
            refusal { LedgerViewModel.commitment(draft().with("schedules", over.toString())) })

        // An earlier version stored exactly that: such a contract can still be edited, only not planned any further.
        repository.replaceRecords(repository.exportRecords().also { records ->
            val rows = records.getJSONArray("instalments")
            repeat(rows.length()) { index -> rows.getJSONObject(index).let { if (!it.getBoolean("cancelled")) it.put("amountPaise", 3_000_000L) } }
        })
        repository.saveCommitment(LedgerViewModel.commitment(draft().with("description", "Housework")))
        assertEquals(listOf("Housework 1", "Housework 2", "Housework 3"), plans().filter { !it.cancelled }.map { it.title })
        assertEquals(listOf(3_000_000L, 3_000_000L, 3_000_000L), plans().filter { !it.cancelled }.map { it.amountPaise })
    }

    @Test fun aCategoryPickedForAWholeInvoiceOutlastsALaterEditOfItsLines() {
        val lines = listOf("a" to 60_000L, "b" to 40_000L).map { (id, paise) ->
            LedgerViewModel.withLineClasses(ExpenseLineInput(id, "Line $id", paise), mapOf("COST" to "head-$id", "WORK" to "stage-$id")) }
        val bill = LedgerViewModel.expense(EntryDraft.fresh("project").with("description", "Shop bill").with("amount", "1000")
            .with("invoiceLines", JSONArray(lines.map(LedgerViewModel::lineJson)).toString()))
        val picked = LedgerViewModel.draftForExpense(bill.copy(revision = 0))
            .with(mapOf("COST" to "whole", "changedCOST" to "true", "classesChanged" to "true"))
        val expected = setOf(ClassificationPart("whole", "COST", 100_000), ClassificationPart("stage-a", "WORK", 60_000), ClassificationPart("stage-b", "WORK", 40_000))
        fun EntryDraft.classes() = LedgerViewModel.expense(this).classifications.toSet()
        assertEquals(expected, picked.classes())
        // Its lines opened in the same edit, or in a later one, do not bring their old cost heads back.
        assertEquals(expected, picked.with(LedgerViewModel.openInvoiceLines(picked)).classes())
        val later = LedgerViewModel.draftForExpense(LedgerViewModel.expense(picked).copy(revision = 1))
        assertEquals(expected, later.with(LedgerViewModel.openInvoiceLines(later)).classes())
        // An earlier version stored the pick and left the old cost heads on the lines: opening them keeps the pick.
        val whole = ClassificationPart("whole", "COST", 100_000)
        val stale = LedgerViewModel.draftForExpense(bill.copy(revision = 0,
            classifications = bill.classifications.filter { it.dimension != "COST" } + whole))
        assertEquals(expected, stale.with(LedgerViewModel.openInvoiceLines(stale)).classes())
        val none = LedgerViewModel.draftForExpense(bill.copy(revision = 0, classifications = bill.classifications.filter { it.dimension != "COST" }))
        assertEquals(expected - whole, none.with(LedgerViewModel.openInvoiceLines(none)).classes())
    }

    /** A bill of ₹1,000 as the web app exports it, with a cost head and a substage on each of its two lines. */
    private fun webBill(): JSONObject {
        fun line(label: String, paise: Long, head: String) = JSONObject().put("label", label).put("mode", "amount").put("directAmountPaise", paise)
            .put("value", paise).put("costHeadId", head).put("work", "Masonry & plaster").put("substage", "Walls").put("place", "Ground floor")
        val state = JSONObject().put("schema", 1).put("project", JSONObject().put("name", "Web house").put("currency", "INR")).put("settings", JSONObject())
        listOf("payments", "allocations", "plans", "contracts", "entries", "files", "audit").forEach { state.put(it, JSONArray()) }
        return state.put("bills", JSONArray().put(JSONObject().put("id", "shop").put("title", "Shop bill").put("date", "2026-01-02").put("total", 100_000L)
            .put("lines", JSONArray().put(line("Cement", 60_000, "cost-01")).put(line("Mason", 40_000, "cost-02")))))
    }

    @Test fun aLineChangedOnAnImportedBillChangesOnlyItsOwnCategories() = withModel({
        replaceRecords(LegacyImportMapper(target).map(webBill()))
    }) { repository, model ->
        val id = "legacy:bill:shop"
        suspend fun edit(): EntryDraft {
            val revision = repository.expense(id)!!.revision!!
            onMain { model.editExpense(id, revision) {}; model.confirmDraftReplacement() }
            return model.settled().draft
        }
        fun dearerCement(draft: EntryDraft): Map<String, List<Long>> {
            val opened = draft.with(LedgerViewModel.openInvoiceLines(draft))
            val cement = LedgerViewModel.readLines(opened.get("invoiceLines")).single { it.description == "Cement" }
            val edited = opened.with(LedgerViewModel.keepInvoiceLine(opened, cement.copy(amountPaise = 90_000), cement.id))
            return LedgerViewModel.expense(edited).classifications.groupBy({ it.dimension }, { it.amountPaise }).mapValues { it.value.sortedDescending() }
        }
        val draft = edit()
        assertEquals(mapOf("WORK" to listOf(90_000L, 40_000L), "COST" to listOf(90_000L, 40_000L), "PLACE" to listOf(130_000L)), dearerCement(draft))
        // Until its lines are opened, an edit writes them back as they were brought in.
        assertEquals(repository.expense(id)!!.lines, LedgerViewModel.expense(draft.with("note", "Checked")).lines)
        // A cost head picked for the whole bill after the lines are opened takes the place of the web ones.
        onMain {
            LedgerViewModel.openInvoiceLines(model.state.value.draft).forEach { (key, value) -> model.field(key, value) }
            model.field("COST", "legacy:cost:cost-03")
        }
        assertEquals(listOf(ClassificationPart("legacy:cost:cost-03", "COST", 100_000)),
            LedgerViewModel.expense(model.state.value.draft).classifications.filter { it.dimension == "COST" })

        // Once the split was changed here the web evidence no longer gives it, so it is rescaled as before.
        repository.reassignClassification("legacy:cost:cost-01", "legacy:cost:cost-03")
        assertEquals(mapOf("WORK" to listOf(90_000L, 40_000L), "COST" to listOf(78_000L, 52_000L), "PLACE" to listOf(130_000L)), dearerCement(edit()))
    }

    @Test fun enteredMetadataProtectsDraftAcrossProjectSwitchAndAllReplacementEntrypoints() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = LedgerRepository.inMemory(context)
        val preferences = TestPreferences()
        val models = ViewModelStore()
        try {
            repository.saveProject(ProjectInfo("first", "First"))
            repository.saveProject(ProjectInfo("second", "Second"))
            val original = EntryDraft.fresh("first").with("quantity", "7").with("vendor", "supplier")
                .with("WORK", "stage").with("attachments", "original-file").with("timerSeconds", "4")
            val model = LedgerViewModel(context, repository,
                SavedStateHandle(mapOf("project" to "first", "draft" to original.json())), preferences.store)
            models.put("draft-protection", model)
            withTimeout(5_000) { model.state.first { it.ready } }
            assertTrue(original.hasContent)
            listOf("quantity" to "7", "vendor" to "supplier", "WORK" to "stage",
                "attachments" to "original-file", "timerStarted" to "123", "invoiceNumber" to "INV-1")
                .forEach { (key, value) -> assertTrue("$key should protect the draft", EntryDraft.fresh("first").with(key, value).hasContent) }
            var navigations = 0
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                model.selectProject("second")
                model.openNewEntry("Plan") { navigations++ }
                assertTrue(model.state.value.pendingDraftReplacement)
                model.cancelDraftReplacement()
                model.editExpense("expense", 0) { navigations++ }
                assertTrue(model.state.value.pendingDraftReplacement)
                model.cancelDraftReplacement()
                model.editInstalment(InstalmentRow("plan", "second", "Plan", 100, "2026-10-23")) { navigations++ }
                assertTrue(model.state.value.pendingDraftReplacement)
                model.cancelDraftReplacement()
                model.editCommitment(CommitmentInfo("contract", "second", "Contract", 100)) { navigations++ }
                assertTrue(model.state.value.pendingDraftReplacement)
                model.cancelDraftReplacement()
                model.editNote(ActivityNote("note", "second", "Work", "2026-10-23", "")) { navigations++ }
                assertTrue(model.state.value.pendingDraftReplacement)
                model.cancelDraftReplacement()
                model.preparePayment(then = { navigations++ })
                assertTrue(model.state.value.pendingDraftReplacement)
                model.cancelDraftReplacement()
                assertEquals(original, model.state.value.draft)
                assertEquals(0, navigations)
                model.openNewEntry("Payment") { navigations++ }
                model.confirmDraftReplacement()
                assertEquals("Payment", model.state.value.draft.kind)
                assertEquals("second", model.state.value.draft.projectId)
                assertEquals(1, navigations)
                model.field("amount", "100")
                val payment = model.state.value.draft
                model.openNewEntry("Payment") { navigations++ }
                assertFalse(model.state.value.pendingDraftReplacement)
                assertEquals(payment, model.state.value.draft)
                assertEquals(2, navigations)
            }
        } finally {
            InstrumentationRegistry.getInstrumentation().runOnMainSync { models.clear() }
            preferences.close()
            repository.close()
        }
    }

    @Test fun fullPaymentTracksChangedFinalAmount() {
        val draft = EntryDraft.fresh("project").with("description", "Cement").with("amount", "100")
            .with("paidStatus", "Full").with("paid", "100")
        assertEquals(20_000L, LedgerViewModel.expense(draft.with("amount", "200")).paidPaise)
        assertEquals(5_000L, LedgerViewModel.expense(draft.with("amount", "50")).paidPaise)
        assertEquals(31_350L, LedgerViewModel.expense(draft.with("mode", "CALCULATED")
            .with("quantity", "2.5").with("rate", "125.40")).paidPaise)
    }

    @Test fun partialPaymentRequiresPositiveAmountBelowTotal() {
        val draft = EntryDraft.fresh("project").with("description", "Cement").with("amount", "100")
            .with("paidStatus", "Partial")
        for (paid in listOf("", "0", "100", "101")) {
            org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
                LedgerViewModel.expense(draft.with("paid", paid))
            }
        }
        assertEquals(4_000L, LedgerViewModel.expense(draft.with("paid", "40")).paidPaise)
        assertEquals(0L, LedgerViewModel.expense(draft.with("paidStatus", "Unpaid").with("paid", "40")).paidPaise)
    }

    @Test fun invoiceChargesApportionOnceAndRepeatedEditingDoesNotDrift() {
        val first = LedgerViewModel.withLineClasses(ExpenseLineInput("material", "Material", 700000), mapOf("WORK" to "foundation"))
        val second = LedgerViewModel.withLineClasses(ExpenseLineInput("labour", "Labour", 300000), mapOf("WORK" to "walls"))
        val draft = EntryDraft.fresh("project").with("description", "Construction invoice").with("amount", "10000")
            .with("invoiceLines", org.json.JSONArray(listOf(first, second).map(LedgerViewModel::lineJson)).toString())
            .with("invoiceCharges", "true").with("discountPercent", "10").with("taxPercent", "18").with("transport", "500")
        val invoice = LedgerViewModel.expense(draft)
        assertEquals(1112000L, invoice.amountPaise)
        assertEquals(listOf(778400L, 333600L), invoice.lines.map { it.amountPaise })
        assertEquals(listOf(ClassificationPart("foundation", "WORK", 778400), ClassificationPart("walls", "WORK", 333600)), invoice.classifications)
        assertEquals("10000.00", invoice.calculation!!.rate)
        var edited = invoice.copy(revision = 0)
        repeat(5) { edited = LedgerViewModel.expense(LedgerViewModel.draftForExpense(edited).with("note", "Checked")) }
        assertEquals(invoice.amountPaise, edited.amountPaise)
        assertEquals(invoice.lines.map { it.amountPaise }, edited.lines.map { it.amountPaise })
        assertEquals(invoice.classifications, edited.classifications)
        val direct = EntryDraft.fresh("project").with("description", "Cement").with("amount", "18500").with("taxPercent", "18")
        assertEquals(1850000L, LedgerViewModel.expense(direct).amountPaise)
    }

    @Test fun invoiceLineClassificationsReconcileAndKeepLegacyEvidence() {
        val first = LedgerViewModel.withLineClasses(ExpenseLineInput(id = "a", description = "Cement", amountPaise = 6000, legacyJson = "{\"original\":\"receipt\"}"), mapOf("WORK" to "foundation", "COST" to "materials"))
        val second = LedgerViewModel.withLineClasses(ExpenseLineInput(id = "b", description = "Mason", amountPaise = 4000), mapOf("WORK" to "walls", "COST" to "labour"))
        assertEquals("receipt", org.json.JSONObject(first.legacyJson).getString("original"))
        val draft = EntryDraft.fresh("project").with("description", "Mixed invoice").with("amount", "100")
            .with("PLACE", "ground-floor").with("invoiceLines", org.json.JSONArray(listOf(first, second).map(LedgerViewModel::lineJson)).toString())
        val expense = LedgerViewModel.expense(draft)
        assertEquals(10000L, expense.amountPaise)
        assertEquals(listOf(ClassificationPart("foundation", "WORK", 6000), ClassificationPart("walls", "WORK", 4000),
            ClassificationPart("materials", "COST", 6000), ClassificationPart("labour", "COST", 4000), ClassificationPart("ground-floor", "PLACE", 10000)), expense.classifications)
        val unclassified = second.copy(legacyJson = "")
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { LedgerViewModel.invoiceClassifications(listOf(first, unclassified), EntryDraft()) }
    }

    @Test fun aLoneInvoiceLineKeepsItsOwnNameQuantityAndRateWhenTheBillIsEdited() {
        val line = ExpenseLineInput("cement", "Cement", 1_680_000, "CALCULATED", "40", "420", quantityUnit = "bag", rateUnit = "bag", nature = "Material")
        val draft = EntryDraft.fresh("project").with("description", "Sharma Stores bill").with("amount", "16800")
            .with("invoiceLines", org.json.JSONArray(listOf(LedgerViewModel.lineJson(line))).toString())
        val bill = LedgerViewModel.expense(draft).copy(revision = 0)
        assertEquals(listOf(line), bill.lines)
        val edited = LedgerViewModel.expense(LedgerViewModel.draftForExpense(bill).with("date", "2026-12-02"))
        assertEquals("2026-12-02", edited.date)
        assertEquals("Sharma Stores bill", edited.description)
        assertEquals(1_680_000L, edited.amountPaise)
        assertEquals(listOf(line), edited.lines)
        // A bill entered as one amount still renames and reprices its only line with it.
        val plain = LedgerViewModel.expense(EntryDraft.fresh("project").with("description", "Sand").with("amount", "500")).copy(revision = 0)
        val renamed = LedgerViewModel.expense(LedgerViewModel.draftForExpense(plain).with("description", "River sand").with("amount", "600"))
        assertEquals(listOf("River sand" to 60_000L), renamed.lines.map { it.description to it.amountPaise })
    }

    @Test fun anInvoiceWhereOnlySomeLinesNameTheirCategoryCanBeSavedAgain() {
        val cement = LedgerViewModel.withLineClasses(ExpenseLineInput("a", "Cement", 300_000), mapOf("COST" to "cement"))
        val rods = ExpenseLineInput("b", "Rods", 200_000)
        val draft = EntryDraft.fresh("project").with("description", "Hardware").with("amount", "5000").with("COST", "steel")
            .with("invoiceLines", org.json.JSONArray(listOf(cement, rods).map(LedgerViewModel::lineJson)).toString())
        fun reopened(bill: ExpenseInput) = LedgerViewModel.draftForExpense(bill.copy(revision = 0)).with("note", "Checked")
        // With tax the stored split is of the taxed shares.
        val taxed = LedgerViewModel.expense(draft.with("invoiceCharges", "true").with("taxPercent", "18"))
        val split = listOf(ClassificationPart("cement", "COST", 354_000), ClassificationPart("steel", "COST", 236_000))
        assertEquals(590_000L, taxed.amountPaise)
        assertEquals(split, taxed.classifications)
        assertEquals(split, LedgerViewModel.expense(reopened(taxed)).classifications)
        // Without charges the bill's own category comes back once its lines are opened.
        val plain = reopened(LedgerViewModel.expense(draft))
        assertEquals("", plain.get("COST"))
        val opened = plain.with(LedgerViewModel.openInvoiceLines(plain))
        assertEquals("steel", opened.get("COST"))
        val edited = opened.with(LedgerViewModel.keepInvoiceLine(opened, rods.copy(amountPaise = 250_000), "b"))
        assertEquals(listOf(ClassificationPart("cement", "COST", 300_000), ClassificationPart("steel", "COST", 250_000)),
            LedgerViewModel.expense(edited).classifications)
        // One picked before that is not replaced.
        val picked = plain.with("COST", "labour").with("changedCOST", "true")
        assertEquals("labour", picked.with(LedgerViewModel.openInvoiceLines(picked)).get("COST"))
    }

    @Test fun filesLinkedOrUnlinkedWhileABillIsBeingEditedStayThatWay() = runBlocking<Unit> {
        val repository = LedgerRepository.inMemory(InstrumentationRegistry.getInstrumentation().targetContext)
        try {
            repository.saveProject(ProjectInfo("project", "Build"))
            listOf("old", "dropped", "unlinked", "receipt", "added").forEach { id ->
                repository.insertAttachment(AttachmentInfo(id, "project", "$id.jpg", "image/jpeg", 1, "a".repeat(64), "$id.bin", 1))
            }
            repository.saveExpense(ExpenseInput("cement", projectId = "project", description = "Cement", amountPaise = 2_000_000,
                date = "2026-12-01", attachmentIds = listOf("old", "dropped", "unlinked")))
            val draft = LedgerViewModel.draftForExpense(repository.expense("cement")!!)
            repository.linkAttachment("receipt", expenseId = "cement")
            repository.unlinkAttachment("unlinked", "EXPENSE", "cement")
            // The edit itself takes one file off and adds another.
            repository.saveExpense(LedgerViewModel.expense(draft.with("note", "Delivered").with("attachments", "old,unlinked,added")))
            val saved = repository.expense("cement")!!
            assertEquals("Delivered", saved.note)
            assertEquals(setOf("old", "receipt", "added"), saved.attachmentIds.toSet())
            // A draft kept by an earlier version does not say what it was opened with, so its list is applied whole.
            val older = EntryDraft(LedgerViewModel.draftForExpense(saved).fields - "originalAttachments").with("attachments", "old")
            repository.saveExpense(LedgerViewModel.expense(older))
            assertEquals(listOf("old"), repository.expense("cement")!!.attachmentIds)
        } finally { repository.close() }
    }

    @Test fun aCategoryChangedOnAContractLeavesEachInstalmentItsOthers() = runBlocking<Unit> {
        val repository = LedgerRepository.inMemory(InstrumentationRegistry.getInstrumentation().targetContext)
        try {
            repository.saveProject(ProjectInfo("project", "Build"))
            repository.saveClassification(ClassificationInfo("roofing", "project", "Roofing", "STAGE"))
            repository.saveClassification(ClassificationInfo("painting", "project", "Painting", "STAGE"))
            repository.saveClassification(ClassificationInfo("materials", "project", "Materials", "COST_HEAD"))
            repository.saveClassification(ClassificationInfo("labour", "project", "Labour", "COST_HEAD"))
            repository.saveCommitment(CommitmentInput("house", "project", "House work", 10_000_000, "2026-01-01", schedules = listOf(
                InstalmentInput("one", "project", "House work 1", 5_000_000, "2026-02-01", "house", classificationIds = listOf("roofing")),
                InstalmentInput("two", "project", "House work 2", 5_000_000, "2026-03-01", "house", classificationIds = listOf("painting", "materials"))),
                classificationIds = listOf("roofing")))
            val draft = LedgerViewModel.draftForCommitment(repository.commitments("project").first().single(), repository.instalments("project").first(),
                repository.plannedClassifications("COMMITMENT", "house"), repository.classifications("project").first())
            repository.saveCommitment(LedgerViewModel.commitment(draft.with("COST", "labour").with("plannedChangedCOST", "true")))
            assertEquals(listOf("labour", "roofing"), repository.plannedClassifications("COMMITMENT", "house"))
            assertEquals(listOf("labour", "roofing"), repository.plannedClassifications("INSTALMENT", "one"))
            assertEquals(listOf("labour", "painting"), repository.plannedClassifications("INSTALMENT", "two"))
            assertEquals(listOf(5_000_000L, 5_000_000L), repository.instalments("project").first().map { it.amountPaise })
        } finally { repository.close() }
    }

    @Test fun savingARunningWorkTimerKeepsItsDurationAndNotes() {
        val draft = EntryDraft(mapOf("timerStarted" to "10000", "timerSeconds" to "7", "note" to "Brick work"))
        val finished = LedgerViewModel.finishTimer(draft, TimerClock(15500))
        assertEquals("12", finished.get("timerSeconds"))
        assertEquals("", finished.get("timerStarted"))
        assertEquals("Brick work\nWork duration: 12 seconds", finished.get("note"))
        assertEquals(finished, LedgerViewModel.finishTimer(finished, TimerClock(20000)))
    }

    @Test fun aCorrectedPhoneClockDoesNotChangeTheTimeWorked() {
        fun worked(draft: EntryDraft, now: TimerClock) = LedgerViewModel.finishTimer(draft, now).get("timerSeconds")
        val minute = 60_000L
        // Started at 10:00 by a clock 30 minutes fast, then stopped ten minutes later at the corrected 09:40.
        val draft = EntryDraft(mapOf("timerStarted" to "${600 * minute}", "timerElapsed" to "${50 * minute}", "timerBoot" to "7"))
        assertEquals("600", worked(draft, TimerClock(580 * minute, 60 * minute, "7")))
        assertEquals("600", worked(draft, TimerClock(670 * minute, 60 * minute, "7")))
        // After a restart of the phone only its clock still knows when the work began.
        assertEquals("1200", worked(draft, TimerClock(620 * minute, 55 * minute, "8")))
        // A timer the last version left running has only the clock's time, and a phone may not count its starts.
        assertEquals("1200", worked(EntryDraft(mapOf("timerStarted" to "${600 * minute}")), TimerClock(620 * minute, 90 * minute, "7")))
        assertEquals("1200", worked(draft.with("timerBoot", ""), TimerClock(620 * minute, 90 * minute, "")))
    }

    @Test fun insightSharesUseIntegerPaiseAndHandleAnEmptyLedger() {
        assertEquals("12.5", insightSharePercent(125, 1_000))
        assertEquals("0", insightSharePercent(0, 0))
        assertEquals("50", insightSharePercent(Long.MAX_VALUE / 2, Long.MAX_VALUE - 1))
    }

    @Test fun commitmentEditKeepsInstalmentIdsRevisionsAndPaidHistory() = runBlocking {
        val repository = LedgerRepository.inMemory(InstrumentationRegistry.getInstrumentation().targetContext)
        try {
            repository.saveProject(ProjectInfo("project", "Build"))
            repository.saveClassification(ClassificationInfo("stage", "project", "Foundation", "STAGE"))
            repository.saveCommitment(CommitmentInput("agreement", "project", "Masonry", 100_000, "2026-01-01",
                schedules = listOf(
                    InstalmentInput("part-1", "project", "First", 50_000, "2026-02-01", "agreement", remind = true, reminderDays = 7),
                    InstalmentInput("part-2", "project", "Second", 50_000, "2026-03-01", "agreement")
                ), classificationIds = listOf("stage")))
            repository.savePayment(PaymentInput("cash", projectId = "project", amountPaise = 20_000,
                date = "2026-01-15", instalmentId = "part-1"))
            val original = repository.commitments("project").first().single()
            val plans = repository.instalments("project").first()
            val draft = LedgerViewModel.draftForCommitment(original, plans,
                repository.plannedClassifications("COMMITMENT", "agreement"), repository.classifications("project").first())
            val titleEdit = LedgerViewModel.commitment(draft.with("description", "Masonry phase"))
            assertTrue(titleEdit.schedules.isEmpty())
            assertEquals(null, titleEdit.classificationIds)
            repository.saveCommitment(titleEdit)
            assertEquals(listOf("stage"), repository.plannedClassifications("COMMITMENT", "agreement"))
            assertEquals(listOf("part-1", "part-2"), repository.instalments("project").first().map { it.id })
            assertEquals(plans.map { it.revision }, repository.instalments("project").first().map { it.revision })

            // A schedule change must carry the existing IDs and optimistic revisions.
            val schedule = org.json.JSONArray(draft.get("originalSchedules"))
            schedule.getJSONObject(0).put("date", "2026-02-05")
            val dateEdit = LedgerViewModel.commitment(draft.with("revision", "1").with("schedules", schedule.toString()))
            assertEquals("part-1", dateEdit.schedules.first().id)
            assertEquals(plans.first().revision, dateEdit.schedules.first().revision)
            repository.saveCommitment(dateEdit)
            val after = repository.instalments("project").first().single { it.id == "part-1" }
            assertEquals("2026-02-05", after.dueDate)
            assertEquals(7, after.reminderDays)
            assertTrue(after.remind)
            assertEquals(20_000L, after.paidPaise)
            assertEquals("part-1", repository.payments("project").first().single().instalmentId)
        } finally { repository.close() }
    }

    @Test fun commitmentResizePreviewsExactProportionsAndPreservesScheduleEvidence() {
        val agreement = CommitmentInfo("agreement", "project", "Masonry", 1_000, vendorId = "vendor", date = "2026-01-01", revision = 4)
        val plans = listOf(
            InstalmentRow("first", "project", "Masonry deposit", 333, "2026-02-01", "agreement", "vendor",
                paidPaise = 100, revision = 8, remind = true, reminderDays = 14),
            InstalmentRow("second", "project", "Final inspection", 667, "2026-03-01", "agreement", "vendor", revision = 9, reminderDays = 0))
        val draft = LedgerViewModel.draftForCommitment(agreement, plans).with("amount", "10.01").with("description", "Brickwork")
        val result = LedgerViewModel.commitment(draft)
        assertEquals(listOf(333L, 668L), result.schedules.map { it.amountPaise })
        assertEquals(result.amountPaise, Money.sum(result.schedules.map { it.amountPaise }))
        assertEquals(plans.map { it.id }, result.schedules.map { it.id })
        assertEquals(plans.map { it.dueDate }, result.schedules.map { it.dueDate })
        assertEquals(plans.map { it.revision }, result.schedules.map { it.revision })
        assertEquals(plans.map { it.reminderDays }, result.schedules.map { it.reminderDays })
        assertEquals(listOf("Brickwork deposit", "Final inspection"), result.schedules.map { it.title })
        val preview = LedgerViewModel.commitmentScheduleRows(draft)
        assertEquals(result.schedules.map { it.amountPaise }, List(preview.length()) { Money.parse(preview.getJSONObject(it).getString("amount")) })
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { LedgerViewModel.commitment(draft.with("amount", "1")) }
        val custom = org.json.JSONArray(draft.get("originalSchedules"))
        custom.getJSONObject(0).put("amount", "4.01").put("date", "2026-02-05")
        custom.getJSONObject(1).put("amount", "6.00")
        val explicit = LedgerViewModel.commitment(draft.with("schedules", custom.toString()))
        assertEquals(listOf(401L, 600L), explicit.schedules.map { it.amountPaise })
        assertEquals("2026-02-05", explicit.schedules.first().dueDate)
        val renamed = draft.with("description", "Masonry phase")
        val retainedPreview = LedgerViewModel.commitmentScheduleRows(renamed).toString()
        assertEquals("Masonry phase deposit", LedgerViewModel.commitment(renamed.with("schedules", retainedPreview)).schedules.first().title)
    }

    @Test fun commitmentResizeAndPropagationAreAtomicWhenHistoricalPaymentsConflict() = runBlocking {
        val repository = LedgerRepository.inMemory(InstrumentationRegistry.getInstrumentation().targetContext)
        try {
            repository.saveProject(ProjectInfo("project", "Build"))
            repository.saveVendor(VendorInfo("old", "project", "Original supplier"))
            repository.saveVendor(VendorInfo("new", "project", "New supplier"))
            repository.saveClassification(ClassificationInfo("stage", "project", "Foundation", "STAGE"))
            repository.saveCommitment(CommitmentInput("agreement", "project", "Masonry", 1_000, "2026-01-01", "old",
                schedules = listOf(InstalmentInput("part", "project", "Masonry stage", 1_000, "2026-02-01",
                    "agreement", "old", remind = true, reminderDays = 10))))
            val original = repository.commitments("project").first().single()
            val draft = LedgerViewModel.draftForCommitment(original, repository.instalments("project").first())
                .with("amount", "12").with("description", "Brickwork").with("vendor", "new")
                .with("WORK", "stage").with("plannedChangedWORK", "true")
            repository.saveCommitment(LedgerViewModel.commitment(draft))
            val plan = repository.instalments("project").first().single()
            assertEquals(1_200L, plan.amountPaise)
            assertEquals("Brickwork stage", plan.title)
            assertEquals("new", plan.vendorId)
            assertEquals(10, plan.reminderDays)
            assertEquals(listOf("stage"), repository.plannedClassifications("INSTALMENT", plan.id))
            repository.savePayment(PaymentInput("paid", projectId = "project", amountPaise = 500,
                date = "2026-01-15", vendorId = "new", instalmentId = plan.id))
            val paidDraft = LedgerViewModel.draftForCommitment(repository.commitments("project").first().single(),
                repository.instalments("project").first()).with("vendor", "old").with("amount", "15")
            org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
                runBlocking { repository.saveCommitment(LedgerViewModel.commitment(paidDraft)) }
            }
            assertEquals(1_200L, repository.commitments("project").first().single().amountPaise)
            assertEquals("new", repository.commitments("project").first().single().vendorId)
            assertEquals(500L, repository.instalments("project").first().single().paidPaise)
        } finally { repository.close() }
    }

    @Test fun restoredProjectSelectionRetainsAndExplicitlyMovesDraft() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = LedgerRepository.inMemory(context)
        val preferences = TestPreferences()
        val models = androidx.lifecycle.ViewModelStore()
        try {
            repository.saveProject(ProjectInfo("before", "Before"))
            repository.saveProject(ProjectInfo("after", "After"))
            val line = LedgerViewModel.withLineClasses(ExpenseLineInput("line", "Cement", 1_850_000, legacyJson = "{\"original\":\"receipt\"}"), mapOf("COST" to "old-head"))
            val old = EntryDraft.fresh("before").with("description", "Cement").with("amount", "18500")
                .with("vendor", "old-vendor").with("attachments", "old-file").with("invoiceLines", JSONArray(listOf(LedgerViewModel.lineJson(line))).toString())
            val model = LedgerViewModel(context, repository,
                SavedStateHandle(mapOf("project" to "before", "draft" to old.json())), preferences.store)
            models.put("draft", model)
            withTimeout(5_000) { model.state.first { it.ready && it.projectId == "before" } }
            val records = repository.exportRecords()
            val projects = records.getJSONArray("projects")
            (projects.length() - 1 downTo 0).forEach { index ->
                if (projects.getJSONObject(index).getString("id") == "before") projects.remove(index)
            }
            repository.replaceRecords(records)
            val restored = withTimeout(5_000) { model.state.first { it.projectId == "after" } }
            assertEquals("before", restored.draft.projectId)
            assertEquals("Cement", restored.draft.get("description"))
            InstrumentationRegistry.getInstrumentation().runOnMainSync { model.reassignDraftToCurrentProject() }
            val moved = model.state.value.draft
            assertEquals("after", moved.projectId)
            assertEquals("Cement", moved.get("description"))
            assertEquals("18500", moved.get("amount"))
            assertEquals("", moved.get("vendor"))
            assertEquals("", moved.get("attachments"))
            assertNotEquals(old.id, moved.id)
            assertNotEquals(old.get("key"), moved.get("key"))
            // The old project's category goes from the line too, or the entry could not be saved; its other evidence stays.
            assertEquals(emptyMap<String, String>(), LedgerViewModel.lineClasses(LedgerViewModel.readLines(moved.get("invoiceLines")).single()))
            assertTrue("receipt" in moved.get("invoiceLines"))
            assertEquals(1_850_000L, repository.saveExpense(LedgerViewModel.expense(moved)).let { repository.expense(it)!!.amountPaise })
        } finally {
            InstrumentationRegistry.getInstrumentation().runOnMainSync { models.clear() }
            preferences.close()
            repository.close()
        }
    }

    @Test fun expenseEditKeepsCalculationAndRescalesClassification() {
        val original = ExpenseInput("cost", projectId = "project", description = "Steel", amountPaise = 10_000,
            date = "2026-01-01", mode = "CALCULATED", revision = 1,
            calculation = DetailedAmount("2", "50"),
            classifications = listOf(ClassificationPart("head", "COST", 10_000)))
        val draft = LedgerViewModel.draftForExpense(original)
        assertEquals("2", draft.get("quantity"))
        val edited = LedgerViewModel.expense(draft.with("quantity", "4"))
        assertEquals(20_000L, edited.amountPaise)
        assertEquals(20_000L, edited.classifications.single().amountPaise)
        assertEquals("4", edited.calculation?.quantity)
        val material = ExpenseLineInput(description = "Steel", amountPaise = 10_000, nature = "Material")
        assertEquals("Material", LedgerViewModel.readLines(org.json.JSONArray(listOf(LedgerViewModel.lineJson(material))).toString()).single().nature)
    }

    @Test fun calculatedNoteEditAndDirectAmountEditPersist() = runBlocking {
        val repository = LedgerRepository.inMemory(InstrumentationRegistry.getInstrumentation().targetContext)
        try {
            repository.saveProject(ProjectInfo("project", "Build"))
            repository.saveExpense(ExpenseInput("calculated", projectId = "project", description = "Stone",
                amountPaise = 10_000, date = "2026-01-01", mode = "CALCULATED",
                calculation = DetailedAmount("2", "50")))
            val calculated = repository.expense("calculated")!!
            repository.saveExpense(LedgerViewModel.expense(LedgerViewModel.draftForExpense(calculated).with("note", "Verified invoice")))
            val afterNote = repository.expense("calculated")!!
            assertEquals(10_000L, afterNote.amountPaise)
            assertEquals("CALCULATED", afterNote.mode)
            assertEquals("Verified invoice", afterNote.note)
            assertEquals(calculated.calculation, afterNote.calculation)

            repository.saveExpense(ExpenseInput("direct", projectId = "project", description = "Fasteners",
                amountPaise = 18_500, date = "2026-01-01"))
            val direct = repository.expense("direct")!!
            repository.saveExpense(LedgerViewModel.expense(LedgerViewModel.draftForExpense(direct).with("amount", "200")))
            assertEquals(20_000L, repository.expense("direct")!!.amountPaise)
        } finally { repository.close() }
    }
}
