package com.weepwood.yuquecapture

import org.junit.Assert.*
import org.junit.Test

class SyncPolicyTest {
    @Test fun validSuccess() { assertEquals(UploadResult(UploadState.SENT,17),SyncPolicy.classify(200,true,17)) }
    @Test fun missingId() { assertEquals(UploadState.UNCERTAIN,SyncPolicy.classify(200,true,0).state) }
    @Test fun missingSuccess() { assertEquals(UploadState.UNCERTAIN,SyncPolicy.classify(200,false,17).state) }
    @Test fun definiteRejections() {
        listOf(400,401,403,404,422,429).forEach { assertEquals(UploadState.BLOCKED,SyncPolicy.classify(it).state) }
    }
    @Test fun noAutomaticRetryForUnknownOutcomes() {
        listOf(302,408,409,500,502,503,504).forEach { assertEquals(UploadState.UNCERTAIN,SyncPolicy.classify(it).state) }
    }
    @Test fun rejectionReasonsDistinguishQueueWideFromNoteSpecific() {
        listOf(401,403,404,429).forEach { code ->
            val result = SyncPolicy.classify(code)
            assertEquals(code,result.httpCode)
            assertTrue(pausesQueue(result.httpCode))
        }
        listOf(400,422).forEach { assertFalse(pausesQueue(SyncPolicy.classify(it).httpCode)) }
        assertFalse(pausesQueue(null))
    }
    @Test fun ambiguousResponseNeverBecomesRetryable() {
        assertEquals(UploadState.UNCERTAIN,SyncPolicy.classify(503).state)
        assertNull(SyncPolicy.classify(200,false,123).id)
    }
}
