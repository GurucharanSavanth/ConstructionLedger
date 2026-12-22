package com.constructioncost.nativeapp.ui

// Licensing intent: GPL-3.0-only; distribution notices and third-party review remain pending.

import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.toggleable
import android.app.NotificationManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import java.time.format.DateTimeFormatter
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.constructioncost.nativeapp.domain.*
import com.constructioncost.nativeapp.platform.UiActions
import com.constructioncost.nativeapp.platform.CatalogSeeder
import com.constructioncost.nativeapp.platform.files.AttachmentStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.YearMonth


/** A day's records without cancelled plans. An ID is unique only within its own type, so a bill or payment can share one. */
internal fun calendarEvents(events: List<ActivityRow>, plans: List<InstalmentRow>): List<ActivityRow> {
    val cancelled = plans.filter { it.cancelled }.mapTo(HashSet()) { it.id }
    return events.filter { it.type in setOf("EXPENSE","PAYMENT","REVERSAL","REFUND","INSTALMENT","NOTE","COMMITMENT","ATTACHMENT") &&
        !(it.type == "INSTALMENT" && it.id in cancelled) }
}

@Composable
internal fun CalendarScreen(vm: LedgerViewModel, add: () -> Unit, detail: (String, String) -> Unit, header: @Composable () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val project = state.projectId
    val today = rememberLedgerDate().today
    var selected by rememberSaveable(project) { mutableStateOf(LocalDate.now().toString()) }
    var displayMonth by rememberSaveable(project) { mutableStateOf(YearMonth.now().toString()) }
    var pageIndex by rememberSaveable(project, selected) { mutableIntStateOf(0) }
    val month = YearMonth.parse(displayMonth)
    val monthStart = month.atDay(1).toString()
    val monthEnd = month.atEndOfMonth().toString()
    val dayCounts = remember(project,monthStart,monthEnd) {vm.repository.calendarDayCounts(project,monthStart,monthEnd)}.readLedger(vm)
    val loadedEvents = remember(project,selected,pageIndex) {vm.repository.activity(project,76,pageIndex*75,fromDate=selected,toDate=selected)}.readLedger(vm)
    val plans = remember(project) {vm.repository.instalments(project)}.readLedger(vm)
    val revision = remember(vm.repository) { vm.repository.journalRevision() }.readLedger(vm)
    val events = loadedEvents.orEmpty()
    val shown = calendarEvents(events.take(75), plans.orEmpty())
    val billIds = shown.filter { it.type == "EXPENSE" }.map { it.id }
    val bills = ledgerLookup(vm, billIds, revision) { billIds.associateWith { vm.repository.expenseRow(it) } }?.value.orEmpty()
    if (dayCounts == null || plans == null) {
        LazyColumn(Modifier.fillMaxSize()) { item { header() }; item { Text("Loading saved records", Modifier.padding(22.dp), color = WebColors.muted) } }
        return
    }
    val counts = dayCounts.associate{it.date to it.eventCount}
    // What is still to be paid on each day.
    val planned = remember(plans) { openPlans(plans).groupBy { it.dueDate }.mapValues { (_, due) -> Money.sum(due.map { it.outstandingPaise }) } }
    val leading = month.atDay(1).dayOfWeek.value-1
    val weeks = (leading+month.lengthOfMonth()+6)/7
    LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(bottom=24.dp)) {
        item { header() }
        item { Surface(Modifier.fillMaxWidth().padding(horizontal=12.dp, vertical=6.dp), shape=RoundedCornerShape(30.dp), color=Color.White) { Column(Modifier.padding(horizontal=12.dp, vertical=14.dp), verticalArrangement=Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically) {
                IconButton({displayMonth=month.minusMonths(1).toString()}) {WebIcon("chevron",Modifier.rotate(180f).semantics{contentDescription="Previous month"},WebColors.ink)}
                Text(month.format(DateTimeFormatter.ofPattern("MMMM yyyy")),Modifier.weight(1f),style=MaterialTheme.typography.titleLarge,textAlign=TextAlign.Center)
                IconButton({displayMonth=month.plusMonths(1).toString()}) {WebIcon("chevron",Modifier.semantics{contentDescription="Next month"},WebColors.ink)}
            }
            Row(Modifier.fillMaxWidth()) {listOf("Mon","Tue","Wed","Thu","Fri","Sat","Sun").forEach {Text(it,Modifier.weight(1f),color=WebColors.muted,style=MaterialTheme.typography.labelSmall,textAlign=TextAlign.Center)}}
            Column(verticalArrangement=Arrangement.spacedBy(2.dp)) {
                repeat(weeks) {week-> Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min),horizontalArrangement=Arrangement.spacedBy(2.dp)) {
                    repeat(7) {weekday->
                        val number=week*7+weekday-leading+1
                        if(number in 1..month.lengthOfMonth()) {
                            val date=month.atDay(number).toString()
                            val due=planned[date]
                            val late=due!=null && epochDay(date)<today.toEpochDay()
                            val on=selected==date
                            // A day with money still to pay is pencilled in, and says how much.
                            val pencil=if(due==null || on) Modifier else Modifier.dashed(if(late) WebColors.alertText else WebColors.ink,16.dp,if(late) WebColors.alert else Color.Transparent)
                            Surface(onClick={selected=date},modifier=Modifier.weight(1f).heightIn(min=58.dp).fillMaxHeight().then(pencil).semantics(mergeDescendants=true){
                                contentDescription="$date${counts[date]?.let { ", $it events" } ?: ", no events"}${due?.let { ", ${Money.format(it)} ${if(late) "overdue" else "planned"}" }.orEmpty()}${if(on) ", selected" else ""}"
                            },shape=RoundedCornerShape(16.dp),color=if(on) WebColors.blue else Color.Transparent,
                                contentColor=if(on) Color.White else if(late) WebColors.alertInk else WebColors.ink) {
                                Column(Modifier.padding(vertical=8.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center) {
                                    Text(number.toString(),style=MaterialTheme.typography.titleMedium)
                                    // The inherited line height is fixed in sp; left in, no size fits at larger text and the smallest is drawn.
                                    if(due!=null) Text(compactRupees(due),Modifier.heightIn(min=with(LocalDensity.current) { 17.sp.toDp() }).semantics { hideFromAccessibility() },fontWeight=FontWeight.Bold,maxLines=1,softWrap=false,lineHeight=1.25.em,
                                        autoSize=TextAutoSize.StepBased(minFontSize=with(LocalDensity.current) { 8.dp.toSp() },maxFontSize=13.sp))
                                    else if(counts[date]!=null) Box(Modifier.padding(top=2.dp).size(6.dp).background(if(on) WebColors.mint else WebColors.settled,CircleShape))
                                }
                            }
                        } else Spacer(Modifier.weight(1f).height(58.dp))
                    }
                }}
            }
        } } }
        item {
            val day=LocalDate.parse(selected)
            FlowRow(Modifier.fillMaxWidth().padding(start=24.dp,end=12.dp,top=10.dp,bottom=10.dp),horizontalArrangement=Arrangement.SpaceBetween,itemVerticalAlignment=Alignment.CenterVertically) {
                Text(if(day==today) "Today, ${day.format(DateTimeFormatter.ofPattern("d MMMM"))}" else day.format(DateTimeFormatter.ofPattern("d MMMM yyyy")),
                    Modifier.padding(end=10.dp).semantics { heading() },style=MaterialTheme.typography.titleLarge)
                OutlinedButton({vm.openNewEntry("Plan", selected, add)}) {Text("Plan on this day")}
            }
        }
        if (loadedEvents == null) item { Text("Loading records",Modifier.padding(horizontal=24.dp),color=WebColors.muted) }
        else if (shown.isEmpty()) item { EmptyPanel("No records for this date.","") }
        itemsIndexed(shown, key = { _, row -> "day-${row.type}-${row.id}" }) { index, row ->
            val says = when (row.type) { "INSTALMENT" -> if (row.amountPaise == 0L) "Completed instalment" else "Scheduled, not paid"
                "COMMITMENT" -> "Contract agreed"; else -> eventLabel(row.type) }
            val file: (@Composable () -> Unit)? = if (row.type == "ATTACHMENT") { { FileLead() } } else null
            EnteredLine(row, bills[row.id], null, today, Modifier.cardRow(index == 0, index == shown.lastIndex), divider = index > 0, says = says, lead = file) {
                detail(row.id,if(row.type=="ATTACHMENT") "DOCUMENT" else row.type)
            }
        }
        if (pageIndex > 0 || events.size > 75) item {
            Row(Modifier.padding(horizontal=12.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                TextButton({pageIndex--},enabled=pageIndex>0) {Text("Previous records")}
                TextButton({pageIndex++},enabled=events.size>75) {Text("Next records")}
            }
        }
    }
}

/** The lead of a file's line when there is no picture to show. */
@Composable
internal fun FileLead() {
    Box(Modifier.size(44.dp).background(WebColors.blueSoft, RoundedCornerShape(13.dp)), contentAlignment = Alignment.Center) { WebIcon("documents") }
}


internal data class InsightComparison(
    val ranked: List<InsightRow>,
    val totalPaise: Long,
    val unclassifiedPaise: Long,
    val coveredPaise: Long,
    val otherPaise: Long
) {
    val other: List<InsightRow> get() = ranked.drop(5)
}

internal fun insightComparison(rows: List<InsightRow>): InsightComparison {
    val ranked = rows.filter { it.amountPaise > 0 }
        .sortedWith(compareByDescending<InsightRow> { it.amountPaise }.thenBy { it.name })
    val total = Money.sum(ranked.map { it.amountPaise })
    val unclassified = ranked.firstOrNull { it.id == null }?.amountPaise ?: 0L
    return InsightComparison(ranked, total, unclassified, Math.subtractExact(total, unclassified),
        Money.sum(ranked.drop(5).map { it.amountPaise }))
}

internal fun insightSharePercent(amountPaise: Long, totalPaise: Long): String =
    if (totalPaise <= 0) "0" else BigDecimal.valueOf(amountPaise)
        .multiply(BigDecimal.valueOf(100)).divide(BigDecimal.valueOf(totalPaise), 1, RoundingMode.HALF_UP)
        .stripTrailingZeros().toPlainString()

internal fun advanceBalances(payments: List<PaymentRow>): Map<String, Long> {
    val returned = mutableMapOf<String, Long>()
    payments.forEach { payment ->
        payment.originalPaymentId?.let { original ->
            returned[original] = Math.addExact(returned[original] ?: 0L,
                Math.subtractExact(payment.amountPaise, payment.allocatedPaise))
        }
    }
    return payments.filter { it.kind == "PAYMENT" }.associate { payment ->
        payment.id to Math.subtractExact(Math.subtractExact(payment.amountPaise, payment.allocatedPaise), returned[payment.id] ?: 0L)
    }
}


/**
 * Applying an advance to a bill. A set [amountPaise] means a supplier's Apply opened it: only that supplier's advances
 * ([supplier] null is no supplier named) are offered, with the amount that button showed.
 */
@Composable
internal fun PaymentsScreen(vm: LedgerViewModel, supplier: String? = null, amountPaise: Long? = null) {
    val state by vm.state.collectAsStateWithLifecycle()
    val project = state.projectId
    val payments = remember(project) { vm.repository.payments(project) }.readLedger(vm) ?: return StartupScreen("Loading saved records")
    val balances = remember(payments) { advanceBalances(payments) }
    fun available(payment: PaymentRow): Long = balances[payment.id] ?: 0L
    val advances = payments.filter { it.kind == "PAYMENT" && available(it) > 0 && (amountPaise == null || it.vendorId == supplier) }
    // The most one advance can cover; the total on a supplier's button can be more than any single advance holds.
    fun prefill(id: String, whole: Long) = Money.input(minOf(whole, balances[id] ?: whole))
    var expenseQuery by rememberSaveable(project) { mutableStateOf("") }
    var expensePage by rememberSaveable(project) { mutableIntStateOf(0) }
    val loadedExpenses = remember(project, expenseQuery, expensePage) {
        vm.repository.expenses(project, ExpenseFilter(query = expenseQuery.trim(), status = "OUTSTANDING"), 76, expensePage * 75)
    }.readLedger(vm)
    val expenses = loadedExpenses.orEmpty()
    // A supplier's lone advance is already chosen.
    var source by rememberSaveable(project) { mutableStateOf(if (amountPaise == null) "" else advances.singleOrNull()?.id.orEmpty()) }
    var target by rememberSaveable(project) { mutableStateOf("") }
    var targetLabel by rememberSaveable(project) { mutableStateOf("") }
    var amount by rememberSaveable(project) { mutableStateOf(amountPaise?.let { prefill(source, it) }.orEmpty()) }
    // Survives process death so a retried "Apply advance" replays instead of posting a second allocation.
    var advanceKey by rememberSaveable(project) { mutableStateOf(newId()) }
    val selected = payments.firstOrNull { it.id == source }
    val available = selected?.let(::available) ?: 0
    LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { PageHeading("Apply an advance", "Use existing advance on a bill") }
        item { Section("Apply an advance", expandedInitially=true) {
            Text("This applies existing cash to a cost. It does not post another payment.")
            Choice("Payment with available advance", source, advances
                .map { it.id to "${it.date} · ${it.vendorName} · ${Money.format(available(it))} available" },
                { source = it; target = ""; targetLabel = ""; expensePage = 0; if (amountPaise != null) amount = prefill(it, amountPaise) })
            Field("Search unpaid expenses", expenseQuery, { expenseQuery = it; expensePage = 0 })
            if (loadedExpenses == null) Text("Loading unpaid expenses")
            // Before a source is chosen, a supplier's Apply already limits the bills to that supplier's and unnamed ones.
            val owner = if (selected != null) selected.vendorId else if (amountPaise != null) supplier else null
            val options = expenses.take(75).filter { owner == null || it.vendorId == null || owner == it.vendorId }
                .map { it.id to "${it.description} · ${Money.format(it.outstandingPaise)} due" }
            val retained = target.takeIf { it.isNotBlank() && options.none { option -> option.first == it } }?.let { it to targetLabel }
            val choices = listOfNotNull(retained) + options
            Choice("Unpaid cost", target, choices, { target = it; targetLabel = choices.firstOrNull { option -> option.first == it }?.second.orEmpty() })
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ expensePage-- }, Modifier.weight(1f), enabled = expensePage > 0) { Text("Previous expenses") }
                OutlinedButton({ expensePage++ }, Modifier.weight(1f), enabled = expenses.size > 75) { Text("Next expenses") }
            }
            Field("Amount to apply (₹)", amount, { amount = it }, numeric = true)
            Button({
                vm.command("Advance applied") {
                    val paise = Money.parse(amount)
                    require(source.isNotBlank() && target.isNotBlank() && paise <= available) { "Choose a payment, expense and amount within the available advance." }
                    vm.repository.allocateAdvance(source, target, paise, advanceKey)
                    source = ""; target = ""; targetLabel = ""; amount = ""; advanceKey = newId()
                }
            }, enabled = !state.saving && loadedExpenses != null) { Text("Apply advance") }
        } }
    }
}

@Composable
internal fun DocumentsScreen(vm: LedgerViewModel, actions: UiActions, detail: (String, String) -> Unit, backup: (() -> Unit)? = null) {
    val state by vm.state.collectAsStateWithLifecycle()
    val project = state.projectId
    val documents = remember(project) { vm.repository.attachments(project) }.readLedger(vm) ?: return StartupScreen("Loading saved records")
    var query by rememberSaveable(project) { mutableStateOf("") }
    var categoryFilter by rememberSaveable(project) { mutableStateOf("<all>") }
    val categories = (com.constructioncost.nativeapp.platform.files.DocumentPolicy.categories + documents.map { it.category }).distinct().sorted()
    var adding by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val store = remember(context, vm.repository) { AttachmentStore(context, vm.repository) }
    val matching = remember(documents, query, categoryFilter) { documents.filter { file ->
        (categoryFilter == "<all>" || file.category == categoryFilter) &&
            listOf(file.name, file.mimeType, file.category, file.status, file.revisionLabel, file.work, file.place, file.notes)
                .any { it.contains(query.trim(), ignoreCase = true) }
    } }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), contentPadding = PaddingValues(vertical = 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item { PageHeading("Project Files", "Drawings, bills, photos and agreements.") }
        item { @OptIn(ExperimentalLayoutApi::class) FlowRow(horizontalArrangement = Arrangement.spacedBy(9.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            backup?.let { OutlinedButton(it) { Text("Backup & Restore") } }
            Button({ adding = true }) { Text("+ Add files") }
            actions.manageCapturedPhotos?.let { review -> OutlinedButton({ review(project) }) { Text("Kept camera photos") } }
        } }
        item { Field("Find drawings, bills or suppliers...", query, { query = it },showLabel=false) }
        item { Choice("Document category", categoryFilter,
            listOf("<all>" to "All files") + categories.map { it to it.ifBlank { "Unclassified" } },
            { categoryFilter = it }, allowNone = false,modifier=Modifier.fillMaxWidth(.5f),showLabel=false) }
        item { Column(Modifier.padding(horizontal = 8.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Text("Saved documents", style = MaterialTheme.typography.titleLarge); Text("${matching.size} of ${documents.size}", color = WebColors.muted) }
            if (matching.isEmpty()) EmptyPanel("No files found", "Add drawings, photos, receipts, CAD files or documents of any format.")
        } }
        items(matching, key = { it.id }, contentType = { "file" }) { file -> Box(Modifier.background(androidx.compose.ui.graphics.Color.White, androidx.compose.foundation.shape.RoundedCornerShape(24.dp)).padding(horizontal = 14.dp)) { WebListRow(file.name,
            (listOf(file.category, file.revisionLabel, file.status).filter { it.isNotBlank() } +
                listOf(java.time.Instant.ofEpochMilli(file.createdAt).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString(), "${android.text.format.Formatter.formatShortFileSize(LocalContext.current, file.size)}")).joinToString(" · "), divider = false, leading = {
                Box(Modifier.size(56.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(18.dp)).background(WebColors.blueSoft), contentAlignment = Alignment.Center) {
                    val icon: @Composable () -> Unit = { WebIcon("documents", Modifier.size(26.dp)) }
                    if (file.mimeType.startsWith("image/")) com.constructioncost.nativeapp.platform.files.AttachmentThumbnail(file, store, 56.dp, description = null, fallback = icon) else icon()
                }
            }) { detail(file.id, "DOCUMENT") } } }
        item { Text("Originals stay private on this device, in any format. Export an encrypted backup regularly and keep it somewhere else.",
            Modifier.padding(horizontal = 8.dp), color = WebColors.muted, style = MaterialTheme.typography.bodyMedium) }
    }
    if (adding) DocumentImportDialog(vm, actions, { adding = false })
}

@Composable
internal fun ProjectsScreen(vm: LedgerViewModel, actions: UiActions, addNew: Boolean = false) {
    val context = LocalContext.current.applicationContext
    val state by vm.state.collectAsStateWithLifecycle()
    val projects = remember(vm.repository) { vm.repository.projects }.readLedger(vm) ?: return StartupScreen("Loading saved records")
    var id by rememberSaveable { mutableStateOf("") }
    var name by rememberSaveable { mutableStateOf("") }
    var budget by rememberSaveable { mutableStateOf("") }
    var archived by rememberSaveable { mutableStateOf(false) }
    var expectedRevision by rememberSaveable { mutableLongStateOf(0L) }
    var newProjectId by rememberSaveable { mutableStateOf(newId()) }
    var search by rememberSaveable { mutableStateOf("") }
    var deleteCandidate by remember { mutableStateOf<ProjectDeletionSummary?>(null) }
    var deleteConfirmation by rememberSaveable { mutableStateOf("") }
    var deleteLoading by remember { mutableStateOf(false) }
    var deleteError by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    fun askDelete(project: ProjectInfo) {
        deleteLoading = true; deleteError = null
        scope.launch {
            try {
                deleteCandidate = AttachmentStore(context, vm.repository).projectDeletionSummary(project.id)
                deleteConfirmation = ""
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (failure: Exception) { deleteError = failure.message ?: "Cannot verify project contents" }
            finally { deleteLoading = false }
        }
    }
    val visible = projects.filter { "${it.name} ${it.id}".contains(search.trim(), ignoreCase = true) }
    LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { Title("Projects") }
        item { if (!state.hasActiveProject) WebCard(color = WebColors.blueSoft) {
            Text("Start your project", style = MaterialTheme.typography.titleLarge)
            Text(CREATE_PROJECT_MESSAGE, color = WebColors.muted)
            Text(if (projects.isEmpty()) "Give it a name to begin. You can add a budget now or later." else "Select an active project or create a new one.", color = WebColors.muted)
        } }
        // Keyed, so that asking for a new project opens the form even when this screen is already showing.
        item { key(addNew) { Section(if (id.isBlank()) "Add project" else "Edit project", expandedInitially = projects.isEmpty() || addNew) {
            Field("Project name", name, { name = it })
            Field("Budget (₹, optional)", budget, { budget = it }, numeric = true)
            Toggle("Archived project", archived, { archived = it })
            Button({
                val editing = id.isNotBlank()
                val projectId = id.ifBlank { newProjectId }
                val projectName = name.trim()
                val projectBudget = budget
                val projectArchived = archived
                val revision = if (editing) expectedRevision else 0L
                vm.command("Project saved") {
                vm.repository.saveProject(ProjectInfo(projectId, projectName, projectBudget.takeIf { it.isNotBlank() }?.let { Money.parse(it, true) }, revision, projectArchived), requireExisting = editing)
                CatalogSeeder(context, vm.repository).seed(projectId)
                if (!projectArchived) {
                    vm.state.first { state -> state.projects.any { it.id == projectId && !it.archived } }
                    vm.selectProject(projectId)
                }
                id = ""; name = ""; budget = ""; archived = false; newProjectId = newId()
            } }, enabled = !state.saving) { Text(if (projects.isEmpty()) "Create Project" else "Save project") }
            if (id.isNotBlank()) TextButton({ id = ""; name = ""; budget = ""; archived = false }, enabled = !state.saving) { Text("Cancel edit") }
        } } }
        if (projects.isNotEmpty()) item { Field("Search projects", search, { search = it }) }
        items(visible, key = { it.id }) { project ->
            RecordCard(project.name, "${if (project.id == state.projectId) "Selected" else if (project.archived) "Archived" else "Tap to select"} · ID ${project.id.take(8)}",
                project.budgetPaise?.let(Money::format)) { if (!project.archived) vm.selectProject(project.id) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton({ id = project.id; name = project.name; budget = project.budgetPaise?.let(Money::input).orEmpty(); archived = project.archived; expectedRevision = project.revision }, enabled = !state.saving) { Text("Edit") }
                TextButton({ askDelete(project) }, enabled = !deleteLoading && !state.saving) { Text("Delete") }
            }
        }
    }
    deleteCandidate?.let { project ->
        Dialog(onDismissRequest = { deleteCandidate = null }) {
            Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surface) {
                Column(Modifier.fillMaxWidth().padding(22.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Delete project permanently?", style = MaterialTheme.typography.titleLarge)
                    Text("This permanently deletes ${project.projectName}, its records and original attachments. This cannot be undone.", color = MaterialTheme.colorScheme.error)
                    Text("Records: ${project.recordCount}\nAttachments: ${project.attachmentCount}\nAttachment bytes: ${project.attachmentBytes}")
                    Text("Type Yes to confirm deletion")
                    Field("Confirmation", deleteConfirmation, { deleteConfirmation = it })
                    Button({ actions.exportProject(project.projectId); deleteCandidate = null }, Modifier.fillMaxWidth()) { Text("Export Project as Excel") }
                    Button({ actions.deleteProject(project.projectId); deleteCandidate = null }, Modifier.fillMaxWidth(), enabled = deleteConfirmation.trim() == "Yes" && !state.saving) { Text("Delete Permanently") }
                    TextButton({ deleteCandidate = null }, Modifier.fillMaxWidth()) { Text("Cancel") }
                }
            }
        }
    }
    if (deleteLoading) AlertDialog(onDismissRequest = {}, title = { Text("Verifying project") }, text = { LinearProgressIndicator() }, confirmButton = {})
    deleteError?.let { error -> AlertDialog(onDismissRequest = { deleteError = null }, title = { Text("Project contents could not be verified") }, text = { Text(error) }, confirmButton = { TextButton({ deleteError = null }) { Text("OK") } }) }
}

@Composable
internal fun CategoriesScreen(vm: LedgerViewModel, close: (() -> Unit)? = null) {
    val state by vm.state.collectAsStateWithLifecycle()
    val project = state.projectId
    val classes = remember(project) { vm.repository.classifications(project) }.readLedger(vm) ?: return StartupScreen("Loading saved records")
    val paths = remember(classes) { classificationPaths(classes) }
    val childCounts = remember(classes) { classes.groupingBy { it.parentId }.eachCount() }
    var catalogMode by rememberSaveable(project) { mutableStateOf("COST") }
    var catalogSearch by rememberSaveable(project) { mutableStateOf("") }
    var searchOpen by rememberSaveable(project) { mutableStateOf(false) }
    var editorOpen by rememberSaveable(project) { mutableStateOf(false) }
    var editing by rememberSaveable(project) { mutableStateOf("") }
    var name by rememberSaveable(project) { mutableStateOf("") }
    var kind by rememberSaveable(project) { mutableStateOf("COST_HEAD") }
    var parent by rememberSaveable(project) { mutableStateOf("") }
    var source by rememberSaveable(project) { mutableStateOf("") }
    var target by rememberSaveable(project) { mutableStateOf("") }
    var optionsFor by rememberSaveable(project) { mutableStateOf("") }
    var picking by rememberSaveable(project) { mutableStateOf("") }
    var confirming by remember(project) { mutableStateOf("") }
    var archiveCandidate by remember(project) { mutableStateOf<ClassificationInfo?>(null) }
    val sourceCategory = classes.firstOrNull { it.id == source && !it.archived }
    val tabKinds = when (catalogMode) { "COST" -> listOf("COST_HEAD", "COST_SUBHEAD", "COST_DETAIL"); "WORK" -> listOf("STAGE", "SUBSTAGE", "MATERIAL"); else -> listOf("PLACE") }
    val kindWord = when (catalogMode) { "COST" -> "cost head"; "WORK" -> "stage"; else -> "place" }
    val parentKind = when (kind) { "SUBSTAGE" -> "STAGE"; "MATERIAL" -> "SUBSTAGE"; "COST_SUBHEAD" -> "COST_HEAD"; "COST_DETAIL" -> "COST_SUBHEAD"; "PLACE" -> "PLACE"; else -> "" }
    val order = compareBy<ClassificationInfo> { it.sortOrder }.thenBy { it.name }.thenBy { it.id }
    val visible = classes.filter { it.kind in tabKinds && (state.showArchived || !it.archived) }
    val search = catalogSearch.trim()
    val rows = remember(visible, search, paths) {
        if (search.isNotEmpty()) visible.filter { paths.getValue(it.id).contains(search, true) }.sortedBy { paths.getValue(it.id) }.map { it to 0 }
        else {
            val ids = visible.map { it.id }.toSet()
            val children = visible.groupBy { it.parentId?.takeIf(ids::contains) }
            val seen = HashSet<String>()
            buildList {
                fun walk(parentId: String?, depth: Int) {
                    children[parentId].orEmpty().sortedWith(order).forEach { node -> if (seen.add(node.id)) { add(node to depth); walk(node.id, depth + 1) } }
                }
                walk(null, 0)
            }
        }
    }
    // One level at a time, each already rolled up over what is inside it, so a parent's figure is never added to its children's.
    val levels = remember(classes, catalogMode) { listOf<String?>(null) + classes.filter { it.kind in tabKinds }.mapNotNull { it.parentId }.distinct() }
    val totals = remember(vm.repository, project, catalogMode, levels) {
        combine(levels.map { vm.repository.insights(project, it, catalogMode) }) { found ->
            found.flatMap { it }.filter { it.kind != "DIRECT_ALLOCATION" }.mapNotNull { row -> row.id?.let { it to row } }.toMap()
        }
    }.readLedger(vm)
    fun openEditor(category: ClassificationInfo?) {
        editing = category?.id.orEmpty(); name = category?.name.orEmpty()
        kind = category?.kind ?: tabKinds.first(); parent = category?.parentId.orEmpty(); editorOpen = true
    }
    fun move(category: ClassificationInfo, direction: String) {
        val siblings = classes.filter { it.kind == category.kind && it.parentId == category.parentId }.sortedWith(order)
        val onScreen = siblings.filter { state.showArchived || !it.archived }
        val index = onScreen.indexOfFirst { it.id == category.id }
        val to = when (direction) { "first" -> 0; "last" -> onScreen.lastIndex; "up" -> index - 1; else -> index + 1 }.coerceIn(0, onScreen.lastIndex)
        if (to == index) return // already at that end: no write, no audit, no toast
        // Renumbering the whole sibling list in one transaction also resolves tied sort orders.
        val moved = onScreen.toMutableList().apply { add(to, removeAt(index)) }.iterator()
        val reordered = siblings.map { if (state.showArchived || !it.archived) moved.next() else it }
        vm.command("Category moved") { vm.repository.reorderClassifications(reordered) }
    }
    fun billsNote(count: Int) = when (count) { 0 -> "No bills"; 1 -> "1 bill"; else -> "$count bills" }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (close != null) IconButton(close, Modifier.semantics { contentDescription = "Close" }) { WebIcon("back", tint = WebColors.ink) }
            // One line beside its two buttons: it shrinks at very large text instead of breaking inside the word.
            Text("Categories", Modifier.weight(1f).padding(start = 8.dp).semantics { heading() }, style = MaterialTheme.typography.titleLarge,
                maxLines = 1, autoSize = TextAutoSize.StepBased(minFontSize = 12.sp, maxFontSize = 21.sp))
            IconButton({ searchOpen = !searchOpen; if (!searchOpen) catalogSearch = "" }, Modifier.semantics { contentDescription = "Find a category" }) { WebIcon("search", tint = WebColors.ink) }
            IconButton({ openEditor(null) }, Modifier.semantics { contentDescription = "Add a category" }, enabled = !state.saving) { WebIcon("add", tint = WebColors.ink) }
        }
        LazyColumn(Modifier.weight(1f).padding(horizontal = 16.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
            item { StackingSwitch(listOf("COST" to "Cost heads", "WORK" to "Stages", "PLACE" to "Places"), catalogMode, Modifier.padding(bottom = 10.dp)) { catalogMode = it } }
            if (searchOpen) item { Field("Find category", catalogSearch, { catalogSearch = it }, Modifier.padding(bottom = 10.dp), showLabel = false) }
            if (rows.isEmpty()) item { EmptyPanel(if (search.isEmpty()) "No categories yet" else "No matching categories", "") }
            itemsIndexed(rows, key = { _, row -> row.first.id }) { index, (category, depth) ->
                // One card drawn across the rows, so a long list still loads only what is on screen.
                val top = if (index == 0) 28.dp else 0.dp
                val bottom = if (index == rows.lastIndex) 28.dp else 0.dp
                val total = totals?.get(category.id)
                Surface(color = Color.White, shape = RoundedCornerShape(top, top, bottom, bottom)) {
                    Box(Modifier.padding(start = 18.dp, end = 8.dp)) {
                        CategoryLine(if (search.isEmpty()) category.name else paths.getValue(category.id), depth,
                            listOfNotNull(total?.let { billsNote(it.expenseCount) }, "Archived".takeIf { category.archived }).joinToString(" · "),
                            total?.let { Money.format(it.amountPaise) }, index > 0, !state.saving, category.name, { openEditor(category) }) { optionsFor = category.id }
                    }
                }
            }
            item { Box(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) { Toggle("Show archived categories", state.showArchived, { vm.settings(showArchived = it) }) } }
        }
    }
    classes.firstOrNull { it.id == optionsFor }?.let { category ->
        val total = totals?.get(category.id)
        fun pick(action: String) { optionsFor = ""; source = category.id; target = ""; picking = action }
        CategoryOptionsSheet(category.name, kindWord, category.archived,
            mergeNote = if (category.archived || (childCounts[category.id] ?: 0) > 0) null
                else total?.takeIf { it.expenseCount > 0 }?.let { "Moves ${billsNote(it.expenseCount)}, ${Money.format(it.amountPaise)}. You confirm first." } ?: "You confirm first.",
            edit = { optionsFor = ""; openEditor(category) }, move = { optionsFor = ""; move(category, it) },
            merge = { pick("merge") }, reassign = if (category.archived) null else ({ pick("reassign") }),
            archive = { optionsFor = ""; archiveCandidate = category }) { optionsFor = "" }
    }
    if (picking.isNotEmpty() && sourceCategory != null) CategoryTargetDialog(
        if (picking == "merge") "Merge ${sourceCategory.name} into" else "Move the bills of ${sourceCategory.name} to",
        classes.filter { !it.archived && it.id != source && kindDimension(it.kind) == kindDimension(sourceCategory.kind) }.map { it.id to paths.getValue(it.id) },
        pick = { target = it; confirming = picking; picking = "" }) { picking = ""; source = "" }
    if (editorOpen) {
        val original = classes.firstOrNull { it.id == editing }
        AlertDialog(onDismissRequest = { editorOpen = false }, title = { Text(if (original == null) "Add category" else "Edit category") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Field("Name", name, { name = it }, imeAction = androidx.compose.ui.text.input.ImeAction.Done)
                if (original == null) Choice("Type", kind, tabKinds.map { it to kindLabel(it) }, { kind = it; parent = "" }, allowNone = false)
                else Text("Type: ${kindLabel(original.kind)}", color = WebColors.muted)
                if (parentKind.isNotBlank()) Choice("Parent", parent, classes.filter { it.kind == parentKind && !it.archived && it.id != editing }
                    .map { it.id to paths.getValue(it.id) }, { parent = it }, allowNone = kind == "PLACE")
                if (parentKind.isNotBlank() && parent.isBlank() && kind != "PLACE") Text("Choose a parent ${kindLabel(parentKind).lowercase()}.", color = MaterialTheme.colorScheme.error)
                state.actionError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        }, confirmButton = { Button({
            vm.command("Category saved", onSuccess = { editorOpen = false }) {
                vm.repository.saveClassification(ClassificationInfo(editing.ifBlank { newId() }, project, name.trim(), original?.kind ?: kind,
                    parent.ifBlank { null }, original?.sortOrder ?: ((classes.filter { it.kind == kind && it.parentId == parent.ifBlank { null } }.maxOfOrNull { it.sortOrder.toLong() } ?: -1L) + 1)
                        .also { require(it <= Int.MAX_VALUE) { "Category order is full" } }.toInt(),
                    original?.archived ?: false, original?.nature.orEmpty()), original)
            }
        }, enabled = !state.saving && name.isNotBlank() && (parentKind.isBlank() || kind == "PLACE" || parent.isNotBlank())) { Text("Save category") } },
            dismissButton = { TextButton({ editorOpen = false }) { Text("Cancel") } })
    }
    archiveCandidate?.let { category -> Confirm(if (category.archived) "Unarchive category?" else "Archive category?",
        "Historical expense classifications remain linked to this category.",
        { vm.command(if (category.archived) "Category unarchived" else "Category archived") {
            vm.repository.saveClassification(category.copy(archived = !category.archived), category)
        } }, { archiveCandidate = null }) }
    if (confirming == "merge") Confirm("Merge category?", "${paths[source].orEmpty()} into ${paths[target].orEmpty()}. Expense allocations move to the target and the source is archived. Historical audit stays available.",
        { vm.command("Categories merged") { vm.repository.mergeClassification(source, target); source = ""; target = "" } }, { confirming = "" })
    if (confirming == "reassign") Confirm("Reassign expenses?", "${paths[source].orEmpty()} to ${paths[target].orEmpty()}. Only the expense allocations move; both categories stay in the list.",
        { vm.command("Expenses reassigned") { vm.repository.reassignClassification(source, target); source = ""; target = "" } }, { confirming = "" })
}

@Composable
internal fun BackupScreen(vm: LedgerViewModel, actions: UiActions) {
    val state by vm.state.collectAsStateWithLifecycle()
    var backupPassword by remember { mutableStateOf("") }
    var backupPasswordError by remember { mutableStateOf(false) }
    var backupConfirm by remember { mutableStateOf("") }
    var legacyPassword by remember { mutableStateOf("") }
    var legacyPasswordError by remember { mutableStateOf(false) }
    var legacyOpen by rememberSaveable { mutableStateOf(false) }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(28.dp), color = WebColors.blue, contentColor = Color.White) {
            Column(Modifier.padding(22.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    SetupIcon("shield", size = 46.dp, tint = WebColors.mint, strokeWidth = 1.8f)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("Back up everything", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                        Text("Every entry and every original file, in one locked file. Keep it off this phone.", color = WebColors.mint, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                val wrongLength = backupPassword.length !in 10..1024
                val refusal = if (!backupPasswordError) null else if (wrongLength) "Use 10 to 1024 characters and keep the password safe." else "The two passwords do not match."
                OnDarkField("Password", backupPassword, { backupPassword = it; backupPasswordError = false }, hint = "At least 10 characters", error = refusal.takeIf { wrongLength })
                // A mistyped password can't be recovered, so the backup would never restore.
                OnDarkField("Password again", backupConfirm, { backupConfirm = it; backupPasswordError = false }, imeAction = ImeAction.Done, error = refusal.takeIf { !wrongLength })
                if (refusal != null) Text(refusal, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = WebColors.alert, style = MaterialTheme.typography.labelLarge)
                Text("Nobody can recover this password. Keep it somewhere safe.", color = WebColors.mint, style = MaterialTheme.typography.bodyMedium)
                OutlinedButton({
                    if (backupPassword.length !in 10..1024 || backupPassword != backupConfirm) backupPasswordError = true
                    else { val password = backupPassword; backupPassword = ""; backupConfirm = ""; actions.createBackup(password) }
                }, Modifier.fillMaxWidth()) { Text("Make a backup") }
            }
        } }
        item { WebCard {
            Text("Restore from a backup", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            Text("Choose the file. You see what is inside before anything is replaced. Make a fresh backup first.", color = WebColors.muted)
            OutlinedButton({ actions.restoreBackup(null) }, Modifier.fillMaxWidth()) { Text("Choose a backup") }
        } }
        item { SetupCard {
            Text("Export a copy", Modifier.padding(vertical = 12.dp).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            SetupRow("Spreadsheet package", "Workbook plus every original, as one zip", "folder", enabled = state.hasActiveProject) { actions.exportProject(state.projectId) }
            SetupRow("CSV of the whole project", "Every entry in a plain table", "book", enabled = state.hasActiveProject) { actions.exportCsv(state.projectId) }
            SetupRow("One-page PDF", "A summary to print or send", "up", enabled = state.hasActiveProject) { actions.exportPdf(state.projectId) }
        } }
        item { TextButton({ legacyOpen = !legacyOpen }, Modifier.heightIn(min = 48.dp).semantics { stateDescription = if (legacyOpen) "Expanded" else "Collapsed" }) {
            Text("Bring in an older web backup")
        } }
        if (legacyOpen) item { WebCard {
            Text("For an encrypted ZIP exported from BuildLedger_Web, enter its original recovery password. The archive is checked before you confirm importing it.", color = WebColors.muted)
            OutlinedTextField(value=legacyPassword,onValueChange={legacyPassword=it;legacyPasswordError=false},
                label={Text("Legacy recovery password")},visualTransformation=PasswordVisualTransformation(),
                singleLine=true,modifier=Modifier.fillMaxWidth().testTag("legacyRecoveryPassword"))
            if(legacyPasswordError) Text("Enter at least 10 characters.",color=MaterialTheme.colorScheme.error)
            OutlinedButton({
                if(legacyPassword.length<10) legacyPasswordError=true
                else {val password=legacyPassword;legacyPassword="";actions.importLegacy(password)}
            }) {Text("Choose legacy export")}
        } }
    }
}

@Composable
internal fun SettingsScreen(vm: LedgerViewModel, actions: UiActions, projectsAction: (() -> Unit)? = null, suppliersAction: (() -> Unit)? = null,
    categoriesAction: (() -> Unit)? = null, backupAction: (() -> Unit)? = null) {
    val state by vm.state.collectAsStateWithLifecycle()
    val project = state.projectId
    val projects = remember(vm.repository) { vm.repository.projects }.readLedger(vm) ?: return StartupScreen("Loading saved records")
    val selected = projects.firstOrNull { it.id == project }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), contentPadding = PaddingValues(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item { SetupHeading("This project") }
        item(key = "project-settings") { SetupCard {
            if (selected != null) {
                var name by rememberSaveable(selected.id) { mutableStateOf(selected.name) }
                var budget by rememberSaveable(selected.id) { mutableStateOf(selected.budgetPaise?.let(Money::input).orEmpty()) }
                var expectedRevision by rememberSaveable(selected.id) { mutableLongStateOf(selected.revision) }
                LaunchedEffect(selected.revision) {
                    val formBudget = runCatching { budget.takeIf { it.isNotBlank() }?.let { Money.parse(it, true) } }.getOrNull()
                    if (selected.revision > expectedRevision && name.trim() == selected.name && formBudget == selected.budgetPaise) expectedRevision = selected.revision
                }
                var editing by rememberSaveable { mutableStateOf(false) }
                SetupRow("Name and budget", "${selected.name}, ${selected.budgetPaise?.let(Money::format) ?: "no budget set"}", "home", divider = false,
                    state = if (editing) "Expanded" else "Collapsed",
                    trailing = { WebIcon("chevron", Modifier.size(20.dp).rotate(if (editing) 90f else 0f), WebColors.muted) }) { editing = !editing }
                if (editing) Column(Modifier.padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Field("Project name", name, { name = it })
                    Field("Project budget (₹)", budget, { budget = it }, numeric = true)
                    Text("Changes to the budget affect planning only. Financial transactions are unchanged.", color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
                    Button({
                        val projectName = name.trim()
                        val projectBudget = budget
                        val revision = expectedRevision
                        vm.command("Project settings saved") {
                        vm.repository.saveProject(selected.copy(name = projectName, budgetPaise = projectBudget.takeIf { it.isNotBlank() }?.let { Money.parse(it, true) }, revision = revision), requireExisting = true)
                        expectedRevision = Math.addExact(revision, 1L)
                    } }, Modifier.fillMaxWidth(), enabled = !state.saving) { Text("Save project settings") }
                }
                categoriesAction?.let { SetupRow("Categories", "Cost heads, stages and places", "book", enabled = state.hasActiveProject, click = it) }
            }
            projectsAction?.let { SetupRow("Manage projects", "Switch, add or delete", "folder", divider = selected != null, click = it) }
            suppliersAction?.let { SetupRow("Manage suppliers", "Names and balances", "pen", enabled = state.hasActiveProject, click = it) }
        } }
        item { SetupHeading("Reminders") }
        item { SetupCard {
            // Android 13 and newer ask first; older ones can still have the app's notifications switched off.
            val allowed = LocalContext.current.getSystemService(NotificationManager::class.java).areNotificationsEnabled()
            // The whole row is the switch, so its state line is read with it.
            Row(Modifier.fillMaxWidth().toggleable(state.reminders, role = Role.Switch, onValueChange = actions.setReminders).heightIn(min = 60.dp).padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                SetupIcon("bell")
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("Remind me before a payment is due", style = MaterialTheme.typography.titleMedium)
                    Text(when {
                        !state.reminders -> "Off"
                        allowed -> "Allowed by Android. It is a daily check, so it can arrive a little late."
                        else -> "On, but Android has this app's notifications turned off."
                    }, color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
                }
                Switch(state.reminders, onCheckedChange = null, colors = switchColors())
            }
        } }
        item { SetupHeading("Keep it safe") }
        item { SetupCard {
            // There with no project too: a restore is how an empty install gets its ledger back.
            backupAction?.let { SetupRow("Backup and restore", "One file, locked with your password", "shield", divider = false, click = it) }
            actions.manageCapturedPhotos?.let { review -> SetupRow("Kept camera photos", "Check for photos not yet added to Files", "camera", enabled = state.hasActiveProject) { review(project) } }
            actions.manageRecoveryCopies?.let { SetupRow("Older originals", "Kept after a restore", "folder", click = it) }
        } }
        item { SetupHeading("App") }
        item { SetupCard { AppUpdates(manual = true) } }
        item { Text("Developer: Gurucharan S.", Modifier.padding(start = 12.dp, top = 8.dp), color = WebColors.muted, style = MaterialTheme.typography.bodyMedium) }
    }
}
