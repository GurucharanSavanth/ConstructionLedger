package com.constructioncost.nativeapp.ui

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.drawable.LayerDrawable
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.TextView
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.datastore.preferences.core.edit
import androidx.lifecycle.SavedStateHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.constructioncost.nativeapp.LedgerWidget
import com.constructioncost.nativeapp.LedgerWidgetProvider
import com.constructioncost.nativeapp.R
import com.constructioncost.nativeapp.WidgetModel
import com.constructioncost.nativeapp.WidgetMoney
import com.constructioncost.nativeapp.data.repository.LedgerRepository
import com.constructioncost.nativeapp.domain.ExpenseInput
import com.constructioncost.nativeapp.domain.InstalmentInput
import com.constructioncost.nativeapp.openWidgetShortcut
import com.constructioncost.nativeapp.platform.UiActions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import java.time.LocalDate
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class WidgetStageTest {
    private val project = "default-project"
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val today = LocalDate.of(2026, 12, 21)
    private lateinit var repository: LedgerRepository
    @get:Rule(order = 0) val preferences = TestPreferencesRule()
    @get:Rule(order = 1) val database = object : ExternalResource() {
        override fun before() { repository = LedgerRepository.inMemory(context) }
        override fun after() { repository.close() }
    }
    @get:Rule(order = 2) val compose = createComposeRule()
    private val actions = UiActions(importDocument = {}, viewDocument = {}, shareDocument = {}, exportDocument = {}, renameDocument = { _, _ -> },
        newRevision = {}, deleteDocument = {}, createBackup = {}, restoreBackup = {}, importLegacy = {}, exportCsv = {}, exportPdf = {}, notifyMessage = {}, setReminders = {})
    private val store get() = preferences.preferences.store

    private fun seed() = runBlocking {
        repository.ensureDefaultProject()
        repository.saveExpense(ExpenseInput(id = "bill", projectId = project, description = "TMT steel", amountPaise = 88_570_050L,
            date = "2026-10-15", paidPaise = 56_190_000L, paymentReference = "Method: UPI"))
        repository.saveInstalment(InstalmentInput(id = "late", projectId = project, title = "Masonry work 1", amountPaise = 7_500_000L,
            dueDate = "2026-12-17"))
    }

    private fun read() = runBlocking { LedgerWidget.read(repository, store.data.first(), today) }

    /** Every text and description handed to the launcher, hidden views included. */
    private fun words(model: WidgetModel, small: Boolean = false): List<String> {
        var words = emptyList<String>()
        main { words = words(LedgerWidget.views(context, model, small).apply(context, FrameLayout(context))) }
        return words
    }

    private fun words(view: View): List<String> = listOfNotNull(view.contentDescription?.toString()?.ifEmpty { null },
        (view as? TextView)?.text?.toString()?.replace('\n', ' ')?.ifEmpty { null }) +
        if (view is ViewGroup) (0 until view.childCount).flatMap { words(view.getChildAt(it)) } else emptyList()

    private fun shown(view: View): List<View> = if (view.visibility != View.VISIBLE) emptyList()
        else listOf(view) + if (view is ViewGroup) (0 until view.childCount).flatMap { shown(view.getChildAt(it)) } else emptyList()

    private fun main(block: () -> Unit) = InstrumentationRegistry.getInstrumentation().runOnMainSync(block)

    private fun px(dp: Int) = (dp * context.resources.displayMetrics.density).toInt()

    private fun scaled(fontScale: Float) = ContextThemeWrapper(context.createConfigurationContext(
        Configuration(context.resources.configuration).also { it.fontScale = fontScale }), android.R.style.Theme_Material_Light)

    /** The widget at a size in dp, as a launcher would lay it out. Call on the main thread. */
    private fun laidOut(model: WidgetModel, small: Boolean, width: Int, height: Int, fontScale: Float): View {
        val scaled = scaled(fontScale)
        val view = LedgerWidget.views(scaled, model, small, width).apply(scaled, FrameLayout(scaled))
        view.measure(View.MeasureSpec.makeMeasureSpec(px(width), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(px(height), View.MeasureSpec.EXACTLY))
        view.layout(0, 0, px(width), px(height))
        return view
    }

    /** No line past the limit, no word broken or left out and nothing below the edge. */
    private fun assertWhole(view: TextView) {
        val text = view.text
        val layout = view.layout
        assertTrue("$text wraps", layout.lineCount <= view.maxLines)
        assertTrue("$text breaks a word", (0 until layout.lineCount - 1).all { text[layout.getLineEnd(it) - 1].isWhitespace() })
        assertTrue("$text is cut", layout.height <= view.height - view.paddingTop - view.paddingBottom)
        assertEquals("$text ends in dots", 0, layout.getEllipsisCount(layout.lineCount - 1))
    }

    private val late = WidgetModel(project, "late", "Masonry work 1", "4 days overdue", "4 days overdue", true,
        WidgetMoney("₹3,23,800.50", "₹75,000 late", 634, "₹5,61,900 settled, ₹3,23,800.50 unpaid"))
    private val calm = WidgetModel(project, null, "No payments planned", "Nothing due", "Nothing due", false,
        WidgetMoney("₹0", null, null, "₹0 settled, ₹0 unpaid"))

    @Test fun aReusedViewKeepsNothingFromTheLastDraw() = main {
        fun views(model: WidgetModel, small: Boolean = false, fontScale: Float = 1f) =
            scaled(fontScale).let { LedgerWidget.views(it, model, small) }
        val wide = views(late).apply(scaled(1f), FrameLayout(context))
        fun visibility(id: Int) = wide.findViewById<View>(id).visibility
        assertTrue(wide.findViewById<View>(R.id.widget_pay) is Button)
        assertTrue(wide.findViewById<View>(R.id.widget_add) is ImageButton)
        assertEquals(View.VISIBLE, visibility(R.id.widget_late))
        assertEquals(View.VISIBLE, visibility(R.id.widget_split))
        views(calm).reapply(scaled(1f), wide)
        assertEquals(View.GONE, visibility(R.id.widget_late))
        assertEquals(View.GONE, visibility(R.id.widget_split))
        views(late).reapply(scaled(1f), wide)
        views(late.copy(money = null)).reapply(scaled(1f), wide)
        assertFalse(words(wide).any { "₹" in it })
        views(late, fontScale = 1.5f).reapply(scaled(1.5f), wide)
        assertEquals(px(12), wide.paddingTop)
        views(calm).reapply(scaled(1f), wide)
        assertEquals(px(20), wide.paddingTop)
        assertEquals(2, wide.findViewById<TextView>(R.id.widget_title).maxLines)

        val small = views(late, small = true).apply(scaled(1f), FrameLayout(context))
        views(calm, small = true).reapply(scaled(1f), small)
        assertEquals(context.getColor(R.color.widget_ink), small.findViewById<TextView>(R.id.widget_day).currentTextColor)
    }

    @Test fun aNarrowWidgetShowsEveryFigureWhole() = main {
        val money = WidgetMoney("₹1,23,45,678.50", "₹12,34,567.50 late", 634, "spoken")
        for ((width, fontScale) in listOf(250 to 1f, 250 to 1.3f, 250 to 2f, 360 to 1f)) {
            val texts = shown(laidOut(late.copy(money = money), false, width, 196, fontScale)).filterIsInstance<TextView>()
            for (figure in listOf(money.unpaid, money.late!!)) {
                val holder = texts.single { figure in it.text }
                assertWhole(holder)
            }
        }
    }

    @Test fun theSmallWidgetNeverBreaksAWord() = main {
        val days = listOf("Wednesday", "Due today", "Due tomorrow", "Nothing due", "Due in 28 days", "4 days overdue", "Due 30 Sep 2027")
        for (fontScale in listOf(1f, 1.3f, 2f)) for (width in listOf(110, 130, 180)) for (day in days) {
            assertWhole(laidOut(late.copy(day = day), true, width, 196, fontScale).findViewById(R.id.widget_day))
        }
    }

    @Test fun hugeTextCutsNoneOfTheWidgetsOwnWords() = main {
        val wide = laidOut(late.copy(money = null), false, 250, 196, 2f)
        assertWhole(wide.findViewById(R.id.widget_due))
        assertWhole(wide.findViewById(R.id.widget_pay))
        shown(laidOut(WidgetModel(), true, 110, 196, 2f)).filterIsInstance<TextView>().forEach(::assertWhole)
    }

    @Test fun theBarFitsTheShortestWidgetAtLargerText() {
        val info = AppWidgetManager.getInstance(context).getInstalledProvidersForPackage(context.packageName, null).single()
        val height = (info.minResizeHeight / context.resources.displayMetrics.density).roundToInt()
        main {
            val view = laidOut(late.copy(money = late.money!!.copy(late = null)), false, 360, height, 1.3f) as ViewGroup
            val bar = view.findViewById<View>(R.id.widget_split)
            assertEquals(View.VISIBLE, bar.visibility)
            val bounds = Rect().also { bar.getDrawingRect(it); view.offsetDescendantRectToMyCoords(bar, it) }
            assertTrue(bounds.height() > 0 && bounds.bottom <= (view.findViewById<View>(R.id.widget_pay).parent as View).top)
        }
    }

    @Test fun theBarShowsTheCardBetweenItsTwoParts() {
        val bar = context.getDrawable(R.drawable.widget_split)!!.mutate() as LayerDrawable
        val bitmap = Bitmap.createBitmap(400, 40, Bitmap.Config.ARGB_8888)
        bar.setBounds(0, 0, 400, 40)
        bar.findDrawableByLayerId(android.R.id.progress).level = 5000
        bar.draw(Canvas(bitmap))
        assertEquals(context.getColor(R.color.widget_settled), bitmap.getPixel(100, 20))
        assertEquals(context.getColor(R.color.widget_ground), bitmap.getPixel(199, 20))
        assertEquals(context.getColor(R.color.widget_unpaid), bitmap.getPixel(300, 20))
        bar.findDrawableByLayerId(android.R.id.progress).level = 10_000
        bar.draw(Canvas(bitmap))
        assertEquals("No gap with nothing unpaid", context.getColor(R.color.widget_settled), bitmap.getPixel(398, 20))
    }

    @Test fun aPaymentFromTheWidgetClosesTheReviewLeftOpen() {
        seed()
        val model = LedgerViewModel(context, repository, SavedStateHandle(), store)
        val plan = runBlocking {
            withTimeout(10_000) { model.state.first { it.ready } }
            repository.instalments(project).first().single()
        }
        compose.runOnUiThread { model.preparePayment(instalment = plan) }
        compose.setContent { WebTheme { EntryScreen(model, actions, {}, {}) } }
        compose.waitUntil(15_000) { compose.onAllNodes(hasScrollToNodeAction()).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText("Review and save"))
        compose.waitUntil(15_000) { compose.onAllNodes(hasText("Review and save") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Review and save").performClick()
        compose.onNodeWithText("Review entry").assertExists()
        compose.runOnUiThread { model.preparePayment(instalment = plan); model.confirmDraftReplacement() }
        compose.waitForIdle()
        compose.onNodeWithText("Review entry").assertDoesNotExist()
    }

    @Test fun noAmountReachesTheWidgetUntilItIsSwitchedOn() {
        seed()
        for (small in listOf(false, true)) {
            val shown = words(read(), small)
            assertTrue("Masonry work 1" in shown)
            assertTrue("4 days overdue" in shown)
            assertFalse(shown.any { "₹" in it })
        }
        runBlocking { store.edit { it[LedgerWidget.AMOUNTS] = true } }
        val shown = words(read())
        assertTrue("₹3,23,800.50" in shown)
        assertTrue("₹75,000 late" in shown)
        assertTrue("₹5,61,900 settled, ₹3,23,800.50 unpaid" in shown)
        assertFalse(words(read(), small = true).any { "₹" in it })
    }

    @Test fun aLedgerWithNoProjectDrawsBlank() {
        assertEquals(WidgetModel(), read())
        assertEquals(listOf("BuildLedger", "Open the app"), words(read()))
    }

    @Test fun theSystemKnowsTheWidgetAndNothingElseCanSendToIt() {
        val receiver = context.packageManager.getReceiverInfo(ComponentName(context, LedgerWidgetProvider::class.java), PackageManager.GET_META_DATA)
        assertFalse(receiver.exported)
        assertEquals(R.xml.widget_info, receiver.metaData.getInt(AppWidgetManager.META_DATA_APPWIDGET_PROVIDER))
        assertEquals(listOf(LedgerWidgetProvider::class.java.name), AppWidgetManager.getInstance(context)
            .getInstalledProvidersForPackage(context.packageName, null).map { it.provider.className })
    }

    @Test fun theSettingsSwitchIsOffUntilTurnedOn() {
        seed()
        val model = LedgerViewModel(context, repository, SavedStateHandle(), store)
        compose.setContent { WebTheme { SettingsScreen(model, actions) } }
        val label = "Show amounts on the home screen widget"
        compose.waitUntil(15_000) { compose.onAllNodes(hasScrollToNodeAction()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(label))
        compose.onNodeWithText(label).assertIsOff().performClick()
        compose.waitUntil(15_000) { runBlocking { store.data.first()[LedgerWidget.AMOUNTS] == true } }
        compose.waitForIdle()
        compose.onNodeWithText(label).assertIsOn()
    }

    @Test fun widgetButtonsOnlyNavigateAndKeepTheDraftPrompt() = runBlocking<Unit> {
        seed()
        val model = LedgerViewModel(context, repository, SavedStateHandle(), store)
        withTimeout(10_000) { model.state.first { it.ready } }
        val saved = repository.payments(project).first()
        val routes = mutableListOf<String>()
        suspend fun press(target: String) = withContext(Dispatchers.Main) { openWidgetShortcut(model, target) { routes += it } }

        press("pay:late")
        assertEquals(listOf("entry-form"), routes)
        val draft = model.state.value.draft
        assertEquals("Payment", draft.kind)
        assertEquals(project, draft.projectId)
        assertEquals("late", draft.get("instalment"))
        assertEquals("75000.00", draft.get("amount"))

        press("pay:late")
        assertTrue(model.state.value.pendingDraftReplacement)
        assertEquals(draft, model.state.value.draft)
        assertEquals(listOf("entry-form"), routes)
        model.cancelDraftReplacement()

        assertNull(model.state.value.actionError)
        press("pay:missing")
        assertEquals("home", routes.last())
        assertEquals("That planned payment is no longer waiting for money.", model.state.value.actionError)
        press("add")
        assertEquals("entry", routes.last())
        press("delete-everything")
        assertEquals("entry", routes.last())
        assertEquals(saved, repository.payments(project).first())
    }

    @Test fun theAddButtonOpensTheAddListOnceTheAppIsReady() {
        seed()
        val shortcut = mutableStateOf<String?>("add")
        compose.setContent { BuildLedgerApp(repository, actions, store, shortcut = shortcut) }
        compose.waitUntil(15_000) { compose.onAllNodes(hasText("Bought materials")).fetchSemanticsNodes().isNotEmpty() }
        compose.waitUntil(5_000) { shortcut.value == null }
    }
}
