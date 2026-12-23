package com.constructioncost.nativeapp.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.constructioncost.nativeapp.domain.ExpenseRow
import com.constructioncost.nativeapp.domain.Money
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/** From this width the app has a rail in place of its tabs, and calls what it runs on a device, not a phone. */
internal val railFrom = 760.dp

/** What the app's sentences call the thing it runs on. */
@Composable
internal fun deviceWord(): String =
    if (with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() } >= railFrom) "device" else "phone"

/**
 * Whether a list and a record fit side by side. [width] is what the rail leaves; [height] is the whole window's, so the keyboard
 * opening does not change the answer. Larger text needs proportionally more width.
 */
internal fun roomForTwo(width: Dp, height: Dp, fontScale: Float) = width >= 760.dp * maxOf(1f, fontScale) && height >= 600.dp

/** Whether the list being drawn is on a screen with room for two. */
internal val LocalTwoPane = compositionLocalOf { false }
/** What is shown beside or over the list being drawn: "TYPE/id" of a record, or "@id" of a supplier; empty for nothing. */
internal val LocalOpen = compositionLocalOf { "" }

/**
 * A list and, while [open] is not empty, what was picked from it: beside the list where there is room, over it otherwise.
 * The list and the pane stay at the same place in the tree either way, so turning the screen keeps what was typed in them.
 */
@Composable
internal fun Beside(open: String, close: () -> Unit, pane: @Composable (String) -> Unit, list: @Composable (two: Boolean) -> Unit) {
    val density = LocalDensity.current
    val height = with(density) { LocalWindowInfo.current.containerSize.height.toDp() }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val two = roomForTwo(maxWidth, height, density.fontScale)
        val side = (maxWidth * .38f).coerceIn(360.dp, 480.dp)
        val shown = open.isNotEmpty()
        // A covered list keeps its filters and scroll, but TalkBack must not read it behind the record.
        Box(Modifier.fillMaxSize().padding(end = if (two && shown) side else 0.dp).then(if (shown && !two) Modifier.clearAndSetSemantics {} else Modifier)) {
            CompositionLocalProvider(LocalTwoPane provides two, LocalOpen provides open) { list(two) }
        }
        if (shown) Surface(Modifier.align(Alignment.CenterEnd).fillMaxHeight().then(if (two) Modifier.width(side) else Modifier.fillMaxWidth()),
            shape = if (two) RoundedCornerShape(topStart = 28.dp, bottomStart = 28.dp) else RoundedCornerShape(0.dp), color = WebColors.background,
            border = if (two) BorderStroke(1.dp, WebColors.fieldBorder) else null) {
            key(open) { pane(open) }
        }
        // Inside the destination, so it wins over the navigation's own Back.
        BackHandler(shown, close)
    }
}

/**
 * A form and, where there is room, beside it the slip it is writing. [slip] is null while there is nothing to show, and [empty]
 * then says why, where "nothing typed yet" is not the reason.
 * [form] is told whether the slip is showing, so it need not repeat the figures. It keeps its place in the tree either way.
 */
@Composable
internal fun WithSlip(slip: (@Composable ColumnScope.() -> Unit)?, empty: String? = null, foot: @Composable () -> Unit,
    form: @Composable (two: Boolean) -> Unit) {
    val density = LocalDensity.current
    val height = with(density) { LocalWindowInfo.current.containerSize.height.toDp() }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val two = roomForTwo(maxWidth, height, density.fontScale)
        val side = (maxWidth * .38f).coerceIn(360.dp, 480.dp)
        Row(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f)) { form(two) }
            if (two) Column(Modifier.width(side).fillMaxHeight().background(WebColors.ink)) {
                // Only the slip scrolls, so the button under it stays on screen at large text and above the keyboard.
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 24.dp)) {
                    TornSlip(Modifier.testTag("live-slip")) {
                        if (slip != null) slip() else {
                            Text("This will post", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                            Text(empty ?: "It fills in as you type.", Modifier.padding(top = 8.dp), color = WebColors.muted, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
                foot()
            }
        }
    }
}

/** The pale green behind the line whose record is open. It reaches a little past the words, into the card's padding. */
internal fun Modifier.chosen(on: Boolean) = if (!on) this else drawBehind {
    val out = 10.dp.toPx()
    drawRoundRect(WebColors.blueSoft, Offset(-out, 0f), Size(size.width + 2 * out, size.height), CornerRadius(12.dp.toPx()))
}

/** Bills as a table needs this much list, at normal text. */
internal val billTableWidth = 600.dp
private val tableDay = DateTimeFormatter.ofPattern("d MMM")

@Composable
private fun TableRow(modifier: Modifier, date: @Composable () -> Unit, bill: @Composable ColumnScope.() -> Unit, amount: @Composable () -> Unit,
    unpaid: @Composable () -> Unit) {
    val scale = maxOf(1f, LocalDensity.current.fontScale)
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.width(60.dp * scale)) { date() }
        Column(Modifier.weight(1f), content = bill)
        Box(Modifier.width(128.dp * scale), contentAlignment = Alignment.CenterEnd) { amount() }
        Box(Modifier.width(112.dp * scale), contentAlignment = Alignment.CenterEnd) { unpaid() }
    }
}

@Composable
internal fun BillTableHead(modifier: Modifier) {
    val word: @Composable (String) -> Unit = { Text(it, color = WebColors.muted, style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.End) }
    Column(modifier) {
        TableRow(Modifier.fillMaxWidth().padding(vertical = 10.dp), { word("Date") }, { word("Bill") }, { word("Amount") }, { word("Unpaid") })
        HorizontalDivider(thickness = 2.dp, color = WebColors.ink)
    }
}

/** One bill in the table: the supplier stays under the bill, and the two figures are read out with their names. */
@Composable
internal fun BillTableRow(bill: ExpenseRow, modifier: Modifier, selected: Boolean, divider: Boolean, open: () -> Unit) {
    Column(modifier.chosen(selected)) {
        if (divider) HorizontalDivider(color = WebColors.line)
        TableRow(Modifier.fillMaxWidth().clickable(onClick = open).semantics { if (selected) this.selected = true }.heightIn(min = 60.dp).padding(vertical = 8.dp),
            { Text(runCatching { LocalDate.parse(bill.date).format(tableDay) }.getOrDefault(bill.date), color = WebColors.muted, style = MaterialTheme.typography.bodyMedium) },
            {
                Text(bill.description, style = MaterialTheme.typography.titleMedium)
                Text(bill.vendorName.ifBlank { "No supplier" }, color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
            },
            { Box(Modifier.semantics { contentDescription = "Amount ${Money.format(bill.amountPaise)}" }) { FittedAmount(bill.amountPaise, 16.sp) } },
            {
                Text(Money.format(bill.outstandingPaise), Modifier.semantics { contentDescription = "Unpaid ${Money.format(bill.outstandingPaise)}" },
                    color = if (bill.outstandingPaise > 0) WebColors.alertText else WebColors.muted, maxLines = 1, softWrap = false,
                    fontWeight = if (bill.outstandingPaise > 0) FontWeight.Bold else FontWeight.Normal, style = MaterialTheme.typography.bodyLarge)
            })
    }
}
