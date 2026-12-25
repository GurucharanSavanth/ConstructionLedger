package com.constructioncost.nativeapp.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.constructioncost.nativeapp.data.repository.LedgerRepository
import com.constructioncost.nativeapp.domain.ClassificationInfo
import com.constructioncost.nativeapp.domain.ClassificationPart
import com.constructioncost.nativeapp.domain.DetailedAmount
import com.constructioncost.nativeapp.domain.ExpenseInput
import com.constructioncost.nativeapp.domain.ExpenseLineInput
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class InvoiceLineEditorTest {
    @get:Rule(order = 0) val preferences = TestPreferencesRule()
    private var testRepository: LedgerRepository? = null
    private val models = ViewModelStore()
    @get:Rule(order = 1) val databaseCleanup = object : ExternalResource() {
        override fun after() {
            InstrumentationRegistry.getInstrumentation().runOnMainSync { models.clear() }
            testRepository?.close(); testRepository = null
        }
    }
    @get:Rule(order = 2) val compose = createAndroidComposeRule<ComponentActivity>()

    private fun viewModel(): LedgerViewModel {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = LedgerRepository.inMemory(context).also { testRepository = it }
        runBlocking { repository.ensureDefaultProject() }
        lateinit var model: LedgerViewModel
        compose.activityRule.scenario.onActivity {
            model = LedgerViewModel(context, repository,
                SavedStateHandle(mapOf("project" to "default-project")), preferences.preferences.store)
            models.put("entry-line-editor", model)
        }
        runBlocking { withTimeout(5_000) { model.state.first { it.ready } } }
        return model
    }

    @Test fun unfinishedLineEditRetainsIdentityAndFieldsAfterRecreation() {
        val line = ExpenseLineInput("existing-line", "Original line", 10_000)
        val draft = mutableStateOf(EntryDraft.fresh("project").with("invoiceLines",
            JSONArray(listOf(LedgerViewModel.lineJson(line))).toString()))
        val model = viewModel()
        val restoration = StateRestorationTester(compose)
        restoration.setContent { MaterialTheme { Column {
            InvoiceLines(model, "default-project", draft.value, { key, value -> draft.value = draft.value.with(key, value) }, emptyList())
        } } }
        compose.onNodeWithText("Original line").performClick()
        compose.onNodeWithText("What is it?").performTextReplacement("Edited before recreation")
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Line final amount (₹)"))
        compose.onNodeWithText("Line final amount (₹)").performTextReplacement("250")
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Line 1").assertExists()
        compose.onNodeWithText("Keep line").performClick()
        compose.runOnIdle {
            val restored = LedgerViewModel.readLines(draft.value.get("invoiceLines")).single()
            assertEquals("existing-line", restored.id)
            assertEquals("Edited before recreation", restored.description)
            assertEquals(25_000L, restored.amountPaise)
        }
    }

    @Test fun addingLineKeepsCalculatedPurchaseWithoutDirectAmount() {
        val draft = mutableStateOf(EntryDraft.fresh("project").with("description", "Cement")
            .with("mode", "CALCULATED").with("quantity", "2").with("rate", "50"))
        val model = viewModel()
        compose.setContent { MaterialTheme { Column { InvoiceLines(model, "default-project", draft.value, { key, value -> draft.value = draft.value.with(key, value) }, emptyList()) } } }
        compose.onNodeWithText("Add a line").performClick()
        compose.onNodeWithText("What is it?").performTextReplacement("Sand")
        compose.onNodeWithText("Line final amount (₹)").performTextReplacement("200")
        compose.onNodeWithText("Keep line").performClick()
        compose.runOnIdle {
            val expense = LedgerViewModel.expense(draft.value)
            assertEquals(listOf("Cement", "Sand"), expense.lines.map { it.description })
            assertEquals(listOf(10_000L, 20_000L), expense.lines.map { it.amountPaise })
            assertEquals("CALCULATED", expense.lines.first().mode)
            assertEquals(30_000L, expense.amountPaise)
        }
    }

    @Test fun invalidFirstItemCannotBeSilentlyReplaced() {
        val draft = mutableStateOf(EntryDraft.fresh("project").with("description", "Cement").with("amount", "invalid"))
        val model = viewModel()
        compose.setContent { MaterialTheme { Column { InvoiceLines(model, "default-project", draft.value, { key, value -> draft.value = draft.value.with(key, value) }, emptyList()) } } }
        compose.onNodeWithText("Add a line").performClick()
        compose.onNodeWithText("What is it?").performTextReplacement("Sand")
        compose.onNodeWithText("Line final amount (₹)").performTextReplacement("200")
        compose.onNodeWithText("Keep line").performClick()
        compose.onNodeWithText("Line 2").assertExists()
        compose.runOnIdle {
            assertEquals("invalid", draft.value.get("amount"))
            assertEquals("", draft.value.get("invoiceLines"))
        }
    }

    @Test fun addingLineKeepsExistingPurchaseAsFirstLine() {
        val draft = mutableStateOf(EntryDraft.fresh("project").with("description", "Cement")
            .with("amount", "18500"))
        val model = viewModel()
        compose.setContent { MaterialTheme { Column { InvoiceLines(model, "default-project", draft.value, { key, value -> draft.value = draft.value.with(key, value) }, emptyList()) } } }
        compose.onNodeWithText("Add a line").performClick()
        compose.onNodeWithText("What is it?").performTextReplacement("Sand")
        compose.onNodeWithText("Line final amount (₹)").performTextReplacement("1500")
        compose.onNodeWithText("Keep line").performClick()
        compose.runOnIdle {
            val lines = LedgerViewModel.expense(draft.value).lines
            assertEquals(listOf("Cement", "Sand"), lines.map { it.description })
            assertEquals(listOf(1_850_000L, 150_000L), lines.map { it.amountPaise })
        }
    }

    @Test fun describedBillWithNoAmountKeepsItsFirstLine() {
        val draft = mutableStateOf(EntryDraft.fresh("project").with("description", "Cement and sand").with("nature", "Transport"))
        val model = viewModel()
        compose.setContent { MaterialTheme { Column { InvoiceLines(model, "default-project", draft.value, { key, value -> draft.value = draft.value.with(key, value) }, emptyList()) } } }
        compose.onNodeWithText("becomes line 1", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Add a line").performClick()
        compose.onNodeWithText("Line 1").assertExists()
        compose.onNodeWithText("What is it?").performTextReplacement("Sand")
        compose.onNodeWithText("Line final amount (₹)").performTextReplacement("500")
        compose.onNodeWithText("Keep line").performClick()
        compose.runOnIdle {
            assertEquals(listOf("Sand"), LedgerViewModel.expense(draft.value).lines.map { it.description })
            assertEquals("Transport", LedgerViewModel.expense(draft.value).lines.single().nature)
            assertEquals(50_000L, LedgerViewModel.amount(draft.value))
        }
    }

    @Test fun anAmountLeftFromBeforeQuantityAndRateDoesNotCarryTheBill() {
        fun draft(quantity: String) = EntryDraft.fresh("project").with("description", "Cement").with("amount", "500")
            .with("mode", "CALCULATED").with("quantity", quantity)
        val line = ExpenseLineInput("second", "Sand", 30_000L)
        val kept = draft("").with(LedgerViewModel.keepInvoiceLine(draft(""), line, null))
        assertEquals(listOf("Sand"), LedgerViewModel.expense(kept).lines.map { it.description })
        val refusal = runCatching { LedgerViewModel.keepInvoiceLine(draft("2"), line, null) }.exceptionOrNull()?.message
        assertEquals("The bill's rate is missing. Fill it in, or clear both.", refusal)
    }

    private fun EntryDraft.with(changes: Map<String, String>) = changes.entries.fold(this) { draft, (key, value) -> draft.with(key, value) }

    @Test fun reopeningACarriedChargedCalculationKeepsItsCharges() {
        val draft = mutableStateOf(EntryDraft.fresh("project").with("description", "Cement").with("mode", "CALCULATED")
            .with("quantity", "10").with("rate", "100").with("discountAmount", "100").with("taxPercent", "18"))
        val model = viewModel()
        compose.setContent { MaterialTheme { Column { InvoiceLines(model, "default-project", draft.value, { key, value -> draft.value = draft.value.with(key, value) }, emptyList()) } } }
        compose.onNodeWithText("Add a line").performClick()
        compose.onNodeWithText("What is it?").performTextReplacement("Sand")
        compose.onNodeWithText("Line final amount (₹)").performTextReplacement("50")
        compose.onNodeWithText("Keep line").performClick()
        compose.runOnIdle { assertEquals(111_200L, LedgerViewModel.amount(draft.value)) }
        compose.onNodeWithText("Cement").performClick()
        compose.onNodeWithText("Keep line").performClick()
        compose.runOnIdle { assertEquals(listOf(106_200L, 5_000L), LedgerViewModel.expense(draft.value).lines.map { it.amountPaise }) }
    }

    /** The released app saved a carried bill as quantity and rate with its discount and tax already in the amount. */
    @Test fun aLineSavedWithItsChargesKeepsThemWhenKeptAgain() {
        val cement = ExpenseLineInput("a", "Cement", 106_200L, "CALCULATED", "10", "100", legacyJson = "{\"mode\":\"CALCULATED\"}")
        val draft = mutableStateOf(EntryDraft.fresh("project").with("description", "Cement").with("amount", "1112")
            .with("invoiceLines", JSONArray(listOf(cement, ExpenseLineInput("b", "Sand", 5_000L)).map(LedgerViewModel::lineJson)).toString()))
        val model = viewModel()
        compose.setContent { MaterialTheme { Column { InvoiceLines(model, "default-project", draft.value, { key, value -> draft.value = draft.value.with(key, value) }, emptyList()) } } }
        compose.onNodeWithText("Cement").performClick()
        compose.onNodeWithText("Keep line").performClick()
        compose.runOnIdle { assertEquals(listOf(106_200L, 5_000L), LedgerViewModel.expense(draft.value).lines.map { it.amountPaise }) }
    }

    @Test fun invoiceChargeSharesDoNotDependOnLineOrder() {
        fun draft(vararg ids: String) = EntryDraft.fresh("project").with("description", "Invoice").with("invoiceCharges", "true").with("taxPercent", "18")
            .with("invoiceLines", JSONArray(ids.map { id -> LedgerViewModel.lineJson(ExpenseLineInput(id, id, mapOf("a" to 333L, "b" to 333L, "c" to 334L).getValue(id))) }).toString())
        val entered = LedgerViewModel.expense(draft("a", "b", "c")).lines.associate { it.id to it.amountPaise }
        val reloaded = LedgerViewModel.expense(draft("c", "a", "b")).lines.associate { it.id to it.amountPaise }
        assertEquals(mapOf("a" to 393L, "b" to 393L, "c" to 394L), entered)
        assertEquals(entered, reloaded)
    }

    @Test fun editingAnOlderBillKeepsItsStoredChargeShares() {
        val bases = mapOf("a" to 333L, "b" to 333L, "c" to 334L)
        val stored = mapOf("a" to 394L, "b" to 392L, "c" to 394L) // as an older release allocated them, in entry order
        val draft = EntryDraft.fresh("project").with("description", "Old invoice").with("invoiceCharges", "true").with("taxPercent", "18")
            .with("originalAmount", "1180").with("originalShares", org.json.JSONObject(stored).toString()).with("originalBases", org.json.JSONObject(bases).toString())
            .with("invoiceLines", JSONArray(listOf("c", "a", "b").map { LedgerViewModel.lineJson(ExpenseLineInput(it, it, bases.getValue(it))) }).toString())
        assertEquals(stored, LedgerViewModel.expense(draft).lines.associate { it.id to it.amountPaise })
    }

    /** A store with the default project and two cost heads, closed by the cleanup rule. */
    private fun billStore(): LedgerRepository {
        val repository = LedgerRepository.inMemory(InstrumentationRegistry.getInstrumentation().targetContext).also { testRepository = it }
        runBlocking {
            repository.ensureDefaultProject()
            repository.saveClassification(ClassificationInfo("materials", "default-project", "Materials", "COST_HEAD"))
            repository.saveClassification(ClassificationInfo("labour", "default-project", "Labour", "COST_HEAD"))
        }
        return repository
    }

    /** What the Ledger's cost-head totals say, by head. */
    private fun headTotals(repository: LedgerRepository): Map<String, Long> = runBlocking {
        repository.insights("default-project", dimension = "COST").first().filter { it.id != null }.associate { it.id!! to it.amountPaise }
    }

    @Test fun aSavedChargedBillReopensWithTheSameLineSharesAndCategoryTotals() {
        val repository = billStore()
        val bases = mapOf("a" to 333L, "b" to 333L, "c" to 334L)
        val heads = mapOf("a" to "materials", "b" to "materials", "c" to "labour")
        // Entered c, a, b: neither the shares nor the head totals may follow the entry order.
        val lines = listOf("c", "a", "b").map { LedgerViewModel.withLineClasses(ExpenseLineInput(it, it, bases.getValue(it)), mapOf("COST" to heads.getValue(it))) }
        val draft = EntryDraft.fresh("default-project").with("description", "Invoice").with("invoiceCharges", "true").with("taxPercent", "18")
            .with("invoiceLines", JSONArray(lines.map(LedgerViewModel::lineJson)).toString())
        runBlocking { repository.saveExpense(LedgerViewModel.expense(draft)) }
        fun reopen(): ExpenseInput {
            val saved = runBlocking { repository.expense(draft.id) }!!
            assertEquals(1_180L, saved.amountPaise)
            assertEquals(mapOf("a" to 393L, "b" to 393L, "c" to 394L), saved.lines.associate { it.id to it.amountPaise })
            assertEquals(mapOf("materials" to 786L, "labour" to 394L), saved.classifications.associate { it.classificationId to it.amountPaise })
            assertEquals(mapOf("materials" to 786L, "labour" to 394L), headTotals(repository))
            return saved
        }
        val saved = reopen()
        // Edit only the note the way the editor does: no paise may move between lines or heads.
        runBlocking { repository.saveExpense(LedgerViewModel.expense(LedgerViewModel.draftForExpense(saved).with("note", "Checked"))) }
        assertEquals("Checked", reopen().note)
    }

    @Test fun aSavedOlderBillReopensWithItsStoredSharesAndCategoryTotals() {
        val repository = billStore()
        val bases = mapOf("a" to 333L, "b" to 333L, "c" to 334L)
        val shares = mapOf("a" to 394L, "b" to 392L, "c" to 394L) // as an older release allocated them, in entry order
        val heads = mapOf("a" to "materials", "b" to "labour", "c" to "materials")
        val lines = listOf("a", "b", "c").map { id ->
            ExpenseLineInput(id, id, shares.getValue(id), legacyJson = JSONObject().put("_nativeInvoiceBasePaise", bases.getValue(id))
                .put("_nativeClassifications", JSONObject().put("COST", heads.getValue(id))).toString())
        }
        val totals = mapOf("materials" to 788L, "labour" to 392L)
        runBlocking {
            repository.saveExpense(ExpenseInput("older", projectId = "default-project", description = "Old invoice", amountPaise = 1_180, date = "2026-01-01",
                mode = "CALCULATED", lines = lines, calculation = DetailedAmount("1", "10", taxPercent = "18"),
                classifications = totals.map { (head, paise) -> ClassificationPart(head, "COST", paise) }))
        }
        fun reopen(): ExpenseInput {
            val saved = runBlocking { repository.expense("older") }!!
            assertEquals(shares, saved.lines.associate { it.id to it.amountPaise })
            assertEquals(totals, saved.classifications.associate { it.classificationId to it.amountPaise })
            assertEquals(totals, headTotals(repository))
            return saved
        }
        val saved = reopen()
        // Reallocating the unchanged bill would give 393, 393, 394 and move a paisa between the heads.
        runBlocking { repository.saveExpense(LedgerViewModel.expense(LedgerViewModel.draftForExpense(saved).with("note", "Checked"))) }
        assertEquals("Checked", reopen().note)
    }

    @Test fun savedInvoiceLinesComeBackInTheOrderTyped() {
        val draft = mutableStateOf(EntryDraft.fresh("default-project").with("description", "Cement").with("amount", "3000"))
        val model = viewModel()
        val repository = testRepository!!
        compose.setContent { MaterialTheme { Column { InvoiceLines(model, "default-project", draft.value, { key, value -> draft.value = draft.value.with(key, value) }, emptyList()) } } }
        for ((name, amount) in listOf("Sand" to "2000", "Rods" to "5000")) {
            compose.onNodeWithText("Add a line").performClick()
            compose.onNodeWithText("What is it?").performTextReplacement(name)
            compose.onNodeWithText("Line final amount (₹)").performTextReplacement(amount)
            compose.onNodeWithText("Keep line").performClick()
            compose.onNodeWithText("What is it?").assertDoesNotExist()
        }
        val entered = compose.runOnIdle { draft.value }
        fun saved() = runBlocking { repository.expense(entered.id) }!!
        runBlocking { repository.saveExpense(LedgerViewModel.expense(entered)) }
        assertEquals(listOf("Cement" to 300_000L, "Sand" to 200_000L, "Rods" to 500_000L), saved().lines.map { it.description to it.amountPaise })
        // The place in the id is what keeps the order: random ids would only match it now and then.
        assertEquals(listOf("z0001", "z0002"), saved().lines.drop(1).map { it.id.substringBefore('-') })
        // A line added to the reopened bill goes last, the others keep their ids, and a restore takes them as they are.
        val ids = saved().lines.map { it.id }
        val edit = LedgerViewModel.draftForExpense(saved()).let { it.with(LedgerViewModel.openInvoiceLines(it)) }
        val wire = ExpenseLineInput(LedgerViewModel.newLineId(edit), "Wire", 100_000)
        runBlocking {
            repository.saveExpense(LedgerViewModel.expense(edit.with(LedgerViewModel.keepInvoiceLine(edit, wire, null))))
            repository.replaceRecords(repository.exportRecords())
        }
        assertEquals(ids + wire.id, saved().lines.map { it.id })
        assertEquals(listOf("Cement", "Sand", "Rods", "Wire"), saved().lines.map { it.description })
    }

    @Test fun directLineRetainsOptionalQuantityRateWithoutRecalculatingAmount() {
        val original = ExpenseLineInput("direct", "Cement", 1850000, quantity = "50", rate = "400", quantityUnit = "kg", rateUnit = "kg")
        val draft = mutableStateOf(EntryDraft.fresh("project").with("description", "Invoice")
            .with("amount", "18500").with("invoiceLines", JSONArray(listOf(LedgerViewModel.lineJson(original))).toString()))
        val model = viewModel()
        compose.setContent { MaterialTheme { Column { InvoiceLines(model, "default-project", draft.value, { key, value -> draft.value = draft.value.with(key, value) }, emptyList()) } } }
        compose.onNodeWithText("Cement").performClick()
        compose.onNodeWithText("What is it?").performTextReplacement("Cement checked")
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Quantity (optional)"))
        compose.onNodeWithText("Quantity (optional)").performTextReplacement("60")
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Rate (optional, ₹)"))
        compose.onNodeWithText("Rate (optional, ₹)").performTextReplacement("500")
        compose.onNodeWithText("Keep line").performClick()
        compose.runOnIdle {
            val line = LedgerViewModel.expense(draft.value).lines.single()
            assertEquals(1850000L, line.amountPaise)
            assertEquals("60", line.quantity)
            assertEquals("500", line.rate)
            assertEquals("kg", line.quantityUnit)
        }
    }

    @Test fun descriptionOnlyEditPreservesImportedAreaUnitsAndLiteralCost() {
        val original = ExpenseLineInput("area", "Plaster", 10000, "CALCULATED", "100", "100", "1",
            "sqft", "sq100", "{\"original\":\"legacy\"}")
        val draft = mutableStateOf(EntryDraft.fresh("project").with("description", "Invoice")
            .with("amount", "100").with("invoiceLines", JSONArray(listOf(LedgerViewModel.lineJson(original))).toString()))
        val model = viewModel()
        compose.setContent { MaterialTheme { Column { InvoiceLines(model, "default-project", draft.value, { key, value -> draft.value = draft.value.with(key, value) }, emptyList()) } } }
        compose.onNodeWithText("Plaster").performClick()
        compose.onNodeWithText("What is it?").performTextReplacement("Plaster checked")
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasContentDescription("Quantity unit: sqft"))
        compose.onNodeWithContentDescription("Quantity unit: sqft").assertExists()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasContentDescription("Rate unit: sq100"))
        compose.onNodeWithContentDescription("Rate unit: sq100").assertExists()
        compose.onNodeWithText("Keep line").performClick()
        compose.runOnIdle {
            val line = LedgerViewModel.expense(draft.value).lines.single()
            assertEquals("Plaster checked", line.description)
            assertEquals(10000L, line.amountPaise)
            assertEquals("sqft", line.quantityUnit)
            assertEquals("sq100", line.rateUnit)
            assertEquals("legacy", org.json.JSONObject(line.legacyJson).getString("original"))
        }
    }
}
