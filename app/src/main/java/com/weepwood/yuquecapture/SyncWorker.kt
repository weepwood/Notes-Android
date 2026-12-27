package com.weepwood.yuquecapture

import android.content.Context
import androidx.work.*
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock

class SyncWorker(context: Context,params: WorkerParameters) : Worker(context,params) {
    override fun doWork(): Result {
        if (!gate.tryLock()) return Result.retry()
        try { return drain() }
        catch (_: Exception) { return Result.retry() }
        finally { gate.unlock() }
    }
    private fun drain(): Result {
        Store(applicationContext).use { store ->
            // The gate is shared with offline recovery. A live request is never reset by the UI.
            store.recoverInterrupted()
            if (store.queuePaused() || !store.hasPending()) return Result.success()
            val token = try { TokenVault(applicationContext).read() } catch (_: Exception) { return Result.failure() }
            if(token.isNullOrBlank()) return Result.success()
            val api = YuqueApi(token)
            val outcome = SyncDrain.run(store,api::create,{ isStopped },MAX_BATCH)
            return if(outcome == DrainOutcome.MORE) Result.retry() else Result.success()
        }
    }
    companion object {
        private val gate = ReentrantLock()
        internal fun <T> withQueueLock(action: () -> T): T {
            gate.lock()
            try { return action() } finally { gate.unlock() }
        }
        private const val MAX_BATCH = 20
        fun schedule(context: Context) {
            // Recover a process-death residue even with no network or configured credential.
            val authorizedWork = Store(context).use { store ->
                if (gate.tryLock()) {
                    try { store.recoverInterrupted() } finally { gate.unlock() }
                }
                store.hasPending() && !store.queuePaused() && store.accountSnapshot().binding.owner != null
            }
            // Offline recovery is unconditional. Upload scheduling waits for an authorized library.
            if (!authorizedWork) return
            val request = OneTimeWorkRequestBuilder<SyncWorker>().setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
            val manager = WorkManager.getInstance(context)
            val periodic = PeriodicWorkRequestBuilder<SyncWorker>(15,TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
            manager.enqueueUniquePeriodicWork("yuque-recovery",ExistingPeriodicWorkPolicy.KEEP,periodic)
            manager.enqueueUniqueWork("yuque-upload",ExistingWorkPolicy.APPEND_OR_REPLACE,request)
        }
    }
}
