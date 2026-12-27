package com.weepwood.yuquecapture

import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64

internal data class GitBatch(
    val id: String, val parent: String, val marker: String?, val changes: List<GitChange>, val receipt: String? = null
) {
    init {
        require(gitUuid.matches(id) && (marker != null || changes.isNotEmpty()))
        oid(parent)
        receipt?.let(::oid)
        require(changes.size <= GitPlanner.MAX_CHANGES)
        require(changes.all { validGitPath(it.path) && (it.doc==null || it.doc.path==it.path) })
        require(changes.distinctBy { gitPathKey(it.path) }.size == changes.size)
    }
    val expected: Map<String,String?> get() = buildMap {
        marker?.let { put(GIT_MARKER,markerFor(it)) }
        for (change in changes) put(change.path,change.doc?.raw)
    }
    val message get() = "Notes-Batch: $id"
}

private const val mutation =
    "mutation SyncNotes(\$input: CreateCommitOnBranchInput!) { createCommitOnBranch(input: \$input) { commit { oid } clientMutationId } }"

/** The caller persists the immutable batch before invoking this method. Unknown POSTs stay pending. */
internal fun GitRepository.publish(repo: GitRepo, batch: GitBatch): String {
    val additions = JSONArray()
    val deletions = JSONArray()
    for ((path,text) in batch.expected) {
        val file = JSONObject().put("path",path)
        if (text==null) deletions.put(file)
        else additions.put(file.put("contents",Base64.getEncoder().encodeToString(gitBytes(text))))
    }
    val title = if (batch.marker!=null) "Notes · 初始化笔记库" else "Notes · 同步 ${batch.changes.size} 篇"
    val input = JSONObject().put("clientMutationId",batch.id)
        .put("branch",JSONObject().put("id",repo.ref)).put("expectedHeadOid",batch.parent)
        .put("message",JSONObject().put("headline",title).put("body",batch.message))
        .put("fileChanges",JSONObject().put("additions",additions).put("deletions",deletions))
    val payload = JSONObject().put("query",mutation).put("variables",JSONObject().put("input",input))
    val response = transport.request("/graphql",payload)
    val obj = response.json()
    val errors = obj.optJSONArray("errors")
    val result = obj.optJSONObject("data")?.optJSONObject("createCommitOnBranch")
    if (errors != null && errors.length() > 0) {
        if (result!=null) throw GitFailure(GitIssue.UNCERTAIN)
        val types = errors.objects().map { it.optString("type") }
        throw when {
            types.isNotEmpty() && types.all { it=="STALE_DATA" } -> GitFailure(GitIssue.HEAD)
            types.isNotEmpty() && types.all { it=="RATE_LIMITED" } -> GitFailure(GitIssue.THROTTLE,response.limitAt)
            types.isNotEmpty() && types.all { it=="FORBIDDEN" || it=="UNAUTHORIZED" || it=="NOT_FOUND" } ->
                GitFailure(GitIssue.PERMISSION)
            else -> GitFailure(GitIssue.UNCERTAIN)
        }
    }
    gitRequire(result!=null && result.optString("clientMutationId")==batch.id,GitIssue.UNCERTAIN)
    return oid(checkNotNull(result).getJSONObject("commit").string("oid"))
}

private fun validCommit(item: JSONObject, batch: GitBatch): Boolean {
    val parents = item.getJSONArray("parents")
    if (parents.length()!=1 || parents.getJSONObject(0).string("sha")!=batch.parent) return false
    if (!item.getJSONObject("commit").string("message").lines().contains(batch.message)) return false
    val expected = batch.expected
    val actual = item.getJSONArray("files").objects()
    if (actual.size != expected.size || actual.map { it.string("filename") }.toSet()!=expected.keys) return false
    return actual.all { file ->
        val raw = expected[file.string("filename")]
        if (raw==null) file.string("status")=="removed"
        else file.string("status") in setOf("added","modified") && file.string("sha")==digestGitBlob(gitBytes(raw))
    }
}

internal data class GitVersion(val commit: String,val date: String,val path: String)

/** A match must have the expected parent, footprint, exact content and reachable history. */
internal fun GitRepository.checkReceipt(repo: GitRepo, batch: GitBatch, tip: String): String? {
    if (tip == batch.parent) return null
    descendant(repo,batch.parent,tip)
    fun matches(candidate: String): Boolean {
        val commit = get("${repo.path}/commits/${oid(candidate)}")
        return commit.string("sha")==candidate && validCommit(commit,batch)
    }
    val known = batch.receipt
    if (known!=null) {
        descendant(repo,known,tip)
        return known.takeIf { matches(it) }
    }
    // With no reply, even a later edit to the same path is safe: identify the exact ancestor.
    for (page in 1..5) {
        val commits = listCommits(repo,tip,page,null)
        for (entry in commits) {
            if (entry.string("sha")==batch.parent) return null
            if (entry.getJSONObject("commit").string("message").lines().contains(batch.message) &&
                matches(entry.string("sha"))) return entry.string("sha")
        }
        if (commits.size < 50) break
    }
    return null
}

internal fun GitRepository.listCommits(repo: GitRepo, tip: String, page: Int, path: String?): List<JSONObject> {
    require(page > 0 && (path==null || validGitPath(path)))
    val filter = if (path!=null) "&path="+gitSegment(path) else ""
    val value = transport.request("${repo.path}/commits?sha=${oid(tip)}&per_page=50&page=$page$filter",null)
        .checked().parsed()
    return (value as? JSONArray)?.objects() ?: throw GitFailure(GitIssue.FORMAT)
}

internal fun GitRepository.versions(repo: GitRepo, tip: String, path: String, page: Int): List<GitVersion> =
    listCommits(repo,tip,page,path).map { item ->
        GitVersion(oid(item.string("sha")),item.getJSONObject("commit").getJSONObject("committer").string("date"),
            path)
    }

internal fun GitRepository.version(repo: GitRepo, version: GitVersion): GitDoc? {
    val tree = tree(repo,version.commit)
    val obj = tree.blobs[version.path] ?: return null
    return GitDoc(version.path,blob(repo,obj.oid)).also { it.stableId }
}
