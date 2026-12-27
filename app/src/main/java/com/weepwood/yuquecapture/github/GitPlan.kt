package com.weepwood.yuquecapture

/** A row id stays local. Markdown IDs follow files through moves on other devices. */
internal data class GitNote(
    val key: String, val doc: GitDoc, val base: GitDoc?, val revision: Long,
    val updated: Long, val deleted: Boolean = false, val hidden: Boolean = false,
    val conflict: GitConflict? = null
) {
    val target get() = doc.takeUnless { deleted }
    val pending get() = target != base
    val gone get() = deleted && base == null && conflict == null
    fun changed(now: Long) = copy(revision = revision+1, updated = now)
    fun confirmed(sent: GitChange, now: Long): GitNote {
        val next = copy(base=sent.doc, conflict=null)
        return if (revision == sent.revision) next.copy(updated=now) else next
    }
}
internal enum class Clash(val label: String) {
    EDIT("两端均有改动"), DELETE("删除与修改并发"), MISSING("请确认远端删除"),
    IDENTITY("文件身份或路径变化"), BLOCKED("编号重复、文件过大或格式不受支持")
}
internal data class GitConflict(val kind: Clash, val remote: GitDoc?)
internal data class GitChange(val key: String, val revision: Long, val path: String, val doc: GitDoc?)
internal data class GitPlan(val updated: List<GitNote>, val writes: List<GitChange>, val remaining: Boolean,
                            val quarantined: Int)
internal data class GitIndex(
    val files: List<GitDoc>, val blocked: Set<String> = emptySet(),
    val skipped: Int = 0, val directories: Set<String> = emptySet(), val nonNotes: Set<String> = emptySet(),
    val missingRoot: Boolean = false
)

/**
 * Deterministic three-way comparison. Inputs represent one complete immutable remote tree and one
 * consistent local read transaction. The caller persists both the result and any send snapshot
 * transactionally. Never infer deletion from a partial listing.
 */
internal object GitPlanner {
    const val MAX_CHANGES = 20
    const val MAX_BYTES = 512 * 1024

    fun compare(rows: List<GitNote>, index: GitIndex, now: Long): GitPlan {
        val files = index.files
        val changes = mutableListOf<GitNote>()
        val writes = mutableListOf<GitChange>()
        val reserved = index.blocked.mapTo(hashSetOf(), ::gitPathKey)
        val paths = files.groupBy { gitPathKey(it.path) }
        val ids = files.filter { it.stableId != null }.groupBy { it.stableId }
        fun obstructed(key: String): Boolean {
            if (key in index.directories || key in reserved) return true
            // A Markdown path must not replace a directory or descend through a blob/symlink.
            var parent = key.substringBeforeLast('/',"")
            while (parent.isNotEmpty()) {
                if (parent in index.nonNotes || parent in paths || parent in reserved) return true
                parent = parent.substringBeforeLast('/',"")
            }
            return false
        }
        fun unsafe(doc: GitDoc) = ids[doc.stableId].orEmpty().size > 1 ||
            paths.getValue(gitPathKey(doc.path)).size > 1 || obstructed(gitPathKey(doc.path))
        val seen = mutableSetOf<String>()
        val active = rows.filterNot { it.gone }
        val localIds = active.mapNotNull { it.doc.stableId }.groupingBy { it }.eachCount()
        val localPaths = active.groupingBy { gitPathKey(it.doc.path) }.eachCount()
        val missing = active.count { row ->
            val base = row.base ?: return@count false
            base.stableId !in ids && gitPathKey(base.path) !in paths
        }
        val quarantined = files.count(::unsafe)
        val uncertainDeletes = index.missingRoot || missing >= 3 || reserved.isNotEmpty() || quarantined > 0
        var bytes = 0
        var remaining = false

        for (row in active) {
            val base = row.base
            val old = base ?: row.doc
            val key = gitPathKey(old.path)
            val atPath = paths[key].orEmpty()
            val byId = ids[old.stableId].orEmpty()
            val matched = byId.singleOrNull() ?: atPath.singleOrNull()
            // A remote move may reuse a second row's former path. Only its ID owner can adopt it.
            val claimed = matched?.stableId?.let { it != row.doc.stableId && it in localIds } == true
            if (matched != null) seen += matched.path
            fun block(kind: Clash, other: GitDoc? = matched) = row.copy(conflict=GitConflict(kind,other))
            val ambiguous = byId.size > 1 || atPath.size > 1 || obstructed(key) ||
                (matched != null && unsafe(matched)) || (localIds[row.doc.stableId] ?: 0) > 1 ||
                (byId.isEmpty() && (localPaths[gitPathKey(row.doc.path)] ?: 0) > 1 && !claimed)
            val candidate = when {
                ambiguous -> block(Clash.BLOCKED)
                claimed -> block(Clash.IDENTITY,null)
                row.doc.stableId != null && matched?.stableId != null && row.doc.stableId != matched.stableId ->
                    block(Clash.IDENTITY)
                matched != null && old.stableId != null && matched.stableId != old.stableId ->
                    block(Clash.IDENTITY)
                row.target == matched -> row.copy(base=matched, conflict=null)
                base == null && matched != null -> block(Clash.IDENTITY)
                row.conflict?.kind == Clash.BLOCKED && matched == null && base == null ->
                    row.copy(conflict=null)
                base == matched -> row.copy(conflict=null)
                matched == null && row.deleted -> row.copy(base=null, conflict=null)
                matched == null && row.pending -> block(Clash.DELETE)
                matched == null && (uncertainDeletes || old.stableId == null) -> block(Clash.MISSING)
                matched == null -> row.copy(base=null, deleted=true, conflict=null)
                !row.pending -> row.copy(base=matched, doc=matched, conflict=null)
                row.deleted -> block(Clash.DELETE)
                base != null && old.stableId != null && base.raw == matched.raw &&
                    row.doc.path == base.path && gitPathKey(matched.path) !in localPaths ->
                    row.copy(base=matched, doc=row.doc.copy(path=matched.path), conflict=null)
                else -> block(Clash.EDIT)
            }
            // A collision involving a second local path must not produce two writes for the same file.
            val next = if (candidate != row) candidate.changed(now) else candidate
            if (next != row) changes += next
            if (next.pending && next.conflict == null && (next.deleted || next.doc.size <= GIT_FILE_LIMIT)) {
                val size = next.target?.size ?: 0
                if (writes.size >= MAX_CHANGES || (writes.isNotEmpty() && bytes+size > MAX_BYTES)) {
                    remaining = true
                } else {
                    writes += GitChange(next.key,next.revision,next.doc.path,next.target)
                    bytes += size
                }
            }
        }
        for (doc in files) {
            // Importing duplicate IDs would leave two permanently ambiguous local rows even
            // after the user removes the extra file in Git. Reconsider them on the next tree.
            if (doc.path in seen || unsafe(doc)) continue
            changes += GitNote(newGitId(),doc,doc,1,now)
        }
        check(writes.distinctBy { gitPathKey(it.path) }.size == writes.size)
        return GitPlan(changes,writes,remaining,quarantined)
    }
}
