package com.weepwood.yuquecapture

import org.junit.Assert.*
import org.junit.Test

class NoteChangesTest {
    @Test fun subscriptionsAreUniqueAndRemovable() {
        val events = NoteChanges()
        var calls = 0
        val listener: () -> Unit = { calls++ }
        events.add(listener); events.add(listener)
        events.publish()
        assertEquals(1,calls)
        events.remove(listener); events.publish()
        assertEquals(1,calls)
    }
    @Test fun failingSubscriberDoesNotPreventNotification() {
        val events = NoteChanges()
        var calls = 0
        events.add { error("test failure") }
        events.add { calls++ }
        events.publish()
        assertEquals(1,calls)
    }
    @Test fun rereadingTerminalStateReplacesSendingAndDeduplicatesById() {
        val sending = LocalNote("a","text","sending",null,1)
        assertEquals("同步中",FeedModel.merge(listOf(sending),emptyList()).single().status)
        val sent = sending.copy(state="sent",remoteId=7)
        assertEquals("曾已同步 · 云端待核验",FeedModel.merge(listOf(sent),emptyList()).single().status)
        assertEquals("cloud:7",FeedModel.merge(listOf(sent),listOf(CloudNote(7,"text",2))).single().key)
    }
    @Test fun unknownOutcomeIsNeverAssumedSentFromIdenticalText() {
        val unknown = LocalNote("a","same","uncertain",null,1)
        val rows = FeedModel.merge(listOf(unknown),listOf(CloudNote(7,"same",2)))
        assertEquals(2,rows.size)
        assertTrue(rows.any { it.status.contains("不确定") })
    }
}
