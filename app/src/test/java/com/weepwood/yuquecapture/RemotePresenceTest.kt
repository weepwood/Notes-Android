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
        for(state in listOf("pending","blocked","uncertain","remote_missing","remote_deleted","restored"))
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
    @Test fun paginationCountsOrdinaryWireRowsNotVisibleNetGrowth() {
        val pages = NotesCursor()
        assertEquals("/notes?offset=0&limit=20",notesPagePath(pages.offset))
        assertTrue(pages.accept((1L..20L).toList(),true))
        assertEquals(20,pages.offset)
        // Failed HTTP calls don't call accept; retry requests the same offset.
        val retry = notesPagePath(pages.offset)
        assertFalse(pages.accept((1L..20L).toList(),true))
        assertEquals(retry,notesPagePath(pages.offset))
        assertTrue(pages.accept((21L..40L).toList(),true))
        assertTrue(pages.accept((41L..45L).toList(),false))
        assertEquals(45,pages.offset)
        assertFalse(pages.more)
    }

    @Test fun shortPagesPinnedDuplicatesTombstonesAndEmptyResponses() {
        val pages = NotesCursor()
        // A pinned ID doesn't count until it is also in the ordinary stream.
        assertTrue(pages.accept(listOf(1L,2L),true))
        assertTrue(pages.accept(listOf(2L,3L),true)) // 2 removed, 3 added
        assertEquals(4,pages.offset)
        assertFalse(pages.accept(emptyList(),true))
        assertFalse(pages.accept(listOf(1L,2L),true))
        assertEquals(4,pages.offset)
        assertTrue(pages.accept(emptyList(),false))
        assertFalse(pages.more)
        assertThrows(IllegalArgumentException::class.java) { notesPagePath(-1) }
    }

    @Test fun lateChecksCannotOverrideANewerPageOrRefresh() {
        val checks = mapOf(7L to RemotePresence.UNAVAILABLE, 8L to RemotePresence.DELETED)
        assertEquals(setOf(8L),freshChecks(1,1,setOf(7L),checks).keys)
        assertTrue(freshChecks(1,2,emptySet(),checks).isEmpty())
    }
    @Test fun rateLimitKeepsLastPageAndRetryUsesIdenticalOffset() {
        val cursor = NotesCursor()
        val calls = mutableListOf<String>()
        val displayed = linkedSetOf(3L) // pin, also on second page
        fun load(code: Int, ordinary: List<Long>, deleted: Set<Long>, more: Boolean) {
            calls.add(notesPagePath(cursor.offset))
            if (code != 200 || !cursor.accept(ordinary, more)) return
            displayed.addAll(ordinary)
            displayed.removeAll(deleted)
        }
        load(200, listOf(1L,2L), emptySet(), true)
        load(429, emptyList(), emptySet(), false)
        assertEquals(setOf(1L,2L,3L), displayed)
        assertTrue(cursor.more)
        load(200, listOf(3L,4L,2L), setOf(2L), true)
        assertEquals(calls[1],calls[2])
        assertEquals(setOf(1L,3L,4L), displayed)
        assertEquals(5,cursor.offset)
        assertTrue(cursor.more)
    }

    @Test fun overlappingRefreshReschedulesOnlyTheLatestSuccessfulWalk() {
        val sweeps = PresenceSweeps()
        assertTrue(sweeps.start(1))
        assertFalse(sweeps.start(2))
        assertFalse(sweeps.start(3))
        assertEquals(3,sweeps.finish(1,3))
        assertTrue(sweeps.start(3))
        assertNull(sweeps.finish(3,3))
    }

    @Test fun pendingSweepCannotRunIfAStillNewerRefreshFailed() {
        val sweeps = PresenceSweeps()
        assertTrue(sweeps.start(1))
        assertFalse(sweeps.start(2))
        assertNull(sweeps.finish(1,3))
        assertTrue(sweeps.start(4))
        assertNull(sweeps.finish(4,4))
    }
}
