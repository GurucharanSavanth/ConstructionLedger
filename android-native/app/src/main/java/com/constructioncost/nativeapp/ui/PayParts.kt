package com.constructioncost.nativeapp.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.constructioncost.nativeapp.data.local.LedgerRecoveryState
import com.constructioncost.nativeapp.domain.*
import com.constructioncost.nativeapp.platform.UiActions

// The money and site forms (paid someone, plan, contract, work log) and the parts they share.

/** Draft kinds drawn by [PayEntryScreen] instead of the bill form. */
internal val payKinds = setOf("Payment", "Plan", "Contract", "Work log")

internal class PayContext(
    val vm: LedgerViewModel, val state: LedgerUiState, val actions: UiActions, val saved: () -> Unit,
    val project: String, val projects: List<ProjectInfo>, val classes: List<ClassificationInfo>, val vendors: List<VendorInfo>,
    val files: List<AttachmentInfo>, val commitments: List<CommitmentInfo>, val plans: List<InstalmentRow>, val paths: Map<String, String>,
) {
    val draft get() = state.draft
    val editing get() = draft.get("revision").isNotBlank()
    val stale get() = draft.projectId != state.projectId && projects.none { it.id == draft.projectId }
    fun change(key: String, value: String) = vm.field(key, value)
    fun vendorName(id: String?) = vendors.firstOrNull { it.id == id }?.name.orEmpty()
}

@Composable
internal fun PayEntryScreen(vm: LedgerViewModel, actions: UiActions, saved: () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val repo = vm.repository
    val project = state.draft.projectId.ifBlank { state.projectId }
    val projects = remember(repo) { repo.projects }.readLedger(vm) ?: return StartupScreen("Loading saved records")
    val classes = remember(project) { repo.classifications(project) }.readLedger(vm) ?: return StartupScreen("Loading saved records")
    val vendors = remember(project) { repo.vendors(project) }.readLedger(vm) ?: return StartupScreen("Loading saved records")
    val files = remember(project) { repo.attachments(project) }.readLedger(vm) ?: return StartupScreen("Loading saved records")
    val commitments = remember(project) { repo.commitments(project, true) }.readLedger(vm) ?: return StartupScreen("Loading saved records")
    val plans = remember(project) { repo.instalments(project) }.readLedger(vm) ?: return StartupScreen("Loading saved records")
    // Kept between keystrokes: the form is rebuilt on each one.
    val paths = remember(classes) { classificationPaths(classes) }
    val form = PayContext(vm, state, actions, saved, project, projects, classes, vendors, files, commitments, plans, paths)
    // A new entry starts with everything its own: nothing opened for the last one stays open.
    key(state.draft.id) {
        when (state.draft.kind) {
            "Payment" -> PaymentForm(form)
            "Plan" -> PlanForm(form)
            "Contract" -> ContractForm(form)
            else -> WorkLogForm(form)
        }
    }
}

/**
 * Heading, the form itself, and a foot that says what will be saved above the one button that reviews it.
 * On a short or very large-text screen the figures move into the list, so the button never crowds the form out.
 */
@Composable
internal fun PayScaffold(form: PayContext, title: String, figures: List<SaveFigure>, reviewEnabled: Boolean, review: () -> Unit,
    content: LazyListScope.() -> Unit) {
    var discard by remember { mutableStateOf(false) }
    val large = largeText()
    val draft = form.draft
    val saving = form.state.saving
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val figuresInList = large || maxHeight < 520.dp
        Column(Modifier.fillMaxSize()) {
            LazyColumn(Modifier.weight(1f).padding(horizontal = 12.dp).testTag("pay-form"), verticalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(top = 4.dp, bottom = 16.dp)) {
                item(key = "heading") {
                    Column(Modifier.padding(horizontal = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                        if (!form.editing && form.state.recoveryState != LedgerRecoveryState.PREFERENCES_UNAVAILABLE)
                            Text("Kept on this phone as you type", color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                if (draft.projectId != form.state.projectId) item(key = "project") {
                    PayNotice(WebColors.alert) {
                        if (form.projects.any { it.id == draft.projectId }) {
                            Text("This retained draft belongs to a different project. Saving keeps it in its original project.", color = WebColors.alertInk)
                            TextButton({ form.vm.selectProject(draft.projectId) }) { Text("Switch to draft project") }
                        } else {
                            Text("This draft's original project is no longer available. Choose a project and explicitly move or discard the draft before saving.", color = WebColors.alertInk)
                            Button({ form.vm.reassignDraftToCurrentProject() }, enabled = form.state.projectId.isNotBlank()) { Text("Move draft to current project") }
                        }
                    }
                }
                if (form.editing) item(key = "editing") {
                    PayNotice(WebColors.blueSoft) {
                        Text("The saved ${when (draft.kind) { "Plan" -> "plan"; "Contract" -> "contract"; else -> "entry" }} stays as it is until you save.",
                            style = MaterialTheme.typography.titleSmall)
                    }
                }
                content()
                if (figuresInList && figures.isNotEmpty()) item(key = "figures") { PayCard { SaveColumns(figures) } }
                item(key = "discard") {
                    TextButton({ discard = true }, Modifier.heightIn(min = 48.dp), enabled = !saving,
                        colors = ButtonDefaults.textButtonColors(contentColor = WebColors.alertText)) {
                        Text(if (form.editing) "Discard changes" else "Discard entry", style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
            SaveBar {
                form.state.actionError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
                if (!figuresInList && figures.isNotEmpty()) SaveColumns(figures)
                Button(review, Modifier.fillMaxWidth().heightIn(min = 56.dp), enabled = reviewEnabled && !saving && !form.stale) {
                    Text(if (saving) "Saving…" else if (form.editing) "Review changes" else "Review", style = MaterialTheme.typography.titleMedium)
                }
            }
        }
    }
    if (discard) Confirm(if (form.editing) "Discard changes?" else "Discard entry?",
        "This removes unsaved inputs. Saved records stay in your Ledger.", { form.vm.resetDraft() }, { discard = false })
}

/** A white sheet that groups related questions. */
@Composable
internal fun PayCard(modifier: Modifier = Modifier, gap: Int = 16, color: Color = Color.White, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(28.dp), color = color) {
        Column(Modifier.padding(horizontal = 18.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(gap.dp), content = content)
    }
}

@Composable
internal fun PayNotice(color: Color, content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp), color = color) {
        Column(Modifier.padding(horizontal = 18.dp, vertical = 13.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}

/**
 * The amount a person types: large, with its question above and what limits it below. A long amount shrinks to stay
 * whole. Without [change] the app worked it out, so it is not drawn as a field.
 */
@Composable
internal fun PayAmountField(label: String, value: String, hint: String?, warn: Boolean = false, enabled: Boolean = true, inset: Dp = 10.dp,
    change: ((String) -> Unit)?) {
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val base = MaterialTheme.typography.displaySmall.copy(fontSize = 44.sp, lineHeight = 52.sp, fontWeight = FontWeight.Bold, color = WebColors.ink)
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = inset)) {
        val room = with(density) { (maxWidth - 40.dp).toPx() }
        val needed = measurer.measure("₹${groupedAmount(value).ifEmpty { "0" }}", base, softWrap = false).size.width
        val size = if (needed > room && needed > 0) (44f * room / needed).coerceAtLeast(20f).sp else 44.sp
        val line = if (warn) WebColors.alertText else WebColors.blue
        val words: @Composable (@Composable () -> Unit) -> Unit = { input ->
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(label, color = WebColors.muted, style = MaterialTheme.typography.titleSmall)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("₹", style = base.copy(fontSize = size))
                    Spacer(Modifier.width(4.dp))
                    Box(Modifier.weight(1f).heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) { input() }
                }
                if (change != null) HorizontalDivider(thickness = 2.dp, color = line)
                if (hint != null) Text(hint, Modifier.padding(top = 4.dp), color = if (warn) WebColors.alertText else WebColors.muted,
                    style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (change == null) Box(Modifier.semantics(mergeDescendants = true) {}) { words { Text(groupedAmount(value), style = base.copy(fontSize = size)) } }
        else BasicTextField(value, change, Modifier.fillMaxWidth(), enabled = enabled, singleLine = true, textStyle = base.copy(fontSize = size),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Next), visualTransformation = groupRupees,
            cursorBrush = SolidColor(WebColors.blue), decorationBox = { input -> words(input) })
    }
}

/** One record to choose: its mark, what it is, and what is left on it. Chosen is outlined and announced, not only tinted. */
@Composable
internal fun PayPickCard(mark: RecordKind, title: String, detail: String, paise: Long?, paiseNote: String, chosen: Boolean,
    modifier: Modifier = Modifier, click: () -> Unit) {
    Surface(selected = chosen, onClick = click, modifier = modifier.fillMaxWidth().heightIn(min = 64.dp), shape = RoundedCornerShape(20.dp),
        color = if (chosen) WebColors.blueSoft else Color.Transparent, border = if (chosen) BorderStroke(2.dp, WebColors.blue) else null) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            RecordMark(mark, size = 38.dp)
            FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                itemVerticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).widthIn(min = 120.dp)) {
                    Text(title, style = MaterialTheme.typography.titleMedium)
                    if (detail.isNotBlank()) Text(detail, color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
                }
                if (paise != null) Column(horizontalAlignment = Alignment.End) {
                    Text(Money.format(paise), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(paiseNote, color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

@Composable
internal fun PayFindButton(text: String, click: () -> Unit) {
    TextButton(click, Modifier.heightIn(min = 48.dp)) {
        WebIcon("search", Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp))
        Text(text, style = MaterialTheme.typography.titleSmall)
    }
}

/** A question whose answer links this entry to another record. */
@Composable
internal fun PayLinkRow(question: String, answer: String, click: () -> Unit) {
    Surface(onClick = click, modifier = Modifier.fillMaxWidth().heightIn(min = 58.dp), shape = RoundedCornerShape(17.dp), color = WebColors.soft) {
        Row(Modifier.padding(start = 16.dp, end = 12.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f)) {
                Text(question, style = MaterialTheme.typography.titleSmall)
                Text(answer, color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
            }
            WebIcon("chevron", Modifier.size(20.dp), WebColors.muted)
        }
    }
}

/**
 * Who the money goes to, under [label]. The same draft fields and "Use new supplier" step as [SupplierField]; a saved
 * supplier is marked as one.
 */
@Composable
internal fun PaySupplier(form: PayContext, label: String) {
    val draft = form.draft
    val selected = form.vendors.firstOrNull { it.id == draft.get("vendor") }
    val name = draft.get("supplierName", selected?.name.orEmpty())
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Field(label, name, { value ->
            form.change("supplierName", value)
            form.change("vendor", form.vendors.firstOrNull { it.name.equals(value.trim(), true) }?.id.orEmpty())
        }, trailing = { if (selected != null && name.isNotBlank()) PayMarked("Saved") })
        if (name.isNotBlank() && selected == null) {
            form.vendors.filter { it.name.contains(name.trim(), true) }.take(5).forEach { vendor ->
                TextButton({ form.change("vendor", vendor.id); form.change("supplierName", vendor.name) }, Modifier.heightIn(min = 48.dp)) { Text(vendor.name) }
            }
            OutlinedButton({ form.vm.useSupplier(name) }) { Text("Use new supplier: ${name.trim()}") }
        }
    }
}

/** A supplier the linked bill or plan already names: shown, not typed. */
@Composable
internal fun PayFromRecord(label: String, value: String, source: String) {
    Column(Modifier.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        Surface(Modifier.fillMaxWidth().heightIn(min = 52.dp), shape = RoundedCornerShape(16.dp), color = Color.Transparent,
            border = BorderStroke(1.dp, WebColors.fieldBorder)) {
            FlowRow(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                itemVerticalAlignment = Alignment.CenterVertically) {
                Text(value, Modifier.weight(1f).widthIn(min = 120.dp), style = MaterialTheme.typography.bodyLarge)
                PayMarked(source)
            }
        }
    }
}

private const val CHECK = "M5 12.5l4.5 4.5L19 7.5"
private const val BELL = "M5 17.5h14M7 17.5V11a5 5 0 0 1 10 0v6.5M10.5 21h3"

/** A small stroked sign on a 24-unit grid, for the two the icon set does not have. */
@Composable
private fun PaySign(path: String, tint: Color, modifier: Modifier = Modifier.size(20.dp)) {
    val shape = remember(path) { PathParser().parsePathString(path).toPath() }
    Canvas(modifier) {
        scale(size.minDimension / 24f, pivot = Offset.Zero) { drawPath(shape, tint, style = Stroke(2.6f, cap = StrokeCap.Round, join = StrokeJoin.Round)) }
    }
}

@Composable
internal fun PayMarked(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        PaySign(CHECK, WebColors.settled, Modifier.size(18.dp))
        Text(text, color = WebColors.settled, style = MaterialTheme.typography.titleSmall)
    }
}

/** Whether figures agree: a tick on mint, or the reason on peach. Words say it either way. */
@Composable
internal fun PayCheckLine(text: String, agrees: Boolean) {
    Surface(Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = RoundedCornerShape(16.dp), color = if (agrees) WebColors.blueSoft else WebColors.alert) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp).semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (agrees) PaySign(CHECK, WebColors.settled) else Text("!", color = WebColors.alertInk, fontWeight = FontWeight.Bold, fontSize = 18.sp)
            Text(text, color = if (agrees) WebColors.ink else WebColors.alertInk, style = MaterialTheme.typography.titleSmall)
        }
    }
}

/** A switch row with a bell; the whole row turns reminders on and off. */
@Composable
internal fun PayRemindRow(on: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        PaySign(BELL, WebColors.blue, Modifier.size(24.dp))
        Box(Modifier.weight(1f)) { Toggle("Remind me", on, change) }
    }
}

/** What the chosen bill will look like once this is saved. */
@Composable
internal fun PayBillAfter(title: String, after: BillAfter) {
    PayCard(gap = 11) {
        Text(title, color = WebColors.muted, style = MaterialTheme.typography.titleSmall)
        SplitBar(after.settledPaise, after.totalPaise, height = 14.dp)
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("${Money.format(after.settledPaise)} settled", Modifier.padding(end = 10.dp), color = WebColors.settled,
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text("${Money.format(after.unpaidPaise)} unpaid", color = WebColors.alertText, style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold)
        }
    }
}

/** Optional details not filled in yet, one chip each. */
@Composable
internal fun PayAddChips(chips: List<Pair<String, () -> Unit>>) {
    if (chips.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Add only if you need it", color = WebColors.muted, style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            chips.forEach { (label, open) -> AddChip(label, onClick = open) }
        }
    }
}

/** A dialog that lists records to choose from. */
@Composable
internal fun PayPickerDialog(title: String, dismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    AlertDialog(onDismissRequest = dismiss, title = { Text(title) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp), content = content) },
        confirmButton = { TextButton(dismiss) { Text("Close") } })
}

/** Unpaid bills, searched and paged in the database; [owner] leaves only that supplier's and unnamed ones. */
@Composable
internal fun PayBillPicker(vm: LedgerViewModel, project: String, chosen: ExpenseRow?, owner: String?, noneLabel: String?,
    pick: (ExpenseRow?) -> Unit, dismiss: () -> Unit) {
    var query by rememberSaveable(project) { mutableStateOf("") }
    var page by rememberSaveable(project) { mutableIntStateOf(0) }
    val loaded = remember(project, query, page) {
        vm.repository.expenses(project, ExpenseFilter(query = query.trim(), status = "OUTSTANDING"), 76, page * 75)
    }.readLedger(vm)
    val rows = loaded.orEmpty().take(75).filter { it.outstandingPaise > 0 && (owner == null || it.vendorId == null || it.vendorId == owner) }
    PayPickerDialog("Choose an unpaid bill", dismiss) {
        Field("Search unpaid bills", query, { query = it; page = 0 })
        if (loaded == null) Text("Loading unpaid bills")
        LazyColumn(Modifier.weight(1f, fill = false).heightIn(max = 340.dp)) {
            if (noneLabel != null) item(key = "none") { CategoryRow(noneLabel, chosen == null, false) { pick(null); dismiss() } }
            // The chosen bill stays offered while a search or another page hides it.
            val shown = listOfNotNull(chosen?.takeIf { row -> rows.none { it.id == row.id } }) + rows
            items(shown, key = { it.id }) { row ->
                PayPickCard(RecordKind.BILL, row.description, listOf(row.vendorName, shortDate(row.date)).filter { it.isNotBlank() }.joinToString(", "),
                    row.outstandingPaise, "unpaid", row.id == chosen?.id) { pick(row); dismiss() }
            }
            if (loaded != null && rows.isEmpty()) item(key = "empty") { Text("No unpaid bills match here.", Modifier.padding(vertical = 8.dp), color = WebColors.muted) }
        }
        if (page > 0 || loaded.orEmpty().size > 75) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({ page-- }, Modifier.weight(1f), enabled = page > 0) { Text("Previous bills") }
            OutlinedButton({ page++ }, Modifier.weight(1f), enabled = loaded.orEmpty().size > 75) { Text("Next bills") }
        }
    }
}

/** The review step: what saving will record, on a torn slip over a dark ground, with the two ways on below it. */
@Composable
internal fun PaySlipDialog(slip: PaySlip, saving: Boolean, error: String?, back: () -> Unit, save: () -> Unit) {
    val density = LocalDensity.current
    Dialog(onDismissRequest = { if (!saving) back() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        // A dialog is its own window: carry the text size across to it.
        CompositionLocalProvider(LocalDensity provides density) {
            val large = largeText()
            Column(Modifier.fillMaxSize().background(WebColors.ink).safeDrawingPadding().padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        TornSlip(Modifier.testTag("slip")) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(slip.title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                                RecordMark(slip.mark, size = 42.dp)
                            }
                            Text(slip.big, Modifier.padding(top = 6.dp), fontSize = slip.bigSize.sp, lineHeight = (slip.bigSize * 1.15f).sp,
                                fontWeight = FontWeight.Bold)
                            if (slip.sub.isNotBlank()) Text(slip.sub, color = WebColors.muted, style = MaterialTheme.typography.bodyLarge)
                            if (slip.rows.isNotEmpty()) {
                                HorizontalDivider(Modifier.padding(top = 16.dp), thickness = 2.dp, color = WebColors.ink)
                                slip.rows.forEach { SlipRow(it.kind, it.title, it.note, it.paise) }
                            }
                            if (slip.note.isNotBlank()) Text(slip.note, Modifier.padding(top = 14.dp), style = MaterialTheme.typography.titleSmall)
                            Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                                slip.facts.forEach { (label, value) ->
                                    if (large) Column(Modifier.semantics(mergeDescendants = true) {}) {
                                        Text(label, color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
                                        Text(value, style = MaterialTheme.typography.titleSmall)
                                    } else Row(Modifier.semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                        Text(label, Modifier.width(104.dp), color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
                                        Text(value, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                                    }
                                }
                            }
                        }
                    }
                }
                if (error != null) PayNotice(WebColors.alert) { Text(error, color = WebColors.alertInk) }
                Button(save, Modifier.fillMaxWidth().heightIn(min = 56.dp), enabled = !saving, shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(containerColor = WebColors.mint, contentColor = WebColors.ink)) {
                    Text(if (saving) "Saving…" else slip.save, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                }
                TextButton(back, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = !saving,
                    colors = ButtonDefaults.textButtonColors(contentColor = Color.White)) { Text("Back to edit", style = MaterialTheme.typography.titleMedium) }
            }
        }
    }
}

@Composable
internal fun PayDateField(label: String, value: String, change: (String) -> Unit, modifier: Modifier = Modifier, hint: String? = null,
    text: String = longDateWords(value), describe: String = "$label: ${longDateWords(value)}", icon: Boolean = true) {
    val context = LocalContext.current
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (label.isNotBlank()) Text(label, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        Surface(onClick = { pickDate(context, value, change) },
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).semantics { contentDescription = describe },
            shape = RoundedCornerShape(16.dp), color = Color.White, border = BorderStroke(1.dp, WebColors.fieldBorder)) {
            Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                if (icon) WebIcon("calendar", Modifier.size(18.dp))
            }
        }
        if (hint != null) Text(hint, color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
    }
}
