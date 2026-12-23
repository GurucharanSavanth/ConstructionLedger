package com.constructioncost.nativeapp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.constructioncost.nativeapp.domain.Calculation
import com.constructioncost.nativeapp.domain.Money

/** A name with its figure; the figure moves underneath when both do not fit. */
@Composable
internal fun SumRow(name: String, value: String, modifier: Modifier = Modifier, strong: Boolean = false, hint: String = "") {
    val style = if (strong) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium
    FlowRow(modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.SpaceBetween) {
        Row(Modifier.padding(end = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(name, style = style)
            if (hint.isNotBlank()) Text(hint, color = WebColors.muted, style = MaterialTheme.typography.bodyLarge)
        }
        Text(value, style = style, fontWeight = FontWeight.Bold)
    }
}

/** Goods, discount, tax and charges, adding up to the cost. The same draft keys serve quantity-and-rate and invoice lines. */
@Composable
internal fun ChargesSum(draft: EntryDraft, change: (String, String) -> Unit, result: Result<Calculation>, goods: Boolean,
    collapsed: Boolean, expand: () -> Unit, showError: Boolean) {
    val value = result.getOrNull()
    fun money(part: (Calculation) -> Long) = value?.let { Money.format(part(it)) } ?: "—"
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (goods) SumRow("Goods", money { it.basePaise }, Modifier.padding(vertical = 6.dp))
        if (!collapsed) {
            ChargeRow("Discount", "", value?.let { "− " + Money.format(it.discountPaise) } ?: "—", draft, change, "discountAmount", "discountPercent", false)
            ChargeRow("Tax", value?.let { "on " + Money.format(it.basePaise - it.discountPaise) }.orEmpty(), money { it.taxPaise },
                draft, change, "taxAmount", "taxPercent", true)
        }
        PlainCharge("Transport", "Not taxed", draft, change, "transport")
        if (!collapsed) PlainCharge("Other charge", "Adds only", draft, change, "adjustment")
        else {
            HorizontalDivider(color = WebColors.line)
            Row(Modifier.fillMaxWidth().clickable(onClick = expand).heightIn(min = 50.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Discount, tax or other charge", Modifier.weight(1f), color = WebColors.blue, style = MaterialTheme.typography.titleSmall)
                WebIcon("chevron", Modifier.size(20.dp).rotate(90f))
            }
        }
        val rounding = value?.let(::roundingPaise) ?: 0L
        if (rounding != 0L) SumRow("Rounding", Money.format(rounding))
        HorizontalDivider(thickness = 2.dp, color = WebColors.ink)
        SumRow("Cost", money { it.totalPaise }, strong = true)
        if (showError) result.exceptionOrNull()?.message?.let { ErrorText(it) }
    }
}

/** Discount or tax, typed as rupees or as a percentage. Switching moves what was typed to the other of the two draft keys. */
@Composable
private fun ChargeRow(title: String, hint: String, result: String, draft: EntryDraft, change: (String, String) -> Unit,
    amountKey: String, percentKey: String, percentFirst: Boolean) {
    // Starts as the bill is stored, so clearing the box to retype it cannot turn a percentage into rupees.
    var chosen by rememberSaveable(draft.id, amountKey) {
        mutableStateOf(chargeByPercent(draft.get(amountKey), draft.get(percentKey), percentFirst) ?: percentFirst)
    }
    val percent = chargeByPercent(draft.get(amountKey), draft.get(percentKey), chosen)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        HorizontalDivider(color = WebColors.line)
        SumRow(title, result, hint = hint)
        if (percent == null) {
            ChargeBox("$title amount (₹)", draft, change, amountKey, Modifier.fillMaxWidth())
            ChargeBox("$title percentage", draft, change, percentKey, Modifier.fillMaxWidth())
        } else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            ChargeBox(if (percent) "$title percentage" else "$title amount (₹)", draft, change, if (percent) percentKey else amountKey, Modifier.weight(1f))
            Row(Modifier.background(WebColors.track, RoundedCornerShape(17.dp)).padding(2.dp)) {
                listOf(false to "₹", true to "%").forEach { (asPercent, sign) ->
                    val on = asPercent == percent
                    Surface(selected = on, onClick = {
                        if (!on) {
                            chosen = asPercent
                            val from = if (asPercent) amountKey else percentKey
                            val typed = draft.get(from)
                            if (typed.isNotBlank() && typed != "0") {
                                change(if (asPercent) percentKey else amountKey, typed)
                                change(from, "0")
                            }
                        }
                    }, modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .semantics { contentDescription = "$title as ${if (asPercent) "a percentage" else "an amount"}" },
                        shape = RoundedCornerShape(15.dp), color = if (on) WebColors.blue else Color.Transparent,
                        contentColor = if (on) Color.White else WebColors.ink) {
                        Box(Modifier.padding(horizontal = 8.dp), contentAlignment = Alignment.Center) { Text(sign, style = MaterialTheme.typography.titleMedium) }
                    }
                }
            }
        }
    }
}

@Composable
private fun PlainCharge(title: String, note: String, draft: EntryDraft, change: (String, String) -> Unit, key: String) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        HorizontalDivider(color = WebColors.line)
        val words: @Composable () -> Unit = {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(note, color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
        }
        if (largeText()) {
            Column { words() }
            ChargeBox(title, draft, change, key, Modifier.fillMaxWidth())
        } else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f)) { words() }
            ChargeBox(title, draft, change, key, Modifier.width(132.dp))
        }
    }
}

/** A stored "0" nobody has typed here shows as an empty box, so typing cannot run on from it. */
@Composable
private fun ChargeBox(description: String, draft: EntryDraft, change: (String, String) -> Unit, key: String, modifier: Modifier) {
    var typed by rememberSaveable(draft.id, key) { mutableStateOf(false) }
    val value = draft.get(key)
    BillInput(if (!typed && value == "0") "" else value, { typed = true; change(key, it) }, modifier,
        description = description, placeholder = "0", numeric = true, alignEnd = true,
        transformation = if (key.endsWith("Percent")) VisualTransformation.None else groupRupees)
}
