package com.weepwood.yuquecapture

import android.content.Context
import androidx.work.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

internal val gitNetwork = Executors.newFixedThreadPool(2)
internal val gitDisk = Executors.newSingleThreadExecutor()
private val locks = ConcurrentHashMap<String,ReentrantLock>()
internal fun <T> withGitLock(id: String,block: () -> T): T =
    locks.computeIfAbsent(id) { ReentrantLock() }.withLock(block)

internal fun GitStore.connection(epoch: String): GitRepository {
    var grant = authorize(epoch)
    var refreshed = false
    return GitRepository(GitTransport { path,body ->
        guard(epoch)
        var response = GitHttps.github(grant.access).request(path,body)
        // Only an unauthorized read is retried. Mutations keep their own durable receipts.
        if (response.status==401 && body==null && !refreshed && grant.isApp) {
            refreshed = true
            grant = authorize(epoch,force=true)
            guard(epoch)
            response = GitHttps.github(grant.access).request(path,null)
        }
        response
    })
}

class GitWorker(context: Context, params: WorkerParameters) : Worker(context,params) {
    override fun doWork(): Result {
        val id = inputData.getString("library") ?: return Result.failure()
        if (id !in GitLibraries(applicationContext).all()) return Result.success()
        return try {
            withGitLock(id) {
                GitStore(applicationContext,id).use { store ->
                    val epoch = inputData.getString("epoch") ?: return@withGitLock Result.failure()
                    if (isStopped || store.get("epoch")!=epoch || store.get("paused")!=null ||
                        store.get("credential")==null) return@withGitLock Result.success()
                    if (inputData.getBoolean("foreground",false) && store.recentlyChecked()) return@withGitLock Result.success()
                    if ((store.get("retryAt")?.toLongOrNull() ?: 0)>System.currentTimeMillis()) return@withGitLock Result.retry()
                    active.add(id)
                    gitChanges.publish()
                    try {
                        val sync = GitSync(store,store.connection(epoch),epoch,{ isStopped })
                        val more = sync.run()
                        if (more) schedule(applicationContext,id,continuation=true)
                        Result.success()
                    } catch (error: Exception) {
                        val failure = error.gitFailure()
                        store.transaction {
                            if (store.get("epoch")==epoch) {
                                store.put("problem",failure.issue.name)
                                if (failure.issue==GitIssue.THROTTLE) store.put("retryAt",
                                    maxOf(failure.retryAt,System.currentTimeMillis()+60000).toString())
                                if (failure.issue.stopAutomatically()) store.put("paused","1")
                            }
                        }
                        when (failure.issue) {
                            GitIssue.HEAD,GitIssue.NETWORK,GitIssue.THROTTLE ->
                                if (runAttemptCount<5) Result.retry() else Result.success()
                            GitIssue.PARTIAL -> {
                                schedule(applicationContext,id,continuation=true)
                                Result.success()
                            }
                            GitIssue.UNCERTAIN -> if (runAttemptCount==0) Result.retry() else Result.success()
                            else -> Result.success()
                        }
                    } finally {
                        active.remove(id)
                        gitChanges.publish()
                    }
                }
            }
        } catch (_: Exception) { Result.retry() }
    }

    companion object {
        private val active = ConcurrentHashMap.newKeySet<String>()
        fun running(id: String) = id in active

        /** Also schedule a periodic read for a clean library: the desktop may have new files. */
        fun schedule(context: Context,id: String,immediate: Boolean=false,continuation: Boolean=false,
                     foreground: Boolean=false) {
            if (id !in GitLibraries(context).all()) return
            val epoch = GitStore(context,id).use {
                if (it.get("credential")==null || it.get("paused")!=null) return
                if (foreground && (running(id) || it.recentlyChecked())) return
                it.get("epoch") ?: return
            }
            val data = workDataOf("library" to id,"epoch" to epoch,"foreground" to foreground)
            val wm = WorkManager.getInstance(context)
            val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
            wm.enqueueUniquePeriodicWork("notes-watch-$id",ExistingPeriodicWorkPolicy.UPDATE,
                PeriodicWorkRequestBuilder<GitWorker>(15,TimeUnit.MINUTES).setConstraints(constraints)
                    .setInitialDelay(15,TimeUnit.MINUTES)
                    .setInputData(data).addTag("notes-git-$id").build())
            val request = OneTimeWorkRequestBuilder<GitWorker>().setInputData(data).setConstraints(constraints)
                .addTag("notes-git-$id")
                .setInitialDelay(if (immediate) 0L else 10L,TimeUnit.SECONDS)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL,15,TimeUnit.SECONDS)
                .build()
            val name = when {
                immediate -> "notes-now-$id"
                continuation -> "notes-continue-$id"
                running(id) -> "notes-edited-$id"
                else -> "notes-save-$id"
            }
            wm.enqueueUniqueWork(name,if (continuation) ExistingWorkPolicy.APPEND_OR_REPLACE
                else ExistingWorkPolicy.KEEP,request)
        }

        fun cancel(context: Context,id: String) {
            WorkManager.getInstance(context).cancelAllWorkByTag("notes-git-$id")
        }
    }
}

internal fun GitStore.recentlyChecked(now: Long = System.currentTimeMillis()): Boolean {
    val checked = get("checked")?.toLongOrNull() ?: return false
    return now-checked in 0L..59_999L && get("batch")==null && get("incomplete")==null &&
        get("problem")==null && counts().waiting==0L
}

internal fun recoverGit(context: Context) {
    // Cover a process death between a durable edit and WorkManager enqueue, even if the user
    // returns to the Yuque feed. Do not initialize WorkManager for local or disconnected libraries.
    schedulerIo.execute {
        runCatching { GitLogin(context).pruneExpired() }
        val ids = runCatching { GitLibraries(context).all().keys }.getOrNull().orEmpty()
        ids.forEach { id -> runCatching { GitWorker.schedule(context,id,foreground=true) } }
    }
}

internal fun scheduleGit(context: Context, id: String, immediate: Boolean = false, foreground: Boolean = false) {
    val app = context.applicationContext
    schedulerIo.execute { runCatching { GitWorker.schedule(app,id,immediate,foreground=foreground) } }
}
