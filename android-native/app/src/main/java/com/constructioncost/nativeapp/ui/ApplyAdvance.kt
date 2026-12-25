package com.constructioncost.nativeapp.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.constructioncost.nativeapp.domain.*
import kotlinx.coroutines.flow.first

/**
 * Puts money already paid onto an unpaid bill. It posts no new cash. A set [amountPaise] means a supplier's Apply opened it:
 * only that supplier's advances ([supplier] null is no supplier named) are offered, with the amount that button showed.
 */
@Composable
internal fun ApplyAdvance(vm: LedgerViewModel, supplier: String? = null, amountPaise: Long? = null) {
    val state by vm.state.collectAsStateWithLifecycle()
    val project = state.projectId
    val payments = remember(project) { vm.repository.payments(project) }.readLedger(vm) ?: return StartupScreen("Loading saved records")
    val balances = remember(payments) { advanceBalances(payments) }
    fun available(id: String): Long = balances[id] ?: 0L
    val advances = payments.filter { it.kind == "PAYMENT" && available(it.id) > 0 && (amountPaise == null || it.vendorId == supplier) }
    // The most one advance can cover; the total on a supplier's button can be more than any single advance holds.
    fun prefill(id: String, whole: Long) = filledAmount(minOf(whole, balances[id] ?: whole))
    // A lone advance is already chosen.
    var source by rememberSaveable(project) { mutableStateOf(advances.singleOrNull()?.id.orEmpty()) }
    var target by rememberSaveable(project) { mutableStateOf("") }
    var amount by rememberSaveable(project) { mutableStateOf(amountPaise?.let { prefill(source, it) }.orEmpty()) }
    // Survives process death so a retried apply replays instead of posting a second allocation.
    var advanceKey by rememberSaveable(project) { mutableStateOf(newId()) }
    var picker by rememberSaveable(project) { mutableStateOf("") }
    val selected = payments.firstOrNull { it.id == source }
    val bill = if (target.isBlank()) null else ledgerLookup(vm, target) { vm.repository.expenseRow(target) }?.value
    // Applying an advance pays the bill only; the payment planned for it stays due.
    val plan = if (target.isBlank()) null else ledgerLookup(vm, target, project) {
        vm.repository.expense(target)?.instalmentId?.let { id ->
            vm.repository.instalments(project).first().firstOrNull { it.id == id && !it.cancelled && it.outstandingPaise > 0 }
        }
    }?.value
    // Before a source is chosen, a supplier's Apply already limits the bills to that supplier's and unnamed ones.
    val owner = if (selected != null) selected.vendorId else if (amountPaise != null) supplier else null
    val loaded = remember(project, owner) { vm.repository.expenses(project, ExpenseFilter(status = "OUTSTANDING", payableTo = owner), 3, 0) }.readLedger(vm)
    val parsed = runCatching { Money.parse(amount) }
    val value = parsed.getOrNull()
    val overAdvance = value != null && selected != null && value > available(source)
    val overBill = value != null && bill != null && value > bill.outstandingPaise
    val problem = parsed.exceptionOrNull()?.message?.takeIf { amount.isNotBlank() }
        ?: "That is more than the ${Money.format(available(source))} left on this payment.".takeIf { overAdvance }
        ?: bill?.takeIf { overBill }?.let { "That is more than the ${Money.format(it.outstandingPaise)} still unpaid on this bill." }

    fun pickSource(id: String) {
        source = id; target = ""
        if (amountPaise != null) amount = prefill(id, amountPaise)
    }
    fun pickBill(row: ExpenseRow) {
        target = row.id
        if (amount.isBlank() && selected != null) amount = filledAmount(minOf(available(source), row.outstandingPaise))
    }
    fun apply() {
        vm.command("Advance applied") {
            val paise = Money.parse(amount)
            require(source.isNotBlank() && target.isNotBlank() && paise <= available(source)) {
                "Choose a payment, a bill and an amount within the available advance."
            }
            vm.repository.allocateAdvance(source, target, paise, advanceKey)
            source = ""; target = ""; amount = ""; advanceKey = newId()
        }
    }

    val figures = if (value == null) emptyList()
        else listOf(SaveFigure(MoneyKind.CASH, "Goes on the bill", value), SaveFigure(MoneyKind.CASH, "No new cash"))
    val large = largeText()
    // Shown beside the form on a wide screen only: applying has no review step of its own.
    val live = if (value == null || problem != null || selected == null || bill == null) null else {
        val left = bill.outstandingPaise - value
        PaySlip("This will post", RecordKind.APPLY, Money.format(value), bill.description,
            listOf(PaySlipRow(MoneyKind.CASH, "Goes on the bill", if (left > 0) "${Money.format(left)} still unpaid" else "Paid in full", value)),
            "You already paid this money. No new cash leaves.",
            listOf("From" to selected.vendorName.ifBlank { "No supplier named" }, "Paid on" to shortDate(selected.date)))
    }
    val slip: (@Composable ColumnScope.() -> Unit)? = if (live == null) null else { { PaySlipBody(live) } }
    val applyBar: @Composable (List<SaveFigure>, Boolean) -> Unit = { shown, onInk ->
        ReviewBar(shown,
            if (state.saving) "Saving…" else value?.let { "Apply ${Money.format(it)} to this bill" } ?: "Apply to this bill",
            !state.saving && loaded != null, ::apply, state.actionError, button = Modifier.testTag("apply"), onInk = onInk)
    }
    WithSlip(slip, problem, foot = { applyBar(emptyList(), true) }) { two -> BoxWithConstraints(Modifier.fillMaxSize()) {
        val figuresInList = large || maxHeight < 520.dp
        Column(Modifier.fillMaxSize()) {
            LazyColumn(Modifier.weight(1f).padding(horizontal = 12.dp).testTag("apply-advance"), verticalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(top = 4.dp, bottom = 16.dp)) {
                item(key = "heading") {
                    Text("You already paid this money. No new cash leaves.", Modifier.padding(horizontal = 10.dp), color = WebColors.muted,
                        style = MaterialTheme.typography.bodyLarge)
                }
                item(key = "source") {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        SmallHeading("From this payment", Modifier.padding(horizontal = 10.dp))
                        BillCard(spacing = 4) {
                            if (advances.isEmpty()) Text("No payment has money left to apply. Record a payment in advance first.", color = WebColors.muted)
                            val shown = if (selected != null) listOf(selected) else advances.take(3)
                            shown.filter { available(it.id) > 0 }.forEach { row ->
                                AdvanceCard(row, available(row.id), row.id == source) { if (row.id != source) pickSource(row.id) }
                            }
                            val more = advances.count { row -> shown.none { it.id == row.id } }
                            if (more > 0) PayFindButton("Choose another payment, $more more") { picker = "source" }
                        }
                    }
                }
                item(key = "bill") {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Column(Modifier.padding(horizontal = 10.dp)) {
                            SmallHeading("To an unpaid bill")
                            val name = if (selected != null) selected.vendorName else advances.firstOrNull { it.vendorId == owner }?.vendorName.orEmpty()
                            if (owner != null && name.isNotBlank()) Text("From $name, or with no supplier", color = WebColors.muted,
                                style = MaterialTheme.typography.bodyMedium)
                        }
                        BillCard(spacing = 4) {
                            val unpaid = loaded.orEmpty().filter { it.outstandingPaise > 0 }
                            val shown = if (target.isNotBlank()) listOfNotNull(bill) else unpaid.take(3)
                            if (loaded == null) Text("Loading unpaid bills")
                            shown.forEach { row ->
                                PayPickCard(RecordKind.BILL, row.description,
                                    listOf(row.vendorName, shortDate(row.date)).filter { it.isNotBlank() }.joinToString(", "),
                                    row.outstandingPaise, "unpaid", row.id == target, Modifier.testTag("apply-bill")) { pickBill(row) }
                            }
                            if (loaded != null) PayFindButton(if (target.isBlank()) "Find an unpaid bill" else "Find another unpaid bill") { picker = "bill" }
                        }
                    }
                }
                item(key = "amount") {
                    PayAmountField("Amount to apply", amount,
                        problem ?: selected?.let { applyLimitWords(available(source), bill?.outstandingPaise) }, problem != null,
                        !state.saving) { amount = it }
                }
                if (bill != null && value != null && !overBill) item(key = "after") {
                    PayBillAfter("This bill, after applying", billAfter(bill.amountPaise, bill.settledPaise, bill.outstandingPaise, value))
                }
                if (plan != null) item(key = "plan") {
                    PayNotice(WebColors.alert) {
                        Text("The planned payment \"${plan.title}\" stays due after this. If the advance covers it, cancel the plan so it is not paid twice.",
                            color = WebColors.alertInk)
                    }
                }
                if (!two && figuresInList && figures.isNotEmpty()) item(key = "figures") { BillCard { SaveColumns(figures) } }
            }
            if (!two) applyBar(if (figuresInList) emptyList() else figures, false)
        }
    } }

    when (picker) {
        "source" -> PayPickerDialog("Choose a payment", { picker = "" }) {
            LazyColumn(Modifier.weight(1f, fill = false).heightIn(max = 400.dp)) {
                items(advances, key = { it.id }) { row ->
                    AdvanceCard(row, available(row.id), row.id == source) { if (row.id != source) pickSource(row.id); picker = "" }
                }
            }
        }
        "bill" -> PayBillPicker(vm, project, bill, owner, null, { row -> if (row != null) pickBill(row) }) { picker = "" }
    }
}

@Composable
private fun AdvanceCard(row: PaymentRow, available: Long, chosen: Boolean, click: () -> Unit) {
    PayPickCard(RecordKind.APPLY, row.vendorName.ifBlank { "No supplier" }, "Paid ${longDateWords(row.date)}", available, "available", chosen,
        Modifier.testTag("advance-source"), click)
}
