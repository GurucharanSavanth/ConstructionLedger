package com.constructioncost.nativeapp.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.constructioncost.nativeapp.domain.*
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject

private data class PayClass(val dimension: String, val label: String, val chip: String, val kind: String)
private val payClasses = listOf(PayClass("WORK", "Work stage", "Stage", "STAGE"), PayClass("COST", "Cost head", "Cost head", "COST_HEAD"),
    PayClass("PLACE", "Place", "Place", "PLACE"))

/** Names of several saved classes in one dimension, which the single-choice field cannot show as its value. */
private fun severalPlanned(form: PayContext, dimension: String): List<String> {
    val draft = form.draft
    if (draft.get(dimension).isNotBlank() || draft.get("plannedChanged$dimension") == "true") return emptyList()
    val ids = JSONArray(draft.get("plannedOriginal$dimension", "[]"))
    return if (ids.length() < 2) emptyList() else List(ids.length()) { form.paths[ids.getString(it)] ?: ids.getString(it) }
}

private fun classShown(form: PayContext, dimension: String, opened: List<String>) = dimension in opened ||
    form.draft.get(dimension).isNotBlank() || form.draft.get("plannedChanged$dimension") == "true" || severalPlanned(form, dimension).isNotEmpty()

@Composable
private fun PayClassFields(form: PayContext, opened: List<String>) {
    val draft = form.draft
    payClasses.filter { classShown(form, it.dimension, opened) }.forEach { item ->
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            ClassificationChoice(form.vm, form.project, item.label, draft.get(item.dimension),
                form.classes.filter { kindDimension(it.kind) == item.dimension && (!it.archived || it.id == draft.get(item.dimension)) }
                    .map { it.id to form.paths.getValue(it.id) },
                form.classes, item.kind, choose = { form.change(item.dimension, it); form.change("plannedChanged${item.dimension}", "true") })
            val several = severalPlanned(form, item.dimension)
            if (several.isNotEmpty()) Text("Now ${several.joinToString(", ")}. Choosing one replaces them.", color = WebColors.muted,
                style = MaterialTheme.typography.bodyMedium)
        }
    }
}

private fun classChips(form: PayContext, opened: List<String>, open: (String) -> Unit): List<Pair<String, () -> Unit>> =
    payClasses.filter { !classShown(form, it.dimension, opened) }.map { item -> item.chip to { open(item.dimension) } }

private fun classFacts(form: PayContext): List<Pair<String, String>> = payClasses.mapNotNull { item ->
    val id = form.draft.get(item.dimension)
    form.classes.firstOrNull { it.id == id }?.let { item.label to form.paths.getValue(it.id) }
}

/** A plan for one payment. Nothing here posts cost or cash. */
@Composable
internal fun PlanForm(form: PayContext) {
    val draft = form.draft
    val today = rememberLedgerDate().today
    var opened by rememberSaveable { mutableStateOf("") }
    var review by remember { mutableStateOf(false) }
    var tried by rememberSaveable { mutableStateOf(false) }
    val open = opened.split(",")
    fun show(part: String) { opened = "$opened,$part" }
    val typed = draft.get("amount")
    val parsed = runCatching { Money.parse(typed) }
    val amount = parsed.getOrNull()
    val remind = draft.get("remind") == "true"
    val lead = draft.get("reminderDays", "3")
    val commitmentShown = "commitment" in open || draft.get("commitment").isNotBlank()
    val noteShown = "note" in open || draft.get("note").isNotBlank()
    // What is already paid holds the amount up and the supplier in place, as the save does.
    val before = form.plans.firstOrNull { it.id == draft.id }
    val paid = before?.paidPaise ?: 0L
    val paidWords = "${Money.format(paid)} is already paid on this plan."
    val low = "$paidWords The amount cannot be lower.".takeIf { amount != null && amount < paid }
    val sameSupplier = draft.get("vendor") == before?.vendorId.orEmpty()
    fun check() {
        try {
            typedDate(draft.date)
            require(draft.get("supplierName").isBlank() || draft.get("vendor").isNotBlank()) { SUPPLIER_CHECK }
            require(draft.get("description").isNotBlank()) { "Enter a description." }
            require(draft.get("amount").isNotBlank()) { "Enter the amount." }
            LedgerViewModel.instalment(draft)
            require(low == null) { low.orEmpty() }
            require(paid == 0L || sameSupplier) { "The supplier of a plan cannot be changed after a payment." }
            review = true
        } catch (error: Exception) { tried = true; form.vm.showError(error.message ?: "Check the amount and date.") }
    }
    val figures = if (amount == null) emptyList()
        else if (paid > 0) listOfNotNull(SaveFigure(MoneyKind.PLAN, "Plan", amount), SaveFigure(MoneyKind.CASH, "Paid", paid),
            SaveFigure(MoneyKind.PLAN, "Left", amount - paid).takeIf { low == null })
        else listOf(SaveFigure(MoneyKind.PLAN, "Plan", amount), SaveFigure(MoneyKind.PLAN, "No cost, no cash yet"))

    val slip = if (amount == null) null else {
        val part = form.commitments.firstOrNull { it.id == draft.get("commitment") }?.title
        planSlip(amount, draft.get("description").trim(), form.vendorName(draft.get("vendor")), longDateWords(draft.date),
            if (remind) reminderStartWords(draft.date, lead.toIntOrNull() ?: 3) else null, form.editing)
            .plus(listOfNotNull(part?.let { "Part of" to it }) + classFacts(form) + noteFacts(draft.get("note")))
    }

    PayScaffold(form, figures, reviewEnabled = true, review = ::check, live = slip.takeIf { low == null }, unready = low) {
        item(key = "amount") {
            val problem = parsed.exceptionOrNull()?.message?.takeIf { typed.isNotBlank() } ?: "Enter the amount".takeIf { tried && typed.isBlank() } ?: low
            PayAmountField("How much will you pay?", typed, problem ?: paidWords.takeIf { paid > 0 }, problem != null, !form.state.saving) { form.change("amount", it) }
        }
        item(key = "details") {
            BillCard {
                Field("What is it for?", draft.get("description"), { form.change("description", it) },
                    error = "Enter a description.".takeIf { tried && draft.get("description").isBlank() })
                // A name typed in a draft from before the payment can still be cleared.
                if (paid > 0 && sameSupplier && (draft.get("vendor").isNotBlank() || draft.get("supplierName").isBlank())) LockedSupplier(form, "Who will you pay?")
                else SupplierBox(form.vm, draft, form.vendors, "Who will you pay?", form::change, false)
                PayDateField("When is it due?", draft.date, { form.change("date", it) }, hint = dueHint(draft.date, today))
            }
        }
        item(key = "remind") {
            BillCard(spacing = 12) {
                PayRemindRow(remind) { form.change("remind", it.toString()) }
                if (remind) {
                    SmallHeading("How early?")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        leadOptions(lead).forEach { (value, label) -> PickChip(label, value == lead) { form.change("reminderDays", value) } }
                    }
                    lead.toIntOrNull()?.let { days ->
                        ReminderLine(today, draft.date, days)
                        reminderStartWords(draft.date, days)?.let {
                            Text("$it, until you pay. Reminders must also be on in Settings.", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
        }
        if (commitmentShown || noteShown || payClasses.any { classShown(form, it.dimension, open) }) item(key = "extras") {
            BillCard {
                if (commitmentShown) Choice("Part of a contract", draft.get("commitment"),
                    form.commitments.filter { !it.archived || it.id == draft.get("commitment") }
                        .map { it.id to if (it.archived) "${it.title} · Archived" else it.title }, { form.change("commitment", it) })
                PayClassFields(form, open)
                // Once opened it stays, so clearing the text to retype it does not take the field away.
                if (noteShown) Field("Note", draft.get("note"), { if ("note" !in open) show("note"); form.change("note", it) }, multiline = true)
            }
        }
        item(key = "add") {
            val contract: Pair<String, () -> Unit>? = ("Part of a contract" to { show("commitment") }).takeIf { !commitmentShown }
            PayAddChips(listOfNotNull(contract) + classChips(form, open, ::show) +
                listOfNotNull(("Note" to { show("note") }).takeIf { !noteShown }))
        }
    }

    if (review && slip != null) PaySlipDialog(slip, form.state.saving, form.state.actionError, { review = false }) {
        form.vm.saveDraft { review = false; form.saved() }
    }
}

/** The supplier of a plan or contract that has a payment: shown, not typed. */
@Composable
private fun LockedSupplier(form: PayContext, label: String) {
    Column(Modifier.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        Text(form.vendorName(form.draft.get("vendor")).ifBlank { "No supplier" }, style = MaterialTheme.typography.titleMedium)
        Text("Cannot be changed after a payment.", color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
    }
}

/** Where the dots for the start of reminders and the due date stand, as shares of the line. */
private const val REMIND_DOT = .66f
private const val DUE_DOT = .82f

/** Today, when reminders start and the due date, drawn in order. The sentence below says the same in words. */
@Composable
private fun ReminderLine(today: LocalDate, due: String, leadDays: Int) {
    val date = runCatching { LocalDate.parse(due) }.getOrNull() ?: return
    if (!date.isAfter(today)) return
    val start = date.minusDays(leadDays.toLong())
    val day = DateTimeFormatter.ofPattern("d MMM")
    Column(Modifier.fillMaxWidth().testTag("reminder-line").semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Canvas(Modifier.fillMaxWidth().height(24.dp)) {
            val y = size.height / 2
            val first = 8.dp.toPx()
            val dueAt = size.width * DUE_DOT
            val startAt = when { !start.isAfter(today) -> first; leadDays <= 0 -> dueAt; else -> size.width * REMIND_DOT }
            val tip = size.width - 3.dp.toPx()
            val thick = 6.dp.toPx()
            drawLine(WebColors.track, Offset(first, y), Offset(startAt, y), thick, StrokeCap.Round)
            drawLine(WebColors.blue, Offset(startAt, y), Offset(tip, y), thick, StrokeCap.Round)
            val head = 7.dp.toPx()
            drawLine(WebColors.blue, Offset(tip - head, y - head), Offset(tip, y), 4.dp.toPx(), StrokeCap.Round)
            drawLine(WebColors.blue, Offset(tip - head, y + head), Offset(tip, y), 4.dp.toPx(), StrokeCap.Round)
            drawCircle(WebColors.ink, 6.dp.toPx(), Offset(first, y))
            drawCircle(WebColors.blue, 8.dp.toPx(), Offset(startAt, y))
            drawCircle(Color.White, 9.dp.toPx(), Offset(dueAt, y))
            drawCircle(WebColors.ink, 9.dp.toPx(), Offset(dueAt, y),
                style = Stroke(2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()))))
        }
        ReminderDates(start.format(day).takeIf { leadDays > 0 && start.isAfter(today) }, "${date.format(day)}, due")
    }
}

/** The words under the line, each centred on its dot. A start date with no room beside the due date goes under it, still centred. */
@Composable
private fun ReminderDates(start: String?, due: String) {
    Layout({ listOfNotNull("Today", start, due).forEach { Text(it, style = MaterialTheme.typography.labelLarge) } },
        Modifier.fillMaxWidth()) { measurables, constraints ->
        val width = constraints.maxWidth
        val words = measurables.map { it.measure(Constraints(maxWidth = width)) }
        val today = words.first()
        val last = words.last()
        val first = words.getOrNull(1)?.takeIf { words.size == 3 }
        val gap = 8.dp.roundToPx()
        fun under(word: Placeable, dot: Float) = (width * dot - word.width / 2f).roundToInt().coerceIn(0, width - word.width)
        val lastX = under(last, DUE_DOT)
        val lastY = if (lastX < today.width + gap) today.height else 0
        // Beside the due date it may move left, as far as it still covers its dot; otherwise it takes a line of its own.
        val beside = first?.let { minOf(under(it, REMIND_DOT), lastX - gap - it.width) }
        val fits = first != null && beside != null && beside >= today.width + gap && beside + first.width >= width * REMIND_DOT
        val firstY = if (fits) 0 else lastY + last.height
        layout(width, maxOf(today.height, lastY + last.height, if (first == null) 0 else firstY + first.height)) {
            today.place(0, 0)
            last.place(lastX, lastY)
            first?.place(if (fits) beside else under(first, REMIND_DOT), firstY)
        }
    }
}

/**
 * The instalment rows as they stand: a new contract's equal split until a row is changed, otherwise the draft's
 * or the saved rows. Saved ids, revisions and paid history travel with each row.
 */
internal fun payScheduleRows(draft: EntryDraft): JSONArray =
    if (draft.get("revision").isBlank() && draft.get("schedules").isBlank())
        JSONArray(runCatching { LedgerViewModel.commitment(draft).schedules }.getOrDefault(emptyList()).map {
            JSONObject().put("id", it.id).put("amount", filledAmount(it.amountPaise)).put("date", it.dueDate)
        })
    else runCatching { LedgerViewModel.commitmentScheduleRows(draft) }
        .getOrElse { JSONArray(draft.get("schedules").ifBlank { draft.get("originalSchedules").ifBlank { "[]" } }) }

private fun JSONArray.objects() = List(length()) { getJSONObject(it) }

/** A contract and its instalments, new or being edited. A plan only: no cost and no cash. */
@Composable
internal fun ContractForm(form: PayContext) {
    val draft = form.draft
    val editing = form.editing
    var opened by rememberSaveable { mutableStateOf("") }
    var review by remember { mutableStateOf(false) }
    var tried by rememberSaveable { mutableStateOf(false) }
    var reshape by remember { mutableStateOf<Pair<String, String>?>(null) }
    val open = opened.split(",")
    fun show(part: String) { opened = "$opened,$part" }
    val calculated = draft.get("mode") == "CALCULATED"
    val worked = runCatching { LedgerViewModel.amount(draft) }
    val total = worked.getOrNull()
    val custom = draft.get("schedules").isNotBlank()
    val rows = payScheduleRows(draft)
    val saved = JSONArray(draft.get("originalSchedules").ifBlank { "[]" }).objects()
    val amounts = rows.objects().map { row -> runCatching { Money.parse(row.getString("amount")) }.getOrNull() }
    val kept = LedgerViewModel.cancelledPaid(draft)
    // A contract edit kept from before cash on cancelled instalments counted has none, and a refund can change it since.
    if (editing) {
        val cancelled = form.plans.filter { it.commitmentId == draft.id && it.cancelled }.sumOf { it.paidPaise }
        LaunchedEffect(cancelled) { if (cancelled != kept) form.change("cancelledPaid", cancelled.toString()) }
    }
    // Amounts that each parse can still be too large to add up: the check below then says so.
    val totals = if (rows.length() > 0 && amounts.all { it != null })
        runCatching { contractTotals(amounts.map { it!! }, rows.objects().map { it.optLong("paid") }, kept) }.getOrNull() else null
    // A supplier cannot change once one of the instalments has a payment.
    val locked = editing && saved.any { it.optLong("paid") > 0 } && draft.get("vendor") == draft.get("originalVendor", draft.get("vendor"))
    val remind = draft.get("remind") == "true"
    val noteShown = "note" in open || draft.get("note").isNotBlank()
    val count = draft.get("count", "1")
    val frequency = draft.get("frequency", "Monthly")

    // Once rows are the person's own, the count, frequency and first date no longer move them; changing one asks first.
    fun shape(key: String, value: String) { if (!editing && custom) reshape = key to value else form.change(key, value) }
    fun edit(index: Int, key: String, value: String) {
        val updated = JSONArray(rows.toString())
        updated.getJSONObject(index).put(key, value)
        form.change("schedules", updated.toString())
    }
    val status = runCatching { LedgerViewModel.commitment(draft) }
    fun check() {
        try {
            typedDate(draft.date)
            require(draft.get("supplierName").isBlank() || draft.get("vendor").isNotBlank()) { SUPPLIER_CHECK }
            require(draft.get("description").isNotBlank()) { "Enter a description." }
            require(calculated || draft.get("amount").isNotBlank()) { "Enter the amount." }
            LedgerViewModel.commitment(draft)
            review = true
        } catch (error: Exception) { tried = true; form.vm.showError(error.message ?: "Check the amount and date.") }
    }
    val figures = if (total == null) emptyList()
        else if (editing && totals != null) listOf(SaveFigure(MoneyKind.PLAN, "Plan", total), SaveFigure(MoneyKind.CASH, "Paid", totals.paidPaise),
            SaveFigure(MoneyKind.PLAN, "Left", totals.leftPaise))
        else listOf(SaveFigure(MoneyKind.PLAN, "Plan", total), SaveFigure(MoneyKind.PLAN, "No cost, no cash yet"))

    val input = status.getOrNull()
    val slip = if (input == null) null else {
        val title = draft.get("description").trim()
        val supplier = form.vendorName(draft.get("vendor"))
        val whole = if (!editing) contractSlip(input.amountPaise, title, supplier,
            input.schedules.map { ContractLine(it.title, longDateWords(it.dueDate), it.amountPaise) },
            if (remind) "From 3 days before each" else null, ownRows = custom)
        else {
            val before = saved.associate { it.getString("id") to Money.parse(it.getString("amount")) }
            val dates = saved.associate { it.getString("id") to it.getString("date") }
            contractEditSlip(input.amountPaise, draft.get("originalAmount").toLongOrNull() ?: input.amountPaise,
                totals ?: contractTotals(emptyList(), emptyList(), kept), title, supplier, longDateWords(draft.date),
                rows.objects().mapIndexed { index, row -> before[row.optString("id")] to (amounts[index] ?: 0L) },
                rows.objects().any { dates[it.optString("id")] != it.getString("date") })
        }
        whole.plus(classFacts(form) + noteFacts(draft.get("note")))
    }

    PayScaffold(form, figures, reviewEnabled = true, review = ::check, live = slip.takeIf { draft.get("description").isNotBlank() }) {
        item(key = "amount") {
            val was = draft.get("originalAmount").toLongOrNull()?.takeIf { editing }?.let { "Was ${Money.format(it)}" }
            val typed = draft.get("amount")
            val problem = worked.exceptionOrNull()?.message?.takeIf { if (calculated) draft.get("quantity").isNotBlank() else typed.isNotBlank() }
                ?: "Enter the amount".takeIf { tried && !calculated && typed.isBlank() }
            if (calculated) PayAmountField("Agreed amount", total?.let(::filledAmount).orEmpty(),
                problem ?: listOfNotNull("Worked out from quantity and rate", was).joinToString(". "), problem != null, change = null)
            else PayAmountField("Agreed amount", typed, problem ?: was, problem != null, !form.state.saving) { form.change("amount", it) }
        }
        if (calculated) item(key = "calculation") {
            BillCard(spacing = 12) {
                Text("Quantity and rate", style = MaterialTheme.typography.titleMedium)
                Field("Contract quantity", draft.get("quantity"), { form.change("quantity", it) }, numeric = true,
                    error = "Enter the quantity.".takeIf { tried && draft.get("quantity").isBlank() })
                Field("Contract rate (₹)", draft.get("rate"), { form.change("rate", it) }, numeric = true, transformation = groupRupees,
                    error = "Enter the rate.".takeIf { tried && draft.get("rate").isBlank() })
                Field("Contract multiplier", draft.get("multiplier", "1"), { form.change("multiplier", it) }, numeric = true)
                val units = billUnits.map { it to unitName(it) }
                Choice("Contract quantity unit", draft.get("quantityUnit", "unit"), units, { form.change("quantityUnit", it) }, allowNone = false)
                Choice("Contract rate unit", draft.get("rateUnit", "unit"), units, { form.change("rateUnit", it) }, allowNone = false)
                TextButton({
                    if (total != null) form.change("amount", filledAmount(total))
                    form.change("mode", "DIRECT_AMOUNT")
                }, Modifier.heightIn(min = 48.dp)) { Text("Use one amount instead") }
            }
        }
        item(key = "details") {
            BillCard {
                Field("What was agreed?", draft.get("description"), { form.change("description", it) },
                    error = "Enter a description.".takeIf { tried && draft.get("description").isBlank() })
                if (locked) LockedSupplier(form, "With whom?")
                else SupplierBox(form.vm, draft, form.vendors, "With whom?", form::change, false)
                if (editing) PayDateField("Contract date", draft.date, { form.change("date", it) })
                else {
                    val first: @Composable (Modifier) -> Unit = { modifier -> PayDateField("First due", draft.date, { shape("date", it) }, modifier, text = shortDate(draft.date)) }
                    val number: @Composable (Modifier) -> Unit = { modifier -> Field("Instalments", count, { shape("count", it) }, modifier, numeric = true) }
                    if (largeText()) { first(Modifier); number(Modifier) }
                    else Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { first(Modifier.weight(1f)); number(Modifier.width(112.dp)) }
                    StackingSwitch(listOf("Monthly" to "Every month", "Weekly" to "Every week"), frequency) { if (it != frequency) shape("frequency", it) }
                }
            }
        }
        item(key = "schedule") {
            BillCard(spacing = 10) {
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
                    Text("Instalments", Modifier.padding(end = 10.dp), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    if (!editing) OutlinedButton({ form.change("schedules", "") }) { Text("Split equally") }
                }
                if (editing && rows.length() > 0) Text(if (custom) "Your own amounts are kept. They must add up to the agreed amount."
                    else "A new amount is shared across all ${rows.length()}. Dates stay the same.", color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
                if (editing && custom) TextButton({ form.change("schedules", "") }, Modifier.heightIn(min = 48.dp)) { Text("Use original dates and proportions") }
                // Column names while the cells sit side by side; at larger text each field still carries its own name.
                if (rows.length() > 0 && !largeText()) Column {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        // Larger text runs into the gap rather than losing the stop to a second line; Due stays over the dates.
                        Text("No.", Modifier.width(30.dp), color = WebColors.muted, style = MaterialTheme.typography.labelLarge,
                            softWrap = false, overflow = TextOverflow.Visible)
                        Text("Due", Modifier.weight(1f), color = WebColors.muted, style = MaterialTheme.typography.labelLarge)
                        Text("Amount (₹)", Modifier.weight(1f), color = WebColors.muted, style = MaterialTheme.typography.labelLarge,
                            textAlign = TextAlign.End)
                    }
                    HorizontalDivider(Modifier.padding(top = 6.dp), thickness = 2.dp, color = WebColors.ink)
                }
                rows.objects().forEachIndexed { index, row ->
                    PayInstalment(index + 1, row.getString("date"), row.getString("amount"), row.optLong("paid"), amounts[index],
                        { edit(index, "date", it) }, { edit(index, "amount", it) })
                }
                val number = count.toIntOrNull()
                val failed = status.exceptionOrNull()
                when {
                    !editing && !custom && (number == null || number !in 1..120) -> PayCheckLine("Choose 1 to 120 instalments.", false)
                    total == null -> Text("Enter the agreed amount to see the instalments.", color = WebColors.muted)
                    failed is ArithmeticException -> PayCheckLine("Those amounts are too large to add up.", false)
                    failed != null -> PayCheckLine(failed.message ?: "Check the instalments.", false)
                    rows.length() == 0 -> Text("This contract has no instalments.", color = WebColors.muted)
                    totals != null && totals.sumPaise + kept == total -> PayCheckLine("Adds up to the agreed ${Money.format(total)}" +
                        if (kept > 0) ", with the ${Money.format(kept)} paid on cancelled instalments" else "", true)
                    // Allowed, but no tick: the figures differ.
                    totals != null -> Text("Instalments add up to ${Money.format(totals.sumPaise)} of the agreed ${Money.format(total)}" +
                        if (kept > 0) ". ${Money.format(kept)} is paid on cancelled instalments." else "", color = WebColors.muted)
                }
            }
        }
        if (!editing) item(key = "remind") {
            BillCard(spacing = 8) {
                PayRemindRow(remind) { form.change("remind", it.toString()) }
                if (remind) Text("From 3 days before each instalment until it is paid. Reminders must also be on in Settings.",
                    style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (noteShown || payClasses.any { classShown(form, it.dimension, open) }) item(key = "extras") {
            BillCard {
                PayClassFields(form, open)
                if (noteShown) Field("Note", draft.get("note"), { if ("note" !in open) show("note"); form.change("note", it) }, multiline = true)
            }
        }
        item(key = "add") {
            val worked: Pair<String, () -> Unit>? = ("Quantity and rate" to { form.change("mode", "CALCULATED") }).takeIf { !calculated }
            PayAddChips(classChips(form, open, ::show) + listOfNotNull(worked, ("Note" to { show("note") }).takeIf { !noteShown }))
        }
    }

    reshape?.let { (key, value) ->
        Confirm("Make new equal instalments?", "Your changed dates and amounts will be replaced.",
            { form.change(key, value); form.change("schedules", "") }, { reshape = null })
    }
    if (review && slip != null) PaySlipDialog(slip, form.state.saving, form.state.actionError, { review = false }) {
        form.vm.saveDraft { review = false; form.saved() }
    }
}

/** One instalment: its date and amount are changed in place, with what is already paid on it underneath. */
@Composable
private fun PayInstalment(number: Int, date: String, amountText: String, paidPaise: Long, amountPaise: Long?,
    changeDate: (String) -> Unit, changeAmount: (String) -> Unit) {
    // Above text size 1.3 the date and amount stack and the amount shows its own name, as the column names are hidden.
    val large = largeText()
    val dateCell: @Composable (Modifier) -> Unit = { modifier ->
        PayDateField("", date, changeDate, modifier, text = shortDate(date), describe = "Instalment $number due date, ${shortDate(date)}", icon = false)
    }
    val amountCell: @Composable (Modifier) -> Unit = { modifier ->
        Field("Instalment $number amount (₹)", amountText, changeAmount, modifier, numeric = true, showLabel = large,
            transformation = groupRupees, align = if (large) TextAlign.Start else TextAlign.End)
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.padding(top = 11.dp).widthIn(min = 30.dp).heightIn(min = 30.dp)
                .dashed(if (paidPaise > 0) WebColors.alertText else WebColors.ink, 40.dp, if (paidPaise > 0) WebColors.mint else Color.Transparent),
                contentAlignment = Alignment.Center) {
                Text("$number", Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            }
            if (large) Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                dateCell(Modifier.fillMaxWidth())
                amountCell(Modifier)
            } else Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                dateCell(Modifier.weight(1f))
                amountCell(Modifier.weight(1f))
            }
        }
        if (paidPaise > 0) FlowRow(Modifier.fillMaxWidth().padding(start = 40.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("${Money.format(paidPaise)} paid", Modifier.padding(end = 10.dp), color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
            if (amountPaise != null) Text(if (amountPaise > paidPaise) "${Money.format(amountPaise - paidPaise)} still due" else "Nothing still due",
                color = WebColors.alertText, style = MaterialTheme.typography.titleSmall)
        }
    }
}
