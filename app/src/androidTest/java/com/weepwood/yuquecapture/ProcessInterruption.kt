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
