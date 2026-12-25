package com.constructioncost.nativeapp.ui

import android.app.Application
import android.content.Context
import android.util.Log
import com.constructioncost.nativeapp.LedgerWidget
import com.constructioncost.nativeapp.ReminderScheduler
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.constructioncost.nativeapp.data.repository.LedgerRepository
import com.constructioncost.nativeapp.data.local.LedgerRecoveryState
import com.constructioncost.nativeapp.data.local.LedgerRecoveryStateStore
import com.constructioncost.nativeapp.domain.*
import com.constructioncost.nativeapp.platform.LegacyImportMapper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

internal val Context.ledgerPreferences by preferencesDataStore("ledger_ui")

data class EntryDraft(val fields: Map<String, String> = emptyMap()) {
    fun get(key: String, fallback: String = "") = fields[key] ?: fallback
    fun with(key: String, value: String) = copy(fields = fields + (key to value))
    val kind get() = get("kind", "Direct cost")
    val id get() = get("id")
    val projectId get() = get("projectId")
    val date get() = get("date", LocalDate.now().toString())
    val hasContent get() = fields.any { (key, value) -> when (key) {
        // A blank draft kept after a save still has that day's date: a date alone is nothing typed.
        "id", "key", "projectId", "kind", "date" -> false
        "mode" -> value != "DIRECT_AMOUNT"
        else -> value.isNotBlank()
    } }
    fun json(): String = JSONObject(fields).toString()

    companion object {
        fun fresh(projectId: String, kind: String = "Direct cost") = EntryDraft(mapOf(
            "id" to newId(), "key" to newId(), "projectId" to projectId, "kind" to kind,
            "date" to LocalDate.now().toString(), "mode" to "DIRECT_AMOUNT"
        ))
        fun read(text: String): EntryDraft {
            val json = JSONObject(text)
            return EntryDraft(json.keys().asSequence().associateWith { json.getString(it) })
        }
    }
}

data class LedgerUiState(
    val ready: Boolean = false, val projectId: String = "", val draft: EntryDraft = EntryDraft(),
    val saving: Boolean = false, val error: String? = null, val actionError: String? = null,
    val pendingDraftReplacement: Boolean = false, val message: String? = null,
    val reminders: Boolean = false, val showArchived: Boolean = false, val recoveryRequired: Boolean = false,
    val recoveryState: LedgerRecoveryState? = null, val projects: List<ProjectInfo> = emptyList()
) {
    val hasActiveProject get() = ready && !recoveryRequired && projects.any { it.id == projectId && !it.archived }
}

internal const val CREATE_PROJECT_MESSAGE = "Create a project before using BuildLedger"

/** Constraint conflicts and integer overflow are rejected saves that keep the inputs; any other SQLite failure may mean an unsafe ledger and routes to recovery. */
internal fun isStorageFailure(error: Throwable) = error is android.database.sqlite.SQLiteException &&
    error !is android.database.sqlite.SQLiteConstraintException && !error.message.orEmpty().contains("integer overflow", true)

internal fun userMessage(error: Throwable): String = when {
    error is android.database.sqlite.SQLiteConstraintException -> "This change conflicts with an existing record. Nothing was saved; your inputs are retained."
    error is android.database.sqlite.SQLiteException && error.message.orEmpty().contains("integer overflow", true) ->
        "The total is too large to record. Nothing was saved; your inputs are retained."
    else -> error.message ?: "Save failed. Your inputs are retained."
}

/** Repository writes are the only authority; an unsuccessful save never clears the durable draft. */
class LedgerViewModel(
    context: Context,
    val repository: LedgerRepository,
    private val savedState: SavedStateHandle,
    private val preferenceStore: DataStore<Preferences> = context.applicationContext.ledgerPreferences
) : ViewModel() {
    private val context: Application = context.applicationContext as Application
    private val mutable = MutableStateFlow(LedgerUiState())
    val state: StateFlow<LedgerUiState> = mutable.asStateFlow()
    private val writes = Mutex()
    private val draftKey = stringPreferencesKey("entry_draft")
    private val projectKey = stringPreferencesKey("project")
    private val settingsKey = stringPreferencesKey("settings")
    private var initialization: Job? = null
    private var unreadableDraft = false
    private var unreadableSettings = false
    private var pendingReplacement: (() -> Unit)? = null

    init { initialize() }

    fun retryInitialization() {
        val recovery = LedgerRecoveryStateStore(context)
        if (recovery.isRecoveryRequired() && !recovery.clearForSafeOpenRetry()) {
            mutable.value = mutable.value.copy(error = "Select a verified backup to continue recovery.")
            return
        }
        val current = mutable.value
        if (current.projectId.isNotBlank()) savedState["project"] = current.projectId
        if (!unreadableDraft && current.draft.id.isNotBlank()) savedState["draft"] = current.draft.json()
        initialization?.cancel()
        mutable.value = current.copy(ready = false, recoveryRequired = false, error = null)
        initialize()
    }

    private fun initialize() {
        initialization = viewModelScope.launch {
            try {
                val projects = repository.projects.first()
                var preferenceError: String? = null
                val preferences = try { preferenceStore.data.first() }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) {
                    preferenceError = "Preferences are unavailable. Your ledger remains available; draft and display settings may not be saved. ${failure.message.orEmpty()}"
                    null
                }
                val selected = try { savedState.get<String>("project") ?: preferences?.get(projectKey) }
                catch (failure: Exception) { preferenceError = "Saved project selection could not be read. The original preferences were retained."; null }
                val projectId = projects.firstOrNull { it.id == selected && !it.archived }?.id
                    ?: projects.firstOrNull { !it.archived }?.id.orEmpty()
                unreadableDraft = false
                unreadableSettings = false
                val draft = try {
                    val draftText = savedState.get<String>("draft") ?: preferences?.get(draftKey)
                    draftText?.let { EntryDraft.read(it) }?.takeIf { it.projectId == projectId || it.hasContent } ?: EntryDraft.fresh(projectId)
                }
                catch (failure: Exception) {
                    unreadableDraft = true
                    preferenceError = "The saved entry draft could not be read. The original preferences were retained."
                    EntryDraft.fresh(projectId)
                }
                val settings = try { JSONObject(preferences?.get(settingsKey) ?: JSONObject()
                    .put("reminders", mutable.value.reminders).put("showArchived", mutable.value.showArchived).toString()).also { settings ->
                        for (key in listOf("reminders", "showArchived")) require(!settings.has(key) || settings.get(key) is Boolean) { "Invalid saved setting" }
                    } }
                catch (failure: Exception) {
                    unreadableSettings = true
                    preferenceError = "Saved display settings could not be read. Defaults are shown; the original preferences were retained."
                    JSONObject()
                }
                mutable.value = LedgerUiState(true, projectId, draft,
                    error = preferenceError, reminders = settings.optBoolean("reminders"), showArchived = settings.optBoolean("showArchived"),
                    recoveryState = if (preferenceError == null) LedgerRecoveryState.HEALTHY_EXISTING_DATABASE else LedgerRecoveryState.PREFERENCES_UNAVAILABLE,
                    projects = projects)
                if (projectId.isBlank() && preferences != null) persistPreference("Empty project selection could not be saved.") {
                    preferenceStore.edit { it.remove(projectKey); if (!unreadableDraft) it[draftKey] = draft.json() }
                }
                repository.projects.collect { available ->
                    mutable.value = mutable.value.copy(projects = available)
                    val selectedId = mutable.value.projectId
                    if (available.isEmpty()) {
                        if (selectedId.isNotBlank()) {
                            val retained = mutable.value.draft.takeIf { it.hasContent } ?: EntryDraft.fresh("")
                            mutable.value = mutable.value.copy(projectId = "", draft = retained)
                            savedState["project"] = ""
                            savedState["draft"] = retained.json()
                            persistPreference("Empty project selection could not be saved.") {
                                preferenceStore.edit { it.remove(projectKey); if (!unreadableDraft) it[draftKey] = retained.json() }
                            }
                        }
                        return@collect
                    }
                    if (available.any { it.id == selectedId && !it.archived }) return@collect
                    val next = available.firstOrNull { !it.archived }?.id.orEmpty()
                    if (next == selectedId) return@collect
                    if (next.isBlank()) {
                        val retained = mutable.value.draft.takeIf { it.hasContent } ?: EntryDraft.fresh("")
                        mutable.value = mutable.value.copy(projectId = "", draft = retained)
                        savedState["project"] = ""
                        savedState["draft"] = retained.json()
                        persistPreference("Empty project selection could not be saved.") {
                            preferenceStore.edit { it.remove(projectKey); if (!unreadableDraft) it[draftKey] = retained.json() }
                        }
                        return@collect
                    }
                    val retained = mutable.value.draft.takeIf { it.hasContent } ?: EntryDraft.fresh(next, mutable.value.draft.kind)
                    mutable.value = mutable.value.copy(projectId = next, draft = retained)
                    savedState["project"] = next
                    savedState["draft"] = retained.json()
                    persistPreference("Project selection changed on screen but could not be saved.") {
                        preferenceStore.edit { it[projectKey] = next; it[draftKey] = retained.json() }
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (error: Exception) {
                storageFailure(error)
            }
        }
    }

    internal fun storageFailure(error: Throwable) {
        if (error !is Exception || error is CancellationException) throw error
        val recovery = LedgerRecoveryStateStore(context)
        if (!recovery.isRecoveryRequired()) recovery.markRecoveryRequired(LedgerRecoveryState.DATABASE_OPEN_FAILURE,
            error.message ?: "The local database could not be read.")
        mutable.value = mutable.value.copy(ready = true, projectId = "", recoveryRequired = true,
            recoveryState = recovery.state(),
            error = "Your saved ledger could not be safely read. Select a verified backup or retry. ${error.message.orEmpty()}")
    }

    /** The payment form's tab as last switched, with its draft's id. Screen state only: never part of the saved draft. */
    var payTab: Pair<String, String>?
        get() = savedState["payTab"]
        set(value) { savedState["payTab"] = value }

    fun field(key: String, value: String) {
        if (mutable.value.saving) return
        var draft = mutable.value.draft.with(key, value)
        // A pick, "Not set" included, changes that dimension only; the saved split of the others stays.
        if (key == "COST" || key == "WORK" || key == "PLACE") draft = withoutImported(draft.with("changed$key", "true"), key)
        mutable.value = mutable.value.copy(draft = draft, actionError = null, message = null)
        savedState["draft"] = draft.json()
        viewModelScope.launch { persistDraft(draft) }
    }

    /** A pick for the whole bill takes the place of the categories the web evidence put on its open lines; one set on a line stays. */
    private fun withoutImported(draft: EntryDraft, dimension: String): EntryDraft {
        if (draft.get("importedClasses").isBlank() || draft.get("invoiceLines").isBlank()) return draft
        val imported = JSONObject(draft.get("importedClasses"))
        val lines = readLines(draft.get("invoiceLines")).map { line ->
            val web = imported.optJSONObject(line.id)?.optString(dimension).orEmpty()
            if (web.isNotBlank() && runCatching { lineClasses(line)[dimension] }.getOrNull() == web) withoutClasses(line, listOf(dimension)) else line
        }
        return draft.with("invoiceLines", JSONArray(lines.map(::lineJson)).toString())
    }

    private suspend fun persistDraft(draft: EntryDraft) = writes.withLock {
        // A queued keystroke must never overwrite a newer draft or the cleared successful submission.
        if (mutable.value.draft == draft && persistPreference("This draft is still visible but was not saved to this device. Retry saving it.") {
            preferenceStore.edit { it[draftKey] = draft.json() }
        }) unreadableDraft = false
    }

    private suspend fun persistPreference(failureMessage: String, action: suspend () -> Unit): Boolean {
        try { action(); return true }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { mutable.value = mutable.value.copy(recoveryState = LedgerRecoveryState.PREFERENCES_UNAVAILABLE,
            error = "$failureMessage ${failure.message.orEmpty()}", message = null); return false }
    }

    fun retryPreferences() {
        viewModelScope.launch {
            writes.withLock {
                val current = mutable.value
                try {
                    preferenceStore.edit {
                        it[projectKey] = current.projectId
                        if (!unreadableDraft) it[draftKey] = current.draft.json()
                        if (!unreadableSettings) it[settingsKey] = JSONObject().put("reminders", current.reminders)
                            .put("showArchived", current.showArchived).toString()
                    }
                    if (!unreadableDraft && !unreadableSettings && mutable.value == current) {
                        mutable.value = current.copy(recoveryState = LedgerRecoveryState.HEALTHY_EXISTING_DATABASE, error = null)
                    }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) {
                    mutable.value = mutable.value.copy(recoveryState = LedgerRecoveryState.PREFERENCES_UNAVAILABLE,
                        error = "Draft and settings remain visible but were not saved. ${failure.message.orEmpty()}")
                }
            }
        }
    }

    fun selectProject(id: String) {
        if (!mutable.value.ready || mutable.value.recoveryRequired || mutable.value.projects.none { it.id == id && !it.archived }) {
            showError(CREATE_PROJECT_MESSAGE)
            return
        }
        cancelDraftReplacement()
        mutable.value = mutable.value.copy(projectId = id)
        savedState["project"] = id
        viewModelScope.launch { persistPreference("Project selection is visible for this session but was not saved. Change it again to retry.") {
            preferenceStore.edit { it[projectKey] = id }
        } }
        if (!mutable.value.draft.hasContent) resetDraft()
    }

    fun resetDraft(kind: String = mutable.value.draft.kind) {
        if (mutable.value.saving) return
        val draft = EntryDraft.fresh(mutable.value.projectId, kind)
        mutable.value = mutable.value.copy(draft = draft, actionError = null)
        savedState["draft"] = draft.json()
        viewModelScope.launch { persistDraft(draft) }
    }

    fun reassignDraftToCurrentProject() {
        if (mutable.value.saving || !mutable.value.hasActiveProject) return
        val draft = movedDraftToProject(mutable.value.draft, mutable.value.projectId)
        mutable.value = mutable.value.copy(draft = draft, error = null, message = "Draft moved to the current project. Review its links and schedule before saving.")
        savedState["draft"] = draft.json()
        viewModelScope.launch { persistDraft(draft) }
    }

    private fun movedDraftToProject(current: EntryDraft, projectId: String): EntryDraft {
        val fields = current.fields.toMutableMap()
        fields["id"] = newId(); fields["key"] = newId(); fields["projectId"] = projectId
        listOf("revision", "vendor", "WORK", "COST", "PLACE", "originalClasses", "classesChanged", "attachments", "originalAttachments",
            "commitment", "instalment", "expense", "lineId", "originalAmount", "originalShares", "originalBases", "originalSchedules", "schedules",
            "importedClasses", "cancelledPaid")
            .forEach(fields::remove)
        // The old project's categories go from the lines as they do from the bill.
        if (current.get("originalLines").isNotBlank()) {
            fields["invoiceLines"] = JSONArray(readLines(current.get("originalLines")).mapIndexed { index, line -> lineJson(withoutClasses(line).copy(id = lineId(index + 1))) }).toString()
            fields["mode"] = "DIRECT_AMOUNT"
        } else if (current.get("invoiceLines").isNotBlank()) {
            fields["invoiceLines"] = JSONArray(readLines(current.get("invoiceLines")).mapIndexed { index, line -> lineJson(withoutClasses(line).copy(id = lineId(index + 1))) }).toString()
        }
        fields.remove("originalLines")
        return EntryDraft(fields)
    }

    fun settings(reminders: Boolean = mutable.value.reminders, showArchived: Boolean = mutable.value.showArchived) {
        val changedReminders = reminders != mutable.value.reminders
        val changedArchived = showArchived != mutable.value.showArchived
        val repairUnreadable = unreadableSettings
        mutable.value = mutable.value.copy(reminders = reminders, showArchived = showArchived)
        viewModelScope.launch { if (persistPreference("Settings are visible for this session but were not saved. Change them again to retry.") {
            preferenceStore.edit {
                val saved = if (repairUnreadable) JSONObject() else JSONObject(it[settingsKey] ?: "{}")
                if (changedReminders) saved.put("reminders", reminders)
                if (changedArchived) saved.put("showArchived", showArchived)
                if (repairUnreadable || (!changedReminders && !changedArchived))
                    saved.put("reminders", reminders).put("showArchived", showArchived)
                it[settingsKey] = saved.toString()
            }
        }) unreadableSettings = false }
    }

    /** Kept apart from the "settings" JSON, so backups are unchanged. Hidden unless it can be read as on. */
    val widgetAmounts = preferenceStore.data.map { it[LedgerWidget.AMOUNTS] == true }.catch { emit(false) }

    fun setWidgetAmounts(on: Boolean) {
        viewModelScope.launch { if (persistPreference("The widget setting was not saved. Change it again to retry.") {
            preferenceStore.edit { it[LedgerWidget.AMOUNTS] = on }
        }) LedgerWidget.refresh(context) }
    }

    /** The ViewModel survives Activity recreation while a permission result is waiting for DataStore. */
    internal fun applyReminderPermissionResult(enabled: Boolean) {
        viewModelScope.launch {
            writes.withLock {
                val actual = enabled && ReminderScheduler.permissionGranted(context)
                if (!persistPreference("Reminder setting was not saved. Try again in Settings.") {
                    preferenceStore.edit { preferences ->
                        preferences[settingsKey] = (if (unreadableSettings) JSONObject().put("showArchived", mutable.value.showArchived)
                            else JSONObject(preferences[settingsKey] ?: "{}"))
                            .put("reminders", actual).toString()
                    }
                }) return@withLock
                try { ReminderScheduler.setEnabled(context, actual) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) {
                    mutable.value = mutable.value.copy(actionError = "Local reminders could not be scheduled. Try again in Settings.")
                }
                state.first { it.ready || it.recoveryRequired }
                if (!mutable.value.recoveryRequired) reflectReminders(actual)
                unreadableSettings = false
            }
        }
    }

    /** Read after queued reminder writes, so a recreated Activity cannot restore a stale switch. */
    internal suspend fun reconcileReminders(): Boolean {
        state.first { it.ready || it.recoveryRequired }
        if (mutable.value.recoveryRequired) { ReminderScheduler.setEnabled(context, false); return false }
        return writes.withLock {
            val preferences = preferenceStore.data.first()
            val saved = JSONObject(preferences[settingsKey] ?: "{}").optBoolean("reminders")
            val actual = saved && ReminderScheduler.permissionGranted(context)
            if (saved && !actual) preferenceStore.edit { current ->
                current[settingsKey] = JSONObject(current[settingsKey] ?: "{}").put("reminders", false).toString()
            }
            ReminderScheduler.setEnabled(context, actual)
            reflectReminders(actual)
            saved && !actual
        }
    }

    private fun reflectReminders(enabled: Boolean) { mutable.value = mutable.value.copy(reminders = enabled) }

    fun dismissMessage() { mutable.value = mutable.value.copy(message = null) }
    fun dismissActionError() { mutable.value = mutable.value.copy(actionError = null) }
    fun showError(message: String) { mutable.value = mutable.value.copy(actionError = message) }

    fun requestDraftReplacement(resume: Boolean = false, replace: () -> Unit) {
        if (mutable.value.saving) return
        if (!mutable.value.hasActiveProject) { showError(CREATE_PROJECT_MESSAGE); return }
        if (mutable.value.draft.hasContent && !resume) {
            pendingReplacement = replace
            mutable.value = mutable.value.copy(pendingDraftReplacement = true)
        } else replace()
    }

    fun cancelDraftReplacement() {
        pendingReplacement = null
        mutable.value = mutable.value.copy(pendingDraftReplacement = false)
    }

    fun confirmDraftReplacement() {
        val replace = pendingReplacement ?: return
        cancelDraftReplacement()
        replace()
    }

    fun openNewEntry(kind: String, date: String? = null, then: () -> Unit) {
        if (!mutable.value.hasActiveProject) { showError(CREATE_PROJECT_MESSAGE); return }
        val draft = mutable.value.draft
        val blank = !draft.hasContent
        val compatible = draft.kind == kind && draft.get("revision").isBlank() && (!blank || draft.projectId == mutable.value.projectId)
        requestDraftReplacement(compatible && (date == null || date == draft.date)) {
            if (!compatible || blank || date != null && date != draft.date) {
                val fresh = if (compatible && blank) draft else EntryDraft.fresh(mutable.value.projectId, kind)
                loadDraft(fresh.with("date", date ?: LocalDate.now().toString()).fields, then)
            } else then()
        }
    }

    /**
     * Runs one change. Once [action] returns the change is recorded, so nothing after that may report it as failed or hold the app up:
     * [onSuccess] can belong to a screen that is gone by then (the phone was turned), and the reminders can take seconds.
     */
    fun command(success: String, onSuccess: () -> Unit = {}, action: suspend () -> Unit): Job? {
        if (mutable.value.saving) return null
        mutable.value = mutable.value.copy(saving = true, actionError = null, message = null)
        return viewModelScope.launch {
            try {
                action()
            } catch (error: CancellationException) { throw error
            } catch (error: Exception) {
                if (isStorageFailure(error)) storageFailure(error)
                mutable.value = if (mutable.value.recoveryRequired) mutable.value.copy(saving = false)
                    else mutable.value.copy(saving = false, actionError = userMessage(error))
                return@launch
            }
            mutable.value = mutable.value.copy(saving = false, message = success)
            try { onSuccess() }
            catch (failure: Exception) { Log.w("LedgerViewModel", "The screen did not follow a finished change: ${failure.javaClass.simpleName}") }
            LedgerWidget.refresh(context)
            ReminderScheduler.refreshPosted(context, repository)
        }
    }

    /** Whether the kept draft edits this record as it is saved now. An edit of an earlier [revision] can no longer be saved, so it is not resumed. */
    private fun resumesEdit(id: String, revision: Long, isKind: (String) -> Boolean) = mutable.value.draft.let {
        it.id == id && it.get("revision") == revision.toString() && isKind(it.kind)
    }

    fun editExpense(id: String, revision: Long, then: () -> Unit) {
        val resume = resumesEdit(id, revision) { it !in payKinds }
        requestDraftReplacement(resume) {
        if (resume) { then(); return@requestDraftReplacement }
        command("Bill loaded for editing", then) {
            val expense = repository.expense(id) ?: error("Expense no longer exists.")
            val draft = draftForExpense(expense, importedClasses(expense))
            mutable.value = mutable.value.copy(draft = draft)
            savedState["draft"] = draft.json()
            persistDraft(draft)
        }
        }
    }

    /** What the web evidence of an imported bill says of each line's categories. Evidence that cannot be read never stops the edit. */
    private suspend fun importedClasses(expense: ExpenseInput): Map<String, Map<String, String>> {
        val lines = expense.lines.filter { it.id.startsWith("${expense.id}:line:") }
        val bill = (if (lines.size > 1) repository.importEvidence(expense.id) else null) ?: return emptyMap()
        val settings = repository.importEvidence("legacy:settings")
        return withContext(Dispatchers.IO) {
            runCatching { lines.map { it.id }.zip(LegacyImportMapper(context).lineClasses(bill, settings, lines.map { JSONObject(it.legacyJson) })).toMap() }
                .getOrDefault(emptyMap())
        }
    }

    fun editInstalment(row: InstalmentRow, then: () -> Unit) {
        val resume = resumesEdit(row.id, row.revision) { it == "Plan" }
        requestDraftReplacement(resume) {
        if (resume) { then(); return@requestDraftReplacement }
        command("Schedule loaded for editing", then) {
            val selected = repository.plannedClassifications("INSTALMENT", row.id)
            val nodes = repository.classifications(row.projectId).first()
            val draft = EntryDraft(mapOf(
                "id" to row.id, "key" to newId(), "projectId" to row.projectId, "kind" to "Plan",
                "description" to row.title, "amount" to filledAmount(row.amountPaise), "date" to row.dueDate,
                "vendor" to row.vendorId.orEmpty(), "commitment" to row.commitmentId.orEmpty(),
                "remind" to row.remind.toString(), "revision" to row.revision.toString(),
                "reminderDays" to row.reminderDays.toString(), "note" to row.note
            ) + plannedFields(selected, nodes))
            mutable.value = mutable.value.copy(draft = draft)
            savedState["draft"] = draft.json()
            persistDraft(draft)
        }
        }
    }

    /** [current]: the contract's instalments still planned. A change to one of them alone leaves the contract's revision as it was. */
    fun editCommitment(row: CommitmentInfo, current: List<InstalmentRow> = emptyList(), then: () -> Unit) {
        val resume = resumesEdit(row.id, row.revision) { it == "Contract" } &&
            JSONArray(mutable.value.draft.get("originalSchedules").ifBlank { "[]" }).let { kept ->
                (0 until kept.length()).associate { kept.getJSONObject(it).let { one -> one.getString("id") to one.getLong("revision") } }
            } == current.associate { it.id to it.revision }
        requestDraftReplacement(resume) {
        if (resume) { then(); return@requestDraftReplacement }
        command("Contract loaded for editing", then) {
            val plans = repository.instalments(row.projectId).first().filter { it.commitmentId == row.id }
            val selected = repository.plannedClassifications("COMMITMENT", row.id)
            val nodes = repository.classifications(row.projectId).first()
            val draft = draftForCommitment(row, plans, selected, nodes)
            mutable.value = mutable.value.copy(draft = draft)
            savedState["draft"] = draft.json()
            persistDraft(draft)
        }
        }
    }

    fun editNote(row: ActivityNote, then: () -> Unit) {
        val resume = resumesEdit(row.id, row.revision) { it == "Work log" }
        requestDraftReplacement(resume) {
        if (resume) { then(); return@requestDraftReplacement }
        loadDraft(mapOf(
        "id" to row.id, "key" to newId(), "projectId" to row.projectId, "kind" to "Work log",
        "description" to row.title, "date" to row.date, "note" to row.note,
        "revision" to row.revision.toString(), "timerSeconds" to workSeconds(row.note)?.toString().orEmpty()
        ), then)
        }
    }

    private fun loadDraft(fields: Map<String, String>, then: () -> Unit) {
        if (mutable.value.saving) return
        val draft = EntryDraft(fields)
        mutable.value = mutable.value.copy(draft = draft, actionError = null)
        savedState["draft"] = draft.json()
        viewModelScope.launch { persistDraft(draft) }
        then()
    }

    fun preparePayment(expense: ExpenseRow? = null, instalment: InstalmentRow? = null, then: () -> Unit = {}) {
        requestDraftReplacement {
            var draft = EntryDraft.fresh(mutable.value.projectId, "Payment")
            expense?.let { draft = draft.with("amount", filledAmount(it.outstandingPaise)).with("expense", it.id)
                .with("vendor", it.vendorId.orEmpty()).with("description", "Payment for ${it.description}") }
            instalment?.let { draft = draft.with("amount", filledAmount(it.outstandingPaise)).with("instalment", it.id)
                .with("vendor", it.vendorId.orEmpty()).with("description", "Payment for ${it.title}") }
            // The plan's tab stays in front when the bill for the same work is filled in too.
            if (instalment != null) payTab = draft.id to PayTab.PLAN.name
            loadDraft(draft.fields, then)
            viewModelScope.launch { fillLinked(draft, expense, instalment) }
        }
    }

    /**
     * After the record a payment is mainly for changes in the form: the link saved with the [previous] one goes with it, and the
     * one saved with the new record comes, as when the payment is started from that record.
     */
    fun relink(fromBill: Boolean, previous: String) {
        val picked = mutable.value.draft
        val mainKey = if (fromBill) "expense" else "instalment"
        val otherKey = if (fromBill) "instalment" else "expense"
        viewModelScope.launch {
            try {
                val other = picked.get(otherKey)
                val cameWithPrevious = other.isNotBlank() && previous.isNotBlank() &&
                    if (fromBill) repository.expense(previous)?.instalmentId == other else repository.expense(other)?.instalmentId == previous
                if (mutable.value.draft.get(mainKey) != picked.get(mainKey) || mutable.value.draft.get(otherKey) != other) return@launch
                if (cameWithPrevious) { field(otherKey, ""); if (!fromBill) field("expenseLabel", "") }
                val now = mutable.value.draft
                if (now.get(otherKey).isNotBlank()) return@launch
                val bill = if (fromBill) repository.expenseRow(now.get(mainKey)) ?: return@launch else null
                val plan = if (fromBill) null else
                    repository.instalments(now.projectId).first().firstOrNull { it.id == now.get(mainKey) } ?: return@launch
                fillLinked(now, bill, plan)
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (failure: Exception) { if (isStorageFailure(failure)) storageFailure(failure) else showError(userMessage(failure)) }
        }
    }

    /** A bill saved against a plan is paid together with it, whichever of the two the payment was started from: else the other stays due. */
    private suspend fun fillLinked(started: EntryDraft, expense: ExpenseRow?, instalment: InstalmentRow?) {
        try {
            val plan = instalment ?: expense?.let { repository.expense(it.id)?.instalmentId }?.let { id ->
                repository.instalments(started.projectId).first().firstOrNull { it.id == id && !it.cancelled && it.outstandingPaise > 0 } } ?: return
            val bill = expense ?: repository.unpaidBill(plan.id) ?: return
            val chosen = started.get("vendor")
            // Never a pair of two suppliers, or one against the supplier already chosen: the save would refuse it.
            if (listOfNotNull(bill.vendorId, plan.vendorId, chosen.ifBlank { null }).distinct().size > 1) return
            val vendor = bill.vendorId ?: plan.vendorId ?: chosen
            val named = if (vendor == chosen) emptyMap() else
                mapOf("supplierName" to repository.vendors(started.projectId).first().firstOrNull { it.id == vendor }?.name.orEmpty())
            val now = mutable.value.draft
            if (mutable.value.saving || listOf("id", "expense", "instalment", "vendor", "amount").any { now.get(it) != started.get(it) }) return
            val linked = EntryDraft(now.fields + named + mapOf("expense" to bill.id, "instalment" to plan.id,
                "vendor" to vendor, "amount" to filledAmount(minOf(bill.outstandingPaise, plan.outstandingPaise))))
            mutable.value = mutable.value.copy(draft = linked)
            savedState["draft"] = linked.json()
            persistDraft(linked)
        } catch (cancelled: CancellationException) { throw cancelled
        } catch (failure: Exception) { if (isStorageFailure(failure)) storageFailure(failure) else showError(userMessage(failure)) }
    }

    fun useSupplier(name: String) {
        val draft = mutable.value.draft
        val normalized = name.trim()
        command("Supplier selected") {
            val existing = repository.vendors(draft.projectId).first().firstOrNull { it.name.equals(normalized, true) }
            val vendor = existing ?: VendorInfo(newId(), draft.projectId, normalized)
            if (existing == null) repository.saveVendor(vendor)
            require(mutable.value.draft == draft) { "The draft changed. Choose the supplier again." }
            val updated = draft.with("vendor", vendor.id).with("supplierName", vendor.name)
            mutable.value = mutable.value.copy(draft = updated)
            savedState["draft"] = updated.json()
            persistDraft(updated)
        }
    }

    fun pauseTimerForReview() {
        val frozen = finishTimer(mutable.value.draft, TimerClock.now(context))
        if (frozen != mutable.value.draft) loadDraft(frozen.fields) { }
    }

    fun saveDraft(onSuccess: () -> Unit) {
        if (mutable.value.saving) return
        val draft = finishTimer(mutable.value.draft, TimerClock.now(context))
        command("Saved successfully", onSuccess) {
            val projects = repository.projects.first()
            require(projects.any { it.id == mutable.value.projectId && !it.archived }) { CREATE_PROJECT_MESSAGE }
            require(projects.any { it.id == draft.projectId && !it.archived }) { "The draft project is unavailable. Move or discard the draft before saving." }
            LocalDate.parse(draft.date)
            persistDraft(draft)
            when (draft.kind) {
                "Payment" -> repository.savePayment(payment(draft))
                "Plan" -> repository.saveInstalment(instalment(draft))
                "Contract" -> repository.saveCommitment(commitment(draft))
                "Work log" -> repository.saveNote(ActivityNote(draft.id, draft.projectId,
                    draft.get("description").trim(), draft.date, draft.get("note"), draft.get("revision").toLongOrNull() ?: 0),
                    draft.get("revision").toLongOrNull())
                "Allocate advance" -> error("Choose an advance and unpaid expense in Payments.")
                else -> repository.saveExpense(expense(draft))
            }
            val cleared = EntryDraft.fresh(mutable.value.projectId, draft.kind)
            mutable.value = mutable.value.copy(draft = cleared)
            savedState["draft"] = cleared.json()
            persistDraft(cleared)
        }
    }

    companion object {
        internal fun lineClasses(line: ExpenseLineInput): Map<String, String> {
            val evidence = runCatching { JSONObject(line.legacyJson) }.getOrNull() ?: return emptyMap()
            val nodes = evidence.optJSONObject("_nativeClassifications") ?: return emptyMap()
            require(nodes.keys().asSequence().all { it in setOf("WORK", "COST", "PLACE") }) { "Invalid invoice classification dimension" }
            return nodes.keys().asSequence().associateWith { key ->
                val id = nodes.get(key)
                require(id is String && id.isNotBlank() && id.length <= 200) { "Invalid invoice classification" }
                id
            }
        }

        internal fun withLineClasses(line: ExpenseLineInput, nodes: Map<String, String>): ExpenseLineInput {
            require(nodes.keys.all { it in setOf("WORK", "COST", "PLACE") }) { "Invalid invoice classification dimension" }
            val selected = nodes.filterValues { it.isNotBlank() }
            require(selected.values.all { it.length <= 200 }) { "Invalid invoice classification" }
            if (lineClasses(line) == selected) return line
            val evidence = if (line.legacyJson.isBlank()) JSONObject() else
                runCatching { JSONObject(line.legacyJson) }.getOrElse { JSONObject().put("_originalEvidence", line.legacyJson) }
            evidence.put("_nativeClassifications", JSONObject(selected))
            return line.copy(legacyJson = evidence.toString())
        }

        /** [line] without a category of its own in [dimensions]; the rest of its evidence stays. */
        private fun withoutClasses(line: ExpenseLineInput, dimensions: List<String> = listOf("WORK", "COST", "PLACE")): ExpenseLineInput {
            val evidence = runCatching { JSONObject(line.legacyJson) }.getOrNull() ?: return line
            val own = evidence.optJSONObject("_nativeClassifications")?.takeIf { dimensions.any(it::has) } ?: return line
            dimensions.forEach(own::remove)
            return line.copy(legacyJson = evidence.toString())
        }

        /**
         * The lines of a saved invoice opened in [draft]. A category picked for the whole bill since then takes the place of the
         * lines' own: left on them, the old ones would be stored again the next time the lines are edited.
         */
        private fun savedLines(draft: EntryDraft): List<ExpenseLineInput> {
            val picked = listOf("WORK", "COST", "PLACE").filter { draft.get("changed$it") == "true" }
            return readLines(draft.get("originalLines")).map { withoutClasses(it, picked) }
        }

        internal fun invoiceClassifications(lines: List<ExpenseLineInput>, draft: EntryDraft): List<ClassificationPart> =
            listOf("WORK", "COST", "PLACE").flatMap { dimension ->
                val selected = lines.map { line -> (lineClasses(line)[dimension] ?: draft.get(dimension).takeIf(String::isNotBlank)) to line.amountPaise }
                if (selected.all { it.first == null }) emptyList() else {
                    require(selected.all { it.first != null }) { "Choose $dimension for every invoice line or set an invoice classification" }
                    selected.groupBy { it.first!! }.map { (id, rows) -> ClassificationPart(id, dimension, Money.sum(rows.map { it.second })) }
                }
            }

        /** Saved lines come back in id order. "z" and the place keep new lines as typed and after older ids, which start with a hex digit. */
        private fun lineId(place: Int) = "z${place.toString().padStart(4, '0')}-${newId()}"
        private val linePlace = Regex("z([0-9]{4})-.*")

        /** The id for a line added to [draft]: its place is after every line there and after the bill itself, should that become line 1. */
        internal fun newLineId(draft: EntryDraft): String {
            val ids = readLines(draft.get("invoiceLines").ifBlank { "[]" }).map { it.id } + draft.get("lineId")
            return lineId(ids.maxOf { linePlace.matchEntire(it)?.groupValues?.get(1)?.toInt() ?: 0 } + 1)
        }

        private fun savedClasses(draft: EntryDraft): List<ClassificationPart> = JSONArray(draft.get("originalClasses").ifBlank { "[]" }).let { parts ->
            List(parts.length()) { index -> parts.getJSONObject(index).let { ClassificationPart(it.getString("id"), it.getString("dimension"), it.getLong("amount")) } }
        }

        /**
         * The bill's own category, by dimension, on a saved invoice where only some lines name theirs. Only the split is stored,
         * so it is the category that gives the [saved] split again when the other [lines] take it.
         */
        private fun billClasses(lines: List<ExpenseLineInput>, saved: List<ClassificationPart>): Map<String, String> = buildMap {
            saved.groupBy { it.dimension }.filterValues { it.size > 1 }.forEach { (dimension, parts) ->
                val own = lines.filter { it.amountPaise != 0L }.map { line -> runCatching { lineClasses(line)[dimension] }.getOrNull() to line.amountPaise }
                parts.singleOrNull { part ->
                    own.groupBy({ it.first ?: part.classificationId }, { it.second }).mapValues { Money.sum(it.value) } ==
                        parts.associate { it.classificationId to it.amountPaise }
                }?.let { put(dimension, it.classificationId) }
            }
        }

        /**
         * The dimensions in which the lines' own categories no longer give the [saved] split: an earlier version stored a category
         * picked for the whole bill and left the old ones on the lines, which would be stored again.
         */
        private fun outdatedClasses(lines: List<ExpenseLineInput>, saved: List<ClassificationPart>) =
            listOf("WORK", "COST", "PLACE").filter { dimension ->
                val own = lines.filter { it.amountPaise != 0L }.map { line -> runCatching { lineClasses(line)[dimension] }.getOrNull() to line.amountPaise }
                val stored = saved.filter { it.dimension == dimension }.associate { it.classificationId to it.amountPaise }
                own.any { it.first != null } && stored.keys.none { part ->
                    own.groupBy({ it.first ?: part }, { it.second }).mapValues { Money.sum(it.value) } == stored
                }
            }

        /**
         * The [imported] categories of a web bill's lines, by line and dimension. Only a dimension where they give the stored split
         * again, to the paisa, counts: after a merge or an edit in the app the split is no longer what the web evidence says.
         */
        private fun provenClasses(expense: ExpenseInput, imported: Map<String, Map<String, String>>): Map<String, Map<String, String>> {
            fun category(line: ExpenseLineInput, dimension: String) =
                runCatching { lineClasses(line)[dimension] }.getOrNull() ?: imported[line.id]?.get(dimension)
            val proven = expense.classifications.groupBy { it.dimension }.filter { (dimension, parts) ->
                parts.size > 1 && expense.lines.groupBy({ category(it, dimension).orEmpty() }, { it.amountPaise })
                    .mapValues { Money.sum(it.value) }.filterValues { it > 0 } == parts.associate { it.classificationId to it.amountPaise }
            }.keys
            return imported.mapValues { (_, own) -> own.filterKeys { it in proven } }.filterValues { it.isNotEmpty() }
        }

        /** The draft fields that change when a saved invoice's lines are opened for editing. */
        internal fun openInvoiceLines(draft: EntryDraft): Map<String, String> {
            val imported = JSONObject(draft.get("importedClasses").ifBlank { "{}" })
            val opened = savedLines(draft)
            val outdated = outdatedClasses(opened, savedClasses(draft))
            val lines = opened.map { withoutClasses(it, outdated) }.map { line ->
                val web = imported.optJSONObject(line.id)?.let { own -> own.keys().asSequence().filter { draft.get("changed$it") != "true" }.associateWith(own::getString) }.orEmpty()
                if (web.isEmpty()) line else runCatching { withLineClasses(line, web + lineClasses(line)) }.getOrDefault(line)
            }
            // A category picked, or taken off, since the bill was opened stays as picked.
            return billClasses(lines, savedClasses(draft)).filterKeys { draft.get(it).isBlank() && draft.get("changed$it") != "true" } +
                mapOf("invoiceLines" to JSONArray(lines.map(::lineJson)).toString(), "originalLines" to "")
        }

        /** Whether the first line added beside [draft] keeps the bill as typed so far as line 1: it needs a name and a figure. */
        internal fun carriesFirstLine(draft: EntryDraft) = draft.get("description").isNotBlank() &&
            // Quantity and rate hide the amount box, so an amount left over from before the switch does not count.
            (if (draft.get("mode") == "CALCULATED") (draft.get("quantity") + draft.get("rate")).isNotBlank() else draft.get("amount").isNotBlank())

        /** The draft fields that change when an invoice line is added or edited. */
        internal fun keepInvoiceLine(draft: EntryDraft, line: ExpenseLineInput, editId: String?): Map<String, String> {
            val lines = draft.get("invoiceLines").let { if (it.isBlank()) emptyList() else readLines(it) }
            val carried = lines.isEmpty() && editId == null && carriesFirstLine(draft)
            if (carried && draft.get("mode") == "CALCULATED") require(draft.get("quantity").isNotBlank() && draft.get("rate").isNotBlank()) {
                "The bill's ${if (draft.get("quantity").isBlank()) "quantity" else "rate"} is missing. Fill it in, or clear both."
            }
            // Line 1 alone is not the bill's total, so "paid already" is not checked against it; Review still does.
            val firstLine = if (carried) expense(draft, checkPaid = false).lines.map {
                // Discount, tax and the like are in this amount but not in quantity x rate: reopening must not work it out again.
                val charged = draft.get("mode") == "CALCULATED" && draft.get("originalLines").isBlank() &&
                    calculation(draft).let { sum -> sum.totalPaise != sum.basePaise }
                if (charged) it.copy(mode = "DIRECT_AMOUNT") else it
            } else emptyList()
            val updated = (lines + firstLine).toMutableList().also {
                if (editId != null) {
                    val index = it.indexOfFirst { existing -> existing.id == editId }
                    require(index >= 0) { "This line changed. Reopen it before saving." }
                    it[index] = line
                } else it.add(line)
            }
            invoiceClassifications(updated, draft)
            val before = lines.firstOrNull { it.id == editId }?.let { lineClasses(it) }.orEmpty()
            return buildMap {
                // Quantity-and-rate charges are already inside line 1; left here, invoice charges would apply them again.
                // With no line carried they are in no amount yet, so they stay for the invoice charges switch to show.
                if (firstLine.isNotEmpty()) listOf("discountAmount", "discountPercent", "taxAmount", "taxPercent", "transport", "adjustment")
                    .forEach { put(it, "0") }
                if (before != lineClasses(line)) put("classesChanged", "true")
                listOf("WORK", "COST", "PLACE").filter { before[it] != lineClasses(line)[it] }.forEach { put("changed$it", "true") }
                put("invoiceLines", JSONArray(updated.map { lineJson(it) }).toString())
                put("amount", filledAmount(Money.sum(updated.map { it.amountPaise })))
                put("mode", "DIRECT_AMOUNT")
            }
        }

        internal fun finishTimer(draft: EntryDraft, now: TimerClock): EntryDraft {
            if (draft.get("timerStarted").toLongOrNull() == null) return draft
            val seconds = Math.addExact(draft.get("timerSeconds").toLongOrNull() ?: 0, timerRan(draft, now))
            return EntryDraft(draft.fields + mapOf("timerStarted" to "", "timerSeconds" to seconds.toString(),
                "note" to timedNote(draft.get("note"), seconds)))
        }

        private fun plannedFields(ids: List<String>, nodes: List<ClassificationInfo>): Map<String, String> = buildMap {
            listOf("WORK", "COST", "PLACE").forEach { dimension ->
                val selected = ids.filter { id -> nodes.any { it.id == id && kindDimension(it.kind) == dimension } }
                put("plannedOriginal$dimension", JSONArray(selected).toString())
                if (selected.size == 1) put(dimension, selected.single())
            }
        }

        private fun plannedIds(draft: EntryDraft): List<String>? {
            val dimensions = listOf("WORK", "COST", "PLACE")
            if (draft.get("revision").isNotBlank() && dimensions.none { draft.get("plannedChanged$it") == "true" }) return null
            return dimensions.flatMap { dimension ->
                if (draft.get("plannedChanged$dimension") == "true" || draft.get("revision").isBlank())
                    listOfNotNull(draft.get(dimension).takeIf { it.isNotBlank() })
                else JSONArray(draft.get("plannedOriginal$dimension", "[]")).let { array ->
                    List(array.length()) { array.getString(it) }
                }
            }
        }

        fun draftForCommitment(row: CommitmentInfo, plans: List<InstalmentRow>,
                               planned: List<String> = emptyList(), nodes: List<ClassificationInfo> = emptyList()) = EntryDraft(mapOf(
            "id" to row.id, "key" to newId(), "projectId" to row.projectId, "kind" to "Contract",
            "description" to row.title, "amount" to filledAmount(row.amountPaise), "originalAmount" to row.amountPaise.toString(),
            "originalDescription" to row.title, "originalVendor" to row.vendorId.orEmpty(),
            "date" to row.date, "vendor" to row.vendorId.orEmpty(), "revision" to row.revision.toString(), "note" to row.note,
            "mode" to if (row.calculationJson.isBlank()) "DIRECT_AMOUNT" else "CALCULATED",
            // Cash on an instalment since cancelled stays paid, so it is part of the agreed amount.
            "cancelledPaid" to Money.sum(plans.filter { it.cancelled }.map { it.paidPaise }).toString(),
            "originalSchedules" to JSONArray(plans.filter { !it.cancelled }.map { JSONObject().put("id", it.id).put("title", it.title)
                .put("amount", filledAmount(it.amountPaise)).put("date", it.dueDate).put("vendor", it.vendorId.orEmpty())
                .put("revision", it.revision).put("remind", it.remind).put("reminderDays", it.reminderDays)
                .put("paid", it.paidPaise).put("note", it.note) }).toString()
        ) + plannedFields(planned, nodes) + if (row.calculationJson.isBlank()) emptyMap() else JSONObject(row.calculationJson).let { json ->
            json.keys().asSequence().associateWith { json.getString(it) }
        })

        /** [imported]: what the web evidence says of each line's categories, for a bill brought in from the web app. */
        fun draftForExpense(expense: ExpenseInput, imported: Map<String, Map<String, String>> = emptyMap()): EntryDraft {
            val nativeInvoice = expense.lines.any { runCatching { JSONObject(it.legacyJson).has("_nativeInvoiceBasePaise") }.getOrDefault(false) }
            val baseLines = if (nativeInvoice) expense.lines.map { line ->
                val base = JSONObject(line.legacyJson).get("_nativeInvoiceBasePaise")
                require((base is Long || base is Int) && (base as Number).toLong() > 0) { "Invoice base evidence is invalid" }
                line.copy(amountPaise = (base as Number).toLong())
            } else expense.lines
            if (nativeInvoice) require(expense.calculation?.let { it.quantity == "1" && it.multiplier == "1" && Money.parse(it.rate) == Money.sum(baseLines.map { line -> line.amountPaise }) } == true) { "Invoice calculation and line bases differ" }
            // A lone line with its own name, or worked out by quantity while the bill is not, is an invoice line and not the bill written once more.
            val ownLine = expense.lines.singleOrNull()?.let { it.description != expense.description || it.mode != expense.mode } == true
            val preserveLines = !nativeInvoice && (expense.lines.size > 1 ||
                (ownLine || expense.lines.any { it.legacyJson.isNotEmpty() }) && expense.calculation == null)
            val fields = linkedMapOf(
                "id" to expense.id, "key" to newId(), "projectId" to expense.projectId,
                "kind" to "Direct cost", "description" to expense.description,
                "amount" to filledAmount(expense.amountPaise), "date" to expense.date,
                "mode" to if (nativeInvoice) "DIRECT_AMOUNT" else expense.mode, "vendor" to expense.vendorId.orEmpty(), "note" to expense.note,
                "revision" to expense.revision.toString(), "originalAmount" to expense.amountPaise.toString(),
                "originalLines" to if (preserveLines) JSONArray(expense.lines.map { lineJson(it) }).toString() else "",
                "originalClasses" to JSONArray(expense.classifications.map { JSONObject().put("id", it.classificationId).put("dimension", it.dimension).put("amount", it.amountPaise) }).toString(),
                "attachments" to expense.attachmentIds.joinToString(","), "originalAttachments" to expense.attachmentIds.joinToString(","),
                "commitment" to expense.commitmentId.orEmpty(),
                "instalment" to expense.instalmentId.orEmpty()
            )
            fields["invoiceNumber"] = expense.invoiceNumber
            if (preserveLines) provenClasses(expense, imported).takeIf { it.isNotEmpty() }
                ?.let { fields["importedClasses"] = JSONObject(it.mapValues { (_, own) -> JSONObject(own) }).toString() }
            if (nativeInvoice) {
                fields["invoiceLines"] = JSONArray(baseLines.map(::lineJson)).toString()
                fields["invoiceCharges"] = "true"
                fields["amount"] = filledAmount(Money.sum(baseLines.map { it.amountPaise }))
                fields["originalShares"] = JSONObject(expense.lines.associate { it.id to it.amountPaise }).toString()
                fields["originalBases"] = JSONObject(baseLines.associate { it.id to it.amountPaise }).toString()
            }
            expense.lines.singleOrNull()?.let { line ->
                fields["lineId"] = line.id; fields["quantity"] = line.quantity.orEmpty(); fields["rate"] = line.rate.orEmpty()
                fields["multiplier"] = line.multiplier; fields["quantityUnit"] = line.quantityUnit; fields["rateUnit"] = line.rateUnit
                fields["nature"] = line.nature
            }
            expense.calculation?.let { value ->
                fields.putAll(mapOf("quantity" to value.quantity, "rate" to value.rate, "multiplier" to value.multiplier,
                    "discountAmount" to value.discountAmount, "discountPercent" to value.discountPercent,
                    "taxAmount" to value.taxAmount, "taxPercent" to value.taxPercent, "transport" to value.transport,
                    "adjustment" to value.adjustment, "quantityUnit" to value.quantityUnit, "rateUnit" to value.rateUnit))
            }
            expense.classifications.groupBy { it.dimension }.forEach { (dimension, parts) ->
                if (parts.size == 1) fields[dimension] = parts.first().classificationId
            }
            if (nativeInvoice) fields += billClasses(expense.lines, expense.classifications)
            return EntryDraft(fields)
        }
        internal fun invoiceDetails(draft: EntryDraft): DetailedAmount = DetailedAmount("1",
            Money.input(Money.sum(readLines(draft.get("invoiceLines")).map { it.amountPaise })),
            discountAmount = draft.get("discountAmount", "0").ifBlank { "0" }, discountPercent = draft.get("discountPercent", "0").ifBlank { "0" },
            taxAmount = draft.get("taxAmount", "0").ifBlank { "0" }, taxPercent = draft.get("taxPercent", "0").ifBlank { "0" },
            transport = draft.get("transport", "0").ifBlank { "0" }, adjustment = draft.get("adjustment", "0").ifBlank { "0" })

        fun amount(draft: EntryDraft): Long = when {
            draft.get("invoiceCharges") == "true" && draft.get("invoiceLines").isNotBlank() -> Money.calculate(invoiceDetails(draft)).totalPaise
            draft.get("mode", "DIRECT_AMOUNT") == "CALCULATED" && draft.get("originalLines").isBlank() -> calculation(draft).totalPaise
            else -> Money.parse(draft.get("amount"))
        }
        fun calculation(draft: EntryDraft) = Money.calculate(
            draft.get("quantity"), draft.get("rate"), draft.get("multiplier", "1"),
            draft.get("discountAmount", "0").ifBlank { "0" }, draft.get("discountPercent", "0").ifBlank { "0" },
            draft.get("taxAmount", "0").ifBlank { "0" }, draft.get("taxPercent", "0").ifBlank { "0" },
            draft.get("transport", "0").ifBlank { "0" }, draft.get("adjustment", "0").ifBlank { "0" },
            draft.get("quantityUnit", "unit"), draft.get("rateUnit", "unit")
        )

        fun expense(draft: EntryDraft, checkPaid: Boolean = true): ExpenseInput {
            val total = amount(draft)
            val originalLines = draft.get("originalLines")
            val extraLines = draft.get("invoiceLines")
            val invoiceDetails = if (draft.get("invoiceCharges") == "true" && extraLines.isNotBlank()) invoiceDetails(draft) else null
            val lines = when {
                originalLines.isNotBlank() -> {
                    require(total == draft.get("originalAmount").toLong()) { "This preserved invoice has multiple calculation fields. Edit its individual lines before changing its total." }
                    savedLines(draft)
                }
                extraLines.isNotBlank() -> readLines(extraLines).let { raw ->
                    if (invoiceDetails == null) raw.map { line ->
                        val evidence = runCatching { JSONObject(line.legacyJson) }.getOrNull()
                        if (evidence?.has("_nativeInvoiceBasePaise") == true) {
                            evidence.remove("_nativeInvoiceBasePaise")
                            line.copy(legacyJson = evidence.toString())
                        } else line
                    }.also { require(Money.sum(it.map { line -> line.amountPaise }) == total) { "Invoice line amounts must equal the final amount." } }
                    else {
                        // Lines reload ORDER BY id, so allocate in id order or an edit moves remainder paise between lines.
                        val sorted = raw.sortedBy { it.id }
                        val byId = sorted.map { it.id }.zip(Money.proportional(total, sorted.map { it.amountPaise })).toMap()
                        // Unchanged total and lines keep the stored shares, so editing a bill from an older release moves no paise.
                        val stored = draft.get("originalShares").takeIf { it.isNotBlank() && total == draft.get("originalAmount").toLong() }?.let(::JSONObject)
                        val bases = stored?.let { JSONObject(draft.get("originalBases")) }
                        val unchanged = bases != null && bases.length() == raw.size && raw.all { bases.optLong(it.id, -1) == it.amountPaise }
                        val shares = raw.map { if (unchanged) stored!!.getLong(it.id) else byId.getValue(it.id) }
                        require(shares.all { it > 0 }) { "Invoice charges leave a zero-value line; combine it or reduce the discount" }
                        raw.mapIndexed { index, line ->
                            val evidence = if (line.legacyJson.isBlank()) JSONObject() else runCatching { JSONObject(line.legacyJson) }.getOrElse { JSONObject().put("_originalEvidence", line.legacyJson) }
                            line.copy(amountPaise = shares[index], legacyJson = evidence.put("_nativeInvoiceBasePaise", line.amountPaise).toString())
                        }
                    }
                }
                else -> listOf(ExpenseLineInput(
                    id = draft.get("lineId", draft.id + "-line"), description = draft.get("description").trim(), amountPaise = total,
                    mode = draft.get("mode", "DIRECT_AMOUNT"), quantity = draft.get("quantity").ifBlank { null },
                    rate = draft.get("rate").ifBlank { null }, multiplier = draft.get("multiplier", "1"),
                    quantityUnit = draft.get("quantityUnit", "unit"), rateUnit = draft.get("rateUnit", "unit"),
                    legacyJson = if (draft.get("mode") == "CALCULATED") draft.json() else "", nature = draft.get("nature")
                ))
            }
            // The saved categories by dimension, rescaled to the new total.
            val saved = savedClasses(draft).groupBy { it.dimension }.mapValues { (_, rows) ->
                val amounts = Money.proportional(total, rows.map { it.amountPaise })
                rows.mapIndexed { index, row -> row.copy(amountPaise = amounts[index]) }
            }
            val fromLines = extraLines.isNotBlank() && lines.any { lineClasses(it).isNotEmpty() }
            val classifications = (if (!fromLines && draft.get("originalClasses").isNotBlank() && draft.get("classesChanged") != "true") saved.values.flatten()
            else {
                val now = if (fromLines) invoiceClassifications(lines, draft) else listOf("WORK", "COST", "PLACE").mapNotNull { dimension ->
                    draft.get(dimension).takeIf { it.isNotBlank() }?.let { ClassificationPart(it, dimension, total) }
                }
                // A saved split leaves its draft field blank. It stays unless the owner changed that dimension.
                now + saved.filter { (dimension, parts) -> parts.size > 1 && draft.get("changed$dimension") != "true" && now.none { it.dimension == dimension } }
                    .values.flatten()
            }).filter { it.amountPaise > 0 }
            val paid = if (checkPaid) paidAmount(draft, total) else 0L
            return ExpenseInput(id = draft.id, idempotencyKey = draft.get("key"), projectId = draft.projectId,
                description = draft.get("description").trim(), amountPaise = total, date = draft.date,
                vendorId = draft.get("vendor").ifBlank { null }, note = draft.get("note"), mode = if (invoiceDetails != null) "CALCULATED" else draft.get("mode", "DIRECT_AMOUNT"),
                lines = lines, classifications = classifications, attachmentIds = draft.get("attachments").split(",").filter { it.isNotBlank() },
                paidPaise = paid, paymentReference = paymentReference(draft), commitmentId = draft.get("commitment").ifBlank { null },
                instalmentId = draft.get("instalment").ifBlank { null }, revision = draft.get("revision").toLongOrNull(),
                openedAttachmentIds = draft.fields["originalAttachments"]?.split(","),
                calculation = invoiceDetails ?: if (draft.get("mode") == "CALCULATED" && originalLines.isBlank() && extraLines.isBlank()) DetailedAmount(
                    draft.get("quantity"), draft.get("rate"), draft.get("multiplier", "1"), draft.get("discountAmount", "0").ifBlank { "0" },
                    draft.get("discountPercent", "0").ifBlank { "0" }, draft.get("taxAmount", "0").ifBlank { "0" },
                    draft.get("taxPercent", "0").ifBlank { "0" }, draft.get("transport", "0").ifBlank { "0" },
                    draft.get("adjustment", "0").ifBlank { "0" }, draft.get("quantityUnit", "unit"), draft.get("rateUnit", "unit")
                ) else null, invoiceNumber = draft.get("invoiceNumber").trim())
        }

        internal fun paidAmount(draft: EntryDraft, total: Long = amount(draft)): Long {
            val paid = when (draft.get("paidStatus")) {
                "Full" -> total
                "Unpaid" -> 0L
                "Partial" -> Money.parse(draft.get("paid")).also {
                    require(it < total) { "Partial payment must be less than the final cost. Choose Full to pay it all." }
                }
                "" -> draft.get("paid").takeIf { it.isNotBlank() }?.let { Money.parse(it, true) } ?: 0L
                else -> throw IllegalArgumentException("Choose a valid payment status.")
            }
            require(paid <= total) { "Paid amount exceeds the final cost." }
            return paid
        }

        fun payment(draft: EntryDraft) = PaymentInput(id = draft.id, idempotencyKey = draft.get("key"), projectId = draft.projectId,
            amountPaise = Money.parse(draft.get("amount")), date = draft.date, vendorId = draft.get("vendor").ifBlank { null },
            reference = paymentReference(draft), note = listOf(draft.get("description").trim().takeIf { it.isNotBlank() }?.let { "Description: $it" },
                draft.get("note").trim().takeIf { it.isNotBlank() }).filterNotNull().joinToString("\n"), instalmentId = draft.get("instalment").ifBlank { null },
            allocations = draft.get("expense").takeIf { it.isNotBlank() }?.let { listOf(PaymentAllocationInput(it, Money.parse(draft.get("amount")))) }.orEmpty(),
            attachmentIds = draft.get("attachments").split(",").filter { it.isNotBlank() })

        private fun paymentReference(draft: EntryDraft): String = listOf(
            draft.get("method").trim().takeIf { it.isNotBlank() }?.let { "Method: $it" },
            draft.get("reference").trim().takeIf { it.isNotBlank() }?.let { "Reference: $it" }
        ).filterNotNull().joinToString(" · ")

        fun instalment(draft: EntryDraft) = InstalmentInput(id = draft.id, projectId = draft.projectId,
            title = draft.get("description").trim(), amountPaise = Money.parse(draft.get("amount")), dueDate = draft.date,
            commitmentId = draft.get("commitment").ifBlank { null }, vendorId = draft.get("vendor").ifBlank { null },
            remind = draft.get("remind") == "true", revision = draft.get("revision").toLongOrNull(),
            classificationIds = plannedIds(draft), reminderDays = draft.get("reminderDays", "3").toInt(), note = draft.get("note"))

        internal fun cancelledPaid(draft: EntryDraft): Long = draft.get("cancelledPaid").toLongOrNull() ?: 0L

        internal fun commitmentScheduleRows(draft: EntryDraft): JSONArray {
            val editing = draft.get("revision").isNotBlank()
            val custom = draft.get("schedules")
            val rows = JSONArray(custom.ifBlank { draft.get("originalSchedules").ifBlank { "[]" } })
            val originals = JSONArray(draft.get("originalSchedules").ifBlank { "[]" }).let { array ->
                (0 until array.length()).associate { array.getJSONObject(it).let { row -> row.getString("id") to row } }
            }
            val amount = amount(draft)
            val redistributed = if (editing && custom.isBlank() && rows.length() > 0 &&
                amount != draft.get("originalAmount").toLong()) {
                val kept = cancelledPaid(draft)
                require(amount > kept) { "${Money.format(kept)} is already paid on cancelled instalments. The agreed amount must be higher." }
                Money.proportional(amount - kept, List(rows.length()) { Money.parse(rows.getJSONObject(it).getString("amount")) })
            } else null
            repeat(rows.length()) { index ->
                val row = rows.getJSONObject(index)
                redistributed?.let { row.put("amount", filledAmount(it[index])) }
                val value = Money.parse(row.getString("amount"))
                require(value >= row.optLong("paid", 0)) { "Instalment ${index + 1} cannot be less than its recorded payments. Edit the schedule amounts." }
                if (editing) {
                    val originalTitle = draft.get("originalDescription")
                    if (originalTitle.isNotBlank()) row.put("title", (originals[row.optString("id")]?.optString("title")
                        ?: row.optString("title")).replaceFirst(originalTitle, draft.get("description").trim()))
                    if (draft.get("vendor") != draft.get("originalVendor", draft.get("vendor"))) row.put("vendor", draft.get("vendor"))
                }
            }
            return rows
        }

        fun commitment(draft: EntryDraft): CommitmentInput {
            val amount = amount(draft)
            val editing = draft.get("revision").isNotBlank()
            val planned = plannedIds(draft)
            // Editing passes on only the categories changed here: one set on a single instalment stays.
            val changedDimensions = if (editing) listOf("WORK", "COST", "PLACE").filter { draft.get("plannedChanged$it") == "true" }.toSet() else null
            val rowClasses = if (changedDimensions == null || planned == null) planned
                else changedDimensions.mapNotNull { draft.get(it).ifBlank { null } }
            val rows = commitmentScheduleRows(draft)
            val originalRows = JSONArray(draft.get("originalSchedules").ifBlank { "[]" })
            val changed = rows.length() != originalRows.length() || (0 until rows.length()).any { index ->
                val row = rows.getJSONObject(index)
                val original = originalRows.getJSONObject(index)
                listOf("title", "amount", "date", "vendor", "remind", "reminderDays").any { row.opt(it) != original.opt(it) }
            }
            val schedules = if (rows.length() > 0 && (!editing || draft.get("schedules").isNotBlank() || changed || planned != null)) {
                val json = rows
                List(json.length()) { index -> json.getJSONObject(index).let {
                    val date = it.getString("date"); LocalDate.parse(date)
                    InstalmentInput(it.optString("id").ifBlank { newId() }, draft.projectId,
                        it.optString("title").ifBlank { "${draft.get("description")} ${index + 1}" },
                        Money.parse(it.getString("amount")), date, draft.id,
                        if (editing) it.optString("vendor").ifBlank { null } else draft.get("vendor").ifBlank { null },
                        if (editing) it.optBoolean("remind") else draft.get("remind") == "true",
                        if (editing) it.getLong("revision") else null,
                        classificationIds = rowClasses, reminderDays = it.optInt("reminderDays", 3), note = it.optString("note"),
                        classificationDimensions = changedDimensions)
                } }.also {
                    val kept = cancelledPaid(draft)
                    val sum = Money.sum(it.map { row -> row.amountPaise })
                    val planned = Math.addExact(sum, kept)
                    // While the agreed amount stays, the instalments may fall short of it, or stay as far over it as they were saved.
                    require(planned == amount || editing && amount == draft.get("originalAmount").toLong() && (planned < amount ||
                        sum <= Money.sum(List(originalRows.length()) { index -> Money.parse(originalRows.getJSONObject(index).getString("amount")) }))) {
                        if (kept == 0L) "Instalment amounts must equal the contract."
                        else "Instalment amounts and the ${Money.format(kept)} paid on cancelled instalments must equal the contract."
                    }
                }
            } else if (editing) {
                emptyList()
            } else {
                val count = draft.get("count", "1").toInt()
                require(count in 1..120) { "Choose 1–120 instalments." }
                val dates = Money.scheduleDates(LocalDate.parse(draft.date), count, draft.get("frequency", "Monthly") == "Monthly")
                Money.divide(amount, count).mapIndexed { index, value ->
                    InstalmentInput(draft.id + "-schedule-" + index, draft.projectId, "${draft.get("description")} ${index + 1}",
                        value, dates[index].toString(), draft.id, draft.get("vendor").ifBlank { null }, draft.get("remind") == "true",
                        classificationIds = planned)
                }
            }
            return CommitmentInput(draft.id, draft.projectId, draft.get("description").trim(), amount, draft.date,
                draft.get("vendor").ifBlank { null }, schedules, draft.get("revision").toLongOrNull(),
                classificationIds = planned, note = draft.get("note"), calculation = if (draft.get("mode") == "CALCULATED") DetailedAmount(
                    draft.get("quantity"), draft.get("rate"), draft.get("multiplier", "1"),
                    draft.get("discountAmount", "0"), draft.get("discountPercent", "0"), draft.get("taxAmount", "0"),
                    draft.get("taxPercent", "0"), draft.get("transport", "0"), draft.get("adjustment", "0"),
                    draft.get("quantityUnit", "unit"), draft.get("rateUnit", "unit")) else null)
        }

        fun lineJson(line: ExpenseLineInput) = JSONObject().put("id", line.id).put("description", line.description)
            .put("amount", line.amountPaise).put("mode", line.mode).put("quantity", line.quantity.orEmpty())
            .put("rate", line.rate.orEmpty()).put("multiplier", line.multiplier).put("quantityUnit", line.quantityUnit)
            .put("rateUnit", line.rateUnit).put("legacyJson", line.legacyJson).put("nature", line.nature)

        fun readLines(text: String): List<ExpenseLineInput> {
            val json = JSONArray(text)
            return List(json.length()) { index -> json.getJSONObject(index).let {
                ExpenseLineInput(it.getString("id"), it.getString("description"), it.getLong("amount"),
                    it.optString("mode", "DIRECT_AMOUNT"), it.optString("quantity").ifBlank { null },
                    it.optString("rate").ifBlank { null }, it.optString("multiplier", "1"),
                    it.optString("quantityUnit", "unit"), it.optString("rateUnit", "unit"), it.optString("legacyJson"),
                    it.optString("nature"))
            } }
        }
    }
}
