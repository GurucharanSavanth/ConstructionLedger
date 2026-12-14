package com.constructioncost.nativeapp.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.constructioncost.nativeapp.domain.*

@Composable
internal fun SupplierField(vm:LedgerViewModel,draft:EntryDraft,vendors:List<VendorInfo>,change:(String,String)->Unit) {
    val selected=vendors.firstOrNull { it.id==draft.get("vendor") }
    val name=draft.get("supplierName",selected?.name.orEmpty())
    Column(verticalArrangement=Arrangement.spacedBy(7.dp)) {
        Field(if(draft.kind=="Payment") "Paid to / recipient" else "Supplier / vendor",name,{ value ->
            change("supplierName", value)
            change("vendor",vendors.firstOrNull { it.name.equals(value.trim(),true) }?.id.orEmpty())
        })
        if(name.isNotBlank() && selected==null) {
            vendors.filter { it.name.contains(name.trim(),true) }.take(5).forEach { vendor ->
                TextButton({ change("vendor", vendor.id); change("supplierName", vendor.name) }) { Text(vendor.name) }
            }
            OutlinedButton({ vm.useSupplier(name) }) { Text("Use new supplier: ${name.trim()}") }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ClassificationChoice(
    vm: LedgerViewModel,
    projectId: String,
    label: String,
    selected: String?,
    options: List<Pair<String, String>>,
    classes: List<ClassificationInfo>,
    kind: String,
    parentId: String? = null,
    nested: Boolean = true,
    choose: (String) -> Unit,
    onCreated: ((ClassificationInfo) -> Unit)? = null
) {
    var open by rememberSaveable(projectId, label) { mutableStateOf(false) }
    var level by rememberSaveable(projectId, label, parentId) { mutableStateOf(parentId.orEmpty()) }
    var query by rememberSaveable(projectId, label) { mutableStateOf("") }
    var creating by rememberSaveable(projectId, label, kind, parentId) { mutableStateOf(false) }
    var name by rememberSaveable(projectId, label, kind, parentId) { mutableStateOf("") }
    var attempted by rememberSaveable(projectId, label, kind, parentId) { mutableStateOf(false) }
    var localError by rememberSaveable(projectId, label, kind, parentId) { mutableStateOf<String?>(null) }
    val state by vm.state.collectAsStateWithLifecycle()
    val byId = remember(classes) { classes.associateBy { it.id } }
    val allowed = remember(options) { options.toMap() }
    val parents = remember(options, byId) { options.mapNotNull { byId[it.first]?.parentId?.takeIf(allowed::containsKey) }.toSet() }
    val levelNode = byId[level]
    val createKind = if (level.isEmpty() || level == parentId) kind else childKind(levelNode?.kind) ?: kind.takeIf { it == "PLACE" }
    val createParentId = level.ifEmpty { null }
    val current = allowed[selected] ?: selected?.takeIf { it.isNotBlank() } ?: "None"
    fun close() { open = false; creating = false; query = "" }
    fun pick(id: String) { choose(id); close() }
    ChoiceTrigger(label, current) {
        level = selected?.let { byId[it]?.parentId }?.takeIf(allowed::containsKey) ?: parentId.orEmpty()
        open = true
    }
    if (!open) return
    val recents = remember(projectId, kind) { vm.repository.recentClassifications(projectId, kindDimension(kind)) }.readLedger(vm).orEmpty()
    ModalBottomSheet(onDismissRequest = ::close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().imePadding().padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Choose $label", Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                TextButton(::close, Modifier.heightIn(min = 48.dp)) { Text("Close") }
            }
            Field("Search $label", query, { query = it })
            val place = levelNode?.let { " in ${it.name}" }.orEmpty()
            // Mirrors the repository rule (same kind and parent, trimmed, case-insensitive, active) so the existing one can be picked instead.
            fun clash(value: String) = classes.firstOrNull { !it.archived && it.kind == createKind && it.parentId == createParentId && it.name.trim().equals(value, true) }
            fun create() {
                val normalized = name.trim().replace(Regex("\\s+"), " ")
                val maximum = classes.filter { it.kind == createKind && it.parentId == createParentId }.maxOfOrNull { it.sortOrder }
                if (normalized.isBlank()) localError = "Enter a category name."
                else if (normalized.length > 120) localError = "Use 120 characters or fewer."
                else if (clash(normalized) != null) localError = "“$normalized” already exists here."
                else if (maximum == Int.MAX_VALUE) localError = "Category order is full."
                else {
                    attempted = true
                    val info = ClassificationInfo(newId(), projectId, normalized, createKind!!, createParentId, (maximum ?: -1) + 1)
                    val sourceDraft = state.draft
                    vm.command("Category created", onSuccess = {
                        val latest = vm.state.value
                        // A draft kept from another project creates in the draft's project.
                        if ((latest.projectId == projectId || latest.draft.get("projectId") == projectId) && latest.draft.id == sourceDraft.id &&
                            latest.draft.get("key") == sourceDraft.get("key")) {
                            if (onCreated == null) choose(info.id) else onCreated(info)
                            close()
                        }
                    }) { vm.repository.saveClassification(info) }
                }
            }
            if (createKind != null && (query.isBlank() || creating)) {
                if (!creating) TextButton({ name = ""; attempted = false; localError = null; creating = true }, Modifier.heightIn(min = 48.dp)) {
                    Text("Create category…")
                    Text("  ${kindLabel(createKind)}$place", color = WebColors.muted)
                } else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("New ${kindLabel(createKind).lowercase()}$place", style = MaterialTheme.typography.titleMedium)
                    val focus = remember { FocusRequester() }
                    LaunchedEffect(Unit) { focus.requestFocus() }
                    Field("Category name", name, { name = it; localError = null }, modifier = Modifier.focusRequester(focus), enabled = !state.saving,
                        error = localError ?: state.actionError?.takeIf { attempted }, imeAction = ImeAction.Done, onDone = ::create)
                    clash(name.trim().replace(Regex("\\s+"), " "))?.let { existing ->
                        TextButton({ if (onCreated == null) pick(existing.id) else { onCreated(existing); close() } }, Modifier.heightIn(min = 48.dp)) {
                            Text("Select existing “${existing.name}”")
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton({ creating = false }, enabled = !state.saving) { Text("Cancel") }
                        Button(::create, enabled = !state.saving) { Text("Create and select") }
                    }
                }
            }
            HorizontalDivider()
            val search = query.trim()
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 440.dp)) {
                if (search.isNotEmpty()) {
                    // Every word must match somewhere in the path, so "cement sub" finds "Cement / Subhead".
                    val matches = exploreResults(options, search, "name", { it.second }, { 0L })
                    if (matches.isEmpty()) item(key = "no-match") {
                        Column {
                            Text("No matches.", Modifier.padding(vertical = 12.dp), color = WebColors.muted)
                            if (createKind != null) TextButton({ name = search; query = ""; attempted = false; localError = null; creating = true }, Modifier.heightIn(min = 48.dp)) {
                                Text("Create “$search” as ${kindLabel(createKind).lowercase()}$place")
                            }
                        }
                    }
                    items(matches.take(60), key = { it.first }) { (id, path) -> CategoryRow(path, id == selected, false) { pick(id) } }
                    if (matches.size > 60) item(key = "more") { Text("${matches.size} matches. Type more to narrow the list.", color = WebColors.muted) }
                } else {
                    if (levelNode != null) {
                        item(key = "back") {
                            TextButton({ level = levelNode.parentId?.takeIf(allowed::containsKey).orEmpty() }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                                Text("‹  ${allowed[level] ?: levelNode.name}", Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        if (level in allowed) item(key = "whole") { CategoryRow("Use whole “${levelNode.name}”", level == selected, false) { pick(level) } }
                    } else {
                        val recent = recents.filter { it.id in allowed }
                        if (recent.isNotEmpty()) {
                            item(key = "recent-title") { Text("Recently used", Modifier.padding(top = 8.dp).semantics { heading() }, color = WebColors.muted) }
                            items(recent, key = { "recent-${it.id}" }) { CategoryRow(allowed.getValue(it.id), it.id == selected, false) { pick(it.id) } }
                            item(key = "all-title") { Text("All categories", Modifier.padding(top = 8.dp).semantics { heading() }, color = WebColors.muted) }
                        }
                        item(key = "none") { CategoryRow("None / unclassified", selected.isNullOrBlank(), false) { pick("") } }
                    }
                    val children = options.mapNotNull { byId[it.first] }
                        .filter { node -> if (levelNode == null) node.parentId == null || node.parentId !in allowed else node.parentId == level }
                        .sortedWith(compareBy<ClassificationInfo> { it.sortOrder }.thenBy { it.name })
                    if (children.isEmpty()) item(key = "empty") {
                        Text("Nothing here yet. Use “Create category…” above.", Modifier.padding(vertical = 12.dp), color = WebColors.muted)
                    }
                    items(children, key = { it.id }) { node ->
                        val opens = node.id in parents
                        // A leaf that can hold children still needs a way in to create its first child.
                        val enter = if (!opens && nested && !node.archived && childKind(node.kind) != null) ({ level = node.id }) else null
                        CategoryRow(node.name + if (node.archived) " · Archived" else "", node.id == selected, opens, enter) {
                            if (opens) level = node.id else pick(node.id)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun CategoryRow(text: String, selected: Boolean, opens: Boolean, enter: (() -> Unit)? = null, click: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClickLabel = if (opens) "Open" else "Select", role = Role.Button, onClick = click)
        .semantics { this.selected = selected }.padding(horizontal = 8.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f), color = if (selected) WebColors.blue else WebColors.ink,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
        // The row already announces "selected" and its action; keep TalkBack from reading the symbols.
        if (selected) Text("✓", Modifier.clearAndSetSemantics {}, color = WebColors.blue)
        if (opens) Text("›", Modifier.clearAndSetSemantics {}, color = WebColors.muted, style = MaterialTheme.typography.titleLarge)
        if (enter != null) TextButton(enter, Modifier.heightIn(min = 48.dp).semantics { contentDescription = "Open $text" }) {
            Text("›", color = WebColors.muted, style = MaterialTheme.typography.titleLarge)
        }
    }
}

internal fun kindLabel(kind: String) = when (kind) {
    "COST_HEAD" -> "Cost head"; "COST_SUBHEAD" -> "Subhead"; "COST_DETAIL" -> "Item or service"
    "STAGE" -> "Work stage"; "SUBSTAGE" -> "Work substage"; "MATERIAL" -> "Work item"; "PLACE" -> "Place"
    else -> kind.lowercase().replace('_', ' ')
}

private fun childKind(kind: String?) = when (kind) {
    "COST_HEAD" -> "COST_SUBHEAD"; "COST_SUBHEAD" -> "COST_DETAIL"; "STAGE" -> "SUBSTAGE"; "SUBSTAGE" -> "MATERIAL"; else -> null
}

@Composable
internal fun CostClassificationFields(vm: LedgerViewModel, projectId: String, draft: EntryDraft, classes: List<ClassificationInfo>, change: (String, String) -> Unit) {
    val paths = remember(classes) { classificationPaths(classes) }
    val options = classes.filter { kindDimension(it.kind) == "COST" && (!it.archived || it.id == draft.get("COST")) }.map { it.id to paths.getValue(it.id) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ClassificationChoice(vm, projectId, "Cost category", draft.get("COST"), options, classes, "COST_HEAD",
            choose = { change("COST", it); change("classesChanged", "true") })
        Choice("Cost nature", draft.get("nature"), costNatureOptions, { change("nature", it) }, allowNone = false)
    }
}
