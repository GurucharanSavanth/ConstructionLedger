package com.constructioncost.nativeapp.ui

import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.constructioncost.nativeapp.domain.*

internal const val NO_SUPPLIER = "No supplier named"

/** One supplier's money and the records behind it. In [money], cash is what was paid and recorded cost is what was billed. */
internal data class SupplierBook(val money: MoneySplit, val lines: List<SupplierLine>)

private val emptyBook = SupplierBook(moneySplit(0, 0, 0), emptyList())

/**
 * A [SupplierBook] per supplier, under null for no supplier named. A named supplier keeps a payment that adds nothing
 * to its figures (all of it went on unnamed bills), so no payment naming that supplier drops out of sight.
 */
internal fun supplierBooks(lines: List<SupplierLine>): Map<String?, SupplierBook> = lines
    .filter { it.vendorId != null || it.billedPaise != 0L || it.settledPaise != 0L || it.freePaise != 0L }
    .groupBy { it.vendorId }
    .mapValues { (_, own) ->
        SupplierBook(supplierMoney(Money.sum(own.map { it.billedPaise }), Money.sum(own.map { it.settledPaise }), Money.sum(own.map { it.freePaise })), own)
    }

/** The same figures without the lines behind them, for the list of suppliers. */
internal fun supplierTotalBooks(totals: List<SupplierTotal>): Map<String?, SupplierBook> =
    totals.associate { it.vendorId to SupplierBook(supplierMoney(it.billedPaise, it.settledPaise, it.freePaise), emptyList()) }

private fun supplierMoney(billedPaise: Long, settledPaise: Long, freePaise: Long) =
    moneySplit(billedPaise, Math.subtractExact(billedPaise, settledPaise), Math.addExact(settledPaise, freePaise))

internal class SupplierRow(val id: String?, val name: String, val money: MoneySplit)

/** Every supplier, and no supplier named whenever it has records, even ones that net to nothing. */
internal fun supplierRows(vendors: List<VendorInfo>, books: Map<String?, SupplierBook>): List<SupplierRow> =
    vendors.map { SupplierRow(it.id, it.name, (books[it.id] ?: emptyBook).money) } +
        listOfNotNull(books[null]?.let { SupplierRow(null, NO_SUPPLIER, it.money) })

private val supplierSorts = listOf("OWE" to "Owe most", "AHEAD" to "Paid ahead", "NAME" to "Name")

private fun sorted(rows: List<SupplierRow>, sort: String) = rows.sortedWith(when (sort) {
    "NAME" -> compareBy<SupplierRow> { it.id == null }
    "AHEAD" -> compareByDescending<SupplierRow> { it.money.notOnBillPaise }
    else -> compareByDescending<SupplierRow> { it.money.unpaidPaise }
}.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name })

/** Suppliers: what each is owed, with billed against paid. */
@Composable
internal fun SuppliersScreen(vm: LedgerViewModel, open: (String?) -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val project = state.projectId
    val vendors = remember(project) { vm.repository.vendors(project) }.readLedger(vm)
    val totals = remember(project) { vm.repository.supplierTotals(project) }.readLedger(vm)
    var sort by rememberSaveable(project) { mutableStateOf("OWE") }
    var adding by rememberSaveable(project) { mutableStateOf(false) }
    // Kept when the dialog is cancelled, and cleared only once the supplier is saved.
    var name by rememberSaveable(project) { mutableStateOf("") }
    var note by rememberSaveable(project) { mutableStateOf("") }
    // Chosen before saving, so saving twice is still one supplier.
    var newSupplier by rememberSaveable(project) { mutableStateOf(newId()) }
    if (vendors == null || totals == null) return StartupScreen("Loading saved records")
    // The supplier arriving in the list ends the dialog: a save callback is lost when the screen is rebuilt by a rotation.
    val added = vendors.any { it.id == newSupplier }
    LaunchedEffect(added) { if (added) { adding = false; name = ""; note = ""; newSupplier = newId() } }

    // Every figure is what the statement lines add up to; the supplier list only says who there is and what they are called.
    val books = remember(totals) { supplierTotalBooks(totals) }
    val rows = sorted(supplierRows(vendors, books), sort)
    val largest = rows.maxOfOrNull { maxOf(it.money.recordedPaise, it.money.cashPaise) } ?: 0L

    val chosen = LocalOpen.current
    LazyColumn(Modifier.fillMaxSize().testTag("suppliers"), contentPadding = PaddingValues(bottom = 24.dp)) {
        item(key = "owed") {
            FlowRow(Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 8.dp).semantics(mergeDescendants = true) { heading() },
                horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                Text("You owe", fontSize = 31.sp, lineHeight = 38.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.8).sp)
                Headline(Money.sum(books.values.map { it.money.unpaidPaise }))
            }
        }
        item(key = "sorts") {
            ChipStrip(Modifier.padding(bottom = 8.dp)) { supplierSorts.forEach { (key, label) -> PickChip(label, sort == key) { sort = key } } }
        }
        if (rows.isEmpty()) item(key = "empty") { Text("No suppliers yet.", Modifier.padding(horizontal = 24.dp, vertical = 16.dp), color = WebColors.muted) }
        itemsIndexed(rows, key = { _, row -> row.id?.let { "v:$it" } ?: "unnamed" }) { index, row ->
            Column(Modifier.cardRow(index == 0, index == rows.lastIndex)) {
                if (index > 0) HorizontalDivider(color = WebColors.line)
                SupplierEntry(row, largest, chosen == "@${row.id.orEmpty()}") { open(row.id) }
            }
        }
        if (rows.isNotEmpty()) item(key = "legend") {
            FlowRow(Modifier.padding(start = 24.dp, end = 24.dp, top = 16.dp), horizontalArrangement = Arrangement.spacedBy(18.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(MoneyKind.CASH to "Settled", MoneyKind.UNPAID to "Unpaid", MoneyKind.FREE to "Not on a bill").forEach { (kind, label) ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        MoneySwatch(kind, 12.dp)
                        Text(label, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
        item(key = "add") { OutlinedButton({ adding = true }, Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 18.dp)) { Text("Add a supplier") } }
    }
    if (adding) SupplierDialog("New supplier", name, note, { name = it }, { note = it }, state.saving, { adding = false }) {
        vm.command("Supplier saved") { vm.repository.saveVendor(VendorInfo(newSupplier, project, name.trim(), note)) }
    }
}

@Composable
private fun SupplierEntry(row: SupplierRow, largestPaise: Long, selected: Boolean, open: () -> Unit) {
    val money = row.money
    val owing = money.unpaidPaise > 0
    val ahead = "${Money.format(money.notOnBillPaise)} paid, not on a bill".takeIf { money.notOnBillPaise > 0 }
    val said = listOfNotNull(row.name, "unpaid ${Money.format(money.unpaidPaise)}", "billed ${Money.format(money.recordedPaise)}",
        "paid ${Money.format(money.cashPaise)}", ahead).joinToString(", ")
    Column(Modifier.fillMaxWidth().chosen(selected).clickable(onClickLabel = "Open statement", onClick = open)
        .semantics { contentDescription = said; if (selected) this.selected = true }
        .padding(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(row.name, Modifier.padding(end = 12.dp), style = MaterialTheme.typography.titleMedium, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            Text(Money.format(money.unpaidPaise), style = MaterialTheme.typography.titleMedium, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        }
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Billed ${Money.format(money.recordedPaise)}, paid ${Money.format(money.cashPaise)}", Modifier.padding(end = 12.dp),
                color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
            if (owing) Text("unpaid", color = WebColors.alertText, style = MaterialTheme.typography.labelLarge)
        }
        // Two bars on one scale: billed above, paid below. The settled part is the same money in both.
        if (largestPaise > 0 && (money.recordedPaise != 0L || money.cashPaise != 0L)) Column(Modifier.padding(top = 4.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)) {
            ScaledBar(money.settledPaise, money.recordedPaise, largestPaise, WebColors.gaugeUnpaid)
            ScaledBar(money.settledPaise, money.cashPaise, largestPaise, WebColors.free)
        }
        if (ahead != null) Text(ahead, color = WebColors.blue, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
private fun ScaledBar(settledPaise: Long, totalPaise: Long, largestPaise: Long, rest: Color) {
    if (totalPaise <= 0) Spacer(Modifier.height(10.dp))
    else SplitBar(settledPaise, totalPaise, Modifier.fillMaxWidth((totalPaise.toDouble() / largestPaise).toFloat().coerceIn(0f, 1f)), 10.dp, rest)
}

@Composable
private fun SupplierDialog(title: String, name: String, note: String, setName: (String) -> Unit, setNote: (String) -> Unit,
    saving: Boolean, close: () -> Unit, save: () -> Unit) {
    AlertDialog(onDismissRequest = close, title = { Text(title) },
        // Scrolls, so Save stays on screen at large text.
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Field("Supplier name", name, setName, enabled = !saving)
            Field("Notes", note, setNote, multiline = true, enabled = !saving)
        } },
        confirmButton = { TextButton(save, enabled = !saving) { Text("Save supplier") } },
        dismissButton = { TextButton(close) { Text("Cancel") } })
}

/** A bill reads as itself; money reads as what it was. Money paid against a schedule is never called an advance. */
private fun entryTitle(line: SupplierLine): String {
    if (line.type == "EXPENSE") return line.title
    val label = if (line.type == "PAYMENT" && !line.planned && line.settledPaise == 0L && line.freePaise != 0L) "Advance" else eventLabel(line.type)
    return listOf(label, plainReference(line.title)).filter(String::isNotBlank).joinToString(", ")
}

/**
 * One supplier's account: billed against paid, every record behind both, and what can be done next.
 * [supplier] is null for no supplier named. It draws its own header; the app's bars are hidden here.
 * In a side [pane] it closes by a cross at the right, as a record beside the Ledger does.
 */
@Composable
internal fun SupplierStatement(vm: LedgerViewModel, supplier: String?, back: () -> Unit, activity: (ExpenseFilter) -> Unit,
    detail: (String, String) -> Unit, navigate: (String) -> Unit, pane: Boolean = false) {
    val state by vm.state.collectAsStateWithLifecycle()
    val project = state.projectId
    val vendors = remember(project) { vm.repository.vendors(project) }.readLedger(vm)
    val lines = remember(project, supplier) { vm.repository.supplierLines(project, supplier) }.readLedger(vm)
    var editing by rememberSaveable(project, supplier) { mutableStateOf(false) }
    var name by rememberSaveable(project, supplier) { mutableStateOf("") }
    var note by rememberSaveable(project, supplier) { mutableStateOf("") }
    var paying by rememberSaveable(project, supplier) { mutableStateOf(false) }
    // Set by Save and cleared by typing. The saved supplier reading like the fields then ends the dialog, rotation or not.
    var sent by rememberSaveable(project, supplier) { mutableStateOf(false) }
    val vendor = vendors?.firstOrNull { it.id == supplier }
    val stored = sent && vendor != null && vendor.name == name.trim() && vendor.note == note
    LaunchedEffect(stored) { if (stored) { editing = false; sent = false } }
    // A restored screen can name a supplier this project does not have.
    val unknown = supplier != null && vendors != null && vendor == null
    LaunchedEffect(unknown) { if (unknown) back() }
    if (vendors == null || lines == null || unknown) return StartupScreen("Loading saved records")

    val books = remember(lines) { supplierBooks(lines) }
    val book = books[supplier] ?: emptyBook
    val money = book.money
    // A payment can be counted under two suppliers, so each of its lines says where the rest went.
    val payments = remember(lines) { lines.filter { it.type != "EXPENSE" }.groupBy { it.type to it.id } }
    fun nameOf(id: String?) = vendors.firstOrNull { it.id == id }?.name ?: NO_SUPPLIER
    val bills = if (supplier == null) ExpenseFilter(missingVendor = true) else ExpenseFilter(vendorId = supplier)
    val large = largeText()

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (!pane) IconButton(back) { WebIcon("back", Modifier.semantics { contentDescription = "Back" }, WebColors.ink) }
            Text(vendor?.name ?: NO_SUPPLIER, Modifier.weight(1f).padding(start = if (pane) 12.dp else 4.dp, end = 4.dp).semantics { heading() }, style = MaterialTheme.typography.titleLarge,
                fontSize = 19.sp)
            if (vendor != null) IconButton({ name = vendor.name; note = vendor.note; sent = false; editing = true }) {
                WebIcon("edit", Modifier.semantics { contentDescription = "Edit supplier" }, WebColors.ink)
            }
            if (pane) IconButton(back) { WebIcon("close", Modifier.semantics { contentDescription = "Close" }, WebColors.muted) }
        }
        val owing = money.unpaidPaise > 0
        val ahead = money.notOnBillPaise > 0
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(bottom = 20.dp),
            verticalArrangement = if (owing || ahead) FootLast else Arrangement.Top) {
            if (vendor != null && vendor.note.isNotBlank()) item(key = "note") {
                Text(vendor.note, Modifier.padding(start = 24.dp, end = 24.dp, bottom = 10.dp), color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
            }
            item(key = "money") {
                Surface(Modifier.fillMaxWidth().padding(horizontal = 12.dp), shape = RoundedCornerShape(28.dp), color = Color.White) {
                    MoneyPicture(money, Modifier.padding(18.dp), onBills = { activity(bills) }, onUnpaid = { activity(bills.copy(status = "OUTSTANDING")) },
                        topLabel = "Billed", bottomLabel = "Paid")
                }
            }
            item(key = "head") {
                Column(Modifier.padding(top = 12.dp).cardRow(true, false)) {
                    // At large text each figure carries its own label instead, and the space keeps the card's round top.
                    if (large) Spacer(Modifier.fillMaxWidth().height(22.dp)) else {
                        Row(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf("Entry" to .36f, "Billed" to .34f, "Paid" to .30f).forEachIndexed { column, (label, width) ->
                                Box(Modifier.weight(width), contentAlignment = if (column == 0) Alignment.CenterStart else Alignment.CenterEnd) {
                                    Text(label, color = WebColors.muted, style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                        HorizontalDivider(thickness = 2.dp, color = WebColors.ink)
                    }
                }
            }
            items(book.lines, key = { "${it.type}:${it.id}" }) { line ->
                val bill = line.type == "EXPENSE"
                val paid = Math.addExact(line.settledPaise, line.freePaise)
                val elsewhere = payments[line.type to line.id].orEmpty().filter { it.vendorId != supplier }.mapNotNull { other ->
                    Math.addExact(other.settledPaise, other.freePaise).takeIf { it != 0L }?.let { "${Money.format(it)} counted under ${nameOf(other.vendorId)}" }
                }
                Column(Modifier.cardRow(false, false)) {
                    if (line !== book.lines.first()) HorizontalDivider(color = WebColors.line)
                    StatementRow(entryTitle(line), (listOf(shortDate(line.date)) + elsewhere).joinToString("\n"),
                        line.billedPaise.takeIf { bill }, paid.takeIf { !bill && it != 0L }) { detail(line.id, line.type) }
                }
            }
            item(key = "total") {
                Column(Modifier.cardRow(false, true)) {
                    HorizontalDivider(thickness = 2.dp, color = WebColors.ink)
                    StatementRow("Total", "", money.recordedPaise, money.cashPaise, strong = true)
                }
            }
            if (owing || ahead) item(key = "actions") {
                FlowRow(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 20.dp), horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp), maxItemsInEachRow = if (large) 1 else 2) {
                    if (owing) Button({ paying = true }, Modifier.weight(1f).heightIn(min = 54.dp)) { Text("Pay a bill", fontSize = 17.sp) }
                    // Opens for this supplier's advances only, with the amount shown here.
                    if (ahead) OutlinedButton({ navigate("allocate?${supplier?.let { "supplier=${Uri.encode(it)}&" }.orEmpty()}amount=${money.notOnBillPaise}") },
                        Modifier.weight(1f).heightIn(min = 54.dp)) {
                        Text("Apply ${Money.format(money.notOnBillPaise)}", fontSize = 16.sp)
                    }
                }
            }
        }
    }

    if (editing && vendor != null) SupplierDialog("Edit supplier", name, note, { name = it; sent = false }, { note = it; sent = false },
        state.saving, { editing = false }) {
        sent = true
        vm.command("Supplier saved") { vm.repository.saveVendor(vendor.copy(name = name.trim(), note = note)) }
    }
    if (paying) {
        val open = remember(project, supplier) {
            vm.repository.expenses(project, bills.copy(status = "OUTSTANDING", postedOnly = true), Int.MAX_VALUE)
        }.readLedger(vm)
        FigureSheet("Choose a bill to pay", open?.map {
            FigureRow(it.id, "EXPENSE", it.date, it.description, if (it.settledPaise > 0) "of a ${Money.format(it.amountPaise)} bill" else "",
                it.outstandingPaise, AmountStyle.PLAIN)
        }, { paying = false }, { row ->
            open?.firstOrNull { it.id == row.id }?.let { bill ->
                // Closed first: replacing an unsaved draft asks for confirmation over this screen.
                paying = false
                vm.preparePayment(bill) { navigate("entry-form") }
            }
        }, null)
    }
}

/** One line of the statement: a table row, or at very large text its figures one under another, each labelled. */
@Composable
private fun StatementRow(title: String, under: String, billedPaise: Long?, paidPaise: Long?, strong: Boolean = false, open: (() -> Unit)? = null) {
    val said = listOfNotNull(title, under.ifBlank { null }, billedPaise?.let { "billed ${Money.format(it)}" },
        paidPaise?.let { "paid ${Money.format(it)}" }).joinToString(", ")
    val fits = amountFits()
    val modifier = Modifier.fillMaxWidth().then(if (open == null) Modifier else Modifier.clickable(onClick = open))
        .semantics(mergeDescendants = true) { contentDescription = said }.heightIn(min = 48.dp).padding(vertical = 10.dp)
    val words: @Composable () -> Unit = {
        Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = if (strong) FontWeight.Bold else FontWeight.SemiBold)
        if (under.isNotBlank()) Text(under, color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
    }
    BoxWithConstraints(modifier, contentAlignment = Alignment.CenterStart) {
        val shared = maxWidth - 12.dp // Less the two gaps between the columns.
        val stacked = largeText() || billedPaise != null && !fits(billedPaise, shared * .34f) || paidPaise != null && !fits(paidPaise, shared * .30f)
        if (stacked) Column(Modifier.fillMaxWidth()) {
            words()
            billedPaise?.let { Text("Billed ${Money.format(it)}", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold) }
            paidPaise?.let { Text("Paid ${Money.format(it)}", color = WebColors.settled, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold) }
        } else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Column(Modifier.weight(.36f)) { words() }
            Box(Modifier.weight(.34f), contentAlignment = Alignment.CenterEnd) { billedPaise?.let { FittedAmount(it, 15.sp) } }
            Box(Modifier.weight(.30f), contentAlignment = Alignment.CenterEnd) { paidPaise?.let { FittedAmount(it, 15.sp, WebColors.settled) } }
        }
    }
}
