package com.constructioncost.nativeapp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.constructioncost.nativeapp.domain.*
import org.json.JSONArray

/** "40 × ₹420" for a line worked out from quantity and rate. */
internal fun lineNote(line: ExpenseLineInput): String {
    val quantity = line.quantity
    val rate = line.rate
    if (line.mode != "CALCULATED" || quantity == null || rate == null) return "Final amount"
    return workingNote(quantity, line.quantityUnit, rate, line.rateUnit, line.multiplier) ?: "$quantity × ₹$rate"
}

/** The lines of one bill, its charges, and the editor for a line. */
@Composable
internal fun InvoiceLines(vm: LedgerViewModel, projectId: String, draft: EntryDraft, change: (String, String) -> Unit, classes: List<ClassificationInfo>) {
    val paths = remember(classes) { classificationPaths(classes) }
    val text = draft.get("invoiceLines")
    val lines = remember(text) { if (text.isBlank()) emptyList() else LedgerViewModel.readLines(text) }
    var editId by rememberSaveable(draft.id) { mutableStateOf<String?>(null) }
    var adding by rememberSaveable(draft.id) { mutableStateOf(false) }
    var chargesConfirmation by remember(draft.id) { mutableStateOf<Boolean?>(null) }
    val charges = draft.get("invoiceCharges") == "true"
    BillCard(spacing = 0) {
        FlowRow(Modifier.fillMaxWidth().padding(bottom = 12.dp), horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.CenterVertically) {
            Text("Lines", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            Surface(onClick = { adding = true }, modifier = Modifier.heightIn(min = 48.dp), shape = CircleShape, color = WebColors.mint, contentColor = WebColors.ink) {
                Row(Modifier.padding(start = 12.dp, end = 16.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    WebIcon("add", Modifier.size(20.dp), WebColors.ink)
                    Text("Add a line", style = MaterialTheme.typography.labelLarge)
                }
            }
        }
        if (lines.isEmpty()) Text("Add each item on the bill here." +
            if (LedgerViewModel.carriesFirstLine(draft)) " What you have entered so far becomes line 1." else "",
            color = WebColors.muted, style = MaterialTheme.typography.bodyLarge)
        lines.forEachIndexed { index, line ->
            HorizontalDivider(color = WebColors.line)
            Row(Modifier.fillMaxWidth().clickable(onClickLabel = "Edit line") { editId = line.id }.heightIn(min = 64.dp).padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.sizeIn(minWidth = 32.dp, minHeight = 32.dp).background(WebColors.ink, RoundedCornerShape(10.dp)).padding(horizontal = 6.dp),
                    contentAlignment = Alignment.Center) { Text("${index + 1}", color = Color.White, style = MaterialTheme.typography.titleSmall) }
                Column(Modifier.weight(1f)) {
                    Text(line.description, style = MaterialTheme.typography.titleMedium)
                    Text(lineNote(line), color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
                    if (largeText()) Text(Money.format(line.amountPaise), style = MaterialTheme.typography.titleMedium)
                }
                if (!largeText()) Text(Money.format(line.amountPaise), style = MaterialTheme.typography.titleMedium)
                WebIcon("chevron", Modifier.size(18.dp), WebColors.ink)
            }
        }
        if (lines.isNotEmpty()) {
            HorizontalDivider(thickness = 2.dp, color = WebColors.ink)
            SumRow("Lines", Money.format(Money.sum(lines.map { it.amountPaise })), Modifier.padding(vertical = 14.dp))
            HorizontalDivider(color = WebColors.line)
            Toggle("Discount, tax and transport", charges) { enabled ->
                if (draft.get("revision").isNotBlank()) chargesConfirmation = enabled
                else change("invoiceCharges", enabled.toString())
            }
            if (charges) {
                Text("Line amounts are the base. Discount comes off first and tax is on what is left. Transport and other charges are not taxed, and all are shared across the lines.",
                    Modifier.padding(bottom = 10.dp), color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
                ChargesSum(draft, change, runCatching { Money.calculate(LedgerViewModel.invoiceDetails(draft)) }, goods = false,
                    collapsed = false, expand = {}, showError = true)
            }
        }
    }
    chargesConfirmation?.let { enabled -> Confirm("Change invoice charges?", "The final total may change. Line base amounts stay intact; review the total before saving.", {
        change("invoiceCharges", enabled.toString())
    }, { chargesConfirmation = null }) }
    if (editId != null || adding) {
        val original = editId?.let { selected -> lines.firstOrNull { it.id == selected } }
        var description by rememberSaveable(draft.id, editId, adding) { mutableStateOf(original?.description.orEmpty()) }
        var amount by rememberSaveable(draft.id, editId, adding) { mutableStateOf(original?.amountPaise?.let(::filledAmount).orEmpty()) }
        var quantity by rememberSaveable(draft.id, editId, adding) { mutableStateOf(original?.quantity.orEmpty()) }
        var rate by rememberSaveable(draft.id, editId, adding) { mutableStateOf(original?.rate.orEmpty()) }
        var multiplier by rememberSaveable(draft.id, editId, adding) { mutableStateOf(original?.multiplier ?: "1") }
        var quantityUnit by rememberSaveable(draft.id, editId, adding) { mutableStateOf(original?.quantityUnit ?: "unit") }
        var rateUnit by rememberSaveable(draft.id, editId, adding) { mutableStateOf(original?.rateUnit ?: "unit") }
        // With nothing to carry over as line 1, the first line starts with the kind picked for the bill: that row goes once a line exists.
        var nature by rememberSaveable(draft.id, editId, adding) { mutableStateOf(original?.nature
            ?: draft.get("nature").takeIf { lines.isEmpty() && !LedgerViewModel.carriesFirstLine(draft) }.orEmpty()) }
        // A line carried over by an older build holds its charges inside its amount: working it out again would drop them.
        var calculated by rememberSaveable(draft.id, editId, adding) { mutableStateOf(original?.mode == "CALCULATED" && runCatching {
            Money.calculate(original.quantity.orEmpty(), original.rate.orEmpty(), original.multiplier,
                quantityUnit = original.quantityUnit, rateUnit = original.rateUnit).totalPaise
        }.getOrNull() == original.amountPaise) }
        var lineWork by rememberSaveable(draft.id, editId, adding) { mutableStateOf(original?.let { LedgerViewModel.lineClasses(it)["WORK"] }.orEmpty()) }
        var lineCost by rememberSaveable(draft.id, editId, adding) { mutableStateOf(original?.let { LedgerViewModel.lineClasses(it)["COST"] }.orEmpty()) }
        var linePlace by rememberSaveable(draft.id, editId, adding) { mutableStateOf(original?.let { LedgerViewModel.lineClasses(it)["PLACE"] }.orEmpty()) }
        var error by rememberSaveable(draft.id, editId, adding) { mutableStateOf<String?>(null) }
        var multiplierOpen by rememberSaveable(draft.id, editId, adding) { mutableStateOf(false) }
        var picking by rememberSaveable(draft.id, editId, adding) { mutableStateOf("") }
        fun close() { editId = null; adding = false }
        // A bill carried over becomes line 1 when the first line is added, so that new line is line 2.
        val number = if (editId != null) lines.indexOfFirst { it.id == editId } + 1
            else if (lines.isEmpty() && LedgerViewModel.carriesFirstLine(draft)) 2 else lines.size + 1
        fun keep() {
            try {
                require(description.isNotBlank()) { "Enter a line description." }
                val posted = if (calculated) Money.calculate(quantity, rate, multiplier, quantityUnit = quantityUnit, rateUnit = rateUnit).totalPaise else Money.parse(amount)
                if (!calculated) {
                    quantity.takeIf { it.isNotBlank() }?.let { require(Money.decimal(it).signum() > 0) { "Quantity must be greater than zero." } }
                    rate.takeIf { it.isNotBlank() }?.let { Money.parse(it, allowZero = true) }
                }
                val base = original?.copy(description = description, amountPaise = posted,
                    mode = if (calculated) "CALCULATED" else "DIRECT_AMOUNT",
                    quantity = quantity.ifBlank { null }, rate = rate.ifBlank { null },
                    multiplier = multiplier, quantityUnit = quantityUnit, rateUnit = rateUnit, nature = nature)
                    ?: ExpenseLineInput(LedgerViewModel.newLineId(draft), description, posted, if (calculated) "CALCULATED" else "DIRECT_AMOUNT",
                        quantity.ifBlank { null }, rate.ifBlank { null }, multiplier, quantityUnit, rateUnit, nature = nature)
                val selectedClasses = mapOf("WORK" to lineWork, "COST" to lineCost, "PLACE" to linePlace).filterValues { it.isNotBlank() }
                val line = LedgerViewModel.withLineClasses(base, selectedClasses)
                LedgerViewModel.keepInvoiceLine(draft, line, editId).forEach { (key, value) -> change(key, value) }
                close()
            } catch (failure: Exception) { error = failure.message }
        }
        fun remove(line: ExpenseLineInput) {
            val updated = lines.filter { it.id != line.id }
            if (LedgerViewModel.lineClasses(line).isNotEmpty()) change("classesChanged", "true")
            LedgerViewModel.lineClasses(line).keys.forEach { change("changed$it", "true") }
            change("invoiceLines", JSONArray(updated.map { LedgerViewModel.lineJson(it) }).toString())
            if (updated.isNotEmpty()) change("amount", filledAmount(Money.sum(updated.map { it.amountPaise })))
            else { change("invoiceLines", ""); change("invoiceCharges", "false"); change("mode", "DIRECT_AMOUNT") }
            close()
        }
        BillSheet(::close, tapOutsideCloses = false) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Line $number", Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                CloseButton("Close line", ::close)
            }
            LazyColumn(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                item {
                    val preview = runCatching {
                        if (calculated) Money.calculate(quantity, rate, multiplier, quantityUnit = quantityUnit, rateUnit = rateUnit).totalPaise else Money.parse(amount)
                    }.getOrNull()
                    Column {
                        if (preview != null) FittedAmount(preview, 40.sp) else Text("—", fontSize = 40.sp)
                        val working = if (calculated && preview != null) workingNote(quantity, quantityUnit, rate, rateUnit, multiplier) else null
                        val under = listOfNotNull(working, "before discount and tax".takeIf { charges }).joinToString(", ")
                        if (under.isNotEmpty()) Text(under.replaceFirstChar { it.uppercase() }, color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                item { StackingSwitch(listOf("DIRECT_AMOUNT" to "Final amount", "CALCULATED" to "Quantity and rate"),
                    if (calculated) "CALCULATED" else "DIRECT_AMOUNT") { calculated = it == "CALCULATED" } }
                item { Field("What is it?", description, { description = it }) }
                if (!calculated) {
                    item { Field(if (charges) "Line base amount (₹)" else "Line final amount (₹)", amount, { amount = it }, numeric = true, transformation = groupRupees) }
                    item { Text("Quantity and rate are optional reference details. The entered final amount stays authoritative.",
                        color = WebColors.muted, style = MaterialTheme.typography.bodyMedium) }
                }
                item {
                    WithUnit({ BillInput(quantity, { quantity = it }, it, label = if (calculated) "Quantity" else "Quantity (optional)", numeric = true) },
                        { UnitButton("Quantity unit", quantityUnit) { quantityUnit = it } })
                }
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        WithUnit({ BillInput(rate, { rate = it }, it, label = if (calculated) "Rate (₹)" else "Rate (optional, ₹)", numeric = true,
                            transformation = groupRupees) },
                            { UnitButton("Rate unit", rateUnit, "per ") { rateUnit = it } })
                        if (calculated && !unitsConvert(quantityUnit, rateUnit)) ErrorText("Unsupported unit conversion.")
                    }
                }
                if (calculated) item {
                    if (multiplier != "1" || multiplierOpen) BillInput(multiplier, { multiplier = it }, Modifier.fillMaxWidth(), label = "Multiply by", numeric = true)
                    else OutlinePill("Multiply by 1", icon = "edit") { multiplierOpen = true }
                }
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        HorizontalDivider(color = WebColors.line)
                        SmallHeading("For this line only")
                        Box {
                            var choosing by remember { mutableStateOf(false) }
                            ValueChip("Kind of cost", natureLabel(nature)) { choosing = true }
                            DropdownMenu(choosing, { choosing = false }) {
                                costNatureOptions.forEach { key ->
                                    DropdownMenuItem({ Text(natureLabel(key), fontWeight = if (key == nature) FontWeight.Bold else FontWeight.Normal) },
                                        { choosing = false; nature = key }, Modifier.semantics { selected = key == nature })
                                }
                            }
                        }
                        SmallHeading("Same as the bill unless you change it")
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(Triple("COST", "Cost head", lineCost), Triple("WORK", "Stage", lineWork), Triple("PLACE", "Place", linePlace))
                                .forEach { (dimension, name, selected) ->
                                    val value = selected.takeIf { it.isNotBlank() }?.let { paths[it] ?: it }
                                    PickChip(if (value == null) name else "$name: $value", value != null,
                                        Modifier.semantics { contentDescription = "Line ${name.lowercase()}: ${value ?: "as the bill"}" }) { picking = dimension }
                                }
                        }
                        Text("If one line has its own category, every line needs one, or the bill does.",
                            color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                error?.let { message -> item { ErrorText(message) } }
                if (original != null) item { QuietDanger("Remove this line") { remove(original) } }
            }
            FlowRow(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SoftButton("Cancel", Modifier.weight(1f), onClick = ::close)
                Button(::keep, Modifier.weight(1f)) { Text("Keep line") }
            }
        }
        if (picking.isNotEmpty()) {
            val dimension = picking
            val selected = when (dimension) { "WORK" -> lineWork; "COST" -> lineCost; else -> linePlace }
            val (label, kind) = when (dimension) { "WORK" -> "Line stage" to "STAGE"; "COST" -> "Line cost head" to "COST_HEAD"; else -> "Line place" to "PLACE" }
            ClassificationSheet(vm, projectId, label, selected,
                classes.filter { kindDimension(it.kind) == dimension && (!it.archived || it.id == selected) }.map { it.id to paths.getValue(it.id) },
                classes, kind, { picking = "" }, createNote = "Saved to Categories now, even if you discard this line.",
                choose = { id -> when (dimension) { "WORK" -> lineWork = id; "COST" -> lineCost = id; else -> linePlace = id } })
        }
    }
}

/** A field with its unit picker beside it, or under it at very large text. */
@Composable
internal fun WithUnit(field: @Composable (Modifier) -> Unit, unit: @Composable () -> Unit) {
    if (largeText()) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { field(Modifier.fillMaxWidth()); unit() }
    else Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) { field(Modifier.weight(1f)); unit() }
}
