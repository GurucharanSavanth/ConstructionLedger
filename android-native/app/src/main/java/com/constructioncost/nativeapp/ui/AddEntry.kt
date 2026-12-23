package com.constructioncost.nativeapp.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.constructioncost.nativeapp.domain.Money

private val addGroups = listOf("A new cost" to listOf("Purchase", "Labour", "Other cost", "Received bill"),
    "Payments and advances" to listOf("Payment", "Allocate advance"), "Plan ahead" to listOf("Plan", "Contract"), "On site" to listOf("Work log"))

private fun entryMark(kind: String) = when (kind) {
    "Payment" -> RecordKind.CASH
    "Allocate advance" -> RecordKind.APPLY
    "Plan", "Contract" -> RecordKind.PLAN
    "Work log" -> RecordKind.WORK
    else -> RecordKind.BILL
}

/** "What happened?": the unfinished entry first, then every kind of thing that can be recorded. */
@Composable
internal fun AddList(vm: LedgerViewModel, target: (String) -> Unit, open: (String) -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val draft = state.draft
    val editing = draft.get("revision").isNotBlank()
    Surface(Modifier.fillMaxSize().padding(top = 8.dp), shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp), color = Color.White) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 26.dp, end = 26.dp, top = 22.dp, bottom = 28.dp)) {
            item { Text("What happened?", Modifier.padding(bottom = 16.dp).semantics { heading() }, style = MaterialTheme.typography.headlineSmall) }
            if (draft.hasContent) item {
                val title = webEntryChoices.firstOrNull { it.kind == draft.kind }?.title ?: draft.kind
                // A saved plan, contract or work log being changed is not a bill.
                val kind = if (!editing) title else if (draft.kind in otherEntryKinds) "Edit: $title" else "Edit bill"
                val amount = draftAmount(draft)?.let { ", ${Money.format(it)}" }.orEmpty()
                Surface(onClick = { open(draft.kind) }, modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp), shape = RoundedCornerShape(28.dp),
                    color = WebColors.mint, contentColor = WebColors.ink) {
                    Row(Modifier.padding(horizontal = 22.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text(draft.get("description").ifBlank { null }?.let { "Continue: $it" } ?: "Continue your entry",
                                style = MaterialTheme.typography.titleMedium, maxLines = 3)
                            Text("$kind$amount, not saved yet", style = MaterialTheme.typography.bodyLarge)
                        }
                        WebIcon("chevron", tint = WebColors.ink)
                    }
                }
            }
            addGroups.forEach { (group, kinds) ->
                item { SmallHeading(group, Modifier.padding(top = 10.dp, bottom = 4.dp)) }
                kinds.forEach { kind ->
                    item {
                        val choice = webEntryChoices.first { it.kind == kind }
                        Surface(onClick = { target(kind); vm.openNewEntry(kind) { open(kind) } }, modifier = Modifier.fillMaxWidth(), color = Color.White) {
                            Row(Modifier.heightIn(min = 64.dp).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(22.dp)) {
                                RecordMark(entryMark(kind), size = 46.dp)
                                Column(Modifier.weight(1f)) {
                                    Text(choice.title, style = MaterialTheme.typography.titleLarge.copy(fontSize = 19.sp))
                                    Text(if (draft.hasContent && !editing && draft.kind == kind) "Opens your unfinished entry" else choice.description,
                                        color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                        }
                    }
                }
            }
            item {
                HorizontalDivider(Modifier.padding(top = 12.dp, bottom = 16.dp), color = WebColors.line)
                Text("A bill is a cost. A payment is money leaving. A plan is neither until you pay it.",
                    color = WebColors.muted, style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

/** Only one unfinished entry is kept, so starting another asks first. [target] is the kind about to start, when known. */
@Composable
internal fun KeepOrDiscard(vm: LedgerViewModel, target: String?) {
    val state by vm.state.collectAsStateWithLifecycle()
    val draft = state.draft
    val name = webEntryChoices.firstOrNull { it.kind == target }?.title
    val amount = draftAmount(draft)
    val money = if (draft.kind in otherEntryKinds) null else billMoney(draft)
    // A draft opened from a saved record holds only the supplier's id.
    val vendors = remember(draft.projectId) { vm.repository.vendors(draft.projectId) }.readLedger(vm).orEmpty()
    val supplier = draft.get("supplierName").ifBlank { vendors.firstOrNull { it.id == draft.get("vendor") }?.name.orEmpty() }
    BillSheet(vm::cancelDraftReplacement) {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            Text("You have an unfinished entry", Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
            Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(28.dp), color = WebColors.soft, contentColor = WebColors.ink) {
                Column(Modifier.padding(22.dp).semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        RecordMark(entryMark(draft.kind), size = 46.dp)
                        Column(Modifier.weight(1f)) {
                            Text(draft.get("description").ifBlank { webEntryChoices.firstOrNull { it.kind == draft.kind }?.title ?: "Saved bill" },
                                style = MaterialTheme.typography.titleMedium, maxLines = 3)
                            supplier.takeIf { it.isNotBlank() }?.let {
                                Text(if (draft.kind in otherEntryKinds) "To $it" else "From $it", color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
                            }
                            if (largeText() && amount != null) FittedAmount(amount, 24.sp)
                        }
                        if (!largeText() && amount != null) Text(Money.format(amount), style = MaterialTheme.typography.titleLarge)
                    }
                    val cost = money?.costPaise
                    val paid = money?.paidPaise
                    if (cost != null && paid != null && cost > 0) {
                        SplitBar(paid, cost, height = 11.dp)
                        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("${Money.format(paid)} paid", Modifier.padding(end = 10.dp), color = WebColors.settled, style = MaterialTheme.typography.titleSmall)
                            Text("${Money.format(cost - paid)} unpaid", color = WebColors.alertText, style = MaterialTheme.typography.titleSmall)
                        }
                    }
                }
            }
            Text("Only one unfinished entry can be kept. " + (if (name == null) "Going on" else "Starting “$name”") +
                " removes this one. Saved records are not touched.", color = WebColors.muted, style = MaterialTheme.typography.bodyLarge)
        }
        Column(Modifier.padding(top = 18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(vm::cancelDraftReplacement, Modifier.fillMaxWidth()) { Text("Keep it") }
            OutlinedButton(vm::confirmDraftReplacement, Modifier.fillMaxWidth(),
                colors = ButtonDefaults.outlinedButtonColors(containerColor = WebColors.alert, contentColor = WebColors.alertInk)) {
                Text(if (name == null) "Discard it and continue" else "Discard it and start $name")
            }
        }
    }
}
