package com.weepwood.yuquecapture

import org.junit.Assert.*
import org.junit.Test

class ArchiveReceiptTest {
    @Test fun aRecreatedWindowStaysBusyUntilTheExistingWriteFinishes() {
        val receipt = ArchiveReceipt(ArchiveWrite.EXPORT)
        val first = mutableListOf<Pair<String, Boolean>>()
        val second = mutableListOf<Pair<String, Boolean>>()
        val old: (String, Boolean) -> Unit = { text, busy -> first.add(text to busy) }
        receipt.attach(old)
        receipt.attach { text, busy -> second.add(text to busy) }
        receipt.detach(old)
        receipt.complete("已校验")
        assertEquals(listOf(ArchiveWrite.EXPORT.progress to true), first)
        assertEquals(first + ("已校验" to false), second)
        assertNull(receipt.pendingKind)
    }

    @Test fun aResultBetweenWindowsCanBeReadAgainWithoutRepeatingTheOperation() {
        val receipt = ArchiveReceipt(ArchiveWrite.RESTORE)
        val old: (String, Boolean) -> Unit = { _, busy -> assertTrue(busy) }
        receipt.attach(old)
        receipt.detach(old)
        receipt.complete("已恢复 7 条")
        repeat(2) {
            val calls = mutableListOf<Pair<String, Boolean>>()
            receipt.attach { text, busy -> calls.add(text to busy) }
            assertEquals(listOf("已恢复 7 条" to false), calls)
        }
        assertThrows(IllegalStateException::class.java) { receipt.complete("不应覆盖结果") }
    }

    @Test fun aColdRestartReportsUnconfirmedResultsAndReenablesTheControls() {
        for (action in ArchiveWrite.entries) {
            val pending = ArchiveReceipt(action)
            assertEquals(action.name, pending.pendingKind)
            val recovered = checkNotNull(ArchiveReceipt.interrupted(pending.pendingKind))
            val events = mutableListOf<Pair<String, Boolean>>()
            recovered.attach { text, busy -> events.add(text to busy) }
            assertEquals(listOf(action.unknown to false), events)
            assertNull(recovered.pendingKind)
        }
        assertNull(ArchiveReceipt.interrupted(null))
        assertNull(ArchiveReceipt.interrupted("preview"))
    }
}
