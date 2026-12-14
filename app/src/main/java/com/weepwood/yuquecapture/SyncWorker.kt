package com.weepwood.yuquecapture

import android.content.Context
import androidx.work.*
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock

class SyncWorker(context: Context,params: WorkerParameters) : Worker(context,params) {
    override fun doWork(): Result {
        if (!gate.tryLock()) return Result.retry()
        try { return drain() } finally { gate.unlock() }
    }
    private fun drain(): Result {
        val token = try { TokenVault(applicationContext).read() } catch (_: Exception) { return Result.failure() }
        if(token.isNullOrBlank()) return Result.success()
        val api = YuqueApi(token)
        Store(applicationContext).use { store ->
            store.recoverInterrupted()
            while(!isStopped) {
                val note = store.next() ?: return Result.success()
                if(!store.transition(note.id,"pending","sending")) continue
                val result = api.create(note.body)
                val next = when(result.state) { UploadState.SENT -> "sent"; UploadState.BLOCKED -> "blocked"; UploadState.UNCERTAIN -> "uncertain" }
                store.transition(note.id,"sending",next,result.id)
                if(result.state == UploadState.BLOCKED) return Result.success()
            }
        }
        return Result.success()
    }
    companion object {
        private val gate = ReentrantLock()
        fun schedule(context: Context) {
            val request = OneTimeWorkRequestBuilder<SyncWorker>().setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
            val manager = WorkManager.getInstance(context)
            val periodic = PeriodicWorkRequestBuilder<SyncWorker>(15,TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
            manager.enqueueUniquePeriodicWork("yuque-recovery",ExistingPeriodicWorkPolicy.KEEP,periodic)
            manager.enqueueUniqueWork("yuque-upload",ExistingWorkPolicy.APPEND_OR_REPLACE,request)
        }
    }
}
