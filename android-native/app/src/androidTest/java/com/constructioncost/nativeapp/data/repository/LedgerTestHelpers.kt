package com.constructioncost.nativeapp.data.repository

import android.content.Context
import android.content.ContextWrapper
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.constructioncost.nativeapp.data.local.LedgerDatabase
import com.constructioncost.nativeapp.data.local.LedgerRecoveryStateStore
import org.json.JSONObject
import org.junit.Assert.*
import java.io.File

/** Checks and restores records the way the app does: through a file. */
internal suspend fun LedgerRepository.validateRecords(records: JSONObject) {
    throughFile(records) { inspectRecordsFile(it, LedgerRepository.SNAPSHOT_VERSION) }
}
internal suspend fun LedgerRepository.replaceRecords(records: JSONObject) {
    throughFile(records) { replaceRecordsFile(it, LedgerRepository.SNAPSHOT_VERSION) }
}
internal suspend fun LedgerRepository.replaceRecordsFile(file: File, schemaVersion: Int) {
    inspectRecordsFile(file, schemaVersion)
    replaceInspectedRecordsFile(file, schemaVersion)
}
private inline fun <T> throughFile(records: JSONObject, use: (File) -> T): T {
    val file = File.createTempFile("ledger-records-", ".json", InstrumentationRegistry.getInstrumentation().targetContext.cacheDir)
    return try { file.writeText(records.toString()); use(file) } finally { file.delete() }
}

/** A repository whose database has passed the start-up checks, so that files may be cleaned up. */
internal fun trustedRepository(context: Context, database: LedgerDatabase = Room.inMemoryDatabaseBuilder(context, LedgerDatabase::class.java).build()): LedgerRepository {
    val sql = database.openHelper.writableDatabase
    sql.query("PRAGMA integrity_check").use { cursor -> assertTrue(cursor.moveToFirst()); assertEquals("ok", cursor.getString(0)) }
    sql.query("PRAGMA foreign_key_check").use { cursor -> assertFalse(cursor.moveToFirst()) }
    LedgerRecoveryStateStore(context).markLedgerValidated()
    return LedgerRepository(database, context)
}

/** A throwaway app folder under [root]. */
internal class Sandbox(base: Context, private val root: File, private val databases: String = "databases/") : ContextWrapper(base) {
    override fun getApplicationContext(): Context = this
    override fun getFilesDir() = File(root, "files").apply { check(mkdirs() || isDirectory) }
    override fun getCacheDir() = File(root, "cache").apply { check(mkdirs() || isDirectory) }
    override fun getDatabasePath(name: String) = File(root, databases + name).apply { check(parentFile!!.mkdirs() || parentFile!!.isDirectory) }
    // Before Android 9 a ledger is opened through this, which ignores the path above: without it the tests share one ledger.
    override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?, errorHandler: DatabaseErrorHandler?): SQLiteDatabase =
        baseContext.openOrCreateDatabase(getDatabasePath(name).path, mode, factory, errorHandler)
}
