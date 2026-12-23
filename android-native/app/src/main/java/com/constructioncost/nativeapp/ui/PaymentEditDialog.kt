package com.constructioncost.nativeapp.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.constructioncost.nativeapp.domain.*

@Composable
internal fun PaymentEditDialog(vm: LedgerViewModel, snapshot: PaymentEditState, dismiss: () -> Unit,
                               saved: (String) -> Unit) {
    val original = snapshot.payment
    val state by vm.state.collectAsStateWithLifecycle()
    val loadedVendors = remember(original.projectId) { vm.repository.vendors(original.projectId) }.readLedger(vm)
    val vendors = loadedVendors.orEmpty()
    var amount by rememberSaveable(snapshot.fingerprint) { mutableStateOf(filledAmount(original.amountPaise)) }
    var date by rememberSaveable(snapshot.fingerprint) { mutableStateOf(original.date) }
    var vendor by rememberSaveable(snapshot.fingerprint) { mutableStateOf(original.vendorId.orEmpty()) }
    var reference by rememberSaveable(snapshot.fingerprint) { mutableStateOf(original.reference) }
    var note by rememberSaveable(snapshot.fingerprint) { mutableStateOf(original.note) }
    var reason by rememberSaveable(snapshot.fingerprint) { mutableStateOf("") }
    var noteOpen by rememberSaveable(snapshot.fingerprint) { mutableStateOf(false) }
    val key = rememberSaveable(snapshot.fingerprint) { newId() }
    var review by remember { mutableStateOf(false) }
    var validation by remember { mutableStateOf<String?>(null) }
    val followsAmount = original.allocations.size == 1 && original.allocations.single().amountPaise == original.amountPaise
    val allocated = Money.sum(original.allocations.map { it.amountPaise })
    // The bill's figures matter only when the whole payment sits on it; its limit counts this payment back in.
    val billId = if (followsAmount) original.allocations.single().expenseId else null
    val bill = billId?.let { id -> ledgerLookup(vm, id) { vm.repository.expenseRow(id) }?.value }
    val billLimit = bill?.let { Math.addExact(it.outstandingPaise, original.amountPaise) }
    // A correction stays on its planned payment, so the plan limits it too.
    val plans = remember(original.projectId) { vm.repository.instalments(original.projectId) }.readLedger(vm)
    val planLimit = plans?.firstOrNull { it.id == original.instalmentId }?.let { planRoom(it.outstandingPaise, it.cancelled, original.amountPaise) }
    val upTo = listOfNotNull(billLimit, planLimit).minOrNull()
    val value = runCatching { Money.parse(amount) }.getOrNull()
    val over = value != null && upTo != null && value > upTo
    val overWords = if (planLimit != null && planLimit == upTo && (billLimit == null || planLimit < billLimit))
        "That is more than this plan still allows." else "That is more than this bill still needs."
    val after = if (bill != null && value != null && !over) billAfter(bill.amountPaise, bill.settledPaise - original.amountPaise, billLimit!!, value) else null
    val supplierName = vendors.firstOrNull { it.id == vendor }?.name.orEmpty()

    fun check() {
        validation = runCatching {
            val entered = Money.parse(amount)
            typedDate(date)
            require(reason.isNotBlank()) { "Enter a reason for this correction." }
            require(followsAmount || entered >= allocated) { "The payment cannot be less than its existing allocations." }
            require(upTo == null || entered <= upTo) { overWords }
        }.exceptionOrNull()?.message
        if (validation == null) review = true
    }

    val density = LocalDensity.current
    Dialog(onDismissRequest = { if (!state.saving) dismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        DialogBars(darkNavigationIcons = true, darkStatusIcons = true)
        // A dialog is its own window: carry the text size across to it.
        CompositionLocalProvider(LocalDensity provides density) {
            Surface(Modifier.fillMaxSize(), color = WebColors.background) {
                Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        IconButton(dismiss, Modifier.semantics { contentDescription = "Back" }, enabled = !state.saving) { WebIcon("back", tint = WebColors.ink) }
                        Text("Correct payment", Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    }
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp).padding(bottom = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        PayNotice(WebColors.track) {
                            FlowRow(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("Was, ${longDateWords(original.date)}", Modifier.padding(end = 10.dp), color = WebColors.muted,
                                    style = MaterialTheme.typography.titleSmall)
                                Text(Money.format(original.amountPaise), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                                    textDecoration = TextDecoration.LineThrough)
                            }
                        }
                        val limitWords = correctionLimitWords(billLimit, bill?.amountPaise, planLimit)
                        val allocationWords = if (followsAmount) null
                            else if (original.allocations.isEmpty()) "Not on a bill, so it stays an advance."
                            else "Existing allocations stay at ${Money.format(allocated)}. Any remaining amount is an advance."
                        BillCard {
                            PayAmountField("What it should be", amount, if (over) "$overWords $limitWords." else limitWords ?: allocationWords,
                                over, !state.saving, inset = 0.dp) { amount = it }
                        }
                        BillCard {
                            Field("Why are you correcting it?", reason, { reason = it }, enabled = !state.saving)
                            DateChips("When", date, { date = it })
                            if (loadedVendors == null) Text("Loading suppliers")
                            Choice("Paid to", vendor, vendors.map { it.id to it.name }, { vendor = it }, emptyLabel = "No supplier")
                            Field("Method and reference", reference, { reference = it }, enabled = !state.saving)
                        }
                        if (bill != null && after != null) PayBillAfter("${bill.description}, after this", after)
                        Text("The old payment is reversed on its own date. Both stay in history, and linked receipts stay linked." +
                            if (original.instalmentId != null) " So does the planned payment." else "",
                            Modifier.padding(horizontal = 10.dp), color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
                        if (noteOpen || note.isNotBlank()) BillCard { Field("Note", note, { noteOpen = true; note = it }, multiline = true, enabled = !state.saving) }
                        else PayAddChips(listOf("Note" to { noteOpen = true }))
                        TextButton(dismiss, Modifier.heightIn(min = 48.dp), enabled = !state.saving,
                            colors = ButtonDefaults.textButtonColors(contentColor = WebColors.alertText)) {
                            Text("Cancel", style = MaterialTheme.typography.titleMedium)
                        }
                    }
                    SaveBar {
                        // Announced when it appears: a refused review changes nothing else on screen.
                        (validation ?: state.actionError)?.let {
                            Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodyMedium)
                        }
                        if (value != null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            MoneySwatch(MoneyKind.CASH)
                            Text("${Money.format(value)} replaces ${Money.format(original.amountPaise)}", style = MaterialTheme.typography.titleSmall)
                        }
                        Button(::check, Modifier.fillMaxWidth().heightIn(min = 56.dp), enabled = !state.saving && loadedVendors != null) {
                            Text("Review correction", style = MaterialTheme.typography.titleMedium)
                        }
                    }
                }
            }
        }
    }
    if (review && value != null) PaySlipDialog(correctionSlip(value, original.amountPaise, original.date, date, supplierName, reason.trim(),
        bill?.description, after?.unpaidPaise)
        .plus(correctionFacts(reference, original.reference, note, original.note, supplierName,
            vendors.firstOrNull { it.id == original.vendorId }?.name.orEmpty(), vendor != original.vendorId.orEmpty())), state.saving, state.actionError, { review = false }) {
        val newVendor = vendor.ifBlank { null }
        val explanation = reason.trim()
        val newDate = date
        val newReference = reference
        val newNote = note
        vm.command("Payment corrected") {
            val id = vm.repository.replacePayment(original.id, snapshot.fingerprint, value, newDate,
                newVendor, newReference, newNote, explanation, key)
            review = false
            dismiss()
            saved(id)
        }
    }
}
