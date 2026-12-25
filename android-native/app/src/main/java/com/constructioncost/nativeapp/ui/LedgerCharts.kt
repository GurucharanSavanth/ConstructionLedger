package com.constructioncost.nativeapp.ui

import androidx.compose.foundation.Canvas
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.text.style.TextAlign
import com.constructioncost.nativeapp.domain.InstalmentRow
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.constructioncost.nativeapp.domain.Money
import com.constructioncost.nativeapp.domain.MonthlyRow
import com.constructioncost.nativeapp.domain.epochDay
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

internal fun cashChartMonths(rows: List<MonthlyRow>): List<MonthlyRow> = rows.sortedBy { YearMonth.parse(it.month) }.takeLast(12)

/** The month as stored in a [MonthlyRow]: ISO text, with the plus sign that years past 9999 carry. [YearMonth.toString] drops it. */
internal fun monthKey(month: YearMonth): String = month.atDay(1).toString().dropLast(3)

/** The row for the calendar month before [month]; null when there is none, or none can exist. */
internal fun previousMonthRow(rows: List<MonthlyRow>, month: YearMonth): MonthlyRow? {
    val key = runCatching { monthKey(month.minusMonths(1)) }.getOrNull() ?: return null
    return rows.firstOrNull { it.month == key }
}

/** The year under each column: on the first, then only where it changes. Months without records are missing, so a new year need not start in January. */
internal fun chartYears(months: List<YearMonth>): List<String> =
    months.mapIndexed { index, month -> if (index > 0 && months[index - 1].year == month.year) "" else month.year.toString() }

/** "December", with the year when it is not [thisYear]. */
internal fun monthWords(month: YearMonth, thisYear: Int, locale: Locale): String =
    month.format(DateTimeFormatter.ofPattern(if (month.year == thisYear) "MMMM" else "MMMM yyyy", locale))

/** Quiet months drawn flat in all, so far-apart restored dates cannot exhaust memory. Ledgers under about a century are drawn whole. */
internal const val MAX_FILLED_MONTHS = 1200L

/** Running recorded cost per calendar month; quiet months stay flat so the slope is honest about time, within [MAX_FILLED_MONTHS]. */
internal fun cumulativeCost(rows: List<MonthlyRow>): List<Pair<YearMonth, Long>> {
    val byMonth = rows.groupingBy { YearMonth.parse(it.month) }.fold(0L) { sum, row -> Math.addExact(sum, row.recordedPaise) }.toSortedMap()
    var total = 0L
    var budget = MAX_FILLED_MONTHS
    var previous: YearMonth? = null
    val points = ArrayList<Pair<YearMonth, Long>>(byMonth.size)
    for ((month, paise) in byMonth) {
        // A gap that no longer fits is skipped whole; steps stay strictly before [month], so the largest month never overflows.
        previous?.let { last ->
            val quiet = ChronoUnit.MONTHS.between(last, month) - 1
            if (quiet <= budget) {
                budget -= quiet
                var step = last.plusMonths(1)
                while (step < month) { points += step to total; step = step.plusMonths(1) }
            }
        }
        total = Math.addExact(total, paise)
        points += month to total
        previous = month
    }
    return points
}

// Coordinates only use floating point; displayed values and grouping stay in integer paise.
internal fun cashChartY(amountPaise: Long, minimum: Long, maximum: Long): Float =
    if (minimum == maximum) 1f else
        ((maximum.toDouble() - amountPaise.toDouble()) / (maximum.toDouble() - minimum.toDouble())).toFloat().coerceIn(0f, 1f)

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

internal data class DueBucket(val label: String, val plans: List<InstalmentRow>, val late: Boolean = false) {
    val amountPaise: Long get() = Money.sum(plans.map { it.outstandingPaise })
}

/** Plans still waiting for money, soonest first. */
internal fun openPlans(plans: List<InstalmentRow>): List<InstalmentRow> = plans.filter { !it.cancelled && it.outstandingPaise > 0 }.sortedBy { epochDay(it.dueDate) }

private fun datedPlans(plans: List<InstalmentRow>, today: LocalDate): List<Pair<Long, InstalmentRow>> = openPlans(plans).mapNotNull { plan ->
    runCatching { ChronoUnit.DAYS.between(today, LocalDate.parse(plan.dueDate)) }.getOrNull()?.let { it to plan } }

/** Open plans due from today to [days] days ahead. Late ones are not included. */
internal fun dueWithin(plans: List<InstalmentRow>, today: LocalDate, days: Long = 30): List<InstalmentRow> =
    datedPlans(plans, today).filter { it.first in 0..days }.map { it.second }

/** Every open plan once: the late ones, four seven-day weeks each labelled by its last day, then the rest. */
internal fun dueBuckets(plans: List<InstalmentRow>, today: LocalDate): List<DueBucket> {
    val dated = datedPlans(plans, today)
    val format = DateTimeFormatter.ofPattern("d MMM")
    fun bucket(label: String, days: LongRange, late: Boolean = false) = DueBucket(label, dated.filter { it.first in days }.map { it.second }, late)
    return listOf(bucket("Late now", Long.MIN_VALUE..-1L, late = true)) +
        (0L..3L).map { week -> bucket("to ${today.plusDays(week * 7 + 6).format(format)}", week * 7..week * 7 + 6) } +
        bucket("later on", 28L..Long.MAX_VALUE)
}

/** An open-footed dashed block: money that is planned, not paid. */
private fun Modifier.peg(late: Boolean) = drawBehind {
    val stroke = 2.dp.toPx()
    val edge = stroke / 2
    val round = min(12.dp.toPx(), min(size.width / 2, size.height) - edge) * 2
    val path = Path().apply {
        moveTo(edge, size.height)
        arcTo(Rect(edge, edge, edge + round, edge + round), 180f, 90f, false)
        arcTo(Rect(size.width - edge - round, edge, size.width - edge, edge + round), 270f, 90f, false)
        lineTo(size.width - edge, size.height)
    }
    if (late) drawPath(path, WebColors.alert)
    drawPath(path, if (late) WebColors.alertText else WebColors.ink,
        style = Stroke(stroke, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()))))
}

/** What is planned along one line of time. [open] is given the bucket that was tapped. */
@Composable
internal fun DuePegs(buckets: List<DueBucket>, open: (Int) -> Unit) {
    val maximum = buckets.maxOf { it.amountPaise }.coerceAtLeast(1)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // Side by side every peg needs a 48dp target and a readable label; otherwise they are rows.
        if (largeText() || maxWidth < 48.dp * buckets.size) Column {
            buckets.forEachIndexed { index, bucket ->
                if (bucket.amountPaise > 0) FlowRow(Modifier.fillMaxWidth().clickable { open(index) }.heightIn(min = 48.dp).padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(bucket.label.replaceFirstChar { it.uppercase() }, Modifier.padding(end = 10.dp),
                        color = if (bucket.late) WebColors.alertText else WebColors.ink, style = MaterialTheme.typography.titleMedium)
                    Text(Money.format(bucket.amountPaise), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                }
            }
        } else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
            buckets.forEachIndexed { index, bucket ->
                val amount = bucket.amountPaise
                val ink = if (bucket.late) WebColors.alertText else WebColors.muted
                val words = "${bucket.label}: ${if (amount > 0) Money.format(amount) else "nothing due"}"
                Column(Modifier.weight(1f).then(if (amount > 0) Modifier.clickable { open(index) } else Modifier)
                    .semantics(mergeDescendants = true) { contentDescription = words }, horizontalAlignment = Alignment.CenterHorizontally) {
                    // Heights are proportional to the amount; an empty week keeps a hairline so the timeline stays readable.
                    if (amount > 0) {
                        Text(compactRupees(amount), Modifier.semantics { hideFromAccessibility() }, style = MaterialTheme.typography.labelMedium,
                            maxLines = 1, softWrap = false, autoSize = TextAutoSize.StepBased(9.sp, MaterialTheme.typography.labelMedium.fontSize))
                        Box(Modifier.padding(top = 5.dp).width(40.dp).height((72 * (amount.toDouble() / maximum).toFloat()).dp.coerceAtLeast(8.dp)).peg(bucket.late))
                    } else Box(Modifier.width(40.dp).height(3.dp).background(WebColors.track))
                    HorizontalDivider(thickness = 2.dp, color = WebColors.ink)
                    // Always two lines: pegs are bottom-aligned, so an uneven label height would shift their shared baseline.
                    Text(bucket.label.replaceFirst(" ", "\n"), Modifier.padding(top = 6.dp).semantics { hideFromAccessibility() }, color = ink, minLines = 2, maxLines = 2,
                        softWrap = false, autoSize = TextAutoSize.StepBased(9.sp, MaterialTheme.typography.labelSmall.fontSize),
                        fontWeight = if (bucket.late) FontWeight.Bold else null, style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center)
                }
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
        // Bills are ink and cash is settled green, as everywhere else in the ledger.
        val costColor = WebColors.ink
        val paidColor = WebColors.settled
        val minimum = min(0L, months.minOf { min(it.recordedPaise, it.paidPaise) })
        val maximum = max(0L, months.maxOf { max(it.recordedPaise, it.paidPaise) })
        val locale = LocalConfiguration.current.locales[0]
        val longFormat = DateTimeFormatter.ofPattern("MMM yyyy", locale)
        val thisYear = rememberLedgerDate().today.year
        val years = chartYears(months.map { YearMonth.parse(it.month) })
        val shortFormat = DateTimeFormatter.ofPattern("MMM", locale)
        var picked by rememberSaveable { mutableStateOf<String?>(null) }
        val selected = months.firstOrNull { it.month == picked } ?: months.last()
        val month = YearMonth.parse(selected.month)
        // Compared only with the calendar month before, so a gap in the record never reads as a trend.
        val before = previousMonthRow(rows, month)
        Column {
            Text(monthWords(month, thisYear, locale), color = WebColors.muted, style = MaterialTheme.typography.titleSmall)
            Text("${Money.format(selected.recordedPaise)} billed, ${Money.format(kotlin.math.abs(selected.paidPaise))} ${if (selected.paidPaise < 0) "returned" else "paid"}",
                style = MaterialTheme.typography.titleLarge)
            before?.let {
                val change = Math.subtractExact(selected.recordedPaise, it.recordedPaise)
                val earlier = monthWords(YearMonth.parse(it.month), thisYear, locale)
                Text(if (change == 0L) "Same as $earlier" else
                    "${Money.format(kotlin.math.abs(change))} ${if (change > 0) "more" else "less"} than $earlier", color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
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
                        Text(years[position], Modifier.padding(bottom = 6.dp).clearAndSetSemantics {}, style = MaterialTheme.typography.labelSmall, color = WebColors.muted)
                    }
                }
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            LegendKey(MoneyKind.COST, "Bills")
            LegendKey(MoneyKind.CASH, "Cash out")
        }
    }
}

@Composable
private fun LegendKey(kind: MoneyKind, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        MoneySwatch(kind, 12.dp)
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
    val line = if (budget != null && total > budget) MaterialTheme.colorScheme.error else WebColors.settled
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
        // The line above always runs left to right, so its two ends do too.
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(points.first().first.format(format), style = MaterialTheme.typography.labelSmall, color = WebColors.muted)
                Text(points.last().first.format(format), style = MaterialTheme.typography.labelSmall, color = WebColors.muted)
            }
        }
    }
}
