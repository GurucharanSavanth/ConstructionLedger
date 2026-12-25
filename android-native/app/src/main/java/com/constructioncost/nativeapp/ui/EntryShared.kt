package com.constructioncost.nativeapp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.constructioncost.nativeapp.data.local.LedgerRecoveryState
import com.constructioncost.nativeapp.domain.*

// What every add-entry form shares. The bar above them is drawn by the app.

internal const val SUPPLIER_CHECK = "Pick a saved supplier, or add a new one, before reviewing."
private val payMethods = listOf("UPI", "Cash", "Bank transfer", "Cheque")

/** The title in the bar over an open form; a new entry's matches its row in the Add list. */
internal fun formTitle(kind: String, editing: Boolean): String = when (kind) {
    "Payment" -> "Paid someone"
    "Plan" -> if (editing) "Edit plan" else "Plan a payment"
    "Contract" -> if (editing) "Edit contract" else "Contract and instalments"
    "Work log" -> if (editing) "Edit work log" else "Work log"
    "Allocate advance" -> "Use an advance on a bill"
    else -> billWords(kind, editing).title
}

/** What stands above a form's first question: that it is kept or not yet saved, and whose project it belongs to. */
internal fun LazyListScope.draftNotices(vm: LedgerViewModel, state: LedgerUiState, projects: List<ProjectInfo>, editingNote: String) {
    val draft = state.draft
    val editing = draft.get("revision").isNotBlank()
    if (!editing && state.recoveryState != LedgerRecoveryState.PREFERENCES_UNAVAILABLE) item(key = "kept") {
        Text("Kept on this ${deviceWord()} as you type", Modifier.padding(horizontal = 10.dp), color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
    }
    if (editing) item(key = "editing") {
        PayNotice(WebColors.blueSoft) { Text(editingNote, style = MaterialTheme.typography.titleSmall) }
    }
    if (draft.projectId != state.projectId) item(key = "project") {
        PayNotice(WebColors.alert) {
            if (projects.any { it.id == draft.projectId && it.archived }) {
                Text("This draft belongs to an archived project. Unarchive that project in Manage projects, then come back to save.", color = WebColors.alertInk)
            } else if (projects.any { it.id == draft.projectId }) {
                Text("This retained draft belongs to a different project. Saving keeps it in its original project.", color = WebColors.alertInk)
                TextButton({ vm.selectProject(draft.projectId) }) { Text("Switch to draft project") }
            } else {
                Text("This draft's original project is no longer available. Choose a project and explicitly move or discard the draft before saving.", color = WebColors.alertInk)
                Button({ vm.reassignDraftToCurrentProject() }, enabled = state.projectId.isNotBlank()) { Text("Move draft to current project") }
            }
        }
    }
}

/** How it was paid. A method saved earlier that is not offered now still shows, so it can be seen and cleared. */
@Composable
internal fun HowPaid(draft: EntryDraft, change: (String, String) -> Unit) {
    val method = draft.get("method")
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SmallHeading("How? Optional")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            (payMethods + listOfNotNull(method.takeIf { it.isNotBlank() && it !in payMethods })).forEach { option ->
                PickChip(option, option == method) { change("method", if (option == method) "" else option) }
            }
        }
    }
    BillInput(draft.get("reference"), { change("reference", it) }, label = "Reference", placeholder = "Optional")
}

/** The foot of a form: what will be saved above the one button that goes on. [split] is settled out of the total. */
@Composable
internal fun ReviewBar(figures: List<SaveFigure>, label: String, enabled: Boolean, click: () -> Unit, error: String? = null,
    button: Modifier = Modifier, split: Pair<Long, Long>? = null, notice: String? = null, onInk: Boolean = false) {
    val content: @Composable ColumnScope.() -> Unit = {
        // Something the app did on its own: said plainly, as nothing failed.
        notice?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = if (onInk) Color.White else Color.Unspecified,
            style = MaterialTheme.typography.titleSmall) }
        // The red of an error needs a pale ground.
        error?.let { if (onInk) Surface(color = Color.White, shape = RoundedCornerShape(12.dp)) { ErrorText(it, Modifier.padding(10.dp)) } else ErrorText(it) }
        split?.let { SplitBar(it.first, it.second, height = 8.dp) }
        if (figures.isNotEmpty()) SaveColumns(figures)
        Button(click, button.fillMaxWidth().heightIn(min = 56.dp), enabled = enabled, colors = if (!onInk) ButtonDefaults.buttonColors()
            else ButtonDefaults.buttonColors(WebColors.mint, WebColors.ink, WebColors.mint.copy(alpha = .4f), Color.White)) {
            Text(label, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        }
    }
    // [onInk] is the foot of a wide screen's dark slip column, which needs no bar of its own.
    if (onInk) Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(11.dp), content = content)
    else SaveBar(content = content)
}

@Composable
internal fun DiscardConfirm(editing: Boolean, discard: () -> Unit, dismiss: () -> Unit) {
    Confirm(if (editing) "Discard changes?" else "Discard entry?", "This removes unsaved inputs. Saved records stay in your Ledger.",
        discard, dismiss)
}

/** What a slip is, and the shape of the record it writes. */
@Composable
internal fun SlipHeading(title: String, mark: RecordKind) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
        RecordMark(mark, size = 42.dp)
    }
}

/** The review step of every form: what saving will record, on a torn slip over a dark ground, with the two ways on below it. */
@Composable
internal fun SlipDialog(saving: Boolean, saveLabel: String, error: String?, back: () -> Unit,
    save: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val density = LocalDensity.current
    Dialog({ if (!saving) back() }, DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false, decorFitsSystemWindows = false)) {
        DialogBars(darkNavigationIcons = false)
        // A dialog is its own window: carry the text size across to it.
        CompositionLocalProvider(LocalDensity provides density) {
            // No room is kept for the keyboard: it is just closing, and the buttons would slide from under a quick tap.
            Column(Modifier.fillMaxSize().background(WebColors.ink).systemBarsPadding().displayCutoutPadding().padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.weight(1f).widthIn(max = 600.dp), contentAlignment = Alignment.BottomCenter) {
                    TornSlip(Modifier.verticalScroll(rememberScrollState()).testTag("slip")) {
                        content()
                        error?.let { ErrorText(it, Modifier.padding(top = 14.dp)) }
                    }
                }
                Button(save, Modifier.widthIn(max = 600.dp).fillMaxWidth().heightIn(min = 56.dp), enabled = !saving, shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(containerColor = WebColors.mint, contentColor = WebColors.ink)) {
                    Text(if (saving) "Saving…" else saveLabel, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                }
                TextButton(back, Modifier.widthIn(max = 600.dp).fillMaxWidth().heightIn(min = 48.dp), enabled = !saving,
                    colors = ButtonDefaults.textButtonColors(contentColor = Color.White)) { Text("Back to edit", style = MaterialTheme.typography.titleMedium) }
            }
        }
    }
}

/** One named fact at the foot of a slip. */
@Composable
internal fun SlipFact(name: String, value: String) {
    if (largeText()) Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
        Text(name, color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
        Text(value, style = MaterialTheme.typography.titleMedium)
    } else Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(name, Modifier.width(128.dp), color = WebColors.muted, style = MaterialTheme.typography.bodyLarge)
        Text(value, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
    }
}
