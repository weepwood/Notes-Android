package com.weepwood.yuquecapture

import android.os.CancellationSignal

internal enum class SearchScope(val label: String, val states: List<String>, val includeCache: Boolean = false) {
    ALL("全部",listOf("sent","pending","sending","blocked","uncertain","restored"),true),
    OUTBOX("待同步",listOf("pending","sending")),
    ATTENTION("待处理",listOf("blocked","uncertain")),
    LOCAL("仅本机",listOf("restored")),
    SYNCED("已同步",listOf("sent"),true)
}

internal data class SearchKey(val created: Long, val key: String)
internal data class SearchPage(val previews: List<FeedRow>, val next: SearchKey?)
internal const val SEARCH_PAGE_SIZE = 30

/**
 * Read all visible local rows (even beyond the timeline's 200 sent items) plus cached cloud
 * copies. Match after deciding which copy is visible, otherwise a superseded local version
 * could masquerade as a hit in its edited cloud counterpart. No query or history is persisted.
 */
internal fun Store.search(
    text: String, scope: SearchScope, after: SearchKey? = null,
    limit: Int = SEARCH_PAGE_SIZE, signal: CancellationSignal? = null
): SearchPage {
    require(limit in 1..50)
    return readSearch(text,scope,after,limit,signal)
}

/** Revalidate just the portion already visited, in one pass. Repeating every page query
 * would rescan long notes for each page on every sync or orientation change. */
internal fun Store.refreshSearch(
    text: String, scope: SearchScope, previouslyShown: Int, signal: CancellationSignal? = null
): SearchPage {
    require(previouslyShown in 0 until Int.MAX_VALUE)
    return readSearch(text,scope,null,maxOf(SEARCH_PAGE_SIZE,previouslyShown),signal)
}

private fun Store.readSearch(
    text: String, scope: SearchScope, after: SearchKey?, limit: Int, signal: CancellationSignal?
): SearchPage {
    val term = text.trim()
    val states = scope.states.joinToString(",") { "?" }
    val args = scope.states.toMutableList()
    val cache = if (!scope.includeCache) "" else """
        UNION ALL
        SELECT 'cloud:' || c.id, c.body,
               CASE WHEN n.created>0 THEN n.created ELSE c.created END, NULL, c.pinned
        FROM cloud_cache c LEFT JOIN notes n ON n.remote_id=c.id AND n.state='sent'
    """
    // instr treats %, _ and quotes literally. Only the small display excerpt crosses the cursor.
    val match = if (term.isEmpty()) "1" else "instr(lower(body),lower(?))".also { args.add(term) }
    val boundary = if (after == null) "" else {
        args.addAll(listOf(after.created.toString(),after.created.toString(),after.key))
        "WHERE stamp<CAST(? AS INTEGER) OR (stamp=CAST(? AS INTEGER) AND item_key>?)"
    }
    val sql = """
        WITH visible(item_key,body,stamp,state,pinned) AS (
            SELECT 'local:' || n.id,n.body,n.created,n.state,0 FROM notes n
            WHERE n.state IN ($states)
              AND (n.state<>'sent' OR n.remote_id IS NULL OR
                   NOT EXISTS (SELECT 1 FROM cloud_cache c WHERE c.id=n.remote_id))
            $cache
        ), matches AS (
            SELECT item_key,body,stamp,state,pinned,$match AS pos FROM visible $boundary
        )
        SELECT item_key,stamp,state,pinned,pos,substr(body,max(1,pos-36),361)
        FROM matches WHERE pos>0 ORDER BY stamp DESC,item_key ASC LIMIT ${limit+1}
    """
    val rows = readableDatabase.rawQuery(sql,args.toTypedArray(),signal).use { c ->
        buildList {
            while (c.moveToNext()) {
                signal?.throwIfCanceled()
                val sample = c.getString(5)
                val clipped = sample.offsetByCodePoints(0,minOf(360,sample.codePointCount(0,sample.length)))
                val snippet = (if (c.getInt(4) > 37) "…" else "") + sample.substring(0,clipped) +
                    if (clipped < sample.length) "…" else ""
                val state = c.getString(2)
                add(FeedRow(c.getString(0),snippet,c.getLong(1),
                    status = state?.let { syncStateLabel(it,null) }.orEmpty(),
                    marks = searchMarks(snippet,term),localState = state,pinned = c.getInt(3) != 0))
            }
        }
    }
    val previews = rows.take(limit)
    val next = if (rows.size > limit) previews.last().let { SearchKey(it.created,it.key) } else null
    return SearchPage(previews,next)
}

/** Re-read the authoritative body on tap. Snippets are never copied, sent or reconciled. */
internal fun Store.searchDetail(key: String, scope: SearchScope = SearchScope.ALL, term: String = ""): FeedRow? {
    val row = when {
        key.startsWith("local:") -> {
            val note = find(key.removePrefix("local:"))?.takeIf { it.state in scope.states } ?: return null
            // An upload or a cache refresh can race the tap. Don't show a stale local
            // body when the currently visible version is an edited cloud copy.
            val cache = if (note.state == "sent" && note.remoteId != null)
                cachedCloud(note.remoteId) else emptyList()
            FeedModel.merge(listOf(note),cache).singleOrNull()
        }
        scope.includeCache && key.startsWith("cloud:") -> key.removePrefix("cloud:").toLongOrNull()?.let { id ->
            FeedModel.merge(emptyList(),cachedCloud(id),sentCreationTimes(listOf(id))).singleOrNull()
        }
        else -> null
    } ?: return null
    if (term.isBlank()) return row
    val offset = row.body.indexOf(term,ignoreCase = true)
    if (offset < 0) return null
    // Only one mark for a detail, even if a single character occurs a million times.
    return row.copy(marks = row.marks + NoteMark(offset,offset + term.length,"match"))
}
