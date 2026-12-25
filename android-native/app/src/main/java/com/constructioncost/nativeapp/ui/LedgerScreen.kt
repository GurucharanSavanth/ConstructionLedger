package com.constructioncost.nativeapp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.constructioncost.nativeapp.data.repository.LedgerRepository
import com.constructioncost.nativeapp.domain.*
import com.constructioncost.nativeapp.platform.UiActions
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOf
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * What the Ledger is showing. It is kept above navigation, so a restored app comes back to the same list.
 * [owner] is the project these choices belong to, the recent searches among them.
 */
internal data class LedgerNav(val owner: String = "", val view: String = "BILLS", val grouped: Boolean = false, val plans: String = "SCHEDULES",
    val group: String = "cost", val parent: String? = null, val recents: String = "", val filter: ExpenseFilter = ExpenseFilter())

internal val ledgerNavSaver = listSaver<LedgerNav, String>(
    save = { n -> n.filter.let { f -> listOf(n.owner, n.view, n.grouped.toString(), n.plans, n.group, n.parent.orEmpty(), n.recents,
        f.query, f.fromDate, f.toDate, f.classificationId.orEmpty(), f.vendorId.orEmpty(), f.status, f.sort,
        f.directClassification.toString(), f.materialName.orEmpty(), f.missingVendor.toString(), f.postedOnly.toString(), f.costNature.orEmpty()) } },
    restore = { LedgerNav(it[0], it[1], it[2] == "true", it[3], it[4], it[5].ifBlank { null }, it[6],
        ExpenseFilter(it[7], it[8], it[9], it[10].ifBlank { null }, it[11].ifBlank { null }, it[12], it[13], it[14] == "true",
            it[15].ifBlank { null }, it[16] == "true", it[17] == "true", it[18].ifBlank { null })) })

/** Another project's filter, level and searches mean nothing here. A blank id means the project is not known yet. */
internal fun LedgerNav.forProject(id: String) =
    if (id.isBlank() || id == owner) this else copy(owner = id, parent = null, recents = "", filter = ExpenseFilter())

/** The view that answers [filter]: anything that only describes bills goes to Bills. */
internal fun ledgerView(filter: ExpenseFilter) = when {
    filter.status == "PAYMENT" -> "CASH"
    filter.status == "OVERDUE" || filter.status == "SETTLED" -> "ALL"
    filter.status != "ALL" || filter.classificationId != null || filter.vendorId != null || filter.missingVendor ||
        filter.materialName != null || filter.costNature != null -> "BILLS"
    else -> "ALL"
}

/** A tap on the switch. Leaving a view drops what only describes bills, so it cannot quietly narrow another one. */
internal fun LedgerNav.switchTo(to: String) = if (to == view) copy(grouped = false)
    else copy(view = to, grouped = false, filter = ExpenseFilter(query = filter.query, fromDate = filter.fromDate, toDate = filter.toDate, sort = filter.sort))

/** Plans have no cost head, supplier or material here, so asking All for overdue ones drops those; they would only look applied. */
internal fun allFilter(filter: ExpenseFilter) = if (filter.status != "OVERDUE") filter
    else ExpenseFilter(query = filter.query, fromDate = filter.fromDate, toDate = filter.toDate, status = filter.status, sort = filter.sort)

/** What Bills asks for: posted bills, and only statuses the bill queries understand. */
internal fun billsFilter(filter: ExpenseFilter) = filter.copy(postedOnly = true,
    status = when (filter.status) { "SETTLED" -> "PAID"; "BILLS", "PAYMENT", "OVERDUE" -> "ALL"; else -> filter.status })

/** Whether [filter] leaves out any posted bill; the order they are listed in does not. */
internal fun narrowsBills(filter: ExpenseFilter) = billsFilter(filter) != ExpenseFilter(sort = filter.sort, postedOnly = true)

internal fun filterError(filter: ExpenseFilter): String? = when {
    filter.query.length > 200 -> "Search must be 200 characters or less."
    filter.fromDate.isNotBlank() && runCatching { typedDate(filter.fromDate) }.isFailure -> "Enter a valid from date."
    filter.toDate.isNotBlank() && runCatching { typedDate(filter.toDate) }.isFailure -> "Enter a valid to date."
    filter.fromDate.isNotBlank() && filter.toDate.isNotBlank() && filter.fromDate > filter.toDate -> "From date must be before to date."
    else -> null
}

/**
 * The payments one chip lists, in the order given, each with what it adds: money out is positive, money back negative.
 * [chip] is ALL, FREE (what is not on a bill), REFUNDS, or "v:" and a supplier id ("v:" alone for no supplier).
 */
internal fun cashRows(payments: List<PaymentRow>, balances: Map<String, Long>, chip: String): List<Pair<PaymentRow, Long>> {
    fun signed(payment: PaymentRow) = if (payment.kind == "PAYMENT") payment.amountPaise else Math.negateExact(payment.amountPaise)
    return when (chip) {
        "FREE" -> payments.mapNotNull { payment -> balances[payment.id]?.takeIf { it != 0L }?.let { payment to it } }
        "REFUNDS" -> payments.filter { it.kind != "PAYMENT" }.map { it to signed(it) }
        else -> payments.filter { chip == "ALL" || chip == "v:${it.vendorId.orEmpty()}" }.map { it to signed(it) }
    }
}

internal data class CashLine(val payment: PaymentRow, val paise: Long, val totalPaise: Long)

/** Adds the running total from the oldest up, so the newest line carries the total of the whole list. */
internal fun cashLines(rows: List<Pair<PaymentRow, Long>>): List<CashLine> {
    var total = 0L
    // Money back goes above that day's payments, so a same-day refund cannot take the total below zero.
    val days = rows.associate { it.first.date to epochDay(it.first.date) }
    return rows.sortedWith(compareByDescending<Pair<PaymentRow, Long>> { days.getValue(it.first.date) }.thenBy { it.first.kind == "PAYMENT" }).asReversed().map { (payment, paise) -> total = Math.addExact(total, paise); CashLine(payment, paise, total) }.asReversed()
}

/** Every plan once: what is open by how soon it is due, then what is paid or cancelled, newest first. */
internal fun scheduleGroups(plans: List<InstalmentRow>, today: LocalDate): List<Pair<String, List<InstalmentRow>>> {
    val open = openPlans(plans)
    val now = today.toEpochDay()
    val soon = today.plusDays(30).toEpochDay()
    return listOf("Overdue" to open.filter { epochDay(it.dueDate) < now }, "Due in 30 days" to open.filter { epochDay(it.dueDate) in now..soon },
        "Later" to open.filter { epochDay(it.dueDate) > soon },
        "Closed" to plans.filter { it.cancelled || it.outstandingPaise <= 0 }.sortedByDescending { epochDay(it.dueDate) }).filter { it.second.isNotEmpty() }
}

internal fun scheduleNote(plan: InstalmentRow, today: LocalDate, remindersOn: Boolean): String {
    if (plan.cancelled) return "Cancelled"
    if (plan.outstandingPaise <= 0) return "Paid"
    val days = runCatching { ChronoUnit.DAYS.between(today, LocalDate.parse(plan.dueDate)) }.getOrNull()
    val due = when { days == null -> plan.dueDate; days < 0 -> dueLabel(plan.dueDate, today); days == 0L -> "Today"; days == 1L -> "Tomorrow"; else -> "In $days days" }
    return if (plan.remind && remindersOn) "$due, reminder on" else due
}

/** One row of a white card drawn inside a lazy list: the first and last rows carry its rounded corners. */
internal fun Modifier.cardRow(first: Boolean, last: Boolean): Modifier {
    val top = if (first) 28.dp else 0.dp
    val bottom = if (last) 28.dp else 0.dp
    return padding(horizontal = 12.dp).clip(RoundedCornerShape(top, top, bottom, bottom)).background(Color.White)
        .padding(start = 18.dp, end = 18.dp, top = if (first) 6.dp else 0.dp, bottom = if (last) 6.dp else 0.dp)
}

/** Chips on one line that scrolls sideways. */
@Composable
internal fun ChipStrip(modifier: Modifier = Modifier, chips: @Composable RowScope.() -> Unit) =
    Row(modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, content = chips)

@Composable
internal fun LedgerMenu(options: List<Pair<String, String>>, selected: String, choose: (String) -> Unit, trigger: @Composable (open: () -> Unit) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        trigger { open = true }
        DropdownMenu(open, { open = false }) {
            options.forEach { (key, label) ->
                DropdownMenuItem({ Text(label, fontWeight = if (key == selected) FontWeight.Bold else FontWeight.Normal) }, { choose(key); open = false })
            }
        }
    }
}

/** The figure a view is about. It shrinks rather than wraps: a split total reads as a different amount. */
@Composable
internal fun Headline(paise: Long, modifier: Modifier = Modifier) {
    Text(Money.format(paise), modifier, maxLines = 1, softWrap = false, fontWeight = FontWeight.Bold, letterSpacing = (-0.8).sp,
        autoSize = TextAutoSize.StepBased(minFontSize = 16.sp, maxFontSize = 31.sp))
}

/** A heading over one card of rows. */
@Composable
internal fun GroupLabel(label: String, warn: Boolean = false) {
    Text(label, Modifier.padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 8.dp).semantics { heading() },
        color = if (warn) WebColors.alertText else WebColors.muted, style = MaterialTheme.typography.titleSmall)
}

@Composable
internal fun LedgerLoading(header: @Composable () -> Unit) {
    LazyColumn(Modifier.fillMaxSize()) {
        item(key = "books") { header() }
        item { Text("Loading saved records", Modifier.padding(22.dp), color = WebColors.muted) }
    }
}

private val ledgerViews = listOf("BILLS" to "Bills", "CASH" to "Cash", "PLANS" to "Plans", "ALL" to "All")

/** Bills, Cash, Plans and All. Each view is one list, with the switch as its first item. */
@Composable
internal fun LedgerScreen(vm: LedgerViewModel, nav: LedgerNav, change: (LedgerNav) -> Unit, activity: (ExpenseFilter) -> Unit,
    detail: (String, String) -> Unit, navigate: (String) -> Unit, actions: UiActions, root: Boolean) {
    val header: @Composable () -> Unit = {
        StackingSwitch(ledgerViews, nav.view, Modifier.padding(horizontal = 12.dp, vertical = 4.dp).testTag("books"),
            describe = { when (it) { "CASH" -> "Cash paid out"; "ALL" -> "All records"; else -> null } }) { change(nav.switchTo(it)) }
    }
    // Each view keeps its own choices and scroll position while another one is showing.
    val pages = rememberSaveableStateHolder()
    val page = if (nav.view == "BILLS" && nav.grouped) "GROUPS" else nav.view
    pages.SaveableStateProvider(page) {
        when (page) {
            "GROUPS" -> LedgerGroups(vm, nav, change, activity, navigate, root, header)
            "CASH" -> LedgerCash(vm, detail, navigate, header)
            "PLANS" -> LedgerPlans(vm, nav.plans, { change(nav.copy(plans = it)) }, detail, navigate, actions, header)
            "ALL" -> LedgerAll(vm, nav.filter, { change(nav.copy(filter = it)) }, detail, actions, header)
            else -> LedgerBills(vm, nav.filter, { change(nav.copy(filter = it)) }, detail, { change(nav.copy(grouped = true)) }, header)
        }
    }
}

private val billChips = listOf("ALL" to "All", "OUTSTANDING" to "Unpaid", "PARTIAL" to "Part paid", "PAID" to "Paid", "UNCLASSIFIED" to "No category")
private val billSorts = listOf("DATE_DESC" to "Newest first", "DATE_ASC" to "Oldest first", "AMOUNT_DESC" to "Largest first", "AMOUNT_ASC" to "Smallest first")

@Composable
internal fun LedgerBills(vm: LedgerViewModel, filter: ExpenseFilter, setFilter: (ExpenseFilter) -> Unit, detail: (String, String) -> Unit,
    groupBy: () -> Unit = {}, header: @Composable () -> Unit = {}) {
    val state by vm.state.collectAsStateWithLifecycle()
    val project = state.projectId
    val today = rememberLedgerDate().today
    val error = filterError(filter)
    val asked = billsFilter(filter.copy(query = pausedText(filter.query)))
    val totals by key(project, asked, error) {
        remember(project, asked, error) { if (error == null) vm.repository.filteredExpenseSummary(project, asked).catch { vm.storageFailure(it) } else flowOf(null) }
            .collectAsStateWithLifecycle<ExpenseSummary?>(null)
    }
    var pages by rememberSaveable(project, asked) { mutableIntStateOf(1) }
    val loaded = remember(project, asked, error, pages) {
        if (error == null) vm.repository.expenses(project, asked, 75 * pages + 1) else flowOf(emptyList())
    }.readLedger(vm)
    // The rows already on screen stay while a longer page loads.
    val held = remember(project, asked) { arrayOfNulls<List<ExpenseRow>>(1) }
    if (loaded != null) held[0] = loaded
    val rows = held[0]
    val classes = remember(project) { vm.repository.classifications(project) }.readLedger(vm).orEmpty()
    val vendors = remember(project) { vm.repository.vendors(project) }.readLedger(vm).orEmpty()
    val pills = buildList {
        if (filter.query.isNotBlank()) add("Search: ${filter.query}" to filter.copy(query = ""))
        activeFilters(filter, { id -> classes.firstOrNull { it.id == id }?.name ?: "Cost head" }, { id -> vendors.firstOrNull { it.id == id }?.name ?: "Supplier" })
            // A status that has a chip is already shown by it.
            .filterNot { (_, without) -> without.status != filter.status && billChips.any { it.first == filter.status } }
            .let(::addAll)
    }
    var sheet by rememberSaveable(project) { mutableStateOf(false) }
    val twoPane = LocalTwoPane.current
    val open = LocalOpen.current
    BoxWithConstraints(Modifier.fillMaxSize()) {
    // The drawn table, only on a wide screen whose list has room for its four columns at this text size.
    val table = twoPane && !largeText() && maxWidth >= billTableWidth * maxOf(1f, LocalDensity.current.fontScale)
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item(key = "books") { header() }
        item(key = "totals") {
            Column(Modifier.fillMaxWidth().padding(start = 22.dp, end = 22.dp, top = 18.dp, bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val verified = totals.takeIf { error == null }
                if (verified == null) {
                    if (error == null) Text("Loading bill totals", color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
                } else {
                    // Under Unpaid the big figure is what is still owed, which is what Today's Unpaid says.
                    val owing = asked.status == "OUTSTANDING"
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.Bottom) {
                        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Headline(if (owing) verified.outstandingPaise else verified.recordedPaise)
                            if (owing) Text("still to pay", Modifier.padding(bottom = 4.dp), color = WebColors.muted, style = MaterialTheme.typography.bodyLarge)
                        }
                        Text("${verified.count} ${if (verified.count == 1) "bill" else "bills"}", color = WebColors.muted, fontSize = 15.sp, style = MaterialTheme.typography.bodyLarge)
                    }
                    SplitBar(verified.settledPaise, verified.recordedPaise, height = 12.dp)
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("${Money.format(verified.settledPaise)} settled", Modifier.padding(end = 10.dp), color = WebColors.settled, style = MaterialTheme.typography.labelLarge)
                        Text("${Money.format(verified.outstandingPaise)} unpaid", color = WebColors.alertText, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
        item(key = "chips") {
            ChipStrip {
                FilterButton(pills.size) { sheet = true }
                billChips.forEach { (status, label) -> PickChip(label, asked.status == status) { setFilter(filter.copy(status = status)) } }
            }
        }
        if (pills.isNotEmpty()) item(key = "pills") {
            FlowRow(Modifier.fillMaxWidth().padding(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                pills.forEach { (label, without) -> FilterPill(label, "Remove filter: $label") { setFilter(without) } }
                TextButton({ setFilter(ExpenseFilter(sort = filter.sort)) }) { Text("Clear filters") }
            }
        }
        item(key = "sort") {
            FlowRow(Modifier.fillMaxWidth().padding(start = 10.dp, end = 12.dp, top = 2.dp, bottom = 8.dp), horizontalArrangement = Arrangement.SpaceBetween,
                itemVerticalAlignment = Alignment.CenterVertically) {
                val current = billSorts.firstOrNull { it.first == filter.sort }?.second ?: billSorts.first().second
                LedgerMenu(billSorts, filter.sort, { setFilter(filter.copy(sort = it)) }) { open ->
                    TextButton(open, Modifier.heightIn(min = 48.dp).semantics { contentDescription = "Sort by: $current" },
                        colors = ButtonDefaults.textButtonColors(contentColor = WebColors.ink)) {
                        Text(current)
                        WebIcon("chevron", Modifier.padding(start = 6.dp).size(18.dp).rotate(90f), WebColors.ink)
                    }
                }
                Surface(onClick = groupBy, modifier = Modifier.heightIn(min = 48.dp).semantics { role = Role.Button }, shape = CircleShape, color = WebColors.mint) {
                    Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Group by", style = MaterialTheme.typography.labelLarge)
                        WebIcon("chevron", Modifier.padding(start = 6.dp).size(18.dp).rotate(90f), WebColors.ink)
                    }
                }
            }
        }
        when {
            error != null -> item(key = "error") { Text(error, Modifier.padding(horizontal = 22.dp, vertical = 8.dp), color = MaterialTheme.colorScheme.error) }
            rows == null -> item(key = "loading") { Text("Loading saved records", Modifier.padding(22.dp), color = WebColors.muted) }
            rows.isEmpty() -> item(key = "empty") {
                if (pills.isEmpty() && asked.status == "ALL") EmptyPanel("No bills yet", "Add a bill with the + button.")
                else EmptyPanel("No matching bills", "Try different dates or a different filter.")
            }
            else -> {
                val shown = rows.take(75 * pages)
                if (table) item(key = "columns") { BillTableHead(Modifier.cardRow(true, false)) }
                itemsIndexed(shown, key = { _, bill -> "bill-${bill.id}" }) { index, bill ->
                    val partly = bill.settledPaise > 0 && bill.outstandingPaise > 0
                    val selected = open == "EXPENSE/${bill.id}"
                    if (table) BillTableRow(bill, today, Modifier.cardRow(false, index == shown.lastIndex), selected, divider = index > 0) { detail(bill.id, "EXPENSE") }
                    else LedgerLine(bill.description, bill.vendorName.ifBlank { "No supplier" }, bill.amountPaise, lead = { DateLead(bill.date, today) },
                        modifier = Modifier.cardRow(index == 0, index == shown.lastIndex), status = billState(bill), warn = bill.outstandingPaise > 0,
                        bar = if (partly) bill.settledPaise to bill.amountPaise else null, divider = index > 0, selected = selected) { detail(bill.id, "EXPENSE") }
                }
                if (rows.size > 75 * pages) item(key = "more") { OutlinedButton({ pages++ }, Modifier.fillMaxWidth().padding(16.dp)) { Text("Show 75 more") } }
            }
        }
    }
    }
    // The sheet's search keeps the supplier, material or cost head the list is narrowed to.
    if (sheet) FilterSheet(vm, "Filter bills", filter, classes, error, today, setFilter, { sheet = false }) {
        LedgerSearchBar("Search supplier, item, category, invoice or room...", "Search bills", filter.query, { setFilter(filter.copy(query = it.take(200))) })
    }
}

@Composable
private fun LedgerCash(vm: LedgerViewModel, detail: (String, String) -> Unit, navigate: (String) -> Unit, header: @Composable () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val project = state.projectId
    var chip by rememberSaveable(project) { mutableStateOf("ALL") }
    val payments = remember(project) { vm.repository.payments(project) }.readLedger(vm) ?: return LedgerLoading(header)
    val revision = remember(vm.repository) { vm.repository.journalRevision() }.readLedger(vm)
    val balances = remember(payments) { advanceBalances(payments) }
    val lines = remember(payments, chip) { cashLines(cashRows(payments, balances, chip)) }
    val suppliers = remember(payments) {
        payments.map { "v:${it.vendorId.orEmpty()}" to it.vendorName.ifBlank { "No supplier" } }.distinct().sortedBy { it.second.lowercase() }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item(key = "books") { header() }
        item(key = "totals") {
            Column(Modifier.fillMaxWidth().padding(start = 22.dp, end = 22.dp, top = 18.dp, bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Headline(lines.firstOrNull()?.totalPaise ?: 0L)
                Text(when (chip) { "FREE" -> "Paid, not on a bill"; "REFUNDS" -> "Refunds and reversals"; else -> "Money paid out, less refunds" },
                    color = WebColors.muted, style = MaterialTheme.typography.bodyLarge)
            }
        }
        item(key = "chips") {
            ChipStrip(Modifier.padding(bottom = 8.dp)) {
                listOf("ALL" to "All", "FREE" to "Not on a bill", "REFUNDS" to "Refunds").forEach { (key, label) -> PickChip(label, chip == key) { chip = key } }
                LedgerMenu(suppliers, chip, { chip = it }) { open ->
                    PickChip(suppliers.firstOrNull { it.first == chip }?.second ?: "Supplier", chip.startsWith("v:"), menu = true, onClick = open)
                }
            }
        }
        if (lines.isEmpty()) item(key = "empty") {
            if (payments.isEmpty()) EmptyPanel("No cash recorded", "Record a payment with the + button.")
            else EmptyPanel("Nothing in this list", "Try All.")
        } else {
            item(key = "columns") {
                FlowRow(Modifier.fillMaxWidth().cardRow(true, false).padding(vertical = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Paid to", Modifier.padding(end = 10.dp), color = WebColors.muted, style = MaterialTheme.typography.titleSmall)
                    Text("Amount, then total so far", color = WebColors.muted, style = MaterialTheme.typography.titleSmall)
                }
            }
            itemsIndexed(lines, key = { _, line -> "cash-${line.payment.id}" }) { index, line ->
                CashRow(vm, line, balances[line.payment.id], revision, Modifier.cardRow(false, index == lines.lastIndex)) {
                    detail(line.payment.id, line.payment.kind)
                }
            }
        }
        item(key = "apply") {
            OutlinedButton({ navigate("allocate") }, Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 14.dp)) { Text("Apply an advance to a bill") }
        }
    }
}

/** "On Bricks and sand", with "and more" for a second bill, by payment; a payment on no bill has no words. */
internal suspend fun LedgerRepository.onBills(paymentIds: List<String>): Map<String, String> =
    paymentBills(paymentIds).mapValues { (_, bill) -> "On ${bill.first}" + if (bill.second > 1) " and more" else "" }

@Composable
private fun CashRow(vm: LedgerViewModel, line: CashLine, free: Long?, revision: Long?, modifier: Modifier, open: () -> Unit) {
    val payment = line.payment
    // Only a visible row with money on bills asks which ones.
    val onBills = if (payment.kind == "PAYMENT" && payment.allocatedPaise > 0)
        ledgerLookup(vm, payment.id, payment.allocatedPaise, revision) { vm.repository.onBills(listOf(payment.id))[payment.id] }?.value else null
    val where = when {
        payment.kind != "PAYMENT" -> eventLabel(payment.kind)
        payment.allocatedPaise == 0L -> if (free == 0L) "Advance, returned" else "Advance, not on a bill"
        onBills == null -> ""
        else -> listOfNotNull(onBills, free?.takeIf { it > 0 }?.let { "${Money.format(it)} not on a bill" }).joinToString(", ")
    }
    LedgerLine(payment.vendorName.ifBlank { "No supplier" }, listOf(where, plainReference(payment.reference)).filter(String::isNotBlank).joinToString(", "), line.paise,
        lead = { DateLead(payment.date) }, modifier = modifier, status = Money.format(line.totalPaise), style = AmountStyle.CASH_OUT, click = open, selected = LocalOpen.current == "${payment.kind}/${payment.id}",
        statusDescription = "Total so far ${Money.format(line.totalPaise)}")
}

private val planViews = listOf("SCHEDULES" to "Schedules", "CONTRACTS" to "Contracts", "MONTH" to "Month")

@Composable
private fun LedgerPlans(vm: LedgerViewModel, view: String, show: (String) -> Unit, detail: (String, String) -> Unit, navigate: (String) -> Unit,
    actions: UiActions, header: @Composable () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val project = state.projectId
    val today = rememberLedgerDate().today
    val switches: @Composable () -> Unit = {
        StackingSwitch(planViews, view, Modifier.padding(horizontal = 12.dp, vertical = 6.dp).testTag("plans"), select = show)
    }
    if (view == "MONTH") {
        CalendarScreen(vm, { navigate("entry-form") }, detail) { Column { header(); switches() } }
        return
    }
    val open = LocalOpen.current
    var peg by rememberSaveable(project) { mutableIntStateOf(-1) }
    val plans = remember(project) { vm.repository.instalments(project) }.readLedger(vm) ?: return LedgerLoading(header)
    val contracts = remember(project) { vm.repository.commitments(project) }.readLedger(vm) ?: return LedgerLoading(header)
    val vendors = remember(project) { vm.repository.vendors(project) }.readLedger(vm).orEmpty()
    val buckets = dueBuckets(plans, today)
    fun enter(kind: String) = vm.openNewEntry(kind) { navigate("entry-form") }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item(key = "books") { header() }
        item(key = "totals") {
            Column(Modifier.fillMaxWidth().padding(start = 22.dp, end = 22.dp, top = 18.dp, bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Headline(Money.sum(openPlans(plans).map { it.outstandingPaise }))
                Text("Promised, not paid. Not part of cost or cash.", color = WebColors.muted, style = MaterialTheme.typography.bodyLarge)
                if (buckets.any { it.plans.isNotEmpty() }) Box(Modifier.padding(top = 8.dp)) { DuePegs(buckets) { peg = it } }
            }
        }
        item(key = "switch") { switches() }
        if (view == "CONTRACTS") {
            if (contracts.isEmpty()) item(key = "empty") { EmptyPanel("No contracts yet", "A contract holds its instalments.") }
            else {
                item(key = "gap") { Spacer(Modifier.height(8.dp)) }
                itemsIndexed(contracts, key = { _, contract -> "contract-${contract.id}" }) { index, contract ->
                    LedgerLine(contract.title, vendors.firstOrNull { it.id == contract.vendorId }?.name.orEmpty(), contract.amountPaise,
                        lead = { DateLead(contract.date, today) }, modifier = Modifier.cardRow(index == 0, index == contracts.lastIndex),
                        style = AmountStyle.PLANNED, divider = index > 0, selected = open == "COMMITMENT/${contract.id}") { detail(contract.id, "COMMITMENT") }
                }
            }
            item(key = "add") {
                OutlinedButton({ enter("Contract") }, Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 14.dp)) { Text("Add contract and instalments") }
            }
        } else {
            if (plans.isEmpty()) item(key = "empty") { EmptyPanel("Nothing planned", "A plan is not money until you pay it.") }
            scheduleGroups(plans, today).forEach { (label, rows) ->
                item(key = "group-$label") { GroupLabel(label, warn = label == "Overdue") }
                itemsIndexed(rows, key = { _, plan -> "plan-${plan.id}" }) { index, plan ->
                    val closed = plan.cancelled || plan.outstandingPaise <= 0
                    LedgerLine(plan.title, scheduleNote(plan, today, state.reminders), if (closed) plan.amountPaise else plan.outstandingPaise,
                        lead = { DateLead(plan.dueDate, today) }, modifier = Modifier.cardRow(index == 0, index == rows.lastIndex),
                        style = when { closed -> AmountStyle.PLAIN; epochDay(plan.dueDate) < today.toEpochDay() -> AmountStyle.LATE; else -> AmountStyle.PLANNED },
                        divider = index > 0, selected = open == "INSTALMENT/${plan.id}") { detail(plan.id, "INSTALMENT") }
                }
            }
            item(key = "add") {
                Column(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton({ enter("Plan") }, Modifier.fillMaxWidth()) { Text("Add one-off plan") }
                    OutlinedButton({ actions.setReminders(true) }, Modifier.fillMaxWidth()) { Text("Enable reminders") }
                    Text("Android can remind you about scheduled payments. Notification permission is required.",
                        color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
    buckets.getOrNull(peg)?.let { bucket ->
        FigureSheet(bucketTitle(bucket), bucket.plans.map { planRow(it, today) }, { peg = -1 }, { peg = -1; detail(it.id, it.type) }, null)
    }
}
