package com.weepwood.yuquecapture

import android.database.DatabaseUtils

internal enum class GitChoice { LOCAL,REMOTE,BOTH,MERGE }
internal class GitStaleEditor : Exception()

/** Owned by the serial editor queue. A second window cannot overwrite or discard a newer draft. */
internal class GitDraftWriter(private var previous: GitDraft?) {
    fun persist(store: GitStore, input: GitDraft): GitDraft {
        val candidate = input.copy(id=previous?.id ?: input.id)
        val saved = try {
            store.saveDraft(candidate,previous)
            candidate
        } catch (_: GitStaleEditor) {
            candidate.copy(id=newGitId()).also { store.saveDraft(it) }
        }
        previous = saved
        return saved
    }
    fun discard(store: GitStore) {
        store.discardDraft(previous ?: throw GitStaleEditor())
        previous = null
    }
}

internal fun GitStore.exactPage(key: String, revision: Long): GitNote {
    val note = read(key)
    if (note==null || note.revision!=revision) throw GitStaleEditor()
    return note
}

/** Commit the editor revision and consume its durable draft together. Work is derived from base vs body. */
internal fun GitStore.finishDraft(draft: GitDraft, asCopy: Boolean = false): String = transaction {
    val existing = draft(draft.id)
    if (existing != draft) throw GitStaleEditor()
    val now = System.currentTimeMillis()
    require(draft.body.isNotBlank() && gitBytes(draft.body).size <= 8 * GIT_FILE_LIMIT)
    val old = if (asCopy) null else draft.note?.let { exactPage(it,draft.version) }
    if (old!=null && draft.merging) {
        resolve(old.key,old.revision,GitChoice.MERGE,draft.body)
        db.delete("drafts","id=?",arrayOf(draft.id))
        return@transaction old.key
    }
    val next = if (old==null) {
        if (read(draft.id)!=null) throw GitStaleEditor()
        GitNote(draft.id,GitDoc.create(draft.body,now,occupied(),draft.id),null,1,now)
    } else {
        if (old.conflict!=null || old.deleted) throw GitStaleEditor()
        val doc = old.doc.edit(draft.body,old.key,now)
        old.copy(doc=doc).changed(now)
    }
    write(next)
    db.delete("drafts","id=?", arrayOf(draft.id))
    next.key
}

internal fun GitStore.setRemoved(key: String, revision: Long, hideOnly: Boolean) = transaction {
    val old = exactPage(key,revision)
    if (old.conflict!=null || old.deleted) throw GitStaleEditor()
    write(old.copy(deleted=!hideOnly,hidden=hideOnly).changed(System.currentTimeMillis()))
}

internal fun GitStore.unhideOrRecover(key: String, revision: Long) = transaction {
    val old = exactPage(key,revision)
    if (old.conflict!=null) throw GitStaleEditor()
    val now = System.currentTimeMillis()
    if (old.gone) {
        // Another device may already have used the old path.
        addCopy(old.doc,now)
    } else write(old.copy(hidden=false,deleted=false).changed(now))
}

internal fun GitStore.addCopy(source: GitDoc, now: Long = System.currentTimeMillis()): String {
    check(db.inTransaction())
    val id = newGitId()
    val copy = source.duplicate(id,now,occupied())
    write(GitNote(id,copy,null,1,now))
    return id
}

/** Choices only change a local base. Any later remote advance goes through three-way comparison again. */
internal fun GitStore.resolve(key: String, revision: Long, choice: GitChoice, merged: String? = null) = transaction {
    val row = exactPage(key,revision)
    val conflict = row.conflict ?: throw GitStaleEditor()
    val other = conflict.remote
    require(conflict.kind != Clash.BLOCKED)
    require(conflict.kind!=Clash.IDENTITY || choice==GitChoice.BOTH || choice==GitChoice.REMOTE)
    val now = System.currentTimeMillis()
    if (choice!=GitChoice.LOCAL) rescue(row.doc,"处理前的本机版本",now)
    if (other!=null && choice!=GitChoice.REMOTE) rescue(other,"处理前的仓库版本",now)
    val next = when (choice) {
        GitChoice.BOTH,GitChoice.REMOTE -> {
            if (choice==GitChoice.BOTH) addCopy(row.doc,now)
            row.copy(doc=other ?: row.doc,base=other,deleted=other==null)
        }
        GitChoice.LOCAL -> row.copy(doc=row.doc.copy(path=other?.path ?: row.doc.path),base=other)
        GitChoice.MERGE -> {
            require(!merged.isNullOrBlank() && gitBytes(merged).size<=8 * GIT_FILE_LIMIT)
            val nextDoc = (other ?: row.doc).edit(merged,row.key,now)
            row.copy(doc=nextDoc,base=other,deleted=false)
        }
    }
    write(next.copy(conflict=null,hidden=false).changed(now))
}

internal fun GitStore.restoreVersion(key: String, revision: Long, earlier: GitDoc) = transaction {
    val row = exactPage(key,revision)
    if (row.conflict!=null || row.deleted || row.pending) throw GitStaleEditor()
    gitRequire(earlier.path in paths(key) && (earlier.stableId==row.doc.stableId || earlier.stableId==null),
        GitIssue.HISTORY)
    val time = System.currentTimeMillis()
    rescue(row.doc,"历史恢复前的版本",time)
    val doc = earlier.copy(path=row.doc.path)
    val restored = if (doc.stableId==null && row.doc.stableId!=null)
        doc.edit(doc.body,checkNotNull(row.doc.stableId),time) else doc
    write(row.copy(doc=restored).changed(time))
}

internal class GitImported(val added: Int,val skipped: Int)
internal fun GitStore.copyIntoLibrary(items: List<BackupRecord>): GitImported = transaction {
    val occupied = occupied().toMutableSet()
    var added = 0
    for (item in items) {
        val digest = digestGitBlob(gitBytes(item.body))
        val source = "local:" + item.id
        if (DatabaseUtils.longForQuery(db,"SELECT count(*) FROM imported WHERE source=? AND version=?",
                arrayOf(source,digest))>0) continue
        val id = newGitId()
        val doc = GitDoc.create(item.body,item.created,occupied,id)
        occupied += gitPathKey(doc.path)
        write(GitNote(id,doc,null,1,item.created))
        db.execSQL("INSERT INTO imported(source,version,target) VALUES(?,?,?)",arrayOf(source,digest,id))
        added++
    }
    GitImported(added,items.size-added)
}
