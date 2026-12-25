package com.constructioncost.nativeapp

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Log
import kotlinx.coroutines.CancellationException
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import com.constructioncost.nativeapp.data.repository.LedgerRepository
import com.constructioncost.nativeapp.domain.Money
import com.constructioncost.nativeapp.domain.ReminderAlert
import com.constructioncost.nativeapp.domain.coveredIds
import com.constructioncost.nativeapp.domain.encodeMembers
import com.constructioncost.nativeapp.domain.planReminders
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.time.LocalDate
import com.constructioncost.nativeapp.ui.ledgerPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.edit
import org.json.JSONObject

object ReminderScheduler {
    private const val JOB_ID = 451021
    internal const val PROJECT_EXTRA = "reminderProjectId"
    private val notificationMutex = Mutex()
    private var lastSubmissionMillis = 0L
    private const val CHANNEL = "local_instalments"
    internal const val OVERFLOW_TAG = "instalment-overflow"
    internal const val INDIVIDUAL_LIMIT = 20
    private const val COVERED_KEY = "coveredScheduleDigests"
    private val DELIVERIES = stringPreferencesKey("reminder_deliveries")

    internal fun permissionGranted(context: Context) = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /** Whether a reminder would be seen. Android lets the owner switch off all of the app's notifications, or only this kind. */
    internal fun allowedByAndroid(context: Context, channel: String = CHANNEL): Boolean {
        val manager = context.getSystemService(NotificationManager::class.java)
        return permissionGranted(context) && manager.areNotificationsEnabled() &&
            manager.getNotificationChannel(channel)?.importance != NotificationManager.IMPORTANCE_NONE
    }

    fun configure(context: Context, enabled: Boolean) {
        val scheduler = context.getSystemService(JobScheduler::class.java)
        if (!enabled || !permissionGranted(context)) {
            scheduler.cancel(JOB_ID)
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.activeNotifications.filter { it.notification.channelId == CHANNEL }.forEach { manager.cancel(it.tag, it.id) }
            return
        }
        if (scheduler.getPendingJob(JOB_ID) != null) return
        val job = JobInfo.Builder(JOB_ID, ComponentName(context, InstalmentReminderService::class.java))
            .setPeriodic(24L * 60 * 60 * 1000)
            .setPersisted(true)
            .build()
        check(scheduler.schedule(job) == JobScheduler.RESULT_SUCCESS) { "Could not schedule local reminders" }
    }

    /**
     * [configure] for a change of the setting. Turning reminders off waits for a delivery in progress, which stops at
     * its next pause, so nothing is posted after the notifications are cancelled.
     */
    internal suspend fun setEnabled(context: Context, enabled: Boolean) {
        if (enabled) configure(context, true) else notificationMutex.withLock { switchOff(context) }
    }

    /**
     * [configure] off, with the lock held. What is showing is taken away by the app and was not dismissed, so it is dropped
     * from the history first: switched on again the same day, it is sent again.
     */
    private suspend fun switchOff(context: Context) {
        try {
            val shown = context.getSystemService(NotificationManager::class.java).activeNotifications
                .filter { it.notification.channelId == CHANNEL }.mapNotNull { it.tag }
            if (shown.isNotEmpty()) context.ledgerPreferences.edit { preferences ->
                val saved = JSONObject(preferences[DELIVERIES] ?: return@edit)
                val entries = saved.optJSONObject("entries") ?: return@edit
                shown.forEach(entries::remove)
                preferences[DELIVERIES] = saved.toString()
            }
        } finally { configure(context, false) }
    }

    private suspend fun switchedOn(context: Context) =
        JSONObject(context.ledgerPreferences.data.first()[stringPreferencesKey("settings")] ?: "{}").optBoolean("reminders")

    internal suspend fun refreshPosted(context: Context, repository: LedgerRepository) {
        try {
            reconcile(context, repository, postedOnly = true)
        } catch (error: CancellationException) { throw error
        } catch (error: Exception) {
            // The ledger is already committed; notification failures must not report a failed save.
            Log.w("ReminderScheduler", "Could not refresh posted reminders: ${error.javaClass.simpleName}")
        }
    }

    internal suspend fun notifyDue(context: Context): Boolean {
        val app = context.applicationContext as? ConstructionApplication ?: return false
        return app.ledgerLifecycleMutex.withLock {
            val recovery = app.recoveryState
            try {
                recovery.inspectBeforeOpen()
                if (recovery.isRecoveryRequired()) return@withLock false
                val repository = app.repository
                app.checkLedgerOnce()
                reconcile(context, repository, postedOnly = false)
                false
            }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { Log.w("ReminderScheduler", "Local reminder check failed: ${failure.javaClass.simpleName}"); !recovery.isRecoveryRequired() }
        // A widget drawn while the lock was held is blank.
        }.also { LedgerWidget.refresh(context) }
    }

    internal suspend fun notifyDue(context: Context, repository: LedgerRepository) {
        repository.validateStorage()
        reconcile(context, repository, postedOnly = false)
    }

    private suspend fun reconcile(context: Context, repo: LedgerRepository, postedOnly: Boolean) = notificationMutex.withLock {
        reconcileLocked(context, repo, postedOnly)
    }
    private suspend fun reconcileLocked(context: Context, repo: LedgerRepository, postedOnly: Boolean) {
        if (!switchedOn(context)) { switchOff(context); return }
        // Nothing would show, so nothing may be recorded as sent.
        if (!allowedByAndroid(context)) return
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Instalment reminders", NotificationManager.IMPORTANCE_DEFAULT))
        // Android owns automatic group summaries; cancelling one can also remove its children.
        val active = manager.activeNotifications.filter {
            it.notification.channelId == CHANNEL &&
                (it.notification.flags and android.app.Notification.FLAG_GROUP_SUMMARY == 0 || it.tag == OVERFLOW_TAG)
        }
        val postedIds = active.mapNotNull { it.tag }.toSet()
        if (postedOnly && postedIds.isEmpty()) return
        val today = LocalDate.now()
        val saved = JSONObject(context.ledgerPreferences.data.first()[DELIVERIES] ?: "{}")
        val delivered = if (saved.optString("date") == today.toString()) saved.optJSONObject("entries") ?: JSONObject() else JSONObject()
        suspend fun persistDeliveries() { context.ledgerPreferences.edit {
            it[DELIVERIES] = JSONObject().put("date", today.toString()).put("entries", delivered).toString()
        } }
        val eligible = mutableListOf<ReminderAlert>()
        for (project in repo.projects.first().filter { !it.archived }) {
            for (schedule in repo.instalments(project.id).first()) {
                if (!com.constructioncost.nativeapp.domain.reminderEligible(schedule, today)) continue
                val due = LocalDate.parse(schedule.dueDate)
                val text = "${project.name} - ${schedule.title}: ${Money.format(schedule.outstandingPaise)} ${if (due.isBefore(today)) "overdue" else "due ${schedule.dueDate}"}"
                eligible.add(ReminderAlert(schedule.id, project.id, text))
            }
        }
        // The summary records which schedules it covers, so a refresh can tell a new schedule from a covered one.
        val summary = active.firstOrNull { it.tag == OVERFLOW_TAG }
        val covered = coveredIds(summary?.notification?.extras?.getByteArray(COVERED_KEY), eligible.map { it.id })
        // One that recorded none (an older build posted it) cannot be rebuilt by a refresh; the daily run rewrites it.
        val keepSummary = postedOnly && summary != null && covered == null
        // Whatever date the saved history is from still marks what was sent, so a save before the daily run keeps its slots.
        val sent = saved.optJSONObject("entries")?.keys()?.asSequence()?.toSet().orEmpty()
        val plan = planReminders(eligible, postedIds, sent, OVERFLOW_TAG in postedIds, covered, postedOnly, INDIVIDUAL_LIMIT)
        val notifications = plan.individual.toMutableList()
        val overflow = plan.overflow
        if (overflow.isNotEmpty() && !keepSummary) {
            val projectCount = overflow.map { it.projectId }.distinct().size
            val text = "${overflow.size} more payment reminders across $projectCount project(s). " +
                "Open the app and look at Ledger, Plans for each project.\n" + overflow.take(10).joinToString("\n") { it.text } +
                if (overflow.size > 10) "\nAnd ${overflow.size - 10} more schedules." else ""
            val digest = java.security.MessageDigest.getInstance("SHA-256")
            overflow.forEach { digest.update("${it.id}\n${it.projectId}\n${it.text}\n".toByteArray(Charsets.UTF_8)) }
            val contentKey = digest.digest().joinToString("") { "%02x".format(it) }
            notifications.add(ReminderAlert(OVERFLOW_TAG, overflow.first().projectId, text, contentKey))
        }
        val liveIds = notifications.map { it.id }.toSet() + listOfNotNull(OVERFLOW_TAG.takeIf { keepSummary })
        // Cancel old individual notifications before posting the bounded replacement set.
        // What the app withdraws here was not dismissed, so it may post again when its slot comes back.
        active.filter { it.tag !in liveIds }.forEach { manager.cancel(it.tag, it.id); delivered.remove(it.tag) }
        for (reminder in notifications) {
            // An active digest already covers promoted members; keep that coverage when a slot opens.
            if (postedOnly && reminder.id !in postedIds && OVERFLOW_TAG !in postedIds) continue
            val fingerprint = "${reminder.projectId}\n${reminder.contentKey}"
            if (active.firstOrNull { it.tag == reminder.id }?.notification?.extras?.getCharSequence(android.app.Notification.EXTRA_TEXT) == reminder.text &&
                (reminder.id != OVERFLOW_TAG || delivered.optString(reminder.id) == fingerprint)) {
                // Repair history interrupted between notification submission and persistence.
                delivered.put(reminder.id, fingerprint)
                continue
            }
            // Sent today and no longer showing means it was dismissed; a refresh must not bring that back.
            if ((!postedOnly || reminder.id !in postedIds) && delivered.optString(reminder.id) == fingerprint) continue
            val intent = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java)
                .setData("buildledger://reminder/${Uri.encode(reminder.projectId)}/${Uri.encode(reminder.id)}".toUri())
                .putExtra(PROJECT_EXTRA, reminder.projectId).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            // Stay below Android's per-package update rate, including the initial individual burst.
            val waitMillis = lastSubmissionMillis + 300L - android.os.SystemClock.elapsedRealtime()
            if (waitMillis > 0) kotlinx.coroutines.delay(waitMillis)
            if (!switchedOn(context)) return
            manager.notify(reminder.id, 0, NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_ledger)
                .setContentTitle(if (reminder.id == OVERFLOW_TAG) "More construction payment reminders" else "Construction payment reminder")
                .setContentText(reminder.text).setStyle(NotificationCompat.BigTextStyle().bigText(reminder.text))
                .setContentIntent(intent).setOnlyAlertOnce(true).setAutoCancel(true)
                .addExtras(Bundle().apply { if (reminder.id == OVERFLOW_TAG) putByteArray(COVERED_KEY, encodeMembers(overflow.map { it.id })) })
                // On a locked screen show only that a reminder is due; amounts and project names stay hidden.
                .setPublicVersion(NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_stat_ledger)
                    .setContentTitle("Construction payment reminder").setContentText("Unlock to see the details").build())
                .build())
            lastSubmissionMillis = android.os.SystemClock.elapsedRealtime()
            // This is submission history for duplicate suppression, not a delivery acknowledgement.
            delivered.put(reminder.id, fingerprint)
            persistDeliveries()
        }
        // A dismissed schedule keeps its history while it is still due, even inside the summary.
        val keep = eligible.mapTo(HashSet()) { it.id } + liveIds
        delivered.keys().asSequence().toList().filter { it !in keep }.forEach(delivered::remove)
        persistDeliveries()
    }
}

class InstalmentReminderService : JobService() {
    private var work: Job? = null
    override fun onStartJob(params: JobParameters): Boolean {
        work = CoroutineScope(Dispatchers.IO).launch {
            val retry = ReminderScheduler.notifyDue(applicationContext)
            jobFinished(params, retry)
        }
        return true
    }
    override fun onStopJob(params: JobParameters): Boolean { work?.cancel(); return true }
}
