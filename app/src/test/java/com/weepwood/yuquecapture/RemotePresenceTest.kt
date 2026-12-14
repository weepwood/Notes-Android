package com.weepwood.yuquecapture

import org.junit.Assert.*
import org.junit.Test

class RemotePresenceTest {
    @Test fun onlyIdentityCheckedSuccessOrExplicitUnavailableChangesPresence() {
        assertEquals(RemotePresence.PRESENT,remotePresence(200,true))
        assertEquals(RemotePresence.DELETED,remotePresence(200,true,true))
        assertEquals(RemotePresence.UNKNOWN,remotePresence(200,false,true))
        assertEquals(RemotePresence.UNAVAILABLE,remotePresence(404))
        assertEquals(RemotePresence.UNAVAILABLE,remotePresence(410))
        for(code in listOf(401,403,429,500,503,302)) assertEquals(RemotePresence.UNKNOWN,remotePresence(code))
    }
    @Test fun removalNeverRequeuesOrMutatesUnresolvedNotes() {
        for(state in listOf("pending","sending","blocked","uncertain","discarded"))
            for(observation in RemotePresence.entries)
                assertEquals(state,stateAfterObservation(state,observation))
        assertEquals("remote_missing",stateAfterObservation("sent",RemotePresence.UNAVAILABLE))
        assertEquals("remote_deleted",stateAfterObservation("sent",RemotePresence.DELETED))
        assertEquals("sent",stateAfterObservation("remote_missing",RemotePresence.PRESENT))
        assertEquals("sent",stateAfterObservation("sent",RemotePresence.UNKNOWN))
    }
    @Test fun removalRequiresStateSpecificCompareAndSet() {
        for(state in listOf("pending","blocked","uncertain","remote_missing","remote_deleted"))
            assertTrue(canRemoveLocal(state))
        for(state in listOf("sending","sent","discarded")) assertFalse(canRemoveLocal(state))
    }
    @Test fun hiddenLocalCopyDoesNotHideIndependentCloudRecord() {
        val row=LocalNote("old","original","discarded",7,1)
        assertTrue(FeedModel.merge(listOf(row),emptyList()).isEmpty())
        assertEquals("cloud:7",FeedModel.merge(listOf(row),listOf(CloudNote(7,"cloud",2))).single().key)
        assertTrue(FeedModel.merge(listOf(row.copy(state="remote_missing")),emptyList()).isEmpty())
    }
    @Test fun strictRemoteIdNeverCoercesFloatingPointOrOverflow() {
        for (raw in listOf(7,7L,"7")) assertEquals(7L,strictRemoteId(raw))
        assertEquals(Long.MAX_VALUE,strictRemoteId(Long.MAX_VALUE.toString()))
        for (raw in listOf(null,0,-1L,7.1,7.0,"7e0","007"," 7","9223372036854775808",true))
            assertNull(strictRemoteId(raw))
    }
    @Test fun invalidDeletionMarkerCannotReinstateRemovedNotes() {
        assertEquals(RemotePresence.PRESENT,markerPresence(null))
        for (stamp in listOf("2026-12-14T01:02:03Z","2026-12-14T09:02:03.123+08:00"))
            assertEquals(RemotePresence.DELETED,markerPresence(stamp))
        for (value in listOf("", "null","not-a-date",true,12)) {
            assertEquals(RemotePresence.UNKNOWN,markerPresence(value))
            assertEquals("remote_deleted",stateAfterObservation("remote_deleted",markerPresence(value)))
        }
    }
    @Test fun listAndReceiptUseOneBasedPageNumbers() {
        assertEquals("/notes?page=1&limit=20",notesPagePath(1))
        assertEquals("/notes?page=3&limit=20",notesPagePath(3))
        assertThrows(IllegalArgumentException::class.java) { notesPagePath(0) }
    }
}
