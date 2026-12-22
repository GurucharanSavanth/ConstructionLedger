package com.constructioncost.nativeapp

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.RemoteViews
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.core.net.toUri
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.constructioncost.nativeapp.data.local.LedgerRecoveryState
import com.constructioncost.nativeapp.data.repository.LedgerRepository
import com.constructioncost.nativeapp.domain.InstalmentRow
import com.constructioncost.nativeapp.domain.LedgerSummary
import com.constructioncost.nativeapp.domain.Money
import com.constructioncost.nativeapp.domain.epochDay
import com.constructioncost.nativeapp.ui.LedgerViewModel
import com.constructioncost.nativeapp.ui.Toggle
import com.constructioncost.nativeapp.ui.dueLabel
import com.constructioncost.nativeapp.ui.ledgerPreferences
import com.constructioncost.nativeapp.ui.moneySplit
import com.constructioncost.nativeapp.ui.openPlans
import com.constructioncost.nativeapp.ui.userMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.roundToInt

/** Money figures for the widget. They exist only when the owner has switched amounts on. */
internal data class WidgetMoney(val unpaid: String, val late: String?, val settledPerMille: Int?, val spoken: String)

/** What the widget says. No project means blank. With amounts hidden [money] is null, so no figure reaches the launcher. */
internal data class WidgetModel(val projectId: String? = null, val planId: String? = null, val title: String = "",
    val due: String = "", val day: String = "", val late: Boolean = false, val money: WidgetMoney? = null)

internal fun widgetModel(projectId: String, summary: LedgerSummary, plans: List<InstalmentRow>, today: LocalDate, amounts: Boolean): WidgetModel {
    val open = openPlans(plans)
    val next = open.firstOrNull()
    val days = next?.let { epochDay(it.dueDate) - today.toEpochDay() }
    val due = next?.let { dueLabel(it.dueDate, today) } ?: "Nothing due"
    val money = if (!amounts) null else {
        val overdue = open.filter { epochDay(it.dueDate) < today.toEpochDay() }
        val split = moneySplit(summary.recordedPaise, summary.outstandingPaise, summary.paidPaise)
        val unpaid = Money.format(summary.outstandingPaise)
        WidgetMoney(unpaid,
            overdue.takeIf { it.isNotEmpty() }?.let { rows -> "${Money.format(Money.sum(rows.map { it.outstandingPaise }))} late" },
            if (summary.recordedPaise > 0) (split.settledFraction * 1000).roundToInt() else null,
            "${Money.format(split.settledPaise)} settled, $unpaid unpaid")
    }
    // A weekday name only while it can mean one day.
    val day = if (days != null && days in 2..6) LocalDate.parse(next.dueDate).dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH) else due
    return WidgetModel(projectId, next?.id, next?.title ?: "No payments planned", due, day, days != null && days < 0, money)
}

object LedgerWidget {
    internal const val TARGET_EXTRA = "widgetTarget"
    internal val AMOUNTS = booleanPreferencesKey("widget_amounts")
    private const val SMALL_BELOW_DP = 250

    private fun ids(context: Context) = AppWidgetManager.getInstance(context)
        .getAppWidgetIds(ComponentName(context, LedgerWidgetProvider::class.java))

    /** Asks placed widgets to redraw. Never throws: a widget must not make a saved record look unsaved. */
    fun refresh(context: Context) {
        try {
            val ids = ids(context)
            if (ids.isEmpty()) return
            context.sendBroadcast(Intent(context, LedgerWidgetProvider::class.java)
                .setAction(AppWidgetManager.ACTION_APPWIDGET_UPDATE).putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids))
        } catch (failure: Exception) {
            Log.w("LedgerWidget", "Could not refresh the widget: ${failure.javaClass.simpleName}")
        }
    }

    internal suspend fun draw(context: Context) {
        val model = try { read(context) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { Log.w("LedgerWidget", "The widget shows nothing: ${failure.javaClass.simpleName}"); WidgetModel() }
        val manager = AppWidgetManager.getInstance(context)
        ids(context).forEach { id ->
            val width = manager.getAppWidgetOptions(id).getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH)
            manager.updateAppWidget(id, views(context, model, small = width in 1 until SMALL_BELOW_DP))
        }
    }

    /** Opens the ledger the way the reminder job does, but draws nothing instead of waiting or retrying. */
    private suspend fun read(context: Context): WidgetModel {
        val app = context.applicationContext as ConstructionApplication
        // Startup, backup and restore hold this lock.
        if (!app.ledgerLifecycleMutex.tryLock()) return WidgetModel()
        try {
            val recovery = app.recoveryState
            // A widget can be placed before the app is first opened, and must not be what creates the ledger.
            if (recovery.inspectBeforeOpen() == LedgerRecoveryState.NEW_INSTALL || recovery.isRecoveryRequired()) return WidgetModel()
            val repository = app.repository
            // Checked once per process: the integrity check is slow on a large ledger.
            if (!(app.startupCompleted && recovery.isLedgerValidated())) {
                try { repository.validateStorage() }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) {
                    if (!recovery.isRecoveryRequired()) recovery.markRecoveryRequired(LedgerRecoveryState.DATABASE_OPEN_FAILURE,
                        failure.message ?: "The local database could not be safely opened.")
                    throw failure
                }
                recovery.markLedgerValidated()
            }
            return read(repository, context.ledgerPreferences.data.first(), LocalDate.now())
        } finally { app.ledgerLifecycleMutex.unlock() }
    }

    /** The saved project, else the first one in use; figures are never summed across projects. */
    internal suspend fun read(repository: LedgerRepository, preferences: Preferences, today: LocalDate): WidgetModel {
        val projects = repository.projects.first().filter { !it.archived }
        val saved = preferences[stringPreferencesKey("project")]
        val project = projects.firstOrNull { it.id == saved } ?: projects.firstOrNull() ?: return WidgetModel()
        return widgetModel(project.id, repository.summary(project.id, today).first(), repository.instalments(project.id).first(),
            today, preferences[AMOUNTS] == true)
    }

    /** [target] is null to open the app, "add", "pay" or "pay:<instalment id>". Only ids travel, never amounts. */
    private fun open(context: Context, projectId: String?, target: String?): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            // The data keeps the buttons' intents apart; extras alone would let one overwrite another.
            .setData("buildledger://widget/${Uri.encode(target ?: "open")}/${Uri.encode(projectId.orEmpty())}".toUri())
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        if (projectId != null) intent.putExtra(ReminderScheduler.PROJECT_EXTRA, projectId)
        if (target != null) intent.putExtra(TARGET_EXTRA, target)
        return PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    internal fun views(context: Context, model: WidgetModel, small: Boolean): RemoteViews {
        val project = model.projectId
        val layout = when { project == null -> R.layout.widget_blank; small -> R.layout.widget_small; else -> R.layout.widget_wide }
        val views = RemoteViews(context.packageName, layout)
        views.setOnClickPendingIntent(R.id.widget_root, open(context, project, null))
        if (project == null) return views
        // At large text there is less room than words: tighter edges, a one-line title, no chip beside the figure and no bar.
        val large = context.resources.configuration.fontScale > 1.3f
        if (large) {
            val edge = (12 * context.resources.displayMetrics.density).toInt()
            views.setViewPadding(R.id.widget_root, edge, edge, edge, edge)
            views.setInt(R.id.widget_title, "setMaxLines", 1)
        }
        val mark = if (model.late) R.drawable.widget_mark_late else R.drawable.widget_mark_plan
        val urgent = context.getColor(if (model.late) R.color.widget_brick else R.color.widget_muted)
        views.setTextViewText(R.id.widget_title, model.title)
        if (small) {
            views.setImageViewResource(R.id.widget_mark, mark)
            views.setTextViewText(R.id.widget_day, model.day)
            if (model.late) views.setTextColor(R.id.widget_day, urgent)
            return views
        }
        val money = model.money
        views.setViewVisibility(R.id.widget_next, if (money == null) View.VISIBLE else View.GONE)
        views.setViewVisibility(R.id.widget_money, if (money == null) View.GONE else View.VISIBLE)
        if (money == null) {
            views.setImageViewResource(R.id.widget_mark, mark)
            views.setTextViewText(R.id.widget_due, model.due)
            views.setTextColor(R.id.widget_due, urgent)
        } else {
            views.setTextViewText(R.id.widget_label, if (large && money.late != null) "Unpaid, ${money.late}" else "Unpaid bills")
            views.setTextViewText(R.id.widget_unpaid, money.unpaid)
            if (money.late != null && !large) {
                views.setTextViewText(R.id.widget_late, money.late)
                views.setViewVisibility(R.id.widget_late, View.VISIBLE)
            }
            if (money.settledPerMille != null && !large) {
                views.setProgressBar(R.id.widget_split, 1000, money.settledPerMille, false)
                views.setContentDescription(R.id.widget_split, money.spoken)
                views.setViewVisibility(R.id.widget_split, View.VISIBLE)
            }
        }
        views.setOnClickPendingIntent(R.id.widget_pay, open(context, project, model.planId?.let { "pay:$it" } ?: "pay"))
        views.setOnClickPendingIntent(R.id.widget_add, open(context, project, "add"))
        return views
    }
}

/** Ignores any widget ids in the broadcast and draws only the widgets this app really has. */
class LedgerWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) = redraw(context)
    override fun onAppWidgetOptionsChanged(context: Context, appWidgetManager: AppWidgetManager, appWidgetId: Int, newOptions: Bundle) =
        redraw(context)

    private fun redraw(context: Context) {
        val app = context.applicationContext
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try { LedgerWidget.draw(app) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { Log.w("LedgerWidget", "Could not draw the widget: ${failure.javaClass.simpleName}") }
            finally { pending.finish() }
        }
    }
}

/**
 * A widget button, once the app is on the widget's project. It only navigates: the plan is read again by id, and the
 * usual prompt still guards an unsaved draft.
 */
internal suspend fun openWidgetShortcut(vm: LedgerViewModel, target: String, navigate: (String) -> Unit) {
    when {
        target == "add" -> navigate("entry")
        target == "pay" -> vm.openNewEntry("Payment") { navigate("entry-form") }
        target.startsWith("pay:") -> {
            val plans = try { vm.repository.instalments(vm.state.value.projectId).first() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { vm.showError(userMessage(failure)); return }
            val plan = openPlans(plans).firstOrNull { it.id == target.removePrefix("pay:") }
            if (plan != null) vm.preparePayment(instalment = plan) { navigate("entry-form") }
            else { navigate("home"); vm.showError("That planned payment is no longer waiting for money.") }
        }
    }
}

@Composable
internal fun WidgetAmountsToggle(vm: LedgerViewModel) {
    val amounts by vm.widgetAmounts.collectAsStateWithLifecycle(false)
    Toggle("Show amounts on the home screen widget", amounts, vm::setWidgetAmounts)
}
