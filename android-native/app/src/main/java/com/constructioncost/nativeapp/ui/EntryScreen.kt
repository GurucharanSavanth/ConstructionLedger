package com.constructioncost.nativeapp.ui

import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.constructioncost.nativeapp.platform.UiActions

/** The saved keys for the kind of cost; [natureLabel] has their words. */
internal val costNatureOptions = listOf("", "Material", "Labour", "Professional Service", "Equipment Purchase",
    "Equipment Hire", "Utility / Connection", "Transport", "Fee / Approval", "Other")

/** The form for the draft's kind: a bill, one of the money and site forms, or using an advance. */
@Composable
internal fun EntryScreen(vm: LedgerViewModel, actions: UiActions, saved: () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val draft = state.draft
    if (draft.kind == "Allocate advance") return ApplyAdvance(vm)
    val repo = vm.repository
    val project = draft.projectId.ifBlank { state.projectId }
    val projects = remember(repo) { repo.projects }.readLedger(vm) ?: return StartupScreen("Loading saved records")
    val classes = remember(project) { repo.classifications(project) }.readLedger(vm) ?: return StartupScreen("Loading saved records")
    val vendors = remember(project) { repo.vendors(project) }.readLedger(vm) ?: return StartupScreen("Loading saved records")
    val files = remember(project) { repo.attachments(project) }.readLedger(vm) ?: return StartupScreen("Loading saved records")
    val commitments = remember(project) { repo.commitments(project, true) }.readLedger(vm) ?: return StartupScreen("Loading saved records")
    val plans = remember(project) { repo.instalments(project) }.readLedger(vm) ?: return StartupScreen("Loading saved records")
    // Kept between keystrokes: the form is rebuilt on each one.
    val paths = remember(classes) { classificationPaths(classes) }
    val form = PayContext(vm, state, actions, saved, project, projects, classes, vendors, files, commitments, plans, paths)
    if (draft.kind !in payKinds) return BillEntry(form)
    // A new entry starts with everything its own: nothing opened for the last one stays open.
    key(draft.id) {
        when (draft.kind) {
            "Payment" -> PaymentForm(form)
            "Plan" -> PlanForm(form)
            "Contract" -> ContractForm(form)
            else -> WorkLogForm(form)
        }
    }
}
