package com.weepwood.yuquecapture

import java.security.MessageDigest
import java.util.Base64
import org.json.JSONArray

/**
 * Persist immutable, validated directory entries when work spans multiple WorkManager runs.
 * The staging area never substitutes for a new account / branch check. If any chunk is absent
 * or modified, reload from GitHub. A partial list must never drive a deletion.
 */
internal fun GitStore.discardScan() {
    check(db.inTransaction())
    db.delete("meta","k GLOB 'scan:*'",null)
}

private class ScanDigest(head: String, vault: String) {
    private val hash=MessageDigest.getInstance("SHA-256").apply { update(gitBytes("v1:$head:$vault\n")) }
    fun add(chunk: String) {
        hash.update(gitBytes(chunk))
        hash.update(10.toByte())
    }
    fun finish(): String = Base64.getEncoder().encodeToString(hash.digest())
}

internal fun GitStore.stage(tree: GitTree) {
    check(db.inTransaction())
    check(!tree.missingRoot) // Only a populated notes/ tree can require a continuation.
    val vault=checkNotNull(tree.marker)
    val digest=ScanDigest(tree.head,vault)
    discardScan()
    var chunk=JSONArray()
    var n=0
    fun flush() {
        if (chunk.length()==0) return
        val value=chunk.toString()
        digest.add(value)
        put("scan:part:${n++}",value)
        chunk=JSONArray()
    }
    fun entry(kind: Int, path: String, file: GitBlob?=null) {
        val item=JSONArray().put(kind).put(path)
        if (file!=null) item.put(file.oid).put(file.size)
        chunk.put(item)
        if (chunk.length()>=96) flush()
    }
    tree.blobs.forEach { (path,blob) -> entry(0,path,blob) }
    tree.blocked.forEach { entry(1,it) }
    tree.directories.forEach { entry(2,it) }
    tree.nonNotes.forEach { entry(3,it) }
    flush()
    digest.add(tree.skipped.toString())
    put("scan:head",tree.head)
    put("scan:count",n.toString())
    put("scan:skipped",tree.skipped.toString())
    put("scan:proof",digest.finish())
}

internal fun GitStore.staged(head: String,vault: String): GitTree? {
    if (get("scan:head")!=head) return null
    return try {
        val digest=ScanDigest(head,vault)
        val size=checkNotNull(get("scan:count")).toInt()
        check(size in 1..650)
        val files=linkedMapOf<String,GitBlob>()
        val blocked=hashSetOf<String>()
        val directories=hashSetOf<String>()
        val nonNotes=hashSetOf<String>()
        for (i in 0 until size) {
            val value=get("scan:part:$i") ?: return null
            digest.add(value)
            val chunk=JSONArray(value)
            for (j in 0 until chunk.length()) {
                val item=chunk.getJSONArray(j)
                val path=item.getString(1)
                when (item.getInt(0)) {
                    0 -> files[path]=GitBlob(item.getString(2),item.getInt(3))
                    1 -> blocked+=path
                    2 -> directories+=path
                    3 -> nonNotes+=path
                    else -> return null
                }
            }
        }
        val skipped=checkNotNull(get("scan:skipped"))
        digest.add(skipped)
        if (get("scan:proof")!=digest.finish()) null
        else GitTree(head,vault,files,blocked,skipped.toInt(),directories,nonNotes)
    } catch (_: Exception) { null }
}
