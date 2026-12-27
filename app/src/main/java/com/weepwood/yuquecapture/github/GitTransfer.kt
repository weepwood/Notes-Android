package com.weepwood.yuquecapture

import android.database.DatabaseUtils

/** Identity and revision are carried across the confirmation dialog. No account data is copied. */
internal class GitLocalItem(val key: String,val revision: Long,val digest: String,val label: String,val bytes: Long)

internal fun GitStore.localItems(): List<GitLocalItem> {
    gitRequire(get("local")=="1" && binding()==null,GitIssue.CHANGED)
    return db.rawQuery("""SELECT p.id,p.rev,p.body,p.preview,p.path,b.bytes FROM pages p
        JOIN bodies b ON b.oid=p.body WHERE p.deleted=0 AND p.hidden=0 AND p.clash IS NULL
        ORDER BY p.updated DESC,p.id""",null).use { c ->
        buildList {
            while (c.moveToNext()) {
                val title=c.getString(3).trim().replace('\n',' ').take(70).dropLastWhile { it.isHighSurrogate() }
                add(GitLocalItem(c.getString(0),c.getLong(1),c.getString(2),
                    title.ifBlank { c.getString(4) },c.getLong(5)))
            }
        }
    }
}

internal fun GitStore.copyLocalMarkdown(source: String, chosen: List<GitLocalItem>): GitImported {
    gitRequire(source!=library && binding()!=null && chosen.isNotEmpty(),GitIssue.CHANGED)
    // Bound temporary memory even when a local-only collection is larger than one snapshot.
    if (chosen.sumOf { it.bytes }>8L*GIT_FILE_LIMIT) throw ArchiveProblem("本次选择超过 8 MiB，请分批复制。")
    val rows=GitStore(context,source).use { from ->
        from.transaction {
            gitRequire(from.get("local")=="1" && from.binding()==null,GitIssue.CHANGED)
            chosen.map { item ->
                val note=from.exactPage(item.key,item.revision)
                if (note.deleted || note.hidden || note.conflict!=null || digestGitBlob(gitBytes(note.doc.raw))!=item.digest)
                    throw ArchiveProblem("原笔记已经变化，请重新选择。")
                note
            }
        }
    }
    return transaction {
        val used=occupied().toMutableSet()
        var added=0
        for ((i,note) in rows.withIndex()) {
            val hash=chosen[i].digest
            val origin="markdown:$source:${note.key}"
            if (DatabaseUtils.longForQuery(db,"SELECT count(*) FROM imported WHERE source=? AND version=?",
                    arrayOf(origin,hash))>0) continue
            val id=newGitId()
            val copy=note.doc.duplicate(id,note.updated,used)
            used+=gitPathKey(copy.path)
            write(GitNote(id,copy,null,1,note.updated))
            db.execSQL("INSERT INTO imported(source,version,target) VALUES(?,?,?)",arrayOf(origin,hash,id))
            added++
        }
        GitImported(added,rows.size-added)
    }
}
