package com.constructioncost.nativeapp.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.constructioncost.nativeapp.domain.*
import com.constructioncost.nativeapp.platform.UiActions
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.text.style.TextAlign
import com.constructioncost.nativeapp.platform.files.AttachmentStore
import com.constructioncost.nativeapp.platform.files.AttachmentThumbnail
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

@Composable
internal fun WebHomeScreen(vm: LedgerViewModel,activity: (ExpenseFilter) -> Unit,detail: (String,String) -> Unit,navigate: (String) -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val project=state.projectId
    val date = rememberLedgerDate()
    val loadedSummary by key(project, date) { remember(project, date) { vm.repository.summary(project, date.today).catch { vm.storageFailure(it) } }.collectAsStateWithLifecycle<LedgerSummary?>(null) }
    val loadedPlans by remember(project) { vm.repository.instalments(project).catch { vm.storageFailure(it) } }.collectAsStateWithLifecycle<List<InstalmentRow>?>(null)
    val loadedCosts by remember(project) { vm.repository.insights(project,dimension="COST").catch { vm.storageFailure(it) } }.collectAsStateWithLifecycle<List<InsightRow>?>(null)
    val loadedCash by remember(project) { vm.repository.monthly(project).catch { vm.storageFailure(it) } }.collectAsStateWithLifecycle<List<MonthlyRow>?>(null)
    val photos = remember(project) { vm.repository.photos(project,6) }.readLedger(vm).orEmpty()
    val summary = loadedSummary ?: return StartupScreen("Loading project finances")
    val plans = loadedPlans ?: return StartupScreen("Loading project finances")
    val costs = loadedCosts ?: return StartupScreen("Loading project finances")
    val cash = loadedCash ?: return StartupScreen("Loading project finances")
    val context = LocalContext.current
    val files = remember(context, vm.repository) { AttachmentStore(context, vm.repository) }
    val unclassified=costs.firstOrNull { it.id==null }?.amountPaise ?: 0L
    val upcoming=plans.filter { !it.cancelled && it.outstandingPaise>0 }.sortedBy { it.dueDate }
    val overdue=upcoming.filter { it.dueDate<date.today.toString() }
    val overBudget=summary.budgetPaise?.takeIf { it>0 }?.let { summary.recordedPaise-it } ?: 0L
    val untouched=summary.billCount==0 && summary.paidPaise==0L && plans.isEmpty()
    val needs=listOf(overdue.isNotEmpty(),unclassified>0,overBudget>0).count { it }
    var trend by rememberSaveable { mutableStateOf("month") }
    // One column on phones, two or more when the window is wide enough.
    LazyVerticalStaggeredGrid(StaggeredGridCells.Adaptive(320.dp),Modifier.fillMaxSize().padding(horizontal=14.dp),contentPadding=PaddingValues(top=4.dp,bottom=24.dp),
        verticalItemSpacing=12.dp,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
        item(span=StaggeredGridItemSpan.FullLine) { Column(Modifier.padding(start=10.dp,end=10.dp,bottom=6.dp)) {
            Text("Project overview",color=WebColors.muted,style=MaterialTheme.typography.titleSmall)
            Text(when { untouched -> "Start with your first bill"; needs==0 -> "You're all caught up"; needs==1 -> "One thing needs you today"; needs==2 -> "Two things need you today"; else -> "Three things need you today" },
                Modifier.semantics { heading() },style=MaterialTheme.typography.headlineSmall)
        } }
        if(untouched) item { ActionCard("New project","Your ledger is empty",null,"Add a bill, a payment or a plan. You can attach photos and receipts as you go.","Add your first entry",false) { navigate("entry") } }
        overdue.firstOrNull()?.let { plan -> item { ActionCard(dueLabel(plan.dueDate,date.today),plan.title,plan.outstandingPaise,null,"Record the payment",true,
            if(overdue.size>1) "${overdue.size-1} more overdue, ${Money.format(Money.sum(overdue.drop(1).map { it.outstandingPaise }))}" to { activity(ExpenseFilter(status="OVERDUE")) } else null) {
            vm.preparePayment(instalment=plan) { navigate("entry-form") }
        } } }
        if(overBudget>0) item { NudgeCard("${Money.format(overBudget)} over budget","See where the cost went","Look") { navigate("explore") } }
        if(unclassified>0) item { NudgeCard("${Money.format(unclassified)} has no cost category","It is already in every total","Choose") { activity(ExpenseFilter(status="UNCLASSIFIED")) } }
        item { BudgetCard(summary,{ activity(ExpenseFilter(status=it)) },{ navigate("settings") }) }
        item { Surface(shape=RoundedCornerShape(28.dp),color=Color.White) { Column(Modifier.padding(vertical=8.dp)) {
            FigureRow("Money paid",summary.paidPaise,"All cash out, less refunds") { activity(ExpenseFilter(status="PAYMENT")) }
            if(summary.advancePaise!=0L) FigureRow("Advances to apply",summary.advancePaise,"Paid, not yet on a bill") { navigate("allocate") }
        } } }
        item { WebCard {
            val buckets=dueBuckets(upcoming,date.today)
            val soon=Money.sum(buckets.filter { !it.late }.map { it.amountPaise })
            Column {
                Text("Coming up",color=WebColors.muted,style=MaterialTheme.typography.titleSmall)
                Text(if(soon>0) "${Money.format(soon)} due in the next 4 weeks" else "Nothing due in the next 4 weeks",Modifier.semantics { heading() },style=MaterialTheme.typography.titleLarge)
            }
            if(buckets.any { it.amountPaise>0 }) DueChart(buckets)
            Column { upcoming.take(3).forEach { plan -> PlanRow(plan,date.today) { detail(plan.id,"INSTALMENT") } } }
            if(upcoming.isNotEmpty()) Text("Plans may overlap unpaid bills, so don't add the two together.",color=WebColors.muted,style=MaterialTheme.typography.bodySmall)
            OutlinedButton({ navigate("calendar") },Modifier.fillMaxWidth()) { Text("Payment calendar") }
        } }
        item { WebCard {
            WebTabs(listOf("month" to "By month","total" to "Running total"),trend) { trend=it }
            if(trend=="month") MonthlyCashChart(cash)
            else if(cumulativeCost(cash).size<2) EmptyPanel("No trend yet","Record bills in two different months to see the running total.")
            else BudgetBurnUp(cash,summary.budgetPaise)
        } }
        if(costs.any { it.amountPaise>0 }) item { WebCard {
            SectionHeading("Where the cost went","Explore costs") { navigate("explore") }
            Column(verticalArrangement=Arrangement.spacedBy(8.dp)) { costs.filter { it.amountPaise>0 }.sortedByDescending { it.amountPaise }.take(6).forEach { row ->
                CostBar(row.name,row.amountPaise,summary.recordedPaise) { activity(if(row.id==null) ExpenseFilter(status="UNCLASSIFIED") else ExpenseFilter(classificationId=row.id)) }
            } }
        } }
        if(photos.isNotEmpty()) item { WebCard {
            SectionHeading("Latest photos","View files") { navigate("documents") }
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                photos.forEach { photo ->
                    AttachmentThumbnail(photo,files,148.dp,Modifier.clip(RoundedCornerShape(22.dp)).background(WebColors.soft).clickable { detail(photo.id,"DOCUMENT") }) {
                        Text(photo.name,Modifier.padding(12.dp),color=WebColors.muted,style=MaterialTheme.typography.bodySmall,maxLines=4,overflow=TextOverflow.Ellipsis)
                    }
                }
            }
        } }
    }
}

/** The one thing to do next. [more] links to the rest when there are several. */
@Composable
private fun ActionCard(status:String,title:String,amountPaise:Long?,note:String?,action:String,urgent:Boolean,more:Pair<String,()->Unit>?=null,click:()->Unit) {
    val ink=if(urgent) WebColors.alertInk else Color.White
    val quiet=if(urgent) WebColors.alertText else WebColors.mint
    Surface(Modifier.fillMaxWidth(),shape=RoundedCornerShape(32.dp),color=if(urgent) WebColors.alert else WebColors.blue,contentColor=ink) {
        Column(Modifier.padding(20.dp),verticalArrangement=Arrangement.spacedBy(2.dp)) {
            Text(status,color=quiet,style=MaterialTheme.typography.titleSmall)
            FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,itemVerticalAlignment=Alignment.CenterVertically) {
                Text(title,Modifier.padding(end=12.dp),style=MaterialTheme.typography.titleLarge)
                amountPaise?.let { Text(Money.format(it),fontSize=26.sp,lineHeight=32.sp,fontWeight=FontWeight.Bold,letterSpacing=(-0.6).sp) }
            }
            note?.let { Text(it,color=quiet,style=MaterialTheme.typography.bodyLarge) }
            Button(click,Modifier.fillMaxWidth().padding(top=12.dp).heightIn(min=54.dp),shape=CircleShape,
                colors=ButtonDefaults.buttonColors(containerColor=if(urgent) WebColors.alertInk else WebColors.mint,contentColor=if(urgent) Color.White else WebColors.ink)) { Text(action,fontSize=17.sp) }
            more?.let { (label,open) -> TextButton(open,Modifier.align(Alignment.CenterHorizontally),colors=ButtonDefaults.textButtonColors(contentColor=quiet)) { Text(label) } }
        }
    }
}

@Composable
private fun NudgeCard(title:String,note:String,action:String,click:()->Unit) {
    Surface(Modifier.fillMaxWidth(),shape=RoundedCornerShape(28.dp),color=Color.White) {
        Row(Modifier.padding(start=20.dp,end=14.dp,top=14.dp,bottom=14.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) {
                Text(title,style=MaterialTheme.typography.titleMedium)
                Text(note,color=WebColors.muted,style=MaterialTheme.typography.bodyMedium)
            }
            OutlinedButton(click) { Text(action) }
        }
    }
}

@Composable
private fun FigureRow(label:String,amountPaise:Long,note:String,click:()->Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick=click).heightIn(min=60.dp).padding(horizontal=20.dp,vertical=8.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
        Column(Modifier.weight(1f)) {
            Text(label,style=MaterialTheme.typography.titleMedium)
            Text(note,color=WebColors.muted,style=MaterialTheme.typography.bodyMedium)
        }
        Text(Money.format(amountPaise),fontSize=18.sp,fontWeight=FontWeight.Bold)
        WebIcon("chevron",Modifier.size(18.dp),WebColors.muted)
    }
}

/** Budget position: the arc is the budget, filled by what is paid and what is still owed on recorded bills. */
@Composable
private fun BudgetCard(summary:LedgerSummary,bills:(String)->Unit,budget:()->Unit) {
    val limit=summary.budgetPaise?.takeIf { it>0 }
    val settled=Math.subtractExact(summary.recordedPaise,summary.outstandingPaise)
    Surface(Modifier.fillMaxWidth(),shape=RoundedCornerShape(32.dp),color=WebColors.blue,contentColor=Color.White) {
        Column(Modifier.padding(top=10.dp,bottom=18.dp),horizontalAlignment=Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth().clickable { bills("BILLS") }.padding(horizontal=20.dp,vertical=8.dp),verticalAlignment=Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Recorded cost",color=WebColors.mint,style=MaterialTheme.typography.titleSmall)
                    Text(Money.format(summary.recordedPaise),style=MaterialTheme.typography.titleLarge)
                }
                Text("${summary.billCount} ${if(summary.billCount==1) "bill" else "bills"}",color=WebColors.mint,style=MaterialTheme.typography.bodyMedium)
                WebIcon("chevron",Modifier.padding(start=6.dp).size(18.dp),WebColors.mint)
            }
            BudgetGauge(settled,summary.outstandingPaise,limit)
            // Both parts of the arc open their own list, so the legend doubles as the way in.
            FlowRow(Modifier.fillMaxWidth().padding(horizontal=14.dp),horizontalArrangement=Arrangement.spacedBy(8.dp),verticalArrangement=Arrangement.spacedBy(8.dp),
                maxItemsInEachRow=if(LocalDensity.current.fontScale>1.3f) 1 else 2) {
                GaugeKey(WebColors.gaugePaid,"Paid on bills",settled,Modifier.weight(1f)) { bills("PAYMENT") }
                GaugeKey(WebColors.gaugeUnpaid,"Unpaid bills",summary.outstandingPaise,Modifier.weight(1f)) { bills("OUTSTANDING") }
            }
            TextButton(budget,Modifier.padding(top=6.dp),colors=ButtonDefaults.textButtonColors(contentColor=WebColors.mint)) { Text(if(limit==null) "Set your budget" else "Edit budget") }
        }
    }
}

@Composable
private fun GaugeKey(color:Color,label:String,amountPaise:Long,modifier:Modifier,click:()->Unit) {
    Surface(onClick=click,modifier=modifier,shape=RoundedCornerShape(20.dp),color=Color.White.copy(alpha=.08f),contentColor=Color.White) {
        Column(Modifier.padding(horizontal=14.dp,vertical=10.dp)) {
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(12.dp).background(color,CircleShape))
                Text(label,color=WebColors.mint,style=MaterialTheme.typography.bodyMedium)
            }
            Text(Money.format(amountPaise),style=MaterialTheme.typography.titleMedium)
        }
    }
}

@Composable
private fun SectionHeading(title:String,action:String,click:()->Unit) {
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
        Text(title,Modifier.weight(1f).semantics { heading() },style=MaterialTheme.typography.titleLarge)
        TextButton(click,contentPadding=PaddingValues(start=12.dp)) { Text(action) }
    }
}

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

@Composable
private fun DateTile(iso:String,late:Boolean=false) {
    val day=runCatching { LocalDate.parse(iso) }.getOrNull()
    val ink=if(late) WebColors.alertText else WebColors.ink
    Column(Modifier.sizeIn(minWidth=50.dp,minHeight=52.dp).background(if(late) WebColors.alert else WebColors.blueSoft,RoundedCornerShape(18.dp)).padding(6.dp),
        verticalArrangement=Arrangement.Center,horizontalAlignment=Alignment.CenterHorizontally) {
        Text(day?.dayOfMonth?.toString() ?: "–",color=ink,fontSize=18.sp,lineHeight=20.sp,fontWeight=FontWeight.Bold)
        Text(day?.format(DateTimeFormatter.ofPattern("MMM")).orEmpty(),color=ink,fontSize=12.sp,lineHeight=15.sp,fontWeight=FontWeight.SemiBold)
    }
}

@Composable
private fun PlanRow(plan:InstalmentRow,today:LocalDate,click:()->Unit) {
    val late=plan.dueDate<today.toString()
    Row(Modifier.fillMaxWidth().clickable(onClick=click).padding(vertical=6.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
        DateTile(plan.dueDate,late)
        Column(Modifier.weight(1f)) {
            Text(plan.title,style=MaterialTheme.typography.titleMedium,maxLines=2,overflow=TextOverflow.Ellipsis)
            Text(dueLabel(plan.dueDate,today),color=if(late) WebColors.alertText else WebColors.muted,style=MaterialTheme.typography.bodyMedium)
        }
        Text(Money.format(plan.outstandingPaise),style=MaterialTheme.typography.titleMedium)
    }
}

@Composable
internal fun Eyebrow(label:String) { Text(label,color=WebColors.muted,style=MaterialTheme.typography.titleSmall) }

// One hue: rank is already shown by order and length, so colour must not imply separate identities.
@Composable
internal fun CostBar(label:String,amount:Long,total:Long,click:()->Unit) {
    val fraction=if(total>0) (amount.toDouble()/total).toFloat().coerceIn(0f,1f) else 0f
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(WebColors.soft).clickable(onClick=click)) {
        Box(Modifier.matchParentSize()) { Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().background(WebColors.mint,RoundedCornerShape(18.dp))) }
        Row(Modifier.fillMaxWidth().heightIn(min=54.dp).padding(horizontal=16.dp,vertical=8.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
            Text(label,Modifier.weight(1f),style=MaterialTheme.typography.titleSmall)
            if(total>0) Text("${insightSharePercent(amount,total)}%",color=WebColors.muted,style=MaterialTheme.typography.bodyMedium)
            Text(Money.format(amount),style=MaterialTheme.typography.titleMedium)
        }
    }
}

@Composable
private fun ShareBar(amount:Long,total:Long,height:androidx.compose.ui.unit.Dp) {
    val fraction=if(total>0) (amount.toDouble()/total).toFloat().coerceIn(0f,1f) else 0f
    Row(Modifier.fillMaxWidth().height(height).clip(CircleShape).background(Color.White),horizontalArrangement=Arrangement.spacedBy(2.dp)) {
        if(fraction>0f) Box(Modifier.weight(fraction).fillMaxHeight().background(WebColors.chart[0]))
        if(fraction<1f) Box(Modifier.weight(1f-fraction).fillMaxHeight().background(WebColors.chart[1]))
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
private fun billState(bill:ExpenseRow)=when { bill.outstandingPaise<=0L -> "Paid"; bill.settledPaise>0 -> "${Money.format(bill.outstandingPaise)} due"; else -> "Unpaid" }

@Composable
private fun EventRow(row:ActivityRow,modifier:Modifier=Modifier,highlight:String="",photo:AttachmentInfo?=null,files:AttachmentStore?=null,bill:ExpenseRow?=null,today:LocalDate?=null,click:()->Unit) {
    if(row.type=="AUDIT") {
        Row(modifier.fillMaxWidth().clickable(onClick=click).heightIn(min=52.dp).padding(vertical=8.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(14.dp)) {
            WebIcon("time",Modifier.size(20.dp),WebColors.muted)
            Text(highlighted(row.title,highlight),Modifier.weight(1f),style=MaterialTheme.typography.titleSmall)
            Text(shortDate(row.date),color=WebColors.muted,style=MaterialTheme.typography.bodySmall)
        }
        return
    }
    val late=today!=null && row.type=="INSTALMENT" && (row.amountPaise ?: 0L)>0 && row.date<today.toString()
    Row(modifier.fillMaxWidth().clickable(onClick=click).padding(vertical=10.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(14.dp)) {
        when {
            // Decorative here: the row title already reads out the file name.
            photo!=null && files!=null -> Box(Modifier.size(52.dp).clip(RoundedCornerShape(18.dp)).background(WebColors.blueSoft),contentAlignment=Alignment.Center) {
                AttachmentThumbnail(photo,files,52.dp,description=null) { WebIcon("documents") } }
            row.type in setOf("ATTACHMENT","NOTE") -> Box(Modifier.size(52.dp).background(WebColors.blueSoft,RoundedCornerShape(18.dp)),contentAlignment=Alignment.Center) { WebIcon(if(row.type=="NOTE") "labour" else "documents",Modifier.size(24.dp)) }
            else -> DateTile(row.date,late)
        }
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(2.dp)) {
            Text(highlighted(if(row.title==row.type) eventLabel(row.type) else row.title,highlight),style=MaterialTheme.typography.titleMedium)
            Text(highlighted(listOf(eventLabel(row.type),row.party).filter { it.isNotBlank() }.joinToString(" · "),highlight),color=WebColors.muted,style=MaterialTheme.typography.bodyMedium)
            // Only a part-paid bill gets a bar: it shows how far along the settlement is.
            if(bill!=null && bill.settledPaise>0 && bill.outstandingPaise>0) Box(Modifier.padding(top=4.dp,end=8.dp)) { ShareBar(bill.settledPaise,bill.amountPaise,6.dp) }
        }
        Column(horizontalAlignment=Alignment.End,verticalArrangement=Arrangement.spacedBy(2.dp)) {
            row.amountPaise?.let { Text(Money.format(it),style=MaterialTheme.typography.titleMedium) }
            val note=when { bill!=null -> billState(bill); row.type=="INSTALMENT" && row.amountPaise==0L -> "Closed"; row.type=="INSTALMENT" && today!=null -> dueLabel(row.date,today); else -> null }
            note?.let { Text(it,color=if(late || bill!=null && bill.outstandingPaise>0) WebColors.alertText else WebColors.muted,style=MaterialTheme.typography.bodyMedium) }
        }
    }
}

private fun eventLabel(type:String)=when(type){"EXPENSE"->"Bill";"PAYMENT"->"Payment";"INSTALMENT"->"Planned";"COMMITMENT"->"Contract";"NOTE"->"Work log";"ATTACHMENT"->"File added";"AUDIT"->"Change log";else->type.lowercase().replaceFirstChar { it.uppercase() }}

// Key, chip text, full name read out by TalkBack.
private val activityTabs = listOf("ALL" to "All","UNPAID" to "Unpaid","INSTALMENT" to "Planned","PAYMENT" to "Paid")
private val activityTypes = listOf(Triple("ALL","All","All activity"),Triple("UNPAID","Unpaid","Unpaid bills"),Triple("EXPENSE","Bills","Bills and purchases"),Triple("PAYMENT","Payments","Payments"),Triple("INSTALMENT","Plans","Planned payments"),
    Triple("COMMITMENT","Contracts","Contracts"),Triple("NOTE","Work log","Work log"),Triple("ATTACHMENT","Documents","Files"),Triple("AUDIT","Changes","Change logs"))
private val activityStatuses = listOf("ALL" to "Any status","OUTSTANDING" to "Unpaid bills","UNCLASSIFIED" to "Unclassified bills","OVERDUE" to "Overdue planned payments","SETTLED" to "Settled bills / plans")

/** Every criterion narrowing the list, paired with the filter that remains once it is removed. */
internal fun activeFilters(filter:ExpenseFilter,className:(String)->String,vendorName:(String)->String):List<Pair<String,ExpenseFilter>> = buildList {
    // These three are already shown by the selected tab or type.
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
    val (late,next)=open.sortedBy { it.event.date }.partition { it.event.date<today.toString() }
    return listOf("Overdue" to late,"Due next" to next,"Closed" to closed.sortedByDescending { it.event.date }).filter { it.second.isNotEmpty() }
}

/** Groups by the day a record was entered, the journal's own order; a backdated bill stays under the day it was added. */
internal fun journalDays(rows:List<JournalRow>,date:LedgerDate):List<Pair<String,List<JournalRow>>> =
    rows.groupBy { Instant.ofEpochMilli(it.event.recordedAt).atZone(date.zone).toLocalDate() }.map { (day,entries) ->
        (when(day) { date.today->"Added today"; date.today.minusDays(1)->"Added yesterday"; else->"Added ${shortDate(day.toString())}" }) to entries
    }

@Composable
internal fun WebActivityScreen(vm:LedgerViewModel,filter:ExpenseFilter,setFilter:(ExpenseFilter)->Unit,detail:(String,String)->Unit,actions:UiActions) {
    val state by vm.state.collectAsStateWithLifecycle()
    val project=state.projectId
    var type by rememberSaveable(project) { mutableStateOf("ALL") }
    var showFilters by rememberSaveable(project) { mutableStateOf(false) }
    val eventStatuses=setOf("PAYMENT","BILLS","OVERDUE","SETTLED")
    var query by remember(project) { mutableStateOf(filter.query) }
    LaunchedEffect(filter.query) { if (filter.query.isNotEmpty()) delay(250); if (filter.query.length<=200) query=filter.query }
    val expenseFilter=filter.copy(query=query,status=if(filter.status=="SETTLED") "PAID" else if(filter.status in eventStatuses) "ALL" else filter.status,postedOnly=true)
    val error=when {
        filter.query.length>200 -> "Search must be 200 characters or less."
        filter.fromDate.isNotBlank() && runCatching { LocalDate.parse(filter.fromDate) }.isFailure -> "Enter a valid from date."
        filter.toDate.isNotBlank() && runCatching { LocalDate.parse(filter.toDate) }.isFailure -> "Enter a valid to date."
        filter.fromDate.isNotBlank() && filter.toDate.isNotBlank() && filter.fromDate>filter.toDate -> "From date must be before to date."
        else -> null
    }
    val classes = remember(project) { vm.repository.classifications(project).catch { vm.storageFailure(it) } }.readLedger(vm) ?: return StartupScreen("Loading saved records")
    val vendors = remember(project) { vm.repository.vendors(project) }.readLedger(vm).orEmpty()
    val photos = remember(project) { vm.repository.photos(project) }.readLedger(vm).orEmpty()
    val photosById = remember(photos) { photos.associateBy { it.id } }
    val context = LocalContext.current
    val files = remember(context, vm.repository) { AttachmentStore(context, vm.repository) }
    val billOnly=filter.status !in setOf("ALL","PAYMENT","OVERDUE","SETTLED") || filter.classificationId!=null || filter.vendorId!=null || filter.missingVendor || filter.materialName!=null || filter.costNature!=null
    val selectedType=if(filter.status=="PAYMENT") "PAYMENT" else if(filter.status=="OVERDUE") "INSTALMENT" else if(billOnly) "EXPENSE" else type
    val showTotals=selectedType in setOf("ALL","EXPENSE")
    val totals by key(project,expenseFilter,error,showTotals) {
        remember(project,expenseFilter,error,showTotals) { if(error==null && showTotals) vm.repository.filteredExpenseSummary(project,expenseFilter).catch { vm.storageFailure(it) } else flowOf(null) }.collectAsStateWithLifecycle<ExpenseSummary?>(null)
    }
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
    // ponytail: settlement for the 500 newest matching bills; older rows simply show their amount without a state.
    val bills = remember(project, expenseFilter, error, showTotals) { if (error == null && showTotals) vm.repository.expenses(project, expenseFilter, 500) else flowOf(emptyList()) }.readLedger(vm).orEmpty()
    val billsById = remember(bills) { bills.associateBy { it.id } }
    val tab = if(filter.status=="OUTSTANDING") "UNPAID" else selectedType.takeIf { it in setOf("ALL","INSTALMENT","PAYMENT") }.orEmpty()
    fun choose(key:String) {
        type=if(key=="UNPAID") "EXPENSE" else key
        // Supplier, category and similar criteria only describe bills, so leaving bills has to drop them.
        setFilter(when(key) { "UNPAID" -> filter.copy(status="OUTSTANDING"); "EXPENSE" -> filter.copy(status="ALL"); else -> ExpenseFilter(query=filter.query,fromDate=filter.fromDate,toDate=filter.toDate,sort=filter.sort) })
    }
    var selectedAudit by remember { mutableStateOf<AuditInfo?>(null) }
    val filters=activeFilters(filter,{ id -> classes.firstOrNull { it.id==id }?.name ?: "Cost head" },{ id -> vendors.firstOrNull { it.id==id }?.name ?: "Supplier" })
    val active=filters.size+if(tab.isEmpty()) 1 else 0
    Column(Modifier.fillMaxSize()) {
        // Outside the list: a sticky header would cover the row that focus or a screen reader scrolls to.
        Row(Modifier.fillMaxWidth().padding(start=14.dp,end=14.dp,top=6.dp,bottom=8.dp),horizontalArrangement=Arrangement.spacedBy(8.dp),verticalAlignment=Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { LedgerSearchBar("Search supplier, item, category, invoice or room...","Search activity",filter.query,{ setFilter(filter.copy(query=it)) }) }
            BadgedBox({ if(active>0) Badge(containerColor=WebColors.alertInk,contentColor=Color.White) { Text("$active") } }) {
                Surface(onClick={ showFilters=true },modifier=Modifier.size(56.dp).semantics { contentDescription=if(active==0) "Filters" else "Filters, $active active" },
                    shape=CircleShape,color=if(active==0) Color.White else WebColors.mint) {
                    Box(contentAlignment=Alignment.Center) { WebIcon("filter") }
                }
            }
        }
        LazyColumn(Modifier.weight(1f),contentPadding=PaddingValues(bottom=24.dp)) {
            item(key="types") { WebTabs(activityTabs,tab,Modifier.padding(horizontal=14.dp),{ key -> if(key==tab) "Filter activities: ${activityTypes.first { it.first==key }.third}" else null }) { choose(it) } }
            if(active>0) item(key="active") { FlowRow(Modifier.fillMaxWidth().padding(start=14.dp,end=14.dp,top=8.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                if(tab.isEmpty()) activityTypes.first { it.first==selectedType }.let { (_,label,full) -> FilterPill(label,"Filter activities: $full") { choose("ALL") } }
                filters.forEach { (label,without) -> FilterPill(label,"Remove filter: $label") { setFilter(without) } }
                TextButton({ setFilter(ExpenseFilter());type="ALL" }) { Text("Clear filters") }
            } }
            error?.let { item(key="error") { Text(it,Modifier.padding(horizontal=16.dp,vertical=8.dp),color=MaterialTheme.colorScheme.error) } }
            item(key="summary") { Column(Modifier.fillMaxWidth().padding(start=24.dp,end=12.dp,top=16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                val verifiedTotals = totals.takeIf { error==null && showTotals }
                val headline = when {
                    tab=="UNPAID" -> verifiedTotals?.let { it.outstandingPaise to "still to pay" }
                    tab in setOf("INSTALMENT","PAYMENT") && complete && journalRows.isNotEmpty() -> Money.sum(journalRows.mapNotNull { it.event.amountPaise }) to if(tab=="PAYMENT") "paid, before refunds" else "planned and unpaid"
                    else -> null
                }
                headline?.let { (amount,note) -> FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp),itemVerticalAlignment=Alignment.Bottom) {
                    Text(Money.format(amount),style=MaterialTheme.typography.headlineSmall)
                    Text(note,Modifier.padding(bottom=4.dp),color=WebColors.muted,style=MaterialTheme.typography.bodyLarge)
                } }
                if(verifiedTotals!=null && verifiedTotals.recordedPaise>0) Box(Modifier.padding(end=12.dp)) { ShareBar(verifiedTotals.settledPaise,verifiedTotals.recordedPaise,12.dp) }
                if(showTotals) {
                    if (verifiedTotals != null) FlowRow(horizontalArrangement=Arrangement.spacedBy(16.dp)) {
                        Text("Bill cost ${Money.format(verifiedTotals.recordedPaise)}",style=MaterialTheme.typography.titleSmall)
                        Text("Bill unpaid ${Money.format(verifiedTotals.outstandingPaise)}",color=WebColors.alertText,style=MaterialTheme.typography.titleSmall)
                    } else if (error == null) Text("Loading bill totals", color=WebColors.muted,style=MaterialTheme.typography.bodyMedium)
                }
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Text(if (loading) "Loading activity" else "Showing ${journalRows.size} ${if (journalRows.size == 1) "record" else "records"}",Modifier.weight(1f),color=WebColors.muted,style=MaterialTheme.typography.bodyMedium)
                    TextButton({ actions.exportCsv(project) }) { Text("Export all CSV") }
                }
            } }
            if(!loading && journalRows.isEmpty()) item(key="empty") { EmptyPanel("No matching activity","Try different dates or a different filter.") }
            days.forEach { (label,entries) ->
                item(key="day-$label") { Text(label,Modifier.padding(start=24.dp,end=24.dp,top=12.dp,bottom=8.dp).semantics { heading() },color=if(label=="Overdue") WebColors.alertText else WebColors.muted,style=MaterialTheme.typography.titleSmall) }
                items(entries,key={ "${it.event.type}-${it.event.id}" }) { entry ->
                    val row=entry.event
                    val top=if(entry===entries.first()) 28.dp else 0.dp
                    val bottom=if(entry===entries.last()) 28.dp else 0.dp
                    EventRow(row,Modifier.padding(horizontal=14.dp).clip(RoundedCornerShape(top,top,bottom,bottom)).background(Color.White).padding(start=14.dp,end=18.dp,top=if(entry===entries.first()) 6.dp else 0.dp,bottom=if(entry===entries.last()) 6.dp else 0.dp),query,photosById[row.id],files,billsById[row.id]?.takeIf { row.type=="EXPENSE" },date.today) {
                        if(row.type=="AUDIT") selectedAudit=entry.audit else detail(row.id,if(row.type=="ATTACHMENT") "DOCUMENT" else row.type)
                    }
                }
            }
            if (loading && previousPages.isNotEmpty()) item(key="more-loading") { Text("Loading more activity",Modifier.padding(16.dp)) }
            if (page.orEmpty().size > 75) item(key="more") { OutlinedButton({
                val last = page.orEmpty()[74].event
                previousPages = journalRows
                before = ActivityCursor(last.recordedAt, last.type, last.id)
            }, Modifier.fillMaxWidth().padding(16.dp)) { Text("Show 75 more") } }
        }
    }
    // A new status covers more than one record type, so it must not stay narrowed by an earlier type chip.
    if(showFilters) ActivityFilterSheet(filter,selectedType,::choose,classes,error,date.today,{ if(it.status!=filter.status) type="ALL";setFilter(it) }) { showFilters=false }
    selectedAudit?.let { audit -> AlertDialog(onDismissRequest={selectedAudit=null},title={Text("Change log")},text={
        Column(Modifier.heightIn(max=450.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) { AuditChanges(audit) }
    },confirmButton={TextButton({selectedAudit=null}){Text("Close")}}) }
}

@Composable
private fun FilterPill(label:String,description:String,remove:()->Unit) {
    InputChip(true,remove,{ Text(label,maxLines=1,overflow=TextOverflow.Ellipsis) },Modifier.semantics { contentDescription=description },shape=CircleShape,
        trailingIcon={ WebIcon("close",Modifier.size(16.dp),WebColors.ink) },border=null,
        colors=InputChipDefaults.inputChipColors(selectedContainerColor=WebColors.mint,selectedLabelColor=WebColors.ink))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ActivityFilterSheet(filter:ExpenseFilter,type:String,choose:(String)->Unit,classes:List<ClassificationInfo>,error:String?,today:LocalDate,change:(ExpenseFilter)->Unit,close:()->Unit) {
    val sheet=rememberModalBottomSheetState(skipPartiallyExpanded=true)
    val scope=rememberCoroutineScope()
    ModalBottomSheet(onDismissRequest=close,sheetState=sheet,containerColor=Color.White) {
        Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(start=20.dp,end=20.dp,bottom=20.dp),verticalArrangement=Arrangement.spacedBy(16.dp)) {
            Text("Filter activity",Modifier.semantics { heading() },style=MaterialTheme.typography.titleLarge)
            Column {
                Text("Show only",style=MaterialTheme.typography.titleMedium)
                FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    activityTypes.filter { (key) -> activityTabs.none { it.first==key } }.forEach { (key,label,_) -> ExploreChip(label,type==key && filter.status!="OUTSTANDING") { choose(if(type==key) "ALL" else key) } }
                }
            }
            Column {
                Text("Status",style=MaterialTheme.typography.titleMedium)
                FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    val status=filter.status.takeUnless { it in setOf("PAYMENT","BILLS") } ?: "ALL"
                    activityStatuses.forEach { (key,label) -> ExploreChip(label,status==key) { change(filter.copy(status=key)) } }
                }
            }
            Choice("Cost head",filter.classificationId,classes.filter { it.kind=="COST_HEAD" || it.id==filter.classificationId }.map { it.id to classificationPath(it, classes) },{ change(filter.copy(classificationId=it.ifBlank { null })) },modifier=Modifier.fillMaxWidth(),emptyLabel="All cost heads")
            Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text("Dates",style=MaterialTheme.typography.titleMedium)
                FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    listOf("This month" to today.withDayOfMonth(1),"Last 30 days" to today.minusDays(29),"This year" to today.withDayOfYear(1)).forEach { (label,from) ->
                        ExploreChip(label,filter.fromDate==from.toString() && filter.toDate==today.toString()) { change(filter.copy(fromDate=from.toString(),toDate=today.toString())) }
                    }
                }
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp),verticalAlignment=Alignment.Bottom) {
                    Box(Modifier.weight(1f)) { DateField("From",filter.fromDate,{ change(filter.copy(fromDate=it)) },compact=true) }
                    Box(Modifier.weight(1f)) { DateField("To",filter.toDate,{ change(filter.copy(toDate=it)) },compact=true) }
                }
                error?.let { Text(it,color=MaterialTheme.colorScheme.error) }
            }
            Button({ scope.launch { sheet.hide() }.invokeOnCompletion { close() } },Modifier.fillMaxWidth()) { Text("Show results") }
        }
    }
}

private val exploreTabs = listOf("cost" to "Cost Heads","nature" to "Cost Nature","hierarchy" to "Stages & materials","work" to "Work stage","place" to "Location","vendor" to "Supplier","material" to "Material","calendar" to "Calendar")
private val exploreSorts = listOf("highest" to "Highest cost", "lowest" to "Lowest cost", "name" to "Name A–Z")
private val searchScopes = listOf("ALL" to "All","EXPENSE" to "Bills","PAYMENT" to "Payments","PLAN" to "Plans","FILE" to "Documents","CATEGORY" to "Categories")
private fun scopeOf(type:String)=when(type){"EXPENSE"->"EXPENSE";"PAYMENT","REFUND","REVERSAL"->"PAYMENT";"INSTALMENT","COMMITMENT"->"PLAN";"ATTACHMENT"->"FILE";else->"OTHER"}

@Composable
private fun ExploreChip(label:String,selected:Boolean,description:String?=null,click:()->Unit) {
    FilterChip(selected,click,{ Text(label) },Modifier.then(if(description!=null) Modifier.semantics { contentDescription=description } else Modifier),shape=CircleShape,
        colors=FilterChipDefaults.filterChipColors(containerColor=Color.White,labelColor=WebColors.ink,selectedContainerColor=WebColors.blue,selectedLabelColor=Color.White),
        border=FilterChipDefaults.filterChipBorder(enabled=true,selected=selected,borderColor=WebColors.track,selectedBorderColor=Color.Transparent))
}

@Composable
private fun LedgerSearchBar(label:String,placeholder:String,query:String,change:(String)->Unit,submit:()->Unit={},focused:(Boolean)->Unit={}) {
    val focus=LocalFocusManager.current
    BasicTextField(query,change,Modifier.fillMaxWidth().semantics { contentDescription=label }.onFocusChanged { focused(it.isFocused) },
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

@Composable
private fun ExploreSortMenu(sort:String,choose:(String)->Unit) {
    var open by remember { mutableStateOf(false) }
    val current=exploreSorts.first { it.first==sort }.second
    Box {
        AssistChip({ open=true },{ Text(current) },Modifier.semantics { contentDescription="Sort by: $current" },shape=CircleShape,leadingIcon={ WebIcon("sort",Modifier.size(18.dp)) },
            border=AssistChipDefaults.assistChipBorder(enabled=true,borderColor=WebColors.line))
        DropdownMenu(open,{ open=false }) {
            exploreSorts.forEach { (key,label) -> DropdownMenuItem({ Text(label,fontWeight=if(key==sort) FontWeight.Bold else FontWeight.Normal) },{ choose(key); open=false }) }
        }
    }
}

@Composable
private fun ExploreHero(totalPaise:Long,caption:String,detail:String) {
    Surface(Modifier.fillMaxWidth(),shape=RoundedCornerShape(24.dp),color=WebColors.teal,contentColor=Color.White) {
        Column(Modifier.padding(horizontal=18.dp,vertical=16.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
            Text(caption,color=Color(0xFFD1E6DC),fontSize=12.sp,fontWeight=FontWeight.SemiBold)
            // Shrink rather than wrap or clip: a split or cut total reads as a different amount.
            Text(Money.format(totalPaise),fontWeight=FontWeight.Bold,letterSpacing=(-0.7).sp,maxLines=1,softWrap=false,autoSize=TextAutoSize.StepBased(minFontSize=14.sp,maxFontSize=32.sp))
            if(detail.isNotBlank()) Text(detail,color=Color(0xFFD1E6DC),fontSize=13.sp)
        }
    }
}

@Composable
internal fun WebExploreScreen(vm:LedgerViewModel,activity:(ExpenseFilter)->Unit,detail:(String,String)->Unit,navigate:(String)->Unit,initialTab:String="cost",enableReminders:(()->Unit)?=null) {
    val state by vm.state.collectAsStateWithLifecycle()
    val project=state.projectId
    var tab by rememberSaveable(project,initialTab) { mutableStateOf(initialTab) }
    var dimension by rememberSaveable(project) { mutableStateOf("COST") }
    var parent by rememberSaveable(project) { mutableStateOf<String?>(null) }
    // One query for every view: search covers the whole project, so switching "Explore by" must not drop it.
    var levelQuery by rememberSaveable(project) { mutableStateOf("") }
    var scope by rememberSaveable(project) { mutableStateOf("ALL") }
    var recentRaw by rememberSaveable(project) { mutableStateOf("") }
    var sort by rememberSaveable(project) { mutableStateOf("highest") }
    var searchFocused by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    var navigatingLevel by remember { mutableStateOf(false) }
    @Composable fun Header() {
        Column(Modifier.padding(top=16.dp,bottom=8.dp),verticalArrangement=Arrangement.spacedBy(14.dp)) {
            Box(Modifier.padding(horizontal=16.dp)) { PageHeading("Cost explorer","") }
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal=16.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                exploreTabs.forEach { (key,label) ->
                    ExploreChip(label,tab==key,if(tab==key) "Explore by: $label" else null) {
                        tab=key;parent=null;dimension=when(key){"cost"->"COST";"place"->"PLACE";"vendor"->"SUPPLIER";"material"->"MATERIAL";else->"WORK"}
                    }
                }
            }
        }
    }
    if(tab=="calendar") {
        CalendarScreen(vm,{navigate("entry-form")},detail,{ Header() },enableReminders)
        return
    }
    val rows = remember(project,parent,dimension) { vm.repository.insights(project,parent,dimension) }.readLedger(vm)
    LaunchedEffect(parent, navigatingLevel, rows) {
        if (navigatingLevel && rows != null) {
            withFrameNanos { }
            listState.animateScrollToItem(1)
            navigatingLevel = false
        }
    }
    val classes = remember(project) { vm.repository.classifications(project) }.readLedger(vm) ?: return StartupScreen("Loading saved records")
    val monthly = remember(project) { vm.repository.monthly(project) }.readLedger(vm) ?: return StartupScreen("Loading saved records")
    val nature = remember(project) { vm.repository.costNature(project) }.readLedger(vm) ?: return StartupScreen("Loading saved records")
    val comparison=insightComparison(rows.orEmpty())
    val visibleRows=exploreResults(rows.orEmpty(),"",sort,{it.name},{it.amountPaise}).filter { it.amountPaise>0 || tab=="cost" }
    val visibleNature=exploreResults(nature,"",sort,{it.nature.ifBlank { "Unclassified / Legacy" }},{it.amountPaise})
    var search by remember(project) { mutableStateOf(levelQuery.trim()) }
    LaunchedEffect(levelQuery) { if (levelQuery.isNotBlank()) delay(250); search = levelQuery.trim(); if (search.isEmpty()) scope="ALL" }
    val paths = remember(classes) { classificationPaths(classes) }
    // ponytail: the type chips filter the loaded page client-side; counts read "N+" while more exist. Add a recordType query if pages grow.
    var searchLimit by remember(project, search) { mutableIntStateOf(100) }
    val searchRows = remember(project, search, searchLimit) {
        if (search.isBlank()) flowOf(emptyList<ActivityRow>()) else vm.repository.activity(
            project, query = search, expenseFilter = ExpenseFilter(query = search), limit = searchLimit + 1)
    }.readLedger(vm)
    val matchingCategories = exploreResults(classes, search, "name", { paths.getValue(it.id) }, { 0L })
    val recents = remember(recentRaw) { recentRaw.split('\n').filter { it.isNotBlank() } }
    fun saveRecent(q:String) { val t=q.trim(); if(t.length>=2) recentRaw=(listOf(t)+recents.filter { !it.equals(t,true) }).take(6).joinToString("\n") }
    // System back first clears a search, then climbs one level, and only then leaves the screen.
    BackHandler(enabled=levelQuery.isNotEmpty() || parent!=null) {
        if(levelQuery.isNotEmpty()) levelQuery="" else { parent=classes.firstOrNull { it.id==parent }?.parentId; navigatingLevel=true }
    }
    val cardPad=Modifier.padding(start=16.dp,end=16.dp,top=16.dp)
    val searching=search.isNotBlank()
    val results=searchRows.orEmpty()
    val scopeCounts=results.groupingBy { scopeOf(it.type) }.eachCount()
    val more=results.size>searchLimit
    val shown=(if(scope=="CATEGORY") emptyList() else if(scope=="ALL") results else results.filter { scopeOf(it.type)==scope }).take(searchLimit)
    val showCategories=scope=="ALL" || scope=="CATEGORY"
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxWidth().background(WebColors.background).padding(horizontal=16.dp,vertical=8.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            LedgerSearchBar("Search this view","Search bills, suppliers, invoices, categories",levelQuery,{ levelQuery=it.take(200) },{ saveRecent(levelQuery) },{ searchFocused=it })
            if(searching) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                searchScopes.forEach { (key,label) ->
                    val count=if(key=="ALL") results.size else if(key=="CATEGORY") matchingCategories.size else scopeCounts[key] ?: 0
                    // Fully loaded pages give exact counts; otherwise they are a floor.
                    val suffix=if(searchRows==null) "" else " · $count${if(more && key!="CATEGORY") "+" else ""}"
                    ExploreChip(label+suffix,scope==key) { scope=key }
                }
            } else if(searchFocused && recents.isNotEmpty()) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement=Arrangement.spacedBy(8.dp),verticalAlignment=Alignment.CenterVertically) {
                Text("Recent",color=WebColors.muted,style=MaterialTheme.typography.bodyMedium)
                recents.forEach { r -> AssistChip({ levelQuery=r },{ Text(r) },shape=CircleShape,border=AssistChipDefaults.assistChipBorder(enabled=true,borderColor=WebColors.line)) }
            }
        }
    LazyColumn(Modifier.weight(1f),state=listState,contentPadding=PaddingValues(bottom=24.dp)) {
        item { Header() }
        if (searching) {
            item(key="summary") {
                Text(if(searchRows==null) "Searching saved records…" else "${if(scope=="CATEGORY") matchingCategories.size else if(scope=="ALL") results.size+matchingCategories.size else shown.size}${if(more && scope!="CATEGORY") "+" else ""} matches for “$search”",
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
        else {
            item(key="sort") {
                Row(Modifier.fillMaxWidth().padding(start=16.dp,end=16.dp,top=8.dp),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically) {
                    val count=if(tab=="nature") visibleNature.size else visibleRows.size
                    Text(if(tab!="nature" && rows==null) "Loading…" else "$count ${if(count==1) "group" else "groups"}",color=WebColors.muted,style=MaterialTheme.typography.bodyMedium)
                    ExploreSortMenu(sort) { sort=it }
                }
            }
            if(tab=="nature") item { WebCard(cardPad) {
                Text("Cost by nature",style=MaterialTheme.typography.titleLarge)
                if(nature.isEmpty()) EmptyPanel("Nothing recorded yet","Add a purchase or bill to see the cost breakdown.")
                val natureTotal=Money.sum(nature.map{it.amountPaise})
                if(nature.isNotEmpty()) ExploreHero(natureTotal,"Recorded bill cost · Payments and plans excluded","")
                visibleNature.forEach { row -> CostBar(row.nature.ifBlank { "Unclassified / Legacy" },row.amountPaise,natureTotal) { activity(ExpenseFilter(costNature=row.nature.ifBlank {"Unclassified / Legacy"},postedOnly=true)) } }
            } }
            else if(rows == null) item { WebCard(cardPad) { Text("Loading this level…") } }
            else {
                if(tab !in listOf("cost","hierarchy") && comparison.totalPaise>0) item { WebCard(cardPad) { InsightDonut(comparison) { row ->
                    activity(when(dimension){"SUPPLIER"->ExpenseFilter(vendorId=row.id,missingVendor=row.id==null,postedOnly=true);"MATERIAL"->ExpenseFilter(materialName=row.name,postedOnly=true);else->if(row.id==null) ExpenseFilter(status=when(dimension){"WORK"->"UNCLASSIFIED_WORK";"PLACE"->"UNCLASSIFIED_PLACE";else->"UNCLASSIFIED"},postedOnly=true) else ExpenseFilter(classificationId=row.id,postedOnly=true)})
                } } }
                item { WebCard(modifier=cardPad) {
                    if(tab !in listOf("cost","hierarchy")) Text(when(sort) { "lowest"->"Lowest cost first"; "name"->"A to Z"; else->"Highest cost first" },style=MaterialTheme.typography.titleLarge)
                    if(tab in listOf("cost","hierarchy")) {
                        if (parent != null) AssistChip({parent=classes.firstOrNull { it.id==parent }?.parentId; navigatingLevel=true},{ Text("‹ Back to previous level") },shape=CircleShape,
                            border=AssistChipDefaults.assistChipBorder(enabled=true,borderColor=WebColors.line))
                        // Each ancestor jumps straight back to its level.
                        val trail=generateSequence(classes.firstOrNull { it.id==parent }) { c -> c.parentId?.let { pid -> classes.firstOrNull { it.id==pid } } }.take(classes.size).toList().asReversed()
                        val crumbs=listOf<Pair<String?,String>>(null to if(tab=="cost") "All cost heads" else "All stages")+trail.map { it.id to it.name }
                        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),verticalAlignment=Alignment.CenterVertically) {
                            crumbs.forEachIndexed { i,(id,name) ->
                                if(i>0) WebIcon("chevron",Modifier.size(16.dp),WebColors.muted)
                                if(i==crumbs.lastIndex) Text(name,Modifier.padding(start=if(i==0) 0.dp else 12.dp),style=MaterialTheme.typography.titleMedium)
                                else TextButton({ parent=id; navigatingLevel=true }) { Text(name,color=WebColors.blue) }
                            }
                        }
                    }
                    ExploreHero(comparison.totalPaise,"Recorded bill cost · Payments and plans excluded",
                        comparison.ranked.firstOrNull()?.let { "Largest: ${it.name} · ${insightSharePercent(it.amountPaise,comparison.totalPaise)}%" }.orEmpty())
                    if(rows.none {it.amountPaise>0}) EmptyPanel("No recorded costs","Add a bill or classify an existing bill.")
                    visibleRows.forEach { row ->
                        CostBar(row.name,row.amountPaise,comparison.totalPaise) {
                            if(row.id!=null && row.kind!="DIRECT_ALLOCATION" && dimension !in listOf("SUPPLIER","MATERIAL") && classes.any { it.parentId==row.id }) { parent=row.id; navigatingLevel=true }
                            else activity(when(dimension){"SUPPLIER"->ExpenseFilter(vendorId=row.id,missingVendor=row.id==null,postedOnly=true);"MATERIAL"->ExpenseFilter(materialName=row.name,postedOnly=true);else->if(row.id==null) ExpenseFilter(status=when(dimension){"WORK"->"UNCLASSIFIED_WORK";"PLACE"->"UNCLASSIFIED_PLACE";else->"UNCLASSIFIED"}) else ExpenseFilter(classificationId=row.id,directClassification=row.kind=="DIRECT_ALLOCATION")})
                        }
                    }
                } }
                if(tab in listOf("cost","hierarchy")) item { OutlinedButton({ navigate("categories") },cardPad.fillMaxWidth()) { Text("Edit categories") } }
                if(tab in listOf("cost","hierarchy")) item { OutlinedButton({ navigate("payments") },cardPad.fillMaxWidth()) { Text("Planned payments and agreements") } }
                if(tab !in listOf("cost","hierarchy")) item { WebCard(cardPad) { MonthlyCashChart(monthly) } }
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
