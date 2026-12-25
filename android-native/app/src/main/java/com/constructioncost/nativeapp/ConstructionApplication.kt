package com.constructioncost.nativeapp

import android.app.Application
import android.util.Log
import com.constructioncost.nativeapp.data.repository.LedgerRepository
import com.constructioncost.nativeapp.data.local.LedgerRecoveryState
import com.constructioncost.nativeapp.data.local.LedgerRecoveryStateStore
import com.constructioncost.nativeapp.platform.files.DocumentPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

class ConstructionApplication : Application() {
    val recoveryState by lazy { LedgerRecoveryStateStore(this) }
    val operations by lazy { LedgerOperations(this) }
    private val repositoryLock = Any()
    internal val ledgerLifecycleMutex = Mutex()
    @Volatile internal var startupCompleted = false
    private var activeRepository: LedgerRepository? = null
    val repository: LedgerRepository get() = synchronized(repositoryLock) {
        activeRepository ?: LedgerRepository(this).also { activeRepository = it }
    }

    fun closeAndResetRepository() = synchronized(repositoryLock) {
        activeRepository?.close()
        activeRepository = null
    }

    /**
     * The full check is slow on a large ledger, so a ledger is checked once in each process, and again after a restore
     * or a recovery replaced it. Call it with [ledgerLifecycleMutex] held.
     */
    internal suspend fun checkLedgerOnce() = withContext(Dispatchers.IO) {
        if (recoveryState.isLedgerValidated()) return@withContext
        try { repository.validateStorage() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) {
            if (!recoveryState.isRecoveryRequired()) recoveryState.markRecoveryRequired(LedgerRecoveryState.DATABASE_OPEN_FAILURE,
                failure.message ?: "The local database could not be safely opened.")
            throw failure
        }
        recoveryState.markLedgerValidated()
    }
    override fun onCreate() {
        super.onCreate()
        val cutoff = System.currentTimeMillis()
        CoroutineScope(Dispatchers.IO).launch {
            // On Android 8 earlier versions left the copies they checked among the databases.
            try { listOf(cacheDir, getDatabasePath(LedgerRecoveryStateStore.DATABASE_NAME).parentFile!!).forEach { DocumentPolicy.cleanupArchiveStaging(it, cutoff) } }
            catch (failure: Exception) { Log.w("BuildLedger", "Interrupted archive cleanup failed: ${failure.javaClass.simpleName}") }
        }
    }
}
