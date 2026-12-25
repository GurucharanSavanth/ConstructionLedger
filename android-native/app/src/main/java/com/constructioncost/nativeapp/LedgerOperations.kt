package com.constructioncost.nativeapp

import android.net.Uri
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.constructioncost.nativeapp.data.backup.BackupReport
import com.constructioncost.nativeapp.data.backup.ArchiveIO
import com.constructioncost.nativeapp.data.backup.BackupService
import com.constructioncost.nativeapp.data.backup.LegacyArchiveReader
import com.constructioncost.nativeapp.data.export.ProjectWorkbookExport
import com.constructioncost.nativeapp.data.local.LedgerRecoveryState
import com.constructioncost.nativeapp.domain.DocumentImportDetails
import com.constructioncost.nativeapp.platform.LegacyImportMapper
import com.constructioncost.nativeapp.platform.files.AttachmentStore
import com.constructioncost.nativeapp.platform.files.CameraCaptures
import com.constructioncost.nativeapp.platform.files.DocumentPolicy
import com.constructioncost.nativeapp.platform.files.RecoveryCopySet
import com.constructioncost.nativeapp.ui.ledgerPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

data class OperationState(
    val busy: Boolean = false,
    val phase: String = "",
    val message: String? = null,
    val refreshLedger: Boolean = false,
    val confirmation: BackupReport? = null,
    val recovery: Boolean = false,
    val recoveryCopies: List<RecoveryCopySet>? = null,
    val capturedPhotos: List<File>? = null,
    val cancellable: Boolean = false,
)

private const val CANCELLING = "Cancelling"

/** Application ownership keeps file work and committed results alive across Activity recreation. */
class LedgerOperations(private val app: ConstructionApplication) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val journal = app.getSharedPreferences("ledger_operations", 0)
    private val mutable = MutableStateFlow(OperationState(message = journal.getString("outcome", null)
        ?: journal.getString("operation", null)?.let {
            "A previous $it operation was interrupted. Review the ledger and destination files before retrying."
        }))
    val state = mutable.asStateFlow()
    private var confirmedAction: (() -> Unit)? = null
    private var work: Job? = null
    // In memory only, and here so that turning the phone behind the save screen does not lose it.
    internal var pendingBackupPassword: String? = null
    private val repository get() = app.repository
    private val documents get() = AttachmentStore(app, repository)
    private val backups get() = BackupService(app, repository, documents)

    fun acknowledge() {
        if (!mutable.value.busy) {
            journal.edit().clear().apply()
            mutable.update { it.copy(message = null, refreshLedger = false) }
        }
    }

    /** The screen is being built again on the restored ledger; what there is to say about it stays for the new one to show. */
    fun reopening() { mutable.update { it.copy(refreshLedger = false) } }

    /** Stops an operation that is still reading the file it was given. */
    fun cancel() {
        if (!mutable.value.cancellable) return
        mutable.update { it.copy(cancellable = false, phase = CANCELLING) }
        work?.cancel()
    }

    // Cancel is offered between these two, while an operation only reads. All three run on the main thread, so a tap comes
    // either before the first change, which then is not made, or too late to do anything.
    private fun offerCancel() { mutable.update { it.copy(cancellable = true) } }
    private suspend fun committing() = withContext(Dispatchers.Main.immediate) { mutable.update { it.copy(cancellable = false) } }

    fun dismissConfirmation() {
        confirmedAction = null
        mutable.update { it.copy(confirmation = null, recoveryCopies = null, capturedPhotos = null) }
    }

    fun confirmRestore() {
        val action = confirmedAction
        dismissConfirmation()
        action?.invoke()
    }

    internal fun run(operation: String, action: suspend LedgerOperations.() -> Unit) {
        if (mutable.value.busy) return
        mutable.value = OperationState(busy = true, phase = operation)
        work = scope.launch {
            try {
                check(withContext(Dispatchers.IO) { journal.edit().putString("operation", operation).remove("outcome").commit() }) {
                    "Cannot record operation status; no changes were started"
                }
                app.ledgerLifecycleMutex.withLock { action() }
            } catch (cancelled: CancellationException) {
                if (isActive) throw cancelled
                message("Cancelled before anything was added or replaced.")
            } catch (failure: Exception) {
                message(failure.message ?: "Operation failed")
            } finally {
                // After Cancel as well, or the app would stay locked.
                withContext(NonCancellable) {
                    mutable.value.message?.let { recordOutcome(it) }
                    mutable.update { it.copy(busy = false, cancellable = false) }
                }
                LedgerWidget.refresh(app)
            }
        }
    }

    private fun progress(phase: String) { mutable.update { if (it.phase == CANCELLING) it else it.copy(phase = phase) } }
    private fun message(text: String) { mutable.update { it.copy(message = text) } }
    private suspend fun recordOutcome(text: String) = withContext(Dispatchers.IO) {
        journal.edit().putString("outcome", text).commit()
    }

    fun createBackup(uri: Uri, password: String?) = run("Creating and verifying backup") {
        DocumentPolicy.checkExportDestination(app, uri)
        val notes = mutableListOf<String>()
        val settings = try { backupSettings() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                // These are three switches; the records and files must be saved whatever state they are in.
                notes += "The app settings could not be read, so this backup has reminders switched off."
                JSONObject().put("project", repository.projects.first().firstOrNull()?.id.orEmpty()).put("reminders", false).put("showArchived", false)
            }
        val report = backups.create(uri, settings, password, ::progress)
        val photos = withContext(Dispatchers.IO) { runCatching { CameraCaptures(app).list().size }.getOrDefault(0) }
        if (photos > 0) notes += keptPhotosLeftOut(photos)
        message("Backup saved: ${report.counts["expenses"] ?: 0} expenses, ${report.fileCount} files" +
            (notes + report.warnings).let { it.joinToString(" ", prefix = if (it.isEmpty()) "" else ". ") })
    }

    fun inspectRestore(uri: Uri, password: String?) = run("Checking backup") {
        offerCancel()
        val report = backups.inspect(uri, password, ::progress)
        confirmedAction = { restore(uri, password, report) }
        mutable.update { it.copy(confirmation = report, recovery = app.recoveryState.isRecoveryRequired()) }
    }

    private fun restore(uri: Uri, password: String?, report: BackupReport) = run("Validating and restoring backup") {
        val recovery = app.recoveryState
        val service = backups
        var replaced = false
        offerCancel()
        val restored = try {
            service.restore(uri, password, expectedArchiveSha256 = report.archiveSha256, beforeInstall = {
                committing()
                if (!recovery.isRecoveryRequired()) service else {
                    replaced = true
                    app.closeAndResetRepository()
                    recovery.setAsideForRestore()
                    backups
                }
            }, onProgress = ::progress)
        } catch (failure: Throwable) {
            if (replaced) {
                withContext(NonCancellable + Dispatchers.IO) {
                    app.closeAndResetRepository()
                    // If this fails as well, the marker still says where the ledger is and Retry tries again.
                    try { recovery.putBackAfterRestore() } catch (second: Exception) { failure.addSuppressed(second) }
                }
                // The open screen may still hold the repository that was closed.
                mutable.update { it.copy(refreshLedger = true) }
            }
            throw failure
        }
        finishRestore(restored)
    }

    internal suspend fun finishRestore(
        report: BackupReport,
        settings: suspend () -> Unit = { applyBackupSettings(report.settings) },
        persistOutcome: suspend (String) -> Boolean = { recordOutcome(it) },
    ) = withContext(NonCancellable) {
        // The check made earlier in this process was of the ledger just replaced.
        app.recoveryState.beginStartup()
        val warnings = report.warnings.toMutableList()
        val recovering = app.recoveryState.isRecoveryRequired()
        // From here a stop must not bring the replaced ledger back.
        if (recovering) app.recoveryState.restoreCommitted()
        val outcomeSaved = try { persistOutcome("Ledger restore committed. Check Settings and reminders after restart.") }
            catch (_: Exception) { false }
        if (!outcomeSaved) {
            warnings += "Completion status could not be saved. Verify the ledger after restart."
        }
        if (recovering) {
            try {
                repository.validateStorage()
                app.recoveryState.markLedgerValidated()
            } catch (failure: Exception) {
                if (!app.recoveryState.isRecoveryRequired()) app.recoveryState.markRecoveryRequired(LedgerRecoveryState.DATABASE_OPEN_FAILURE,
                    failure.message ?: "The restored ledger could not be checked.")
                warnings += "Database verification needs attention; use recovery before entering more records."
            }
        }
        try { settings() }
        catch (failure: Exception) { warnings += "Settings or reminders could not be restored. Retry in Settings." }
        mutable.update { it.copy(refreshLedger = true, message =
            if (warnings.isEmpty()) "Backup restored and verified"
            else "Ledger restored. ${warnings.distinct().joinToString(" ")}") }
    }

    fun inspectLegacy(uri: Uri, password: String) = run("Checking legacy archive") {
        offerCancel()
        val archive = LegacyArchiveReader(app).read(uri, password)
        try {
            val mapped = withContext(Dispatchers.IO) { LegacyImportMapper(app).map(archive.state, archive.files) }
            val report = backups.inspectPrepared(mapped.records)
            val checksum = archive.metadata.getJSONObject("database").getString("sha256")
            archive.close()
            confirmedAction = {
                run("Importing legacy project") {
                    offerCancel()
                    val restored = LegacyArchiveReader(app).read(uri, password).use { candidate ->
                        committing()
                        require(candidate.metadata.getJSONObject("database").getString("sha256") == checksum) { "Selected legacy backup changed during confirmation" }
                        backups.restorePrepared(mapped.records, candidate.files, ::progress)
                    }
                    // A web ledger has no such switches, so the phone keeps the ones it has.
                    val kept = try { JSONObject(app.ledgerPreferences.data.first()[stringPreferencesKey("settings")] ?: "{}") }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { JSONObject() }
                    finishRestore(restored.copy(settings = kept.put("project", "legacy-project")))
                }
            }
            mutable.update { it.copy(confirmation = report) }
        } catch (failure: Throwable) { archive.close(); throw failure }
    }

    fun importDocuments(uris: List<Uri>, project: String, details: DocumentImportDetails?) = run("Importing documents") {
        offerCancel()
        val imported = documents.importDocuments(uris, project, details = details, beforeCommit = ::committing)
        message("${imported.size} ${if (imported.size == 1) "document" else "documents"} imported")
    }

    fun importRevision(uri: Uri, project: String, parentId: String?) = run("Importing document") {
        val parent = parentId?.let { repository.attachment(it) ?: error("Revision parent no longer exists") }
        // The same document again, so it stays under the same category, work and place; status, label and notes are its own.
        val details = parent?.let { DocumentImportDetails(it.category, "", "", it.work, it.place, "") }
        offerCancel()
        val info = documents.importDocuments(listOf(uri), parent?.projectId ?: project, parent?.let { it.parentId ?: it.id }, details, ::committing).single()
        message(if (parent == null) "Document imported" else "Revision imported: ${info.name}")
    }

    fun importPhoto(file: File, project: String) = run("Importing photo") {
        val captures = CameraCaptures(app)
        try {
            val source = withContext(Dispatchers.IO) {
                captures.checked(file).also {
                    require(it.isFile && it.length() > 0) { "Camera did not save a photo" }
                    FileOutputStream(it, true).use { output -> output.fd.sync() }
                }
            }
            val uri = androidx.core.content.FileProvider.getUriForFile(app, "${app.packageName}.files", source)
            documents.importDocument(uri, project)
            message(try { captures.discard(source); "Photo imported as a document" }
                catch (_: Exception) { "Photo imported; the retained capture could not be removed. Review captured photos." })
        } finally {
            val remaining = withContext(Dispatchers.IO) { captures.list() }
            mutable.update { it.copy(capturedPhotos = remaining.takeIf { photos -> photos.isNotEmpty() }) }
        }
    }

    fun reviewCapturedPhotos() = run("Checking captured photos") {
        val photos = withContext(Dispatchers.IO) { CameraCaptures(app).list() }
        mutable.update { it.copy(capturedPhotos = photos.takeIf { items -> items.isNotEmpty() }) }
        if (photos.isEmpty()) message("No captured photos need review")
    }

    fun discardCapturedPhoto(file: File) = run("Discarding captured photo") {
        val captures = CameraCaptures(app)
        val remaining = withContext(Dispatchers.IO) { captures.discard(file); captures.list() }
        mutable.update { it.copy(capturedPhotos = remaining.takeIf { photos -> photos.isNotEmpty() }) }
        message("Captured photo discarded")
    }

    fun exportDocument(id: String, uri: Uri) = run("Exporting document") {
        documents.exportDocument(id, uri)
        message("Document exported")
    }

    fun renameDocument(id: String, name: String, revision: Long) = run("Renaming document") {
        documents.rename(id, name, revision)
        message("Document renamed")
    }

    fun deleteDocument(id: String) = run("Deleting document") {
        documents.delete(id)
        message("Document deleted")
    }

    fun reviewRecoveryCopies() = run("Checking retained originals") {
        mutable.update { it.copy(recoveryCopies = documents.recoveryCopies()) }
    }

    fun cleanupRecoveryCopies() {
        val ids = mutable.value.recoveryCopies.orEmpty().filter { it.backedUp }.map { it.id }.toSet()
        dismissConfirmation()
        if (ids.isEmpty()) return
        run("Cleaning verified recovery copies") {
            val removed = documents.cleanupRecoveryCopies(ids)
            message("Removed $removed bytes of backed-up recovery originals")
        }
    }

    fun exportCsv(uri: Uri, project: String) = run("Exporting CSV") {
        DocumentPolicy.checkExportDestination(app, uri)
        LedgerExports.csv(app.contentResolver, uri, repository, project, ::progress)
        message("CSV exported")
    }

    fun exportPdf(uri: Uri, project: String) = run("Exporting PDF report") {
        DocumentPolicy.checkExportDestination(app, uri)
        val summary = repository.summary(project).first()
        val name = repository.projects.first().firstOrNull { it.id == project }?.name ?: "Local project"
        LedgerExports.pdf(app.contentResolver, uri, summary, project, name, ::progress)
        message("PDF report exported")
    }
    fun exportProject(uri: Uri, projectId: String) = run("Creating and verifying Excel project export") {
        DocumentPolicy.checkExportDestination(app, uri)
        val packageFile = ProjectWorkbookExport.create(app.cacheDir, repository, documents, projectId, ::progress)
        try {
            progress("Saving verified project package")
            LedgerExports.writing(app.contentResolver, uri) { output ->
                val written = packageFile.inputStream().use { DocumentPolicy.copy(it, output, ArchiveIO.MAX_ARCHIVE_BYTES) }
                check(written == packageFile.length()) { "Project export destination did not save the verified package completely" }
            }
            message("Project Excel package exported")
        } finally { packageFile.delete() }
    }
    fun deleteProject(projectId: String) = run("Deleting project permanently") {
        // Also when it stops part way: the project is out of sight from the start, so its reminders must be too.
        try { documents.deleteProject(projectId, ::progress) }
        finally { ReminderScheduler.refreshPosted(app, repository) }
        message("Project deleted permanently")
    }

    private suspend fun backupSettings(): JSONObject {
        val preferences = app.ledgerPreferences.data.first()
        val saved = JSONObject(preferences[stringPreferencesKey("settings")] ?: "{}")
        return JSONObject().put("project", preferences[stringPreferencesKey("project")] ?: repository.projects.first().firstOrNull()?.id.orEmpty())
            .put("reminders", saved.optBoolean("reminders")).put("showArchived", saved.optBoolean("showArchived"))
    }

    internal suspend fun applyBackupSettings(settings: JSONObject, permitted: Boolean = ReminderScheduler.permissionGranted(app)) {
        val projects = repository.projects.first()
        val selected = settings.optString("project").takeIf { id -> projects.any { it.id == id } }
            ?: projects.firstOrNull { !it.archived }?.id ?: projects.firstOrNull()?.id.orEmpty()
        // Kept as the backup says: the restart that follows finds the permission missing and tells the owner so.
        val reminders = settings.optBoolean("reminders")
        app.ledgerPreferences.edit { preferences ->
            preferences[stringPreferencesKey("project")] = selected
            preferences[stringPreferencesKey("settings")] = JSONObject().put("reminders", reminders)
                .put("showArchived", settings.optBoolean("showArchived")).toString()
        }
        ReminderScheduler.refreshPosted(app, repository)
        ReminderScheduler.setEnabled(app, reminders && permitted)
    }
}

/** Kept camera photos are not ledger documents, so no backup holds them. */
internal fun keptPhotosLeftOut(count: Int) =
    "$count kept camera ${if (count == 1) "photo is" else "photos are"} not in the backup. Import ${if (count == 1) "it" else "them"} first in Files, Kept camera photos."
