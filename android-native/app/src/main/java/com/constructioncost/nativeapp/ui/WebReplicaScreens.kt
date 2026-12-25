package com.constructioncost.nativeapp.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.constructioncost.nativeapp.domain.*
import com.constructioncost.nativeapp.platform.UiActions
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.Role
import com.constructioncost.nativeapp.platform.files.AttachmentStore
import com.constructioncost.nativeapp.platform.files.AttachmentThumbnail
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/** "3 days overdue", "Due today" or "Due in 5 days"; anything past a month is a plain date. */
internal fun dueLabel(due:String,today:LocalDate):String {
    val days=runCatching { ChronoUnit.DAYS.between(today,LocalDate.parse(due)) }.getOrNull() ?: return due
    return when {
        days<0 -> "${-days} ${if(days==-1L) "day" else "days"} overdue"
        days==0L -> "Due today"
        days==1L -> "Due tomorrow"
        days<=30 -> "Due in $days days"
        else -> "Due ${shortDate(due)}"
    }
}

internal fun shortDate(iso:String):String = runCatching { LocalDate.parse(iso).format(DateTimeFormatter.ofPattern("d MMM yyyy")) }.getOrDefault(iso)

/** "5 Jan", with the year when it is not [today]'s; a narrow column puts the year on a line of its own through [gap]. */
internal fun dayWords(iso:String,today:LocalDate,gap:String=" "):String =
    runCatching { LocalDate.parse(iso).let { it.format(DateTimeFormatter.ofPattern(if(it.year==today.year) "d MMM" else "d MMM${gap}yyyy")) } }.getOrDefault(iso)

/** A reference as it reads; the form stores "Method: UPI · Reference: 1234", either part alone or neither. */
internal fun plainReference(reference:String)=reference.removePrefix("Method: ").replace(" · Reference: ",", ").removePrefix("Reference: ")

@Composable
private fun DateTile(iso:String) {
    val day=runCatching { LocalDate.parse(iso) }.getOrNull()
    Column(Modifier.sizeIn(minWidth=50.dp,minHeight=52.dp).background(WebColors.blueSoft,RoundedCornerShape(18.dp)).padding(6.dp),
        verticalArrangement=Arrangement.Center,horizontalAlignment=Alignment.CenterHorizontally) {
        Text(day?.dayOfMonth?.toString() ?: "–",fontSize=18.sp,lineHeight=20.sp,fontWeight=FontWeight.Bold)
        Text(day?.format(DateTimeFormatter.ofPattern("MMM")).orEmpty(),fontSize=12.sp,lineHeight=15.sp,fontWeight=FontWeight.SemiBold)
    }
}

@Composable
internal fun Eyebrow(label:String) { Text(label,color=WebColors.muted,style=MaterialTheme.typography.titleSmall) }

// One hue: rank is already shown by order and length, so colour must not imply separate identities.
@Composable
internal fun CostBar(label:String,amount:Long,total:Long,click:()->Unit) {
    val fraction=if(total>0) (amount.toDouble()/total).toFloat().coerceIn(0f,1f) else 0f
    val share:@Composable ()->Unit={ if(total>0) Text("${insightSharePercent(amount,total)}%",color=WebColors.muted,style=MaterialTheme.typography.bodyMedium) }
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(WebColors.soft).clickable(role=Role.Button,onClick=click)) {
        Box(Modifier.matchParentSize()) { Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().background(WebColors.mint,RoundedCornerShape(18.dp))) }
        if(largeText()) Column(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=8.dp),verticalArrangement=Arrangement.spacedBy(2.dp)) {
            Text(label,style=MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement=Arrangement.spacedBy(10.dp),itemVerticalAlignment=Alignment.CenterVertically) { Text(Money.format(amount),style=MaterialTheme.typography.titleMedium); share() }
        } else Row(Modifier.fillMaxWidth().heightIn(min=56.dp).padding(horizontal=14.dp,vertical=8.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
            Text(label,Modifier.weight(1f),style=MaterialTheme.typography.titleSmall,fontSize=15.sp)
            share()
            Text(Money.format(amount),style=MaterialTheme.typography.titleMedium)
        }
    }
}

/** Marks every case-insensitive occurrence of [query]; the visible text is unchanged. */
private fun highlighted(text:String,query:String):AnnotatedString = buildAnnotatedString {
    val q=query.trim()
    var i=if(q.isEmpty()) -1 else text.indexOf(q,0,ignoreCase=true)
    var at=0
    while(i>=0) {
        append(text.substring(at,i))
        withStyle(SpanStyle(background=Color(0xFFFFF0B3),fontWeight=FontWeight.Bold)) { append(text.substring(i,i+q.length)) }
        at=i+q.length
        i=text.indexOf(q,at,ignoreCase=true)
    }
    append(text.substring(at))
}

/** Where a bill stands, from its own settlement: paid, part paid or untouched. */
internal fun billState(bill:ExpenseRow)=when { bill.outstandingPaise<=0L -> "Paid"; bill.settledPaise>0 -> "${Money.format(bill.outstandingPaise)} due"; else -> "Unpaid" }

/** A search result or a change-log line. */
@Composable
private fun EventRow(row:ActivityRow,modifier:Modifier=Modifier,highlight:String="",click:()->Unit) {
    if(row.type=="AUDIT") {
        Row(modifier.fillMaxWidth().clickable(onClick=click).heightIn(min=52.dp).padding(vertical=8.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(14.dp)) {
            WebIcon("time",Modifier.size(20.dp),WebColors.muted)
            Text(highlighted(row.title,highlight),Modifier.weight(1f),style=MaterialTheme.typography.titleSmall)
            Text(shortDate(row.date),color=WebColors.muted,style=MaterialTheme.typography.bodySmall)
        }
        return
    }
    // At large text the amount goes under the name: beside it, a narrow screen leaves the name a letter or two a line.
    val large=largeText()
    val amount:@Composable ()->Unit={ row.amountPaise?.let { Text(Money.format(it),style=MaterialTheme.typography.titleMedium) } }
    Row(modifier.fillMaxWidth().clickable(onClick=click).padding(vertical=10.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(14.dp)) {
        if(row.type in setOf("ATTACHMENT","NOTE")) Box(Modifier.size(52.dp).background(WebColors.blueSoft,RoundedCornerShape(18.dp)),contentAlignment=Alignment.Center) { WebIcon(if(row.type=="NOTE") "labour" else "documents",Modifier.size(24.dp)) }
        else DateTile(row.date)
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(2.dp)) {
            Text(highlighted(if(row.title==row.type) eventLabel(row.type) else row.title,highlight),style=MaterialTheme.typography.titleMedium)
            Text(highlighted(listOf(eventLabel(row.type),row.party).filter { it.isNotBlank() }.joinToString(" · "),highlight),color=WebColors.muted,style=MaterialTheme.typography.bodyMedium)
            if(large) amount()
        }
        if(!large) amount()
    }
}

internal fun eventLabel(type:String)=when(type){"EXPENSE"->"Bill";"PAYMENT"->"Payment";"INSTALMENT"->"Planned";"COMMITMENT"->"Contract";"NOTE"->"Work log";"ATTACHMENT"->"File added";"AUDIT"->"Change log";else->type.lowercase().replaceFirstChar { it.uppercase() }}

// Key, chip text, full name read out by TalkBack.
private val activityTypes = listOf(Triple("ALL","All","All activity"),Triple("EXPENSE","Bills","Bills and purchases"),Triple("PAYMENT","Payments","Payments"),Triple("INSTALMENT","Plans","Planned payments"),
    Triple("COMMITMENT","Contracts","Contracts"),Triple("NOTE","Work log","Work log"),Triple("ATTACHMENT","Files","Files"),Triple("AUDIT","Changes","Change logs"))
// The types the chips above the list stand for; any other one is shown as a removable filter.
private val journalChips = listOf("ALL" to "Everything","NOTE" to "Work log","ATTACHMENT" to "Files","AUDIT" to "Changes")
private val activityStatuses = listOf("ALL" to "Any status","OUTSTANDING" to "Unpaid bills","UNCLASSIFIED" to "Unclassified bills","OVERDUE" to "Overdue planned payments","SETTLED" to "Settled bills / plans")

/** Every criterion narrowing the list, paired with the filter that remains once it is removed. */
internal fun activeFilters(filter:ExpenseFilter,className:(String)->String,vendorName:(String)->String):List<Pair<String,ExpenseFilter>> = buildList {
    // These three are already shown by the selected view, chip or type.
    if(filter.status !in setOf("ALL","PAYMENT","BILLS","OUTSTANDING")) add((activityStatuses.toMap()[filter.status] ?: when(filter.status) {
        "UNCLASSIFIED_WORK"->"No work stage"; "UNCLASSIFIED_PLACE"->"No location"; else->filter.status.lowercase().replace('_',' ').replaceFirstChar { it.uppercase() } }) to filter.copy(status="ALL"))
    filter.classificationId?.let { add(className(it)+(if(filter.directClassification) " (direct only)" else "") to filter.copy(classificationId=null,directClassification=false)) }
    filter.vendorId?.let { add(vendorName(it) to filter.copy(vendorId=null)) }
    if(filter.missingVendor) add("No supplier" to filter.copy(missingVendor=false))
    filter.materialName?.let { add(it to filter.copy(materialName=null)) }
    filter.costNature?.let { add(it to filter.copy(costNature=null)) }
    if(filter.fromDate.isNotBlank()) add("From ${shortDate(filter.fromDate)}" to filter.copy(fromDate=""))
    if(filter.toDate.isNotBlank()) add("To ${shortDate(filter.toDate)}" to filter.copy(toDate=""))
}

/** Plans read by due date, not entry date. Only for a fully loaded list: a partial one could hide an overdue plan. */
internal fun planGroups(rows:List<JournalRow>,today:LocalDate):List<Pair<String,List<JournalRow>>> {
    val (open,closed)=rows.partition { (it.event.amountPaise ?: 0L)>0 }
    val (late,next)=open.sortedBy { epochDay(it.event.date) }.partition { epochDay(it.event.date)<today.toEpochDay() }
    return listOf("Overdue" to late,"Due next" to next,"Closed" to closed.sortedByDescending { epochDay(it.event.date) }).filter { it.second.isNotEmpty() }
}

/** Groups by the day a record was entered, the journal's own order; a backdated bill stays under the day it was added. */
internal fun journalDays(rows:List<JournalRow>,date:LedgerDate):List<Pair<String,List<JournalRow>>> =
    rows.groupBy { Instant.ofEpochMilli(it.event.recordedAt).atZone(date.zone).toLocalDate() }.map { (day,entries) ->
        (when(day) { date.today->"Entered today"; date.today.minusDays(1)->"Entered yesterday"
            else->"Entered ${day.format(DateTimeFormatter.ofPattern(if(day.year==date.today.year) "d MMMM" else "d MMMM yyyy"))}" }) to entries
    }

private val workDuration = Regex("(?:^|\\n)Work duration: (\\d+) seconds(?=\\n|$)")
internal fun workSeconds(note: String): Long? = workDuration.findAll(note).lastOrNull()?.groupValues?.get(1)?.toLongOrNull()
/** [note] with one duration line saying [seconds], or with none; what was written around that line stays. */
internal fun timedNote(note: String, seconds: Long?): String =
    workDuration.replace(note, "") + seconds?.let { "\nWork duration: $it seconds" }.orEmpty()

/** "Work log, 2 h 40 min" when its note carries a timed duration of a minute or more. */
internal fun workSays(note:String?):String {
    val minutes=workSeconds(note.orEmpty())?.div(60) ?: 0L
    return when { minutes<1 -> "Work log"; minutes<60 -> "Work log, $minutes min"; else -> "Work log, ${minutes/60} h ${minutes%60} min" }
}

/** Everything recorded, in the order it was entered. */
@Composable
internal fun LedgerAll(vm:LedgerViewModel,stored:ExpenseFilter,setFilter:(ExpenseFilter)->Unit,detail:(String,String)->Unit,actions:UiActions,header:@Composable ()->Unit) {
    val filter=allFilter(stored)
    val state by vm.state.collectAsStateWithLifecycle()
    val project=state.projectId
    var type by rememberSaveable(project) { mutableStateOf("ALL") }
    var showFilters by rememberSaveable(project) { mutableStateOf(false) }
    val eventStatuses=setOf("PAYMENT","BILLS","OVERDUE","SETTLED")
    var query by remember(project) { mutableStateOf(filter.query.take(200)) }
    LaunchedEffect(filter.query) { if (filter.query.isNotEmpty()) delay(250); if (filter.query.length<=200) query=filter.query }
    val expenseFilter=filter.copy(query=query,status=if(filter.status=="SETTLED") "PAID" else if(filter.status in eventStatuses) "ALL" else filter.status,postedOnly=true)
    val error=filterError(filter)
    val classes = remember(project) { vm.repository.classifications(project).catch { vm.storageFailure(it) } }.readLedger(vm)
        ?: return LedgerLoading(header)
    val vendors = remember(project) { vm.repository.vendors(project) }.readLedger(vm).orEmpty()
    val photos = remember(project) { vm.repository.photos(project) }.readLedger(vm).orEmpty()
    val photosById = remember(photos) { photos.associateBy { it.id } }
    val context = LocalContext.current
    val files = remember(context, vm.repository) { AttachmentStore(context, vm.repository) }
    val billOnly=filter.status !in setOf("ALL","PAYMENT","OVERDUE","SETTLED") || filter.classificationId!=null || filter.vendorId!=null || filter.missingVendor || filter.materialName!=null || filter.costNature!=null
    val selectedType=if(filter.status=="PAYMENT") "PAYMENT" else if(filter.status=="OVERDUE") "INSTALMENT" else if(billOnly) "EXPENSE" else type
    val date = rememberLedgerDate()
    val firstPage = remember(project, expenseFilter, filter.status, error, selectedType, date) {
        if (error == null) vm.repository.journal(project, expenseFilter, selectedType,
            includeAudits = selectedType == "AUDIT",
            settlementStatus = filter.status.takeIf { it in setOf("OVERDUE", "SETTLED") } ?: "ALL") else flowOf(emptyList())
    }.readLedger(vm)
    val revision = remember(vm.repository) { vm.repository.journalRevision() }.readLedger(vm)
    var previousPages by remember(project, expenseFilter, filter.status, selectedType, date, revision) { mutableStateOf(emptyList<JournalRow>()) }
    var before by remember(project, expenseFilter, filter.status, selectedType, date, revision) { mutableStateOf<ActivityCursor?>(null) }
    LaunchedEffect(firstPage) { previousPages = emptyList(); before = null }
    val page = if (before == null) firstPage else remember(project, expenseFilter, filter.status, error, selectedType, before, date) {
        vm.repository.journal(project, expenseFilter, selectedType,
            includeAudits = selectedType == "AUDIT",
            settlementStatus = filter.status.takeIf { it in setOf("OVERDUE", "SETTLED") } ?: "ALL", before = before)
    }.readLedger(vm)
    val loading = page == null
    val journalRows = (previousPages + page.orEmpty().take(75)).distinctBy { it.event.type to it.event.id }
    val complete = page != null && page.size <= 75
    val days = remember(journalRows, date, selectedType, complete) { if (selectedType == "INSTALMENT" && complete) planGroups(journalRows, date.today) else journalDays(journalRows, date) }
    // Only the bills listed are asked where they stand, so an old bill shows its due amount too.
    val billIds = journalRows.filter { it.event.type=="EXPENSE" }.map { it.event.id }
    // The last answers stay while the next ones load, so paging and saving do not blink every label away.
    val held = remember(project) { arrayOfNulls<Map<String,ExpenseRow?>>(1) }
    ledgerLookup(vm, billIds, revision) { billIds.associateWith { vm.repository.expenseRow(it) } }?.let { held[0]=it.value }
    val bills = held[0].orEmpty()
    // A payment saved without a reference is titled by the bill it went to.
    val unnamed = journalRows.filter { it.event.type=="PAYMENT" && it.event.title==it.event.type }.map { it.event.id }
    val heldOn = remember(project) { arrayOfNulls<Map<String,String>>(1) }
    ledgerLookup(vm, unnamed, revision) { vm.repository.onBills(unnamed) }?.let { heldOn[0]=it.value }
    val onBills = heldOn[0].orEmpty()
    // A work log's timed duration is kept at the end of its note.
    val notes = remember(project) { vm.repository.notes(project) }.readLedger(vm).orEmpty()
    val notesById = remember(notes) { notes.associateBy { it.id } }
    fun choose(key:String) {
        type=key
        // Supplier, category and similar criteria only describe bills, so leaving bills has to drop them.
        setFilter(if(key=="EXPENSE") filter.copy(status="ALL") else ExpenseFilter(query=filter.query,fromDate=filter.fromDate,toDate=filter.toDate,sort=filter.sort))
    }
    var selectedAudit by remember { mutableStateOf<AuditInfo?>(null) }
    val filters=buildList {
        if(filter.query.isNotBlank()) add("Search: ${filter.query}" to filter.copy(query=""))
        // Bills shows Unpaid with a chip; here it needs a filter of its own.
        if(filter.status=="OUTSTANDING") add("Unpaid bills" to filter.copy(status="ALL"))
        addAll(activeFilters(filter,{ id -> classes.firstOrNull { it.id==id }?.name ?: "Cost head" },{ id -> vendors.firstOrNull { it.id==id }?.name ?: "Supplier" }))
    }
    val extraType=activityTypes.firstOrNull { it.first==selectedType }?.takeIf { shown -> journalChips.none { it.first==shown.first } }
    val active=filters.size+if(extraType!=null) 1 else 0
    LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(bottom=24.dp)) {
        item(key="books") { header() }
        item(key="chips") { ChipStrip {
            FilterButton(active) { showFilters=true }
            journalChips.forEach { (key,label) -> PickChip(label,selectedType==key) { choose(key) } }
        } }
        if(active>0) item(key="active") { FlowRow(Modifier.fillMaxWidth().padding(horizontal=14.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            extraType?.let { (_,label,full) -> FilterPill(label,"Filter activities: $full") { choose("ALL") } }
            filters.forEach { (label,without) -> FilterPill(label,"Remove filter: $label") { setFilter(without) } }
            TextButton({ setFilter(ExpenseFilter());type="ALL" }) { Text("Clear filters") }
        } }
        // Cash and Plans ignore dates and search, so filtered payments and plans are totalled here.
        if(selectedType in setOf("INSTALMENT","PAYMENT") && complete && journalRows.isNotEmpty()) item(key="headline") {
            FlowRow(Modifier.fillMaxWidth().padding(start=22.dp,end=22.dp,top=8.dp),horizontalArrangement=Arrangement.spacedBy(8.dp),itemVerticalAlignment=Alignment.Bottom) {
                Headline(Money.sum(journalRows.mapNotNull { it.event.amountPaise }))
                Text(if(selectedType=="PAYMENT") "paid, less refunds" else "planned and unpaid",Modifier.padding(bottom=4.dp),color=WebColors.muted,style=MaterialTheme.typography.bodyLarge)
            }
        }
        error?.let { item(key="error") { Text(it,Modifier.padding(horizontal=22.dp,vertical=8.dp),color=MaterialTheme.colorScheme.error) } }
        if(!loading && journalRows.isEmpty()) item(key="empty") {
            if(active==0 && selectedType=="ALL") EmptyPanel("Nothing recorded yet","Add a bill or payment with the + button.")
            else EmptyPanel("No matching activity","Try different dates or a different filter.")
        }
        days.forEach { (label,entries) ->
            item(key="day-$label") { GroupLabel(label,warn=label=="Overdue") }
            itemsIndexed(entries,key={ _,entry -> "${entry.event.type}-${entry.event.id}" }) { index,entry ->
                val row=entry.event
                val place=Modifier.cardRow(index==0,index==entries.lastIndex)
                if(row.type=="AUDIT") Column(place) {
                    if(index>0) HorizontalDivider(color=WebColors.line)
                    EventRow(row) { selectedAudit=entry.audit }
                } else {
                    val photo=photosById[row.id]
                    // Decorative here: the row title already reads out the file name.
                    val file:(@Composable ()->Unit)?=if(row.type=="ATTACHMENT") { {
                        if(photo!=null) Box(Modifier.size(44.dp).clip(RoundedCornerShape(13.dp))) { AttachmentThumbnail(photo,files,44.dp,description=null) { FileLead() } } else FileLead()
                    } } else null
                    // Today's lines name only the payee; here the kind is said too.
                    val says=when(row.type) { "PAYMENT" -> "Payment, ${row.party.ifBlank { "no supplier" }}"; "NOTE" -> workSays(notesById[row.id]?.note); else -> null }
                    EnteredLine(row,bills[row.id],null,date.today,place,divider=index>0,says=says,lead=file,
                        paidOn=if(row.type=="PAYMENT") onBills[row.id] else null,selected=LocalOpen.current=="${row.type}/${row.id}") { detail(row.id,if(row.type=="ATTACHMENT") "DOCUMENT" else row.type) }
                }
            }
        }
        if (loading && previousPages.isNotEmpty()) item(key="more-loading") { Text("Loading more activity",Modifier.padding(16.dp)) }
        if (page.orEmpty().size > 75) item(key="more") { OutlinedButton({
            val last = page.orEmpty()[74].event
            previousPages = journalRows
            before = ActivityCursor(last.recordedAt, last.type, last.id)
        }, Modifier.fillMaxWidth().padding(16.dp)) { Text("Show 75 more") } }
        if(journalRows.isNotEmpty()) item(key="legend") { FlowRow(Modifier.fillMaxWidth().padding(start=24.dp,end=24.dp,top=16.dp),horizontalArrangement=Arrangement.spacedBy(18.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            listOf(RecordKind.BILL to "Bill, a cost",RecordKind.CASH to "Cash paid out",RecordKind.PLAN to "Plan, not money yet").forEach { (kind,label) ->
                Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) { RecordMark(kind,size=24.dp); Text(label,style=MaterialTheme.typography.titleSmall) }
            }
        } }
        item(key="count") { FlowRow(Modifier.fillMaxWidth().padding(start=24.dp,end=12.dp,top=8.dp),horizontalArrangement=Arrangement.SpaceBetween,itemVerticalAlignment=Alignment.CenterVertically) {
            Text(if (loading) "Loading activity" else "Showing ${journalRows.size} ${if (journalRows.size == 1) "record" else "records"}",color=WebColors.muted,style=MaterialTheme.typography.bodyMedium)
            TextButton({ actions.exportCsv(project) }) { Text("Export all CSV") }
        } }
    }
    if(showFilters) FilterSheet(vm,"Filter activity",filter,classes,error,date.today,
        // A new status covers more than one record type, so it must not stay narrowed by an earlier type chip.
        { if(it.status!=filter.status) type="ALL";setFilter(it) },{ showFilters=false },costHead=filter.status!="OVERDUE") {
        LedgerSearchBar("Search supplier, item, category, invoice or room...","Search activity",filter.query,{ setFilter(filter.copy(query=it.take(200))) })
        Column {
            Text("Show only",style=MaterialTheme.typography.titleMedium)
            FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                activityTypes.drop(1).forEach { (key,label,_) -> PickChip(label,selectedType==key) { choose(if(selectedType==key) "ALL" else key) } }
            }
        }
        Column {
            Text("Status",style=MaterialTheme.typography.titleMedium)
            FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                val status=filter.status.takeUnless { it in setOf("PAYMENT","BILLS") } ?: "ALL"
                activityStatuses.forEach { (key,label) -> PickChip(label,status==key) { if(filter.status!=key) type="ALL";setFilter(filter.copy(status=key)) } }
            }
        }
    }
    selectedAudit?.let { audit -> AlertDialog(onDismissRequest={selectedAudit=null},title={Text("Change log")},text={
        Column(Modifier.heightIn(max=450.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) { AuditChanges(audit) }
    },confirmButton={TextButton({selectedAudit=null}){Text("Close")}}) }
}

@Composable
internal fun FilterPill(label:String,description:String,remove:()->Unit) {
    InputChip(true,remove,{ Text(label,maxLines=1,overflow=TextOverflow.Ellipsis) },Modifier.semantics { contentDescription=description },shape=CircleShape,
        trailingIcon={ WebIcon("close",Modifier.size(16.dp),WebColors.ink) },border=null,
        colors=InputChipDefaults.inputChipColors(selectedContainerColor=WebColors.mint,selectedLabelColor=WebColors.ink))
}

/** Cost head and dates, shared by Bills and All; [extra] goes above them. [costHead] is off where the list has none. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FilterSheet(vm:LedgerViewModel,title:String,filter:ExpenseFilter,classes:List<ClassificationInfo>,error:String?,today:LocalDate,change:(ExpenseFilter)->Unit,close:()->Unit,costHead:Boolean=true,extra:@Composable ()->Unit={}) {
    val sheet=rememberModalBottomSheetState(skipPartiallyExpanded=true)
    val scope=rememberCoroutineScope()
    val state by vm.state.collectAsStateWithLifecycle()
    val totals=remember(state.projectId) { vm.repository.categoryTotals(state.projectId,"COST") }.readLedger(vm).orEmpty()
    // A merged or archived cost head is offered only while bills are still under it, or while it is the one picked.
    val heads=classes.filter { head -> head.id==filter.classificationId || head.kind=="COST_HEAD" && (!head.archived || totals.any { it.id==head.id && it.expenseCount>0 }) }
    ModalBottomSheet(onDismissRequest=close,sheetState=sheet,containerColor=Color.White) {
        Column(Modifier.fillMaxWidth().testTag("filters").imePadding().verticalScroll(rememberScrollState()).padding(start=20.dp,end=20.dp,bottom=20.dp),verticalArrangement=Arrangement.spacedBy(16.dp)) {
            Text(title,Modifier.semantics { heading() },style=MaterialTheme.typography.titleLarge)
            extra()
            if(costHead) Choice("Cost head",filter.classificationId,heads.map { it.id to classificationPath(it, classes) },{ change(filter.copy(classificationId=it.ifBlank { null },directClassification=false)) },modifier=Modifier.fillMaxWidth(),emptyLabel="All cost heads")
            Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text("Dates",style=MaterialTheme.typography.titleMedium)
                FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    listOf("This month" to today.withDayOfMonth(1),"Last 30 days" to today.minusDays(29),"This year" to today.withDayOfYear(1)).forEach { (label,from) ->
                        PickChip(label,filter.fromDate==from.toString() && filter.toDate==today.toString()) { change(filter.copy(fromDate=from.toString(),toDate=today.toString())) }
                    }
                }
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp),verticalAlignment=Alignment.Bottom) {
                    Box(Modifier.weight(1f)) { DateField("From",filter.fromDate,{ change(filter.copy(fromDate=it)) }) }
                    Box(Modifier.weight(1f)) { DateField("To",filter.toDate,{ change(filter.copy(toDate=it)) }) }
                }
                error?.let { Text(it,color=MaterialTheme.colorScheme.error) }
            }
            Button({ scope.launch { sheet.hide() }.invokeOnCompletion { close() } },Modifier.fillMaxWidth()) { Text("Show results") }
        }
    }
}

private val groupTabs = listOf("cost" to "Cost head","hierarchy" to "Stage","place" to "Place","vendor" to "Supplier","material" to "Material","nature" to "Kind of cost")
private val groupTops = mapOf("cost" to "All cost heads","hierarchy" to "All stages","place" to "All places","vendor" to "All suppliers","material" to "All materials","nature" to "All kinds of cost")
private val exploreSorts = listOf("highest" to "Highest cost", "lowest" to "Lowest cost", "name" to "Name A–Z")
private val searchScopes = listOf("ALL" to "All","EXPENSE" to "Bills","PAYMENT" to "Payments","PLAN" to "Plans","FILE" to "Documents","CATEGORY" to "Categories")
private fun scopeOf(type:String)=when(type){"EXPENSE"->"EXPENSE";"PAYMENT","REFUND","REVERSAL"->"PAYMENT";"INSTALMENT","COMMITMENT"->"PLAN";"ATTACHMENT"->"FILE";else->"OTHER"}

@Composable
internal fun LedgerSearchBar(label:String,placeholder:String,query:String,change:(String)->Unit,submit:()->Unit={}) {
    val focus=LocalFocusManager.current
    BasicTextField(query,change,Modifier.fillMaxWidth().semantics { contentDescription=label },
        singleLine=true,textStyle=MaterialTheme.typography.bodyLarge.copy(color=WebColors.ink),cursorBrush=SolidColor(WebColors.blue),
        keyboardOptions=KeyboardOptions(imeAction=ImeAction.Search),keyboardActions=KeyboardActions(onSearch={ submit(); focus.clearFocus() }),
        decorationBox={ input ->
            Row(Modifier.fillMaxWidth().heightIn(min=56.dp).background(Color.White,CircleShape).border(1.dp,WebColors.fieldBorder,CircleShape).padding(start=18.dp,end=6.dp),
                verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                WebIcon("search",tint=WebColors.muted)
                Box(Modifier.weight(1f)) {
                    if(query.isEmpty()) Text(placeholder,color=WebColors.muted,style=MaterialTheme.typography.bodyLarge,maxLines=1,overflow=TextOverflow.Ellipsis)
                    input()
                }
                if(query.isNotEmpty()) IconButton({ change("") }) { WebIcon("close",Modifier.semantics { contentDescription="Clear search" },WebColors.muted) }
            }
        })
}

/** Bill cost ranked by cost head, stage, place, supplier, material or kind of cost; a row opens the bills behind it. */
@Composable
internal fun LedgerGroups(vm:LedgerViewModel,nav:LedgerNav,change:(LedgerNav)->Unit,activity:(ExpenseFilter)->Unit,navigate:(String)->Unit,root:Boolean,header:@Composable ()->Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val project=state.projectId
    val tab=nav.group
    val parent=nav.parent
    val dimension=when(tab){"hierarchy"->"WORK";"place"->"PLACE";"vendor"->"SUPPLIER";"material"->"MATERIAL";else->"COST"}
    var sort by rememberSaveable(project) { mutableStateOf("highest") }
    var trend by rememberSaveable(project) { mutableStateOf("month") }
    val listState = rememberLazyListState()
    var navigatingLevel by remember { mutableStateOf(false) }
    fun level(id:String?) { change(nav.copy(parent=id)); navigatingLevel=true }
    val rows = remember(project,parent,dimension) { vm.repository.insights(project,parent,dimension) }.readLedger(vm)
    LaunchedEffect(parent, navigatingLevel, rows) {
        if (navigatingLevel && rows != null) {
            withFrameNanos { }
            listState.animateScrollToItem(2)
            navigatingLevel = false
        }
    }
    val classes = remember(project) { vm.repository.classifications(project) }.readLedger(vm) ?: return LedgerLoading(header)
    val monthly = remember(project) { vm.repository.monthly(project) }.readLedger(vm) ?: return LedgerLoading(header)
    val nature = remember(project) { vm.repository.costNature(project) }.readLedger(vm) ?: return LedgerLoading(header)
    val comparison=insightComparison(rows.orEmpty())
    var everyHead by rememberSaveable(project,parent) { mutableStateOf(false) }
    val archived=classes.filter { it.archived }.mapTo(HashSet()) { it.id }
    val (billed,unbilled)=exploreResults(rows.orEmpty(),"",sort,{it.name},{it.amountPaise}).filter { it.amountPaise>0 || tab=="cost" && it.id!=null && it.id !in archived }.partition { it.amountPaise>0 }
    // A project starts with many cost heads; the empty ones wait behind a button so the month chart stays near.
    val visibleRows=if(everyHead) exploreResults(billed+unbilled,"",sort,{it.name},{it.amountPaise}) else billed
    val visibleNature=exploreResults(nature,"",sort,{it.nature.ifBlank { "Unclassified / Legacy" }},{it.amountPaise})
    val byNature=tab=="nature"
    val natureTotal=Money.sum(nature.map{it.amountPaise})
    // System back climbs one level, then returns to the bill list; a screen opened just for this closes instead.
    BackHandler(enabled=parent!=null || root) { if(parent!=null) level(classes.firstOrNull { it.id==parent }?.parentId) else change(nav.copy(grouped=false)) }
    val cardPad=Modifier.padding(start=12.dp,end=12.dp,top=12.dp)
    LazyColumn(Modifier.fillMaxSize(),state=listState,contentPadding=PaddingValues(bottom=24.dp)) {
        item(key="books") { header() }
        item(key="chips") { ChipStrip { groupTabs.forEach { (key,label) -> PickChip(label,tab==key) { change(nav.copy(group=key,parent=null)) } } } }
        item(key="total") { Column(Modifier.fillMaxWidth().padding(start=22.dp,end=22.dp,top=10.dp),verticalArrangement=Arrangement.spacedBy(2.dp)) {
            // Each ancestor jumps straight back to its level.
            val trail=generateSequence(classes.firstOrNull { it.id==parent }) { c -> c.parentId?.let { pid -> classes.firstOrNull { it.id==pid } } }.take(classes.size).toList().asReversed()
            val crumbs=listOf<Pair<String?,String>>(null to groupTops.getValue(tab))+trail.map { it.id to it.name }
            if(parent!=null) AssistChip({ level(classes.firstOrNull { it.id==parent }?.parentId) },{ Text("‹ Back to previous level") },shape=CircleShape,
                border=AssistChipDefaults.assistChipBorder(enabled=true,borderColor=WebColors.line))
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),verticalAlignment=Alignment.CenterVertically) {
                crumbs.forEachIndexed { i,(id,name) ->
                    if(i>0) WebIcon("chevron",Modifier.size(16.dp),WebColors.muted)
                    if(i==crumbs.lastIndex) Text(name,Modifier.padding(start=if(i==0) 0.dp else 12.dp),color=WebColors.muted,style=MaterialTheme.typography.titleSmall)
                    else TextButton({ level(id) }) { Text(name,color=WebColors.blue) }
                }
            }
            if(byNature || rows!=null) Headline(if(byNature) natureTotal else comparison.totalPaise)
            Text("Recorded bills only. Cash and plans are not in this total.",color=WebColors.muted,style=MaterialTheme.typography.bodyMedium)
            if(narrowsBills(nav.filter)) Text("The filters set on Bills are not used here. These figures cover all bills in the project.",style=MaterialTheme.typography.bodyMedium)
        } }
        // One card, but drawn row by row: a project can have thousands of item names, and only the ones on screen are built.
        val count=if(byNature) visibleNature.size else visibleRows.size
        val offerEmpty=!byNature && !everyHead && unbilled.isNotEmpty()
        item(key="groups") { Column(Modifier.padding(top=12.dp).cardRow(true,count==0 && !offerEmpty).padding(top=14.dp,bottom=8.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,itemVerticalAlignment=Alignment.CenterVertically) {
                Text(if(!byNature && rows==null) "Loading…" else "$count ${if(count==1) "group" else "groups"}",color=WebColors.muted,style=MaterialTheme.typography.bodyMedium)
                val current=exploreSorts.first { it.first==sort }.second
                LedgerMenu(exploreSorts,sort,{ sort=it }) { open ->
                    AssistChip(open,{ Text(current) },Modifier.semantics { contentDescription="Sort by: $current" },shape=CircleShape,leadingIcon={ WebIcon("sort",Modifier.size(18.dp)) },
                        border=AssistChipDefaults.assistChipBorder(enabled=true,borderColor=WebColors.line))
                }
            }
            when {
                byNature -> if(nature.isEmpty()) EmptyPanel("Nothing recorded yet","Add a purchase or bill to see the cost breakdown.")
                rows == null -> Text("Loading this level…")
                rows.none {it.amountPaise>0} -> EmptyPanel("No recorded costs","Add a bill or classify an existing bill.")
            }
        } }
        fun bar(last:Boolean)=Modifier.cardRow(false,last).padding(bottom=if(last) 14.dp else 8.dp)
        if(byNature) itemsIndexed(visibleNature) { index,row -> Box(bar(index==visibleNature.lastIndex)) {
            CostBar(row.nature.ifBlank { "Unclassified / Legacy" },row.amountPaise,natureTotal) { activity(ExpenseFilter(costNature=row.nature.ifBlank {"Unclassified / Legacy"},postedOnly=true)) }
        } }
        else {
            itemsIndexed(visibleRows) { index,row -> Box(bar(index==visibleRows.lastIndex && !offerEmpty)) {
                CostBar(if(row.id==null && dimension=="COST") "No category yet" else row.name,row.amountPaise,comparison.totalPaise) {
                    if(row.id!=null && row.kind!="DIRECT_ALLOCATION" && dimension !in listOf("SUPPLIER","MATERIAL") && classes.any { it.parentId==row.id }) level(row.id)
                    else activity(when(dimension){"SUPPLIER"->ExpenseFilter(vendorId=row.id,missingVendor=row.id==null,postedOnly=true);"MATERIAL"->ExpenseFilter(materialName=row.name,postedOnly=true);else->if(row.id==null) ExpenseFilter(status=when(dimension){"WORK"->"UNCLASSIFIED_WORK";"PLACE"->"UNCLASSIFIED_PLACE";else->"UNCLASSIFIED"}) else ExpenseFilter(classificationId=row.id,directClassification=row.kind=="DIRECT_ALLOCATION")})
                }
            } }
            if(offerEmpty) item(key="empty-heads") { Box(bar(true)) { OutlinedButton({ everyHead=true },Modifier.fillMaxWidth()) {
                Text("Show ${unbilled.size} cost ${if(unbilled.size==1) "head" else "heads"} with no bills")
            } } }
        }
        if(tab in listOf("cost","hierarchy")) item(key="edit") { OutlinedButton({ navigate("categories") },cardPad.padding(horizontal=12.dp).fillMaxWidth()) { Text("Edit categories") } }
        if(!byNature && rows!=null) {
            if(tab !in listOf("cost","hierarchy")) item(key="chart") { WebCard(cardPad) { MonthlyCashChart(monthly) } }
            // Whole-project figures, so they stay off a drilled-in level whose total is smaller.
            else if(parent==null) item(key="chart") { WebCard(cardPad) {
                WebTabs(listOf("month" to "By month","total" to "Running total"),trend) { trend=it }
                if(trend=="month") MonthlyCashChart(monthly)
                else if(cumulativeCost(monthly).size<2) EmptyPanel("No trend yet","Record bills in two different months to see the running total.")
                else BudgetBurnUp(monthly,state.projects.firstOrNull { it.id==project }?.budgetPaise)
            } }
        }
    }
}

/** Searches the whole project. [recents] holds one search per line, newest first. */
@Composable
internal fun LedgerSearch(vm:LedgerViewModel,recents:String,setRecents:(String)->Unit,activity:(ExpenseFilter)->Unit,detail:(String,String)->Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val project=state.projectId
    var query by rememberSaveable(project) { mutableStateOf("") }
    var scope by rememberSaveable(project) { mutableStateOf("ALL") }
    val classes = remember(project) { vm.repository.classifications(project) }.readLedger(vm) ?: return StartupScreen("Loading saved records")
    var search by remember(project) { mutableStateOf(query.trim()) }
    LaunchedEffect(query) { if (query.isNotBlank()) delay(250); search = query.trim(); if (search.isEmpty()) scope="ALL" }
    val paths = remember(classes) { classificationPaths(classes) }
    // ponytail: the type chips filter the loaded page client-side; counts read "N+" while more exist. Add a recordType query if pages grow.
    var searchLimit by remember(project, search) { mutableIntStateOf(100) }
    val searchRows = remember(project, search, searchLimit) {
        if (search.isBlank()) flowOf(emptyList<ActivityRow>()) else vm.repository.activity(
            project, query = search, expenseFilter = ExpenseFilter(query = search, postedOnly = true), limit = searchLimit + 1)
    }.readLedger(vm)
    val matchingCategories = exploreResults(classes, search, "name", { paths.getValue(it.id) }, { 0L })
    val saved = remember(recents) { recents.split('\n').filter { it.isNotBlank() } }
    fun saveRecent(q:String) { val t=q.trim(); if(t.length>=2) setRecents((listOf(t)+saved.filter { !it.equals(t,true) }).take(6).joinToString("\n")) }
    // System back first clears the search, then leaves.
    BackHandler(enabled=query.isNotEmpty()) { query="" }
    val searching=search.isNotBlank()
    val results=searchRows.orEmpty()
    val scopeCounts=results.groupingBy { scopeOf(it.type) }.eachCount()
    val more=results.size>searchLimit
    val shown=(if(scope=="CATEGORY") emptyList() else if(scope=="ALL") results else results.filter { scopeOf(it.type)==scope }).take(searchLimit)
    val showCategories=scope=="ALL" || scope=="CATEGORY"
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.padding(horizontal=12.dp,vertical=6.dp)) { LedgerSearchBar("Search this project","Search bills, suppliers, invoices, categories",query,{ query=it.take(200) },{ saveRecent(query) }) }
        if(searching) ChipStrip {
            searchScopes.forEach { (key,label) ->
                val count=if(key=="ALL") results.size+matchingCategories.size else if(key=="CATEGORY") matchingCategories.size else scopeCounts[key] ?: 0
                // Fully loaded pages give exact counts; otherwise they are a floor.
                val suffix=if(searchRows==null) "" else " · $count${if(more && key!="CATEGORY") "+" else ""}"
                PickChip(label+suffix,scope==key) { scope=key }
            }
        } else if(saved.isNotEmpty()) ChipStrip {
            Text("Recent",color=WebColors.muted,style=MaterialTheme.typography.bodyMedium)
            saved.forEach { recent -> PickChip(recent,false) { query=recent } }
        }
        LazyColumn(Modifier.weight(1f),contentPadding=PaddingValues(bottom=24.dp)) {
            if (!searching) item(key="hint") { EmptyPanel("Search this project","Bills, payments, plans, files and categories.") }
            else {
                item(key="summary") {
                    val found=if(scope=="CATEGORY") matchingCategories.size else if(scope=="ALL") results.size+matchingCategories.size else shown.size
                    val atLeast=more && scope!="CATEGORY"
                    Text(if(searchRows==null) "Searching saved records…" else "$found${if(atLeast) "+" else ""} ${if(found==1 && !atLeast) "match" else "matches"} for “$search”",
                        Modifier.padding(horizontal=16.dp,vertical=8.dp),color=WebColors.muted,style=MaterialTheme.typography.bodyMedium)
                }
                if(searchRows!=null && shown.isEmpty() && (!showCategories || matchingCategories.isEmpty())) item(key="none") {
                    EmptyPanel("No matches", if(scope=="ALL") "Try a supplier, item, invoice number or category." else "Nothing in this group. Try All.")
                }
                if(shown.isNotEmpty()) item(key="rec-h") { Box(Modifier.padding(horizontal=16.dp,vertical=8.dp)) { Eyebrow("Records") } }
                items(shown,key={ "${it.type}-${it.id}" }) { row ->
                    EventRow(row,Modifier.padding(horizontal=16.dp),search) { saveRecent(search); detail(row.id,if(row.type=="ATTACHMENT") "DOCUMENT" else row.type) }
                }
                if(more && scope!="CATEGORY") item(key="more") { TextButton({ searchLimit += 100 },Modifier.padding(horizontal=16.dp)) { Text("Show more results") } }
                if(showCategories && matchingCategories.isNotEmpty()) {
                    item(key="cat-h") { Box(Modifier.padding(horizontal=16.dp,vertical=8.dp)) { Eyebrow("Categories") } }
                    // Capped: a one-letter search over a large catalog would otherwise list every match.
                    items(matchingCategories.take(50),key={ "cat-${it.id}" }) { category ->
                        Box(Modifier.padding(horizontal=16.dp)) { WebListRow(paths.getValue(category.id),"Category") { saveRecent(search); activity(ExpenseFilter(classificationId=category.id)) } }
                    }
                    if(matchingCategories.size>50) item(key="cat-more") { Text("${matchingCategories.size} matches. Type more to narrow the list.",Modifier.padding(16.dp),color=WebColors.muted) }
                }
            }
        }
    }
}

internal fun <T> exploreResults(rows: List<T>, query: String, sort: String, name: (T) -> String, amount: (T) -> Long): List<T> {
    val terms = query.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    val matches = rows.filter { row -> terms.all { name(row).contains(it, ignoreCase = true) } }
    val byName = compareBy<T> { name(it).lowercase() }
    return when (sort) {
        "lowest" -> matches.sortedWith(compareBy<T> { amount(it) }.then(byName))
        "name" -> matches.sortedWith(byName)
        else -> matches.sortedWith(compareByDescending<T> { amount(it) }.then(byName))
    }
}
