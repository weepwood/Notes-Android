package com.weepwood.yuquecapture

import android.content.Context
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.SocketPolicy

private const val BODY = "只用于中断测试 · 保留原文"

/** The host stops the debug process only after observing READY for this exact window. */
internal fun awaitInterruption(ctx: Context, phase: String, ready: () -> Unit) {
    if (phase.startsWith("git-")) return interruptGit(ctx,phase,ready)
    require(phase in setOf("commit","claim","post"))
    val id = DraftJournal.read(ctx).id
    check(DraftJournal.update(ctx,id,BODY))
    check(DraftJournal.begin(ctx,id,BODY))
    DraftJournal.persist(ctx,id,BODY)
    fun waitForHost(): Nothing {
        ready()
        CountDownLatch(1).await(10,TimeUnit.SECONDS)
        error("Host did not stop the fixture")
    }
    when (phase) {
        "commit" -> waitForHost()
        "claim" -> {
            Store(ctx).use { check(it.transition(id,"pending","sending")) }
            waitForHost()
        }
        "post" -> withServer { api ->
            enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            thread(name = "notes-fixture-post") {
                Store(ctx).use { SyncDrain.run(it,api::create,{ false },1) }
            }
            received("POST","/notes",BODY)
            check(requestCount == 1)
            Store(ctx).use { check(it.find(id)?.state == "sending") }
            waitForHost()
        }
    }
}

internal fun verifyInterruption(ctx: Context, phase: String) {
    if (phase.startsWith("git-")) return checkGitRecovery(ctx,phase)
    require(phase in setOf("commit","claim","post"))
    val unclaimed = phase == "commit"
    Store(ctx).use { store ->
        val row = store.list().single()
        check(row.body == BODY && row.state == if (unclaimed) "pending" else "sending")
    }
    // Unbound fixture. The normal scheduler must recover locally without contacting Yuque.
    SyncWorker.schedule(ctx)
    check(DraftJournal.recover(ctx).body.isEmpty())
    Store(ctx).use { store ->
        val row = store.list().single()
        check(row.body == BODY && row.state == if (unclaimed) "pending" else "uncertain")
        if (!unclaimed) check(row.diagnostic == UploadDiagnostic.INTERRUPTED)
        var calls = 0
        repeat(2) {
            SyncDrain.run(store,{ calls++; UploadResult(UploadState.SENT,42L) },{ false },1)
        }
        check(calls == if (unclaimed) 1 else 0)
        check(store.find(row.id)?.body == BODY)
    }
}
private const val VAULT = "d7aa0000-4226-4bbf-8e4b-21c12a1e00b1"
private const val DRAFT = "b1aa0000-41f0-45b7-9352-f4ae2f9854a0"
private fun syntheticCloud() = FixtureGit().apply { advance(mapOf(GIT_MARKER to markerFor(VAULT))) }

private fun interruptGit(ctx: Context, phase: String, ready: () -> Unit) {
    fun stop(): Nothing {
        ready()
        CountDownLatch(1).await(12,TimeUnit.SECONDS)
        error("Missing interruption")
    }
    ctx.deleteDatabase("markdown-$VAULT.db")
    val cloud=syntheticCloud()
    GitStore(ctx,VAULT).use { s ->
        s.install(cloud.api.preview("notes-vault"),GitGrant.personal(newGitId()))
        val draft=GitDraft(DRAFT,null,0,BODY,1)
        s.saveDraft(draft)
        if (phase=="git-draft") stop()
        s.finishDraft(draft)
        if (phase=="git-commit") stop()
        when (phase) {
            "git-post" -> cloud.beforeReply={ check(cloud.writes==1 && s.frozen()!=null); stop() }
            "git-unknown" -> cloud.onPublish={ check(cloud.writes==1 && s.frozen()!=null); stop() }
            else -> error("Unknown checkpoint")
        }
        s.step(cloud)
        error("POST was not interrupted")
    }
}

private fun checkGitRecovery(ctx: Context, phase: String) {
    val cloud=syntheticCloud()
    try {
        GitStore(ctx,VAULT).use { s ->
            if (phase=="git-draft") {
                check(s.draft(DRAFT)?.body==BODY && s.records().isEmpty())
                check(!s.step(cloud) && cloud.writes==0)
                return
            }
            check(s.draft(DRAFT)==null && s.read(DRAFT)?.doc?.body==BODY)
            if (phase=="git-commit") {
                check(s.frozen()==null && s.read(DRAFT)!!.pending)
                check(!s.step(cloud) && cloud.writes==1 && !s.step(cloud) && cloud.writes==1)
                return
            }
            val batch=checkNotNull(s.frozen())
            check(batch.receipt==null && batch.parent==cloud.head && batch.changes.single().doc?.body==BODY)
            if (phase=="git-post") {
                // Reconstruct the server's immutable accepted commit. The app only has its frozen request.
                cloud.advance(batch.expected,batch.message)
                check(!s.step(cloud) && !s.step(cloud) && s.frozen()==null)
                check(!s.read(DRAFT)!!.pending && s.get("lastCommit")==cloud.head)
            } else {
                repeat(2) { assertIssue(GitIssue.UNCERTAIN) { s.step(cloud) } }
                check(s.frozen()==batch && s.read(DRAFT)!!.pending)
            }
            check(cloud.writes==0)
        }
    } finally {
        GitKeys.forget(VAULT)
        ctx.deleteDatabase("markdown-$VAULT.db")
    }
}
