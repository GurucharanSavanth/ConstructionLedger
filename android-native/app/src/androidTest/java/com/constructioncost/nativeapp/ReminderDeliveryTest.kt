package com.constructioncost.nativeapp

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.job.JobScheduler
import android.app.Application
import android.content.Context
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.os.Build
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import com.constructioncost.nativeapp.ui.LedgerViewModel
import com.constructioncost.nativeapp.ui.TestPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.constructioncost.nativeapp.data.repository.LedgerRepository
import com.constructioncost.nativeapp.domain.*
import com.constructioncost.nativeapp.ui.ledgerPreferences
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.TimeoutCancellationException
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDate
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ReminderDeliveryTest {
    @Test fun overflowRemainsBoundedAcrossRetryReopenAndCancellation() = runBlocking<Unit> {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val base = instrumentation.targetContext
        check(base.packageName.endsWith(".verification")) { "Use the disposable verification application" }
        val sandbox = File(base.cacheDir, "reminder-overflow-${UUID.randomUUID()}").apply { check(mkdirs()) }
        val context = object : android.content.ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir() = File(sandbox, "files").apply { mkdirs() }
            override fun getDatabasePath(name: String) = File(sandbox, name)
            override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?): SQLiteDatabase =
                SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name), factory)
            override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?, errorHandler: DatabaseErrorHandler?): SQLiteDatabase =
                SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name).path, factory, errorHandler)
        }
        val settingsKey = stringPreferencesKey("settings")
        val deliveriesKey = stringPreferencesKey("reminder_deliveries")
        val previous = base.ledgerPreferences.data.first()
        val manager = base.getSystemService(NotificationManager::class.java)
        val previousNotifications = manager.activeNotifications.filter { it.notification.channelId == "local_instalments" }
        var repository = LedgerRepository(context)
        fun posted() = manager.activeNotifications.filter {
            it.notification.channelId == "local_instalments" &&
                (it.tag?.startsWith("overflow-") == true || it.tag == ReminderScheduler.OVERFLOW_TAG)
        }
        suspend fun awaitCount(count: Int) {
            try { withTimeout(10_000) { while (posted().size != count) delay(50) } }
            catch (failure: TimeoutCancellationException) {
                throw AssertionError("Expected $count notifications; actual " + posted().joinToString { "${it.tag}:${it.id}:${it.notification.extras.getCharSequence(Notification.EXTRA_TEXT)}" }, failure)
            }
        }
        try {
            if (Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.grantRuntimePermission(base.packageName, Manifest.permission.POST_NOTIFICATIONS)
            previousNotifications.forEach { manager.cancel(it.tag, it.id) }
            base.ledgerPreferences.edit {
                it[settingsKey] = JSONObject(previous[settingsKey] ?: "{}").put("reminders", true).toString()
                it.remove(deliveriesKey)
            }
            repository.saveProject(ProjectInfo("overflow-project", "Overflow fixture"))
            repeat(51) { index -> repository.saveInstalment(InstalmentInput(
                id = "overflow-%02d".format(index), projectId = "overflow-project", title = "Schedule $index",
                amountPaise = 5_000, dueDate = LocalDate.now().toString(), remind = true)) }
            ReminderScheduler.notifyDue(context, repository)
            awaitCount(21)
            assertTrue("Including Android's automatic group summary must remain bounded",
                manager.activeNotifications.count { it.notification.channelId == "local_instalments" } <= 22)
            val summary = posted().single { it.tag == ReminderScheduler.OVERFLOW_TAG }
            assertTrue(summary.notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString().startsWith("31 more payment reminders"))
            // It names a place by the word the app shows for it.
            assertTrue(summary.notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString()
                .contains("Open the app and look at Ledger, Plans for each project."))
            val firstPosts = posted().associate { it.tag to it.postTime }
            val history = JSONObject(base.ledgerPreferences.data.first()[deliveriesKey]!!).getJSONObject("entries")
            assertEquals(21, history.length())
            assertFalse("Overflow schedules must not be recorded as individually submitted", history.has("overflow-50"))
            ReminderScheduler.notifyDue(context, repository)
            assertEquals(firstPosts, posted().associate { it.tag to it.postTime })
            repository.close()
            repository = LedgerRepository(context)
            ReminderScheduler.notifyDue(context, repository)
            assertEquals(firstPosts, posted().associate { it.tag to it.postTime })
            repository.savePayment(PaymentInput(projectId = "overflow-project", amountPaise = 5_000,
                date = LocalDate.now().toString(), instalmentId = "overflow-00"))
            ReminderScheduler.refreshPosted(context, repository)
            try {
                withTimeout(10_000) {
                    while (posted().none { it.tag == "overflow-20" } || posted().singleOrNull { it.tag == ReminderScheduler.OVERFLOW_TAG }
                        ?.notification?.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.startsWith("30 more payment reminders") != true) delay(50)
                }
            } catch (failure: TimeoutCancellationException) {
                throw AssertionError("Promotion requires overflow-20 and digest30; actual " + posted().joinToString {
                    "${it.tag}:${it.notification.extras.getCharSequence(Notification.EXTRA_TEXT)}"
                }, failure)
            }
            assertFalse(posted().any { it.tag == "overflow-00" })
            assertEquals(21, posted().size)
            assertTrue(posted().single { it.tag == ReminderScheduler.OVERFLOW_TAG }.notification.extras
                .getCharSequence(Notification.EXTRA_TEXT).toString().startsWith("30 more payment reminders"))
            val originalSummaryKey = JSONObject(base.ledgerPreferences.data.first()[deliveriesKey]!!).getJSONObject("entries")
                .getString(ReminderScheduler.OVERFLOW_TAG)
            repository.savePayment(PaymentInput(projectId = "overflow-project", amountPaise = 1_000,
                date = LocalDate.now().toString(), instalmentId = "overflow-50"))
            ReminderScheduler.refreshPosted(context, repository)
            val updatedSummaryKey = JSONObject(base.ledgerPreferences.data.first()[deliveriesKey]!!).getJSONObject("entries")
                .getString(ReminderScheduler.OVERFLOW_TAG)
            assertNotEquals("Even an undisplayed overflow member must refresh summary identity", originalSummaryKey, updatedSummaryKey)
            repository.savePayment(PaymentInput(projectId = "overflow-project", amountPaise = 4_000,
                date = LocalDate.now().toString(), instalmentId = "overflow-50"))
            for (schedule in repository.instalments("overflow-project").first().filter { it.id >= "overflow-20" && it.id != "overflow-50" }) {
                repository.cancelInstalment(schedule.id, schedule.revision)
            }
            ReminderScheduler.refreshPosted(context, repository)
            awaitCount(19)
            assertFalse(posted().any { it.tag == ReminderScheduler.OVERFLOW_TAG })
            ReminderScheduler.notifyDue(context, repository)
            awaitCount(19)
            val restored = repository.exportRecords()
            for (table in listOf("reminders", "instalments")) {
                val rows = restored.getJSONArray(table)
                for (index in rows.length() - 1 downTo 0) {
                    if (rows.getJSONObject(index).getString("id") in (1..19).map { "overflow-%02d".format(it) }) rows.remove(index)
                }
            }
            repository.replaceRecords(restored)
            ReminderScheduler.refreshPosted(context, repository)
            awaitCount(0)
        } finally {
            posted().forEach { manager.cancel(it.tag, it.id) }
            base.ledgerPreferences.edit { preferences ->
                for (key in listOf(settingsKey, deliveriesKey)) previous[key]?.let { preferences[key] = it } ?: preferences.remove(key)
            }
            previousNotifications.forEach { manager.notify(it.tag, it.id, it.notification) }
            repository.close()
            check(sandbox.canonicalFile.parentFile == base.cacheDir.canonicalFile)
            sandbox.deleteRecursively()
        }
    }

    @Test fun notificationsReconcilePaidEditedCancelledAndRemovedSchedules() = runBlocking<Unit> {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val base = instrumentation.targetContext
        val sandbox = File(base.cacheDir, "reminder-test-${UUID.randomUUID()}").apply { check(mkdirs()) }
        var failNotifications = false
        val context = object : Application() {
            init { attachBaseContext(base) }
            override fun getSystemService(name: String): Any? {
                if (failNotifications && name == Context.NOTIFICATION_SERVICE) throw IllegalStateException("Synthetic notification failure")
                return super.getSystemService(name)
            }
            override fun getApplicationContext(): Context = this
            override fun getFilesDir() = File(sandbox, "files").apply { mkdirs() }
            override fun getDatabasePath(name: String) = File(sandbox, name)
            // Android 8 opens through Context instead of resolving getDatabasePath first.
            override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?): SQLiteDatabase =
                SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name), factory)
            override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?, errorHandler: DatabaseErrorHandler?): SQLiteDatabase =
                SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name).path, factory, errorHandler)
        }
        val settingsKey = stringPreferencesKey("settings")
        val previousSettings = base.ledgerPreferences.data.first()[settingsKey]
        val repository = LedgerRepository(context)
        val manager = base.getSystemService(NotificationManager::class.java)
        val previousNotifications = manager.activeNotifications.filter { it.notification.channelId == "local_instalments" }
        val remindersWereEnabled = JSONObject(previousSettings ?: "{}").optBoolean("reminders")
        val preferences = TestPreferences()
        val viewModels = ViewModelStore()
        lateinit var vm: LedgerViewModel
        suspend fun command(action: suspend () -> Unit) {
            // The reminders are brought up to date after the save is reported, so wait for the whole command.
            val running = withContext(Dispatchers.Main) { vm.command("Reminder mutation saved", action = action) }
            withTimeout(5_000) { running!!.join() }
            assertFalse(vm.state.value.saving)
            assertNull(vm.state.value.error)
            assertEquals("Reminder mutation saved", vm.state.value.message)
        }
        val prefix = "reminder-${UUID.randomUUID()}"
        fun posted() = manager.activeNotifications.filter { it.tag?.startsWith(prefix) == true }
        suspend fun awaitPosted(expected: Set<String>) {
            try { withTimeout(5_000) { while (posted().mapNotNull { it.tag }.toSet() != expected) delay(50) } }
            catch (failure: TimeoutCancellationException) {
                throw AssertionError("Expected notifications $expected; found ${posted().map { it.tag }}", failure)
            }
        }
        var stage = "setup"
        try {
            if (Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.grantRuntimePermission(base.packageName, Manifest.permission.POST_NOTIFICATIONS)
            base.ledgerPreferences.edit { it[settingsKey] = JSONObject(previousSettings ?: "{}").put("reminders", true).toString() }
            repository.saveProject(ProjectInfo("project", "Synthetic reminder house"))
            assertTrue("Reminder fixture must use its disposable database", File(sandbox, "ledger.db").isFile)
            withContext(Dispatchers.Main) {
                vm = LedgerViewModel(context, repository, SavedStateHandle(), preferences.store)
                viewModels.put("ledger", vm)
            }
            stage = "view model ready"
            withTimeout(5_000) { while (!vm.state.value.ready) delay(50) }
            val today = LocalDate.now().toString()
            for (suffix in listOf("paid", "edited", "removed", "cancelled")) repository.saveInstalment(InstalmentInput(
                id = "$prefix-$suffix", projectId = "project", title = "Milestone $suffix", amountPaise = 10_000,
                dueDate = today, remind = true))
            ReminderScheduler.notifyDue(context, repository)
            stage = "initial notifications posted"
            awaitPosted(setOf("$prefix-paid", "$prefix-edited", "$prefix-removed", "$prefix-cancelled"))
            assertEquals(4, posted().size)
            assertTrue(posted().all { it.notification.extras.getString(Notification.EXTRA_TITLE) == "Construction payment reminder" })
            assertTrue(posted().all { it.notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains(today) })
            ReminderScheduler.notifyDue(context, repository)
            assertEquals(4, posted().size)
            val cancelled = repository.instalments("project").first().single { it.id == "$prefix-cancelled" }
            stage = "cancel command complete"
            command { repository.cancelInstalment(cancelled.id, cancelled.revision) }
            awaitPosted(setOf("$prefix-paid", "$prefix-edited", "$prefix-removed"))
            stage = "new schedule command complete"
            command { repository.saveInstalment(InstalmentInput(id = "$prefix-new", projectId = "project",
                title = "New due plan", amountPaise = 100, dueDate = today, remind = true)) }
            assertFalse("A save must not issue a new reminder", posted().any { it.tag == "$prefix-new" })
            delay(1_200) // Android may drop rapid updates to an existing notification.
            stage = "partial payment command complete"
            command { repository.savePayment(PaymentInput(projectId = "project", amountPaise = 4_000, date = today, instalmentId = "$prefix-paid")) }
            assertEquals(6_000L, repository.instalments("project").first().single { it.id == "$prefix-paid" }.outstandingPaise)
            stage = "partial payment notification refreshed"
            try {
                withTimeout(5_000) { while (!posted().single { it.tag == "$prefix-paid" }.notification.extras
                    .getCharSequence(Notification.EXTRA_TEXT).toString().contains(Money.format(6_000))) delay(50) }
            } catch (failure: TimeoutCancellationException) {
                throw AssertionError("Partial-payment reminder text was ${posted().single { it.tag == "$prefix-paid" }.notification.extras
                    .getCharSequence(Notification.EXTRA_TEXT)}", failure)
            }
            stage = "full payment command complete"
            command { repository.savePayment(PaymentInput(projectId = "project", amountPaise = 6_000, date = today, instalmentId = "$prefix-paid")) }
            awaitPosted(setOf("$prefix-edited", "$prefix-removed"))
            assertFalse(posted().any { it.tag == "$prefix-paid" })
            val edited = repository.instalments("project").first().single { it.id == "$prefix-edited" }
            stage = "edited date command complete"
            command { repository.saveInstalment(InstalmentInput(edited.id, "project", edited.title, edited.amountPaise,
                LocalDate.now().plusDays(30).toString(), remind = true, revision = edited.revision)) }
            awaitPosted(setOf("$prefix-removed"))
            assertFalse(posted().any { it.tag == edited.id })
            val current = repository.instalments("project").first().single { it.id == edited.id }
            stage = "second cancellation command complete"
            command { repository.cancelInstalment(current.id, current.revision) }
            assertEquals(listOf("$prefix-removed"), posted().map { it.tag })
            val records = repository.exportRecords()
            for (table in listOf("reminders", "instalments")) {
                val rows = records.getJSONArray(table)
                for (index in rows.length() - 1 downTo 0) if (rows.getJSONObject(index).getString("id") == "$prefix-removed") rows.remove(index)
            }
            stage = "restore command complete"
            command { repository.replaceRecords(records) }
            awaitPosted(emptySet())
            assertTrue("Removed restored schedules must not leave a notification", posted().isEmpty())
            failNotifications = true
            stage = "notification failure command complete"
            command { repository.saveProject(ProjectInfo("committed", "Committed despite notification failure")) }
            assertTrue(repository.projects.first().any { it.id == "committed" })
            failNotifications = false
            ReminderScheduler.configure(base, true)
            ReminderScheduler.configure(base, true)
            val jobs = base.getSystemService(JobScheduler::class.java).allPendingJobs.filter { it.id == 451021 }
            assertEquals(1, jobs.size)
            assertTrue(jobs.single().isPersisted)
            assertEquals(24L * 60 * 60 * 1000, jobs.single().intervalMillis)
            ReminderScheduler.configure(base, false)
            assertNull(base.getSystemService(JobScheduler::class.java).getPendingJob(451021))
        } catch (failure: TimeoutCancellationException) {
            throw AssertionError("Reminder test timed out during $stage", failure)
        } finally {
            posted().forEach { manager.cancel(it.tag, it.id) }
            ReminderScheduler.configure(base, false)
            base.ledgerPreferences.edit { if (previousSettings == null) it.remove(settingsKey) else it[settingsKey] = previousSettings }
            withContext(Dispatchers.Main) { viewModels.clear() }
            preferences.close()
            ReminderScheduler.configure(base, JSONObject(previousSettings ?: "{}").optBoolean("reminders"))
            if (remindersWereEnabled) previousNotifications.forEach { manager.notify(it.tag, it.id, it.notification) }
            repository.close()
            check(sandbox.canonicalFile.parentFile == base.cacheDir.canonicalFile)
            sandbox.deleteRecursively()
        }
    }

    /** A throwaway ledger with [count] schedules due today and reminders on; preferences and notifications are put back. */
    private fun dueSchedules(count: Int, body: suspend CoroutineScope.(Context, LedgerRepository, () -> Set<String>) -> Unit) = runBlocking<Unit> {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val base = instrumentation.targetContext
        check(base.packageName.endsWith(".verification")) { "Use the disposable verification application" }
        val sandbox = File(base.cacheDir, "reminder-due-${UUID.randomUUID()}").apply { check(mkdirs()) }
        // An Application, because the ViewModel is handed one.
        val context = object : Application() {
            init { attachBaseContext(base) }
            override fun getApplicationContext(): Context = this
            override fun getFilesDir() = File(sandbox, "files").apply { mkdirs() }
            override fun getDatabasePath(name: String) = File(sandbox, name)
            override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?): SQLiteDatabase =
                SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name), factory)
            override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?, errorHandler: DatabaseErrorHandler?): SQLiteDatabase =
                SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name).path, factory, errorHandler)
        }
        val previous = base.ledgerPreferences.data.first()
        val manager = base.getSystemService(NotificationManager::class.java)
        fun posted() = manager.activeNotifications.filter {
            it.notification.channelId == "local_instalments" && (it.tag?.startsWith("due-") == true || it.tag == ReminderScheduler.OVERFLOW_TAG)
        }.mapNotNull { it.tag }.toSet()
        val repository = LedgerRepository(context)
        try {
            if (Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.grantRuntimePermission(base.packageName, Manifest.permission.POST_NOTIFICATIONS)
            manager.cancelAll()
            base.ledgerPreferences.edit {
                it[stringPreferencesKey("settings")] = JSONObject().put("reminders", true).toString()
                it.remove(stringPreferencesKey("reminder_deliveries"))
            }
            repository.saveProject(ProjectInfo("due-project", "Due fixture"))
            repeat(count) { index -> repository.saveInstalment(InstalmentInput(
                id = "due-%02d".format(index), projectId = "due-project", title = "Schedule $index",
                amountPaise = 5_000, dueDate = LocalDate.now().toString(), remind = true)) }
            body(context, repository, ::posted)
        } finally {
            manager.cancelAll()
            ReminderScheduler.configure(base, false)
            base.ledgerPreferences.edit { it.clear(); it.plusAssign(previous) }
            repository.close()
            check(sandbox.canonicalFile.parentFile == base.cacheDir.canonicalFile)
            sandbox.deleteRecursively()
        }
    }

    @Test fun aDismissedReminderStaysAwayAfterAnUnrelatedSaveWhilePromotionsStillPost() = dueSchedules(21) { context, repository, posted ->
        val manager = context.getSystemService(NotificationManager::class.java)
        ReminderScheduler.notifyDue(context, repository)
        withTimeout(10_000) { while (posted().size != 21) delay(50) }
        fun dismiss(tag: String) {
            manager.cancel(tag, 0)
            val deadline = System.currentTimeMillis() + 5_000
            while (tag in posted()) { check(System.currentTimeMillis() < deadline) { "$tag was not dismissed" }; Thread.sleep(50) }
        }
        suspend fun unrelatedSave(name: String) {
            repository.saveProject(ProjectInfo(name, "Unrelated save"))
            ReminderScheduler.refreshPosted(context, repository)
            delay(1_000)
        }
        dismiss("due-05")
        unrelatedSave("first")
        assertFalse("A save brought a dismissed reminder back", "due-05" in posted())
        assertEquals(20, posted().size)

        // A changed amount is news again.
        repository.savePayment(PaymentInput(projectId = "due-project", amountPaise = 1_000, date = LocalDate.now().toString(), instalmentId = "due-05"))
        ReminderScheduler.refreshPosted(context, repository)
        withTimeout(10_000) { while ("due-05" !in posted()) delay(50) }

        // A slot opening still posts the schedule the summary was covering, and nothing that was dismissed.
        dismiss("due-06")
        repository.savePayment(PaymentInput(projectId = "due-project", amountPaise = 5_000, date = LocalDate.now().toString(), instalmentId = "due-00"))
        ReminderScheduler.refreshPosted(context, repository)
        withTimeout(10_000) { while ("due-20" !in posted()) delay(50) }
        delay(1_000)
        assertFalse("A promotion brought a dismissed reminder back", "due-06" in posted())
    }

    @Test fun aDismissedReminderPushedIntoTheSummaryStaysAwayWhenItsSlotReturns() = dueSchedules(20) { context, repository, posted ->
        val manager = context.getSystemService(NotificationManager::class.java)
        suspend fun awaitPosted(expected: (Set<String>) -> Boolean) = withTimeout(10_000) { while (!expected(posted())) delay(50) }
        val today = LocalDate.now().toString()
        ReminderScheduler.notifyDue(context, repository)
        awaitPosted { it.size == 20 }
        manager.cancel("due-19", 0)
        awaitPosted { "due-19" !in it }
        // Two that sort early take the slots of due-18, which is still showing, and of the dismissed due-19.
        val early = listOf("due-00a", "due-00b")
        early.forEach { repository.saveInstalment(InstalmentInput(id = it, projectId = "due-project", title = "Early $it",
            amountPaise = 5_000, dueDate = today, remind = true)) }
        ReminderScheduler.notifyDue(context, repository)
        awaitPosted { ReminderScheduler.OVERFLOW_TAG in it && "due-18" !in it && it.containsAll(early) }
        early.forEach { repository.savePayment(PaymentInput(projectId = "due-project", amountPaise = 5_000, date = today, instalmentId = it)) }
        ReminderScheduler.refreshPosted(context, repository)
        awaitPosted { "due-18" in it }
        delay(1_000)
        assertFalse("A returning slot brought a dismissed reminder back", "due-19" in posted())
    }

    @Test fun aSaveIsReportedBeforeTheRemindersItChangesAreSentAgain() = dueSchedules(6) { context, repository, posted ->
        val viewModels = ViewModelStore()
        lateinit var vm: LedgerViewModel
        withContext(Dispatchers.Main) {
            vm = LedgerViewModel(context, repository, SavedStateHandle(), context.ledgerPreferences)
            viewModels.put("ledger", vm)
        }
        try {
            withTimeout(5_000) { while (!vm.state.value.ready) delay(50) }
            ReminderScheduler.notifyDue(context, repository)
            withTimeout(10_000) { while (posted().size != 6) delay(50) }
            // The project's name is in all six, and they are paced 300 ms apart.
            val renaming = withContext(Dispatchers.Main) { vm.command("Renamed") { repository.saveProject(ProjectInfo("due-project", "Renamed fixture")) } }!!
            withTimeout(5_000) { vm.state.first { !it.saving } }
            assertTrue("The app waited for the reminders", renaming.isActive)
            assertEquals("Renamed", vm.state.value.message)
            withTimeout(10_000) { renaming.join() }
            fun texts() = context.getSystemService(NotificationManager::class.java).activeNotifications.filter { it.tag?.startsWith("due-") == true }
                .map { it.notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString() }
            withTimeout(5_000) { while (!texts().all { it.startsWith("Renamed fixture") }) delay(50) }
        } finally {
            withContext(Dispatchers.Main) { viewModels.clear() }
        }
    }

    @Test fun turningRemindersOffDuringABurstLeavesNothingPosted() = dueSchedules(51) { context, repository, posted ->
        val viewModels = ViewModelStore()
        lateinit var vm: LedgerViewModel
        withContext(Dispatchers.Main) {
            vm = LedgerViewModel(context, repository, SavedStateHandle(), context.ledgerPreferences)
            viewModels.put("ledger", vm)
        }
        val recreated = ViewModelStore()
        val jobs = context.getSystemService(JobScheduler::class.java)
        try {
            withTimeout(5_000) { while (!vm.state.value.ready) delay(50) }
            ReminderScheduler.configure(context, true)
            assertNotNull("Reminders on must leave the daily job", jobs.getPendingJob(451021))
            val sending = launch(Dispatchers.IO) { ReminderScheduler.notifyDue(context, repository) }
            // The 21 submissions are paced 300 ms apart, so most are still to come.
            withTimeout(10_000) { while (posted().isEmpty()) delay(20) }
            assertTrue(sending.isActive)
            withContext(Dispatchers.Main) { vm.applyReminderPermissionResult(false) }
            sending.join()
            withTimeout(5_000) { while (posted().isNotEmpty()) delay(50) }
            delay(1_000)
            assertEquals(emptySet<String>(), posted())
            withTimeout(5_000) { while (vm.state.value.reminders) delay(50) }
            assertNull("Turning reminders off must remove the daily job", jobs.getPendingJob(451021))

            // A recreated Activity builds a new ViewModel and reconciles it with what was saved.
            withContext(Dispatchers.Main) { viewModels.clear() }
            lateinit var again: LedgerViewModel
            withContext(Dispatchers.Main) {
                again = LedgerViewModel(context, repository, SavedStateHandle(), context.ledgerPreferences)
                recreated.put("ledger", again)
            }
            withTimeout(5_000) { while (!again.state.value.ready) delay(50) }
            assertFalse("Nothing may turn reminders back on", again.reconcileReminders())
            assertFalse(again.state.value.reminders)
            assertFalse(JSONObject(context.ledgerPreferences.data.first()[stringPreferencesKey("settings")] ?: "{}").optBoolean("reminders"))
            assertNull(jobs.getPendingJob(451021))
            ReminderScheduler.notifyDue(context, repository)
            ReminderScheduler.refreshPosted(context, repository)
            delay(1_000)
            assertEquals("Nothing is delivered after the switch is off", emptySet<String>(), posted())
        } finally {
            withContext(Dispatchers.Main) { viewModels.clear(); recreated.clear() }
        }
    }

    @Test fun switchingRemindersOffAndOnTheSameDaySendsAgainWhatTheAppTookAway() = dueSchedules(2) { context, repository, posted ->
        val settings = stringPreferencesKey("settings")
        suspend fun switchTo(on: Boolean) = context.ledgerPreferences.edit { it[settings] = JSONObject().put("reminders", on).toString() }
        ReminderScheduler.notifyDue(context, repository)
        withTimeout(10_000) { while (posted().size != 2) delay(50) }
        context.getSystemService(NotificationManager::class.java).cancel("due-01", 0)
        withTimeout(5_000) { while ("due-01" in posted()) delay(50) }
        switchTo(false)
        ReminderScheduler.setEnabled(context, false)
        withTimeout(5_000) { while (posted().isNotEmpty()) delay(50) }
        switchTo(true)
        ReminderScheduler.notifyDue(context, repository)
        withTimeout(10_000) { while ("due-00" !in posted()) delay(50) }
        delay(1_000)
        assertEquals("One the owner dismissed stays away for the day", setOf("due-00"), posted())
    }

    @Test fun remindersAreNotCalledAllowedWhenOnlyTheirKindIsSwitchedOff() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val manager = context.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        // An app cannot switch its own channel back on, so a throwaway one stands for the reminders'.
        val channel = "switched-off-${UUID.randomUUID()}"
        try {
            assertTrue(ReminderScheduler.allowedByAndroid(context, channel))
            manager.createNotificationChannel(android.app.NotificationChannel(channel, "Switched off", NotificationManager.IMPORTANCE_NONE))
            assertTrue(manager.areNotificationsEnabled())
            assertFalse(ReminderScheduler.allowedByAndroid(context, channel))
        } finally { manager.deleteNotificationChannel(channel) }
    }

    @Test fun aNewEarlierScheduleLeavesTheTwentiethAlertShowing() = dueSchedules(20) { context, repository, posted ->
        ReminderScheduler.notifyDue(context, repository)
        withTimeout(10_000) { while (posted().size != 20) delay(50) }
        val before = posted()
        repository.saveInstalment(InstalmentInput(id = "due-00a", projectId = "due-project", title = "New early plan",
            amountPaise = 5_000, dueDate = LocalDate.now().toString(), remind = true))
        ReminderScheduler.refreshPosted(context, repository)
        delay(1_000)
        assertEquals("A save must not move an alert into a summary or post the new schedule", before, posted())
        // The daily run is what makes room for it.
        ReminderScheduler.notifyDue(context, repository)
        withTimeout(10_000) { while ("due-00a" !in posted() || "due-19" in posted() || ReminderScheduler.OVERFLOW_TAG !in posted()) delay(50) }
    }

    @Test fun aNewScheduleIsNotPromotedFromAnActiveSummary() = dueSchedules(21) { context, repository, posted ->
        val today = LocalDate.now().toString()
        ReminderScheduler.notifyDue(context, repository)
        withTimeout(10_000) { while (posted().size != 21) delay(50) }
        val before = posted()
        repository.saveInstalment(InstalmentInput(id = "due-00a", projectId = "due-project", title = "New early plan",
            amountPaise = 5_000, dueDate = today, remind = true))
        ReminderScheduler.refreshPosted(context, repository)
        delay(1_000)
        assertEquals("A save must not post the new schedule", before, posted())
        // A slot that opens goes to the schedule the summary covered, not to the new one.
        repository.savePayment(PaymentInput(projectId = "due-project", amountPaise = 5_000, date = today, instalmentId = "due-00"))
        ReminderScheduler.refreshPosted(context, repository)
        withTimeout(10_000) { while ("due-20" !in posted() || "due-00" in posted()) delay(50) }
        delay(1_000)
        assertFalse("The new schedule took the promotion", "due-00a" in posted())
        ReminderScheduler.notifyDue(context, repository)
        withTimeout(10_000) { while ("due-00a" !in posted()) delay(50) }
    }

    @Test fun aSummaryThatRecordedNoMembersIsLeftAloneByARefresh() = dueSchedules(21) { context, repository, posted ->
        val manager = context.getSystemService(NotificationManager::class.java)
        val today = LocalDate.now().toString()
        fun summaryText() = manager.activeNotifications.singleOrNull { it.tag == ReminderScheduler.OVERFLOW_TAG }
            ?.notification?.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()
        ReminderScheduler.notifyDue(context, repository)
        withTimeout(10_000) { while (posted().size != 21) delay(50) }
        // As an older build left it: showing, with nothing about which schedules it covers.
        delay(500)
        val summary = manager.activeNotifications.single { it.tag == ReminderScheduler.OVERFLOW_TAG }
        manager.notify(summary.tag, summary.id, Notification.Builder(context, summary.notification.channelId)
            .setSmallIcon(R.drawable.ic_stat_ledger).setContentText("Older summary").setOnlyAlertOnce(true).build())
        withTimeout(10_000) { while (summaryText() != "Older summary") delay(50) }
        val before = posted()
        repository.saveInstalment(InstalmentInput(id = "due-00a", projectId = "due-project", title = "New early plan",
            amountPaise = 5_000, dueDate = today, remind = true))
        ReminderScheduler.refreshPosted(context, repository)
        delay(1_000)
        assertEquals("A save posted the new schedule", before, posted())
        assertEquals("A save replaced a summary it could not read", "Older summary", summaryText())
        // The daily run now has two schedules for the summary, so it writes it afresh.
        ReminderScheduler.notifyDue(context, repository)
        withTimeout(10_000) { while ("due-00a" !in posted() || summaryText() == "Older summary") delay(50) }
    }

    @Test fun aDismissedReminderIsDeliveredAgainTheNextDay() = dueSchedules(21) { context, repository, posted ->
        val manager = context.getSystemService(NotificationManager::class.java)
        val deliveries = stringPreferencesKey("reminder_deliveries")
        ReminderScheduler.notifyDue(context, repository)
        withTimeout(10_000) { while (posted().size != 21) delay(50) }
        manager.cancel("due-05", 0)
        withTimeout(5_000) { while ("due-05" in posted()) delay(50) }
        // The same day, neither a run nor a refresh brings it back.
        ReminderScheduler.notifyDue(context, repository)
        ReminderScheduler.refreshPosted(context, repository)
        delay(1_000)
        assertFalse("A dismissed reminder returned the same day", "due-05" in posted())
        // Delivery history belongs to one date; on the next one it is news again.
        context.ledgerPreferences.edit {
            it[deliveries] = JSONObject(it[deliveries]!!).put("date", LocalDate.now().minusDays(1).toString()).toString()
        }
        ReminderScheduler.notifyDue(context, repository)
        withTimeout(10_000) { while ("due-05" !in posted()) delay(50) }
        assertEquals(21, posted().size)
    }
}
