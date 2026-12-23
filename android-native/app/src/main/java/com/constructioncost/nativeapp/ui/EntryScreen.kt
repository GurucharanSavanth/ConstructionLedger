package com.constructioncost.nativeapp.ui

import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.constructioncost.nativeapp.domain.*
import com.constructioncost.nativeapp.platform.UiActions

/** The saved keys for the kind of cost; [natureLabel] has their words. */
internal val costNatureOptions = listOf("", "Material", "Labour", "Professional Service", "Equipment Purchase",
    "Equipment Hire", "Utility / Connection", "Transport", "Fee / Approval", "Other")

/** The form for the draft's kind: a bill, one of the money and site forms, or using an advance. */
@Composable
internal fun EntryScreen(vm: LedgerViewModel, actions: UiActions, saved: () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val draft = state.draft
    if (draft.kind in payKinds) return PayEntryScreen(vm, actions, saved)
    if (draft.kind == "Allocate advance") return PaymentsScreen(vm)
    val repo = vm.repository
    val project = draft.projectId.ifBlank { state.projectId }
    val projects = remember(repo) { repo.projects }.readLedger(vm) ?: return StartupScreen("Loading saved records")
    val classes = remember(project) { repo.classifications(project) }.readLedger(vm) ?: return StartupScreen("Loading saved records")
    val vendors = remember(project) { repo.vendors(project) }.readLedger(vm) ?: return StartupScreen("Loading saved records")
    val files = remember(project) { repo.attachments(project) }.readLedger(vm) ?: return StartupScreen("Loading saved records")
    val commitments = remember(project) { repo.commitments(project, true) }.readLedger(vm) ?: return StartupScreen("Loading saved records")
    val plans = remember(project) { repo.instalments(project) }.readLedger(vm) ?: return StartupScreen("Loading saved records")
    BillEntry(vm, actions, saved, projects, classes, vendors, files, commitments, plans)
}
