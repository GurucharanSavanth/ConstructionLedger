package com.constructioncost.nativeapp.ui

// Licensing intent: GPL-3.0-only; distribution notices and third-party review remain pending.

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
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
import kotlinx.coroutines.flow.first
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.YearMonth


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
    val cancelled = plans.orEmpty().filter { it.cancelled }.mapTo(HashSet()) { it.id }
    val shown = events.take(75).filter { it.type in setOf("EXPENSE","PAYMENT","REVERSAL","REFUND","INSTALMENT","NOTE","COMMITMENT","ATTACHMENT") && it.id !in cancelled }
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
                Text(month.format(DateTimeFormatter.ofPattern("MMMM yyyy")),style=MaterialTheme.typography.titleLarge)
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
                            val late=due!=null && date<today.toString()
                            val on=selected==date
                            // A day with money still to pay is pencilled in, and says how much.
                            val pencil=if(due==null || on) Modifier else Modifier.dashed(if(late) WebColors.alertText else WebColors.ink,16.dp,if(late) WebColors.alert else Color.Transparent)
                            Surface(onClick={selected=date},modifier=Modifier.weight(1f).heightIn(min=58.dp).fillMaxHeight().then(pencil).semantics(mergeDescendants=true){
                                contentDescription="$date${counts[date]?.let { ", $it events" } ?: ", no events"}${due?.let { ", ${Money.format(it)} ${if(late) "overdue" else "planned"}" }.orEmpty()}${if(on) ", selected" else ""}"
                            },shape=RoundedCornerShape(16.dp),color=if(on) WebColors.blue else Color.Transparent,
                                contentColor=if(on) Color.White else if(late) WebColors.alertInk else WebColors.ink) {
                                Column(Modifier.padding(vertical=8.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center) {
                                    Text(number.toString(),style=MaterialTheme.typography.titleMedium)
                                    if(due!=null) Text(compactRupees(due),Modifier.semantics { hideFromAccessibility() },fontWeight=FontWeight.Bold,maxLines=1,softWrap=false,
                                        autoSize=TextAutoSize.StepBased(minFontSize=8.sp,maxFontSize=13.sp))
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


@Composable
internal fun PaymentsScreen(vm: LedgerViewModel, add: () -> Unit, detail: (String, String) -> Unit, allocationOnly: Boolean = false) {
    val state by vm.state.collectAsStateWithLifecycle()
    val project = state.projectId
    val date = rememberLedgerDate()
    val payments = remember(project) { vm.repository.payments(project) }.readLedger(vm) ?: return StartupScreen("Loading saved records")
    val plans = remember(project) { vm.repository.instalments(project) }.readLedger(vm) ?: return StartupScreen("Loading saved records")
    val agreements = remember(project) { vm.repository.commitments(project) }.readLedger(vm) ?: return StartupScreen("Loading saved records")
    var expenseQuery by rememberSaveable(project) { mutableStateOf("") }
    var expensePage by rememberSaveable(project) { mutableIntStateOf(0) }
    val loadedExpenses = remember(project, expenseQuery, expensePage) {
        vm.repository.expenses(project, ExpenseFilter(query = expenseQuery.trim(), status = "OUTSTANDING"), 76, expensePage * 75)
    }.readLedger(vm)
    val expenses = loadedExpenses.orEmpty()
    var source by rememberSaveable(project) { mutableStateOf("") }
    var target by rememberSaveable(project) { mutableStateOf("") }
    var targetLabel by rememberSaveable(project) { mutableStateOf("") }
    var amount by rememberSaveable(project) { mutableStateOf("") }
    // Survives process death so a retried "Apply advance" replays instead of posting a second allocation.
    var advanceKey by rememberSaveable(project) { mutableStateOf(newId()) }
    val balances = remember(payments) { advanceBalances(payments) }
    fun available(payment: PaymentRow): Long = balances[payment.id] ?: 0L
    val selected = payments.firstOrNull { it.id == source }
    val available = selected?.let(::available) ?: 0
    LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { PageHeading(if(allocationOnly) "Apply an advance" else "Payments",if(allocationOnly) "Use existing advance on a bill" else "Payments, schedules and supplier advances.") }
        if(!allocationOnly) item { Button({ vm.openNewEntry("Payment", then = add) }) { Text("Record payment") } }
        item { Section("Apply an advance", expandedInitially=allocationOnly) {
            Text("This applies existing cash to a cost. It does not post another payment.")
            Choice("Payment with available advance", source, payments.filter { it.kind == "PAYMENT" && available(it) > 0 }
                .map { it.id to "${it.date} · ${it.vendorName} · ${Money.format(available(it))} available" }, { source = it; target = ""; targetLabel = ""; expensePage = 0 })
            Field("Search unpaid expenses", expenseQuery, { expenseQuery = it; expensePage = 0 })
            if (loadedExpenses == null) Text("Loading unpaid expenses")
            val options = expenses.take(75).filter { selected?.vendorId == null || it.vendorId == null || selected.vendorId == it.vendorId }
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
        if(!allocationOnly) {
        item { Title("Scheduled instalments") }
        items(plans, key = { it.id }) { row -> RecordCard(row.title,
            "${row.dueDate} · ${if (row.cancelled) "Cancelled" else if (row.outstandingPaise == 0L) "Paid" else if (row.dueDate < date.today.toString()) "Overdue" else "Upcoming"}",
            Money.format(row.outstandingPaise)) { detail(row.id, "INSTALMENT") } }
        item { TextButton({ vm.openNewEntry("Plan", then = add) }) { Text("Add one-off plan") } }
        item { Title("Commitments") }
        items(agreements, key = { it.id }) { row -> RecordCard(row.title, row.date, Money.format(row.amountPaise)) { detail(row.id, "COMMITMENT") } }
        item { TextButton({ vm.openNewEntry("Contract", then = add) }) { Text("Add commitment and instalments") } }
        item { Title("Cash transactions") }
        items(payments, key = { it.id }) { row -> RecordCard(row.reference.ifBlank { row.kind },
            "${row.date} · ${row.vendorName} · ${row.kind} · allocated ${Money.format(row.allocatedPaise)}",
            Money.format(row.amountPaise)) { detail(row.id, row.kind) } }
        }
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
internal fun VendorsScreen(vm: LedgerViewModel, activity: (ExpenseFilter) -> Unit, detail: (String, String) -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val project = state.projectId
    val vendors = remember(project) { vm.repository.vendors(project) }.readLedger(vm) ?: return StartupScreen("Loading saved records")
    val payments = remember(project) { vm.repository.payments(project) }.readLedger(vm) ?: return StartupScreen("Loading saved records")
    var name by rememberSaveable(project) { mutableStateOf("") }
    var note by rememberSaveable(project) { mutableStateOf("") }
    var editing by rememberSaveable(project) { mutableStateOf("") }
    var paymentsFor by rememberSaveable(project) { mutableStateOf("") }
    LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { Title("Vendors") }
        item { Section(if (editing.isBlank()) "Add vendor" else "Edit vendor") {
            Field("Vendor name", name, { name = it })
            Field("Notes", note, { note = it }, multiline = true)
            Button({ vm.command("Vendor saved") {
                vm.repository.saveVendor(VendorInfo(editing.ifBlank { newId() }, project, name.trim(), note))
                editing = ""; name = ""; note = ""
            } }, enabled = !state.saving) { Text("Save vendor") }
        } }
        items(vendors, key = { it.id }) { vendor -> RecordCard(vendor.name,
            "Outstanding ${Money.format(vendor.outstandingPaise)} · ${vendor.note}") { activity(ExpenseFilter(vendorId = vendor.id)) }
            TextButton({ editing = vendor.id; name = vendor.name; note = vendor.note }) { Text("Edit ${vendor.name}") }
            val linkedCount = payments.count { it.vendorId == vendor.id }
            TextButton({ paymentsFor = vendor.id }) { Text("View $linkedCount payments for ${vendor.name}") }
        }
    }
    vendors.firstOrNull { it.id == paymentsFor }?.let { vendor ->
        AlertDialog(onDismissRequest = { paymentsFor = "" }, title = { Text("Payments for ${vendor.name}") },
            text = {
                LazyColumn(Modifier.heightIn(max = 400.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val linked = payments.filter { it.vendorId == vendor.id }
                    if (linked.isEmpty()) item { Text("No linked payments.") }
                    items(linked, key = { it.id }) { payment ->
                        RecordCard(payment.reference.ifBlank { payment.kind },
                            "${payment.date} · ${payment.kind}", Money.format(payment.amountPaise)) {
                            paymentsFor = ""
                            detail(payment.id, payment.kind)
                        }
                    }
                }
            }, confirmButton = { TextButton({ paymentsFor = "" }) { Text("Close") } })
    }
}

@Composable
internal fun ProjectsScreen(vm: LedgerViewModel, actions: UiActions) {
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
        item { Section(if (id.isBlank()) "Add project" else "Edit project", expandedInitially = projects.isEmpty()) {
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
        } }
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
internal fun CategoriesScreen(vm: LedgerViewModel) {
    val state by vm.state.collectAsStateWithLifecycle()
    val project = state.projectId
    val classes = remember(project) { vm.repository.classifications(project) }.readLedger(vm) ?: return StartupScreen("Loading saved records")
    val paths = remember(classes) { classificationPaths(classes) }
    val childCounts = remember(classes) { classes.groupingBy { it.parentId }.eachCount() }
    var catalogMode by rememberSaveable(project) { mutableStateOf("COST") }
    var catalogSearch by rememberSaveable(project) { mutableStateOf("") }
    var editorOpen by rememberSaveable(project) { mutableStateOf(false) }
    var editing by rememberSaveable(project) { mutableStateOf("") }
    var name by rememberSaveable(project) { mutableStateOf("") }
    var kind by rememberSaveable(project) { mutableStateOf("COST_HEAD") }
    var parent by rememberSaveable(project) { mutableStateOf("") }
    var source by rememberSaveable(project) { mutableStateOf("") }
    var target by rememberSaveable(project) { mutableStateOf("") }
    var merge by remember(project) { mutableStateOf(false) }
    var archiveCandidate by remember(project) { mutableStateOf<ClassificationInfo?>(null) }
    val sourceCategory = classes.firstOrNull { it.id == source && !it.archived }
    val tabKinds = when (catalogMode) { "COST" -> listOf("COST_HEAD", "COST_SUBHEAD", "COST_DETAIL"); "WORK" -> listOf("STAGE", "SUBSTAGE", "MATERIAL"); else -> listOf("PLACE") }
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
    LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { WebTabs(listOf("COST" to "Cost heads", "WORK" to "Work stages", "PLACE" to "Places"), catalogMode) { catalogMode = it } }
        item { Text("Rename, reorder or archive categories. Historical classification stays linked to its stable identity. Changes are audited.", color = WebColors.muted) }
        item { Field("Find category", catalogSearch, { catalogSearch = it }) }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button({ openEditor(null) }, enabled = !state.saving) { Text("+ Add ${kindLabel(tabKinds.first()).lowercase()} or child") }
            }
        }
        item { Toggle("Show archived categories", state.showArchived, { vm.settings(showArchived = it) }) }
        if (rows.isEmpty()) item { EmptyPanel(if (search.isEmpty()) "No categories yet" else "No matching categories", "") }
        items(rows, key = { it.first.id }) { (category, depth) ->
            CategoryManagerRow(category, depth, if (search.isEmpty()) category.name else paths.getValue(category.id),
                childCounts[category.id] ?: 0, !state.saving, { openEditor(category) }, { move(category, it) }) { archiveCandidate = category }
        }
        item { Section("Merge or reassign expenses") {
            Choice("Source", source, classes.filter { !it.archived }.map { it.id to paths.getValue(it.id) }, { source = it; target = "" })
            Choice("Target", target, classes.filter { !it.archived && it.id != source && sourceCategory != null && kindDimension(it.kind) == kindDimension(sourceCategory.kind) }
                .map { it.id to paths.getValue(it.id) }, { target = it })
            OutlinedButton({ merge = true }, enabled = sourceCategory != null && target.isNotBlank() && !state.saving) { Text("Merge source into target") }
            OutlinedButton({ vm.command("Expenses reassigned") { vm.repository.reassignClassification(source, target); source = ""; target = "" } }, enabled = sourceCategory != null && target.isNotBlank() && !state.saving) { Text("Reassign expenses only") }
        } }
    }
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
    if (merge) Confirm("Merge category?", "Expense allocations move to the target and the source is archived. Historical audit stays available.",
        { vm.command("Categories merged") { vm.repository.mergeClassification(source, target); source = ""; target = "" } }, { merge = false })
}

@Composable
private fun CategoryManagerRow(category: ClassificationInfo, depth: Int, title: String, childCount: Int, enabled: Boolean,
    edit: () -> Unit, move: (String) -> Unit, archive: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Surface(onClick = edit, enabled = enabled, modifier = Modifier.fillMaxWidth().padding(start = (minOf(depth, 4) * 16).dp),
        shape = MaterialTheme.shapes.small, color = if (depth == 0) Color.White else WebColors.soft, border = BorderStroke(1.dp, WebColors.line)) {
        Row(Modifier.heightIn(min = 56.dp).padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(kindLabel(category.kind) + (if (childCount > 0) " · $childCount inside" else "") + (if (category.archived) " · Archived" else ""),
                    color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
            }
            Box {
                IconButton({ menu = true }, enabled = enabled, modifier = Modifier.semantics { contentDescription = "More actions for ${category.name}" }) { Text("⋮", style = MaterialTheme.typography.titleLarge) }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text("Edit") }, { menu = false; edit() })
                    DropdownMenuItem({ Text("Move up") }, { menu = false; move("up") })
                    DropdownMenuItem({ Text("Move down") }, { menu = false; move("down") })
                    DropdownMenuItem({ Text("Move to top") }, { menu = false; move("first") })
                    DropdownMenuItem({ Text("Move to bottom") }, { menu = false; move("last") })
                    DropdownMenuItem({ Text(if (category.archived) "Unarchive" else "Archive") }, { menu = false; archive() })
                }
            }
        }
    }
}

@Composable
internal fun BackupScreen(vm: LedgerViewModel, actions: UiActions) {
    val state by vm.state.collectAsStateWithLifecycle()
    var backupPassword by remember { mutableStateOf("") }
    var restorePassword by remember { mutableStateOf("") }
    var backupPasswordError by remember { mutableStateOf(false) }
    var backupConfirm by remember { mutableStateOf("") }
    var legacyPassword by remember { mutableStateOf("") }
    var legacyPasswordError by remember { mutableStateOf(false) }
    LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        item { WebCard(color=WebColors.soft) {
            Text("Complete encrypted backup",style=MaterialTheme.typography.titleMedium)
            Text("Exports bills, payments, allocations, future plans, contracts, activity records, original drawings, photos and settings. Save the archive somewhere safe outside this device.",color=WebColors.muted)
        } }
        item { WebCard {
            Text("Create encrypted backup",style=MaterialTheme.typography.titleLarge)
            Field("Recovery password (10+ characters)",backupPassword,{backupPassword=it;backupPasswordError=false},password=true)
            // A mistyped password can't be recovered, so the backup would never restore.
            Field("Confirm recovery password",backupConfirm,{backupConfirm=it;backupPasswordError=false},password=true)
            if(backupPasswordError) Text(if(backupPassword.length !in 10..1024) "Use 10 to 1024 characters and keep the password safe." else "The two passwords do not match.",color=MaterialTheme.colorScheme.error)
            Button({
                if(backupPassword.length !in 10..1024 || backupPassword != backupConfirm) backupPasswordError=true
                else {val password=backupPassword;backupPassword="";backupConfirm="";actions.createBackup(password)}
            }) {Text("Back up everything")}
            Text("Choose the destination with the Android save dialog. There is no password recovery.",color=WebColors.muted,style=MaterialTheme.typography.bodyMedium)
        } }
        item { WebCard {
            Text("Restore from backup",style=MaterialTheme.typography.titleLarge)
            Text("Replaces this device's current BuildLedger records and original files after successful verification. Export a fresh backup before restoring.",color=WebColors.muted)
            Field("Backup recovery password",restorePassword,{restorePassword=it},password=true)
            Button({val password=restorePassword.ifEmpty{null};restorePassword="";actions.restoreBackup(password)}) {Text("Select backup to restore")}
            Text("Leave the password blank only for an existing unencrypted native ZIP.",color=WebColors.muted,style=MaterialTheme.typography.bodyMedium)
        } }
        item { WebCard {
            Text("Import web backup",style=MaterialTheme.typography.titleLarge)
            Text("For an encrypted ZIP exported from BuildLedger_Web, enter its original recovery password. The archive is checked before you confirm importing it.",color=WebColors.muted)
            OutlinedTextField(value=legacyPassword,onValueChange={legacyPassword=it;legacyPasswordError=false},
                label={Text("Legacy recovery password")},visualTransformation=PasswordVisualTransformation(),
                singleLine=true,modifier=Modifier.fillMaxWidth().testTag("legacyRecoveryPassword"))
            if(legacyPasswordError) Text("Enter at least 10 characters.",color=MaterialTheme.colorScheme.error)
            Button({
                if(legacyPassword.length<10) legacyPasswordError=true
                else {val password=legacyPassword;legacyPassword="";actions.importLegacy(password)}
            }) {Text("Choose legacy export")}
        } }
        item { Section("Exports") {
            OutlinedButton({actions.exportCsv(state.projectId)}, enabled = state.hasActiveProject) {Text("Export CSV")}
            OutlinedButton({actions.exportPdf(state.projectId)}, enabled = state.hasActiveProject) {Text("Export PDF")}
            OutlinedButton({actions.exportProject(state.projectId)}, enabled = state.hasActiveProject) {Text("Export Excel")}
        } }
    }
}

@Composable
internal fun SettingsScreen(vm: LedgerViewModel, actions: UiActions, projectsAction: (() -> Unit)? = null, suppliersAction: (() -> Unit)? = null,
    backupAction: (() -> Unit)? = null) {
    val state by vm.state.collectAsStateWithLifecycle()
    val project = state.projectId
    val projects = remember(vm.repository) { vm.repository.projects }.readLedger(vm) ?: return StartupScreen("Loading saved records")
    val selected = projects.firstOrNull { it.id == project }
    LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Text("Manage your project and app preferences.", color = WebColors.muted) } // the dialog already has the title
        // Above the project form, and there with no project too: a restore is how an empty install gets its ledger back.
        backupAction?.let { item(key = "backup") { OutlinedButton(it, Modifier.fillMaxWidth()) { Text("Backup and restore") } } }
        if (selected != null) item(key = "project-settings") {
            var name by rememberSaveable(selected.id) { mutableStateOf(selected.name) }
            var budget by rememberSaveable(selected.id) { mutableStateOf(selected.budgetPaise?.let(Money::input).orEmpty()) }
            var expectedRevision by rememberSaveable(selected.id) { mutableLongStateOf(selected.revision) }
            LaunchedEffect(selected.revision) {
                val formBudget = runCatching { budget.takeIf { it.isNotBlank() }?.let { Money.parse(it, true) } }.getOrNull()
                if (selected.revision > expectedRevision && name.trim() == selected.name && formBudget == selected.budgetPaise) expectedRevision = selected.revision
            }
            WebCard {
                Text("Project details", style = MaterialTheme.typography.titleMedium)
                Field("Project name", name, { name = it })
                Field("Project budget (₹)", budget, { budget = it }, numeric = true)
                WebCard(color=WebColors.soft) { Text("Changes to the budget affect planning only. Financial transactions are unchanged.",color=WebColors.muted) }
                Button({
                    val projectName = name.trim()
                    val projectBudget = budget
                    val revision = expectedRevision
                    vm.command("Project settings saved") {
                    vm.repository.saveProject(selected.copy(name = projectName, budgetPaise = projectBudget.takeIf { it.isNotBlank() }?.let { Money.parse(it, true) }, revision = revision), requireExisting = true)
                    expectedRevision = Math.addExact(revision, 1L)
                } }, enabled = !state.saving) { Text("Save project settings") }
            }
        }
        item { WebCard {
            Text("About BuildLedger", style = MaterialTheme.typography.titleMedium)
            AppUpdates(manual = true)
        } }
        item { WebCard {
            Text("Preferences", style = MaterialTheme.typography.titleMedium)
            actions.manageRecoveryCopies?.let { TextButton(it) { Text("Manage retained originals") } }
            Toggle("Local schedule reminders", state.reminders, actions.setReminders)
            Toggle("Show archived categories", state.showArchived, { vm.settings(showArchived = it) })
            projectsAction?.let { TextButton(it) {Text("Manage projects")} }
            suppliersAction?.let { TextButton(it, enabled = state.hasActiveProject) {Text("Manage suppliers")} }
        } }
        item { WebCard { Text("Developer: Gurucharan S.", style = MaterialTheme.typography.bodyMedium) } }
    }
}
