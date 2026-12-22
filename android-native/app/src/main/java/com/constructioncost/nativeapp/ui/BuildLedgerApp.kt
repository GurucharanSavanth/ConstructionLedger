package com.constructioncost.nativeapp.ui

import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import com.constructioncost.nativeapp.R
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.rotate
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.FloatingWindow
import androidx.navigation.NavController
import androidx.navigation.NavOptionsBuilder
import androidx.navigation.compose.*
import androidx.navigation.navArgument
import com.constructioncost.nativeapp.openWidgetShortcut
import com.constructioncost.nativeapp.data.local.LedgerRecoveryStateStore
import com.constructioncost.nativeapp.data.repository.LedgerRepository
import com.constructioncost.nativeapp.domain.*
import com.constructioncost.nativeapp.platform.UiActions

internal val webDestinations = listOf("home" to "Today", "entry" to "Add Entry", "activity" to "Ledger", "vendors" to "Suppliers", "documents" to "Files")
/** One supplier's account, opened from Suppliers. Without the argument it is "No supplier named". */
private const val STATEMENT = "statement?supplier={supplier}"
/** Applying an advance. A supplier's Apply adds that supplier (left out when none is named) and the amount shown, in paise. */
private const val ALLOCATE = "allocate?supplier={supplier}&amount={amount}"

internal fun NavController.navigateIfGraphReady(route: String, optionsBuilder: NavOptionsBuilder.() -> Unit): Boolean {
    if (currentDestination == null) return false
    navigate(route, optionsBuilder)
    return true
}

@Composable
fun BuildLedgerApp(repository: LedgerRepository, actions: UiActions, preferences: DataStore<Preferences>? = null,
    onRecoveryDiagnostic: () -> Unit = {}, onRecoveryRetry: (() -> Unit)? = null, shortcut: MutableState<String?>? = null) {
    val context = LocalContext.current.applicationContext
    AppUpdates()
    val vm: LedgerViewModel = viewModel(factory = remember(repository) {
        object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T =
                LedgerViewModel(context, repository, extras.createSavedStateHandle(), preferences ?: context.ledgerPreferences) as T
        }
    })
    val state by vm.state.collectAsStateWithLifecycle()
    DisposableEffect(vm) { onDispose(vm::cancelDraftReplacement) }
    LaunchedEffect(repository) {
        if (vm.state.value.recoveryRequired && !LedgerRecoveryStateStore(context).isRecoveryRequired()) vm.retryInitialization()
    }
    val projects = state.projects
    val nav = rememberNavController()
    val current = nav.currentBackStackEntryAsState().value
    val route = current?.destination?.route ?: "home"
    // The screen under any dialog. Worked out while composing, so the bars never flash on the way to or from a statement.
    var screen by rememberSaveable { mutableStateOf("home") }
    val page = if (current?.destination is FloatingWindow) screen else route
    if (current != null) SideEffect { screen = page }
    var lastTab by rememberSaveable { mutableStateOf("home") }
    var projectSheet by rememberSaveable { mutableStateOf(false) }
    var addingProject by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(route) { if(route in webDestinations.map { it.first }) lastTab=route }
    val activeTab = when { route in listOf("entry-form",ALLOCATE) -> "entry"; route in listOf("explore","calendar","payments") -> "activity"; route == STATEMENT -> "vendors"; route in webDestinations.map { it.first } -> route; else -> lastTab }
    val snackbar = remember { SnackbarHostState() }
    var ledger by rememberSaveable(stateSaver = ledgerNavSaver) { mutableStateOf(LedgerNav()) }
    // Not keyed on the project: after process death the project is blank until the ledger loads, and the saved filter has to wait for it.
    if (state.projectId.isNotBlank() && ledger.owner != state.projectId) SideEffect { ledger = ledger.forProject(state.projectId) }
    // restore: only tab-bar taps bring back a tab's earlier sub-screens; in-content links open the destination fresh.
    fun navigate(target: String, restore: Boolean = false) {
        if (!state.ready || state.recoveryRequired) return
        addingProject = false
        val destination = if (!state.hasActiveProject && target !in listOf("projects", "backup", "settings")) "projects" else target
        // On a wide screen the rail stays beside a statement; saving and restoring the tab would only bring it back.
        if (destination == "vendors" && nav.currentDestination?.route == STATEMENT) { nav.popBackStack(); return }
        // Set on the way in: a destination doing this itself would do it again after recreation.
        if (destination == "explore") ledger = ledger.forProject(state.projectId).copy(view = "BILLS", grouped = true, parent = null)
        if (destination == "calendar") ledger = ledger.forProject(state.projectId).copy(view = "PLANS", plans = "SCHEDULES")
        if (destination == "payments") ledger = ledger.forProject(state.projectId).copy(view = "CASH")
        // Search and settings sit on top of a tab; saved with it, they would come back in its place. Each pop removes only the
        // nearest one (and what is above it), so go on until none is left, whatever order they were opened in.
        if (destination in webDestinations.map { it.first }) { while (nav.popBackStack("search", true) || nav.popBackStack("settings", true)) { } }
        nav.navigateIfGraphReady(destination) {
        // Home restores nothing: what Home opens sits on top of it, and would come straight back.
        if(destination in webDestinations.map{it.first}) {popUpTo("home"){saveState=true};restoreState=restore && destination!="home"}
        launchSingleTop = true
    } }
    @Composable fun ProjectContent(content: @Composable () -> Unit) {
        if (state.hasActiveProject) content() else ProjectsScreen(vm, actions)
    }
    fun activity(filter: ExpenseFilter = ExpenseFilter()) {
        ledger = ledger.forProject(state.projectId).copy(view = ledgerView(filter), grouped = false, filter = filter)
        navigate("activity")
    }
    fun detail(id: String, type: String) { navigate("detail/$type/${Uri.encode(id)}") }
    @Composable fun Ledger(root: Boolean) = ProjectContent { key(state.projectId) {
        LedgerScreen(vm, ledger.forProject(state.projectId), { ledger = it }, ::activity, ::detail, ::navigate, actions, root)
    } }
    // A home-screen widget button, run once the ledger and the graph exist.
    LaunchedEffect(shortcut?.value, current != null, state.ready) {
        val target = shortcut?.value ?: return@LaunchedEffect
        if (current == null || !state.ready) return@LaunchedEffect
        openWidgetShortcut(vm, target) { navigate(it) }
        shortcut.value = null
    }
    val haptics = LocalHapticFeedback.current
    LaunchedEffect(state.message) { state.message?.let { haptics.performHapticFeedback(HapticFeedbackType.Confirm); snackbar.showSnackbar(it); vm.dismissMessage() } }
    LaunchedEffect(state.actionError) { if (state.actionError != null) haptics.performHapticFeedback(HapticFeedbackType.Reject) }
    WebTheme {
        BoxWithConstraints(Modifier.fillMaxSize().background(WebColors.background)) {
            val wide = maxWidth >= 760.dp
            // A statement draws its own header and has no tab bar.
            val statement = page == STATEMENT && state.ready && !state.recoveryRequired
            val railWidth = if(maxWidth<1100.dp) 190.dp else 222.dp
            Row(Modifier.fillMaxSize()) {
                if(wide) Surface(Modifier.width(railWidth).fillMaxHeight(), color=Color.White, shape=RoundedCornerShape(topEnd=28.dp,bottomEnd=28.dp)) {
                    BoxWithConstraints { Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical + WindowInsetsSides.Start)).verticalScroll(rememberScrollState()).heightIn(min = this@BoxWithConstraints.maxHeight).padding(horizontal=13.dp,vertical=24.dp)) {
                        Row(Modifier.padding(11.dp).padding(bottom=24.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(11.dp)) {
                            Image(painterResource(R.drawable.logo_mark), null, Modifier.size(34.dp))
                            Column { Text("BuildLedger",fontWeight=FontWeight.ExtraBold,maxLines=1,autoSize=TextAutoSize.StepBased(minFontSize=12.sp,maxFontSize=20.sp));Text("Construction Manager",fontSize=11.sp,color=WebColors.muted) }
                        }
                        Button({ navigate("entry", restore = true) }, Modifier.fillMaxWidth().padding(bottom=12.dp).semanticsLabel("Add Entry")) { WebIcon("add",tint=Color.White);Text("Add",Modifier.padding(start=8.dp)) }
                        Column(Modifier.testTag("nav")) { webDestinations.filter { it.first!="entry" }.forEach { (target,label) -> WebNavItem(target,label,activeTab==target,false) { navigate(target, restore = true) } } }
                        Spacer(Modifier.weight(1f))
                        Text("●  Stored on this device",color=WebColors.teal,fontSize=12.sp,fontWeight=FontWeight.SemiBold)
                        Text("Private, offline-first\nBack up your project regularly.",Modifier.padding(top=9.dp),fontSize=12.sp,color=WebColors.muted)
                    } }
                }
                Scaffold(Modifier.weight(1f),containerColor=WebColors.background,
                    snackbarHost={ SavedSnackbarHost(snackbar) },
                    topBar={
                        if (!statement) Surface(color=WebColors.header) {
                            Column(Modifier.windowInsetsPadding(WindowInsets.statusBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Top))) {
                                Row(Modifier.fillMaxWidth().heightIn(min=60.dp).padding(start=if(wide) 24.dp else 12.dp,end=if(wide) 24.dp else 8.dp,top=4.dp),
                                    verticalAlignment=Alignment.CenterVertically) {
                                    if(route in listOf("entry-form",ALLOCATE,"payments","projects","search")) IconButton({ nav.navigateUp() }) { WebIcon("back",Modifier.semanticsLabel("Back"),WebColors.ink) }
                                    val projectName = projects.firstOrNull { it.id==state.projectId && !it.archived }?.name ?: if (state.ready) "No project selected" else "Loading project"
                                    Box(Modifier.weight(1f)) {
                                        TextButton({ if (state.ready && !state.recoveryRequired) projectSheet = true }, Modifier.semantics { contentDescription = "Select project. Current project: $projectName" },
                                            contentPadding=PaddingValues(horizontal=12.dp,vertical=8.dp),colors=ButtonDefaults.textButtonColors(contentColor=WebColors.ink)) {
                                            Text(projectName,Modifier.weight(1f,fill=false),style=MaterialTheme.typography.titleMedium,maxLines=1,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                            WebIcon("chevron",Modifier.padding(start=6.dp).size(18.dp).rotate(90f),WebColors.muted)
                                        }
                                    }
                                    WebHeaderButton("search","Search everything") { navigate("search") }
                                    WebHeaderButton("menu","Project settings") { navigate("settings") }
                                }
                            }
                        }
                    },
                    bottomBar={ if(!wide && !statement) Surface(color=Color.White,shape=RoundedCornerShape(topStart=28.dp,topEnd=28.dp)) {
                        Row(Modifier.fillMaxWidth().testTag("nav").windowInsetsPadding(WindowInsets.navigationBars).padding(start=8.dp,end=14.dp,top=8.dp,bottom=8.dp),verticalAlignment=Alignment.CenterVertically) {
                            webDestinations.filter { it.first!="entry" }.forEach { (target,label) -> Box(Modifier.weight(1f)) { WebNavItem(target,label,activeTab==target,true) { navigate(target, restore = true) } } }
                            // Adding is the app's main action, so it is a button of its own rather than a fifth equal tab.
                            Surface(onClick={ navigate("entry", restore = true) },modifier=Modifier.padding(start=6.dp).size(width=68.dp,height=60.dp).semanticsLabel("Add Entry"),shape=RoundedCornerShape(22.dp),
                                color=if(activeTab=="entry") WebColors.mint else WebColors.blue,contentColor=if(activeTab=="entry") WebColors.ink else Color.White) {
                                Box(contentAlignment=Alignment.Center) { WebIcon("add",Modifier.size(30.dp),if(activeTab=="entry") WebColors.ink else Color.White) }
                            }
                        }
                    } }) { padding ->
                    Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()) {
                        if (state.recoveryState == com.constructioncost.nativeapp.data.local.LedgerRecoveryState.PREFERENCES_UNAVAILABLE) {
                            Text(state.error ?: "Preferences are unavailable. Unsaved drafts and settings may be lost when the app closes.",
                                Modifier.padding(horizontal = 16.dp, vertical = 8.dp), color = MaterialTheme.colorScheme.error)
                            TextButton(vm::retryPreferences, Modifier.padding(horizontal = 8.dp)) { Text("Retry saving preferences") }
                        }
                        Box(Modifier.weight(1f)) {
                        when {
                            state.recoveryRequired -> RecoveryScreen(LedgerRecoveryStateStore(context).state(),state.error,onRecoveryRetry ?: vm::retryInitialization,actions.restoreBackup,onRecoveryDiagnostic)
                            !state.ready -> StartupScreen()
                            else -> NavHost(nav,startDestination="home") {
                                composable("home") { ProjectContent { key(state.projectId) { WebHomeScreen(vm,::activity,::detail,::navigate) } } }
                                composable("entry") { ProjectContent { EntryChoices(vm) { kind -> if(kind=="Allocate advance") navigate("allocate") else navigate("entry-form") } } }
                                composable(ALLOCATE, arguments = listOf(navArgument("supplier") { defaultValue = "" }, navArgument("amount") { defaultValue = "" })) { entry ->
                                    // A supplier's Apply belongs to the project it was tapped in; another project gets a plain form of its own.
                                    val openedFor = rememberSaveable { state.projectId }
                                    ProjectContent { key(state.projectId) {
                                        val carried = openedFor == state.projectId
                                        PaymentsScreen(vm, entry.arguments?.getString("supplier")?.ifBlank { null }.takeIf { carried },
                                            entry.arguments?.getString("amount")?.toLongOrNull().takeIf { carried })
                                    } }
                                }
                                composable("entry-form") { ProjectContent { EntryScreen(vm,actions,{ activity() },{ navigate("allocate") }) } }
                                composable("activity") { Ledger(root = true) }
                                composable("documents") { ProjectContent { key(state.projectId) { DocumentsScreen(vm,actions,::detail) { navigate("backup") } } } }
                                composable("explore") { Ledger(root = false) }
                                composable("payments") { Ledger(root = false) }
                                composable("calendar") { Ledger(root = false) }
                                composable("search") { ProjectContent { key(state.projectId) {
                                    LedgerSearch(vm, ledger.forProject(state.projectId).recents, { ledger = ledger.forProject(state.projectId).copy(recents = it) }, ::activity, ::detail)
                                } } }
                                // Categories draws its own header, which holds its search and add buttons.
                                dialog("categories",dialogProperties=DialogProperties(usePlatformDefaultWidth=false)) { NativeModal("Categories",{nav.navigateUp()},header=false) { ProjectContent { CategoriesScreen(vm) { nav.navigateUp() } } } }
                                composable("vendors") { ProjectContent { key(state.projectId) {
                                    SuppliersScreen(vm) { id -> navigate(if (id == null) "statement" else "statement?supplier=${Uri.encode(id)}") }
                                } } }
                                composable(STATEMENT, arguments = listOf(navArgument("supplier") { defaultValue = "" })) { entry -> ProjectContent { key(state.projectId) {
                                    SupplierStatement(vm, entry.arguments?.getString("supplier")?.ifBlank { null }, { nav.navigateUp() }, ::activity, ::detail, ::navigate)
                                } } }
                                composable("projects") { ProjectsScreen(vm,actions,addingProject) }
                                dialog("backup",dialogProperties=DialogProperties(usePlatformDefaultWidth=false)) { NativeModal("Backup and restore",{nav.navigateUp()},back=true) {
                                    BackupScreen(vm,actions.copy(restoreBackup={ password -> if (nav.popBackStack("backup", true)) actions.restoreBackup(password) }))
                                } }
                                dialog("settings",dialogProperties=DialogProperties(usePlatformDefaultWidth=false)) { key(state.projectId) { NativeModal("Settings",{nav.navigateUp()},back=true) {
                                    // Settings closes first, so a restore that closes Backup leaves no dialog behind.
                                    SettingsScreen(vm,actions,{navigate("projects")},{navigate("vendors")},{navigate("categories")}) { nav.popBackStack("settings", true); navigate("backup") }
                                } } }
                                dialog("detail/{type}/{id}",dialogProperties=DialogProperties(usePlatformDefaultWidth=false)) { entry -> ProjectContent { key(state.projectId) {
                                    NativeModal(when(entry.arguments?.getString("type")){"DOCUMENT"->"Document details";"EXPENSE"->"Bill details";"PAYMENT"->"Payment details";"INSTALMENT"->"Planned payment";"COMMITMENT"->"Contract details";"NOTE"->"Work log";"REFUND"->"Refund details";"REVERSAL"->"Reversal details";else->"Entry details"},{nav.navigateUp()}) {
                                        DetailScreen(vm,entry.arguments?.getString("id").orEmpty(),entry.arguments?.getString("type").orEmpty(),actions,{ navigate("entry-form") },::detail,showTitle=false,onDeleted={nav.navigateUp()})
                                    }
                                } } }
                            }
                        }
                        }
                    }
                }
            }
        }
        if (projectSheet && state.ready && !state.recoveryRequired) ProjectSheet(vm, projects, state.projectId, { projectSheet = false },
            select = { id -> projectSheet = false; vm.selectProject(id) }, manage = { projectSheet = false; navigate("projects") },
            create = { projectSheet = false; navigate("projects"); addingProject = true })
        if (state.pendingDraftReplacement) AlertDialog(onDismissRequest = vm::cancelDraftReplacement,
            title = { Text("Discard current draft?") },
            text = { Text("The current entry has unsaved changes. Start another entry?") },
            confirmButton = { TextButton(vm::confirmDraftReplacement) { Text("Discard current draft") } },
            dismissButton = { TextButton(vm::cancelDraftReplacement) { Text("Cancel") } })
        state.actionError?.let { message -> AlertDialog(onDismissRequest = vm::dismissActionError,
            title = { Text("Action failed") }, text = { Text(message) },
            confirmButton = { TextButton(vm::dismissActionError) { Text("OK") } }) }
    }
}

@Composable
private fun NativeModal(title:String,close:()->Unit,header:Boolean=true,back:Boolean=false,content:@Composable ()->Unit) {
    Surface(Modifier.fillMaxWidth(.94f).widthIn(max=980.dp).fillMaxHeight(.91f).imePadding(),shape=RoundedCornerShape(28.dp),color=WebColors.background) {
        Column {
            if (header) Row(Modifier.fillMaxWidth().padding(start=if(back) 8.dp else 20.dp,end=8.dp,top=8.dp,bottom=4.dp),verticalAlignment=Alignment.CenterVertically) {
                if (back) IconButton(close,Modifier.semanticsLabel("Close")) {WebIcon("back",tint=WebColors.ink)}
                Text(title,Modifier.weight(1f).padding(start=if(back) 4.dp else 0.dp).semantics { heading() },style=MaterialTheme.typography.titleLarge)
                if (!back) IconButton(close,Modifier.semanticsLabel("Close")) {WebIcon("close",tint=WebColors.muted)}
            }
            Box(Modifier.weight(1f)) {content()}
        }
    }
}

private fun Modifier.semanticsLabel(label: String) = this.then(Modifier.semantics { contentDescription=label })

@Composable
private fun WebHeaderButton(icon: String,label: String,click: () -> Unit) {
    IconButton(click,Modifier.size(48.dp).semanticsLabel(label)) { WebIcon(icon,tint=WebColors.ink) }
}

@Composable
private fun WebNavItem(target: String,label: String,selected: Boolean,compact: Boolean,click: () -> Unit) {
    if(compact) Surface(selected=selected,onClick=click,modifier=Modifier.fillMaxWidth(),shape=RoundedCornerShape(20.dp),color=Color.Transparent,contentColor=if(selected) WebColors.ink else WebColors.muted) {
        Column(Modifier.padding(vertical=4.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(3.dp)) {
            Box(Modifier.size(width=58.dp,height=32.dp).background(if(selected) WebColors.mint else Color.Transparent,CircleShape),contentAlignment=Alignment.Center) {
                WebIcon(target,Modifier.size(24.dp),if(selected) WebColors.ink else WebColors.muted,filled=selected)
            }
            // "Suppliers" is about 4.4 em wide and the tabs are equally wide, so this one cap keeps all four labels one size.
            BoxWithConstraints {
                val (small,fits)=with(LocalDensity.current) { 10.dp.toSp() to ((maxWidth-4.dp)/4.4f).toSp() }
                Text(label,Modifier.padding(horizontal=2.dp),fontWeight=if(selected) FontWeight.Bold else FontWeight.SemiBold,maxLines=1,
                    autoSize=TextAutoSize.StepBased(minFontSize=small,maxFontSize=maxOf(small.value,minOf(13f,fits.value)).sp))
            }
        }
    } else Surface(selected=selected,onClick=click,modifier=Modifier.fillMaxWidth().padding(vertical=2.dp),shape=CircleShape,color=if(selected) WebColors.mint else Color.Transparent,contentColor=if(selected) WebColors.ink else WebColors.muted) {
        Row(Modifier.padding(horizontal=16.dp,vertical=14.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(14.dp)) {
            WebIcon(target,tint=if(selected) WebColors.ink else WebColors.muted,filled=selected);Text(label,fontWeight=FontWeight.SemiBold)
        }
    }
}

internal data class EntryChoice(val kind: String,val icon: String,val title: String,val description: String)
internal val webEntryChoices = listOf(
    EntryChoice("Purchase","purchase","Bought materials","Enter the total directly or calculate by quantity"),
    EntryChoice("Payment","money","Paid someone","Bill settlement or supplier advance"),
    EntryChoice("Labour","labour","Labour or work","Wages, contractor or service"),
    EntryChoice("Other cost","other","Other expense","Transport, fees, hire, utilities"),
    EntryChoice("Received bill","file","Received a bill","Record now, pay later"),
    EntryChoice("Plan","calendar","Plan a payment","Instalment, due date, reminder"),
    EntryChoice("Contract","contract","Contract & instalments","Engineer and contractor agreements"),
    EntryChoice("Allocate advance","allocate","Apply an advance","Use existing advance on a bill"),
    EntryChoice("Work log","time","Work log / timer","Site visit, notes, clocked time"))

private val entryGroups = listOf("A new cost" to listOf("Purchase","Labour","Other cost","Received bill"),"Money paid out" to listOf("Payment","Allocate advance"),
    "Plan ahead" to listOf("Plan","Contract"),"On site" to listOf("Work log"))

@Composable
private fun EntryChoices(vm: LedgerViewModel,open: (String) -> Unit) {
    LazyColumn(Modifier.fillMaxSize().padding(horizontal=16.dp),contentPadding=PaddingValues(top=8.dp,bottom=24.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        item { Box(Modifier.padding(horizontal=8.dp)) { PageHeading("What happened?","") } }
        entryGroups.forEach { (group,kinds) -> item { Surface(shape=RoundedCornerShape(28.dp),color=Color.White) { Column(Modifier.padding(vertical=10.dp)) {
            Text(group,Modifier.padding(start=20.dp,end=20.dp,top=8.dp,bottom=4.dp).semantics { heading() },style=MaterialTheme.typography.titleSmall,color=WebColors.muted)
            kinds.forEach { kind -> val choice=webEntryChoices.first { it.kind==kind }
                Surface(onClick={ vm.openNewEntry(choice.kind) { open(choice.kind) } },modifier=Modifier.fillMaxWidth(),color=Color.Transparent) {
                    Row(Modifier.padding(horizontal=16.dp,vertical=10.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(14.dp)) {
                        Box(Modifier.size(48.dp).background(WebColors.blueSoft,RoundedCornerShape(16.dp)),contentAlignment=Alignment.Center) { WebIcon(choice.icon,Modifier.size(24.dp)) }
                        Column(Modifier.weight(1f)) {
                            Text(choice.title,style=MaterialTheme.typography.titleMedium)
                            Text(choice.description,color=WebColors.muted,style=MaterialTheme.typography.bodyMedium)
                        }
                        WebIcon("chevron",Modifier.size(18.dp),WebColors.muted)
                    }
                }
            }
        } } } }
        item { Text("A bill is a cost. A payment is money leaving. A plan is neither until you pay it.",Modifier.padding(horizontal=8.dp),color=WebColors.muted,style=MaterialTheme.typography.bodyMedium) }
    }
}
