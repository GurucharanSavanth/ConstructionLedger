package com.constructioncost.nativeapp.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.constructioncost.nativeapp.domain.InstalmentRow
import com.constructioncost.nativeapp.domain.Money
import com.constructioncost.nativeapp.domain.MonthlyRow
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class LedgerPartsUiTest {
    @get:Rule val compose = createComposeRule()
    private var fontScale by mutableStateOf(1f)

    private fun show(content: @Composable () -> Unit) = compose.setContent {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
            WebTheme { Column(Modifier.verticalScroll(rememberScrollState())) { content() } }
        }
    }

    private fun scaleText(scale: Float) { compose.runOnIdle { fontScale = scale }; compose.waitForIdle() }
    private fun bounds(text: String) = compose.onNodeWithText(text).getUnclippedBoundsInRoot()

    @Test fun switchAndSavedTotalsSitSideBySideUntilTextIsVeryLarge() {
        var paid by mutableStateOf("part")
        var picks = 0
        show {
            StackingSwitch(listOf("none" to "Not yet", "part" to "Part", "full" to "In full"), paid) { picks++; paid = it }
            SaveColumns(listOf(SaveFigure(MoneyKind.COST, "Cost", 1_680_000L), SaveFigure(MoneyKind.CASH, "Cash out", 680_000L),
                SaveFigure(MoneyKind.UNPAID, "Unpaid", 1_000_000L), SaveFigure(MoneyKind.PLAN, "No new cash")))
        }
        listOf(1f, 1.3f).forEach { scale ->
            scaleText(scale)
            assertEquals(bounds("Not yet").top, bounds("Part").top)
            assertEquals(bounds("Cost").top, bounds("Cash out").top)
            compose.onNodeWithText("This will be saved").assertDoesNotExist()
        }
        scaleText(2f)
        assertTrue(bounds("Part").top >= bounds("Not yet").bottom)
        assertTrue(bounds("In full").top >= bounds("Part").bottom)
        assertTrue(bounds("Cash out").top >= bounds("Cost").bottom)
        compose.onNodeWithText("This will be saved").assertExists()
        compose.onNodeWithText("No new cash").assertExists()
        compose.onNodeWithText("Cost").assert(hasText(Money.format(1_680_000L)))
        compose.onNodeWithText("Part").assertIsSelected().assertHeightIsAtLeast(48.dp)
        compose.onNodeWithText("In full").performClick().assertIsSelected()
        compose.onNodeWithText("Part").assertIsNotSelected()
        compose.runOnIdle { assertEquals(1, picks); assertEquals("full", paid) }
    }

    @Test fun theRunningTotalNamesItsFirstMonthUnderTheStartOfTheLineInARightToLeftLanguageToo() {
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                WebTheme { Column { BudgetBurnUp(listOf(MonthlyRow("2026-01", 10_000L, 0L), MonthlyRow("2026-12", 20_000L, 0L)), null) } }
            }
        }
        // The month names follow the phone's language; only their places matter here.
        val months = compose.onAllNodes(hasText("2026", substring = true)).fetchSemanticsNodes().sortedBy { it.boundsInRoot.left }
            .map { node -> node.config[SemanticsProperties.Text].single().text }
        val format = DateTimeFormatter.ofPattern("MMM yyyy", InstrumentationRegistry.getInstrumentation().targetContext.resources.configuration.locales[0])
        assertEquals(listOf(YearMonth.of(2026, 1), YearMonth.of(2026, 12)).map { it.format(format) }, months)
    }

    @Test fun moneyPictureNamesEveryFigureAndOpensItsOwnList() {
        val opened = mutableListOf<String>()
        show {
            MoneyPicture(moneySplit(88_570_050L, 32_380_050L, 61_190_000L), onBills = { opened += "bills" }, onSettled = { opened += "settled" },
                onUnpaid = { opened += "unpaid" }, onNotOnBill = { opened += "free" }, onCash = { opened += "cash" })
        }
        listOf(1f, 2f).forEach { scale ->
            scaleText(scale)
            opened.clear()
            listOf("Bills" to 88_570_050L, "Settled" to 56_190_000L, "Unpaid" to 32_380_050L).forEach { (label, paise) ->
                compose.onNodeWithText(label).assert(hasText(Money.format(paise))).assertHeightIsAtLeast(48.dp).performScrollTo().performClick()
            }
            compose.onNodeWithText("paid, not on a bill", substring = true, ignoreCase = true)
                .assert(hasText(Money.format(5_000_000L), substring = true)).assertHeightIsAtLeast(48.dp).performScrollTo().performClick()
            compose.onNodeWithText("Cash out").assert(hasText(Money.format(61_190_000L))).performScrollTo().performClick()
            compose.runOnIdle { assertEquals(listOf("bills", "settled", "unpaid", "free", "cash"), opened) }
        }
    }

    private fun assertNoTextIsCutOrBroken(at: String) {
        compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true)
            .fetchSemanticsNodes().forEach { node ->
                val layouts = mutableListOf<TextLayoutResult>()
                compose.runOnUiThread { node.config[SemanticsActions.GetTextLayoutResult].action!!(layouts) }
                val layout = layouts.single()
                val text = layout.layoutInput.text.text
                // hasVisualOverflow is also true for a short text in a wide box, so the lines themselves are checked.
                assertFalse("cut short $at: $text", layout.didOverflowHeight)
                // Width, not right edge: centred lines are placed inside a paragraph wider than the box.
                repeat(layout.lineCount) { assertTrue("cut off $at: $text", layout.getLineRight(it) - layout.getLineLeft(it) <= layout.size.width + 1f) }
                Regex("₹[\\d,.]+").findAll(text).forEach {
                    assertEquals("amount broken $at: $text", layout.getLineForOffset(it.range.first), layout.getLineForOffset(it.range.last))
                }
            }
    }

    @Test fun switchReadsItsDescriptionBothSideBySideAndStacked() {
        var picked = ""
        show { StackingSwitch(listOf("CASH" to "Cash", "ALL" to "All"), "CASH", describe = { if (it == "ALL") "All records" else null }) { picked = it } }
        listOf(1f, 2f).forEach { scale ->
            scaleText(scale)
            picked = ""
            compose.onNodeWithContentDescription("All records").performClick()
            compose.runOnIdle { assertEquals("ALL", picked) }
        }
    }

    @Test fun figuresAndWordsStayWholeInsideACardOnNarrowPhones() {
        // What is left inside a card on a 360dp and a 320dp phone.
        var width by mutableStateOf(296.dp)
        var recorded by mutableStateOf(88_570_050L)
        show {
            Column(Modifier.width(width)) {
                // Board figures first, then crore-sized ones that cannot sit side by side.
                val large = recorded > 100_000_000L
                MoneyPicture(if (large) moneySplit(recorded, 350_000_000L, 7_750_000_050L) else moneySplit(recorded, 32_380_050L, 61_190_000L))
                SaveColumns(listOf(SaveFigure(MoneyKind.COST, "Cost", recorded), SaveFigure(MoneyKind.CASH, "Cash out", recorded / 2),
                    SaveFigure(MoneyKind.UNPAID, "Unpaid", recorded / 2)))
                LedgerLine("TMT steel, 6.2 tonnes", "Sri Balaji Steel", recorded, { DateLead("2026-10-15") },
                    status = "${Money.format(recorded)} due") {}
                SlipRow(MoneyKind.CASH, "Cash out", "Paid by bank transfer", recorded)
            }
        }
        listOf(296.dp, 256.dp).forEach { card ->
            listOf(88_570_050L, 1_234_567_850L).forEach { paise ->
                // A crore figure at double-size text is wider than the card itself, so it may wrap there.
                (if (paise > 100_000_000L) listOf(1f, 1.3f) else listOf(1f, 1.3f, 2f)).forEach { scale ->
                    compose.runOnIdle { width = card; recorded = paise; fontScale = scale }
                    compose.waitForIdle()
                    val at = "at $card, $scale, $paise"
                    assertNoTextIsCutOrBroken(at)
                    listOf("TMT steel, 6.2 tonnes", "Paid by bank transfer").forEach {
                        val box = compose.onNodeWithText(it, useUnmergedTree = true).getUnclippedBoundsInRoot()
                        assertTrue("words crushed $at: $it", box.right - box.left >= 100.dp)
                    }
                }
            }
        }
        // A short figure still sits beside its words.
        compose.runOnIdle { width = 296.dp; recorded = 9_600_000L; fontScale = 1f }
        compose.waitForIdle()
        val title = compose.onNodeWithText("TMT steel, 6.2 tonnes", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val amount = compose.onNodeWithText("${Money.format(9_600_000L)} due", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue(amount.left >= title.right)
    }

    @Test fun plannedPegsAndTheEmptyPictureStayWholeOnNarrowPhones() {
        // Widths left to the pegs on 360dp and 336dp phones, and inside a card on 360dp and 320dp phones.
        var pegs by mutableStateOf(316.dp)
        var card by mutableStateOf(296.dp)
        fun plan(id: String, due: String, paise: Long) = InstalmentRow(id, "p", id, paise, due)
        // Lakh and crore figures are the longest peg labels, and "21 May" the widest date.
        val plans = listOf(plan("late", "2026-05-01", 999_000_000L), plan("week", "2026-05-16", 12_500_000_000L), plan("later", "2026-07-01", 1_250_000_000L))
        show {
            Column(Modifier.width(pegs)) { DuePegs(dueBuckets(plans, LocalDate.of(2026, 5, 15))) {} }
            Column(Modifier.width(card)) { EmptyMoneyPicture() }
        }
        listOf(316.dp to 296.dp, 292.dp to 256.dp).forEach { (wide, inner) ->
            listOf(1f, 1.3f).forEach { scale ->
                compose.runOnIdle { pegs = wide; card = inner; fontScale = scale }
                compose.waitForIdle()
                assertNoTextIsCutOrBroken("at $wide and $inner, $scale")
            }
        }
    }

    @Test fun dateChipsChangeTheDateAndKeepAPickedPastDateInView() {
        var date by mutableStateOf("2026-12-15")
        val changes = mutableListOf<String>()
        show { DateChips("When", date, { changes += it; date = it }, today = LocalDate.of(2026, 12, 15)) }
        compose.onNodeWithText("15 December 2026").assertExists()
        compose.onNodeWithText("Today").assertIsSelected().assertHeightIsAtLeast(48.dp)
        compose.onNodeWithText("Other date").assertIsNotSelected().assertHeightIsAtLeast(48.dp)
        compose.onNodeWithText("Yesterday").performClick().assertIsSelected()
        compose.onNodeWithText("Today").assertIsNotSelected()
        compose.runOnIdle { assertEquals(listOf("2026-12-14"), changes); date = "2026-10-15" }
        compose.onNodeWithText("15 Oct 2026").assertIsSelected().assert(SemanticsMatcher("says it picks again") {
            it.config.getOrNull(SemanticsActions.OnClick)?.run { label == "Choose another date" && action != null } == true
        })
        compose.onNodeWithText("Other date").assertDoesNotExist()
        compose.onNodeWithText("Yesterday").assertIsNotSelected()
    }

    @Test fun aLineFromAnotherYearSaysItsYear() {
        val today = LocalDate.of(2026, 12, 24)
        show {
            LedgerLine("Sand last year", "No supplier", 300_000L, { DateLead("2025-12-24", today) }) {}
            LedgerLine("Sand this year", "No supplier", 300_000L, { DateLead("2026-12-24", today) }) {}
        }
        compose.onNodeWithText("Sand last year").assert(hasText("24")).assert(hasText("2025"))
        compose.onNodeWithText("Sand this year").assert(hasText("24")).assert(!hasText("2026"))
    }

    @Test fun detailChipsRowsAndLedgerLinesAreNamedButtons() {
        val opened = mutableListOf<String>()
        show {
            AddChip("Stage") { opened += "stage" }
            FilledRows(listOf(FilledDetail("Bill number", "RC-2291") { opened += "number" }))
            LedgerLine("TMT steel", "Sri Balaji Steel", 42_780_050L, { DateLead("2026-10-15") }, status = "${Money.format(12_780_050L)} due",
                warn = true, bar = 30_000_000L to 42_780_050L) { opened += "bill" }
            RecordMark(RecordKind.BILL, description = "Bill")
            RecordKind.entries.forEach { RecordMark(it) }
            TornSlip {
                SlipRow(MoneyKind.COST, "Cost", "Added to your bills", 1_680_000L)
                SlipRow(MoneyKind.REVERSED, "Old payment reversed", "1 January 2026", -680_000L)
            }
        }
        compose.onNodeWithText("Stage").assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithText("Bill number").assert(hasText("RC-2291")).assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithText("TMT steel").assert(hasText(Money.format(42_780_050L))).assert(hasText("15"))
            .assert(hasText("${Money.format(12_780_050L)} due")).performClick()
        compose.onNodeWithContentDescription("Bill").assertExists()
        compose.onNodeWithText("Cost").assert(hasText(Money.format(1_680_000L)))
        // A minus sign with a space, as the bill slips write a discount.
        compose.onNodeWithText("Old payment reversed").assert(hasText("− ${Money.format(680_000L)}"))
        compose.runOnIdle { assertEquals(listOf("stage", "number", "bill"), opened) }
    }
}
