package com.weepwood.yuquecapture

data class LocalNote(val id: String, val body: String, val state: String, val remoteId: Long?, val created: Long,val failureCode: Int? = null,val diagnostic: UploadDiagnostic? = null,val receiptId: Long? = null,val receiptSlug: String? = null,val responseShape: String? = null)
data class CloudNote(val id: Long,val body: String,val created: Long,val marks: List<NoteMark> = emptyList(),val pinned: Boolean = false)
data class CloudPage(val notes: List<CloudNote>,val more: Boolean,val deletedIds: Set<Long>, val ordinaryIds: List<Long>)

data class FeedRow(val key: String,val body: String,val created: Long,val status: String = "",val marks: List<NoteMark> = emptyList(),val reconcileId: String? = null,val diagnosticText: String? = null,val localId: String? = null,val localState: String? = null,val cloudId: Long? = null,val pinned: Boolean = false)

internal fun FeedRow.cardLabel(): String = when {
    pinned -> "语雀置顶"
    localState == "uncertain" -> "待核对"
    localState == "blocked" -> "同步被拒绝"
    localState == "sent" -> "已同步"
    localState == "restored" -> "仅本机"
    else -> status
}

internal fun searchMarks(text: String, term: String): List<NoteMark> {
    if (term.isBlank()) return emptyList()
    return buildList {
        var from = 0
        while (from < text.length) {
            val index = text.indexOf(term,from,ignoreCase = true)
            if (index < 0) break
            from = index + term.length
            add(NoteMark(index,from,"match"))
        }
    }
}

internal const val CARD_CHARS = 1024

/** A candidate only opens a fresh detail GET. Never use this abbreviated copy as evidence. */
internal data class ReviewCandidate(val id: Long, val preview: String, val created: Long, val sameText: Boolean)

internal fun reviewCandidates(local: LocalNote, items: List<CloudNote>): List<ReviewCandidate> {
    val original = local.body.trim()
    return items.map { item ->
        ReviewCandidate(item.id, FeedRow("",item.body,item.created).preview().body, item.created,
            item.body.trim() == original)
    }.sortedWith(compareByDescending<ReviewCandidate> { it.sameText }
        .thenBy { if (it.created > 0) kotlin.math.abs(it.created - local.created) else Long.MAX_VALUE })
}

/** TextView still measures long paragraphs when maxLines is set. Limit only the card copy. */
internal fun FeedRow.preview(maxChars: Int = CARD_CHARS): FeedRow {
    require(maxChars > 0)
    if (body.length <= maxChars) return this
    val end = if (body[maxChars - 1].isHighSurrogate()) maxChars - 1 else maxChars
    val visible = marks.mapNotNull { mark ->
        if (mark.start >= end || mark.start >= mark.end) null else mark.copy(end = minOf(mark.end,end))
    }
    return copy(body = body.substring(0,end) + "…",marks = visible)
}

internal fun combineCloudCopy(previous: CloudNote?, incoming: CloudNote): CloudNote {
    if (previous == null) return incoming
    return incoming.copy(
        created = incoming.created.takeIf { it > 0 } ?: previous.created,
        pinned = previous.pinned || incoming.pinned
    )
}

internal fun distinctCloud(notes: Iterable<CloudNote>): Map<Long,CloudNote> {
    val result = linkedMapOf<Long,CloudNote>()
    for (item in notes) result[item.id] = combineCloudCopy(result[item.id], item)
    return result
}

/** A mutable offset walk can skip a row if an earlier item moves or disappears.
 * Only a complete first page is a snapshot. Otherwise require an explicit removal. */
internal fun applyFeedPage(
    rows: MutableMap<Long,CloudNote>, listed: MutableSet<Long>, page: CloudPage, first: Boolean
) {
    if (first) {
        listed.clear()
        // pin_notes describes this refresh, not the previous cached walk.
        rows.entries.forEach { if (it.value.pinned) it.setValue(it.value.copy(pinned = false)) }
    }
    for (item in page.notes) {
        listed.add(item.id)
        rows[item.id] = combineCloudCopy(rows[item.id],item)
    }
    for (id in page.deletedIds) {
        listed.add(id)
        rows.remove(id)
    }
    if (first && !page.more) rows.keys.retainAll(listed)
}

/** Keep body text out of saved state; row identity and pixel offset are sufficient. */
internal data class FeedAnchor(val key: String, val remote: Long?, val position: Int, val top: Int) {
    fun indexIn(rows: List<FeedRow>): Int {
        val exact = rows.indexOfFirst { it.key == key }
        if (exact >= 0) return exact
        val bound = if (remote == null) -1 else rows.indexOfFirst { it.cloudId == remote }
        return if (bound >= 0) bound else position.coerceIn(0,rows.lastIndex.coerceAtLeast(0))
    }
}

internal fun showEmptyFeed(issue: String, ready: Boolean, rowCount: Int, more: Boolean): Boolean =
    issue.isBlank() && ready && rowCount == 0 && !more

/** Keep only a short-lived fingerprint, never the original wire payload in a view model/cache. */
internal class ReviewContent(val note: CloudNote, private val digest: ByteArray) {
    fun matches(other: ReviewContent?): Boolean = other != null && note == other.note &&
        java.security.MessageDigest.isEqual(digest,other.digest)
}

internal fun reviewContent(
    id: Long, created: Long, format: String?, source: String?, html: String?, updated: String?
): ReviewContent? {
    // No abstract argument here: a safe list preview is not evidence of a full document.
    if (source.isNullOrBlank() && html.isNullOrBlank()) return null
    val content = NoteText.render(format,source,html,null)
    if (content.text.isBlank() || content.text == "（无文本内容）" ||
        content.marks.any { it.kind == "placeholder" }) return null
    if (format.isNullOrBlank() && content.text.startsWith("data:",ignoreCase=true)) return null
    val hash = java.security.MessageDigest.getInstance("SHA-256")
    for (part in listOf(format,source,html,updated)) {
        val bytes = part?.toByteArray(Charsets.UTF_8)
        hash.update(java.nio.ByteBuffer.allocate(4).putInt(bytes?.size ?: -1).array())
        if (bytes != null) hash.update(bytes)
    }
    return ReviewContent(CloudNote(id,content.text,created,content.marks),hash.digest())
}

object FeedModel {
    private val hidden = setOf("remote_missing","remote_deleted","discarded")
    private val chronological = compareByDescending<FeedRow> { it.created }.thenComparator { a,b ->
        // Preserve the same tie-breaker after a local copy gains a remote ID.
        when {
            a.localId != null && b.localId != null -> a.localId.compareTo(b.localId)
            a.localId == null && b.localId == null -> a.key.compareTo(b.key)
            a.localId == null -> -1
            else -> 1
        }
    }

    fun merge(
        local: List<LocalNote>, cloud: List<CloudNote>, sentTimes: Map<Long,Long> = emptyMap()
    ): List<FeedRow> {
        val remote = distinctCloud(cloud)
        val bound = local.filter { it.state == "sent" && it.remoteId != null }.associateBy { it.remoteId }
        val pending = local.filter {
            it.state !in hidden && (it.state != "sent" || it.remoteId == null || it.remoteId !in remote)
        }.map {
            val status = when(it.state) {
                "sent" -> "曾已同步 · 云端待核验"
                "restored" -> "仅本机 · 不会自动上传"
                else -> syncStateLabel(it.state,it.failureCode)
            }
            FeedRow("local:${it.id}",it.body,it.created,status,reconcileId=it.id.takeIf { _ -> it.state == "uncertain" },
                diagnosticText=if(it.state=="uncertain") diagnosticLabel(it.diagnostic,it.failureCode) else null,
                localId=it.id,localState=it.state,cloudId=it.remoteId.takeIf { _ -> it.state == "sent" })
        }
        val published = remote.values.map { item ->
            val original = bound[item.id]
            // Order and display use the same instant. A delayed upload must not
            // make an old capture look like a newly written note.
            val captured = original?.created?.takeIf { it > 0 }
                ?: sentTimes[item.id]?.takeIf { it > 0 } ?: item.created
            FeedRow("cloud:${item.id}",item.body,captured,marks=item.marks,localId=original?.id,
                cloudId=item.id,pinned=item.pinned)
        }
        return (pending + published).sortedWith(chronological)
    }
}
