package com.constructioncost.nativeapp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.constructioncost.nativeapp.domain.*
import kotlinx.coroutines.flow.first
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate

/** One thing that needs doing. [line] is how it reads when something else leads the card. */
private class Need(val status: String, val title: String, val amountPaise: Long, val action: String,
    val act: () -> Unit, val open: () -> Unit, val line: String = "")

/** One record in the list behind a figure. */
internal data class FigureRow(val id: String, val type: String, val date: String, val title: String, val subtitle: String,
    val paise: Long, val style: AmountStyle)

internal fun planRow(plan: InstalmentRow, today: LocalDate) = FigureRow(plan.id, "INSTALMENT", plan.dueDate, plan.title, dueLabel(plan.dueDate, today),
    plan.outstandingPaise, if (epochDay(plan.dueDate) < today.toEpochDay()) AmountStyle.LATE else AmountStyle.PLANNED)

// "to 21 Dec" is one week's peg, and "Due to" would read as "because of".
internal fun bucketTitle(bucket: DueBucket) = when { bucket.late -> bucket.label; bucket.label.startsWith("to ") -> "Due in the week ${bucket.label}"; else -> "Due ${bucket.label}" }

/** Today: the next thing to do, where the money stands, what is due, who is owed and what was entered last. */
@Composable
internal fun WebHomeScreen(vm: LedgerViewModel, activity: (ExpenseFilter) -> Unit, detail: (String, String) -> Unit, navigate: (String) -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val project = state.projectId
    val date = rememberLedgerDate()
    val today = date.today
    val loadedSummary = remember(project, date) { vm.repository.summary(project, today) }.readLedger(vm)
    val loadedPlans = remember(project) { vm.repository.instalments(project) }.readLedger(vm)
    // The same query the list behind the figure totals, so the two cannot disagree.
    val loadedUnsorted = remember(project) { vm.repository.filteredExpenseSummary(project, ExpenseFilter(status = "UNCLASSIFIED", postedOnly = true)) }.readLedger(vm)
    val vendors = remember(project) { vm.repository.vendors(project) }.readLedger(vm).orEmpty()
    val revision = remember(vm.repository) { vm.repository.journalRevision() }.readLedger(vm)
    // Files are dropped below, so read far enough back that a batch of photos cannot push out every entry.
    val journal = remember(project) { vm.repository.journal(project, ExpenseFilter(postedOnly = true), includeAudits = false, limit = 500) }.readLedger(vm)
    // ponytail: loads every payment, as the advance and payment screens do; add a per-payment balance query if it shows in traces.
    val payments = remember(project) { vm.repository.payments(project) }.readLedger(vm)
    // Bills that name no supplier are owed too; Suppliers ranks them the same way. A blank id stands for them.
    fun unpaidOf(id: String) = ExpenseFilter(vendorId = id.ifBlank { null }, missingVendor = id.isBlank(), status = "OUTSTANDING")
    val unnamed = remember(project) { vm.repository.filteredExpenseSummary(project, unpaidOf("").copy(postedOnly = true)) }.readLedger(vm)
    val owed = (vendors + VendorInfo("", project, NO_SUPPLIER, outstandingPaise = unnamed?.outstandingPaise ?: 0L))
        .filter { it.outstandingPaise > 0 }.sortedByDescending { it.outstandingPaise }.take(3)
    val unpaidBills = ledgerLookup(vm, project, owed.map { it.id }, revision) {
        owed.associate { it.id to vm.repository.filteredExpenseSummary(project, unpaidOf(it.id).copy(postedOnly = true)).first().count }
    }?.value
    // Files are attached to entries, so they would crowd out the entry itself.
    val recent = journal.orEmpty().map { it.event }.filter { it.type != "ATTACHMENT" }.take(2)
    val recentBillIds = recent.filter { it.type == "EXPENSE" }.map { it.id }
    val recentBills = ledgerLookup(vm, recentBillIds, revision) { recentBillIds.associateWith { vm.repository.expenseRow(it) } }?.value.orEmpty()
    var sheet by rememberSaveable(project) { mutableStateOf("") }
    val summary = loadedSummary
    val plans = loadedPlans
    val unsorted = loadedUnsorted?.recordedPaise
    if (summary == null || plans == null || unsorted == null) return StartupScreen("Loading project finances")

    val overdue = openPlans(plans).filter { epochDay(it.dueDate) < today.toEpochDay() }
    val dueSoon = dueWithin(plans, today)
    val buckets = dueBuckets(plans, today)
    val budget = summary.budgetPaise?.takeIf { it > 0 }
    val over = budget?.let { Math.subtractExact(summary.recordedPaise, it) }?.coerceAtLeast(0) ?: 0L
    val balances = remember(payments) { advanceBalances(payments.orEmpty()) }
    // A reversed payment leaves no net cash, but Cash out must still open its two records.
    val untouched = summary.billCount == 0 && summary.paidPaise == 0L && plans.isEmpty() && payments.orEmpty().isEmpty()
    val needs = buildList {
        overdue.firstOrNull()?.let { plan ->
            add(Need(dueLabel(plan.dueDate, today), plan.title, plan.outstandingPaise, "Record the payment",
                { vm.preparePayment(instalment = plan) { navigate("entry-form") } }, { detail(plan.id, "INSTALMENT") }))
        }
        val sort = { activity(ExpenseFilter(status = "UNCLASSIFIED")) }
        if (unsorted > 0) add(Need("No cost category", "Bills to sort", unsorted, "Choose categories", sort, sort,
            "${Money.format(unsorted)} has no cost category"))
        val spent = { navigate("explore") }
        if (over > 0) add(Need("Over budget", "Cost past your budget", over, "See where the cost went", spent, spent, "${Money.format(over)} over budget"))
    }
    val others = buildList<Pair<String, () -> Unit>> {
        if (overdue.size > 1) add("${overdue.size} payments overdue, ${Money.format(Money.sum(overdue.map { it.outstandingPaise }))} in all" to
            { sheet = "overdue" })
        needs.drop(1).forEach { add(it.line to it.open) }
    }
    fun enter(kind: String) = vm.openNewEntry(kind) { navigate("entry-form") }

    // One column on phones, two or more when the window is wide enough.
    LazyVerticalStaggeredGrid(StaggeredGridCells.Adaptive(320.dp), Modifier.fillMaxSize().padding(horizontal = 12.dp).testTag("today"),
        contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp), verticalItemSpacing = 12.dp, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        item(span = StaggeredGridItemSpan.FullLine) {
            Text(when { untouched -> "Start with your first bill"; needs.isEmpty() -> "You're all caught up"; needs.size == 1 -> "One thing needs you today"
                needs.size == 2 -> "Two things need you today"; else -> "Three things need you today" },
                Modifier.padding(start = 10.dp, end = 10.dp, bottom = 2.dp).semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
        }
        if (untouched) item { FirstBillCard({ enter("Purchase") }, { enter("Payment") }, { enter("Plan") }) }
        else needs.firstOrNull()?.let { need -> item { NeedCard(need, others) } }
        item {
            Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(28.dp), color = Color.White) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(if (untouched) "Where the money will stand" else "Where the money stands", color = WebColors.muted, style = MaterialTheme.typography.titleSmall)
                    if (untouched) EmptyMoneyPicture() else MoneyPicture(moneySplit(summary.recordedPaise, summary.outstandingPaise, summary.paidPaise),
                        onBills = { activity(ExpenseFilter(status = "BILLS")) }, onSettled = { sheet = "settled" },
                        onUnpaid = { activity(ExpenseFilter(status = "OUTSTANDING")) }, onNotOnBill = { sheet = "free" }, onCash = { sheet = "cash" })
                    if (budget != null) {
                        HorizontalDivider(color = WebColors.line)
                        BudgetLine(summary.recordedPaise, budget) { navigate("settings") }
                    } else if (!untouched) OutlinedButton({ navigate("settings") }, Modifier.fillMaxWidth()) { Text("Set a budget") }
                }
            }
        }
        if (untouched && budget == null) item { OutlinedButton({ navigate("settings") }, Modifier.fillMaxWidth().padding(horizontal = 12.dp)) { Text("Set a budget") } }
        if (!untouched) item {
            Column(Modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp, top = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(Modifier.fillMaxWidth().clickable(enabled = dueSoon.isNotEmpty(), onClickLabel = "Show these plans") { sheet = "due" }.heightIn(min = 48.dp)) {
                    Text("Planned, not paid yet", color = WebColors.muted, style = MaterialTheme.typography.titleSmall)
                    Text(if (dueSoon.isEmpty()) "Nothing due in 30 days" else "${Money.format(Money.sum(dueSoon.map { it.outstandingPaise }))} due in 30 days",
                        Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                }
                if (buckets.any { it.plans.isNotEmpty() }) DuePegs(buckets) { sheet = "bucket:$it" }
                Row(Modifier.fillMaxWidth().clickable { navigate("calendar") }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Open plans", Modifier.weight(1f), color = WebColors.blue, style = MaterialTheme.typography.labelLarge)
                    WebIcon("chevron", Modifier.size(20.dp))
                }
            }
        }
        if (owed.isNotEmpty()) item {
            LineCard("You owe most") {
                owed.forEach { vendor ->
                    val count = unpaidBills?.get(vendor.id)
                    LedgerLine(vendor.name, count?.let { "$it unpaid ${if (it == 1) "bill" else "bills"}" }.orEmpty(), vendor.outstandingPaise, lead = {}) {
                        activity(unpaidOf(vendor.id))
                    }
                }
            }
        }
        if (recent.isNotEmpty()) item {
            LineCard("Last entered") { recent.forEach { row -> EnteredLine(row, recentBills[row.id], balances[row.id], today) { detail(row.id, row.type) } } }
        }
    }

    if (sheet.isNotEmpty()) {
        // The bill list shows whole bills, so Settled needs its own list of the paid part of each.
        val bills = if (sheet == "settled") remember(project) {
            vm.repository.expenses(project, ExpenseFilter(postedOnly = true), Int.MAX_VALUE) }.readLedger(vm) else null
        val bucket = sheet.removePrefix("bucket:").toIntOrNull()?.let(buckets::getOrNull)
        val title = when (sheet) { "settled" -> "Settled"; "cash" -> "Cash out"; "free" -> "Paid, not on a bill"; "due" -> "Due in 30 days"; "overdue" -> "Overdue"
            else -> bucket?.let(::bucketTitle).orEmpty() }
        val rows = when (sheet) {
            "settled" -> bills?.filter { it.settledPaise != 0L }?.map { FigureRow(it.id, "EXPENSE", it.date, it.description,
                listOf(it.vendorName, if (it.outstandingPaise <= 0L) "Paid in full" else "of a ${Money.format(it.amountPaise)} bill")
                    .filter(String::isNotBlank).joinToString(", "), it.settledPaise, AmountStyle.PLAIN) }
            // Refunds and reversals count against cash, so the list adds up to cash out.
            "cash" -> payments?.map { FigureRow(it.id, it.kind, it.date, it.vendorName.ifBlank { "No supplier" },
                listOf(eventLabel(it.kind), plainReference(it.reference)).filter(String::isNotBlank).joinToString(", "),
                if (it.kind == "PAYMENT") it.amountPaise else Math.negateExact(it.amountPaise), AmountStyle.CASH_OUT) }
            "free" -> payments?.mapNotNull { payment -> balances[payment.id]?.takeIf { it != 0L }?.let { free ->
                FigureRow(payment.id, payment.kind, payment.date, payment.vendorName.ifBlank { "No supplier" }, plainReference(payment.reference).ifBlank { "Payment" }, free, AmountStyle.CASH_OUT) } }
            "due" -> dueSoon.map { planRow(it, today) }
            "overdue" -> overdue.map { planRow(it, today) }
            else -> bucket?.plans.orEmpty().map { planRow(it, today) }
        }
        FigureSheet(title, rows, { sheet = "" }, { sheet = ""; detail(it.id, it.type) },
            if (sheet == "free") "Apply an advance to a bill" to { sheet = ""; navigate("allocate") } else null)
    }
}

@Composable
private fun FirstBillCard(bill: () -> Unit, paid: () -> Unit, plan: () -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(32.dp), color = WebColors.blue, contentColor = Color.White) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Anything you bought or owe. You can photograph the receipt.", style = MaterialTheme.typography.bodyLarge, fontSize = 17.sp)
            androidx.compose.material3.Button(bill, Modifier.fillMaxWidth().heightIn(min = 54.dp), shape = CircleShape,
                colors = ButtonDefaults.buttonColors(containerColor = WebColors.mint, contentColor = WebColors.ink)) { Text("Add a bill", fontSize = 17.sp) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
                maxItemsInEachRow = if (largeText()) 1 else 2) {
                listOf("Paid someone" to paid, "Plan a payment" to plan).forEach { (label, click) ->
                    androidx.compose.material3.Button(click, Modifier.weight(1f).heightIn(min = 50.dp), shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1F6356), contentColor = Color.White)) { Text(label) }
                }
            }
        }
    }
}

/** The one thing to do next, with a line for each of the others. */
@Composable
private fun NeedCard(need: Need, others: List<Pair<String, () -> Unit>>) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(32.dp), color = WebColors.alert, contentColor = WebColors.alertInk) {
        Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = if (others.isEmpty()) 20.dp else 8.dp)) {
            Column(Modifier.fillMaxWidth().clickable(onClickLabel = "Open", onClick = need.open)) {
                Text(need.status, color = WebColors.alertText, style = MaterialTheme.typography.titleSmall)
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
                    Text(need.title, Modifier.padding(end = 12.dp), style = MaterialTheme.typography.titleLarge)
                    Text(Money.format(need.amountPaise), fontSize = 26.sp, lineHeight = 32.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.6).sp)
                }
            }
            androidx.compose.material3.Button(need.act, Modifier.fillMaxWidth().padding(top = 12.dp).heightIn(min = 54.dp), shape = CircleShape,
                colors = ButtonDefaults.buttonColors(containerColor = WebColors.alertInk, contentColor = Color.White)) { Text(need.action, fontSize = 17.sp) }
            others.forEach { (text, open) ->
                Row(Modifier.fillMaxWidth().clickable(onClick = open).heightIn(min = 52.dp).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Also: $text", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                    WebIcon("chevron", Modifier.size(20.dp), WebColors.alertInk)
                }
            }
        }
    }
}

/** Recorded cost against the budget; it opens where the budget is edited. */
@Composable
private fun BudgetLine(recordedPaise: Long, budgetPaise: Long, edit: () -> Unit) {
    val left = Math.subtractExact(budgetPaise, recordedPaise)
    val percent = BigDecimal.valueOf(recordedPaise).multiply(BigDecimal(100)).divide(BigDecimal.valueOf(budgetPaise), 0, RoundingMode.HALF_UP).toPlainString()
    Column(Modifier.fillMaxWidth().clickable(onClickLabel = "Edit budget", onClick = edit).heightIn(min = 48.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Box(Modifier.fillMaxWidth().height(10.dp).clip(CircleShape).background(WebColors.track)) {
            Box(Modifier.fillMaxWidth((recordedPaise.toDouble() / budgetPaise).toFloat().coerceIn(0f, 1f)).fillMaxHeight().background(WebColors.ink, CircleShape))
        }
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(if (left >= 0) "${Money.format(left)} left" else "${Money.format(Math.negateExact(left))} over", Modifier.padding(end = 8.dp),
                style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
            Text("$percent% of ${Money.format(budgetPaise)}", color = WebColors.muted, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

@Composable
private fun LineCard(title: String, lines: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(28.dp), color = Color.White) {
        Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 8.dp)) {
            Text(title, Modifier.padding(bottom = 8.dp).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            lines()
        }
    }
}

/** A record as it was entered: its shape says bill, cash, plan or work. */
@Composable
internal fun EnteredLine(row: ActivityRow, bill: ExpenseRow?, notOnBillPaise: Long?, today: LocalDate, modifier: Modifier = Modifier, divider: Boolean = true,
    says: String? = null, lead: (@Composable () -> Unit)? = null, paidOn: String? = null, selected: Boolean = false, open: () -> Unit) {
    val amount = row.amountPaise
    // Ids can repeat across tables, so only a bill's own line reads a bill's standing.
    val standing = bill?.takeIf { row.type == "EXPENSE" }
    val late = row.type == "INSTALMENT" && (amount ?: 0L) > 0 && epochDay(row.date) < today.toEpochDay()
    val cash = row.type in setOf("PAYMENT", "REFUND", "REVERSAL")
    val kind = when {
        row.type == "EXPENSE" -> RecordKind.BILL
        row.type == "PAYMENT" -> RecordKind.CASH
        cash -> RecordKind.REFUND
        late -> RecordKind.LATE
        row.type in setOf("INSTALMENT", "COMMITMENT") -> RecordKind.PLAN
        else -> RecordKind.WORK
    }
    val subtitle = says ?: when {
        row.type == "EXPENSE" -> "Bill, ${row.party.ifBlank { "no supplier" }}"
        row.type == "PAYMENT" -> row.party.ifBlank { "No supplier" }
        cash -> listOf(eventLabel(row.type), row.party).filter(String::isNotBlank).joinToString(", ")
        row.type == "INSTALMENT" -> "Planned for ${dayWords(row.date, today)}"
        else -> eventLabel(row.type)
    }
    val status = when {
        standing?.voided == true -> "Deleted"
        standing != null -> billState(standing)
        row.type == "PAYMENT" && notOnBillPaise != null && notOnBillPaise > 0 ->
            if (notOnBillPaise == amount) "Not on a bill" else "${Money.format(notOnBillPaise)} not on a bill"
        row.type == "INSTALMENT" && amount == 0L -> "Closed"
        late -> "Overdue"
        else -> ""
    }
    // The words beside this mark do not say what the shape says, so TalkBack is told.
    val mark = if (kind == RecordKind.CASH && says == null) "Payment" else null
    val title = when {
        row.title == row.type -> paidOn ?: eventLabel(row.type)
        cash && row.title != plainReference(row.title) -> "${eventLabel(row.type)}, ${plainReference(row.title)}"
        else -> row.title
    }
    LedgerLine(title, subtitle, amount, lead = lead ?: { RecordMark(kind, description = mark) }, modifier = modifier, status = status,
        warn = late || standing != null && !standing.voided && standing.outstandingPaise > 0,
        style = when { late -> AmountStyle.LATE; row.type == "INSTALMENT" || row.type == "COMMITMENT" -> AmountStyle.PLANNED
            cash -> AmountStyle.CASH_OUT; else -> AmountStyle.PLAIN }, divider = divider, selected = selected, click = open)
}

/** The records behind one figure; its total is the sum of the lines listed. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FigureSheet(title: String, rows: List<FigureRow>?, close: () -> Unit, open: (FigureRow) -> Unit, action: Pair<String, () -> Unit>?) {
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Color.White) {
        LazyColumn(Modifier.fillMaxWidth().testTag("figures"), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 24.dp)) {
            item {
                Row(Modifier.padding(bottom = 8.dp), verticalAlignment = Alignment.Top) {
                    Column(Modifier.weight(1f).semantics(mergeDescendants = true) { heading() }) {
                        Text(title, color = WebColors.muted, style = MaterialTheme.typography.titleSmall)
                        Text(rows?.let { Money.format(Money.sum(it.map { row -> row.paise })) } ?: "Loading saved records", style = MaterialTheme.typography.headlineSmall)
                    }
                    IconButton(close) { WebIcon("close", Modifier.semantics { contentDescription = "Close list" }, WebColors.muted) }
                }
            }
            items(rows.orEmpty(), key = { it.id }) { row ->
                LedgerLine(row.title, row.subtitle, row.paise, lead = { DateLead(row.date) }, style = row.style) { open(row) }
            }
            action?.let { (label, click) -> item { OutlinedButton(click, Modifier.fillMaxWidth().padding(top = 12.dp)) { Text(label) } } }
        }
    }
}
