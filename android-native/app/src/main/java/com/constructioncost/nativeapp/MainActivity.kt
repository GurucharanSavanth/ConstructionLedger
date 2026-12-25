package com.constructioncost.nativeapp

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.Manifest
import android.webkit.MimeTypeMap
import android.widget.Toast
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.CreationExtras
import com.constructioncost.nativeapp.data.backup.BackupReport
import com.constructioncost.nativeapp.data.backup.NativeBackupEncryption
import com.constructioncost.nativeapp.data.local.LedgerRecoveryState
import com.constructioncost.nativeapp.data.local.LedgerRecoveryStateStore
import com.constructioncost.nativeapp.domain.AttachmentInfo
import com.constructioncost.nativeapp.domain.DocumentImportDetails
import com.constructioncost.nativeapp.domain.Money
import com.constructioncost.nativeapp.platform.CatalogSeeder
import com.constructioncost.nativeapp.platform.UiActions
import com.constructioncost.nativeapp.platform.files.AttachmentStore
import com.constructioncost.nativeapp.platform.files.CameraCaptures
import com.constructioncost.nativeapp.platform.files.DocumentPolicy
import com.constructioncost.nativeapp.platform.files.DocumentPreviewScreen
import com.constructioncost.nativeapp.platform.files.supportsLocalPreview
import androidx.activity.compose.BackHandler
import com.constructioncost.nativeapp.platform.pdf.PdfScreen
import com.constructioncost.nativeapp.ui.BuildLedgerApp
import com.constructioncost.nativeapp.ui.WebColors
import com.constructioncost.nativeapp.ui.WebTheme
import com.constructioncost.nativeapp.ui.RecoveryScreen
import com.constructioncost.nativeapp.ui.RestorePasswordDialog
import com.constructioncost.nativeapp.ui.StartupScreen
import com.constructioncost.nativeapp.ui.LedgerViewModel
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.Locale
import java.util.UUID

class MainActivity : ComponentActivity() {
    override val defaultViewModelProviderFactory: ViewModelProvider.Factory by lazy {
        object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
                if (!modelClass.isAssignableFrom(LedgerViewModel::class.java)) return super.create(modelClass, extras)
                @Suppress("UNCHECKED_CAST")
                return LedgerViewModel(applicationContext, repository, extras.createSavedStateHandle()) as T
            }
        }
    }
    internal val repository get() = (application as ConstructionApplication).repository
    internal val operations get() = (application as ConstructionApplication).operations
    private val documents get() = AttachmentStore(applicationContext, repository)
    private var startupStatus by mutableStateOf<LedgerRecoveryState?>(null)
    private var startupError by mutableStateOf<String?>(null)
    private var initializing = false
    private var currentProject = ""
    private var pendingDocumentDetails: DocumentImportDetails? = null
    private var revisionParentId: String? = null
    private var documentToExportId: String? = null
    private var exportProject = ""
    private var pendingLegacyPassword = ""
    private var pendingBackupEncrypted = false
    // An encrypted backup the user has picked, waiting for its password. Only the address is kept, never the password.
    private var pendingRestoreUri by mutableStateOf<Uri?>(null)
    private var passwordRetryUri: Uri? = null
    private var checkingRestoreUri by mutableStateOf<Uri?>(null)
    private var restoreCheck: Job? = null
    private var reminderCheck: Job? = null
    private var pendingPhotoName: String? = null
    private var pendingPhotoProject: String? = null
    private var reminderChangePending = false
    private var pendingReminder = false
    private val widgetShortcut = mutableStateOf<String?>(null)
    private var viewedPdf by mutableStateOf<AttachmentInfo?>(null)
    private var notice by mutableStateOf<String?>(null)
    private var confirmTitle by mutableStateOf("")
    private var confirmMessage by mutableStateOf("")
    private var confirmAction by mutableStateOf<(() -> Unit)?>(null)
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        handleReminderPermissionResult(granted)
    }

    private val chooseDocument = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val parent = revisionParentId.also { revisionParentId = null }
        if (uri != null) operations.importRevision(uri, currentProject, parent)
    }
    private val exportDocument = registerForActivityResult(SaveCopy()) { uri ->
        val id = documentToExportId.also { documentToExportId = null }
        if (uri != null && id != null) operations.exportDocument(id, uri)
    }
    private val createBackup = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val password = operations.pendingBackupPassword.also { operations.pendingBackupPassword = null }
        val encrypted = pendingBackupEncrypted.also { pendingBackupEncrypted = false }
        if (uri != null && encrypted && password == null) {
            // The save screen has already made the file. Left empty, it would pass for a backup.
            lifecycleScope.launch(Dispatchers.IO) { LedgerExports.discardEmpty(contentResolver, uri) }
            message("No backup was made because the app was restarted. Enter the password and make it again.")
            return@registerForActivityResult
        }
        if (uri != null) operations.createBackup(uri, password)
    }
    private val restoreBackup = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) checkRestoreFile(uri)
    }
    private val exportDiagnostic = registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                val app = application as ConstructionApplication
                val database = getDatabasePath(LedgerRecoveryStateStore.DATABASE_NAME)
                val lines = buildList {
                    add("BuildLedger recovery diagnostic")
                    add("State: ${app.recoveryState.state()}")
                    add("Detailed errors are omitted to protect financial information.")
                    listOf("", "-wal", "-shm", "-journal").forEach { suffix ->
                        val file = File(database.path + suffix)
                        add("${file.name}: exists=${file.exists()}, bytes=${file.length()}")
                    }
                    add("Attachments directory exists: ${File(filesDir, "attachments").exists()}")
                }
                DocumentPolicy.checkExportDestination(this@MainActivity, uri)
                contentResolver.openOutputStream(uri, "wt")?.bufferedWriter()?.use { it.write(lines.joinToString("\n")) }
                    ?: error("Cannot write diagnostic file")
                }
                message("Diagnostic information exported")
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (failure: Exception) { message(failure.message ?: "Diagnostic export failed") }
        }
    }
    private val restoreLegacy = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val password = pendingLegacyPassword.also { pendingLegacyPassword = "" }
        if (uri != null && password.isBlank()) { message("Re-enter the legacy recovery password after rotation or restart"); return@registerForActivityResult }
        if (uri != null) operations.inspectLegacy(uri, password)
    }
    private val exportCsv = registerForActivityResult(SaveCopy()) { uri ->
        if (uri != null) operations.exportCsv(uri, exportProject)
    }
    private val exportPdf = registerForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        if (uri != null) operations.exportPdf(uri, exportProject)
    }
    private val exportProjectPackage = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) operations.exportProject(uri, exportProject)
    }
    private val chooseDocuments = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val details = pendingDocumentDetails.also { pendingDocumentDetails = null }
        if (uris.isNotEmpty()) operations.importDocuments(uris, currentProject, details)
    }
    private val takePhoto = registerForActivityResult(ActivityResultContracts.TakePicture()) { captured ->
        val name = pendingPhotoName.also { pendingPhotoName = null }
        val project = pendingPhotoProject.also { pendingPhotoProject = null }
        if (name == null) return@registerForActivityResult
        val temporary = try { CameraCaptures(this).resolveExisting(name) } catch (failure: Exception) {
            message(failure.message ?: "Camera photo could not be recovered")
            return@registerForActivityResult
        }
        if (!captured || project == null) {
            if (temporary.length() == 0L) temporary.delete()
            message(if (temporary.isFile) "No document was added. Recover the saved photo from Files > Kept camera photos."
                else "Photo capture cancelled; no document was added")
            return@registerForActivityResult
        }
        operations.importPhoto(temporary, project)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        paleSystemBars()
        notice = savedInstanceState?.getString("notice")
        currentProject = savedInstanceState?.getString("documentProject") ?: currentProject
        exportProject = savedInstanceState?.getString("exportProject") ?: exportProject
        revisionParentId = savedInstanceState?.getString("revisionParent")
        documentToExportId = savedInstanceState?.getString("exportDocument")
        pendingBackupEncrypted = savedInstanceState?.getBoolean("backupEncrypted") ?: false
        pendingRestoreUri = savedInstanceState?.getString("restoreUri")?.let(Uri::parse)
        passwordRetryUri = savedInstanceState?.getString("restoreRetryUri")?.let(Uri::parse)
        savedInstanceState?.getString("checkingRestoreUri")?.let { checkRestoreFile(Uri.parse(it)) }
        pendingPhotoName = savedInstanceState?.getString("photoName")
        pendingPhotoProject = savedInstanceState?.getString("photoProject")
        pendingDocumentDetails = savedInstanceState?.getStringArrayList("documentDetails")?.takeIf { it.size == 7 }?.let {
            DocumentImportDetails(it[0], it[1], it[2], it[3], it[4], it[5], it[6].ifBlank { null })
        }
        pendingReminder = intent.hasExtra(ReminderScheduler.PROJECT_EXTRA) && (savedInstanceState?.getBoolean("pendingReminder") ?: true)
        if (!operations.state.value.busy) initializeLedger(savedInstanceState, allowShortcut = true)
        val actions = UiActions(
            importDocument = { project -> currentProject = project; revisionParentId = null; pendingDocumentDetails = null; chooseDocuments.launch(arrayOf("*/*")) },
            importDetailedDocuments = { project, details -> currentProject = project; revisionParentId = null; pendingDocumentDetails = details; chooseDocuments.launch(arrayOf("*/*")) },
            capturePhoto = { project -> capturePhoto(project) },
            viewDocument = { info -> if (info.mimeType == "application/pdf" || supportsLocalPreview(info.mimeType)) viewedPdf = info
                else lifecycleScope.launch { launchSafe { viewExternal(info) } } },
            shareDocument = { id -> lifecycleScope.launch { launchSafe { startActivity(Intent.createChooser(documents.shareIntent(id), "Share document")) } } },
            exportDocument = { info -> documentToExportId = info.id; exportDocument.launch(info.name) },
            renameDocument = { info, name -> operations.renameDocument(info.id, name, info.revision) },
            deleteDocument = { info -> confirm("Delete document?", "Remove ${info.name} from private app storage? Linked originals cannot be deleted until their links are removed.") {
                operations.deleteDocument(info.id)
            } },
            newRevision = { info -> currentProject = info.projectId; revisionParentId = info.id; chooseDocument.launch(arrayOf("*/*")) },
            createBackup = { password -> operations.pendingBackupPassword = password; pendingBackupEncrypted = password != null; createBackup.launch(if (password == null) "BuildLedger-backup.zip" else "BuildLedger-backup.blbackup") },
            restoreBackup = { chooseBackupToRestore() },
            importLegacy = { password -> pendingLegacyPassword = password; restoreLegacy.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) },
            exportCsv = { project -> exportProject = project; exportCsv.launch("BuildLedger-ledger-${java.time.LocalDate.now()}.csv") },
            exportPdf = { project -> exportProject = project; exportPdf.launch("BuildLedger-report-${java.time.LocalDate.now()}.pdf") },
            exportProject = { project -> exportProject = project; exportProjectPackage.launch("BuildLedger-${project.take(8)}-${java.time.LocalDate.now()}.zip") },
            deleteProject = operations::deleteProject,
            manageRecoveryCopies = operations::reviewRecoveryCopies,
            manageCapturedPhotos = { operations.reviewCapturedPhotos() },
            notifyMessage = ::message,
            setReminders = ::requestReminders
        )
        setContent {
            WebTheme {
                val operation by operations.state.collectAsStateWithLifecycle()
                LaunchedEffect(operation.busy, operation.message, operation.refreshLedger) {
                    if (operation.busy || isFinishing) return@LaunchedEffect
                    if (operation.refreshLedger) {
                        // This screen closes, so what there is to say about the restore is left for the next one.
                        operations.reopening()
                        restartAfterRestore()
                    } else {
                        operation.message?.let(::message)
                        // A wrong password asks again for the same file, so the file need not be chosen twice.
                        if (operation.message?.startsWith("Incorrect backup password") == true) passwordRetryUri?.let { pendingRestoreUri = it }
                        passwordRetryUri = null
                        operations.acknowledge()
                        if (startupStatus == null) initializeLedger(savedInstanceState)
                    }
                }
                val ledgerState = rememberSaveableStateHolder()
                val pdf = viewedPdf
                if (pdf == null) when (val state = startupStatus) {
                    null -> StartupScreen()
                    LedgerRecoveryState.HEALTHY_EXISTING_DATABASE -> ledgerState.SaveableStateProvider("ledger") {
                        BuildLedgerApp(repository, actions,
                            onRecoveryDiagnostic = { exportDiagnostic.launch("BuildLedger-diagnostic.txt") },
                            onRecoveryRetry = ::retryLedger, shortcut = widgetShortcut)
                    }
                    else -> RecoveryScreen(state, startupError, ::retryLedger, { chooseBackupToRestore() },
                        { exportDiagnostic.launch("BuildLedger-diagnostic.txt") })
                }
                else if (pdf.mimeType == "application/pdf") {
                    BackHandler { viewedPdf = null }
                    PdfScreen(pdf, documents, { lifecycleScope.launch { launchSafe { viewExternal(pdf) } } }) { viewedPdf = null }
                } else DocumentPreviewScreen(pdf, documents, { viewedPdf = null }, {
                    lifecycleScope.launch { launchSafe { viewExternal(pdf) } }
                })
                val action = confirmAction
                if (action != null) AlertDialog(onDismissRequest = { confirmAction = null },
                    title = { Text(confirmTitle) }, text = {
                        Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                            Text(confirmMessage)
                        }
                    },
                    confirmButton = { TextButton({ confirmAction = null; action() }) { Text(confirmTitle.removeSuffix("?")) } },
                    dismissButton = { TextButton({ confirmAction = null }) { Text("Cancel") } })
                operation.confirmation?.let { report -> AlertDialog(onDismissRequest = operations::dismissConfirmation,
                    title = { Text(if (operation.recovery) "Restore verified backup?" else "Replace local ledger?") },
                    text = { Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) { Text(restoreSummary(report)) } },
                    confirmButton = { TextButton(operations::confirmRestore) { Text("Restore") } },
                    dismissButton = { TextButton(operations::dismissConfirmation) { Text("Cancel") } }) }
                pendingRestoreUri?.let { uri -> RestorePasswordDialog(
                    submit = { password -> pendingRestoreUri = null; passwordRetryUri = uri; operations.inspectRestore(uri, password) },
                    cancel = { pendingRestoreUri = null }) }
                if (checkingRestoreUri != null) AlertDialog(onDismissRequest = {}, confirmButton = {},
                    title = { Text("Checking the file") }, text = { LinearProgressIndicator() },
                    dismissButton = { TextButton({ restoreCheck?.cancel(); checkingRestoreUri = null }) { Text("Cancel") } })
                operation.recoveryCopies?.let { sets -> AlertDialog(onDismissRequest = operations::dismissConfirmation,
                    title = { Text("Retained originals") },
                    text = { Text("${sets.sumOf { it.totalBytes }} bytes in ${sets.size} known recovery sets. " +
                        "${sets.count { it.backedUp }} sets can be removed after a verified backup. " +
                        "Copies absent from that backup, unknown originals and database recovery files are retained.") },
                    confirmButton = { if (sets.any { it.backedUp }) TextButton(operations::cleanupRecoveryCopies) { Text("Remove backed-up copies") } },
                    dismissButton = { TextButton(operations::dismissConfirmation) { Text("Keep copies") } }) }
                operation.capturedPhotos?.takeIf { startupStatus == LedgerRecoveryState.HEALTHY_EXISTING_DATABASE }
                    ?.let { photos -> AlertDialog(onDismissRequest = operations::dismissConfirmation,
                    title = { Text("Kept camera photos") },
                    text = { Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState())) {
                        Text("These photos were kept after a capture or interrupted import. Check saved documents before importing again into the selected project.")
                        if (photos.isEmpty()) Text("No kept camera photos.")
                        photos.forEachIndexed { index, photo ->
                            Text("Photo ${index + 1} · ${photo.length()} bytes")
                            TextButton({ lifecycleScope.launch { launchSafe { viewCapturedPhoto(photo) } } }) { Text("View photo ${index + 1}") }
                            // This list also opens by itself after a failed import, so the project is the one selected now.
                            TextButton({ operations.importPhoto(photo, ViewModelProvider(this@MainActivity)[LedgerViewModel::class.java].state.value.projectId) }) { Text("Import photo ${index + 1} into selected project") }
                            TextButton({
                                operations.dismissConfirmation()
                                confirm("Discard kept photo?", "Permanently delete this captured photo without importing it?") {
                                    operations.discardCapturedPhoto(photo)
                                }
                            }) { Text("Discard photo ${index + 1}") }
                        }
                    } },
                    confirmButton = { TextButton(operations::dismissConfirmation) { Text("Keep for later") } }) }
                if (operation.busy) AlertDialog(onDismissRequest = {}, confirmButton = {},
                        title = { Text(operation.phase) },
                        text = { Column { LinearProgressIndicator(); Text("Please wait until this operation finishes.") } },
                        dismissButton = { if (operation.cancellable) TextButton(operations::cancel) { Text("Cancel") } })
                notice?.let { text -> AlertDialog(onDismissRequest = { notice = null },
                    text = { Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) { Text(text) } },
                    confirmButton = { TextButton({ notice = null }) { Text("OK") } }) }
            }
        }
    }

    /** The file comes first. Only an encrypted one then asks for its password, before anything is read beyond its first bytes. */
    private fun chooseBackupToRestore() = restoreBackup.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))

    /** A document provider may have to fetch the file first, so the pick is kept (and saved) until this check ends. */
    internal fun checkRestoreFile(uri: Uri) {
        restoreCheck?.cancel()
        checkingRestoreUri = uri
        restoreCheck = lifecycleScope.launch {
            val encrypted = try {
                withContext(Dispatchers.IO) { contentResolver.openInputStream(uri)?.use { NativeBackupEncryption.isEncrypted(it) } }
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (failure: Exception) { null }
            checkingRestoreUri = null
            when (encrypted) {
                null -> message("Cannot open the selected backup. Choose the file again.")
                true -> pendingRestoreUri = uri
                false -> operations.inspectRestore(uri, null)
            }
        }
    }

    private fun confirm(title: String, message: String, action: () -> Unit) {
        confirmTitle = title; confirmMessage = message; confirmAction = action
    }
    private fun retryLedger() {
        val app = application as ConstructionApplication
        // A restore that was cut off put the ledger aside. Retry brings it back, which needs the database closed.
        if (app.recoveryState.state() == LedgerRecoveryState.RESTORE_IN_PROGRESS) app.closeAndResetRepository()
        if (app.recoveryState.isRecoveryRequired() && !app.recoveryState.clearForSafeOpenRetry()) {
            message("Select a verified backup to continue recovery")
            return
        }
        initializeLedger(null)
        // The Recovery screen stopped the daily check, and no resume follows a Retry.
        checkReminders()
    }

    private fun initializeLedger(savedInstanceState: Bundle?, allowShortcut: Boolean = false) {
        if (initializing) return
        initializing = true
        startupStatus = null
        startupError = null
        val app = application as ConstructionApplication
        val recovery = app.recoveryState
        lifecycleScope.launch {
            app.ledgerLifecycleMutex.withLock {
                if (allowShortcut && savedInstanceState != null && app.startupCompleted && withContext(Dispatchers.IO) { recovery.isLedgerValidated() }) {
                    val restored = try {
                        savedInstanceState.getString("viewedPdf")?.let { viewedPdf = repository.attachment(it) }
                        true
                    } catch (cancelled: CancellationException) { initializing = false; throw cancelled
                    } catch (failure: Exception) { false }
                    if (restored) {
                        startupStatus = LedgerRecoveryState.HEALTHY_EXISTING_DATABASE
                        initializing = false
                        if (pendingReminder) openReminderProject()
                        return@launch
                    }
                }
                app.startupCompleted = false
                try {
                    val initial = withContext(Dispatchers.IO) { recovery.inspectBeforeOpen() }
                    if (recovery.isRecoveryRequired()) {
                        startupStatus = initial
                        startupError = "Existing app data was found without a safely openable ledger."
                        return@launch
                    }
                    app.checkLedgerOnce()
                    withContext(Dispatchers.IO) {
                        DocumentPolicy.cleanupCameraFiles(File(cacheDir, "exports"), pendingPhotoName, System.currentTimeMillis())
                    }
                    val seeder = CatalogSeeder(applicationContext, repository)
                    repository.projects.first().forEach { seeder.seed(it.id) }
                    val pendingDeletions = documents.retryProjectDeletions()
                    if (pendingDeletions.isNotEmpty()) message("A project deletion is still pending cleanup. Its originals and recovery marker were kept.")
                    documents.reconcile()
                    savedInstanceState?.getString("viewedPdf")?.let { viewedPdf = repository.attachment(it) }
                    app.startupCompleted = true
                    startupStatus = LedgerRecoveryState.HEALTHY_EXISTING_DATABASE
                    if (pendingReminder) openReminderProject()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    if (!recovery.isRecoveryRequired()) {
                        recovery.markRecoveryRequired(LedgerRecoveryState.DATABASE_OPEN_FAILURE,
                            failure.message ?: "The local database could not be safely opened.")
                    }
                    startupError = failure.message ?: "The local ledger could not be safely opened."
                    startupStatus = recovery.state()
                } finally { initializing = false }
            }
        // A widget drawn while startup held the lock is blank, and the owner may already have left.
        }.invokeOnCompletion { LedgerWidget.refresh(applicationContext) }
    }

    override fun onResume() {
        super.onResume()
        checkReminders()
    }

    private fun checkReminders() {
        reminderCheck?.cancel()
        reminderCheck = lifecycleScope.launch {
            try {
                snapshotFlow { startupStatus }.first { it != null }
                if (startupStatus != LedgerRecoveryState.HEALTHY_EXISTING_DATABASE) {
                    ReminderScheduler.setEnabled(applicationContext, false)
                    return@launch
                }
                val model = ViewModelProvider(this@MainActivity)[LedgerViewModel::class.java]
                // After Retry the model still says recovery until the ledger screen starts it again.
                val recovery = (application as ConstructionApplication).recoveryState
                model.state.first { !it.recoveryRequired || recovery.isRecoveryRequired() }
                if (model.reconcileReminders()) {
                    message("Notification permission is off. Reminders cannot run; enable them again in Settings.")
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                Log.w("BuildLedger", "Local reminder scheduling failed: ${failure.javaClass.simpleName}")
                message("Local reminders could not be scheduled. Try again in Settings.")
            }
        }
    }

    // Leaving the app is when the home screen, and so the widget, comes into view.
    override fun onStop() {
        super.onStop()
        LedgerWidget.refresh(applicationContext)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        pendingReminder = intent.hasExtra(ReminderScheduler.PROJECT_EXTRA)
        if (startupStatus == LedgerRecoveryState.HEALTHY_EXISTING_DATABASE) openReminderProject()
    }

    private fun openReminderProject() {
        pendingReminder = false
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        val projectId = intent.getStringExtra(ReminderScheduler.PROJECT_EXTRA) ?: return
        intent.removeExtra(ReminderScheduler.PROJECT_EXTRA)
        // A widget button also names what to open. This activity is exported, so nothing here saves anything.
        val target = intent.getStringExtra(LedgerWidget.TARGET_EXTRA)
        intent.removeExtra(LedgerWidget.TARGET_EXTRA)
        lifecycleScope.launch {
            val model = ViewModelProvider(this@MainActivity)[LedgerViewModel::class.java]
            model.state.first { it.ready }
            if (repository.projects.first().any { it.id == projectId && !it.archived }) {
                model.selectProject(projectId)
                if (target != null) { viewedPdf = null; widgetShortcut.value = target }
            } else message(if (target == null) "The reminder's project is no longer available." else "The widget's project is no longer available.")
        }
    }

    private fun requestReminders(enabled: Boolean) {
        if (enabled && !ReminderScheduler.permissionGranted(this)) {
            if (reminderChangePending) return
            reminderChangePending = true
            try { notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS) }
            catch (failure: Exception) {
                reminderChangePending = false
                message("Notification permission could not be requested. Try again in Settings.")
            }
        } else {
            applyReminderState(enabled)
            if (enabled && !ReminderScheduler.allowedByAndroid(this))
                message("Reminders are on, but Android has this app's notifications turned off. Allow them in Android's settings.")
        }
    }

    internal fun handleReminderPermissionResult(granted: Boolean) {
        reminderChangePending = false
        if (!granted || !ReminderScheduler.permissionGranted(this)) message("Enable notification permission to receive reminders")
        applyReminderState(granted)
    }

    private fun applyReminderState(enabled: Boolean) {
        ViewModelProvider(this)[LedgerViewModel::class.java].applyReminderPermissionResult(enabled)
    }
    private fun restartAfterRestore() {
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }
    private fun restoreSummary(report: BackupReport): String {
        val labels = mapOf(
            "projects" to "Projects", "budgets" to "Budgets", "classifications" to "Categories",
            "vendors" to "Vendors", "commitments" to "Commitments", "instalments" to "Instalments",
            "expenses" to "Expenses", "expense_lines" to "Expense lines",
            "classification_allocations" to "Expense classifications", "planned_classifications" to "Plan classifications",
            "payments" to "Cash transactions", "payment_allocations" to "Payment allocations",
            "attachments" to "Documents", "activity_entries" to "Work logs",
            "attachment_links" to "Document links", "reminders" to "Reminders",
            "audit_records" to "Change log entries", "import_records" to "Import records"
        )
        val counts = report.counts.entries.joinToString("\n") { (table, count) ->
            "${labels[table] ?: table.replace('_', ' ')}: $count"
        }
        return "Verified ${if (report.format == "BuildLedgerLegacy") "legacy project" else "backup"} contains:\n" +
            "$counts\nOriginal files: ${report.fileCount}\n\n" +
            "Candidate totals across all projects:\n" +
            "Recorded cost: ${Money.format(report.financials.recordedPaise)}\n" +
            "Net cash paid: ${Money.format(report.financials.paidPaise)}\n" +
            "Outstanding cost: ${Money.format(report.financials.outstandingPaise)}\n\n" +
            "This replaces the current local ledger."
    }
    private fun capturePhoto(project: String) {
        if (pendingPhotoName != null) { message("Finish the current photo capture first"); return }
        val name = "photo-${UUID.randomUUID()}.jpg"
        var temporary: File? = null
        try {
            require(project.isNotBlank()) { "Choose a project before taking a photo" }
            val file = CameraCaptures(this).create(name)
            temporary = file
            val uri = FileProvider.getUriForFile(this, "$packageName.files", file)
            pendingPhotoName = name
            pendingPhotoProject = project
            takePhoto.launch(uri)
        } catch (failure: Exception) {
            pendingPhotoName = null
            pendingPhotoProject = null
            temporary?.takeIf { it.length() == 0L }?.delete()
            message(if (failure is ActivityNotFoundException) "No camera app is available; no document was added"
                else failure.message ?: "Could not start camera; no document was added")
        }
    }
    private suspend fun launchSafe(action: suspend () -> Unit) {
        try { action() } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { message(failure.message ?: "Operation failed") }
    }
    override fun onSaveInstanceState(outState: Bundle) {
        pendingDocumentDetails?.let { outState.putStringArrayList("documentDetails", arrayListOf(it.category, it.status, it.revisionLabel, it.work, it.place, it.notes, it.expenseId.orEmpty())) }
        outState.putString("documentProject", currentProject); outState.putString("exportProject", exportProject)
        outState.putString("revisionParent", revisionParentId); outState.putString("exportDocument", documentToExportId)
        outState.putString("viewedPdf", viewedPdf?.id)
        outState.putString("notice", notice)
        outState.putBoolean("backupEncrypted", pendingBackupEncrypted)
        outState.putString("restoreUri", pendingRestoreUri?.toString())
        outState.putString("restoreRetryUri", passwordRetryUri?.toString())
        outState.putString("checkingRestoreUri", checkingRestoreUri?.toString())
        outState.putBoolean("pendingReminder", pendingReminder)
        outState.putString("photoName", pendingPhotoName)
        outState.putString("photoProject", pendingPhotoProject)
        super.onSaveInstanceState(outState)
    }
    /** Android cuts a toast after two lines, about 60 characters at normal text size. Anything longer stays in a box until it is read. */
    internal fun message(text: String) {
        if (text.length * resources.configuration.fontScale <= 60) return Toast.makeText(this, text, Toast.LENGTH_LONG).show()
        val waiting = notice
        notice = if (waiting == null) text else if (text in waiting) waiting else "$waiting\n\n$text"
    }
    private fun viewCapturedPhoto(photo: File) {
        val file = CameraCaptures(this).checked(photo)
        val uri = FileProvider.getUriForFile(this, "$packageName.files", file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "image/jpeg")
            clipData = ClipData.newRawUri("Kept camera photo", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try { startActivity(intent) } catch (_: ActivityNotFoundException) { message("No installed app can view this photo") }
    }
    private suspend fun viewExternal(info: AttachmentInfo) {
        // The update permission must not let an imported file reach the package installer.
        if (info.mimeType.trim().equals("application/vnd.android.package-archive", true)) return message("Export this file to open it")
        val intent = viewIntent(info)
        try { startActivity(intent) } catch (_: ActivityNotFoundException) { message("No installed app can view this file type") }
    }
    internal suspend fun viewIntent(info: AttachmentInfo): Intent {
        val file = withContext(Dispatchers.IO) { documents.verifiedFile(info) }
        // Stored names are random, so the other app is told the file's own.
        val uri = FileProvider.getUriForFile(this, "$packageName.files", file, info.name)
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, info.mimeType)
            clipData = ClipData.newRawUri(info.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    /** Before Android 15 the system paints the bars itself, grey behind the clock and black behind its buttons, and the app's dark icons are lost on them. */
    @Suppress("DEPRECATION")
    private fun paleSystemBars() {
        if (Build.VERSION.SDK_INT >= 35) return
        window.statusBarColor = WebColors.background.toArgb()
        window.navigationBarColor = Color.White.toArgb()
        WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightNavigationBars = true
    }
}

/**
 * Asks where to save a copy, as the type the name's own ending stands for. With any other type Android takes the whole name
 * for the stem and numbers a second copy after the ending, "scan.pdf (1)", which no app opens.
 */
internal class SaveCopy : ActivityResultContracts.CreateDocument("application/octet-stream") {
    override fun createIntent(context: Context, input: String): Intent {
        val intent = super.createIntent(context, input)
        val type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(input.substringAfterLast('.', "").lowercase(Locale.ROOT))
        return if (type == null) intent else intent.setType(type)
    }
}
