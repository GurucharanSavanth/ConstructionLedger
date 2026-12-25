package com.constructioncost.nativeapp.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.constructioncost.nativeapp.domain.*
import java.time.LocalDate

private val payTabs = listOf(PayTab.BILL.name to "A bill", PayTab.PLAN.name to "A plan", PayTab.ADVANCE.name to "In advance")

/** Paid someone: on a bill, on a planned payment, or in advance. */
@Composable
internal fun PaymentForm(form: PayContext) {
    val draft = form.draft
    val vm = form.vm
    val project = form.project
    val today = rememberLedgerDate().today
    // A draft left and reopened comes back on the tab it was switched to.
    var held by rememberSaveable {
        mutableStateOf(vm.payTab?.takeIf { it.first == draft.id }?.let { PayTab.valueOf(it.second) }
            ?: payTabFor(draft.get("expense"), draft.get("instalment")))
    }
    // A linked record always shows on a tab that names it; "In advance" clears the links before it takes over.
    val tab = if (held == PayTab.ADVANCE) payTabFor(draft.get("expense"), draft.get("instalment")) else held
    var picker by rememberSaveable { mutableStateOf("") }
    var whatOpen by rememberSaveable { mutableStateOf(false) }
    var receiptOpen by rememberSaveable { mutableStateOf(false) }
    var noteOpen by rememberSaveable { mutableStateOf(false) }
    var review by remember { mutableStateOf(false) }
    // What the last pick took off, said above Review: a link must not come off unnoticed.
    var takenOff by rememberSaveable { mutableStateOf("") }
    // Once Review is refused, an empty amount says so at its field: the shared message goes when it is read.
    var tried by rememberSaveable { mutableStateOf(false) }

    val loaded = remember(project) { vm.repository.expenses(project, ExpenseFilter(status = "OUTSTANDING"), 76, 0) }.readLedger(vm)
    val unpaid = loaded.orEmpty().filter { it.outstandingPaise > 0 }
    val billId = draft.get("expense")
    // Read by id when the first page does not hold it: the saved label cannot give figures, and nothing is parsed out of it.
    val bill = if (billId.isBlank()) null
        else unpaid.firstOrNull { it.id == billId } ?: ledgerLookup(vm, billId) { vm.repository.expenseRow(billId) }?.value
    val plan = form.plans.firstOrNull { it.id == draft.get("instalment") }
    val billTitle = bill?.description ?: draft.get("expenseLabel", "Previously selected bill")

    val typed = draft.get("amount")
    val parsed = runCatching { Money.parse(typed) }
    val amount = parsed.getOrNull()
    val linkedBill = bill?.let { LinkedBill(it.description, it.outstandingPaise) }
    val linkedPlan = plan?.let { LinkedPlan(it.title, it.outstandingPaise) }
    val limit = paymentLimit(linkedBill, linkedPlan)
    val over = amount != null && limit != null && amount > limit
    val overMessage = limit?.let {
        "That is more than the ${Money.format(it)} still ${if (linkedPlan?.outstandingPaise == it) "due on this plan" else "unpaid on this bill"}."
    }
    val problem = parsed.exceptionOrNull()?.message?.takeIf { typed.isNotBlank() } ?: "Enter the amount".takeIf { tried && typed.isBlank() }
        ?: overMessage.takeIf { over }

    // Only the wording the app wrote itself follows the record it names.
    fun retitle(from: String?, to: String?) {
        if (from != null && draft.get("description") == "Payment for $from") form.change("description", to?.let { "Payment for $it" }.orEmpty())
    }
    fun supplier(id: String?, name: String = form.vendorName(id)) { form.change("vendor", id.orEmpty()); form.change("supplierName", name) }
    /** A record without a supplier leaves the one already chosen, unless that came with the record it [replaces]. */
    fun supplierOf(id: String?, name: String, replaces: String?) {
        if (id != null || draft.get("vendor").isNotBlank() && draft.get("vendor") == replaces) supplier(id, name)
    }
    fun lower(to: Long) {
        if (typed.isBlank() || amount != null && amount > to) form.change("amount", filledAmount(to))
    }
    fun pickBill(row: ExpenseRow?, main: Boolean) {
        val previous = draft.get("expense")
        takenOff = ""
        retitle(bill?.description, row?.description)
        form.change("expense", row?.id.orEmpty())
        form.change("expenseLabel", row?.let { "${it.description} · ${it.vendorName} · ${Money.format(it.outstandingPaise)}" }.orEmpty())
        if (row == null) return
        if (main) {
            val clash = row.vendorId != null && plan?.vendorId != null && plan.vendorId != row.vendorId
            // The app's own "Payment for" text goes with the record that is taken off, or the note would name it.
            if (clash) { retitle(plan?.title, row.description); form.change("instalment", "") }
            val vendor = row.vendorId ?: plan?.vendorId?.takeUnless { clash }
            supplierOf(vendor, row.vendorName.ifBlank { form.vendorName(vendor) }, bill?.vendorId)
            form.change("amount", filledAmount(row.outstandingPaise))
            if (clash) takenOff = "The planned payment was taken off: it is for another supplier."
            vm.relink(true, previous)
        } else {
            if (draft.get("vendor").isBlank() && row.vendorId != null) supplier(row.vendorId, row.vendorName)
            lower(row.outstandingPaise)
        }
    }
    fun pickPlan(row: InstalmentRow?, main: Boolean) {
        val previous = draft.get("instalment")
        takenOff = ""
        retitle(plan?.title, row?.title)
        form.change("instalment", row?.id.orEmpty())
        if (row == null) return
        if (main) {
            val clash = row.vendorId != null && bill?.vendorId != null && bill.vendorId != row.vendorId
            if (clash) { retitle(bill?.description, row.title); form.change("expense", ""); form.change("expenseLabel", "") }
            val vendor = row.vendorId ?: bill?.vendorId?.takeUnless { clash }
            supplierOf(vendor, form.vendorName(vendor), plan?.vendorId)
            form.change("amount", filledAmount(row.outstandingPaise))
            if (clash) takenOff = "The bill was taken off: it is for another supplier."
            vm.relink(false, previous)
        } else {
            if (draft.get("vendor").isBlank() && row.vendorId != null) supplier(row.vendorId)
            lower(row.outstandingPaise)
        }
    }
    fun choose(next: PayTab) {
        if (next == PayTab.ADVANCE) {
            retitle(bill?.description, null); retitle(plan?.title, null)
            form.change("expense", ""); form.change("expenseLabel", ""); form.change("instalment", "")
        }
        takenOff = ""
        held = next
        vm.payTab = draft.id to next.name
    }
    fun check() {
        try {
            typedDate(draft.date)
            require(draft.get("supplierName").isBlank() || draft.get("vendor").isNotBlank()) { SUPPLIER_CHECK }
            require(tab != PayTab.BILL || draft.get("expense").isNotBlank()) { "Choose the bill you paid, or pick In advance." }
            require(tab != PayTab.PLAN || draft.get("instalment").isNotBlank()) { "Choose the planned payment, or pick In advance." }
            require(draft.get("amount").isNotBlank()) { "Enter the amount." }
            LedgerViewModel.payment(draft)
            require(!over) { overMessage.orEmpty() }
            review = true
        } catch (error: Exception) { tried = true; vm.showError(error.message ?: "Check the amount and date.") }
    }

    // Unfinished plans, the soonest first; a chosen one stays offered even if it has since been paid or cancelled.
    val plans = form.plans.filter { it.id == plan?.id || !it.cancelled && it.outstandingPaise > 0 }.sortedBy { epochDay(it.dueDate) }
    val figures = buildList {
        if (amount != null) {
            add(SaveFigure(MoneyKind.CASH, "Cash out", amount))
            when (tab) {
                PayTab.BILL -> if (bill != null && !over) add(SaveFigure(MoneyKind.UNPAID, "Still unpaid", bill.outstandingPaise - amount))
                PayTab.PLAN -> {
                    add(SaveFigure(MoneyKind.PLAN, "Plan paid", amount))
                    add(if (billId.isBlank()) SaveFigure(MoneyKind.FREE, "Not on a bill", amount) else SaveFigure(MoneyKind.CASH, "On the bill", amount))
                }
                PayTab.ADVANCE -> add(SaveFigure(MoneyKind.FREE, "Not on a bill yet", amount))
            }
        }
    }
    val files = draft.get("attachments").split(",").filter { it.isNotBlank() }
    val receiptsShown = receiptOpen || files.isNotEmpty()
    val noteShown = noteOpen || draft.get("note").isNotBlank()

    // The same slip at the review step and, on a wide screen, beside the form.
    val slip = if (amount == null) null else paymentSlip(tab, amount, form.vendorName(draft.get("vendor")), draft.get("method"),
        draft.get("reference").trim(), draft.get("description").trim(), longDateWords(draft.date), linkedBill, linkedPlan)
        .plus(noteFacts(draft.get("note"), files.size))

    PayScaffold(form, figures, reviewEnabled = loaded != null, review = ::check, live = slip.takeIf { loaded != null && !over },
        unready = overMessage.takeIf { over }, notice = takenOff.ifBlank { null }) {
        item(key = "tabs") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SmallHeading("What is this payment for?", Modifier.padding(horizontal = 10.dp))
                StackingSwitch(payTabs, tab.name, Modifier.testTag("pay-tabs")) { choose(PayTab.valueOf(it)) }
            }
        }
        if (tab == PayTab.BILL) item(key = "bill") {
            BillCard(spacing = 4) {
                if (billId.isNotBlank()) PayPickCard(RecordKind.BILL, billTitle,
                    bill?.let { listOf(it.vendorName, shortDate(it.date)).filter(String::isNotBlank).joinToString(", ") }.orEmpty(),
                    bill?.outstandingPaise, "unpaid", true, Modifier.testTag("pay-bill")) { picker = "bill" }
                else if (loaded == null) Text("Loading unpaid bills")
                else unpaid.take(3).forEach { row ->
                    PayPickCard(RecordKind.BILL, row.description, listOf(row.vendorName, shortDate(row.date)).filter(String::isNotBlank).joinToString(", "),
                        row.outstandingPaise, "unpaid", false) { pickBill(row, true) }
                }
                if (loaded != null && billId.isBlank() && unpaid.isEmpty()) Text("No unpaid bills. Add the bill first, or choose In advance.", color = WebColors.muted)
                else PayFindButton(if (billId.isBlank()) "Find an unpaid bill" else "Choose another unpaid bill") { picker = "bill" }
            }
        }
        if (tab == PayTab.PLAN) item(key = "plan") {
            BillCard(spacing = 4) {
                val first = listOfNotNull(plan) + plans.filter { it.id != plan?.id }.take(if (plan == null) 3 else 2)
                first.forEach { row -> PayPlanCard(form, row, today, row.id == plan?.id) { if (row.id != plan?.id) pickPlan(row, true) } }
                if (plans.isEmpty()) Text("No payments are planned. Plan one first, or choose In advance.", color = WebColors.muted)
                val more = plans.size - first.size
                if (more > 0) PayFindButton("Choose another plan, $more more") { picker = "plan" }
            }
        }
        item(key = "amount") {
            PayAmountField("How much did you pay?", typed, problem ?: paymentLimitWords(amount, linkedBill, linkedPlan), problem != null,
                !form.state.saving) { form.change("amount", it) }
        }
        if (bill != null && amount != null && !over) item(key = "after") {
            PayBillAfter("This bill, after paying", billAfter(bill.amountPaise, bill.settledPaise, bill.outstandingPaise, amount))
        }
        item(key = "details") {
            BillCard {
                if (tab == PayTab.BILL) PayLinkRow("Is this also a planned payment?", plan?.title ?: "No") { picker = "plan" }
                if (tab == PayTab.PLAN) PayLinkRow("Is there a bill for this work?", if (billId.isBlank()) "None chosen" else billTitle) { picker = "bill" }
                val named = plan?.vendorId?.takeIf { tab == PayTab.PLAN || bill?.vendorId == null }?.let { it to "From the plan" }
                    ?: bill?.vendorId?.let { it to "From the bill" }
                val name = form.vendorName(named?.first)
                if (named != null && name.isNotBlank() && draft.get("vendor") == named.first && draft.get("supplierName", name) == name)
                    PayFromRecord("Paid to", name, named.second)
                else SupplierBox(form.vm, draft, form.vendors, "Paid to", form::change, false)
                DateChips("When", draft.date, { form.change("date", it) }, today = today)
                HowPaid(draft, form::change)
            }
        }
        if (tab == PayTab.ADVANCE) item(key = "advance") {
            PayNotice(WebColors.blueSoft) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    MoneySwatch(MoneyKind.FREE, 14.dp, 48.dp)
                    Text("Kept as paid, not on a bill. When the bill comes, choose Use an advance on a bill.", style = MaterialTheme.typography.titleSmall)
                }
            }
        }
        item(key = "what") {
            if (whatOpen) BillCard { Field("What for? (optional)", draft.get("description"), { form.change("description", it) }) }
            else FilledRows(listOf(FilledDetail("What for", draft.get("description").ifBlank { "Not written" }) { whatOpen = true }))
        }
        if (receiptsShown) item(key = "receipts") { PayReceipts(form, files.toSet()) }
        // Once opened it stays, so clearing the text to retype it does not take the field away.
        if (noteShown) item(key = "note") { BillCard { Field("Note", draft.get("note"), { noteOpen = true; form.change("note", it) }, multiline = true) } }
        item(key = "add") {
            PayAddChips(listOfNotNull(("Receipt" to { receiptOpen = true }).takeIf { !receiptsShown },
                ("Note" to { noteOpen = true }).takeIf { !noteShown }))
        }
    }

    when (picker) {
        // On the plan tab only bills the save will accept: the plan's supplier, or the one already chosen.
        "bill" -> PayBillPicker(vm, project, bill, if (tab == PayTab.PLAN) plan?.vendorId ?: draft.get("vendor").ifBlank { null } else null,
            "No bill".takeIf { tab == PayTab.PLAN }, { pickBill(it, tab == PayTab.BILL) }) { picker = "" }
        "plan" -> {
            val owner = if (tab == PayTab.BILL) bill?.vendorId ?: draft.get("vendor").ifBlank { null } else null
            PayPlanPicker(form, plans.filter { it.id == plan?.id || owner == null || it.vendorId == null || it.vendorId == owner }, plan, today,
                "Not a planned payment".takeIf { tab == PayTab.BILL }, { pickPlan(it, tab == PayTab.PLAN) }) { picker = "" }
        }
    }
    if (review && slip != null) PaySlipDialog(slip,
        form.state.saving, form.state.actionError, { review = false }) { vm.saveDraft { review = false; form.saved() } }
}

@Composable
private fun PayPlanCard(form: PayContext, row: InstalmentRow, today: LocalDate, chosen: Boolean, click: () -> Unit) {
    val late = !row.cancelled && row.outstandingPaise > 0 && planIsLate(row.dueDate, today)
    PayPickCard(if (late) RecordKind.LATE else RecordKind.PLAN, row.title,
        listOf(form.vendorName(row.vendorId), if (row.cancelled) "Cancelled" else planDueWords(row.dueDate, today)).filter { it.isNotBlank() }.joinToString(". "),
        row.outstandingPaise, "due", chosen, click = click)
}

@Composable
private fun PayPlanPicker(form: PayContext, rows: List<InstalmentRow>, chosen: InstalmentRow?, today: LocalDate, noneLabel: String?,
    pick: (InstalmentRow?) -> Unit, dismiss: () -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val shown = rows.filter { "${it.title} ${form.vendorName(it.vendorId)}".contains(query.trim(), true) }
    PayPickerDialog("Choose a planned payment", dismiss) {
        Field("Search plans", query, { query = it })
        LazyColumn(Modifier.weight(1f, fill = false).heightIn(max = 340.dp)) {
            if (noneLabel != null) item(key = "none") { CategoryRow(noneLabel, chosen == null, false) { pick(null); dismiss() } }
            items(shown, key = { it.id }) { row -> PayPlanCard(form, row, today, row.id == chosen?.id) { pick(row); dismiss() } }
            if (shown.isEmpty()) item(key = "empty") { Text("No planned payments match here.", Modifier.padding(vertical = 8.dp), color = WebColors.muted) }
        }
    }
}

@Composable
private fun PayReceipts(form: PayContext, selected: Set<String>) {
    val actions = form.actions
    BillCard(spacing = 10) {
        Text("Receipts and files", style = MaterialTheme.typography.titleMedium)
        OutlinedButton({ actions.importDocument(form.project) }) { Text("Choose file") }
        actions.capturePhoto?.let { capture -> OutlinedButton({ capture(form.project) }) { Text("Take photo with camera") } }
        Choice("Attach document", "", form.files.filter { it.id !in selected }.map { it.id to it.name }, { id ->
            if (id.isNotBlank()) form.change("attachments", (selected + id).joinToString(","))
        })
        form.files.filter { it.id in selected }.forEach { file ->
            TextButton({ actions.viewDocument(file) }) { Text("View ${file.name}") }
            TextButton({ form.change("attachments", (selected - file.id).joinToString(",")) }) { Text("Unlink ${file.name}") }
        }
        // Deleted in Files, or not in a restored backup: it cannot be saved with the payment, so it has to come off here.
        (selected - form.files.map { it.id }.toSet()).forEach { id ->
            Text("File no longer available. Unlink it to save this payment.", color = WebColors.alertText)
            TextButton({ form.change("attachments", (selected - id).joinToString(",")) }) { Text("Unlink the missing file") }
        }
    }
}
