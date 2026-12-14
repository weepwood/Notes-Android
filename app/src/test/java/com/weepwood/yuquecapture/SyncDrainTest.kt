package com.weepwood.yuquecapture

import org.junit.Assert.*
import org.junit.Test

class SyncDrainTest {
    private class Queue(vararg ids: String): SyncQueue {
        val rows = ids.associateWith { LocalNote(it,it,"pending",null,0) }.toMutableMap()
        override fun queuePaused() = rows.values.any { it.state=="blocked" && pausesQueue(it.failureCode) }
        override fun hasPending() = rows.values.any { it.state=="pending" }
        override fun next() = rows.values.firstOrNull { it.state=="pending" }
        override fun transition(id: String,from: String,to: String,remote: Long?,failureCode: Int?,diagnostic: UploadDiagnostic?,receiptId: Long?,receiptSlug: String?,responseShape: String?): Boolean {
            val row = rows[id] ?: return false
            if(row.state != from) return false
            rows[id] = row.copy(state=to,remoteId=remote,failureCode=failureCode,diagnostic=diagnostic,receiptId=receiptId,receiptSlug=receiptSlug,responseShape=responseShape)
            return true
        }
    }
    @Test fun successfulUploadClaimsBeforePostAndRecordsIdentity() {
        val q=Queue("a"); var calls=0
        SyncDrain.run(q,{ calls++; assertEquals("sending",q.rows["a"]?.state); UploadResult(UploadState.SENT,7) },{false},20)
        assertEquals("sent",q.rows["a"]?.state); assertEquals(7L,q.rows["a"]?.remoteId)
        SyncDrain.run(q,{error("duplicate")},{false},20)
        assertEquals(1,calls)
    }
    @Test fun authenticationFailurePausesOtherPendingRows() {
        val q=Queue("a","b")
        SyncDrain.run(q,{ SyncPolicy.classify(401) },{false},20)
        assertEquals("blocked",q.rows["a"]?.state); assertEquals("pending",q.rows["b"]?.state)
        var calls=0
        SyncDrain.run(q,{calls++; UploadResult(UploadState.SENT,8)},{false},20)
        assertEquals(0,calls)
    }
    @Test fun invalidNoteDoesNotBlockFollowingNote() {
        val q=Queue("a","b")
        SyncDrain.run(q,{if(it=="a") SyncPolicy.classify(422) else UploadResult(UploadState.SENT,8)},{false},20)
        assertEquals("blocked",q.rows["a"]?.state); assertEquals("sent",q.rows["b"]?.state)
    }
    @Test fun lostResponseNeverRetriesSameRecord() {
        val q=Queue("a","b")
        assertEquals(DrainOutcome.MORE,SyncDrain.run(q,{throw java.io.IOException("lost")},{false},20))
        assertEquals("uncertain",q.rows["a"]?.state)
        SyncDrain.run(q,{assertEquals("b",it); UploadResult(UploadState.SENT,8)},{false},20)
        assertEquals("uncertain",q.rows["a"]?.state); assertEquals("sent",q.rows["b"]?.state)
    }
    @Test fun boundedBatchRetainsRemainingPendingWork() {
        val q=Queue("a","b","c")
        assertEquals(DrainOutcome.MORE,SyncDrain.run(q,{ UploadResult(UploadState.SENT,1) },{false},1))
        assertEquals(2,q.rows.values.count { it.state=="pending" })
    }
    @Test fun cancellationBeforeClaimDoesNotUpload() {
        val q=Queue("a")
        SyncDrain.run(q,{error("unexpected upload")},{true},20)
        assertEquals("pending",q.rows["a"]?.state)
    }
    @Test fun stopAfterClaimReleasesOnlyTheUnsentNote() {
        val q = Queue("a")
        var calls = 0
        SyncDrain.run(q, { calls++; UploadResult(UploadState.SENT, 7) },
            { q.rows["a"]?.state == "sending" }, 20)
        assertEquals(0, calls)
        assertEquals("pending", q.rows["a"]?.state)
        SyncDrain.run(q, { calls++; UploadResult(UploadState.SENT, 7) }, { false }, 20)
        assertEquals(1, calls)
        assertEquals("sent", q.rows["a"]?.state)
    }

    @Test fun stopDuringUploadNeverRequeuesClaim() {
        for (result in listOf(UploadResult(UploadState.SENT, 7), SyncPolicy.classify(503))) {
            val q = Queue("a", "b")
            var stopped = false
            SyncDrain.run(q, { stopped = true; result }, { stopped }, 20)
            assertEquals(if (result.id != null) "sent" else "uncertain", q.rows["a"]?.state)
            assertEquals("pending", q.rows["b"]?.state)
        }
    }

    @Test fun impossibleSuccessNeverCommitsAnInvalidIdentityOrReposts() {
        for (result in listOf(UploadResult(UploadState.SENT), UploadResult(UploadState.SENT, 0),
            UploadResult(UploadState.SENT, -1), UploadResult(UploadState.SENT, 7, receiptId = 8))) {
            val q = Queue("a", "b")
            var calls = 0
            assertEquals(DrainOutcome.MORE, SyncDrain.run(q, { calls++; result }, { false }, 20))
            val first = q.rows.getValue("a")
            assertEquals("uncertain", first.state)
            assertNull(first.remoteId)
            assertNull(first.receiptId)
            assertEquals(if (result.receiptId == null) UploadDiagnostic.MISSING_ID else
                UploadDiagnostic.CONFLICTING_RECEIPT, first.diagnostic)
            SyncDrain.run(q, { assertEquals("b", it); calls++; UploadResult(UploadState.SENT, 9) }, { false }, 20)
            assertEquals(2, calls)
        }
    }
}
