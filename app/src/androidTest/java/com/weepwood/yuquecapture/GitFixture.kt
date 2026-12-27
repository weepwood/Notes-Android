package com.weepwood.yuquecapture

import android.content.Context
import java.util.Base64
import org.json.JSONObject
import org.json.JSONArray

internal fun obj(vararg kv: Pair<String,Any>) = JSONObject().apply { kv.forEach { put(it.first,it.second) } }
internal fun gitHash(v: String) = digestGitBlob(gitBytes(v))

/** In-memory, immutable Git snapshots for exercising the Android SQLite and protocol layers together. */
internal class FixtureGit : GitTransport {
    val root = "/repos/synthetic/notes-vault"
    val api = GitRepository(this)
    var private = true
    var owner = 17L
    var accessAll = false
    var archives = false
    var loseResponse = false
    var refuse = false
    var breakReads = false
    var movedHistory = false
    var truncated = false
    var onPublish: (() -> Unit)? = null
    var beforeReply: (() -> Unit)? = null
    var writes = 0
    var reads = 0
    var treeReads = 0
    var blobReads = 0
    val snapshots = linkedMapOf<String,Map<String,String>>()
    val commits = linkedMapOf<String,JSONObject>()
    val blobs = mutableMapOf<String,String>()
    val trees = mutableMapOf<String,Map<String,String>>()
    val head get() = snapshots.keys.last()
    val files get() = snapshots.getValue(head)
    init { advance(mapOf("README.md" to "fixture")) }

    fun advance(changes: Map<String,String?>,message: String="desktop"): String {
        val prior = snapshots.keys.lastOrNull()
        val files = snapshots[prior].orEmpty().toMutableMap()
        val all = JSONArray()
        changes.forEach { (path,raw) ->
            val status = if (raw==null) "removed" else if (path in files) "modified" else "added"
            if (raw==null) files.remove(path) else {
                blobs[gitHash(raw)]=raw
                files[path]=raw
            }
            all.put(obj("filename" to path,"status" to status,"sha" to gitHash(raw.orEmpty())))
        }
        val tip = gitHash("commit-${snapshots.size}-$message")
        snapshots[tip]=files
        val parents = JSONArray()
        if (prior!=null) parents.put(obj("sha" to prior))
        commits[tip]=obj("sha" to tip,"parents" to parents,"files" to all,
            "commit" to obj("message" to message,"committer" to obj("date" to "2026-12-27T09:00:00Z")))
        return tip
    }
    private fun index(files: Map<String,String>): String {
        val sha = gitHash(files.toString())
        trees[sha] = files
        return sha
    }
    private fun tree(id: String, recursive: Boolean): JSONObject {
        val data = trees.getValue(id)
        val rows = JSONArray()
        val sub = mutableSetOf<String>()
        for ((path,raw) in data) {
            if (!recursive && '/' in path) {
                val name = path.substringBefore('/')
                if (sub.add(name)) {
                    val slice = data.filterKeys { it.startsWith("$name/") }.mapKeys { it.key.removePrefix("$name/") }
                    rows.put(obj("type" to "tree","mode" to "040000","path" to name,"sha" to index(slice)))
                }
            } else rows.put(obj("type" to "blob","path" to path,"sha" to gitHash(raw),
                "size" to gitBytes(raw).size,"mode" to "100644"))
        }
        return obj("sha" to id,"tree" to rows,"truncated" to (truncated && recursive))
    }
    private fun send(data: Any) = GitResponse(200,data.toString())
    private fun publish(post: JSONObject): GitResponse {
        writes++
        val input = post.getJSONObject("variables").getJSONObject("input")
        onPublish?.invoke()
        if (refuse || head != input.string("expectedHeadOid")) return send(
            obj("errors" to JSONArray().put(obj("type" to "STALE_DATA"))))
        val changes = mutableMapOf<String,String?>()
        val files = input.getJSONObject("fileChanges")
        for (add in files.getJSONArray("additions").objects()) {
            changes[add.string("path")] = Base64.getDecoder().decode(add.string("contents")).decodeToString()
        }
        for (remove in files.getJSONArray("deletions").objects()) changes[remove.string("path")] = null
        check(changes.keys.all { it==GIT_MARKER || validGitPath(it) })
        val sha = advance(changes,input.getJSONObject("message").string("body"))
        beforeReply?.invoke()
        if (loseResponse) throw java.io.IOException()
        return send(obj("data" to obj("createCommitOnBranch" to obj("commit" to obj("oid" to sha),
            "clientMutationId" to input.string("clientMutationId")))))
    }
    override fun request(path: String, post: JSONObject?): GitResponse {
        if (post==null) reads++
        if ("/git/trees/" in path) treeReads++
        if ("/git/blobs/" in path) blobReads++
        val clean = path.substringBefore('?')
        val id = clean.substringAfterLast('/')
        val me = obj("type" to "User","login" to "synthetic","id" to owner)
        val repo = obj("private" to private,"visibility" to if(private)"private" else "public",
            "disabled" to false,"archived" to archives,"fork" to false,"owner" to me,
            "name" to "notes-vault","id" to 123L,"node_id" to "repo","full_name" to "synthetic/notes-vault",
            "default_branch" to "main")
        return when {
            path=="/graphql" -> publish(checkNotNull(post))
            clean=="/user" -> send(me)
            clean=="/user/installations" -> send(obj("total_count" to 1,"installations" to JSONArray().put(
                obj("id" to 23,"account" to me,"permissions" to obj("contents" to "write"),
                    "repository_selection" to if (accessAll) "all" else "selected"))))
            clean=="/user/installations/23/repositories" -> send(obj("total_count" to 1,
                "repositories" to JSONArray().put(repo)))
            clean==root -> send(repo)
            clean=="$root/git/ref/heads/main" -> send(obj("ref" to "refs/heads/main","node_id" to "ref",
                "object" to obj("type" to "commit","sha" to head)))
            clean.startsWith("$root/git/commits/") -> send(obj("sha" to id,
                "tree" to obj("sha" to index(snapshots.getValue(id)))))
            clean.startsWith("$root/git/trees/") -> send(tree(id,path.contains("recursive")))
            clean.startsWith("$root/git/blobs/") -> if (breakReads) GitResponse(503,"") else {
                val bytes = gitBytes(blobs.getValue(id))
                send(obj("sha" to id,"size" to bytes.size,"encoding" to "base64",
                    "content" to Base64.getEncoder().encodeToString(bytes)))
            }
            clean.startsWith("$root/compare/") -> send(obj("status" to if(movedHistory)"diverged" else "ahead",
                "merge_base_commit" to obj("sha" to id.substringBefore("..."))))
            clean.startsWith("$root/commits/") -> send(commits.getValue(id))
            clean=="$root/commits" -> send(JSONArray(commits.values.reversed()))
            else -> error("unrecognized fixture endpoint")
        }
    }
}

internal fun withGitLibrary(ctx: Context, cloud: FixtureGit, test: (GitStore)->Unit) {
    val id = newGitId()
    try {
        GitStore(ctx,id).use { s ->
            s.install(cloud.api.preview("notes-vault"),GitGrant.personal(newGitId()))
            test(s)
        }
    } finally {
        GitKeys.forget(id)
        ctx.deleteDatabase("markdown-$id.db")
    }
}
internal fun GitStore.step(cloud: FixtureGit, maxDownloads: Int = 48) =
    GitSync(this,cloud.api,checkNotNull(get("epoch")),maxDownloads=maxDownloads).run()
internal fun GitStore.newTest(body: String): String =
    finishDraft(GitDraft(newGitId(),null,0,body,1).also { saveDraft(it) })
internal fun GitStore.editTest(note: GitNote,body: String) =
    finishDraft(GitDraft(newGitId(),note.key,note.revision,body,1).also { saveDraft(it) })
internal fun assertIssue(kind: GitIssue, fn: ()->Unit) {
    val e = runCatching(fn).exceptionOrNull()
    check(e is GitFailure && e.issue==kind)
}
