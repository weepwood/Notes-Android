package com.weepwood.yuquecapture

import org.junit.Assert.*
import org.junit.Test

class AccountPolicyTest {
    @Test fun syncOverviewDistinguishesLocalOnlyUnboundAndUploadedRecords() {
        val local = SyncOverview(mapOf("pending" to 2,"restored" to 4,"sent" to 1,"discarded" to 1,
            "remote_deleted" to 3),LibraryBinding(null,false),emptyMap(),emptySet(),0)
        assertEquals("小记已保存在本机",local.title)
        assertTrue(local.guidance.contains("确认归属"))
        assertTrue(local.summary.contains("仅本机 4"))
        assertTrue(local.summary.contains("已获回执 1"))
        assertFalse(local.summary.contains(" 0"))
        assertEquals(4,local.removed)
        assertEquals(0,local.uncertain)
        assertFalse(local.retryEnabled)
        val empty = SyncOverview(emptyMap(),LibraryBinding(12,false),emptyMap(),emptySet(),0)
        assertTrue(empty.summary.isEmpty())
        assertEquals("没有待发送的小记",empty.title)
        assertFalse(empty.retryEnabled)
    }

    @Test fun syncOverviewSurfacesOnlyActiveReasonsIncludingOrphanPauses() {
        val failure = SyncOverview(mapOf("blocked" to 3,"uncertain" to 7),
            LibraryBinding(12,false),mapOf("a" to 400,"b" to 422),setOf(429),1)
        assertEquals("同步已暂停",failure.title)
        assertTrue(failure.guidance.contains("不会自动重发"))
        assertTrue(failure.retryEnabled)
        assertEquals(7,failure.uncertain)
        assertEquals(listOf(RetryClass.LIMIT,RetryClass.CONTENT),failure.batches.map { it.reason })
        assertTrue(failure.batches.first().option.contains("解除暂停"))
        assertEquals(setOf("a","b"),failure.batches.last().refused.keys)
        assertEquals(1,failure.legacy)
        val locked = SyncOverview(mapOf("blocked" to 1),LibraryBinding(null,true),
            mapOf("a" to 403),setOf(403),0)
        assertFalse(locked.retryEnabled)
        assertTrue(locked.guidance.contains("原语雀账号"))
    }

    @Test fun legacyMustVerifyOriginalFirst() {
        assertThrows(VerifyOriginal::class.java) { checkedIdentity("old",null,"other") { error("unexpected lookup") } }
        assertEquals(7L,checkedIdentity("old",null,"old") { 7L })
    }
    @Test fun onlyMatchingOwnerCanRotate() {
        assertEquals(7L,checkedIdentity("old",7L,"new") { 7L })
        assertThrows(AccountMismatch::class.java) { checkedIdentity("old",7L,"other") { 8L } }
    }
    @Test fun invalidOrMissingIdentityCannotBind() {
        assertThrows(IllegalStateException::class.java) { checkedIdentity(null,null,"candidate") { 0L } }
        assertThrows(IllegalArgumentException::class.java) { checkedIdentity(null,null,"a\nb") { 1L } }
        assertThrows(IllegalStateException::class.java) { checkedIdentity(null,null,"candidate") { error("offline") } }
    }
    @Test fun retryCausesAreDisjointAndOnlyDefiniteRefusals() {
        val codes = RetryClass.entries.flatMap { it.codes }
        assertEquals(listOf(400,401,403,404,422,429),codes.sorted())
        for(code in codes) assertEquals(UploadState.BLOCKED,SyncPolicy.classify(code).state)
    }

    @Test fun occupiedRemoteReceiptBecomesUncertainWithoutRepeatingPost() {
        var row = LocalNote("second","note","pending",null,1)
        val queue = object : SyncQueue {
            override fun queuePaused() = false
            override fun hasPending() = row.state == "pending"
            override fun next() = row.takeIf { hasPending() }
            override fun transition(id: String, from: String, to: String, remote: Long?, failureCode: Int?,
                diagnostic: UploadDiagnostic?, receiptId: Long?, receiptSlug: String?, responseShape: String?): Boolean {
                if (row.state != from || row.id != id) return false
                if (to == "sent" && remote == 7L) return false // Another local row owns this ID.
                row = row.copy(state = to, remoteId = remote, diagnostic = diagnostic, receiptId = receiptId)
                return true
            }
        }
        var posts = 0
        repeat(2) { SyncDrain.run(queue, { posts++; UploadResult(UploadState.SENT,7) }, { false },20) }
        assertEquals(1, posts)
        assertEquals("uncertain", row.state)
        assertNull(row.remoteId)
        assertEquals(7L, row.receiptId)
        assertEquals(UploadDiagnostic.CONFLICTING_RECEIPT, row.diagnostic)
    }

    @Test fun unknownLibraryCannotReadOrAdoptAnUnrelatedCredential() {
        val legacy = LibraryBinding(null, true)
        assertFalse(legacy.authorizes(null))
        assertFalse(legacy.authorizes(7))
        assertThrows(OriginalCredentialMissing::class.java) {
            legacy.verify(null, "candidate") { error("must block before any network access") }
        }
        assertThrows(VerifyOriginal::class.java) {
            legacy.verify("old" to null, "other") { error("must not look up a replacement") }
        }
        assertEquals(7L, legacy.verify("old" to null, "old") { 7L })
        assertThrows(AccountMismatch::class.java) {
            legacy.verify("old" to 7L, "replacement") { 8L }
        }
    }

    @Test fun storedOwnerIsRequiredEvenWhenTheCredentialIsMissingOrStale() {
        val bound = LibraryBinding(7, false)
        assertFalse(bound.authorizes(null))
        assertFalse(bound.authorizes(8))
        assertTrue(bound.authorizes(7))
        assertThrows(AccountMismatch::class.java) { bound.verify(null, "new") { 8L } }
        assertThrows(AccountMismatch::class.java) {
            bound.verify("old" to 8L, "new") { error("mismatched stored accounts") }
        }
        assertEquals(7L, bound.verify(null, "same") { 7L })
        assertEquals(7L, bound.verify("old" to 7L, "rotated") { 7L })
        assertThrows(IllegalArgumentException::class.java) { LibraryBinding(7,true) }
        assertThrows(IllegalArgumentException::class.java) { LibraryBinding(0,false) }
    }

    @Test fun preConnectionConsentOnlyCoversTheExactQueueThatWasShown() {
        val fresh = LibraryBinding(null,false)
        assertFalse(fresh.authorizes(7))
        assertTrue(fresh.mayConnect(emptyList(),emptyList(),false))
        assertFalse(fresh.mayConnect(listOf("a"),listOf("a"),false))
        assertFalse(fresh.mayConnect(listOf("a"),listOf("b"),true))
        assertFalse(fresh.mayConnect(emptyList(),listOf("b"),false))
        assertTrue(fresh.mayConnect(listOf("a"),listOf("a"),true))
        assertTrue(LibraryBinding(7,false).mayConnect(emptyList(),listOf("new"),false))
    }

    @Test fun expiredLegacyCredentialWithAnAuthenticatedOwnerCanRotateButCannotAutoSync() {
        val legacy = LibraryBinding(null,true)
        assertFalse(legacy.canRotate(null))
        assertFalse(legacy.canRotate(0L))
        assertTrue(legacy.canRotate(7L))
        assertFalse(legacy.authorizes(7L))
        assertEquals(7L, legacy.verify("expired" to 7L, "new") { 7L })
        assertThrows(AccountMismatch::class.java) { legacy.verify("expired" to 7L, "new") { 8L } }
        assertFalse(legacy.mayConnect(listOf("one"),listOf("one"),false))
    }
}
