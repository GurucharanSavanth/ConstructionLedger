package com.constructioncost.nativeapp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.constructioncost.nativeapp.domain.*
import com.constructioncost.nativeapp.platform.files.AttachmentStore
import com.constructioncost.nativeapp.platform.files.AttachmentThumbnail
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

// The record screens (bill, payment, plan, contract, work log). DetailScreen loads and acts; these only draw.

private val tickDay = DateTimeFormatter.ofPattern("d MMM")
private val tickDayAndYear = DateTimeFormatter.ofPattern("d MMM\nyyyy")
private val changedAt = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm")

/** When a change was made, as the change histories say it. */
internal fun changedAtWords(millis: Long): String = Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).format(changedAt)

private fun day(iso: String, format: DateTimeFormatter) =
    runCatching { LocalDate.parse(iso).format(format) }.getOrDefault(iso)

/** The list key of a payment's cash card; the move form opens right after it. */
internal const val CASH_CARD = "cash-card"

/** A line under a bill's facts; [paise] is null for words only. */
internal data class BillRow(val label: String, val paise: Long?)

private fun quantityWords(quantity: String, quantityUnit: String, rate: String, rateUnit: String, multiplier: String): String {
    val price = runCatching { Money.format(Money.post(Money.decimal(rate))) }.getOrDefault("₹$rate")
    val many = (quantityUnit == "unit" || quantityUnit == "tonne") &&
        runCatching { Money.decimal(quantity).compareTo(java.math.BigDecimal.ONE) != 0 }.getOrDefault(false)
    return "$quantity ${unitName(quantityUnit)}${if (many) "s" else ""} at $price" + (if (rateUnit != quantityUnit) " per ${unitName(rateUnit)}" else "") +
        (if (multiplier != "1") " × $multiplier" else "")
}

private fun lineWords(line: ExpenseLineInput) = line.description + if (line.quantity != null && line.rate != null)
    " · " + quantityWords(line.quantity, line.quantityUnit, line.rate, line.rateUnit, line.multiplier) else ""

/** How a saved bill's total was made up, using saved amounts. Empty for a plain final amount. */
internal fun billRows(bill: ExpenseInput): List<BillRow> {
    val calculation = bill.calculation
    // Legacy values can throw; the parts are each rounded, so they need not add up either.
    val parts = calculation?.let { runCatching { Money.calculate(it) }.getOrNull() }
    val charges = parts?.let {
        listOf("Discount" to -it.discountPaise, "Tax" to it.taxPaise, "Transport" to it.transportPaise, "Adjustment" to it.adjustmentPaise)
            .filter { charge -> charge.second != 0L }
    }.orEmpty()
    if (bill.lines.size > 1) {
        // Saved line amounts already hold their share of the charges, so the charges are named, not added again.
        val lines = bill.lines.map { BillRow(if (charges.isEmpty()) lineWords(it) else it.description, it.amountPaise) }
        return if (charges.isEmpty()) lines else lines + BillRow("Line amounts include " +
            charges.joinToString { "${it.first.lowercase()} ${Money.format(it.second)}" }, null)
    }
    if (calculation != null) {
        // Invoice charges are saved on a stand-in "1 unit" calculation; the one line says what was bought.
        // A text check, because org.json does nothing in JVM tests.
        val invoiced = bill.lines.singleOrNull()?.takeIf { "\"_nativeInvoiceBasePaise\":" in it.legacyJson }
        val words = invoiced?.let(::lineWords)
            ?: with(calculation) { quantityWords(quantity, quantityUnit, rate, rateUnit, multiplier) }
        val adds = parts != null && runCatching {
            Money.sum(listOf(parts.basePaise) + charges.map { it.second }) == bill.amountPaise
        }.getOrDefault(false)
        return if (parts != null && adds) listOf(BillRow(words, parts.basePaise)) + charges.map { BillRow(it.first, it.second) }
            else listOf(BillRow(words, null))
    }
    val line = bill.lines.singleOrNull() ?: return emptyList()
    return when {
        line.quantity != null && line.rate != null ->
            listOf(BillRow(quantityWords(line.quantity, line.quantityUnit, line.rate, line.rateUnit, line.multiplier), line.amountPaise))
        line.description.trim() != bill.description.trim() -> listOf(BillRow(line.description, line.amountPaise))
        else -> emptyList()
    }
}

/** Every category on the bill, with its share when a dimension has more than one, and the kind of cost per line. */
internal fun billCategories(bill: ExpenseInput, nodes: List<ClassificationInfo>): List<Pair<String, String>> {
    val places = listOf("COST" to "Cost head", "WORK" to "Stage", "PLACE" to "Place").mapNotNull { (dimension, label) ->
        val own = bill.classifications.filter { it.dimension == dimension }
        if (own.isEmpty()) null else label to own.joinToString("\n") { part ->
            val name = nodes.firstOrNull { it.id == part.classificationId }?.let { classificationPath(it, nodes) } ?: "Unknown category"
            if (own.size == 1) name else "$name · ${Money.format(part.amountPaise)}"
        }
    }
    val kinds = bill.lines.groupBy { natureLabel(it.nature) }
    return if (kinds.isEmpty()) places else places + ("Kind of cost" to if (kinds.size == 1) kinds.keys.first()
        else kinds.entries.joinToString("\n") { (kind, lines) -> "$kind · ${Money.format(Money.sum(lines.map { it.amountPaise }))}" })
}

/** Where a payment's cash is now: given back, still on bills (the refundable figure), and not on a bill. */
internal data class CashTrail(val returnedPaise: Long, val onBillsPaise: Long, val freePaise: Long)

internal fun cashTrail(payment: PaymentRow, payments: List<PaymentRow>): CashTrail {
    val back = payments.filter { it.originalPaymentId == payment.id }
    val returned = Money.sum(back.map { it.amountPaise })
    val onBills = Math.subtractExact(payment.allocatedPaise, Money.sum(back.map { it.allocatedPaise }))
    return CashTrail(returned, onBills, Math.subtractExact(Math.subtractExact(payment.amountPaise, returned), onBills))
}

internal data class ContractMoney(val scheduledPaise: Long, val paidPaise: Long, val remainingPaise: Long)

/** All three from the same schedules, never from the agreed amount, which may differ from them. */
internal fun contractMoney(schedules: List<InstalmentRow>): ContractMoney = schedules.filter { !it.cancelled }.let { live ->
    ContractMoney(Money.sum(live.map { it.amountPaise }), Money.sum(live.map { it.paidPaise }), Money.sum(live.map { it.outstandingPaise }))
}

internal enum class PlanState(val word: String) { OPEN(""), PART("part paid"), LATE("late"), PAID("paid"), CANCELLED("cancelled") }

internal fun planState(plan: InstalmentRow, today: LocalDate): PlanState = when {
    plan.cancelled -> PlanState.CANCELLED
    plan.outstandingPaise <= 0 -> PlanState.PAID
    runCatching { LocalDate.parse(plan.dueDate) < today }.getOrDefault(false) -> PlanState.LATE
    plan.paidPaise > 0 -> PlanState.PART
    else -> PlanState.OPEN
}

internal fun orderedSchedules(plans: List<InstalmentRow>, commitmentId: String): List<InstalmentRow> =
    plans.filter { it.commitmentId == commitmentId }.sortedBy { epochDay(it.dueDate) }

@Composable
private fun Hero(paise: Long?, mark: RecordKind, title: String, subtitle: String, color: Color = Color.Unspecified, notes: List<String> = emptyList()) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (paise != null) Box(Modifier.weight(1f)) { FittedAmount(paise, 42.sp, color) }
            else Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
            RecordMark(mark, size = 46.dp)
        }
        if (paise != null) Text(title, Modifier.semantics { heading() }, fontSize = 19.sp, lineHeight = 25.sp, fontWeight = FontWeight.SemiBold)
        if (subtitle.isNotBlank()) Text(subtitle, color = WebColors.muted, style = MaterialTheme.typography.bodyLarge)
        notes.filter { it.isNotBlank() }.forEach { Text(it, color = WebColors.muted, style = MaterialTheme.typography.bodyLarge) }
    }
}

@Composable
internal fun CardHeading(text: String) = Text(text, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)

@Composable
private fun EditButton(label: String, enabled: Boolean = true, click: () -> Unit) {
    OutlinedButton(click, enabled = enabled) {
        WebIcon("edit", Modifier.size(18.dp), WebColors.ink)
        Spacer(Modifier.width(8.dp))
        Text(label)
    }
}

/** For an action that takes something away. The words say what; the colour only repeats it. */
@Composable
internal fun RecordDangerButton(label: String, enabled: Boolean = true, click: () -> Unit) {
    OutlinedButton(click, enabled = enabled,
        colors = ButtonDefaults.outlinedButtonColors(containerColor = WebColors.alert, contentColor = WebColors.alertInk)) {
        Text(label, textAlign = TextAlign.Center)
    }
}

/** The one main action of a record, pinned under the scrolling page. */
@Composable
internal fun RecordActionBar(label: String, enabled: Boolean, click: () -> Unit) {
    SaveBar { Button(click, Modifier.fillMaxWidth(), enabled = enabled) { Text(label, textAlign = TextAlign.Center) } }
}

@Composable
private fun Facts(facts: List<Pair<String, String>>) {
    val large = largeText()
    facts.forEach { (label, value) ->
        val merged = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}
        if (large) Column(merged) {
            Text(label, color = WebColors.muted)
            Text(value, fontWeight = FontWeight.SemiBold)
        } else Row(merged, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(label, Modifier.width(112.dp), color = WebColors.muted)
            Text(value, Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun MoneyRow(label: String, paise: Long?, bold: Boolean = false) {
    val merged = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}
    val weight = if (bold) FontWeight.Bold else null
    val words: @Composable (Modifier) -> Unit = { Text(label, it, color = if (bold) Color.Unspecified else WebColors.muted, fontWeight = weight) }
    // The amounts keep one right-hand column: a long label wraps beside its amount, never pushes it down to the left.
    if (largeText()) Column(merged) {
        words(Modifier)
        if (paise != null) Text(Money.format(paise), Modifier.align(Alignment.End), fontWeight = weight)
    } else Row(merged, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        words(Modifier.weight(1f))
        if (paise != null) Text(Money.format(paise), fontWeight = weight)
    }
}

/** Saved originals three to a row, with an optional last tile that changes them. */
@Composable
private fun Receipts(files: List<AttachmentInfo>, store: AttachmentStore, edit: (() -> Unit)?, open: (AttachmentInfo) -> Unit) {
    val tiles: List<@Composable () -> Unit> = files.map<AttachmentInfo, @Composable () -> Unit> { file -> { ReceiptTile(file, store) { open(file) } } } +
        listOfNotNull(edit?.let { change -> @Composable {
            Column(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(18.dp)).background(WebColors.soft)
                .clickable(onClickLabel = "Change receipts", onClick = change),
                Arrangement.Center, Alignment.CenterHorizontally) {
                WebIcon(if (files.isEmpty()) "add" else "edit")
                Text(if (files.isEmpty()) "Add" else "Edit", color = WebColors.blue, style = MaterialTheme.typography.labelLarge)
            }
        } })
    tiles.chunked(3).forEach { row ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            row.forEach { tile -> Box(Modifier.weight(1f)) { tile() } }
            repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

@Composable
private fun ReceiptTile(file: AttachmentInfo, store: AttachmentStore, open: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = open).semantics { contentDescription = "Open ${file.name}" },
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(18.dp)).background(WebColors.soft), Alignment.Center) {
            val icon: @Composable () -> Unit = { WebIcon("documents", Modifier.size(32.dp), WebColors.muted) }
            if (file.mimeType.startsWith("image/")) AttachmentThumbnail(file, store, 96.dp, Modifier.fillMaxSize(), description = null, fallback = icon)
            else icon()
        }
        Text(file.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
    }
}

internal fun LazyListScope.billRecord(bill: ExpenseInput, summary: ExpenseRow?, nodes: List<ClassificationInfo>,
    receipts: List<AttachmentInfo>, store: AttachmentStore, editBill: () -> Unit, openReceipt: (AttachmentInfo) -> Unit) {
    val voided = summary?.voided == true
    item {
        Hero(bill.amountPaise, RecordKind.BILL, bill.description, summary?.vendorName.orEmpty(),
            notes = listOf(if (voided) "Voided. This bill no longer counts; its history is kept." else ""))
    }
    if (summary?.voided == false) {
        item { EditButton("Edit bill", click = editBill) }
        item {
            WebCard {
                SplitBar(summary.settledPaise, bill.amountPaise, height = 16.dp)
                FlowRow(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("${Money.format(summary.settledPaise)} settled", Modifier.padding(end = 8.dp), color = WebColors.settled, fontWeight = FontWeight.Bold)
                    Text(if (summary.outstandingPaise > 0) "${Money.format(summary.outstandingPaise)} unpaid" else "Nothing left to pay",
                        color = if (summary.outstandingPaise > 0) WebColors.alertText else WebColors.muted, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
    item {
        WebCard {
            Facts(listOf("Date" to longDateWords(bill.date)) +
                listOfNotNull(bill.invoiceNumber.takeIf { it.isNotBlank() }?.let { "Bill number" to it }) +
                billCategories(bill, nodes) +
                listOfNotNull(bill.note.takeIf { it.isNotBlank() }?.let { "Note" to it }))
            val rows = billRows(bill)
            if (rows.isNotEmpty()) {
                HorizontalDivider(color = WebColors.line)
                rows.forEach { MoneyRow(it.label, it.paise) }
                MoneyRow("Bill total", bill.amountPaise, bold = true)
            }
        }
    }
    if (receipts.isNotEmpty() || summary?.voided == false) item {
        WebCard {
            CardHeading("Receipts")
            Receipts(receipts, store, editBill.takeIf { summary?.voided == false }, openReceipt)
        }
    }
}

/** A saved payment, refund or reversal: the hero, its own actions and where the cash is. */
internal fun LazyListScope.paymentRecord(row: PaymentRow, trail: CashTrail, corrected: Boolean,
    allocations: List<AllocationCorrectionState>, page: Int, turnPage: (Int) -> Unit, saving: Boolean, moving: Boolean,
    editPayment: () -> Unit, viewOriginal: (String) -> Unit, move: (AllocationCorrectionState) -> Unit) {
    val payment = row.kind == "PAYMENT"
    item {
        val kind = if (payment) "" else row.kind.lowercase().replaceFirstChar { it.uppercase() } + " · "
        Hero(row.amountPaise, if (payment) RecordKind.CASH else RecordKind.REFUND,
            row.vendorName.ifBlank { if (payment) "No supplier" else "Money back" },
            kind + listOf(longDateWords(row.date), row.reference).filter { it.isNotBlank() }.joinToString(", "),
            if (payment) WebColors.settled else Color.Unspecified, listOf(row.note))
    }
    row.originalPaymentId?.let { original -> item { OutlinedButton({ viewOriginal(original) }) { Text("View original payment") } } }
    if (payment && !corrected) item { EditButton("Edit payment", !saving, editPayment) }
    if (!payment) {
        if (row.allocatedPaise > 0) item { WebCard { MoneyRow("Taken off bills", row.allocatedPaise, bold = true) } }
        return
    }
    item(key = CASH_CARD) {
        WebCard {
            CardHeading("Where this cash went")
            val kept = row.amountPaise - trail.returnedPaise
            SplitBar(trail.onBillsPaise, kept, height = 16.dp, rest = WebColors.free)
            if (trail.returnedPaise > 0) Text("${Money.format(trail.returnedPaise)} came back as a refund or reversal.")
            if (corrected) {
                if (trail.onBillsPaise > 0) MoneyRow("Still on bills", trail.onBillsPaise)
                Text("Allocation corrections are unavailable after a refund or reversal.", color = WebColors.muted)
            } else {
                allocations.take(25).forEach { allocation -> Allocation(allocation, !moving && !saving) { move(allocation) } }
                // One row already is the total; several, or a later page, need it said.
                if (allocations.size > 1 || page > 0) MoneyRow("On bills", trail.onBillsPaise, bold = true)
            }
            if (kept > 0) Text(if (trail.freePaise > 0) "${Money.format(trail.freePaise)} not on a bill" else "Nothing left to apply",
                color = WebColors.muted)
            if (!corrected && (page > 0 || allocations.size > 25)) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ turnPage(-1) }, Modifier.weight(1f), enabled = page > 0) { Text("Previous allocations", textAlign = TextAlign.Center) }
                OutlinedButton({ turnPage(1) }, Modifier.weight(1f), enabled = allocations.size > 25) { Text("Next allocations", textAlign = TextAlign.Center) }
            }
        }
    }
}

@Composable
private fun Allocation(allocation: AllocationCorrectionState, enabled: Boolean, move: () -> Unit) {
    val large = largeText()
    val name = allocation.expenseDescription.ifBlank { allocation.expenseId }
    val amount = Money.format(allocation.amountPaise)
    Column {
        Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            RecordMark(RecordKind.BILL, size = 38.dp)
            Column(Modifier.weight(1f)) {
                Text(name, style = MaterialTheme.typography.titleMedium)
                Text("Applied to this bill", color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
                if (large) Text(amount, fontWeight = FontWeight.Bold)
            }
            if (!large) Text(amount, fontWeight = FontWeight.Bold)
        }
        OutlinedButton(move, Modifier.align(Alignment.End).semantics { contentDescription = "Move it: $amount on $name" },
            enabled = enabled) { Text("Move it") }
    }
}

internal fun LazyListScope.paymentReceipts(receipts: List<AttachmentInfo>, store: AttachmentStore, view: (AttachmentInfo) -> Unit) {
    if (receipts.isNotEmpty()) item {
        WebCard {
            CardHeading(if (receipts.size == 1) "Receipt" else "Receipts")
            Receipts(receipts, store, null, view)
        }
    }
}

/** A refund or reversal is a new entry; the fields are the caller's, so they survive recreation. */
internal fun LazyListScope.moneyBack(open: Boolean, refundablePaise: Long, reason: String, onReason: (String) -> Unit,
    date: String, onDate: (String) -> Unit, amount: String, onAmount: (String) -> Unit, refund: () -> Unit, reverse: () -> Unit) {
    if (!open) {
        item { Text("This payment has been fully reversed or refunded. Its history remains available.") }
        return
    }
    item {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            CardHeading("If money came back")
            Text("A refund or reversal is a new entry. This payment stays in the book.", color = WebColors.muted,
                style = MaterialTheme.typography.bodyMedium)
        }
    }
    item { Field("Refund or reversal reason", reason, onReason) }
    item { PayDateField("Refund or reversal date", date, onDate) }
    // The repository refunds only money still allocated to bills; an unapplied advance can only be reversed.
    if (refundablePaise > 0) item { Field("Refund amount (₹)", amount, onAmount, numeric = true, transformation = groupRupees) }
    item {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (refundablePaise > 0) RecordDangerButton("Refund, up to ${Money.format(refundablePaise)}", click = refund)
            RecordDangerButton("Reverse it all", click = reverse)
        }
    }
}

internal fun LazyListScope.contractRecord(row: CommitmentInfo, supplier: String, schedules: List<InstalmentRow>, today: LocalDate,
    editContract: () -> Unit, openSchedule: (String) -> Unit, archive: () -> Unit, cancel: () -> Unit) {
    item {
        Hero(row.amountPaise, RecordKind.PLAN, row.title, if (supplier.isBlank()) "Agreed amount" else "Agreed with $supplier",
            notes = listOf(longDateWords(row.date) + if (row.archived) " · Archived" else "", row.note,
                if (row.calculationJson.isBlank()) "" else runCatching {
                    val calculation = org.json.JSONObject(row.calculationJson)
                    "Agreed calculation: " + quantityWords(calculation.getString("quantity"), calculation.getString("quantityUnit"),
                        calculation.getString("rate"), calculation.getString("rateUnit"), calculation.getString("multiplier"))
                }.getOrDefault("")))
    }
    if (!row.archived) item { EditButton("Edit contract", click = editContract) }
    item {
        WebCard {
            if (schedules.isEmpty()) Text("No instalments are scheduled.", color = WebColors.muted)
            else Progress(schedules, today)
        }
    }
    // A card per dozen keeps a long schedule lazy.
    items(schedules.chunked(12), key = { it.first().id }) { group ->
        Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(28.dp), color = Color.White) {
            Column(Modifier.padding(horizontal = 18.dp, vertical = 6.dp)) {
                group.forEachIndexed { index, plan -> ScheduleLine(plan, today, index > 0) { openSchedule(plan.id) } }
            }
        }
    }
    if (!row.archived) item {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(archive) { Text("Archive") }
            RecordDangerButton("Cancel contract", click = cancel)
        }
    }
}

@Composable
private fun Progress(schedules: List<InstalmentRow>, today: LocalDate) {
    // ponytail: two dozen circles; every schedule is listed below anyway.
    val ticks = schedules.take(24)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // Equal columns, so a short last row stands under the row above it.
        val across = (maxWidth / (60.dp * LocalDensity.current.fontScale.coerceAtLeast(1f))).toInt().coerceIn(1, ticks.size)
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ticks.chunked(across).forEachIndexed { row, plans ->
                Row(Modifier.fillMaxWidth()) {
                    plans.forEachIndexed { index, plan -> Tick(row * across + index + 1, plan, today, Modifier.weight(1f)) }
                    repeat(across - plans.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
    if (schedules.size > 24) Text("${schedules.size - 24} more are listed below.", color = WebColors.muted,
        style = MaterialTheme.typography.bodyMedium)
    HorizontalDivider(color = WebColors.line)
    val money = contractMoney(schedules)
    val figures = listOf("Scheduled" to money.scheduledPaise, "Paid" to money.paidPaise, "Remaining" to money.remainingPaise)
    if (largeText()) figures.forEach { (label, paise) -> MoneyRow(label, paise) }
    else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        figures.forEach { (label, paise) ->
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
                Text(label, color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
                FittedAmount(paise, 17.sp)
            }
        }
    }
    Text("A dashed circle fills in once its instalment is paid.", color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun Tick(number: Int, plan: InstalmentRow, today: LocalDate, modifier: Modifier) {
    val state = planState(plan, today)
    val ink = when (state) { PlanState.LATE -> WebColors.alertText; PlanState.CANCELLED -> WebColors.muted; else -> WebColors.ink }
    val otherYear = runCatching { LocalDate.parse(plan.dueDate).year != today.year }.getOrDefault(false)
    Column(modifier.semantics(mergeDescendants = true) {}, horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.sizeIn(minWidth = 46.dp, minHeight = 46.dp).then(
            if (state == PlanState.PAID) Modifier.background(WebColors.settled, CircleShape)
            else Modifier.dashed(ink, 23.dp, if (state == PlanState.LATE) WebColors.alert else Color.Transparent)), Alignment.Center) {
            Text("$number", color = if (state == PlanState.PAID) Color.White else ink, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        }
        Text(day(plan.dueDate, if (otherYear) tickDayAndYear else tickDay) + if (state.word.isEmpty()) "" else "\n${state.word}",
            color = if (state == PlanState.LATE) WebColors.alertText else WebColors.muted,
            style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center)
    }
}

@Composable
private fun ScheduleLine(plan: InstalmentRow, today: LocalDate, divider: Boolean, open: () -> Unit) {
    val state = planState(plan, today)
    val due = dueLabel(plan.dueDate, today)
    LedgerLine(plan.title, when {
        state == PlanState.CANCELLED -> "Cancelled · due ${shortDate(plan.dueDate)}" + if (plan.paidPaise > 0) " · ${Money.format(plan.paidPaise)} paid" else ""
        state == PlanState.PAID -> "Paid · due ${shortDate(plan.dueDate)}"
        plan.paidPaise > 0 -> "${Money.format(plan.paidPaise)} of ${Money.format(plan.amountPaise)} paid · $due"
        else -> due
    }, if (state == PlanState.PAID) plan.amountPaise else plan.outstandingPaise, { DateLead(plan.dueDate) },
        style = when (state) { PlanState.LATE -> AmountStyle.LATE; PlanState.OPEN, PlanState.PART -> AmountStyle.PLANNED; else -> AmountStyle.PLAIN },
        divider = divider, click = open)
}

internal fun LazyListScope.planRecord(row: InstalmentRow, supplier: String, today: LocalDate, saving: Boolean,
    editSchedule: () -> Unit, cancel: () -> Unit) {
    val state = planState(row, today)
    item {
        Hero(row.amountPaise, if (state == PlanState.LATE) RecordKind.LATE else RecordKind.PLAN, row.title,
            if (supplier.isBlank()) "Planned payment" else "Planned payment to $supplier")
    }
    if (!row.cancelled) item { EditButton("Edit schedule", !saving, editSchedule) }
    item {
        WebCard {
            Facts(listOf("Due date" to longDateWords(row.dueDate), "Status" to when (state) {
                PlanState.CANCELLED -> "Cancelled"
                PlanState.PAID -> "Paid"
                else -> dueLabel(row.dueDate, today)
            }, "Paid so far" to Money.format(row.paidPaise)) +
                listOfNotNull(if (row.cancelled) null else "Left to pay" to Money.format(row.outstandingPaise),
                    row.note.takeIf { it.isNotBlank() }?.let { "Note" to it }))
        }
    }
    if (!row.cancelled) item { RecordDangerButton("Cancel future schedule", click = cancel) }
}

internal fun LazyListScope.noteRecord(row: ActivityNote, editNote: () -> Unit, delete: () -> Unit) {
    item { Hero(null, RecordKind.WORK, row.title, "${longDateWords(row.date)} · work log") }
    if (row.note.isNotBlank()) item { WebCard { Text(row.note) } }
    item {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            EditButton("Edit work log", click = editNote)
            RecordDangerButton("Delete work log", click = delete)
        }
    }
}

/** The permanent change log; each row opens to its before and after. */
internal fun LazyListScope.recordHistory(audits: List<AuditInfo>) {
    val groups = audits.chunked(20).ifEmpty { listOf(emptyList()) }
    itemsIndexed(groups, key = { index, group -> "history-${group.firstOrNull()?.id ?: index}" }) { index, group ->
        WebCard {
            Column {
                if (index == 0) CardHeading("History")
                if (group.isEmpty()) Text("No changes are recorded.", color = WebColors.muted)
                group.forEachIndexed { position, audit -> Change(audit, position > 0) }
            }
        }
    }
}

@Composable
private fun Change(audit: AuditInfo, divider: Boolean) {
    var open by rememberSaveable(audit.id) { mutableStateOf(false) }
    Column {
        if (divider) HorizontalDivider(color = WebColors.line)
        Row(Modifier.fillMaxWidth().clickable { open = !open }.semantics { stateDescription = if (open) "Expanded" else "Collapsed" }
            .heightIn(min = 48.dp).padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(10.dp).background(WebColors.ink, CircleShape))
            Column(Modifier.weight(1f)) {
                Text(changeTitle(audit.action, audit.recordType), style = MaterialTheme.typography.titleMedium)
                Text(changedAtWords(audit.createdAt),
                    color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
            }
            WebIcon("chevron", Modifier.size(18.dp).rotate(if (open) 90f else 0f), WebColors.muted)
        }
        if (open) AuditChanges(audit)
    }
}
