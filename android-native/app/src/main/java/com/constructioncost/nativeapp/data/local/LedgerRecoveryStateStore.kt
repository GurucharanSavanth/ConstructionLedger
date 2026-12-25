package com.constructioncost.nativeapp.data.local

import android.content.Context
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteException
import androidx.core.util.AtomicFile
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import com.constructioncost.nativeapp.platform.files.DocumentPolicy
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

enum class LedgerRecoveryState {
    NEW_INSTALL,
    HEALTHY_EXISTING_DATABASE,
    DATABASE_OPEN_FAILURE,
    DATABASE_CORRUPTION,
    DATABASE_MIGRATION_FAILURE,
    DATABASE_MISSING_WITH_EXISTING_USER_ARTIFACTS,
    PREFERENCES_UNAVAILABLE,
    RESTORE_IN_PROGRESS,
    RECOVERY_REQUIRED
}

/** Durable recovery state lives outside Room and DataStore. */
class LedgerRecoveryStateStore(context: Context) {
    private val appContext = context.applicationContext
    private val root = appContext.filesDir
    private val recoveryFile = AtomicFile(File(root, RECOVERY_FILE))
    private val installFile = AtomicFile(File(root, INSTALL_FILE))
    private val key = root.absolutePath

    fun state(): LedgerRecoveryState {
        // The latch is never older than the file, which cannot be written on a full phone.
        recoveryPaths[key]?.let { return it }
        if (listOf("", ".bak", ".new").any { File(recoveryFile.baseFile.path + it).exists() }) return readRecoveryState()
        return if (installFile.baseFile.exists()) LedgerRecoveryState.HEALTHY_EXISTING_DATABASE else LedgerRecoveryState.NEW_INSTALL
    }

    fun inspectBeforeOpen(): LedgerRecoveryState {
        val current = state()
        if (current in RECOVERY_STATES) return current
        val database = appContext.getDatabasePath(DATABASE_NAME)
        if (database.exists()) return LedgerRecoveryState.HEALTHY_EXISTING_DATABASE
        val companions = listOf("-wal", "-shm", "-journal").any { File(database.path + it).exists() }
        val userArtifacts = root.walkTopDown().any { file ->
            file.isDirectory && file.name in setOf("attachments", "attachment-trash") ||
                file.isFile && !(file.parentFile == root && file.name in PROFILE_CACHE_FILES) &&
                    (!file.toRelativeString(root).replace('\\', '/').startsWith("datastore/") || file.length() > 0) &&
                    file.absolutePath !in setOf(recoveryFile.baseFile.absolutePath, installFile.baseFile.absolutePath) &&
                    (!file.name.endsWith(".bak") || file.name == "$INSTALL_FILE.bak")
        }
        if (installFile.baseFile.exists() || companions || userArtifacts) {
            markRecoveryRequired(
                LedgerRecoveryState.DATABASE_MISSING_WITH_EXISTING_USER_ARTIFACTS,
                "The ledger database is missing while application data remains."
            )
            return LedgerRecoveryState.DATABASE_MISSING_WITH_EXISTING_USER_ARTIFACTS
        }
        return LedgerRecoveryState.NEW_INSTALL
    }

    // What a restore put aside stays named in the marker, whatever else goes wrong while it runs.
    fun markRecoveryRequired(state: LedgerRecoveryState, detail: String) =
        mark(state, (readMarker() ?: JSONObject()).put("detail", detail.take(2000)))

    private fun mark(state: LedgerRecoveryState, marker: JSONObject) {
        require(state in RECOVERY_STATES)
        recoveryPaths[key] = state
        try { write(recoveryFile, marker.put("state", state.name).toString()) }
        catch (_: IOException) {
            // The in-process latch still blocks writes and file cleanup if durable marker storage is unavailable.
        }
    }

    private fun write(file: AtomicFile, text: String) {
        val stream = file.startWrite()
        try {
            stream.write(text.toByteArray())
            file.finishWrite(stream)
        } catch (failure: Throwable) {
            file.failWrite(stream)
            throw failure
        }
    }

    /**
     * Moves the ledger files and originals aside for a restore, after a checked copy of the ledger files. The marker says
     * where they went, so [putBackAfterRestore] can undo it, also after the app was stopped. Fails with everything in
     * place when the copy or the marker cannot be written. The database must be closed.
     */
    fun setAsideForRestore() {
        putBackAfterRestore()
        val previous = state()
        val preserved = File(root, PRESERVED_DIRECTORY).apply { check(isDirectory || mkdirs()) { "Cannot keep the existing ledger; nothing was changed" } }
        val aside = File(preserved, "${System.currentTimeMillis()}-${UUID.randomUUID()}")
        val moving = DATABASE_FILES.filter { placeOf(it).isFile } + ORIGINALS.filter { placeOf(it).exists() }
        try {
            check(aside.mkdirs()) { "Cannot keep the existing ledger; nothing was changed" }
            val copies = JSONArray()
            for (name in moving - ORIGINALS) {
                val source = placeOf(name)
                val copy = File(aside, "copy-$name")
                source.inputStream().use { input -> FileOutputStream(copy).use { output -> input.copyTo(output); output.fd.sync() } }
                val hash = DocumentPolicy.sha256(copy)
                check(copy.length() == source.length() && hash == DocumentPolicy.sha256(source)) { "Recovery copy verification failed" }
                copies.put(JSONObject().put("file", name).put("bytes", copy.length()).put("sha256", hash))
            }
            File(aside, "database-files.json").writeText(JSONObject().put("files", copies).toString())
            write(recoveryFile, JSONObject().put("state", LedgerRecoveryState.RESTORE_IN_PROGRESS.name)
                .put("detail", "A user-selected backup is being restored.").put("previousState", previous.name)
                .put("setAside", aside.name).put("moving", JSONArray(moving)).toString())
            check(readMarker()?.optString("setAside") == aside.name) { "Cannot record the restore; nothing was changed" }
        } catch (failure: Throwable) {
            // Only the copies made above are in there; the originals of them have not moved.
            aside.deleteRecursively()
            throw failure
        }
        recoveryPaths[key] = LedgerRecoveryState.RESTORE_IN_PROGRESS
        for (name in moving) move(placeOf(name), File(aside, asideName(name)))
    }

    /**
     * Brings back what [setAsideForRestore] moved when the restore did not finish, together with the state before it.
     * What the restore had written so far goes aside instead. Safe to repeat, so a stop part way is finished by the next
     * call. The database must be closed. False when nothing is put aside.
     */
    fun putBackAfterRestore(): Boolean {
        val marker = readMarker() ?: return false
        if (marker.optString("setAside").isBlank()) adoptEarlierSetAside(marker)
        val name = marker.optString("setAside").ifBlank { return false }
        val aside = DocumentPolicy.safeFile(File(root, PRESERVED_DIRECTORY), name)
        val moving = marker.getJSONArray("moving").let { names -> (0 until names.length()).map(names::getString) }
        for (item in DATABASE_FILES + ORIGINALS) {
            val place = placeOf(item)
            val old = File(aside, asideName(item))
            // One that was never listed is the restore's own. A listed one is the old one again unless that is still aside.
            if (place.exists() && (old.exists() || item !in moving)) {
                if (item in ORIGINALS) DocumentPolicy.clearUnfinishedCopies(place)
                move(place, File(aside, "unfinished-${UUID.randomUUID()}-$item"))
            }
            if (old.exists()) move(old, place)
        }
        mark(recoveryState(marker.optString("previousState")), JSONObject().put("detail", "A restore did not finish. The ledger it was replacing is back."))
        // With the ledger in place again, the copies made before it moved are only duplicates that take up room.
        for (item in DATABASE_FILES) if (placeOf(item).exists()) File(aside, "copy-$item").delete()
        if (aside.list().orEmpty().none { it.startsWith("copy-") }) File(aside, "database-files.json").delete()
        aside.delete()
        return true
    }

    /**
     * An earlier version moved the ledger aside without recording where, and a restore that then failed left the phone on the
     * Recovery screen for good. With exactly one folder ever made, holding a ledger, that is the one. Otherwise it cannot be
     * told which is right, and a backup is asked for as before.
     */
    private fun adoptEarlierSetAside(marker: JSONObject) {
        if (marker.optString("state") != LedgerRecoveryState.RESTORE_IN_PROGRESS.name) return
        val aside = File(root, PRESERVED_DIRECTORY).listFiles()?.singleOrNull() ?: return
        if (!File(aside, asideName(DATABASE_NAME)).isFile) return
        marker.put("setAside", aside.name).put("previousState", LedgerRecoveryState.DATABASE_OPEN_FAILURE.name)
            .put("moving", JSONArray((DATABASE_FILES + ORIGINALS).filter { File(aside, asideName(it)).exists() }))
        // Recorded before anything moves, so a stop part way is finished by the next call.
        write(recoveryFile, marker.toString())
    }

    /** Whether a restore has moved the ledger aside and not finished. */
    fun hasSetAside() = !readMarker()?.optString("setAside").isNullOrBlank()

    /**
     * The restored ledger is saved. If the app stops before it has been checked, Retry must open it, not bring back the
     * ledger it replaced.
     */
    fun keepRestored() {
        if (hasSetAside()) mark(LedgerRecoveryState.DATABASE_OPEN_FAILURE,
            JSONObject().put("detail", "A restore finished. Retry to check the restored ledger."))
    }

    /** The room the copy made by [setAsideForRestore] takes. */
    fun setAsideBytes() = DATABASE_FILES.sumOf { placeOf(it).length() }

    /** The restored ledger is saved, so the one put aside stays there. The new one is still checked like any ledger at start. */
    fun restoreCommitted() {
        recoveryFile.delete()
        recoveryPaths.remove(key)
        validatedPaths.remove(key)
    }

    private fun placeOf(name: String) = if (name in ORIGINALS) File(root, name) else File(appContext.getDatabasePath(DATABASE_NAME).parentFile, name)
    private fun asideName(name: String) = if (name in ORIGINALS) name else "live-$name"
    private fun move(from: File, to: File) = check(from.renameTo(to)) { "Could not move ${from.name}; it is kept in private storage" }

    fun markLedgerValidated() {
        // Rewritten only when it differs: this runs at every start, and a full phone must not lock a healthy ledger.
        if (runCatching { installFile.baseFile.readText() }.getOrNull() != INSTALLED) write(installFile, INSTALLED)
        recoveryFile.delete()
        recoveryPaths.remove(key)
        validatedPaths += key
    }

    fun clearForSafeOpenRetry(): Boolean {
        try { putBackAfterRestore() } catch (_: Exception) { return false }
        if (state() !in setOf(
                LedgerRecoveryState.DATABASE_OPEN_FAILURE,
                LedgerRecoveryState.DATABASE_CORRUPTION,
                LedgerRecoveryState.DATABASE_MIGRATION_FAILURE
            )) return false
        restoreCommitted()
        return !recoveryFile.baseFile.exists() && !File(recoveryFile.baseFile.path + ".bak").exists()
    }

    fun isRecoveryRequired(): Boolean = recoveryPaths.containsKey(key) ||
        listOf("", ".bak", ".new").any { File(recoveryFile.baseFile.path + it).exists() } || state() in RECOVERY_STATES

    fun isLedgerValidated(): Boolean = key in validatedPaths && !isRecoveryRequired()

    fun beginStartup() {
        validatedPaths.remove(key)
    }

    private fun readRecoveryState() = recoveryState(readMarker()?.optString("state"))

    private fun recoveryState(name: String?) = RECOVERY_STATES.firstOrNull { it.name == name } ?: LedgerRecoveryState.RECOVERY_REQUIRED

    // Before Android 11 an unfinished write leaves the last good marker as .bak.
    private fun readMarker(): JSONObject? = listOf(".bak", "").firstNotNullOfOrNull { suffix ->
        runCatching { JSONObject(File(recoveryFile.baseFile.path + suffix).readText()) }.getOrNull()
    }

    companion object {
        const val DATABASE_NAME = "ledger.db"
        private const val RECOVERY_FILE = "ledger-recovery-state.json"
        private const val INSTALL_FILE = "ledger-install-state"
        private const val INSTALLED = "ledger-v5-validated"
        private const val PRESERVED_DIRECTORY = "recovery-preserved"
        private val DATABASE_FILES = listOf("", "-wal", "-shm", "-journal", ".restore-revision", ".restore-revision.bak", ".restore-revision.new").map { DATABASE_NAME + it }
        private val ORIGINALS = listOf("attachments", "attachment-trash")
        // AndroidX can write these caches before the first ledger is opened.
        private val PROFILE_CACHE_FILES = setOf("profileInstalled", "profileinstaller_profileWrittenFor_lastUpdateTime.dat")
        private val recoveryPaths = ConcurrentHashMap<String, LedgerRecoveryState>()
        private val validatedPaths = ConcurrentHashMap.newKeySet<String>()
        private val RECOVERY_STATES = setOf(
            LedgerRecoveryState.DATABASE_OPEN_FAILURE,
            LedgerRecoveryState.DATABASE_CORRUPTION,
            LedgerRecoveryState.DATABASE_MIGRATION_FAILURE,
            LedgerRecoveryState.DATABASE_MISSING_WITH_EXISTING_USER_ARTIFACTS,
            LedgerRecoveryState.RESTORE_IN_PROGRESS,
            LedgerRecoveryState.RECOVERY_REQUIRED
        )
    }
}

internal class PreservingSQLiteOpenHelperFactory(
    context: Context,
    private val delegate: SupportSQLiteOpenHelper.Factory = FrameworkSQLiteOpenHelperFactory()
) : SupportSQLiteOpenHelper.Factory {
    private val recovery = LedgerRecoveryStateStore(context)

    override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper {
        val callback = configuration.callback
        val guarded = object : SupportSQLiteOpenHelper.Callback(callback.version) {
            override fun onConfigure(db: SupportSQLiteDatabase) = forward { callback.onConfigure(db) }
            override fun onCreate(db: SupportSQLiteDatabase) = forward { callback.onCreate(db) }
            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {
                try {
                    callback.onUpgrade(db, oldVersion, newVersion)
                } catch (failure: Throwable) {
                    recovery.markRecoveryRequired(LedgerRecoveryState.DATABASE_MIGRATION_FAILURE, failure.message ?: "Database migration failed")
                    throw failure
                }
            }
            override fun onDowngrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = callback.onDowngrade(db, oldVersion, newVersion)
            override fun onOpen(db: SupportSQLiteDatabase) = forward { callback.onOpen(db) }
            override fun onCorruption(db: SupportSQLiteDatabase) {
                recovery.markRecoveryRequired(LedgerRecoveryState.DATABASE_CORRUPTION, "SQLite reported ledger corruption.")
                throw SQLiteDatabaseCorruptException("Ledger database corruption detected; original database files were preserved.")
            }
        }
        val safeConfiguration = SupportSQLiteOpenHelper.Configuration.builder(configuration.context)
            .name(configuration.name)
            .callback(guarded)
            .noBackupDirectory(configuration.useNoBackupDirectory)
            .allowDataLossOnRecovery(false)
            .build()
        val helper = delegate.create(safeConfiguration)
        return object : SupportSQLiteOpenHelper by helper {
            private fun ensureAllowed() {
                if (configuration.name == LedgerRecoveryStateStore.DATABASE_NAME && recovery.isRecoveryRequired() &&
                    recovery.state() != LedgerRecoveryState.RESTORE_IN_PROGRESS) {
                    throw SQLiteException("Ledger recovery is required; database opening is blocked to preserve existing data.")
                }
            }
            override val readableDatabase: androidx.sqlite.db.SupportSQLiteDatabase
                get() { ensureAllowed(); return helper.readableDatabase }
            override val writableDatabase: androidx.sqlite.db.SupportSQLiteDatabase
                get() { ensureAllowed(); return helper.writableDatabase }
        }
    }

    private inline fun forward(block: () -> Unit) {
        try { block() } catch (failure: Throwable) {
            recovery.markRecoveryRequired(LedgerRecoveryState.DATABASE_OPEN_FAILURE, failure.message ?: "SQLite initialization failed")
            throw failure
        }
    }
}
