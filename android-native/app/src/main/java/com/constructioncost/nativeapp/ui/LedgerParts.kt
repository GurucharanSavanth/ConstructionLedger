package com.constructioncost.nativeapp.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.DrawStyle
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.compose.ui.unit.sp
import com.constructioncost.nativeapp.domain.Money
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

// Shared parts of the ledger design. Screens hand in posted paise; nothing here changes what is saved.

/**
 * The money behind the settled picture. Settled money sits in both books once: bills are settled plus unpaid,
 * net cash is settled plus what was paid but is not on a bill. The fractions are only for drawing.
 */
internal data class MoneySplit(val recordedPaise: Long, val settledPaise: Long, val unpaidPaise: Long, val cashPaise: Long,
    val notOnBillPaise: Long, val settledFraction: Double, val notOnBillFraction: Double)

private fun fraction(part: Long, whole: Long) = if (whole > 0) (part.toDouble() / whole).coerceIn(0.0, 1.0) else 0.0

/** [netCashPaise] is payments less refunds. Figures are never clamped, so they always add up. */
internal fun moneySplit(recordedPaise: Long, outstandingPaise: Long, netCashPaise: Long): MoneySplit {
    val settled = Math.subtractExact(recordedPaise, outstandingPaise)
    val notOnBill = Math.subtractExact(netCashPaise, settled)
    return MoneySplit(recordedPaise, settled, outstandingPaise, netCashPaise, notOnBill,
        fraction(settled, recordedPaise), fraction(notOnBill, outstandingPaise))
}

/** Above this text size side-by-side controls and totals stack. */
@Composable @ReadOnlyComposable
internal fun largeText() = LocalDensity.current.fontScale > 1.3f

/** Draws SVG path data, as written on the design boards, in the current drawing units. */
internal fun DrawScope.svg(data: String, color: Color, style: DrawStyle = Fill) =
    drawPath(PathParser().parsePathString(data).toPath(), color, style = style)

private fun roundStroke(width: Float) = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round)

/** Record shapes, told apart by shape first and colour second. */
internal enum class RecordKind { BILL, CASH, REFUND, APPLY, PLAN, LATE, WORK }

/** [description] is only for a mark that stands alone; beside its own words it stays silent. */
@Composable
internal fun RecordMark(kind: RecordKind, modifier: Modifier = Modifier, size: Dp = 44.dp, description: String? = null) {
    Canvas(modifier.size(size).then(if (description == null) Modifier else Modifier.semantics { contentDescription = description })) {
        scale(this.size.minDimension / 44f, pivot = Offset.Zero) {
            val middle = Offset(22f, 22f)
            when (kind) {
                RecordKind.BILL -> {
                    svg("M8 4h28v37l-4.7-3.5-4.6 3.5-4.7-3.5-4.7 3.5-4.6-3.5L8 41z", WebColors.ink)
                    svg("M14 14h16M14 21h16M14 28h9", Color.White, roundStroke(2.6f))
                }
                RecordKind.CASH -> {
                    drawCircle(WebColors.settled, 19f, middle)
                    svg("M16 28L28 16M18 16h10v10", Color.White, roundStroke(3f))
                }
                RecordKind.REFUND -> {
                    drawCircle(Color.White, 18f, middle)
                    drawCircle(WebColors.settled, 18f, middle, style = Stroke(3f))
                    svg("M28 16L16 28M26 28H16V18", WebColors.settled, roundStroke(3f))
                }
                RecordKind.APPLY -> {
                    drawCircle(Color(0xFFA9DDCB), 19f, middle)
                    svg("M13 18h16l-4-4M31 26H15l4 4", WebColors.ink, roundStroke(2.8f))
                }
                RecordKind.PLAN, RecordKind.LATE -> {
                    val ink = if (kind == RecordKind.LATE) WebColors.alertText else WebColors.ink
                    if (kind == RecordKind.LATE) drawCircle(WebColors.alert, 18f, middle)
                    drawCircle(ink, 18f, middle, style = Stroke(2.6f, cap = StrokeCap.Round,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 4.5f))))
                    svg("M22 13v9.5l6 4", ink, roundStroke(2.8f))
                }
                RecordKind.WORK -> {
                    drawRoundRect(WebColors.mint, Offset(3f, 3f), Size(38f, 38f), CornerRadius(13f))
                    svg("M14 30l1.2-5L27 13.2l3.8 3.8L19 28.8z", WebColors.ink, roundStroke(2.6f))
                }
            }
        }
    }
}

/** What a swatch stands for; its shape says so as well as its colour. */
internal enum class MoneyKind { COST, CASH, UNPAID, FREE, PLAN, REVERSED }

/** Cost and unpaid are square, cash and free money round, plans dashed, reversals hollow. */
@Composable
internal fun MoneySwatch(kind: MoneyKind, width: Dp = 10.dp, height: Dp = width) {
    val square = RoundedCornerShape(if (width == height) 2.dp else 3.dp)
    val box = Modifier.size(width, height)
    when (kind) {
        MoneyKind.COST -> Box(box.background(WebColors.ink, square))
        MoneyKind.CASH -> Box(box.background(WebColors.settled, CircleShape))
        MoneyKind.UNPAID -> Box(box.background(WebColors.gaugeUnpaid, square))
        MoneyKind.FREE -> Box(box.background(WebColors.free, CircleShape))
        MoneyKind.REVERSED -> Box(box.border(3.dp, WebColors.settled, CircleShape))
        MoneyKind.PLAN -> Box(box.dashed(WebColors.ink, 3.dp))
    }
}

internal fun Modifier.dashed(color: Color, corner: Dp, fill: Color = Color.Transparent) = drawBehind {
    val stroke = 1.5.dp.toPx()
    val radius = CornerRadius(corner.toPx())
    drawRoundRect(fill, cornerRadius = radius)
    drawRoundRect(color, Offset(stroke / 2, stroke / 2), Size(size.width - stroke, size.height - stroke), radius,
        Stroke(stroke, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()))))
}

/** Thin bar of the settled part and the [rest]. It only repeats figures written beside it, so it has no words of its own. */
@Composable
internal fun SplitBar(settledPaise: Long, totalPaise: Long, modifier: Modifier = Modifier, height: Dp = 6.dp, rest: Color = WebColors.gaugeUnpaid) {
    if (totalPaise <= 0) return
    val settled = fraction(settledPaise, totalPaise).toFloat()
    Row(modifier.fillMaxWidth().height(height).clip(CircleShape), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        if (settled > 0f) Box(Modifier.weight(settled).fillMaxHeight().background(WebColors.settled))
        if (settled < 1f) Box(Modifier.weight(1f - settled).fillMaxHeight().background(rest))
    }
}

private fun Modifier.opens(click: (() -> Unit)?) = if (click == null) semantics(mergeDescendants = true) {} else clickable(onClick = click)

private val smallestAmount = 9.sp

/** An amount that shrinks to stay on one line, so figures never wrap or run together. */
@Composable
internal fun FittedAmount(paise: Long, size: TextUnit, color: Color = Color.Unspecified) {
    Text(Money.format(paise), color = color, maxLines = 1, softWrap = false, fontWeight = FontWeight.Bold,
        autoSize = TextAutoSize.StepBased(minFontSize = smallestAmount, maxFontSize = size))
}

/** Whether a [FittedAmount] can stay whole in a width. Where it cannot, side-by-side figures become rows. */
@Composable
internal fun amountFits(): (Long, Dp) -> Boolean {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val style = LocalTextStyle.current.copy(fontSize = smallestAmount, fontWeight = FontWeight.Bold)
    return { paise, width -> with(density) { measurer.measure(Money.format(paise), style, softWrap = false).size.width <= width.toPx() } }
}

/** A full-width swatch, label and amount: how side-by-side figures read at very large text. */
@Composable
private fun FigureLine(kind: MoneyKind, label: String, paise: Long, click: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().opens(click).heightIn(min = 48.dp).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        MoneySwatch(kind, 14.dp)
        FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, Modifier.padding(end = 10.dp), style = MaterialTheme.typography.titleMedium)
            Text(Money.format(paise), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun BookEdge(label: String, paise: Long, click: (() -> Unit)?) {
    FlowRow(Modifier.fillMaxWidth().opens(click).heightIn(min = 48.dp), horizontalArrangement = Arrangement.SpaceBetween,
        itemVerticalAlignment = Alignment.CenterVertically, verticalArrangement = Arrangement.Center) {
        Text(label, Modifier.padding(end = 10.dp), style = MaterialTheme.typography.labelLarge)
        Text(Money.format(paise), fontSize = 19.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp)
    }
}

/**
 * Bills run along the top edge, cash along the bottom; what is settled belongs to both. Each figure can open its list.
 * The words sit inside the picture while all of them fit; otherwise it is drawn bare above labelled rows.
 */
@Composable
internal fun MoneyPicture(split: MoneySplit, modifier: Modifier = Modifier, onBills: (() -> Unit)? = null, onSettled: (() -> Unit)? = null,
    onUnpaid: (() -> Unit)? = null, onNotOnBill: (() -> Unit)? = null, onCash: (() -> Unit)? = null,
    topLabel: String = "Bills", bottomLabel: String = "Cash out") {
    val settled = split.settledPaise != 0L
    val unpaid = split.unpaidPaise != 0L
    val free = split.notOnBillPaise != 0L
    val both = settled && (unpaid || free)
    // Proportional within limits, so both sides keep room for their words.
    val left = split.settledFraction.toFloat().coerceIn(.35f, .65f)
    val share = split.notOnBillFraction.toFloat().coerceAtMost(.25f)
    val large = largeText()
    val fits = amountFits()
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val height = 108.dp * density.fontScale.coerceAtLeast(1f)
    val note = "${Money.format(split.notOnBillPaise)} paid, not on a bill"
    val noteStyle = MaterialTheme.typography.labelMedium
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val leftWidth = if (!settled) 0.dp else if (both) (maxWidth - 3.dp) * left else maxWidth
        val rightWidth = if (settled) maxWidth - 3.dp - leftWidth else maxWidth
        val noteWidth = rightWidth - max(12.dp, rightWidth * share) - 8.dp
        fun noteFits() = noteWidth > 0.dp && with(density) {
            measurer.measure(Money.format(split.notOnBillPaise), noteStyle, softWrap = false).size.width <= noteWidth.toPx() &&
                measurer.measure(note, noteStyle, constraints = Constraints(maxWidth = noteWidth.roundToPx())).size.height <= ((height - 3.dp) / 2).roundToPx()
        }
        val words = !large && (!settled || fits(split.settledPaise, leftWidth - 28.dp)) &&
            (!unpaid || fits(split.unpaidPaise, rightWidth - 20.dp)) && (!free || noteFits())
        fun Modifier.figure(click: (() -> Unit)?) = if (words) opens(click) else this
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            BookEdge(topLabel, split.recordedPaise, onBills)
            if (settled || unpaid || free) Row(Modifier.fillMaxWidth().height(if (words) height else 108.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                if (settled) Column(Modifier.weight(if (both) left else 1f).fillMaxHeight()
                    .clip(RoundedCornerShape(16.dp, 4.dp, 4.dp, 16.dp)).background(WebColors.settled).figure(onSettled).padding(horizontal = 14.dp),
                    verticalArrangement = Arrangement.Center) {
                    if (words) {
                        Text("Settled", color = Color.White, style = MaterialTheme.typography.bodyMedium)
                        FittedAmount(split.settledPaise, 19.sp, Color.White)
                    }
                }
                if (unpaid || free) Column(Modifier.weight(if (both) 1f - left else 1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    if (unpaid) Column(Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(4.dp, 16.dp, 16.dp, 4.dp))
                        .background(WebColors.gaugeUnpaid).figure(onUnpaid).padding(horizontal = 10.dp), verticalArrangement = Arrangement.Center) {
                        if (words) {
                            Text("Unpaid", color = WebColors.alertInk, style = MaterialTheme.typography.labelMedium)
                            FittedAmount(split.unpaidPaise, 15.sp, WebColors.alertInk)
                        }
                    } else Spacer(Modifier.weight(1f))
                    if (free) Row(Modifier.weight(1f).fillMaxWidth().figure(onNotOnBill), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        // Without words beside it the free part needs no limit.
                        Box(Modifier.widthIn(min = 12.dp).fillMaxWidth(if (words) share else split.notOnBillFraction.toFloat()).fillMaxHeight()
                            .background(WebColors.free, RoundedCornerShape(4.dp, 10.dp, 10.dp, 4.dp)))
                        if (words) Text(note, Modifier.weight(1f), style = noteStyle)
                    } else Spacer(Modifier.weight(1f))
                }
            }
            if (!words) Column {
                if (settled) FigureLine(MoneyKind.CASH, "Settled", split.settledPaise, onSettled)
                if (unpaid) FigureLine(MoneyKind.UNPAID, "Unpaid", split.unpaidPaise, onUnpaid)
                if (free) FigureLine(MoneyKind.FREE, "Paid, not on a bill", split.notOnBillPaise, onNotOnBill)
            }
            BookEdge(bottomLabel, split.cashPaise, onCash)
        }
    }
}

/** The settled picture before there is anything to put in it. */
@Composable
internal fun EmptyMoneyPicture() {
    @Composable fun slot(words: String, modifier: Modifier) =
        Box(modifier.dashed(WebColors.fieldBorder, 14.dp).padding(horizontal = 12.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
            Text(words, color = WebColors.muted, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
        }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        BookEdge("Bills", 0, null)
        if (largeText()) Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            listOf("Bills you have paid", "Still unpaid", "Paid ahead").forEach { slot(it, Modifier.fillMaxWidth().heightIn(min = 48.dp)) }
        } else Row(Modifier.fillMaxWidth().heightIn(min = 108.dp).height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            slot("Bills you have paid", Modifier.weight(.63f).fillMaxHeight())
            Column(Modifier.weight(.37f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                slot("Still unpaid", Modifier.fillMaxWidth().weight(1f))
                slot("Paid ahead", Modifier.fillMaxWidth().weight(1f))
            }
        }
        BookEdge("Cash out", 0, null)
    }
}

/** One part of what a form is about to save. Without [paise] it is a plain statement such as "No new cash". */
internal data class SaveFigure(val kind: MoneyKind, val label: String, val paise: Long? = null)

/** What will be saved, one column per kind of money; titled rows at very large text or when a column is too narrow. */
@Composable
internal fun SaveColumns(figures: List<SaveFigure>, modifier: Modifier = Modifier) {
    val large = largeText()
    val fits = amountFits()
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val amounts = figures.filter { it.paise != null }
        val column = (maxWidth - 10.dp * (amounts.size - 1)) / amounts.size.coerceAtLeast(1)
        val rows = large || !amounts.all { fits(it.paise!!, column) }
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (rows) {
                if (amounts.isNotEmpty()) Text("This will be saved", style = MaterialTheme.typography.titleMedium)
                amounts.forEach { HorizontalDivider(color = WebColors.line); FigureLine(it.kind, it.label, it.paise!!) }
            } else if (amounts.isNotEmpty()) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                amounts.forEach { figure ->
                    Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            MoneySwatch(figure.kind)
                            Text(figure.label, color = WebColors.muted, style = MaterialTheme.typography.titleSmall)
                        }
                        FittedAmount(figure.paise!!, 18.sp, if (figure.kind == MoneyKind.UNPAID) WebColors.alertText else WebColors.ink)
                    }
                }
            }
            figures.filter { it.paise == null }.forEach { Text(it.label, color = WebColors.muted, style = MaterialTheme.typography.labelLarge) }
        }
    }
}

/** The white foot of a form, holding what will be saved and the button that reviews it. */
@Composable
internal fun SaveBar(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp), color = Color.White) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(11.dp), content = content)
    }
}

/** A slip of paper: rounded head, torn foot. */
private object TornPaper : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline = with(density) {
        val corner = 26.dp.toPx() * 2
        val depth = 12.dp.toPx()
        val teeth = (size.width / 22.dp.toPx()).roundToInt().coerceAtLeast(1)
        val tooth = size.width / teeth
        Outline.Generic(Path().apply {
            arcTo(Rect(0f, 0f, corner, corner), 180f, 90f, true)
            arcTo(Rect(size.width - corner, 0f, size.width, corner), 270f, 90f, false)
            lineTo(size.width, size.height - depth)
            repeat(teeth) {
                lineTo(size.width - tooth * (it + .5f), size.height)
                lineTo(size.width - tooth * (it + 1), size.height - depth)
            }
            close()
        })
    }
}

/** The review slip, drawn on the dark ground of a review step. */
@Composable
internal fun TornSlip(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier.fillMaxWidth(), shape = TornPaper, color = Color.White, contentColor = WebColors.ink) {
        Column(Modifier.padding(start = 22.dp, end = 22.dp, top = 22.dp, bottom = 26.dp), content = content)
    }
}

/** Words with their figures at the end of the line; the figures move underneath before the words are crushed. */
@Composable
private fun WordsAndFigures(modifier: Modifier, words: @Composable ColumnScope.() -> Unit, figures: @Composable ColumnScope.() -> Unit) {
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End), itemVerticalAlignment = Alignment.CenterVertically,
        verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Column(Modifier.weight(1f).widthIn(min = 110.dp), verticalArrangement = Arrangement.spacedBy(2.dp), content = words)
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp), content = figures)
    }
}

/** One effect of saving, as listed on the slip. */
@Composable
internal fun SlipRow(kind: MoneyKind, title: String, note: String, paise: Long) {
    val large = largeText()
    val amount = if (paise < 0) "− " + Money.format(-paise) else Money.format(paise)
    Column {
        Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.heightIn(min = 60.dp).padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            MoneySwatch(kind, if (kind == MoneyKind.PLAN) 9.dp else 12.dp, 34.dp)
            WordsAndFigures(Modifier.weight(1f), words = {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(note, color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
                if (large) Text(amount, fontSize = 19.sp, fontWeight = FontWeight.Bold)
            }) { if (!large) Text(amount, fontSize = 19.sp, fontWeight = FontWeight.Bold) }
        }
        HorizontalDivider(color = WebColors.line)
    }
}

/** The segmented control, turned into a column of choices with a tick at very large text. */
@Composable
internal fun StackingSwitch(options: List<Pair<String, String>>, selected: String, modifier: Modifier = Modifier,
    describe: (String) -> String? = { null }, select: (String) -> Unit) {
    if (!largeText()) WebTabs(options, selected, modifier, describe, select)
    else Column(modifier.fillMaxWidth().background(WebColors.track, RoundedCornerShape(26.dp)).padding(5.dp).selectableGroup(),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        options.forEach { (key, label) ->
            val on = key == selected
            Surface(selected = on, onClick = { select(key) }, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)
                .semantics { describe(key)?.let { contentDescription = it } },
                shape = RoundedCornerShape(22.dp), color = if (on) WebColors.blue else Color.Transparent, contentColor = if (on) Color.White else WebColors.ink) {
                Row(Modifier.padding(horizontal = 18.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    if (on) SetupIcon("check", tint = Color.White, strokeWidth = 2.8f)
                }
            }
        }
    }
}

/** A choice chip. One that is not picked keeps an outline, so it reads as a button in bright sun. */
@Composable
internal fun PickChip(text: String, selected: Boolean, modifier: Modifier = Modifier, icon: String? = null, menu: Boolean = false, onClick: () -> Unit) {
    Surface(selected = selected, onClick = onClick, modifier = modifier.heightIn(min = 48.dp), shape = CircleShape,
        color = if (selected) WebColors.blue else Color.White, contentColor = if (selected) Color.White else WebColors.ink,
        border = if (selected) null else BorderStroke(1.5.dp, WebColors.fieldBorder)) {
        Row(Modifier.padding(horizontal = 15.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (icon != null) WebIcon(icon, Modifier.size(18.dp), LocalContentColor.current)
            Text(text, style = MaterialTheme.typography.labelLarge)
            if (menu) WebIcon("chevron", Modifier.size(18.dp).rotate(90f), LocalContentColor.current)
        }
    }
}

/** Today, Yesterday or a date from the picker. [value] stays the same yyyy-MM-dd text that [DateField] edits. */
@Composable
internal fun DateChips(label: String, value: String, change: (String) -> Unit, modifier: Modifier = Modifier,
    today: LocalDate = rememberLedgerDate().today) {
    val context = LocalContext.current
    val day = runCatching { LocalDate.parse(value) }.getOrNull()
    val yesterday = today.minusDays(1)
    val other = day != null && day != today && day != yesterday
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, Modifier.padding(end = 10.dp), style = MaterialTheme.typography.titleSmall)
            Text(longDateWords(value), color = WebColors.muted, style = MaterialTheme.typography.titleSmall)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            // The picked date shows only itself, so TalkBack is told that a tap picks again.
            if (other) PickChip(shortDate(value), true, Modifier.semantics { onClick("Choose another date", null) }, "calendar") { pickDate(context, value, change) }
            PickChip("Today", day == today) { change(today.toString()) }
            PickChip("Yesterday", day == yesterday) { change(yesterday.toString()) }
            if (!other) PickChip("Other date", false, icon = "calendar") { pickDate(context, value, change) }
        }
    }
}

/** An optional detail that has not been filled in: "+ Stage". */
@Composable
internal fun AddChip(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Surface(onClick = onClick, modifier = modifier.heightIn(min = 48.dp), shape = CircleShape, color = Color.White) {
        Row(Modifier.padding(start = 10.dp, end = 15.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            WebIcon("add", Modifier.size(18.dp), WebColors.settled)
            Text(label, style = MaterialTheme.typography.labelLarge)
        }
    }
}

internal data class FilledDetail(val label: String, val value: String, val open: () -> Unit)

/** Details already filled in, one row each, opening the same way as their chips. */
@Composable
internal fun FilledRows(details: List<FilledDetail>, modifier: Modifier = Modifier) {
    val large = largeText()
    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(28.dp), color = Color.White) {
        Column(Modifier.padding(horizontal = 18.dp, vertical = 4.dp)) {
            details.forEachIndexed { index, detail ->
                if (index > 0) HorizontalDivider(color = WebColors.line)
                Row(Modifier.fillMaxWidth().clickable(onClick = detail.open).heightIn(min = 50.dp).padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (large) Column(Modifier.weight(1f)) {
                        Text(detail.label, color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
                        Text(detail.value, style = MaterialTheme.typography.titleMedium)
                    } else {
                        Text(detail.label, color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
                        Text(detail.value, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.End)
                    }
                    WebIcon("chevron", Modifier.size(18.dp), WebColors.muted)
                }
            }
        }
    }
}

/** How a ledger line's amount is drawn. A plan is pencilled in (dashed): it is not money yet. */
internal enum class AmountStyle { PLAIN, CASH_OUT, PLANNED, LATE }

/** The date column that leads a ledger line, with the year when it is not [today]'s. */
@Composable
internal fun DateLead(iso: String, today: LocalDate = LocalDate.now()) {
    val day = runCatching { LocalDate.parse(iso) }.getOrNull()
    // Room for the widest month or a year at this text size, so every row's words start at one edge.
    val widest = with(LocalDensity.current) { MaterialTheme.typography.labelMedium.fontSize.toDp() } * 2.4f
    Column(Modifier.widthIn(min = maxOf(40.dp, widest))) {
        Text(day?.dayOfMonth?.toString() ?: "–", fontSize = 18.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold)
        Text(day?.format(DateTimeFormatter.ofPattern("MMM")).orEmpty(), color = WebColors.muted, style = MaterialTheme.typography.labelMedium)
        if (day != null && day.year != today.year) Text(day.year.toString(), color = WebColors.muted, style = MaterialTheme.typography.labelSmall)
    }
}

/**
 * One line of the ledger: a mark or [DateLead], what it was, and its amount. [bar] is settled to total for a
 * part-paid bill. [warn] colours a [status] that needs doing; the words must say so too.
 */
@Composable
internal fun LedgerLine(title: String, subtitle: String, paise: Long?, lead: @Composable () -> Unit, modifier: Modifier = Modifier,
    status: String = "", warn: Boolean = false, style: AmountStyle = AmountStyle.PLAIN, bar: Pair<Long, Long>? = null,
    divider: Boolean = true, statusDescription: String? = null, selected: Boolean = false, click: () -> Unit) {
    val large = largeText()
    val figures: @Composable () -> Unit = {
        if (paise != null) {
            val late = style == AmountStyle.LATE
            val drawn = if (style != AmountStyle.PLANNED && !late) Modifier else Modifier
                .dashed(if (late) WebColors.alertText else WebColors.ink, 10.dp, if (late) WebColors.alert else Color.Transparent)
                .padding(horizontal = 8.dp, vertical = 1.dp)
            Text(Money.format(paise), drawn, color = if (style == AmountStyle.CASH_OUT) WebColors.settled else Color.Unspecified,
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        }
        if (status.isNotBlank()) Text(status, if (statusDescription == null) Modifier else Modifier.semantics { contentDescription = statusDescription },
            color = if (warn) WebColors.alertText else WebColors.muted, style = MaterialTheme.typography.bodyMedium)
    }
    Column(modifier.chosen(selected)) {
        if (divider) HorizontalDivider(color = WebColors.line)
        Row(Modifier.fillMaxWidth().clickable(onClick = click).semantics { if (selected) this.selected = true }.heightIn(min = 60.dp).padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            lead()
            WordsAndFigures(Modifier.weight(1f), words = {
                Text(title, style = MaterialTheme.typography.titleMedium)
                if (subtitle.isNotBlank()) Text(subtitle, color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
                if (bar != null) SplitBar(bar.first, bar.second, Modifier.padding(top = 4.dp))
                if (large) figures()
            }) { if (!large) figures() }
        }
    }
}
