package com.weepwood.yuquecapture

import org.junit.Assert.*
import org.junit.Test

class FeedModelTest {
    @Test fun sortsAndDeduplicatesByRemoteId() {
        val local = listOf(LocalNote("a","本地副本","sent",7,1),LocalNote("b","新草稿","pending",null,30))
        val cloud = listOf(CloudNote(7,"云端正文",20),CloudNote(8,"旧小记",10))
        val rows = FeedModel.merge(local,cloud)
        assertEquals(listOf("新草稿","云端正文","旧小记"),rows.map { it.body })
        assertEquals("待同步",rows.first().status)
    }
    @Test fun retainsSyncedLocalWhenCloudUnavailable() {
        val rows = FeedModel.merge(listOf(LocalNote("a","已保存","sent",7,10)),emptyList())
        assertEquals("曾已同步 · 云端待核验",rows.single().status)
    }
    @Test fun identicalTextWithDifferentIdsIsNotDeduplicated() {
        assertEquals(2,FeedModel.merge(emptyList(),listOf(CloudNote(1,"相同",1),CloudNote(2,"相同",2))).size)
    }
}
