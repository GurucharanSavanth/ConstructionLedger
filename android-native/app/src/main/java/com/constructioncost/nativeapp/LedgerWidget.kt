package com.constructioncost.nativeapp

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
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
import java.time.ZoneId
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

internal fun nextMidnight(today: LocalDate, zone: ZoneId) = today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()

/** Two even lines. Left to itself the text view breaks inside a word, "tomorro / w", before it shrinks far enough. */
internal fun twoLines(text: String): String {
    val cut = text.indices.filter { text[it] == ' ' }.minByOrNull { maxOf(it, text.length - it - 1) } ?: return text
    return text.replaceRange(cut, cut + 1, "\n")
}

/** The narrow and large-text form of the money: one text, which shrinks until no line wraps or is cut. */
private fun stack(context: Context, money: WidgetMoney) = SpannableStringBuilder().apply {
    fun line(text: String, vararg spans: Any) {
        if (isNotEmpty()) append('\n')
        val start = length
        append(text)
        spans.forEach { setSpan(it, start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
    }
    fun colour(id: Int) = ForegroundColorSpan(context.getColor(id))
    line("Unpaid bills", RelativeSizeSpan(0.6f), colour(R.color.widget_muted))
    line(money.unpaid, StyleSpan(Typeface.BOLD))
    // Late plans are not part of the unpaid bills, so they are named.
    money.late?.let { line("Plans: $it", RelativeSizeSpan(0.6f), StyleSpan(Typeface.BOLD), colour(R.color.widget_brick)) }
}

object LedgerWidget {
    internal const val TARGET_EXTRA = "widgetTarget"
    internal val AMOUNTS = booleanPreferencesKey("widget_amounts")
    private const val SMALL_BELOW_DP = 250
    private const val CHIP_FROM_DP = 360

    private fun ids(context: Context) = AppWidgetManager.getInstance(context)
        .getAppWidgetIds(ComponentName(context, LedgerWidgetProvider::class.java))

    /** Asks placed widgets to redraw. Never throws: a widget must not make a saved record look unsaved. */
    fun refresh(context: Context) {
        try {
            val ids = ids(context)
            if (ids.isEmpty()) return
            context.sendBroadcast(update(context, ids))
        } catch (failure: Exception) {
            Log.w("LedgerWidget", "Could not refresh the widget: ${failure.javaClass.simpleName}")
        }
    }

    private fun update(context: Context, ids: IntArray) = Intent(context, LedgerWidgetProvider::class.java)
        .setAction(AppWidgetManager.ACTION_APPWIDGET_UPDATE).putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids)

    internal suspend fun draw(context: Context) {
        val model = try { read(context) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { Log.w("LedgerWidget", "The widget shows nothing: ${failure.javaClass.simpleName}"); WidgetModel() }
        val manager = AppWidgetManager.getInstance(context)
        val ids = ids(context)
        ids.forEach { id ->
            val width = manager.getAppWidgetOptions(id).getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH)
            manager.updateAppWidget(id, views(context, model, small = width in 1 until SMALL_BELOW_DP, width = width))
        }
        // "Due tomorrow" is only true today, so draw again after midnight. Inexact, so it needs no permission.
        if (ids.isNotEmpty()) context.getSystemService(AlarmManager::class.java).setWindow(AlarmManager.RTC,
            nextMidnight(LocalDate.now(), ZoneId.systemDefault()), 10 * 60_000L,
            PendingIntent.getBroadcast(context, 0, update(context, ids), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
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
            if (!recovery.isLedgerValidated()) {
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

    /** [width] is the widget's width in dp, 0 while the launcher has not said. */
    internal fun views(context: Context, model: WidgetModel, small: Boolean, width: Int = 0): RemoteViews {
        val project = model.projectId
        val layout = when { project == null -> R.layout.widget_blank; small -> R.layout.widget_small; else -> R.layout.widget_wide }
        val views = RemoteViews(context.packageName, layout)
        views.setOnClickPendingIntent(R.id.widget_root, open(context, project, null))
        if (project == null) return views
        // The launcher reuses the view it has, so every conditional property is set on every draw, both ways.
        // At large text there is less room than words: tighter edges, a one-line title, no chip beside the figure and no bar.
        val fontScale = context.resources.configuration.fontScale
        val large = fontScale > 1.3f
        val edge = ((if (large) 12 else 20) * context.resources.displayMetrics.density).toInt()
        views.setViewPadding(R.id.widget_root, edge, edge, edge, edge)
        views.setInt(R.id.widget_title, "setMaxLines", if (large) 1 else 2)
        val mark = if (model.late) R.drawable.widget_mark_late else R.drawable.widget_mark_plan
        val urgent = context.getColor(if (model.late) R.color.widget_brick else R.color.widget_muted)
        views.setTextViewText(R.id.widget_title, model.title)
        if (small) {
            views.setImageViewResource(R.id.widget_mark, mark)
            // A single word gets one line and several words get two set lines, so the day shrinks and no word is broken.
            views.setInt(R.id.widget_day, "setMaxLines", if (' ' in model.day) 2 else 1)
            views.setTextViewText(R.id.widget_day, twoLines(model.day))
            views.setTextColor(R.id.widget_day, context.getColor(if (model.late) R.color.widget_brick else R.color.widget_ink))
            return views
        }
        val money = model.money
        // A late chip beside the figure needs width; without it the late plans get a line of their own.
        val stacked = money != null && (large || money.late != null && width in 1 until (CHIP_FROM_DP * fontScale).toInt())
        val beside = money.takeUnless { stacked }
        views.setViewVisibility(R.id.widget_next, if (money == null) View.VISIBLE else View.GONE)
        views.setViewVisibility(R.id.widget_money, if (beside == null) View.GONE else View.VISIBLE)
        views.setViewVisibility(R.id.widget_stack, if (stacked) View.VISIBLE else View.GONE)
        if (money == null) {
            views.setImageViewResource(R.id.widget_mark, mark)
            views.setTextViewText(R.id.widget_due, model.due)
            views.setTextColor(R.id.widget_due, urgent)
        }
        // Hidden figures are emptied too, so none stays behind in the launcher.
        views.setTextViewText(R.id.widget_label, if (beside == null) "" else "Unpaid bills")
        views.setTextViewText(R.id.widget_unpaid, beside?.unpaid.orEmpty())
        views.setTextViewText(R.id.widget_late, beside?.late.orEmpty())
        views.setViewVisibility(R.id.widget_late, if (beside?.late == null) View.GONE else View.VISIBLE)
        views.setInt(R.id.widget_stack, "setMaxLines", if (money?.late == null) 2 else 3)
        views.setTextViewText(R.id.widget_stack, if (stacked) stack(context, money!!) else "")
        val share = money?.settledPerMille.takeUnless { large }
        views.setProgressBar(R.id.widget_split, 1000, share ?: 0, false)
        views.setContentDescription(R.id.widget_split, if (share == null) "" else money!!.spoken)
        views.setViewVisibility(R.id.widget_split, if (share == null) View.GONE else View.VISIBLE)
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
