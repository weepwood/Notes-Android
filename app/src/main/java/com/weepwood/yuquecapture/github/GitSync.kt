package com.weepwood.yuquecapture

import android.database.DatabaseUtils

internal fun GitStore.freeze(batch: GitBatch) {
    check(db.inTransaction() && get("batch")==null)
    put("batch",batch.id)
    put("parent",batch.parent)
    put("initBatch",batch.marker)
    put("receipt",batch.receipt)
    for (c in batch.changes) {
        db.execSQL("INSERT INTO frozen(id,rev,path,body) VALUES(?,?,?,?)",
            arrayOf<Any?>(c.key,c.revision,c.path,c.doc?.let { cache(it.raw) }))
    }
}

internal fun GitStore.frozen(): GitBatch? {
    val id = get("batch") ?: return null
    val changes = db.rawQuery("SELECT id,rev,path,body FROM frozen",null).use { c ->
        buildList {
            while (c.moveToNext()) {
                val path = c.getString(2)
                add(GitChange(c.getString(0),c.getLong(1),path,c.getString(3)?.let { GitDoc(path,text(it)) }))
            }
        }
    }
    return GitBatch(id,checkNotNull(get("parent")),get("initBatch"),changes,get("receipt"))
}

internal fun GitStore.releaseBatch(id: String) {
    check(db.inTransaction() && get("batch")==id)
    db.delete("frozen",null,null)
    for (key in listOf("batch","parent","initBatch","receipt")) put(key,null)
}

internal fun GitStore.acknowledge(epoch: String,batch: GitBatch,sha: String) = transaction {
    guard(epoch)
    check(get("batch")==batch.id)
    val now = System.currentTimeMillis()
    for (change in batch.changes) {
        val current = checkNotNull(read(change.key))
        write(current.confirmed(change,now))
    }
    if (batch.marker!=null) { put("initial",null); put("incomplete",sha) }
    put("head",sha)
    put("lastCommit",sha)
    releaseBatch(batch.id)
}

internal data class GitCounts(val waiting: Long,val conflicts: Long,val oversize: Long)
internal fun GitStore.counts(): GitCounts {
    fun count(where: String) = DatabaseUtils.longForQuery(db,
        "SELECT count(*) FROM pages p JOIN bodies b ON p.body=b.oid WHERE $where",null)
    val dirty = "clash IS NULL AND ((deleted=1 AND base IS NOT NULL) OR " +
        "(deleted=0 AND (body IS NOT base OR path IS NOT base_path)))"
    return GitCounts(count("$dirty AND (deleted=1 OR bytes<=$GIT_FILE_LIMIT)"),count("clash IS NOT NULL"),
        count("$dirty AND deleted=0 AND bytes>$GIT_FILE_LIMIT"))
}

internal fun GitTree.checkCapacity(changes: List<GitChange>) {
    var files=blobs.size
    var bytes=blobs.values.sumOf { it.size.toLong() }
    changes.forEach { change ->
        val before=blobs[change.path]
        if (before!=null) { files--; bytes-=before.size }
        if (change.doc!=null) { files++; bytes+=change.doc.size }
    }
    // Never leave another device with a library this version cannot read after our own commit.
    gitRequire(files<=GIT_INDEX_LIMIT && bytes<=16L*GIT_FILE_LIMIT,GitIssue.SIZE)
}

/** One isolated library, one authenticated repository, no Android Activity references. */
internal class GitSync(
    private val store: GitStore, private val api: GitRepository, private val epoch: String,
    private val stopped: () -> Boolean = { false }, private val maxDownloads: Int = 48
) {
    private val repo = checkNotNull(store.binding())
    private fun guard() {
        store.guard(epoch)
        gitRequire(!stopped(),GitIssue.NETWORK)
    }

    fun run(): Boolean {
        guard()
        val head = api.verify(repo)
        guard()
        val pending = store.frozen()
        if (pending!=null) {
            val sha = api.checkReceipt(repo,pending,head) ?: throw GitFailure(GitIssue.UNCERTAIN)
            store.acknowledge(epoch,pending,sha)
        }
        val known = store.get("head")
        if (known!=null) api.descendant(repo,known,head)
        if (known==head && store.get("initial")==null && store.counts().waiting==0L &&
            store.get("incomplete")==null) return finish(head)

        val vault = checkNotNull(store.get("vault"))
        val resumed = store.staged(head,vault)
        val tree = resumed ?: api.tree(repo,head)
        guard()
        tree.checkCapacity(emptyList())
        if (tree.marker==null) {
            gitRequire(store.get("initial")==head && known==null,GitIssue.CHANGED)
            val init = GitBatch(newGitId(),head,vault,emptyList())
            store.transaction { guard(); store.freeze(init) }
            deliver(init)
            return true
        }
        gitRequire(tree.marker==vault,GitIssue.CHANGED)

        val index = download(tree,resumed!=null)
        val batch = store.transaction {
            guard()
            val plan = GitPlanner.compare(store.records(forSync=true),index,System.currentTimeMillis())
            tree.checkCapacity(plan.writes)
            plan.updated.forEach(store::write)
            store.put("head",head)
            store.put("initial",null)
            store.put("skipped",(index.skipped+index.blocked.size+plan.quarantined).toString())
            store.put("progress",null)
            store.put("incomplete",null)
            store.discardScan()
            if (plan.writes.isEmpty()) null
            else GitBatch(newGitId(),head,null,plan.writes).also(store::freeze)
        }
        val latest = if (batch!=null) deliver(batch) else head
        return finish(latest)
    }

    private fun finish(verified: String): Boolean = store.transaction {
        guard()
        val count = store.counts()
        store.put("checked",System.currentTimeMillis().toString())
        store.put("problem",null)
        store.put("retryAt",null)
        if (count==GitCounts(0,0,0) && (store.get("skipped")?.toIntOrNull() ?: 0)==0) {
            store.put("clean",verified)
        }
        store.prune()
        count.waiting>0
    }

    private fun download(tree: GitTree,resuming: Boolean): GitIndex {
        val blocked = tree.blocked.toMutableSet()
        val cached = store.db.rawQuery("SELECT oid FROM bodies UNION ALL SELECT k FROM meta WHERE k GLOB 'reject:*'",null)
            .use { c -> buildSet { while (c.moveToNext()) add(c.getString(0)) } }.toMutableSet()
        var reads = 0
        val start = System.nanoTime()
        store.transaction {
            guard()
            if (!resuming) store.discardScan()
            store.put("incomplete",tree.head)
        }
        // Fetch only missing objects on each pass. Never rebuild 10,000 documents for each page.
        for ((path,file) in tree.blobs) {
            val rejected = "reject:" + file.oid
            if (gitPathKey(path) in blocked || file.oid in cached || rejected in cached) continue
            guard()
            if (reads>=maxDownloads || (reads>0 && System.nanoTime()-start > 65_000_000_000L)) {
                val done = tree.blobs.count { (name,value) -> gitPathKey(name) in blocked ||
                    value.oid in cached || "reject:"+value.oid in cached }
                store.transaction {
                    guard()
                    if (!resuming) store.stage(tree)
                    store.put("progress","$done / ${tree.blobs.size}")
                }
                throw GitFailure(GitIssue.PARTIAL)
            }
            reads++
            try {
                val raw = api.blob(repo,file.oid)
                if ('\u0000' in raw) throw java.nio.charset.CharacterCodingException()
                store.transaction { guard(); store.cache(raw,file.oid) }
                cached+=file.oid
            } catch (_: java.nio.charset.CharacterCodingException) {
                // Invalid content cannot occupy the first download page forever.
                store.transaction { guard(); store.put(rejected,"1") }
                cached+=rejected
            }
        }
        val docs = ArrayList<GitDoc>(tree.blobs.size)
        for ((path,file) in tree.blobs) {
            val key=gitPathKey(path)
            val rejected="reject:"+file.oid
            if (key in blocked || rejected in cached) { blocked+=key; continue }
            try {
                val doc = GitDoc(path,store.text(file.oid))
                doc.stableId
                docs += doc
            } catch (_: GitFormatError) {
                store.transaction { guard(); store.put(rejected,"1") }
                cached+=rejected
                blocked+=key
            }
        }
        return GitIndex(docs,blocked,tree.skipped,tree.directories,tree.nonNotes,tree.missingRoot)
    }

    private fun deliver(batch: GitBatch): String {
        // Up to the POST boundary nothing could have been sent. A stale branch here is safe to replan.
        try {
            guard()
            gitRequire(api.verify(repo)==batch.parent,GitIssue.HEAD)
            guard()
        } catch (failure: Exception) {
            store.transaction { store.releaseBatch(batch.id) }
            throw failure
        }
        val sha = try { api.publish(repo,batch) } catch (failure: Exception) {
            val error = failure.gitFailure()
            if (error.issue in setOf(GitIssue.HEAD,GitIssue.THROTTLE,GitIssue.LOGIN,GitIssue.PERMISSION)) {
                store.transaction { store.releaseBatch(batch.id) }
                throw error
            }
            throw GitFailure(GitIssue.UNCERTAIN)
        }
        store.transaction {
            guard()
            check(store.get("batch")==batch.id)
            store.put("receipt",sha)
        }
        val head = api.verify(repo)
        guard()
        val verified = api.checkReceipt(repo,batch.copy(receipt=sha),head) ?: throw GitFailure(GitIssue.UNCERTAIN)
        store.acknowledge(epoch,batch,verified)
        if (head!=verified) throw GitFailure(GitIssue.HEAD)
        return verified
    }
}
