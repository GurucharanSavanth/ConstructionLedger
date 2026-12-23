package com.constructioncost.nativeapp.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.constructioncost.nativeapp.domain.*

/** What the cost of a new bill came from, in one line under "Cost". */
private fun costNote(draft: EntryDraft, calculation: Calculation?): String {
    val lines = draft.get("invoiceLines")
    if (lines.isNotBlank()) {
        val count = LedgerViewModel.readLines(lines).size
        val added = listOfNotNull("discount".takeIf { (calculation?.discountPaise ?: 0) > 0 }, "tax".takeIf { (calculation?.taxPaise ?: 0) > 0 },
            "transport".takeIf { (calculation?.transportPaise ?: 0) > 0 }, "other charges".takeIf { (calculation?.adjustmentPaise ?: 0) > 0 })
        val words = if (added.size < 2) added.joinToString() else added.dropLast(1).joinToString() + " and " + added.last()
        return "$count ${if (count == 1) "line" else "lines"}" + if (words.isEmpty()) "" else ", with $words"
    }
    if (draft.get("mode") != "CALCULATED" || calculation == null) return "Added to your bills"
    return rateNote(draft) ?: "Added to your bills"
}

private fun rateNote(draft: EntryDraft) = workingNote(draft.get("quantity"), draft.get("quantityUnit", "unit"), draft.get("rate"),
    draft.get("rateUnit", "unit"), draft.get("multiplier", "1"))

/** The review step of a bill: what will be saved, then Save entry or Back to edit. */
@Composable
internal fun BillSlip(draft: EntryDraft, money: BillMoney, row: ExpenseRow?, duplicates: List<ExpenseRow>,
    facts: List<Pair<String, String>>, paths: Map<String, String>, saving: Boolean, actionError: String?, save: () -> Unit, back: () -> Unit) {
    SlipDialog(saving, "Save entry", actionError, back, save) {
        BillSlipBody(if (draft.get("revision").isNotBlank()) "Review changes" else "Review entry", draft, money, row, duplicates, facts, paths)
    }
}

/** What stands on a bill's slip, at the review step and beside the form on a wide screen. */
@Composable
internal fun ColumnScope.BillSlipBody(title: String, draft: EntryDraft, money: BillMoney, row: ExpenseRow?, duplicates: List<ExpenseRow>,
    facts: List<Pair<String, String>>, paths: Map<String, String>) {
    val editing = draft.get("revision").isNotBlank()
    val cost = money.costPaise
    val lineText = draft.get("invoiceLines")
    val lines = remember(lineText) { if (lineText.isBlank()) emptyList() else LedgerViewModel.readLines(lineText) }
    // Lines and quantity-and-rate show how they add up; a typed final amount has nothing to add.
    val calculation = runCatching {
        when {
            draft.get("originalLines").isNotBlank() -> null
            // Charges typed and then switched off are not saved, so they are not added here either.
            lines.isNotEmpty() -> if (draft.get("invoiceCharges") == "true") Money.calculate(LedgerViewModel.invoiceDetails(draft))
                else Money.calculate("1", Money.input(Money.sum(lines.map { it.amountPaise })), "1")
            draft.get("mode") == "CALCULATED" -> LedgerViewModel.calculation(draft)
            else -> null
        }
    }.getOrNull()
    SlipHeading(title, RecordKind.BILL)
    if (cost != null) Box(Modifier.padding(top = 8.dp).semantics(mergeDescendants = true) { contentDescription = "Amount: ${Money.format(cost)}" }) {
        FittedAmount(cost, 44.sp)
    }
    Text(draft.get("description"), color = WebColors.muted, style = MaterialTheme.typography.titleMedium)
    if (duplicates.isNotEmpty()) Surface(Modifier.fillMaxWidth().padding(top = 16.dp), shape = RoundedCornerShape(22.dp),
        color = WebColors.alert, contentColor = WebColors.alertInk) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(if (draft.get("vendor").isBlank()) "No supplier, same bill number." else "Same supplier, same bill number.",
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            duplicates.forEach { Text("${it.description}, ${longDateWords(it.date)}, ${Money.format(it.amountPaise)}.", style = MaterialTheme.typography.bodyLarge) }
            Text("Check before saving another cost.", style = MaterialTheme.typography.bodyLarge)
        }
    }
    HorizontalDivider(Modifier.padding(top = 18.dp), thickness = 2.dp, color = WebColors.ink)
    if (cost != null) {
        val was = draft.get("originalAmount").toLongOrNull()?.takeIf { editing }
        SlipRow(MoneyKind.COST, "Cost", if (editing) was?.let { "Was ${Money.format(it)}" } ?: "Replaces the saved cost"
            else costNote(draft, calculation), cost)
        val paid = money.paidPaise
        val unpaid = money.unpaidPaise
        if (editing) {
            if (paid != null) SlipRow(MoneyKind.CASH, "Already paid", "Not changed", paid)
            if (unpaid != null) SlipRow(MoneyKind.UNPAID, "Unpaid",
                if (was != null && row != null) "Was ${Money.format(was - row.settledPaise)}" else "Stays on this bill", unpaid)
        } else {
            if (paid != null && paid > 0) SlipRow(MoneyKind.CASH, "Cash out", paidNote(draft.get("method"), draft.get("reference"), draft.date), paid)
            if (unpaid != null && unpaid > 0) SlipRow(MoneyKind.UNPAID, "Unpaid",
                if (paid == 0L) "Nothing paid yet" else "Stays on this bill", unpaid)
        }
    }
    Column(Modifier.padding(top = 14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        facts.forEach { (name, value) -> SlipFact(name, value) }
    }
    if (calculation != null) Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        HorizontalDivider(color = WebColors.line)
        SmallHeading("How the cost adds up")
        if (lines.isEmpty()) SumRow(if (editing) rateNote(draft) ?: "Goods" else "Goods", Money.format(calculation.basePaise))
        else lines.forEach { line ->
            Column {
                SumRow(line.description, Money.format(line.amountPaise))
                val own = (listOfNotNull(line.nature.takeIf { it.isNotBlank() }?.let(::natureLabel)) +
                    LedgerViewModel.lineClasses(line).values.map { paths[it] ?: it }).joinToString(", ")
                if (own.isNotEmpty()) Text(own, color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (calculation.discountPaise != 0L) SumRow("Discount", "− " + Money.format(calculation.discountPaise))
        if (calculation.taxPaise != 0L) SumRow(
            if (chargeByPercent(draft.get("taxAmount"), draft.get("taxPercent"), true) == true) "Tax, ${draft.get("taxPercent")}%" else "Tax",
            Money.format(calculation.taxPaise))
        if (calculation.transportPaise != 0L) SumRow("Transport", Money.format(calculation.transportPaise))
        if (calculation.adjustmentPaise != 0L) SumRow("Other charge", Money.format(calculation.adjustmentPaise))
        roundingPaise(calculation).takeIf { it != 0L }?.let { SumRow("Rounding", Money.format(it)) }
        HorizontalDivider(thickness = 2.dp, color = WebColors.ink)
        SumRow("Cost", Money.format(calculation.totalPaise), strong = true)
    }
}
