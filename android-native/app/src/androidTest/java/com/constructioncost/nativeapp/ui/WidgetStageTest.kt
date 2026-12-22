package com.constructioncost.nativeapp.ui

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.pm.PackageManager
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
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
        val words = mutableListOf<String>()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            fun walk(view: View) {
                view.contentDescription?.let { words += it.toString() }
                if (view is TextView && view.text.isNotEmpty()) words += view.text.toString()
                if (view is ViewGroup) (0 until view.childCount).forEach { walk(view.getChildAt(it)) }
            }
            walk(LedgerWidget.views(context, model, small).apply(context, FrameLayout(context)))
        }
        return words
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
