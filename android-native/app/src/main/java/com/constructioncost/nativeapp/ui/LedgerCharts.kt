package com.constructioncost.nativeapp.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.text.style.TextAlign
import com.constructioncost.nativeapp.domain.InstalmentRow
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.constructioncost.nativeapp.domain.InsightRow
import com.constructioncost.nativeapp.domain.Money
import com.constructioncost.nativeapp.domain.MonthlyRow
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import kotlin.math.max
import kotlin.math.min

internal data class InsightSegment(val name: String, val amountPaise: Long, val row: InsightRow?)

internal fun insightDonutSegments(comparison: InsightComparison): List<InsightSegment> =
    comparison.ranked.take(5).map { InsightSegment(it.name, it.amountPaise, it) } +
        if (comparison.other.isEmpty()) emptyList() else listOf(InsightSegment("Other", comparison.otherPaise, null))

internal fun cashChartMonths(rows: List<MonthlyRow>): List<MonthlyRow> = rows.sortedBy { it.month }.takeLast(12)

/** Running recorded cost per calendar month; months without bills stay flat so the slope is honest about time. */
internal fun cumulativeCost(rows: List<MonthlyRow>): List<Pair<YearMonth, Long>> {
    val byMonth = rows.associate { YearMonth.parse(it.month) to it.recordedPaise }
    val first = byMonth.keys.minOrNull() ?: return emptyList()
    val last = byMonth.keys.maxOrNull() ?: return emptyList()
    var total = 0L
    return generateSequence(first) { it.plusMonths(1) }.takeWhile { it <= last }
        .map { total = Math.addExact(total, byMonth[it] ?: 0L); it to total }.toList()
}

// Coordinates only use floating point; displayed values and grouping stay in integer paise.
internal fun cashChartY(amountPaise: Long, minimum: Long, maximum: Long): Float =
    if (minimum == maximum) 1f else
        ((maximum.toDouble() - amountPaise.toDouble()) / (maximum.toDouble() - minimum.toDouble())).toFloat().coerceIn(0f, 1f)

@Composable
internal fun InsightDonut(comparison: InsightComparison, select: (InsightRow) -> Unit) {
    val segments = insightDonutSegments(comparison)
    var showOther by remember(comparison.other) { mutableStateOf(false) }
    if (segments.isEmpty()) return
    val colors = WebColors.chart
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Cost distribution",style=MaterialTheme.typography.titleLarge)
        Box(Modifier.size(208.dp).align(Alignment.CenterHorizontally), contentAlignment = Alignment.Center) {
            Canvas(Modifier.matchParentSize().clearAndSetSemantics {}) {
                val width = 28.dp.toPx()
                val inset = width / 2
                val diameter = size.minDimension - width
                val gap = if (segments.size > 1) 1.6f else 0f
                var start = -90f
                segments.forEachIndexed { index, segment ->
                    val sweep = (segment.amountPaise.toDouble() / comparison.totalPaise.toDouble() * 360).toFloat()
                    drawArc(colors[index], start + gap / 2, (sweep - gap).coerceAtLeast(.5f), false, Offset(inset, inset), Size(diameter, diameter), style = Stroke(width))
                    start += sweep
                }
            }
            Column(Modifier.padding(horizontal = 36.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Total cost", color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
                Text(Money.format(comparison.totalPaise), maxLines = 1, softWrap = false, fontWeight = FontWeight.Bold,
                    autoSize = TextAutoSize.StepBased(minFontSize = 10.sp, maxFontSize = 20.sp))
            }
        }
        Text("${comparison.ranked.size} groups. Select a group to explore its costs.")
        segments.forEachIndexed { index, segment ->
            Surface(onClick = { segment.row?.let(select) ?: run { showOther = !showOther } }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp), color = WebColors.soft) {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(16.dp).background(colors[index], CircleShape))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(segment.name, style = MaterialTheme.typography.titleMedium)
                        Text("${insightSharePercent(segment.amountPaise, comparison.totalPaise)}% · ${Money.format(segment.amountPaise)}")
                        if (segment.row == null) Text("${if(showOther) "Hide" else "Show"} ${comparison.other.size} groups outside the top five")
                    }
                }
            }
            if(segment.row == null && showOther) comparison.other.forEach { row ->
                WebListRow(row.name, "${insightSharePercent(row.amountPaise, comparison.totalPaise)}%", Money.format(row.amountPaise)) { select(row) }
            }
        }
    }
}

/** Rounded label for a chart mark, in the Indian units people read amounts in; exact figures stay beside the chart. */
internal fun compactRupees(paise: Long): String {
    val rupees = BigDecimal.valueOf(paise, 2)
    val (unit, suffix) = when {
        rupees.abs() >= BigDecimal(10_000_000) -> BigDecimal(10_000_000) to "Cr"
        rupees.abs() >= BigDecimal(100_000) -> BigDecimal(100_000) to "L"
        rupees.abs() >= BigDecimal(1_000) -> BigDecimal(1_000) to "K"
        else -> BigDecimal.ONE to ""
    }
    val value = rupees.divide(unit, if (suffix.isEmpty()) 0 else 1, RoundingMode.HALF_UP).stripTrailingZeros()
    return (if (value.signum() < 0) "-" else "") + "₹" + value.abs().toPlainString() + suffix
}

internal data class DueBucket(val label: String, val amountPaise: Long, val late: Boolean = false)

/** Unpaid plans as one overdue bucket and four seven-day buckets, each labelled by its last day. */
internal fun dueBuckets(plans: List<InstalmentRow>, today: LocalDate): List<DueBucket> {
    val open = plans.filter { !it.cancelled && it.outstandingPaise > 0 }.mapNotNull { plan ->
        runCatching { ChronoUnit.DAYS.between(today, LocalDate.parse(plan.dueDate)) }.getOrNull()?.let { it to plan.outstandingPaise } }
    val format = DateTimeFormatter.ofPattern("d MMM")
    return listOf(DueBucket("Late", Money.sum(open.filter { it.first < 0 }.map { it.second }), late = true)) + (0L..3L).map { week ->
        DueBucket("by ${today.plusDays(week * 7 + 6).format(format)}", Money.sum(open.filter { it.first in week * 7..week * 7 + 6 }.map { it.second })) }
}

@Composable
internal fun DueChart(buckets: List<DueBucket>) {
    val maximum = buckets.maxOf { it.amountPaise }.coerceAtLeast(1)
    Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
        buckets.forEach { bucket ->
            val amount = if (bucket.amountPaise > 0) Money.format(bucket.amountPaise) else "nothing due"
            Column(Modifier.weight(1f).clearAndSetSemantics { contentDescription = "${bucket.label}: $amount" }, horizontalAlignment = Alignment.CenterHorizontally) {
                if (bucket.amountPaise > 0) Text(compactRupees(bucket.amountPaise), style = MaterialTheme.typography.labelMedium, maxLines = 1)
                // Heights are proportional to the amount; an empty week keeps a hairline so the timeline stays readable.
                val share = (bucket.amountPaise.toDouble() / maximum).toFloat()
                Box(Modifier.padding(top = 4.dp).widthIn(max = 44.dp).fillMaxWidth().height(if (bucket.amountPaise > 0) (92 * share).dp.coerceAtLeast(6.dp) else 4.dp)
                    .background(if (bucket.amountPaise == 0L) WebColors.track else if (bucket.late) WebColors.chart[1] else WebColors.chart[0],
                        RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp)))
                // Always two lines: bars are bottom-aligned, so an uneven label height would shift their shared baseline.
                Text(bucket.label.replaceFirst(" ", "\n"), Modifier.padding(top = 6.dp), minLines = 2, maxLines = 2, style = MaterialTheme.typography.labelSmall, color = WebColors.muted, textAlign = TextAlign.Center)
            }
        }
    }
}

/** A 240 degree arc. With a budget the arc is the budget; past it, the arc is the spend and a tick marks the budget. */
@Composable
internal fun BudgetGauge(settledPaise: Long, owedPaise: Long, budgetPaise: Long?) {
    val recorded = Math.addExact(settledPaise, owedPaise)
    val whole = max(budgetPaise ?: 0L, recorded).coerceAtLeast(1)
    var shown by rememberSaveable { mutableStateOf(false) }
    val sweep = remember { Animatable(if (shown) 1f else 0f) }
    LaunchedEffect(Unit) { sweep.animateTo(1f, spring(dampingRatio = .8f, stiffness = 60f)); shown = true }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 20.dp), contentAlignment = Alignment.TopCenter) {
        val diameter = maxWidth.coerceAtMost(290.dp)
        Box(Modifier.width(diameter).height(diameter * .8f), contentAlignment = Alignment.Center) {
            Canvas(Modifier.matchParentSize().clearAndSetSemantics {}) {
                val thick = 26.dp.toPx()
                val box = Size(size.width - thick, size.width - thick)
                val corner = Offset(thick / 2, thick / 2)
                fun arc(color: Color, from: Float, length: Float, cap: StrokeCap, width: Float = thick) =
                    drawArc(color, 150f + from, length, false, corner, box, style = Stroke(width, cap = cap))
                fun part(paise: Long) = (paise.toDouble() / whole * 240).toFloat() * sweep.value
                arc(WebColors.gaugeTrack, 0f, 240f, StrokeCap.Round)
                if (recorded > 0) arc(if (owedPaise > 0) WebColors.gaugeUnpaid else WebColors.gaugePaid, 0f, part(recorded), StrokeCap.Round)
                if (settledPaise > 0 && owedPaise > 0) {
                    arc(WebColors.gaugePaid, 0f, .01f, StrokeCap.Round)
                    arc(WebColors.gaugePaid, 0f, part(settledPaise), StrokeCap.Butt)
                    arc(WebColors.blue, part(settledPaise), 1.2f, StrokeCap.Butt)
                }
                if (budgetPaise != null && recorded > budgetPaise) arc(Color.White, (budgetPaise.toDouble() / whole * 240).toFloat(), 1.8f, StrokeCap.Butt, thick + 10.dp.toPx())
            }
            Column(Modifier.padding(start = 40.dp, end = 40.dp, top = 14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                val over = budgetPaise != null && recorded > budgetPaise
                if (budgetPaise != null) Text("${BigDecimal.valueOf(recorded).multiply(BigDecimal(100)).divide(BigDecimal.valueOf(budgetPaise), 0, RoundingMode.HALF_UP).toPlainString()}% used",
                    color = WebColors.mint, style = MaterialTheme.typography.titleSmall)
                // Shrink rather than wrap or clip: a split or cut total reads as a different amount.
                Text(Money.format(if (budgetPaise == null) recorded else kotlin.math.abs(Math.subtractExact(budgetPaise, recorded))), fontWeight = FontWeight.Bold, letterSpacing = (-1).sp, maxLines = 1, softWrap = false,
                    autoSize = TextAutoSize.StepBased(minFontSize = 14.sp, maxFontSize = 34.sp))
                Text(when { budgetPaise == null -> "spent so far"; over -> "over your ${Money.format(budgetPaise)} budget"; else -> "left of ${Money.format(budgetPaise)}" },
                    color = WebColors.mint, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
            }
        }
    }
}

@Composable
internal fun MonthlyCashChart(rows: List<MonthlyRow>) {
    val months = cashChartMonths(rows)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (months.isEmpty()) {
            Box(Modifier.fillMaxWidth().heightIn(min = 160.dp), contentAlignment = Alignment.Center) { EmptyPanel("Your cash flow starts here", "Record a bill or payment to see your monthly trend.") }
            return@Column
        }
        val costColor = WebColors.chart[0]
        val paidColor = WebColors.chart[1]
        val minimum = min(0L, months.minOf { min(it.recordedPaise, it.paidPaise) })
        val maximum = max(0L, months.maxOf { max(it.recordedPaise, it.paidPaise) })
        val locale = LocalConfiguration.current.locales[0]
        val longFormat = DateTimeFormatter.ofPattern("MMM yyyy", locale)
        val fullFormat = DateTimeFormatter.ofPattern("MMMM", locale)
        val shortFormat = DateTimeFormatter.ofPattern("MMM", locale)
        var picked by rememberSaveable { mutableStateOf<String?>(null) }
        val selected = months.firstOrNull { it.month == picked } ?: months.last()
        val month = YearMonth.parse(selected.month)
        // Compared only with the calendar month before, so a gap in the record never reads as a trend.
        val before = rows.firstOrNull { it.month == month.minusMonths(1).toString() }
        Column {
            Text("Cost in ${month.format(fullFormat)}", color = WebColors.muted, style = MaterialTheme.typography.titleSmall)
            Text(Money.format(selected.recordedPaise), style = MaterialTheme.typography.headlineSmall)
            before?.let {
                val change = Math.subtractExact(selected.recordedPaise, it.recordedPaise)
                Text(if (change == 0L) "Same as ${month.minusMonths(1).format(fullFormat)}" else
                    "${Money.format(kotlin.math.abs(change))} ${if (change > 0) "more" else "less"} than ${month.minusMonths(1).format(fullFormat)}", color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val slot = maxOf(52.dp, maxWidth / months.size)
            // Starts at the newest month; older ones scroll in from the left.
            Row(Modifier.horizontalScroll(rememberScrollState(Int.MAX_VALUE))) {
                months.forEachIndexed { position, row ->
                    val each = YearMonth.parse(row.month)
                    val description = "${each.format(longFormat)}, recorded cost ${Money.format(row.recordedPaise)}, net cash ${Money.format(row.paidPaise)}" +
                        if (row.paidPaise < 0) ", cash returned" else ""
                    Column(Modifier.width(slot).clip(RoundedCornerShape(20.dp))
                        .background(if (row.month == selected.month) WebColors.blueSoft else Color.Transparent)
                        .selectable(selected = row.month == selected.month) { picked = row.month }
                        .semantics { contentDescription = description },
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        Canvas(Modifier.fillMaxWidth().height(156.dp).padding(top = 12.dp)) {
                            val baseline = (cashChartY(0, minimum, maximum) * size.height).coerceAtMost(size.height - 1f)
                            val bar = min(18.dp.toPx(), size.width * .32f)
                            val gap = 2.dp.toPx()
                            listOf(row.recordedPaise to costColor, row.paidPaise to paidColor).forEachIndexed { index, (amount, color) ->
                                if (amount != 0L) {
                                    val end = cashChartY(amount, minimum, maximum) * size.height
                                    val left = size.width / 2 - bar - gap / 2 + index * (bar + gap)
                                    val round = CornerRadius(min(7.dp.toPx(), kotlin.math.abs(baseline - end)))
                                    // Round only the data end; the baseline end stays square.
                                    drawPath(Path().apply {
                                        addRoundRect(RoundRect(Rect(left, min(baseline, end), left + bar, max(baseline, end)),
                                            topLeft = if (amount > 0) round else CornerRadius.Zero, topRight = if (amount > 0) round else CornerRadius.Zero,
                                            bottomLeft = if (amount < 0) round else CornerRadius.Zero, bottomRight = if (amount < 0) round else CornerRadius.Zero))
                                    }, color)
                                }
                            }
                            drawLine(WebColors.track, Offset(0f, baseline), Offset(size.width, baseline), 2.dp.toPx())
                        }
                        Text(each.format(shortFormat), Modifier.padding(top = 6.dp).clearAndSetSemantics {}, style = MaterialTheme.typography.labelMedium)
                        Text(if (position == 0 || each.monthValue == 1) each.year.toString() else "", Modifier.padding(bottom = 6.dp).clearAndSetSemantics {}, style = MaterialTheme.typography.labelSmall, color = WebColors.muted)
                    }
                }
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            LegendKey(costColor, "Cost ${Money.format(selected.recordedPaise)}")
            LegendKey(paidColor, (if (selected.paidPaise < 0) "Returned " else "Paid ") + Money.format(kotlin.math.abs(selected.paidPaise)))
        }
        Text("Tap a month. Cost is what was billed; paid is cash out, less refunds.", color = WebColors.muted, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun LegendKey(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(12.dp).background(color, CircleShape))
        Text(label, style = MaterialTheme.typography.titleSmall)
    }
}

/** Cumulative recorded cost against the budget line. Needs two months before a trend means anything. */
@Composable
internal fun BudgetBurnUp(rows: List<MonthlyRow>, budgetPaise: Long?) {
    val points = remember(rows) { cumulativeCost(rows) }
    if (points.size < 2) return
    val budget = budgetPaise?.takeIf { it > 0 }
    val total = points.last().second
    val maximum = max(budget ?: 0L, points.maxOf { it.second })
    if (maximum <= 0L) return
    val minimum = min(0L, points.minOf { it.second })
    val format = DateTimeFormatter.ofPattern("MMM yyyy", LocalConfiguration.current.locales[0])
    val line = if (budget != null && total > budget) MaterialTheme.colorScheme.error else WebColors.chart[0]
    val budgetColor = MaterialTheme.colorScheme.onSurface
    val summary = "Recorded cost grew to ${Money.format(total)} between ${points.first().first.format(format)} and ${points.last().first.format(format)}" +
        (budget?.let { ", against a budget of ${Money.format(it)}" } ?: "")
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Column {
            Text("Cost over time", color = WebColors.muted, style = MaterialTheme.typography.titleSmall)
            Text(Money.format(total), style = MaterialTheme.typography.headlineSmall)
        }
        budget?.let { Text("Dashed line: budget ${Money.format(it)}", color = WebColors.muted, style = MaterialTheme.typography.bodyMedium) }
        Canvas(Modifier.fillMaxWidth().height(170.dp).padding(vertical = 6.dp, horizontal = 5.dp).semantics { contentDescription = summary }) {
            fun x(index: Int) = size.width * index / (points.size - 1)
            fun y(amount: Long) = cashChartY(amount, minimum, maximum) * size.height
            val trend = Path().apply { points.forEachIndexed { i, (_, amount) -> if (i == 0) moveTo(x(i), y(amount)) else lineTo(x(i), y(amount)) } }
            drawPath(Path().apply { addPath(trend); lineTo(size.width, y(0)); lineTo(0f, y(0)); close() }, line.copy(alpha = .12f))
            drawPath(trend, line, style = Stroke(3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            drawCircle(Color.White, 6.dp.toPx(), Offset(size.width, y(total)))
            drawCircle(line, 4.dp.toPx(), Offset(size.width, y(total)))
            budget?.let { drawLine(budgetColor, Offset(0f, y(it)), Offset(size.width, y(it)), 1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 5.dp.toPx()))) }
            drawLine(WebColors.baseline, Offset(0f, y(0)), Offset(size.width, y(0)))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(points.first().first.format(format), style = MaterialTheme.typography.labelSmall, color = WebColors.muted)
            Text(points.last().first.format(format), style = MaterialTheme.typography.labelSmall, color = WebColors.muted)
        }
    }
}
