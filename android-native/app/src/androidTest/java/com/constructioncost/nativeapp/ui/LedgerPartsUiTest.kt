package com.constructioncost.nativeapp.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.constructioncost.nativeapp.domain.Money
import java.time.LocalDate
import org.junit.Assert.assertEquals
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
        compose.onNodeWithText("15 Oct 2026").assertIsSelected()
        compose.onNodeWithText("Other date").assertDoesNotExist()
        compose.onNodeWithText("Yesterday").assertIsNotSelected()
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
            TornSlip { SlipRow(MoneyKind.COST, "Cost", "Added to your bills", 1_680_000L) }
        }
        compose.onNodeWithText("Stage").assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithText("Bill number").assert(hasText("RC-2291")).assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithText("TMT steel").assert(hasText(Money.format(42_780_050L))).assert(hasText("15"))
            .assert(hasText("${Money.format(12_780_050L)} due")).performClick()
        compose.onNodeWithContentDescription("Bill").assertExists()
        compose.onNodeWithText("Cost").assert(hasText(Money.format(1_680_000L)))
        compose.runOnIdle { assertEquals(listOf("stage", "number", "bill"), opened) }
    }
}
