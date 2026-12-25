package com.constructioncost.nativeapp.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.constructioncost.nativeapp.data.repository.LedgerRepository
import com.constructioncost.nativeapp.domain.*
import com.constructioncost.nativeapp.platform.UiActions
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith

/** Every row of every table, as text: id to column to value. */
private typealias Saved = Map<String, Map<String, Map<String, String>>>

/** The ways the new screens change money or records, each driven through to the saved rows. */
@RunWith(AndroidJUnit4::class)
class MoneyPathsTest {
    @get:Rule(order = 0) val preferences = TestPreferencesRule()
    private lateinit var repository: LedgerRepository
    private val models = ViewModelStore()
    @get:Rule(order = 1) val cleanup = object : ExternalResource() {
        override fun after() { models.clear(); if (::repository.isInitialized) repository.close() }
    }
    @get:Rule(order = 2) val compose = createComposeRule()
    private val actions = UiActions(importDocument = {}, viewDocument = {}, shareDocument = {}, exportDocument = {},
        renameDocument = { _, _ -> }, newRevision = {}, deleteDocument = {}, createBackup = {}, restoreBackup = {},
        importLegacy = {}, exportCsv = {}, exportPdf = {}, notifyMessage = {}, setReminders = {})
    private val project = "default-project"
    private var saved = 0

    private fun model(seed: suspend LedgerRepository.() -> Unit): LedgerViewModel {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        repository = LedgerRepository.inMemory(context)
        runBlocking { repository.ensureDefaultProject(); repository.seed() }
        lateinit var vm: LedgerViewModel
        compose.runOnUiThread {
            vm = LedgerViewModel(context, repository, SavedStateHandle(), preferences.preferences.store)
            models.put("money", vm)
        }
        compose.waitUntil(10_000) { vm.state.value.ready }
        return vm
    }

    private suspend fun LedgerRepository.bill(id: String, title: String, paise: Long, vendor: String? = null,
        classes: List<ClassificationPart> = emptyList()) = saveExpense(ExpenseInput(id = id, projectId = project,
        description = title, amountPaise = paise, date = "2026-01-05", vendorId = vendor, classifications = classes))

    private fun await(matcher: SemanticsMatcher) =
        compose.waitUntil(10_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }

    /** Scrolls the screen's own list to [matcher] and returns the node. */
    private fun reach(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        await(hasScrollToNodeAction())
        compose.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(matcher)
        return compose.onNode(matcher)
    }

    private fun inDialog(text: String): SemanticsNodeInteraction {
        val matcher = hasText(text, substring = true) and hasAnyAncestor(isDialog())
        await(matcher)
        return compose.onNode(matcher)
    }

    private fun rows(): Saved = runBlocking {
        val all = repository.exportRecords()
        LedgerRepository.TABLES.associateWith { table ->
            val found = all.getJSONArray(table)
            List(found.length()) { found.getJSONObject(it) }.associate { row ->
                row.getString("id") to row.keys().asSequence().associateWith { row.get(it).toString() }
            }
        }
    }

    /** New rows of a table. The change log only ever grows; [assertOnly] holds it to that. */
    private fun added(before: Saved, after: Saved, table: String) = after.getValue(table).filterKeys { it !in before.getValue(table) }.values.toList()

    /**
     * Nothing was removed or rewritten except [removed] and [changed] ("table/id" to the columns), and rows appeared
     * only in [grown] tables and the change log.
     */
    private fun assertOnly(before: Saved, after: Saved, changed: Map<String, Set<String>> = emptyMap(),
        removed: Set<String> = emptySet(), grown: Set<String> = emptySet()) {
        val gone = mutableSetOf<String>()
        val rewritten = mutableMapOf<String, Set<String>>()
        before.forEach { (table, rows) ->
            rows.forEach { (id, row) ->
                val now = after.getValue(table)[id]
                if (now == null) gone += "$table/$id"
                else if (now != row) rewritten["$table/$id"] = (row.keys + now.keys).filter { row[it] != now[it] }.toSet()
            }
            if (table !in grown && table != "audit_records") assertEquals("New rows in $table", emptyList<Any>(), added(before, after, table))
        }
        assertEquals("Removed rows", removed, gone)
        assertEquals("Rewritten rows", changed, rewritten)
    }

    private fun Saved.id(table: String, vararg where: Pair<String, String>) =
        getValue(table).entries.single { (_, row) -> where.all { row[it.first] == it.second } }.key

    private fun Map<String, String>.pick(vararg columns: String) = columns.map { getValue(it) }

    // --- A saved payment: move and refund

    private fun payment(paise: Long, vararg onBills: Pair<String, Long>): LedgerViewModel {
        val vm = model {
            bill("cement", "Cement", 500_000)
            bill("tiles", "Tiles", 400_000)
            bill("paint", "Paint", 100_000)
            savePayment(PaymentInput(id = "pay", projectId = project, amountPaise = paise, date = "2026-01-10",
                allocations = onBills.map { PaymentAllocationInput(it.first, it.second) }))
        }
        compose.setContent { MaterialTheme { DetailScreen(vm, "pay", "PAYMENT", actions, {}, { _, _ -> }) } }
        return vm
    }

    @Test fun movingCashTakesItOffOneBillAndPutsItOnTheOther() {
        val vm = payment(300_000, "cement" to 300_000L)
        val before = rows()
        val source = before.id("payment_allocations", "expenseId" to "cement")
        reach(hasContentDescription("Move it: ${Money.format(300_000)} on Cement")).performClick()
        reach(hasText("Amount to move (₹)")).performTextReplacement("1200")
        reach(hasContentDescription("Where it goes: Keep it as an advance")).performClick()
        inDialog("Move it to another bill").performClick()
        reach(hasContentDescription("Which bill: None")).performClick()
        inDialog("Tiles").performClick()
        reach(hasText("Review and save")).performClick()
        inDialog("Move 1200 from the current expense to Tiles").assertExists()
        compose.onNodeWithText("Correct allocation").performClick()
        compose.waitUntil(10_000) { vm.state.value.message == "Allocation corrected; cash unchanged" }

        val after = rows()
        assertOnly(before, after, changed = mapOf("payment_allocations/$source" to setOf("amountPaise")), grown = setOf("payment_allocations"))
        assertEquals("180000", after.getValue("payment_allocations").getValue(source)["amountPaise"])
        assertEquals(listOf("pay", "tiles", "120000"), added(before, after, "payment_allocations").single().pick("paymentId", "expenseId", "amountPaise"))
    }

    @Test fun refundingPartOfAPaymentAddsARefundAndLeavesTheOriginal() {
        val vm = payment(400_000, "cement" to 300_000L, "tiles" to 100_000L)
        val before = rows()
        reach(hasText("Refund or reversal reason")).performTextInput("Returned bags")
        reach(hasText("Refund amount (₹)")).performTextInput("1000")
        compose.onNodeWithText("Refund amount (₹)").assertTextContains("1,000")
        reach(hasText("Refund, up to ${Money.format(400_000)}")).performClick()
        compose.onNodeWithText("Refund settled funds").performClick()
        compose.waitUntil(10_000) { vm.state.value.message == "Refund recorded" }

        val after = rows()
        assertOnly(before, after, grown = setOf("payments", "payment_allocations"))
        val refund = added(before, after, "payments").single()
        assertEquals(listOf("REFUND", "100000", "pay", "Returned bags"), refund.pick("kind", "amountPaise", "originalPaymentId", "note"))
        // Split in proportion to what the payment had put on each bill.
        assertEquals(setOf(listOf(refund.getValue("id"), "cement", "75000"), listOf(refund.getValue("id"), "tiles", "25000")),
            added(before, after, "payment_allocations").map { it.pick("paymentId", "expenseId", "amountPaise") }.toSet())
    }

    // --- The payment form

    private fun paymentForm(): LedgerViewModel {
        val vm = model {
            saveVendor(VendorInfo("x", project, "Supplier X"))
            saveVendor(VendorInfo("y", project, "Supplier Y"))
            bill("cement", "Cement", 500_000, "x")
            bill("tiles", "Floor tiles", 100_000, "y")
            listOf("One", "Two", "Three", "Four").forEachIndexed { index, name ->
                saveInstalment(InstalmentInput(id = "p${index + 1}", projectId = project, title = "Plan $name", amountPaise = 200_000,
                    dueDate = "2030-0${index + 1}-01", vendorId = "x"))
            }
        }
        compose.runOnUiThread { vm.openNewEntry("Payment") {} }
        compose.waitUntil(10_000) { vm.state.value.draft.kind == "Payment" }
        compose.setContent { MaterialTheme { EntryScreen(vm, actions) { saved++ } } }
        return vm
    }

    private fun LedgerViewModel.linked(bill: String, plan: String) =
        compose.waitUntil(10_000) { state.value.draft.get("expense") == bill && state.value.draft.get("instalment") == plan }

    private fun saveEntry() {
        compose.onNodeWithText("Review").performClick()
        compose.onNodeWithText("Save entry").performClick()
        compose.waitUntil(10_000) { saved == 1 }
    }

    @Test fun aPastedGroupedAmountIsKeptWithoutItsCommas() {
        val vm = paymentForm()
        reach(hasText("How much did you pay?")).performTextReplacement("1,50,000")
        compose.waitUntil(10_000) { vm.state.value.draft.get("amount") == "150000" }
    }

    @Test fun payingAPlanFromThePickersPostsTheChosenPlanAndBill() {
        val vm = paymentForm()
        reach(hasText("A plan")).performClick()
        reach(hasText("Choose another plan, 1 more")).performClick()
        inDialog("Plan Four").performClick()
        vm.linked("", "p4")
        reach(hasText("Is there a bill for this work?")).performClick()
        inDialog("Cement").performClick()
        vm.linked("cement", "p4")
        reach(hasText("How much did you pay?")).performTextReplacement("700")
        val before = rows()
        saveEntry()

        val after = rows()
        assertOnly(before, after, grown = setOf("payments", "payment_allocations"))
        val payment = added(before, after, "payments").single()
        assertEquals(listOf("PAYMENT", "70000", "p4", "x"), payment.pick("kind", "amountPaise", "instalmentId", "vendorId"))
        assertEquals(listOf(payment.getValue("id"), "cement", "70000"),
            added(before, after, "payment_allocations").single().pick("paymentId", "expenseId", "amountPaise"))
    }

    @Test fun aPlanOfAnotherSupplierTakesTheBillOffAndSaysSo() {
        val vm = paymentForm()
        reach(hasText("A plan")).performClick()
        reach(hasText("Is there a bill for this work?")).performClick()
        inDialog("Floor tiles").performClick()
        vm.linked("tiles", "")
        // As the form opens when the bill's own page is where paying was chosen.
        compose.runOnUiThread { vm.field("description", "Payment for Floor tiles") }
        reach(hasText("Plan One")).performClick()
        vm.linked("", "p1")
        compose.onNodeWithText("The bill was taken off: it is for another supplier.").assertIsDisplayed()
        // The pick worked: it is a notice on the form, not the app's "Action failed".
        assertNull(vm.state.value.actionError)
        val before = rows()
        saveEntry()

        val after = rows()
        assertOnly(before, after, grown = setOf("payments"))
        assertEquals(listOf("200000", "p1", "x", "Description: Payment for Plan One"),
            added(before, after, "payments").single().pick("amountPaise", "instalmentId", "vendorId", "note"))
    }

    @Test fun aBillOfAnotherSupplierTakesThePlanOffAndSaysSo() {
        val vm = paymentForm()
        reach(hasText("A bill")).performClick()
        reach(hasText("Is this also a planned payment?")).performClick()
        inDialog("Plan One").performClick()
        vm.linked("", "p1")
        compose.runOnUiThread { vm.field("description", "Payment for Plan One") }
        reach(hasText("Floor tiles")).performClick()
        vm.linked("tiles", "")
        compose.onNodeWithText("The planned payment was taken off: it is for another supplier.").assertIsDisplayed()
        // The pick worked: it is a notice on the form, not the app's "Action failed".
        assertNull(vm.state.value.actionError)
        val before = rows()
        saveEntry()

        val after = rows()
        assertOnly(before, after, grown = setOf("payments", "payment_allocations"))
        val payment = added(before, after, "payments").single()
        assertEquals(listOf("100000", "null", "y", "Description: Payment for Floor tiles"), payment.pick("amountPaise", "instalmentId", "vendorId", "note"))
        assertEquals(listOf(payment.getValue("id"), "tiles", "100000"),
            added(before, after, "payment_allocations").single().pick("paymentId", "expenseId", "amountPaise"))
    }

    @Test fun theAppsOwnWordsGoWithTheBillOrPlanTakenOffInTheSecondRow() {
        val vm = paymentForm()
        reach(hasText("A plan")).performClick()
        reach(hasText("Plan One")).performClick()
        vm.linked("", "p1")
        reach(hasText("Is there a bill for this work?")).performClick()
        inDialog("Cement").performClick()
        vm.linked("cement", "p1")
        // As the form opens when the bill's own page is where paying was chosen.
        compose.runOnUiThread { vm.field("description", "Payment for Cement") }
        reach(hasText("Is there a bill for this work?")).performClick()
        inDialog("No bill").performClick()
        vm.linked("", "p1")
        assertEquals("", vm.state.value.draft.get("description"))

        reach(hasText("A bill")).performClick()
        reach(hasText("Cement")).performClick()
        vm.linked("cement", "p1")
        compose.runOnUiThread { vm.field("description", "Payment for Plan One") }
        reach(hasText("Is this also a planned payment?")).performClick()
        inDialog("Not a planned payment").performClick()
        vm.linked("cement", "")
        val before = rows()
        saveEntry()

        assertEquals(listOf("500000", "null", "x", ""),
            added(before, rows(), "payments").single().pick("amountPaise", "instalmentId", "vendorId", "note"))
    }

    @Test fun theSavedPlanOfABillComesWithItFromThePickersAndGoesWithIt() {
        val vm = model {
            saveVendor(VendorInfo("x", project, "Supplier X"))
            listOf("p1" to "Plan One", "p2" to "Plan Two").forEach { (id, title) ->
                saveInstalment(InstalmentInput(id = id, projectId = project, title = title, amountPaise = 200_000, dueDate = "2030-01-01", vendorId = "x"))
            }
            saveExpense(ExpenseInput(id = "slab", projectId = project, description = "Slab labour", amountPaise = 200_000, date = "2026-01-05",
                vendorId = "x", instalmentId = "p1"))
            bill("cement", "Cement", 500_000, "x")
        }
        compose.runOnUiThread { vm.openNewEntry("Payment") {} }
        compose.waitUntil(10_000) { vm.state.value.draft.kind == "Payment" }
        compose.setContent { MaterialTheme { EntryScreen(vm, actions) { saved++ } } }
        reach(hasText("A plan")).performClick()
        reach(hasText("Plan One")).performClick()
        vm.linked("slab", "p1")
        reach(hasText("Plan Two")).performClick()
        vm.linked("", "p2")
        reach(hasText("In advance")).performClick()
        vm.linked("", "")
        reach(hasText("A bill")).performClick()
        reach(hasText("Slab labour")).performClick()
        vm.linked("slab", "p1")
        reach(hasText("Choose another unpaid bill")).performClick()
        inDialog("Cement").performClick()
        vm.linked("cement", "")
    }

    @Test fun aContractEditKeptWithoutItsCancelledCashStillCountsIt() {
        val vm = model {
            saveCommitment(CommitmentInput(id = "c", projectId = project, title = "Wiring", amountPaise = 300_000, date = "2026-01-01",
                schedules = (1..3).map { InstalmentInput(id = "i$it", projectId = project, title = "Wiring $it", amountPaise = 100_000,
                    dueDate = "2030-0$it-01", commitmentId = "c") }))
            savePayment(PaymentInput(id = "pay", projectId = project, amountPaise = 10_000, date = "2026-01-10", instalmentId = "i3"))
            cancelInstalment("i3", 0)
        }
        val contract = runBlocking { repository.commitments(project).first().single() }
        val plans = runBlocking { repository.instalments(project).first() }
        compose.runOnUiThread { vm.editCommitment(contract, plans) {} }
        compose.waitUntil(10_000) { vm.state.value.draft.get("cancelledPaid") == "10000" }
        // As a draft kept by the earlier version has it.
        compose.runOnUiThread { vm.field("cancelledPaid", "") }
        compose.setContent { MaterialTheme { EntryScreen(vm, actions) { saved++ } } }
        compose.waitUntil(10_000) { vm.state.value.draft.get("cancelledPaid") == "10000" }
    }

    // --- A saved contract

    @Test fun editingAContractWithAPaidInstalmentKeepsEveryInstalment() {
        val vm = model {
            saveVendor(VendorInfo("x", project, "Supplier X"))
            saveCommitment(CommitmentInput(id = "c", projectId = project, title = "Wiring", amountPaise = 300_000, date = "2026-01-01",
                vendorId = "x", schedules = (1..3).map {
                    InstalmentInput(id = "i$it", projectId = project, title = "Wiring $it", amountPaise = 100_000, dueDate = "2030-0$it-01",
                        commitmentId = "c", vendorId = "x", remind = true, reminderDays = 7, note = "Stage $it")
                }))
            savePayment(PaymentInput(id = "pay", projectId = project, amountPaise = 100_000, date = "2026-01-10", vendorId = "x", instalmentId = "i1"))
        }
        var editing by mutableStateOf(false)
        compose.setContent {
            MaterialTheme {
                if (editing) EntryScreen(vm, actions) { saved++ }
                else DetailScreen(vm, "c", "COMMITMENT", actions, { editing = true }, { _, _ -> })
            }
        }
        val before = rows()
        reach(hasText("Edit contract")).performClick()
        compose.waitUntil(10_000) { editing }
        reach(hasText("What was agreed?")).performTextReplacement("Rewiring")
        compose.onNodeWithText("Review changes").performClick()
        compose.onNodeWithText("Save", substring = true).performClick()
        compose.waitUntil(10_000) { saved == 1 }

        val after = rows()
        val renamed = setOf("title", "revision")
        assertOnly(before, after, changed = mapOf("commitments/c" to renamed, "instalments/i1" to renamed,
            "instalments/i2" to renamed, "instalments/i3" to renamed))
        assertEquals("Rewiring", after.getValue("commitments").getValue("c")["title"])
        assertEquals((1..3).map { "Rewiring $it" }, (1..3).map { after.getValue("instalments").getValue("i$it")["title"] })
    }

    // --- Categories

    @Test fun mergingACategoryMovesItsUseToTheTargetAndKeepsTheLog() {
        fun cost(id: String, paise: Long) = ClassificationPart(id, "COST", paise)
        val vm = model {
            saveClassification(ClassificationInfo("scaffold", project, "Scaffolding hire", "COST_HEAD"))
            saveClassification(ClassificationInfo("sundries", project, "Site sundries", "COST_HEAD"))
            saveClassification(ClassificationInfo("power", project, "Power", "COST_HEAD"))
            bill("poles", "Poles", 12_345, classes = listOf(cost("scaffold", 12_345)))
            bill("tape", "Tape", 5_000, classes = listOf(cost("sundries", 5_000)))
            bill("cable", "Cable", 7_000, classes = listOf(cost("power", 7_000)))
            bill("mixed", "Mixed", 3_000, classes = listOf(cost("scaffold", 1_000), cost("sundries", 2_000)))
            saveInstalment(InstalmentInput(id = "due", projectId = project, title = "Hire due", amountPaise = 9_000, dueDate = "2030-01-01",
                classificationIds = listOf("scaffold")))
        }
        compose.setContent { WebTheme { CategoriesScreen(vm) } }
        val before = rows()
        fun allocation(expense: String, category: String) = before.id("classification_allocations", "expenseId" to expense, "classificationId" to category)
        await(hasContentDescription("Options for Scaffolding hire"))
        compose.onNodeWithContentDescription("Options for Scaffolding hire").performClick()
        compose.onNodeWithText("Merge into another cost head").performClick()
        inDialog("Site sundries").performClick()
        compose.onNodeWithText("Scaffolding hire into Site sundries.", substring = true).assertExists()
        compose.onNodeWithText("Merge category").performClick()
        compose.waitUntil(10_000) { vm.state.value.message == "Categories merged" }

        val after = rows()
        val planned = before.id("planned_classifications", "instalmentId" to "due")
        // Only the source is archived, never renamed; the target's own row and every earlier log row stay as they were.
        assertOnly(before, after,
            changed = mapOf("classifications/scaffold" to setOf("archived"),
                "classification_allocations/${allocation("poles", "scaffold")}" to setOf("classificationId"),
                "classification_allocations/${allocation("mixed", "sundries")}" to setOf("amountPaise"),
                "planned_classifications/$planned" to setOf("classificationId"),
                "expenses/poles" to setOf("revision"), "expenses/mixed" to setOf("revision"), "instalments/due" to setOf("revision")),
            removed = setOf("classification_allocations/${allocation("mixed", "scaffold")}"))
        val now = after.getValue("classification_allocations")
        assertEquals(listOf("sundries", "12345"), now.getValue(allocation("poles", "scaffold")).pick("classificationId", "amountPaise"))
        assertEquals("3000", now.getValue(allocation("mixed", "sundries"))["amountPaise"])
        assertEquals("sundries", after.getValue("planned_classifications").getValue(planned)["classificationId"])
    }
}
