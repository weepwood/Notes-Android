package com.weepwood.yuquecapture

import android.content.Context
import android.os.CancellationSignal
import android.os.OperationCanceledException

internal fun searchContracts(ctx: Context) {
    Store(ctx).use { store ->
        val db = store.writableDatabase
        val long = "树".repeat(5000) + "📝Notebook 100%_'" + "末行".repeat(500)
        val states = listOf("pending","sending","uncertain","blocked","restored","discarded","remote_missing","remote_deleted")
        for (state in states) {
            db.execSQL("INSERT INTO notes(id,body,state,created) VALUES(?,?,?,1)",
                arrayOf(state,if (state == "pending") long else "草稿记录",state))
        }
        db.execSQL("INSERT INTO notes(id,body,state,created,remote_id) VALUES('copy','旧版本','sent',2,7)")
        store.cacheCloud(listOf(CloudNote(7,"新版本",50,pinned = true),CloudNote(8,"草稿记录",3)))
        fun find(q: String, scope: SearchScope = SearchScope.ALL) = store.search(q,scope).previews
        check(find("").size == 7)
        check(find("旧版本").isEmpty() && find("新版本").single().let { it.pinned && it.created == 2L })
        check(find("草稿记录").size == 5)
        check(find("💡").isEmpty() && find("_%").isEmpty())
        val hit = find("  notebook 100%_' ").single()
        check(hit.body.startsWith("…") && hit.body.endsWith("…") && hit.body.length < 400)
        check(hit.marks.single().let { hit.body.substring(it.start,it.end) == "Notebook 100%_'" })
        check(store.searchDetail(hit.key)?.body == long)
        val full = checkNotNull(store.searchDetail(hit.key,SearchScope.OUTBOX,"notebook"))
        check(full.body == long && full.marks.single().start == 5002)
        check(store.searchDetail(hit.key,SearchScope.LOCAL) == null)
        check(store.searchDetail("local:copy",SearchScope.SYNCED,"旧版本") == null)
        check(store.searchDetail("local:copy",SearchScope.SYNCED,"新版本")?.body == "新版本")
        check(store.searchDetail("cloud:7",SearchScope.ATTENTION) == null)
        check(store.searchDetail("cloud:7")?.let { it.body == "新版本" && it.created == 2L } == true)
        check(store.searchDetail("local:discarded") == null)
        check(find("",SearchScope.OUTBOX).size == 2 && find("",SearchScope.LOCAL).size == 1)
        check(find("",SearchScope.ATTENTION).size == 2 && find("",SearchScope.SYNCED).size == 2)
        check(store.removeLocal("pending","pending") && store.searchDetail(hit.key) == null)
        val signal = CancellationSignal().apply { cancel() }
        check(runCatching { store.search("草稿",SearchScope.ALL,signal = signal) }.exceptionOrNull() is OperationCanceledException)
    }
}

internal fun searchPagination(ctx: Context) {
    Store(ctx).use { store ->
        val db = store.writableDatabase
        db.beginTransaction()
        try {
            db.compileStatement("INSERT INTO notes(id,body,state,created,remote_id) VALUES(?,?,'sent',10,?)").use { insert ->
                repeat(260) { index ->
                    insert.bindString(1,"local$index")
                    insert.bindString(2,"item $index")
                    insert.bindLong(3,index + 1L)
                    insert.executeInsert()
                }
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        check(store.list().size == 200)
        val keys = mutableSetOf<String>()
        var next: SearchKey? = null
        do {
            val page = store.search("item",SearchScope.ALL,next)
            check(page.previews.isNotEmpty() && page.previews.size <= 30)
            page.previews.forEach { check(keys.add(it.key)) }
            if (next == null) store.add("newer","item")
            next = page.next
        } while (next != null)
        check(keys.size == 260 && "local:newer" !in keys)
        check(store.search("item",SearchScope.ALL).previews.first().key == "local:newer")
        val previous = store.refreshSearch("item",SearchScope.ALL,90)
        val anchor = FeedAnchor(previous.previews[68].key,null,68,-20)
        store.add("newest","item")
        val refreshed = store.refreshSearch("item",SearchScope.ALL,previous.previews.size)
        check(refreshed.previews.size == 90)
        check(anchor.indexIn(refreshed.previews) == 69)
        val nextPage = store.search("item",SearchScope.ALL,checkNotNull(refreshed.next))
        check(nextPage.previews.first().key == previous.previews.last().key)
        check((refreshed.previews + nextPage.previews).map { it.key }.toSet().size == 120)
        check(store.refreshSearch("item",SearchScope.OUTBOX,90).previews.size == 2)
        check(store.refreshSearch("item",SearchScope.ALL,0).previews.size == SEARCH_PAGE_SIZE)
        val stopped = CancellationSignal().apply { cancel() }
        check(runCatching { store.refreshSearch("item",SearchScope.ALL,90,stopped) }
            .exceptionOrNull() is OperationCanceledException)
    }
}
