package com.constructioncost.nativeapp.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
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
            OutlinedCard(onClick = { segment.row?.let(select) ?: run { showOther = !showOther } }, modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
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

@Composable
internal fun MonthlyCashChart(rows: List<MonthlyRow>) {
    val months = cashChartMonths(rows)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Cost and payments by month", style = MaterialTheme.typography.titleLarge)
        if (months.isEmpty()) {
            Box(Modifier.fillMaxWidth().heightIn(min = 160.dp), contentAlignment = Alignment.Center) { EmptyPanel("Your cash flow starts here", "Record a bill or payment to see your monthly trend.") }
            return@Column
        }
        Text("Last ${months.size} recorded months. A bill is cost, not money paid. Payments are less reversals and refunds.",
            color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
        val costColor = WebColors.chart[0]
        val paidColor = WebColors.chart[1]
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            LegendKey(costColor, "Recorded cost")
            LegendKey(paidColor, "Cash paid")
        }
        val minimum = min(0L, months.minOf { min(it.recordedPaise, it.paidPaise) })
        val maximum = max(0L, months.maxOf { max(it.recordedPaise, it.paidPaise) })
        val locale = LocalConfiguration.current.locales[0]
        val longFormat = DateTimeFormatter.ofPattern("MMM yyyy", locale)
        val shortFormat = DateTimeFormatter.ofPattern("MMM", locale)
        var picked by rememberSaveable { mutableStateOf<String?>(null) }
        val selected = months.firstOrNull { it.month == picked } ?: months.last()
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val slot = maxOf(48.dp, maxWidth / months.size)
            // Starts at the newest month; older ones scroll in from the left.
            Row(Modifier.horizontalScroll(rememberScrollState(Int.MAX_VALUE))) {
                months.forEach { row ->
                    val month = YearMonth.parse(row.month)
                    val description = "${month.format(longFormat)}, recorded cost ${Money.format(row.recordedPaise)}, net cash ${Money.format(row.paidPaise)}" +
                        if (row.paidPaise < 0) ", cash returned" else ""
                    Column(Modifier.width(slot)
                        .background(if (row.month == selected.month) WebColors.soft else Color.Transparent, RoundedCornerShape(8.dp))
                        .selectable(selected = row.month == selected.month) { picked = row.month }
                        .semantics { contentDescription = description },
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        Canvas(Modifier.fillMaxWidth().height(136.dp).padding(top = 8.dp)) {
                            val baseline = (cashChartY(0, minimum, maximum) * size.height).coerceAtMost(size.height - 1f)
                            for (step in 0..2) {
                                val y = size.height * step / 3
                                drawLine(WebColors.line, Offset(0f, y), Offset(size.width, y))
                            }
                            val bar = min(14.dp.toPx(), size.width * .3f)
                            val gap = 2.dp.toPx()
                            listOf(row.recordedPaise to costColor, row.paidPaise to paidColor).forEachIndexed { index, (amount, color) ->
                                if (amount != 0L) {
                                    val end = cashChartY(amount, minimum, maximum) * size.height
                                    val left = size.width / 2 - bar - gap / 2 + index * (bar + gap)
                                    val round = CornerRadius(4.dp.toPx())
                                    // Round only the data end; the baseline end stays square.
                                    drawPath(Path().apply {
                                        addRoundRect(RoundRect(Rect(left, min(baseline, end), left + bar, max(baseline, end)),
                                            topLeft = if (amount > 0) round else CornerRadius.Zero, topRight = if (amount > 0) round else CornerRadius.Zero,
                                            bottomLeft = if (amount < 0) round else CornerRadius.Zero, bottomRight = if (amount < 0) round else CornerRadius.Zero))
                                    }, color)
                                }
                            }
                            drawLine(WebColors.baseline, Offset(0f, baseline), Offset(size.width, baseline))
                        }
                        Text(month.format(shortFormat), Modifier.padding(top = 4.dp).clearAndSetSemantics {}, style = MaterialTheme.typography.labelMedium)
                        Text(month.year.toString(), Modifier.padding(bottom = 4.dp).clearAndSetSemantics {}, style = MaterialTheme.typography.labelSmall, color = WebColors.muted)
                    }
                }
            }
        }
        Column(Modifier.fillMaxWidth().background(WebColors.soft, RoundedCornerShape(10.dp)).padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(YearMonth.parse(selected.month).format(longFormat), fontWeight = FontWeight.SemiBold)
            Text("Recorded cost ${Money.format(selected.recordedPaise)}", style = MaterialTheme.typography.bodyMedium)
            Text((if (selected.paidPaise < 0) "Net cash returned " else "Cash paid ") + Money.format(selected.paidPaise), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun LegendKey(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(10.dp).background(color, RoundedCornerShape(3.dp)))
        Text(label, style = MaterialTheme.typography.bodyMedium, color = WebColors.muted)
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
        Text("Cost over time", style = MaterialTheme.typography.titleMedium)
        budget?.let { Text("Dashed line: budget ${Money.format(it)}", color = WebColors.muted, style = MaterialTheme.typography.bodyMedium) }
        Canvas(Modifier.fillMaxWidth().height(120.dp).padding(vertical = 6.dp, horizontal = 5.dp).semantics { contentDescription = summary }) {
            fun x(index: Int) = size.width * index / (points.size - 1)
            fun y(amount: Long) = cashChartY(amount, minimum, maximum) * size.height
            val trend = Path().apply { points.forEachIndexed { i, (_, amount) -> if (i == 0) moveTo(x(i), y(amount)) else lineTo(x(i), y(amount)) } }
            drawPath(Path().apply { addPath(trend); lineTo(size.width, y(0)); lineTo(0f, y(0)); close() }, line.copy(alpha = .12f))
            drawPath(trend, line, style = Stroke(2.dp.toPx()))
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
