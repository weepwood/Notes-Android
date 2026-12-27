package com.weepwood.yuquecapture

import org.json.JSONObject
import java.util.Base64
import java.security.MessageDigest

internal data class GitOwner(val id: Long,val login: String)
internal data class GitRepo(
    val owner: GitOwner, val repository: Long, val node: String, val name: String,
    val branch: String, val ref: String, val installation: Long
) {
    val fullName get() = "${owner.login}/$name"
    val path get() = "/repos/$fullName"
    val url get() = "https://github.com/$fullName"
    init {
        require(validRepoName(name) && validLogin(owner.login) && validBranch(branch) && repository>0 && owner.id>0 &&
            ref.isNotBlank() && node.isNotBlank() && installation>=0L)
    }
    fun encode() = JSONObject().put("username",owner.login).put("owner",owner.id)
        .put("repo",repository).put("name",name).put("branch",branch)
        .put("ref",ref).put("node",node).put("installation",installation).toString()
    companion object {
        fun decode(raw: String) = JSONObject(raw).run {
            GitRepo(GitOwner(positive("owner"),string("username")),positive("repo"),string("node"),
                string("name"),string("branch"),string("ref"),getLong("installation"))
        }
    }
}
internal fun validRepoName(value: String) = value.matches(Regex("[A-Za-z0-9_.-]{1,100}")) && value !in setOf(".","..")
internal fun validLogin(value: String) = value.matches(Regex("[A-Za-z0-9-]{1,39}"))
internal fun validBranch(value: String) = value.isNotEmpty() && value.length <= 240 &&
    value.split("/").all { safeSegment(it) && !it.contains("..") && !it.endsWith(".lock") }
internal fun branchSegments(branch: String) = branch.split("/").joinToString("/",transform=::gitSegment)
internal data class GitBranch(val node: String,val head: String)
internal data class GitBlob(val oid: String, val size: Int)
internal data class GitTree(
    val head: String, val marker: String?, val blobs: Map<String,GitBlob>,
    val blocked: Set<String>, val skipped: Int,
    val directories: Set<String>, val nonNotes: Set<String>, val extraRootItems: Int = 0,
    val missingRoot: Boolean = false
)
internal data class GitPreview(val repo: GitRepo, val tree: GitTree)

internal fun markerFor(id: String): String {
    require(gitUuid.matches(id))
    return """{"formatVersion":1,"vaultId":"$id","root":"notes/"}""" + "\n"
}

internal fun digestGitBlob(data: ByteArray): String {
    // Git object identifier, distinct from authentication or password storage.
    val sha = MessageDigest.getInstance("SHA-1")
    sha.update(gitBytes("blob ${data.size}\u0000"))
    return sha.digest(data).joinToString("") { (it.toInt() and 255).toString(16).padStart(2,'0') }
}

internal class GitRepository(val transport: GitTransport) {
    fun get(path: String) = transport.request(path,null).json()
    fun owner(): GitOwner = get("/user").run {
        val login = string("login")
        gitRequire(validLogin(login) && string("type") == "User",GitIssue.PRIVATE)
        GitOwner(positive("id"),login)
    }
    private fun paginate(path: String, field: String): List<JSONObject> {
        val all = mutableListOf<JSONObject>()
        for (page in 1..100) {
            val response = get("$path?per_page=100&page=$page")
            val items = response.getJSONArray(field).objects()
            all += items
            if (items.size < 100) {
                gitRequire(all.size == response.getInt("total_count"),GitIssue.CONSENT)
                return all
            }
        }
        throw GitFailure(GitIssue.SIZE)
    }

    /** Only the authenticated user's own selected repository, never all repos or an organization. */
    private data class Selection(val installation: Long,val name: String,val repository: Long)
    private fun selected(owner: GitOwner): Selection {
        val installs = paginate("/user/installations","installations").filter {
            it.getJSONObject("account").positive("id") == owner.id
        }
        val install = installs.singleOrNull() ?: throw GitFailure(GitIssue.CONSENT)
        gitRequire(install.isNull("suspended_at") &&
            install.string("repository_selection") == "selected" &&
            install.getJSONObject("permissions").optString("contents") == "write",GitIssue.CONSENT)
        val id = install.positive("id")
        val repo = paginate("/user/installations/$id/repositories","repositories")
            .singleOrNull() ?: throw GitFailure(GitIssue.CONSENT)
        gitRequire(repo.get("private") == true && repo.getJSONObject("owner").positive("id")==owner.id,
            GitIssue.PRIVATE)
        return Selection(id,repo.string("name").also { gitRequire(validRepoName(it)) },repo.positive("id"))
    }

    private fun metadata(owner: GitOwner, name: String): JSONObject {
        gitRequire(validRepoName(name) && validLogin(owner.login),GitIssue.PRIVATE)
        val repo = get("/repos/${owner.login}/$name")
        gitRequire(repo.get("private") == true && repo.string("visibility") == "private" &&
            repo.get("archived") == false && repo.get("disabled") == false && repo.get("fork") == false &&
            repo.getJSONObject("owner").positive("id") == owner.id &&
            repo.getJSONObject("owner").string("type") == "User" &&
            repo.string("full_name").equals("${owner.login}/$name",true) &&
            validRepoName(repo.string("name")),GitIssue.PRIVATE)
        gitRequire(repo.optJSONObject("permissions")?.optBoolean("push",true) != false,GitIssue.PERMISSION)
        return repo
    }

    fun preview(personalRepo: String? = null): GitPreview {
        val owner = owner()
        val selection = if (personalRepo == null) selected(owner) else null
        val info = metadata(owner,selection?.name ?: checkNotNull(personalRepo))
        if (selection!=null) gitRequire(info.positive("id")==selection.repository,GitIssue.CHANGED)
        val branch = info.string("default_branch")
        gitRequire(validBranch(branch))
        val slug = info.string("name")
        val ref = try { branch("/repos/${owner.login}/$slug",branch) } catch (failure: GitFailure) {
            if (failure.issue==GitIssue.PERMISSION) throw GitFailure(GitIssue.BRANCH)
            throw failure
        }
        val repo = GitRepo(owner,info.positive("id"),info.string("node_id"),slug,branch,ref.node,selection?.installation ?: 0L)
        return GitPreview(repo,tree(repo,ref.head))
    }

    private fun branch(path: String, name: String): GitBranch {
        val ref = get("$path/git/ref/heads/${branchSegments(name)}")
        val obj = ref.getJSONObject("object")
        gitRequire(ref.string("ref") == "refs/heads/$name" && obj.string("type")=="commit",GitIssue.CHANGED)
        return GitBranch(ref.string("node_id"),oid(obj.string("sha")))
    }

    fun verify(repo: GitRepo): String {
        gitRequire(owner() == repo.owner,GitIssue.CHANGED)
        if (repo.installation != 0L) gitRequire(selected(repo.owner)==Selection(repo.installation,repo.name,repo.repository),GitIssue.CHANGED)
        val meta = metadata(repo.owner,repo.name)
        gitRequire(meta.positive("id")==repo.repository && meta.string("node_id")==repo.node &&
            meta.string("default_branch")==repo.branch,GitIssue.CHANGED)
        val ref = branch(repo.path,repo.branch)
        gitRequire(ref.node==repo.ref,GitIssue.CHANGED)
        return ref.head
    }

    fun descendant(repo: GitRepo, ancestor: String, tip: String) {
        if (tip == ancestor) return
        val compare = get("${repo.path}/compare/${oid(ancestor)}...${oid(tip)}?per_page=1")
        gitRequire(compare.string("status")=="ahead" &&
            compare.getJSONObject("merge_base_commit").string("sha")==ancestor,GitIssue.HISTORY)
    }

    fun blob(repo: GitRepo, sha: String): String {
        val data = get("${repo.path}/git/blobs/${oid(sha)}")
        gitRequire(data.string("sha")==sha && data.string("encoding")=="base64")
        val bytes = Base64.getDecoder().decode(data.getString("content").replace("\n","").replace("\r",""))
        gitRequire(bytes.size == data.getInt("size") && bytes.size <= GIT_FILE_LIMIT,GitIssue.SIZE)
        gitRequire(digestGitBlob(bytes)==sha)
        return bytes.decodeToString(throwOnInvalidSequence = true)
    }

    fun commitTree(repo: GitRepo, head: String): String {
        val commit = get("${repo.path}/git/commits/${oid(head)}")
        gitRequire(commit.string("sha")==head)
        return oid(commit.getJSONObject("tree").string("sha"))
    }

    private fun items(repo: GitRepo, sha: String, recursive: Boolean): List<JSONObject>? {
        val suffix = if (recursive) "?recursive=1" else ""
        val reply = get("${repo.path}/git/trees/${oid(sha)}$suffix")
        gitRequire(reply.string("sha")==sha)
        if (reply.get("truncated") != false) {
            gitRequire(recursive,GitIssue.SIZE)
            return null
        }
        return reply.getJSONArray("tree").objects()
    }

    fun tree(repo: GitRepo, head: String): GitTree {
        val root = checkNotNull(items(repo,commitTree(repo,head),false))
        val directories = hashSetOf<String>()
        val nonNotes = hashSetOf<String>()
        val taken = hashSetOf<String>()
        val blocked = mutableSetOf<String>()
        val files = linkedMapOf<String,GitBlob>()
        var skipped = 0
        var nodes = 0
        fun collect(tree: String, prefix: String, depth: Int) {
            gitRequire(depth < 32, GitIssue.SIZE)
            val all = items(repo,tree,true)
            for (entry in all ?: checkNotNull(items(repo,tree,false))) {
                gitRequire(++nodes <= 30000,GitIssue.SIZE)
                val path = prefix + entry.string("path")
                if (entry.string("type")=="tree") {
                    directories += gitPathKey(path)
                    if (all==null) collect(entry.string("sha"),"$path/",depth+1)
                    continue
                }
                if (!path.endsWith(".md",true)) { nonNotes += gitPathKey(path); skipped++; continue }
                val key = gitPathKey(path)
                if (!taken.add(key)) blocked += key
                if (!validGitPath(path) || entry.string("type")!="blob" || entry.string("mode")!="100644" ||
                    entry.optLong("size",-1L) !in 0L..GIT_FILE_LIMIT.toLong()) {
                    blocked += key
                    continue
                }
                files[path] = GitBlob(oid(entry.string("sha")),entry.getInt("size"))
                gitRequire(files.size<=GIT_INDEX_LIMIT,GitIssue.SIZE)
            }
        }
        // The only owned metadata is .notes/vault.json. A missing/replaced marker never
        // counts as a new library for an already initialized device.
        val reserved = root.filter { it.string("path").lowercase() in setOf("notes",".notes") }
        gitRequire(reserved.all { it.string("path") in setOf("notes",".notes") && it.string("type")=="tree" } &&
            reserved.map { it.string("path") }.distinct().size==reserved.size)
        val config = reserved.firstOrNull { it.string("path")==".notes" }
        val marker = if (config==null) null else {
            val contents = checkNotNull(items(repo,config.string("sha"),false))
            val meta = contents.singleOrNull { it.string("path").equals("vault.json",true) }
                ?: throw GitFailure(GitIssue.FORMAT)
            gitRequire(meta.string("path")=="vault.json" && meta.string("mode")=="100644" &&
                meta.getInt("size") in 1..4096)
            val raw = blob(repo,meta.string("sha"))
            val id = GitResponse(200,raw).json().string("vaultId")
            gitRequire(gitUuid.matches(id) && raw==markerFor(id))
            id
        }
        val notes=reserved.firstOrNull { it.string("path")=="notes" }
        notes?.let { collect(it.string("sha"),GIT_ROOT,0) }
        val extra = root.count { it.string("path") !in setOf("notes",".notes") &&
            !it.string("path").equals("README.md",true) }
        return GitTree(head,marker,files,blocked,skipped,directories,nonNotes,extra,missingRoot=notes==null)
    }
}
