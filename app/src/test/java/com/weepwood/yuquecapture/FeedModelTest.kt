package com.weepwood.yuquecapture

import org.junit.Assert.*
import org.junit.Test

class FeedModelTest {
    @Test fun readingPositionRequiresTheSameNoteAndHandlesCloudEdits() {
        val original = FeedRow("cloud:41","甲乙丙丁",1)
        val point = ReadingAnchor(original.key,2,7)
        assertSame(point,point.forRow(original))
        assertNull(point.forRow(original.copy(key = "cloud:42")))
        assertEquals(ReadingAnchor(original.key,atEnd = true),point.forRow(original.copy(body = "甲")))
        assertEquals(ReadingAnchor(original.key,1,7),point.forRow(original.copy(body = "甲🎈乙")))
        assertSame(point,point.forRow(original.copy(body = "🎈乙")))
        assertEquals(ReadingAnchor(original.key),ReadingAnchor(original.key).forRow(original.copy(body = "")))
    }

    @Test fun readingPositionRoundTripsAcrossEverySectionAndVariableLineBreaks() {
        val text = ("柳树和晚风🎈\r\n".repeat(19) + "窗".repeat(2049) + " 木桥 ").repeat(25)
        val row = FeedRow("local:reader",text,1)
        val parts = NoteSections(row)
        var length = 0
        for (index in 0 until parts.count) {
            val page = parts[index].body
            assertEquals(length,parts.start(index))
            for (lineStart in page.indices step 31) {
                val start = parts.start(index) + lineStart
                val place = ReadingAnchor(row.key,start,5).forRow(row)!!
                val restored = requireNotNull(place.offset)
                val pageIndex = parts.indexOf(restored)
                assertEquals(index,pageIndex)
                assertEquals(text[restored],page[restored - parts.start(pageIndex)])
                assertFalse(text[restored].isLowSurrogate())
            }
            length += page.length
        }
        assertEquals(text.length,parts.start(parts.count))
    }

    @Test fun longDetailsReassembleExactlyAndKeepSpansAcrossBoundaries() {
        val text = "一".repeat(2047) + "🎈" + "a".repeat(2046) + "\r\n" +
            "甲乙 ".repeat(850) + "\n" + "尾".repeat(4400)
        val sections = NoteSections(FeedRow("key",text,1,marks = listOf(
            NoteMark(2046,2051,"bold"),NoteMark(4093,4099,"link","https://example.org"),
            NoteMark(text.length - 3,text.length,"match")
        )))
        val parts = (0 until sections.count).map { sections[it] }
        assertEquals(text,parts.joinToString("") { it.body })
        assertTrue(parts.all { !it.body.first().isLowSurrogate() && !it.body.last().isHighSurrogate() })
        assertTrue(parts.none { it.body.endsWith("\r") })
        assertEquals(2,parts.flatMap { it.marks }.count { it.kind == "bold" })
        assertTrue(parts.last().marks.any { it.kind == "match" })
        var offset = 0
        parts.forEachIndexed { i,part ->
            assertEquals(i,sections.indexOf(offset))
            offset += part.body.length
            assertEquals(i,sections.indexOf(offset - 1))
            assertTrue(part.marks.all { it.start >= 0 && it.end <= part.body.length && it.end > it.start })
        }
        assertEquals(parts.lastIndex,sections.indexOf(text.length))
    }

    @Test fun longSectionIndexCoversEarlyLineBreaksAndExactMultiples() {
        val size = NoteSections.SIZE
        val text = "q".repeat(size - 128) + "\n" + "x".repeat(size + 127)
        val sections = NoteSections(FeedRow("key",text,1))
        assertEquals(2,sections.count)
        assertEquals(1,sections.indexOf(size - 50))
        assertEquals(text,sections[0].body + sections[1].body)
        assertEquals("",NoteSections(FeedRow("empty","",0))[0].body)
    }
    @Test fun previewClipsOnlyTheCardAndKeepsValidUnicodeAndMarks() {
        val full = FeedRow("local:d","树🪴abcd",1,marks = listOf(
            NoteMark(0,6,"bold"), NoteMark(3,7,"italic")
        ))
        val card = full.preview(2)
        assertEquals("树…",card.body)
        assertEquals(listOf(NoteMark(0,1,"bold")),card.marks)
        assertEquals("树🪴abcd",full.body)
        assertSame(full,full.preview())
    }

    @Test fun candidateRankingComparesFullBodiesBeforeDiscardingLongPreviews() {
        val shared = "记".repeat(CARD_CHARS - 1) + "🌿" + "散步".repeat(10000)
        val local = LocalNote("id",shared + "甲","uncertain",null,100L)
        val results = reviewCandidates(local,listOf(
            CloudNote(4,shared + "乙",101L), CloudNote(5,local.body + "\n",300L),
            CloudNote(6,"无时间",0), CloudNote(7,"另一条",120L)
        ))
        assertEquals(listOf(5L,4L,7L,6L),results.map { it.id })
        assertEquals(5L,results.single { it.sameText }.id)
        assertEquals(results.first().preview,results[1].preview)
        assertEquals("记".repeat(CARD_CHARS - 1) + "…",results.first().preview)
    }

    @Test fun matchMarksUseLiteralTermsAndUtf16Offsets() {
        val body = "💡x.%_ x.%_"
        assertEquals(listOf(NoteMark(2,6,"match"),NoteMark(7,11,"match")),searchMarks(body,"X.%_"))
        assertTrue(searchMarks(body," ").isEmpty())
        assertTrue(searchMarks(body,".*").isEmpty())
    }

    @Test fun sortsAndDeduplicatesByRemoteId() {
        val local = listOf(LocalNote("a","本地副本","sent",7,1),LocalNote("b","新草稿","pending",null,30))
        val cloud = listOf(CloudNote(7,"云端正文",20),CloudNote(8,"旧小记",10))
        val rows = FeedModel.merge(local,cloud)
        // The bound local note keeps its capture time (1), not the later server time (20).
        assertEquals(listOf("新草稿","旧小记","云端正文"),rows.map { it.body })
        assertEquals("待同步",rows.first().status)
    }
    @Test fun retainsSyncedLocalWhenCloudUnavailable() {
        val rows = FeedModel.merge(listOf(LocalNote("a","已保存","sent",7,10)),emptyList())
        assertEquals("曾已同步 · 云端待核验",rows.single().status)
    }
    @Test fun identicalTextWithDifferentIdsIsNotDeduplicated() {
        assertEquals(2,FeedModel.merge(emptyList(),listOf(CloudNote(1,"相同",1),CloudNote(2,"相同",2))).size)
    }

    @Test fun sentNoteKeepsItsCaptureTimeWhenDelayedUploadArrives() {
        val sent = LocalNote("a","local","sent",7L,100L)
        val newer = LocalNote("b","later","pending",null,200L)
        val cloud = CloudNote(7L,"edited on server",900L)
        val rows = FeedModel.merge(listOf(sent,newer),listOf(cloud))
        assertEquals(listOf("later","edited on server"),rows.map { it.body })
        assertEquals(listOf(200L,100L),rows.map { it.created })
    }

    @Test fun malformedRemoteTimeCannotEraseTheCaptureDate() {
        val sent = LocalNote("a","local","sent",7L,100L)
        val row = FeedModel.merge(listOf(sent),listOf(CloudNote(7L,"server",0L))).single()
        assertEquals(100L,row.created)
        assertEquals("server",row.body)
    }

    @Test fun duplicateWithMissingTimestampDoesNotEraseAKnownDate() {
        val rows = FeedModel.merge(emptyList(),listOf(CloudNote(7L,"old",100L),CloudNote(7L,"new",0L)))
        assertEquals(100L,rows.single().created)
    }

    @Test fun oldLocalBindingsOutsideTheVisibleLocalBudgetKeepTheirCaptureDate() {
        val remote = listOf(CloudNote(1,"delayed",900),CloudNote(2,"other",200))
        val rows = FeedModel.merge(emptyList(),remote,mapOf(1L to 100L,2L to 0L))
        assertEquals(listOf(200L,100L),rows.map { it.created })
        assertEquals(listOf(2L,1L),rows.map { it.cloudId })
    }

    @Test fun pinIsMetadataNotAnOrderingRuleAndCannotMaskOrdinaryData() {
        val rows = FeedModel.merge(emptyList(),listOf(
            CloudNote(1,"pin fragment",0,pinned=true),CloudNote(2,"newer",200),CloudNote(1,"full",100)))
        assertEquals(listOf("newer","full"),rows.map { it.body })
        assertEquals(100L,rows.last().created)
        assertTrue(rows.last().pinned)
        assertFalse(rows.first().pinned)
    }

    @Test fun terminalOffsetPageDoesNotDeleteUnverifiedCacheWhenRowsMove() {
        val window = (1L..45L).associateWith { CloudNote(it,"cached",it) }.toMutableMap()
        val listed = mutableSetOf<Long>()
        val pages = NotesCursor()
        val live = (1L..45L).toMutableList()
        repeat(3) { page ->
            if (page == 1) live.removeAt(0)
            val wire = live.drop(pages.offset).take(20)
            val more = pages.offset + wire.size < live.size
            assertTrue(pages.accept(wire,more))
            applyFeedPage(window,listed,CloudPage(wire.map { CloudNote(it,"live",it) },more,emptySet(),wire),page == 0)
        }
        assertFalse(pages.more)
        assertFalse(21L in listed)
        assertEquals("cached",window[21L]?.body)
        assertEquals("live",window[22L]?.body)
        assertFalse(1L in freshChecks(1,1,listed,mapOf(1L to RemotePresence.UNAVAILABLE)))
    }

    @Test fun explicitDeletionWinsAndCompleteFirstPageStillReplacesSnapshot() {
        val window = mutableMapOf(1L to CloudNote(1,"stale",1),2L to CloudNote(2,"retained",2))
        val listed = mutableSetOf<Long>()
        applyFeedPage(window,listed,CloudPage(emptyList(),true,setOf(1),listOf(1)),true)
        assertEquals(setOf(2L),window.keys)
        applyFeedPage(window,listed,CloudPage(emptyList(),false,emptySet(),emptyList()),true)
        assertTrue(window.isEmpty())
    }

    @Test fun activePinSurvivesOrdinaryPageButNotANewWalkWithoutIt() {
        val window = mutableMapOf<Long,CloudNote>()
        val listed = mutableSetOf<Long>()
        applyFeedPage(window,listed,CloudPage(listOf(CloudNote(1,"pin",100,pinned=true)),true,emptySet(),listOf(2)),true)
        applyFeedPage(window,listed,CloudPage(listOf(CloudNote(1,"full",0)),false,emptySet(),listOf(1)),false)
        assertEquals(CloudNote(1,"full",100,pinned=true),window[1L])
        applyFeedPage(window,listed,CloudPage(listOf(CloudNote(1,"normal",0)),false,emptySet(),listOf(1)),true)
        assertEquals(CloudNote(1,"normal",100),window[1L])
    }

    @Test fun reviewNeverUsesAnAbstractOpaqueSourceOrPlaceholderAsProof() {
        assertNull(reviewContent(1,100,"lake",null,null,null))
        assertNull(reviewContent(1,100,"lake","data:opaque",null,null))
        assertNull(reviewContent(1,100,"lake",null,"<p>text<img src='a'></p>",null))
        assertNull(reviewContent(1,100,"html","<card name='file'></card>",null,null))
        assertNull(reviewContent(1,100,"markdown","  ",null,null))
        assertNotNull(reviewContent(1,100,"markdown","original",null,null))
        assertNotNull(reviewContent(1,100,"lake","data:opaque","<p>complete</p>",null))
    }

    @Test fun identicalPreviewAndCreatedTimeCannotMaskAChangedSourceOrLink() {
        fun content(source:String, target:String, updated:String = "v1") =
            checkNotNull(reviewContent(1,100,"lake",source,"<p><a href='https://example.invalid/$target'>name</a></p>",updated))
        val first = content("data:1","a")
        assertTrue(first.matches(content("data:1","a")))
        assertFalse(first.matches(content("data:2","a")))
        assertFalse(first.matches(content("data:1","b")))
        assertFalse(first.matches(content("data:1","a","v2")))
        assertFalse(first.matches(null))
    }

    @Test fun emptyHintFollowsLocalRendersWithoutReplacingNetworkErrors() {
        assertTrue(showEmptyFeed("",true,0,false))
        assertFalse(showEmptyFeed("",true,1,false))
        assertFalse(showEmptyFeed("",true,0,true))
        assertFalse(showEmptyFeed("",false,0,false))
        assertFalse(showEmptyFeed("offline",true,0,false))
    }

    @Test fun anchorFollowsTheBoundIdWhenKeysChangeAndFallsBackInsideTheWindow() {
        val rows = listOf(FeedRow("cloud:8","new",200,cloudId=8),FeedRow("cloud:7","target",100,cloudId=7))
        assertEquals(1,FeedAnchor("local:old",7,0,-12).indexIn(rows))
        assertEquals(1,FeedAnchor("cloud:7",null,0,-12).indexIn(rows))
        assertEquals(1,FeedAnchor("missing",null,60,5).indexIn(rows))
        assertEquals(0,FeedAnchor("missing",null,60,5).indexIn(emptyList()))
    }
}
