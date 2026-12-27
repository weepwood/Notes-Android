package com.weepwood.yuquecapture

/**
 * Virtualize very long details without cutting the stored note into separate records.
 * Boundaries are computed locally so jumping to a late search hit does not scan every line.
 */
internal class NoteSections(private val row: FeedRow) {
    val count = (row.body.length - 1).coerceAtLeast(0) / SIZE + 1

    fun indexOf(offset: Int): Int {
        require(offset in 0..row.body.length)
        val index = minOf(offset / SIZE,count - 1)
        return if (index + 1 < count && start(index + 1) <= offset) index + 1 else index
    }

    fun start(index: Int): Int {
        require(index in 0..count)
        if (index == 0) return 0
        if (index == count) return row.body.length
        val text = row.body
        val limit = index * SIZE
        // Prefer a paragraph or word break. Never split a UTF-16 pair or a CRLF.
        var space = 0
        for (i in limit downTo limit - 256) {
            val c = text[i-1]
            if (c == '\n') return i
            if (space == 0 && (c == ' ' || c == '\t')) space = i
        }
        if (space > 0) return space
        return if (text[limit].isLowSurrogate() || (text[limit] == '\n' && text[limit-1] == '\r'))
            limit - 1 else limit
    }

    operator fun get(index: Int): FeedRow {
        require(index in 0 until count)
        if (count == 1) return row
        val from = start(index)
        val to = start(index + 1)
        val marks = row.marks.mapNotNull { mark ->
            val left = maxOf(mark.start,from)
            val right = minOf(mark.end,to)
            if (left >= right) null else mark.copy(start = left - from,end = right - from)
        }
        return row.copy(body = row.body.substring(from,to),marks = marks)
    }

    companion object {
        const val SIZE = 2048
        const val INLINE_LIMIT = 8192
    }
}

/** Character positions survive line wrapping, and do not retain a copy of the note. */
internal data class ReadingAnchor(
    val key: String,
    val offset: Int? = null,
    val clipped: Int = 0,
    val atEnd: Boolean = false
) {
    fun forRow(row: FeedRow): ReadingAnchor? {
        if (key != row.key) return null
        if (offset == null || atEnd) return this
        if (offset !in row.body.indices) return ReadingAnchor(key,atEnd = true)
        // A cloud edit may have moved a surrogate pair over the previous line boundary.
        return if (offset > 0 && row.body[offset].isLowSurrogate()) copy(offset = offset-1) else this
    }
}
