package com.constructioncost.nativeapp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.constructioncost.nativeapp.data.local.LedgerRecoveryState
import com.constructioncost.nativeapp.domain.*
import com.constructioncost.nativeapp.platform.UiActions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONArray
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

private val dimensions = listOf("COST", "WORK", "PLACE")

/** An optional detail of a bill: a filled row once [value] is set, a "+ [chip]" until then. */
private data class Detail(val key: String, val chip: String, val label: String, val value: String?)

/** How many parts a saved bill's cost is split into for [dimension]; a split has no single value in the draft. */
private fun splitCount(draft: EntryDraft, dimension: String): Int = if (draft.get("changed$dimension") == "true") 0 else runCatching {
    val parts = JSONArray(draft.get("originalClasses", "[]"))
    (0 until parts.length()).count { parts.getJSONObject(it).getString("dimension") == dimension }
}.getOrDefault(0)

/**
 * The form for every kind of bill: bought materials, labour, other expense, received bill and editing one.
 * The kind only changes the words; what is saved is the same draft as before.
 */
@Composable
internal fun BillEntry(vm: LedgerViewModel, actions: UiActions, saved: () -> Unit, projects: List<ProjectInfo>,
    classes: List<ClassificationInfo>, vendors: List<VendorInfo>, files: List<AttachmentInfo>,
    commitments: List<CommitmentInfo>, plans: List<InstalmentRow>) {
    val state by vm.state.collectAsStateWithLifecycle()
    val draft = state.draft
    val repo = vm.repository
    val project = draft.projectId.ifBlank { state.projectId }
    val paths = remember(classes) { classificationPaths(classes) }
    val editing = draft.get("revision").isNotBlank()
    val staleProject = draft.projectId != state.projectId && projects.none { it.id == draft.projectId }
    val words = billWords(draft.kind, editing)
    val change: (String, String) -> Unit = { key, value -> vm.field(key, value) }
    // The saved bill, only to say what it was before this edit. Nothing here is written back.
    val before = if (editing) ledgerLookup(vm, "bill", draft.id) { repo.expense(draft.id) }?.value else null
    val row = if (editing) ledgerLookup(vm, "row", draft.id) { repo.expenseRow(draft.id) }?.value else null

    // An other expense asks what kind of cost it was straight away; every other detail waits for its chip.
    var opened by rememberSaveable(draft.id) { mutableStateOf(if (draft.kind == "Other cost" && !editing) "nature" else "") }
    var picking by rememberSaveable(draft.id) { mutableStateOf("") }
    var linesTab by rememberSaveable(draft.id) { mutableStateOf(false) }
    var multiplierOpen by rememberSaveable(draft.id) { mutableStateOf(false) }
    // Open from the start when the bill already has a charge: clearing it to retype must not fold the fields away.
    var allCharges by rememberSaveable(draft.id) {
        mutableStateOf(listOf("discountAmount", "discountPercent", "taxAmount", "taxPercent", "adjustment").any { draft.get(it) !in listOf("", "0") })
    }
    var tried by rememberSaveable(draft.id) { mutableStateOf(false) }
    // A dialog belongs to one draft: a widget button can load another while this screen stays open.
    var switchTo by remember(draft.id) { mutableStateOf("") }
    var discard by remember(draft.id) { mutableStateOf(false) }
    var review by remember(draft.id) { mutableStateOf(false) }
    var reviewing by remember { mutableStateOf(false) }
    var duplicates by remember(draft.id) { mutableStateOf(emptyList<ExpenseRow>()) }
    val scope = rememberCoroutineScope()

    fun isOpen(key: String) = key in opened.split(",")
    fun openDetail(key: String) { if (key in dimensions) picking = key else if (!isOpen(key)) opened = "$opened,$key" }
    fun shut(key: String) { opened = opened.split(",").filter { it != key }.joinToString(",") }

    val invoiceText = draft.get("invoiceLines")
    val legacy = draft.get("originalLines").isNotBlank()
    val hasLines = invoiceText.isNotBlank()
    val lineCount = remember(invoiceText) { if (invoiceText.isBlank()) 0 else LedgerViewModel.readLines(invoiceText).size }
    val mode = draft.get("mode", "DIRECT_AMOUNT")
    // "Invoice lines" with no line yet is only a view; nothing is written until a line is kept.
    val view = when { legacy -> "DIRECT_AMOUNT"; hasLines || linesTab -> "LINES"; mode == "CALCULATED" -> "CALCULATED"; else -> "DIRECT_AMOUNT" }
    val money = billMoney(draft, row?.settledPaise)
    val problem = if (tried) billProblem(draft) else null
    fun errorFor(part: BillPart) = problem?.takeIf { it.part == part }?.message
    val cost = money.costPaise
    val amountError = errorFor(BillPart.AMOUNT)
        ?: "Expense cannot be below settled funds".takeIf { row != null && cost != null && cost < row.settledPaise }
    val selected = draft.get("attachments").split(",").filter { it.isNotBlank() }.toSet()

    fun chooseMode(next: String) {
        when {
            next == "LINES" -> linesTab = true
            next == mode -> linesTab = false
            next == "DIRECT_AMOUNT" || draft.get("amount").isNotBlank() -> switchTo = next
            else -> { change("mode", next); linesTab = false }
        }
    }
    fun applyMode(next: String) {
        if (next == "DIRECT_AMOUNT") runCatching { Money.input(LedgerViewModel.amount(draft)) }.getOrNull()?.let { change("amount", it) }
        change("mode", next)
        linesTab = false
    }
    fun startReview() {
        val failed = billProblem(draft)
        if (failed != null) { tried = true; vm.showError(failed.message); return }
        duplicates = emptyList()
        if (draft.get("invoiceNumber").isNotBlank()) {
            reviewing = true
            scope.launch {
                try {
                    val matches = repo.invoiceDuplicate(project, draft.get("invoiceNumber").trim(), draft.get("vendor").ifBlank { null }, draft.id)
                    if (vm.state.value.draft != draft) vm.showError("Entry changed while checking. Review it again.")
                    else { duplicates = matches; review = true }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) { vm.storageFailure(failure) }
                finally { reviewing = false }
            }
        } else review = true
    }

    fun classValue(dimension: String): String? = draft.get(dimension).takeIf { it.isNotBlank() }?.let { paths[it] ?: it }
        ?: splitCount(draft, dimension).takeIf { it > 1 }?.let { "Split across $it" }
    val planTitle = draft.get("instalment").takeIf { it.isNotBlank() }?.let { id -> plans.firstOrNull { it.id == id }?.title ?: "Linked" }
    val contractTitle = draft.get("commitment").takeIf { it.isNotBlank() }?.let { id -> commitments.firstOrNull { it.id == id }?.title ?: "Linked" }
    val quantityValue = referenceQuantity(draft)
    val byKey = listOfNotNull(
        Detail("receipt", "Receipt", if (selected.size == 1) "Receipt" else "Receipts", selected.size.takeIf { it > 0 }?.let { "$it attached" }),
        Detail("number", "Bill number", "Bill number", draft.get("invoiceNumber").ifBlank { null }),
        Detail("COST", "Cost head", "Cost head", classValue("COST")),
        Detail("WORK", "Stage", "Stage", classValue("WORK")),
        Detail("PLACE", "Place", "Place", classValue("PLACE")),
        Detail("nature", "Kind of cost", "Kind of cost", draft.get("nature").ifBlank { null }?.let(::natureLabel)).takeIf { !hasLines && !legacy },
        Detail("quantity", "Quantity, for reference", "Quantity, for reference", quantityValue).takeIf { mode != "CALCULATED" && !legacy && !hasLines },
        Detail("plan", "Planned payment", "Planned payment", planTitle),
        Detail("contract", "Contract", "Contract", contractTitle),
        Detail("note", "Note", "Note", draft.get("note").ifBlank { null }),
    ).associateBy { it.key }
    val fromBill = if (draft.kind == "Received bill" && !editing) listOf("number", "receipt") else emptyList()
    val order = when (draft.kind) {
        "Labour" -> listOf("contract", "plan", "WORK", "COST", "PLACE", "nature", "receipt", "number", "quantity", "note")
        "Other cost" -> listOf("nature", "receipt", "COST", "WORK", "PLACE", "number", "quantity", "plan", "contract", "note")
        "Received bill" -> listOf("receipt", "number", "COST", "WORK", "PLACE", "nature", "plan", "contract", "quantity", "note")
        else -> listOf("receipt", "number", "COST", "WORK", "PLACE", "nature", "quantity", "plan", "contract", "note")
    }
    val details = order.filter { it !in fromBill }.mapNotNull(byKey::get)

    val figures = buildList {
        add(SaveFigure(MoneyKind.COST, if (cost == null) "Cost —" else "Cost", cost))
        money.paidPaise?.let { if (editing) add(SaveFigure(MoneyKind.CASH, "Paid", it)) else if (it > 0) add(SaveFigure(MoneyKind.CASH, "Cash out", it)) }
        money.unpaidPaise?.let { if (it != 0L) add(SaveFigure(MoneyKind.UNPAID, "Unpaid", it)) }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        // Very large text, or little room above the keyboard: the figures scroll with the form and only the button stays.
        val compact = largeText() || maxHeight < 420.dp
        Column(Modifier.fillMaxSize()) {
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item(key = "head") {
                    Column(Modifier.padding(horizontal = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(words.title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                        if (!editing && state.recoveryState != LedgerRecoveryState.PREFERENCES_UNAVAILABLE)
                            Text("Kept on this phone as you type", color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                if (editing) item(key = "edit-note") {
                    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp), color = WebColors.blueSoft) {
                        Text("The saved bill stays as it is until you save.", Modifier.padding(horizontal = 18.dp, vertical = 13.dp),
                            style = MaterialTheme.typography.titleSmall)
                    }
                }
                if (draft.projectId != state.projectId) item(key = "project") {
                    BillCard(spacing = 8) {
                        if (projects.any { it.id == draft.projectId }) {
                            ErrorText("This retained draft belongs to a different project. Saving keeps it in its original project.")
                            TextButton({ vm.selectProject(draft.projectId) }) { Text("Switch to draft project") }
                        } else {
                            ErrorText("This draft's original project is no longer available. Choose a project and explicitly move or discard the draft before saving.")
                            Button({ vm.reassignDraftToCurrentProject() }, enabled = state.projectId.isNotBlank()) { Text("Move draft to current project") }
                        }
                    }
                }
                item(key = "amount") {
                    if (view == "DIRECT_AMOUNT") TypedAmount(words.amount, draft.get("amount"), { change("amount", it) }, !state.saving, amountError)
                    else WorkedAmount(if (view == "CALCULATED") "Cost, worked out below"
                        else if (lineCount == 0) (if (cost == null) "Cost, from lines" else "Cost so far, as typed") else "Cost, from $lineCount " + if (lineCount == 1) "line" else "lines", cost, amountError)
                }
                if (editing) item(key = "was") {
                    Text(listOfNotNull(draft.get("originalAmount").toLongOrNull()?.let { "Was ${Money.format(it)}." },
                        row?.let { "${Money.format(it.settledPaise)} is already paid." } ?: "Checking what is already paid…").joinToString(" "),
                        Modifier.padding(horizontal = 10.dp), color = WebColors.muted, style = MaterialTheme.typography.bodyLarge)
                }
                if (!legacy) item(key = "mode") {
                    val choices = listOf("DIRECT_AMOUNT" to "Final amount", "CALCULATED" to "Quantity and rate", "LINES" to "Invoice lines")
                    if (hasLines) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        LockedSwitch(choices, view)
                        Text("To use one amount instead, remove the lines first.", Modifier.padding(horizontal = 10.dp),
                            color = WebColors.muted, style = MaterialTheme.typography.bodyLarge)
                        // A draft kept from the earlier form can hold another amount or mode beside its lines.
                        val sum = runCatching { Money.sum(LedgerViewModel.readLines(invoiceText).map { it.amountPaise }) }.getOrNull()
                        if (sum != null && draft.get("invoiceCharges") != "true" &&
                            (mode == "CALCULATED" || runCatching { Money.parse(draft.get("amount")) }.getOrNull() != sum))
                            SoftButton("Use the lines total", Modifier.fillMaxWidth()) { change("amount", Money.input(sum)); change("mode", "DIRECT_AMOUNT") }
                    } else StackingSwitch(choices, view, select = ::chooseMode)
                }
                if (view == "CALCULATED") {
                    item(key = "rate") { QuantityRate(draft, change, before?.calculation?.quantity, multiplierOpen) { multiplierOpen = true } }
                    item(key = "sum") {
                        BillCard {
                            ChargesSum(draft, change, runCatching { LedgerViewModel.calculation(draft) }, goods = true, collapsed = editing && !allCharges,
                                expand = { allCharges = true }, showError = tried || draft.get("quantity").isNotBlank() && draft.get("rate").isNotBlank())
                        }
                    }
                }
                if (view == "LINES") item(key = "lines") { InvoiceLines(vm, project, draft, change, classes) }
                if (legacy) item(key = "legacy") {
                    BillCard {
                        Text("Original invoice lines and calculation evidence are preserved. Use Edit invoice lines to change their amounts; unchanged lines retain their evidence.")
                        SoftButton("Edit invoice lines") { change("invoiceLines", draft.get("originalLines")); change("originalLines", "") }
                    }
                }
                item(key = "main") {
                    BillCard(spacing = 18) {
                        Field(words.what, draft.get("description"), { change("description", it) }, enabled = !state.saving,
                            error = errorFor(BillPart.DESCRIPTION))
                        BillSupplier(vm, draft, vendors, words.who, change, errorFor(BillPart.SUPPLIER) != null)
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            DateChips("When", draft.date, { change("date", it) })
                            errorFor(BillPart.DATE)?.let { ErrorText(it) }
                        }
                        if (!editing) PaidAlready(draft, change, cost, errorFor(BillPart.PAID))
                        val method = draft.get("method")
                        // Also shown when already filled in, so nothing that will be saved is hidden.
                        if (!editing && draft.get("paidStatus") in listOf("Full", "Partial") || method.isNotBlank() || draft.get("reference").isNotBlank()) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                SmallHeading("How? Optional")
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    val methods = listOf("UPI", "Cash", "Bank transfer", "Cheque")
                                    (methods + listOfNotNull(method.takeIf { it.isNotBlank() && it !in methods })).forEach { option ->
                                        PickChip(option, option == method) { change("method", if (option == method) "" else option) }
                                    }
                                }
                            }
                            BillInput(draft.get("reference"), { change("reference", it) }, label = "Reference", placeholder = "Optional")
                        }
                    }
                }
                if (editing && row != null) item(key = "payments") {
                    BillCard(spacing = 11) {
                        SmallHeading("Payments on this bill, not changed here")
                        if (cost != null) SplitBar(row.settledPaise, cost, height = 14.dp)
                        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("${Money.format(row.settledPaise)} paid", Modifier.padding(end = 10.dp), color = WebColors.settled, style = MaterialTheme.typography.titleMedium)
                            money.unpaidPaise?.let { Text("${Money.format(it)} unpaid", color = WebColors.alertText, style = MaterialTheme.typography.titleMedium) }
                        }
                    }
                }
                if (compact) item(key = "figures") { BillCard(spacing = 4) { SaveColumns(figures) } }
                listOf("receipt", "number", "nature", "quantity", "plan", "contract", "note").filter { isOpen(it) && it in byKey }.forEach { key ->
                    item(key = "open-$key") {
                        val close = { shut(key) }
                        when (key) {
                            "receipt" -> ReceiptCard(actions, project, files, selected, { change("attachments", it.joinToString(",")) }, close)
                            "number" -> DetailCard("Bill number", close) {
                                BillInput(draft.get("invoiceNumber"), { change("invoiceNumber", it) }, description = "Bill number", placeholder = "As on the bill")
                            }
                            "nature" -> DetailCard("What kind of cost?", close) {
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    val keys = if (draft.kind == "Other cost") listOf("Equipment Hire", "Transport", "Fee / Approval", "Utility / Connection",
                                        "Professional Service", "Equipment Purchase", "Material", "Labour", "Other", "")
                                        else costNatureOptions.map { it.first }.sortedBy { it.isEmpty() }
                                    keys.forEach { nature -> PickChip(natureLabel(nature), draft.get("nature") == nature) { change("nature", nature) } }
                                }
                            }
                            "quantity" -> DetailCard("Quantity, for reference", close) {
                                BillInput(draft.get("quantity"), { change("quantity", it) }, label = "Quantity", numeric = true)
                                BillInput(draft.get("rate"), { change("rate", it) }, label = "Rate (₹)", numeric = true)
                                Text("The final amount stays the cost.", color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
                            }
                            "plan" -> DetailCard("Planned payment", close) {
                                Choice("Planned payment", draft.get("instalment"), plans.filter { it.id == draft.get("instalment") || !it.cancelled && (draft.get("vendor").isBlank() || it.vendorId == draft.get("vendor")) }
                                    .map { it.id to "${it.title} · ${it.dueDate} · ${if (it.cancelled) "Cancelled" else Money.format(it.outstandingPaise)}" },
                                    { change("instalment", it) }, showLabel = false)
                            }
                            "contract" -> DetailCard("Contract", close) {
                                Choice("Contract", draft.get("commitment"), commitments.filter { !it.archived || it.id == draft.get("commitment") }
                                    .map { it.id to if (it.archived) "${it.title} · Archived" else it.title }, { change("commitment", it) }, showLabel = false)
                            }
                            else -> DetailCard("Note", close) {
                                Field("Note", draft.get("note"), { change("note", it) }, multiline = true, showLabel = false)
                            }
                        }
                    }
                }
                val filled = details.filter { it.value != null && !isOpen(it.key) }
                if (filled.isNotEmpty()) item(key = "filled") {
                    FilledRows(filled.map { detail -> FilledDetail(detail.label, detail.value!!) { openDetail(detail.key) } })
                }
                val fromChips = fromBill.mapNotNull(byKey::get).filter { !isOpen(it.key) }
                if (fromChips.isNotEmpty()) item(key = "from-bill") {
                    ChipGroup("From the bill") {
                        fromChips.forEach { detail ->
                            val value = detail.value
                            if (value == null) AddChip(detail.chip) { openDetail(detail.key) }
                            else ValueChip(detail.label, value) { openDetail(detail.key) }
                        }
                    }
                }
                val empty = details.filter { it.value == null && !isOpen(it.key) }
                if (empty.isNotEmpty()) item(key = "chips") {
                    ChipGroup("Add only if you need it") { empty.forEach { detail -> AddChip(detail.chip) { openDetail(detail.key) } } }
                }
                if (hasLines) item(key = "line-nature") {
                    Text("Kind of cost is set on each line.", Modifier.padding(horizontal = 10.dp), color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
                }
                state.actionError?.let { message -> item(key = "error") { ErrorText(message, Modifier.padding(horizontal = 10.dp)) } }
                item(key = "discard") {
                    QuietDanger(if (editing) "Discard changes" else "Discard entry", enabled = !state.saving) { discard = true }
                }
            }
            SaveBar {
                problem?.let { ErrorText(it.short) }
                if (!compact) {
                    if (cost != null) SplitBar(money.paidPaise ?: 0L, cost, height = 8.dp)
                    SaveColumns(figures)
                }
                Button(::startReview, Modifier.fillMaxWidth(), enabled = !state.saving && !staleProject && !reviewing) {
                    Text(if (state.saving) "Saving…" else if (reviewing) "Checking invoice…" else if (editing) "Review changes" else "Review",
                        fontSize = 17.sp, textAlign = TextAlign.Center)
                }
            }
        }
    }

    if (picking.isNotEmpty()) {
        val dimension = picking
        val (label, kind) = when (dimension) { "WORK" -> "Stage" to "STAGE"; "COST" -> "Cost head" to "COST_HEAD"; else -> "Place" to "PLACE" }
        ClassificationSheet(vm, project, label, draft.get(dimension),
            classes.filter { kindDimension(it.kind) == dimension && (!it.archived || it.id == draft.get(dimension)) }.map { it.id to paths.getValue(it.id) },
            classes, kind, { picking = "" }, createNote = "Saved to Categories now, even if you discard this entry.",
            choose = { change(dimension, it); change("classesChanged", "true") })
    }
    if (switchTo.isNotEmpty()) SwitchAmount(draft, switchTo, { applyMode(switchTo); switchTo = "" }, { switchTo = "" })
    if (discard) Confirm("Discard draft?", "This removes unsaved inputs. Saved ledger records remain available in Activity.", { vm.resetDraft() }, { discard = false })
    if (review) {
        val vendor = vendors.firstOrNull { it.id == draft.get("vendor") }?.name
        val facts = listOfNotNull(
            words.fact to (vendor ?: "Not set"),
            "Date" to billDate(draft.date),
            draft.get("invoiceNumber").takeIf { it.isNotBlank() }?.let { "Bill number" to it },
            (byKey["COST"]?.value ?: "Not set".takeIf { draft.kind == "Labour" })?.let { "Cost head" to it },
            byKey["WORK"]?.value?.let { "Stage" to it },
            byKey["PLACE"]?.value?.let { "Place" to it },
            byKey["nature"]?.value?.let { "Kind of cost" to it },
            byKey["quantity"]?.value?.let { "Quantity" to it },
            byKey["receipt"]?.let { detail -> detail.value?.let { detail.label to it } },
            planTitle?.let { "Planned payment" to it },
            contractTitle?.let { "Contract" to it },
            draft.get("note").takeIf { it.isNotBlank() }?.let { "Note" to it },
        )
        BillSlip(draft, money, row, duplicates, facts, paths, state.saving, state.actionError,
            save = { vm.saveDraft { review = false; saved() } }, back = { review = false })
    }
}

/** The cost as typed: the biggest thing on the form. */
@Composable
private fun TypedAmount(label: String, value: String, change: (String) -> Unit, enabled: Boolean, error: String?) {
    // Already large, so it grows less than body text and a long figure stays on the screen.
    val size = (46f / (LocalDensity.current.fontScale / 1.3f).coerceAtLeast(1f)).sp
    val style = MaterialTheme.typography.headlineSmall.copy(fontSize = size, lineHeight = size * 1.25f, color = WebColors.ink)
    BasicTextField(value, change, Modifier.fillMaxWidth().then(if (error == null) Modifier else Modifier.semantics { error(error) }),
        enabled = enabled, singleLine = true, textStyle = style, cursorBrush = SolidColor(WebColors.blue), visualTransformation = indianGrouping,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Next),
        decorationBox = { input ->
            Column(Modifier.padding(horizontal = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(label, color = WebColors.muted, style = MaterialTheme.typography.titleMedium)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("₹", style = style)
                    Box(Modifier.weight(1f)) {
                        if (value.isEmpty()) Text("0", style = style, color = WebColors.muted)
                        input()
                    }
                }
                HorizontalDivider(thickness = 2.dp, color = if (error == null) WebColors.blue else WebColors.alertText)
                if (error != null) ErrorText(error)
            }
        })
}

/** A cost the app works out, drawn without a field so it does not look like one. */
@Composable
private fun WorkedAmount(label: String, paise: Long?, error: String?) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text(label, color = WebColors.muted, style = MaterialTheme.typography.titleMedium)
            if (paise != null) FittedAmount(paise, 46.sp) else Text("—", fontSize = 46.sp, fontWeight = FontWeight.Bold)
            if (error != null) ErrorText(error)
        }
        Box(Modifier.size(46.dp).background(WebColors.mint, RoundedCornerShape(16.dp)).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
            Text("=", fontSize = 26.sp, fontWeight = FontWeight.Bold)
        }
    }
}

/** The amount switch once a bill has lines: the other ways are shown, but the lines must go first. */
@Composable
private fun LockedSwitch(options: List<Pair<String, String>>, chosen: String) {
    @Composable fun Option(key: String, label: String, modifier: Modifier) {
        val on = key == chosen
        Surface(modifier.heightIn(min = 48.dp).semantics(mergeDescendants = true) { selected = on; if (!on) disabled() },
            shape = if (largeText()) RoundedCornerShape(22.dp) else CircleShape, color = if (on) WebColors.blue else Color.Transparent,
            contentColor = if (on) Color.White else WebColors.muted) {
            Box(Modifier.padding(horizontal = 6.dp, vertical = 10.dp), contentAlignment = Alignment.Center) {
                Text(label, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
            }
        }
    }
    val track = Modifier.fillMaxWidth().background(WebColors.track, RoundedCornerShape(28.dp)).padding(4.dp)
    if (largeText()) Column(track) { options.forEach { (key, label) -> Option(key, label, Modifier.fillMaxWidth()) } }
    else Row(track.height(IntrinsicSize.Min)) { options.forEach { (key, label) -> Option(key, label, Modifier.weight(1f).fillMaxHeight()) } }
}

@Composable
private fun QuantityRate(draft: EntryDraft, change: (String, String) -> Unit, was: String?, multiplierOpen: Boolean, openMultiplier: () -> Unit) {
    val quantity = draft.get("quantity")
    val from = draft.get("quantityUnit", "unit")
    val to = draft.get("rateUnit", "unit")
    val multiplier = draft.get("multiplier", "1")
    val typedMultiplier = multiplier != "1" || multiplierOpen
    BillCard {
        WithUnit({ BillInput(quantity, { change("quantity", it) }, it,
            label = if (was != null && was != quantity) "Quantity, was $was" else "Quantity", numeric = true) },
            { UnitButton("Quantity unit", from) { change("quantityUnit", it) } })
        WithUnit({ BillInput(draft.get("rate"), { change("rate", it) }, it, label = "Rate (₹)", numeric = true) },
            { UnitButton("Rate unit", to, "per ") { change("rateUnit", it) } })
        // On its own line, so the unit button stays level with its box.
        if (!unitsConvert(from, to)) ErrorText("Unsupported unit conversion.")
        if (typedMultiplier) BillInput(multiplier, { change("multiplier", it) }, Modifier.fillMaxWidth(), label = "Multiply by", numeric = true)
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
            Text(unitHint(quantity, from, to).orEmpty(), color = WebColors.muted, style = MaterialTheme.typography.bodyLarge)
            if (!typedMultiplier) OutlinePill("Multiply by 1", icon = "edit", onClick = openMultiplier)
        }
    }
}

/** The supplier by name: saved ones are offered, and a new one can be added. Same draft fields as before. */
@Composable
private fun BillSupplier(vm: LedgerViewModel, draft: EntryDraft, vendors: List<VendorInfo>, label: String,
    change: (String, String) -> Unit, failed: Boolean) {
    val chosen = vendors.firstOrNull { it.id == draft.get("vendor") }
    val name = draft.get("supplierName", chosen?.name.orEmpty())
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // At very large text the mark moves under the box, or it cuts the name.
        val saved = chosen != null && name.isNotBlank()
        val mark: @Composable () -> Unit = { Text("✓ Saved", color = WebColors.settled, style = MaterialTheme.typography.titleSmall) }
        BillInput(name, { value ->
            change("supplierName", value)
            change("vendor", vendors.firstOrNull { it.name.equals(value.trim(), true) }?.id.orEmpty())
        }, label = label, placeholder = "Optional", error = "Pick a saved supplier, or add a new one.".takeIf { failed },
            trailing = mark.takeIf { saved && !largeText() })
        if (saved && largeText()) mark()
        if (name.isNotBlank() && chosen == null) {
            Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(17.dp), color = WebColors.soft, contentColor = WebColors.ink) {
                Column {
                    vendors.filter { it.name.contains(name.trim(), true) }.take(5).forEach { vendor ->
                        SupplierOption("vendors", vendor.name, "Saved supplier") { change("vendor", vendor.id); change("supplierName", vendor.name) }
                        HorizontalDivider(color = WebColors.line)
                    }
                    SupplierOption("add", "Add “${name.trim()}” as a new supplier", "Added to Suppliers now, even if you discard this entry") { vm.useSupplier(name) }
                }
            }
            Text("Pick one, or clear the name to leave it out.", color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun SupplierOption(icon: String, title: String, note: String, pick: () -> Unit) {
    Surface(onClick = pick, modifier = Modifier.fillMaxWidth(), color = Color.Transparent) {
        Row(Modifier.heightIn(min = 62.dp).padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            WebIcon(icon, Modifier.size(24.dp))
            Column {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(note, color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun PaidAlready(draft: EntryDraft, change: (String, String) -> Unit, cost: Long?, error: String?) {
    val status = draft.get("paidStatus", "Unpaid")
    val choices = listOf("Unpaid" to "Not yet", "Partial" to "Part", "Full" to "In full")
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SmallHeading("Paid already?")
        StackingSwitch(choices, status, describe = { key -> "Paid already: ${choices.first { it.first == key }.second}" }) { next ->
            // Picking the same answer again must not wipe a typed part payment.
            if (next != status || next == "Full") {
                change("paidStatus", next)
                change("paid", when (next) { "Full" -> cost?.let(Money::input).orEmpty(); "Unpaid" -> "0"; else -> "" })
            }
        }
        if (status == "Partial") Field("How much was paid?", draft.get("paid"), { change("paid", it) }, numeric = true, error = error)
        else error?.let { ErrorText(it) }
        if (status == "Partial" || status == "Full") Text((if (status == "Full" && cost != null) "${Money.format(cost)} paid. " else "") +
            "Dated ${billDay(draft.date)}, like the bill. Paid on another day? Choose Not yet, then use Paid someone.",
            color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun ChipGroup(title: String, chips: @Composable FlowRowScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SmallHeading(title)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = chips)
    }
}

/** An opened detail. Closing it keeps what was entered, which then shows as a row. */
@Composable
private fun DetailCard(title: String, close: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    BillCard(spacing = 12) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            CloseButton("Close ${title.lowercase().removeSuffix("?")}", close)
        }
        content()
    }
}

/** Attaching keeps the files where they are: a new photo or file lands in Files and is attached from here. */
@Composable
private fun ReceiptCard(actions: UiActions, project: String, files: List<AttachmentInfo>, selected: Set<String>,
    attach: (Set<String>) -> Unit, close: () -> Unit) {
    DetailCard("Receipt", close) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            actions.capturePhoto?.let { capture -> SoftButton("Take photo", icon = "camera") { capture(project) } }
            SoftButton("Choose file", icon = "documents") { actions.importDocument(project) }
        }
        files.filter { it.id in selected }.forEach { file ->
            FileRow(file, "On this bill") {
                // Short words on the buttons; TalkBack still hears which file.
                TextButton({ actions.viewDocument(file) }, Modifier.heightIn(min = 48.dp).semantics { contentDescription = "View ${file.name}" }) { Text("View") }
                TextButton({ attach(selected - file.id) }, Modifier.heightIn(min = 48.dp).semantics { contentDescription = "Unlink ${file.name}" }) { Text("Unlink") }
            }
        }
        val others = files.filter { it.id !in selected }.sortedByDescending { it.createdAt }
        if (others.isNotEmpty()) {
            SmallHeading("In Files, not on this bill yet")
            others.take(3).forEach { file ->
                val added = Instant.ofEpochMilli(file.createdAt).atZone(ZoneId.systemDefault()).toLocalDate()
                FileRow(file, if (added == LocalDate.now()) "Added today" else "Added ${billDate(added.toString())}") {
                    Button({ attach(selected + file.id) }) { Text("Attach") }
                }
            }
            if (others.size > 3) Choice("Attach document", "", others.map { it.id to it.name }, { if (it.isNotBlank()) attach(selected + it) },
                allowNone = false, emptyLabel = "Choose from all files")
        }
    }
}

@Composable
private fun FileRow(file: AttachmentInfo, note: String, buttons: @Composable FlowRowScope.() -> Unit) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        itemVerticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).widthIn(min = 160.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            WebIcon("documents", tint = WebColors.ink)
            Column {
                Text(file.name, style = MaterialTheme.typography.titleMedium)
                Text(note, color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
            }
        }
        buttons()
    }
}

/** Changing how the amount is entered, said in terms of what stays and what is no longer saved. */
@Composable
private fun SwitchAmount(draft: EntryDraft, next: String, confirm: () -> Unit, keep: () -> Unit) {
    val toFinal = next == "DIRECT_AMOUNT"
    val amount = runCatching { LedgerViewModel.calculation(draft).totalPaise }.getOrNull()?.takeIf { toFinal }
        ?: runCatching { Money.parse(draft.get("amount")) }.getOrNull()
    fun rupees(text: String) = runCatching { Money.format(Money.parse(text, allowZero = true)) }.getOrDefault("₹$text")
    fun typed(key: String) = draft.get(key).takeIf { it.isNotBlank() && it != "0" }
    val reference = listOfNotNull(typed("quantity")?.let { "$it ${unitName(draft.get("quantityUnit", "unit"))}" },
        typed("rate")?.let { "at ${rupees(it)} per ${unitName(draft.get("rateUnit", "unit"))}" }).joinToString(" ")
    val dropped = listOfNotNull(typed("discountAmount")?.let { "discount ${rupees(it)}" }, typed("discountPercent")?.let { "discount $it%" },
        typed("taxAmount")?.let { "tax ${rupees(it)}" }, typed("taxPercent")?.let { "tax $it%" },
        typed("transport")?.let { "transport ${rupees(it)}" }, typed("adjustment")?.let { "other charge ${rupees(it)}" }).joinToString(", ")
    BillSheet(keep) {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(if (toFinal) "Change to a final amount?" else "Work it out from quantity and rate?", Modifier.semantics { heading() },
                style = MaterialTheme.typography.headlineSmall)
            if (amount != null) FittedAmount(amount, 42.sp)
            Text(if (toFinal) "This stays as the cost. You can then type over it." else "The cost will come from quantity and rate instead of the amount you typed.",
                color = WebColors.muted, style = MaterialTheme.typography.bodyLarge)
            if (toFinal && reference.isNotEmpty()) SwitchNote("✓ Kept for reference", "$reference. It no longer changes the cost.")
            if (toFinal && dropped.isNotEmpty()) SwitchNote("✕ Not saved with the bill",
                "${dropped.replaceFirstChar { it.uppercase() }}. They come back if you switch back before saving.")
            if (!toFinal) SwitchNote("✓ Nothing is lost", "The amount you typed stays in this entry.")
        }
        Column(Modifier.padding(top = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(confirm, Modifier.fillMaxWidth()) { Text(if (toFinal) "Use a final amount" else "Use quantity and rate") }
            SoftButton(if (toFinal) "Keep quantity and rate" else "Keep the final amount", Modifier.fillMaxWidth(), onClick = keep)
        }
    }
}

@Composable
private fun SwitchNote(title: String, note: String) {
    Column(Modifier.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        HorizontalDivider(Modifier.padding(bottom = 10.dp), color = WebColors.line)
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Text(note, color = WebColors.muted, style = MaterialTheme.typography.bodyLarge)
    }
}
