package com.weepwood.yuquecapture

import android.content.Context

/** Exercise strict boundaries with identical timestamps and interleaved hidden states. */
internal fun deepReviewPagination(ctx: Context) {
    Store(ctx).use { store ->
        val db = store.writableDatabase
        for (count in listOf(100,1000,10000)) {
            db.delete("notes",null,null)
            db.execSQL("""WITH RECURSIVE fixture(n) AS
                (VALUES(1) UNION ALL SELECT n+1 FROM fixture WHERE n<$count)
                INSERT INTO notes(id,body,state,created)
                SELECT printf('a%05d',n),'sample','uncertain',42 FROM fixture
                UNION ALL SELECT printf('b%05d',n),'sample',
                  CASE n%3 WHEN 0 THEN 'remote_missing' WHEN 1 THEN 'discarded' ELSE 'remote_deleted' END,
                  42 FROM fixture""")
            for (removed in listOf(false,true)) {
                var tail: Store.ReviewKey? = null
                var expected = count
                do {
                    val page = store.reviewPage(removed,tail)
                    check(page.rows.size in 1..30)
                    for (row in page.rows) {
                        check(row.id.first() == if (removed) 'b' else 'a')
                        check(row.id.substring(1).toInt() == expected--)
                    }
                    tail = page.next
                } while (tail != null)
                check(expected == 0)
            }
        }
    }
}

/** Synthetic fixtures; run only under ReliabilityRunner's isolated debug guard. */
internal fun localReviewPagination(ctx: Context) {
    check(ctx.packageName == "com.weepwood.yuquecapture.debug")
    Store(ctx).use { store ->
        fun insert(id: String, state: String, created: Long) {
            store.writableDatabase.execSQL("INSERT INTO notes(id, body, state, created) VALUES(?,?,?,?)",
                arrayOf<Any>(id, "sample", state, created))
        }
        val ids = (1..65).map { "r" + it.toString().padStart(3,'0') }
        ids.forEach { insert(it, "uncertain", 100) }
        insert("old", "uncertain", 99)
        insert("deleted", "remote_deleted", 100)
        insert("missing", "remote_missing", 99)
        insert("gone", "discarded", 98)
        insert("restored", "restored", 101)
        val first = store.reviewPage(false)
        check(first.rows.size == 30 && first.next != null)
        insert("new", "uncertain", 101)
        check(store.removeLocal("r065","uncertain"))
        val second = store.reviewPage(false,first.next)
        check(second.rows.size == 30 && second.next != null)
        val last = store.reviewPage(false,second.next)
        check(last.next == null && last.rows.size == 6)
        check((first.rows + second.rows + last.rows).map { it.id } == ids.reversed() + "old")
        val removed = store.reviewPage(true,limit = 4)
        check(removed.next == null && removed.rows.map { it.id } == listOf("r065","deleted","missing","gone"))
        check(runCatching { store.reviewPage(false,limit = 51) }.isFailure)
        check(runCatching { store.reviewPage(false,limit = 0) }.isFailure)
    }
}
