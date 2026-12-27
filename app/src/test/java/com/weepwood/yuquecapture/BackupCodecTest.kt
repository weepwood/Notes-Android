package com.weepwood.yuquecapture

import org.junit.Assert.*
import org.junit.Test

class BackupCodecTest {
    private val key = "仅供测试🔐1234".toCharArray()
    private val row = BackupRecord("id", "合成正文\n🌊\u0000", 123L, "pending")

    @Test fun preservesLocalStatesAndUsesFreshSaltAndNonce() {
        val rows = listOf("pending","sending","sent","blocked","uncertain","remote_deleted",
            "remote_missing","discarded","restored","draft","queued").map { row.copy(id = it, state = it) }
        val a = BackupCodec.encrypt(rows, key)
        val b = BackupCodec.encrypt(rows, key)
        assertFalse(a.copyOfRange(8,24).contentEquals(b.copyOfRange(8,24)))
        assertFalse(a.copyOfRange(24,36).contentEquals(b.copyOfRange(24,36)))
        assertFalse(a.decodeToString().contains(row.body))
        assertEquals(rows, BackupCodec.decrypt(BackupCodec.read(a.inputStream()), key))
    }

    @Test fun rejectsWrongPasswordCorruptionUnknownVersionAndTruncation() {
        val data = BackupCodec.encrypt(listOf(row), key)
        assertThrows(Exception::class.java) { BackupCodec.decrypt(data, "not-a-key".toCharArray()) }
        for (i in listOf(7, 36, data.lastIndex)) {
            val bad = data.clone()
            bad[i] = (bad[i].toInt() xor 1).toByte()
            assertThrows(Exception::class.java) { BackupCodec.decrypt(bad, key) }
        }
        assertThrows(Exception::class.java) { BackupCodec.decrypt(data.copyOf(data.size - 1), key) }
    }

    @Test fun boundedReaderHandlesShortReadsExactLimitAndNoProgress() {
        val source = ByteArray(16390) { it.toByte() }
        val chunks = object : java.io.ByteArrayInputStream(source) {
            override fun read(b: ByteArray, off: Int, len: Int) = super.read(b,off,minOf(3,len))
            override fun available() = 0
        }
        assertArrayEquals(source,BackupCodec.read(chunks))
        val exact = ByteArray(8388660)
        assertEquals(exact.size,BackupCodec.read(exact.inputStream()).size)
        val broken = object : java.io.ByteArrayInputStream(source) {
            override fun read(b: ByteArray, off: Int, len: Int) = 0
        }
        assertThrows(IllegalArgumentException::class.java) { BackupCodec.read(broken) }
        assertThrows(IllegalArgumentException::class.java) { BackupCodec.read(ByteArray(55).inputStream()) }
    }

    @Test fun failsClosedOnInvalidOrOversizedRecords() {
        for (rows in listOf(listOf(row,row), List(10001) { row.copy(id = it.toString()) },
            listOf(row.copy(state = "foreign")), listOf(row.copy(created = -1)),
            listOf(row.copy(id = "字".repeat(86))), listOf(row.copy(body = "字".repeat(2_796_203))),
            List(4) { row.copy(id = it.toString(), body = "x".repeat(2097152)) })) {
            assertThrows(IllegalArgumentException::class.java) { BackupCodec.encrypt(rows, key) }
        }
        assertThrows(IllegalArgumentException::class.java) { BackupCodec.encrypt(listOf(row), "short".toCharArray()) }
        assertThrows(IllegalArgumentException::class.java) { BackupCodec.read(ByteArray(8388661).inputStream()) }
    }

    @Test fun onlyOversizeRowsUseTheExtendedFormatWithinTheSameTotalLimit() {
        val legacy = listOf(row.copy(body = "字".repeat(524_288)))
        assertEquals(1,BackupCodec.layout(legacy).version)
        assertEquals(2,BackupCodec.layout(listOf(legacy.single().copy(body = legacy.single().body+"x"))).version)
        val huge = listOf(row.copy(body = "字".repeat(800_000) + "🧭"))
        val data = BackupCodec.encrypt(huge,key)
        assertEquals(2,java.nio.ByteBuffer.wrap(data).getInt(4))
        assertEquals(huge,BackupCodec.decrypt(BackupCodec.read(data.inputStream()),key))
        val altered = data.copyOf()
        java.nio.ByteBuffer.wrap(altered).putInt(4,1)
        assertThrows(Exception::class.java) { BackupCodec.decrypt(altered,key) }
        assertThrows(ArchiveProblem::class.java) {
            BackupCodec.encodedSize(listOf(row.copy(body = "x".repeat(8_388_608))))
        }
    }

    @Test fun snapshotCannotLoseDraftPromotedBetweenDatabaseAndJournalReads() {
        val draft = DraftState("a", "saving", "after", saving = true)
        val promoted = BackupRecord("a", "saving", 4L, "pending")
        var current = ArchiveDraft(0, draft)
        val captured = ArchivePlan.readStable({ current }, {
            if (current.version == 0L) {
                current = ArchiveDraft(1, DraftState("b", "after"))
                emptyList()
            } else listOf(promoted)
        }, { current.version == it })
        val result = ArchivePlan.compose(captured.notes, captured.draft)
        assertEquals(listOf("after", "saving"), result.map { it.body }.sorted())
        assertEquals(2, result.size)
    }

    @Test fun restoreWithLiveDraftAndQueuedShareCanBeExportedAgain() {
        val draft = DraftState("a", "unsaved", "incoming")
        val original = ArchivePlan.compose(emptyList(), draft)
        val restored = ArchivePlan.merge(emptyList(), draft, original).additions
        val reexport = ArchivePlan.compose(restored, draft)
        assertEquals(2, reexport.size)
        assertEquals(setOf("draft:a", "queued:a"), reexport.map { it.id }.toSet())
        assertEquals(setOf("unsaved", "incoming"), reexport.map { it.body }.toSet())
        assertEquals(reexport, BackupCodec.decrypt(BackupCodec.encrypt(reexport, key), key))
    }

    @Test fun editedDraftSurvivesSecondExportWithoutOverwritingAnOlderCopy() {
        val saved = listOf(BackupRecord("draft:q", "old draft", 0, "restored"))
        val draft = DraftState("q", "edited draft")
        val exported = ArchivePlan.compose(saved, draft)
        assertEquals(2, exported.map { it.id }.distinct().size)
        assertEquals("old draft", exported.single { it.id == "draft:q" }.body)
        assertEquals("edited draft", exported.single { it.id != "draft:q" }.body)
        val both = saved + ArchivePlan.merge(saved, draft, exported).additions
        assertEquals(2, ArchivePlan.compose(both, draft).size)
        assertTrue(ArchivePlan.merge(both, draft, exported).additions.isEmpty())
    }

    @Test fun limitCountsTheResultIncludingHiddenRowsAndCurrentJournal() {
        val saved = List(9999) { BackupRecord("kept:$it", "x", 1, "discarded") }
        val journal = DraftState("a", "last slot")
        assertEquals(1, ArchivePlan.merge(saved, journal, saved.take(1)).existing)
        assertThrows(IllegalArgumentException::class.java) {
            ArchivePlan.merge(saved, journal, listOf(row))
        }
    }

    @Test fun capacityCountsUtf8FieldsAndTheStateAfterRestore() {
        // v1: 4-byte count, six 20-byte fixed parts, 1-byte IDs and 8-byte restored states.
        val oneAndHalfMiB = "字".repeat(524288)
        val saved = List(5) { BackupRecord(it.toString(), oneAndHalfMiB, 1, "restored") }
        val exact = BackupRecord("5", "x".repeat(524110), 0, "sent")
        assertEquals(1, ArchivePlan.merge(saved, null, listOf(exact)).additions.size)
        assertThrows(IllegalArgumentException::class.java) {
            ArchivePlan.merge(saved, null, listOf(exact.copy(body = exact.body + "x")))
        }
    }

    @Test fun mergeReservesTheActiveDraftIdAndDoesNotQueueAnyIncomingState() {
        val local = DraftState("live", "unsaved")
        val incoming = listOf(row.copy(id = "live"),
            row.copy(id = "sent", state = "sending"),
            row.copy(id = "removed", state = "remote_deleted"))
        val plan = ArchivePlan.merge(emptyList(), local, incoming)
        assertTrue(plan.additions.none { it.id == "live" })
        assertEquals(listOf("restored", "restored", "discarded"), plan.additions.map { it.state })
        assertEquals(1, plan.conflictsKept)
        assertEquals(3, ArchivePlan.merge(plan.additions, local, incoming).existing)
    }

    @Test fun replayAfterTheLiveDraftWasClosedKeepsTheFirstRestoredCopy() {
        val draft = DraftState("live","my draft")
        val incoming = listOf(row.copy(id = "live"))
        val first = ArchivePlan.merge(emptyList(),draft,incoming)
        assertEquals(1,first.conflictsKept)
        val replay = ArchivePlan.merge(first.additions,null,incoming)
        assertEquals(1,replay.existing)
        assertTrue(replay.additions.isEmpty())
    }

    @Test fun exportCannotCreateAFileThatWillOverflowOnRestoreToAnEmptyDevice() {
        // Six sent records fit on the wire but expand by 24 bytes as local copies.
        val fullBody = "x".repeat(1572864)
        val source = List(6) { BackupRecord(it.toString(),
            if (it == 5) "x".repeat(524111) else fullBody, 0, "sent") }
        assertThrows(ArchiveProblem::class.java) { ArchivePlan.compose(source, null) }
    }

    @Test fun activeDraftRemainsVisibleWhenItsPreviousLocalCopyWasRemoved() {
        val hidden = BackupRecord("draft:mine", "same", 0, "discarded")
        val journal = DraftState("mine", "same")
        val records = ArchivePlan.compose(listOf(hidden), journal)
        assertEquals(2, records.size)
        assertEquals(hidden, records.single { it.hidden })
        assertEquals("same", records.single { it.state == "draft" }.body)
        val restored = ArchivePlan.merge(emptyList(), null, records).additions
        assertEquals(2, ArchivePlan.compose(restored, journal).size)
    }

    @Test fun ongoingDraftChangesFailClosedRatherThanReturningAPartialBackup() {
        var version = 1L
        assertThrows(ArchiveProblem::class.java) {
            ArchivePlan.readStable({ ArchiveDraft(version, DraftState("live", "changing")) }, {
                version++
                listOf(row)
            }, { version == it })
        }
        assertTrue(version in 2L..6L)
    }

    @Test fun allUploadStatesRestoreLocallyAndAllRemovedStatesStayHidden() {
        val visible = listOf("pending", "sending", "sent", "blocked", "uncertain", "restored", "draft", "queued")
        val hidden = listOf("discarded", "remote_deleted", "remote_missing")
        val input = (visible + hidden).map { row.copy(id = it, state = it) }
        val added = ArchivePlan.merge(emptyList(), null, input).additions
        assertEquals(visible, added.filter { it.state == "restored" }.map { it.id })
        assertEquals(hidden, added.filter { it.state == "discarded" }.map { it.id })
        assertEquals(input.size, ArchivePlan.merge(added, null, input).existing)
    }
}
