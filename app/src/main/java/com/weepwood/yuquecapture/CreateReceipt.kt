package com.weepwood.yuquecapture

import org.json.JSONObject
import java.net.URI

/** Only allowlisted response fields and types are recorded; never record values or raw JSON. */
internal object CreateReceipt {
    fun id(value: Any?): Long? = strictRemoteId(value)
    fun slug(value: Any?): String? = (value as? String)?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{1,128}")) }
    fun urlSlug(value: Any?): String? = runCatching {
        val uri=URI(value as? String ?: return null)
        if(uri.scheme!="https" || uri.host !in setOf("www.yuque.com","yuque.com") ||
            uri.userInfo!=null || uri.port !in setOf(-1,443)) return null
        val match=Regex("^/(?:r/note|notes)/([A-Za-z0-9_-]{1,128})/?$").matchEntire(uri.rawPath)
        match?.groupValues?.get(1)
    }.getOrNull()

    private fun type(value: Any?): String = when(value) {
        null -> "-"
        JSONObject.NULL -> "null"
        is JSONObject -> "object"
        is org.json.JSONArray -> "array"
        is Boolean -> if(value) "true" else "false"
        is Number -> "number"
        is String -> "string"
        else -> "other"
    }
    private fun shape(json: JSONObject): String {
        val keys=listOf("success","data","id","note_id","noteId","slug","note_url","note")
        val levels=listOf("" to json,"data." to json.optJSONObject("data"),
            "data.data." to json.optJSONObject("data")?.optJSONObject("data"),
            "data.note." to json.optJSONObject("data")?.optJSONObject("note"),
            "note." to json.optJSONObject("note"))
        return levels.flatMap { (prefix,obj) ->
            if(obj==null) emptyList() else keys.filter { obj.has(it) }.map { prefix+it+":"+type(obj.opt(it)) }
        }.joinToString(",").take(1024).ifBlank { "no_known_fields" }
    }
    fun parse(code: Int,json: JSONObject): UploadResult {
        if(code !in 200..299) return SyncPolicy.classify(code)
        val data=json.optJSONObject("data")
        val nested=data?.optJSONObject("data")
        val levels=listOfNotNull(json,data,nested,data?.optJSONObject("note"),json.optJSONObject("note"))
        val ids=levels.flatMap { obj -> listOf("id","note_id","noteId").mapNotNull { id(obj.opt(it)) } }.distinct()
        val slugs=levels.flatMap { obj -> listOfNotNull(slug(obj.opt("slug")),urlSlug(obj.opt("note_url"))) }.distinct()
        val info=shape(json)
        if(levels.any { it.has("success") && it.opt("success") != true })
            return UploadResult(UploadState.UNCERTAIN,httpCode=code,diagnostic=UploadDiagnostic.EXPLICIT_FAILURE,responseShape=info)
        val invalidId = levels.any { part ->
            listOf("id","note_id","noteId").any { key -> !part.isNull(key) && id(part.opt(key)) == null }
        }
        // Conflicting identities never qualify, even if one is at the documented path.
        if(ids.size>1 || slugs.size>1 || (invalidId && (ids.isNotEmpty() || slugs.isNotEmpty())))
            return UploadResult(UploadState.UNCERTAIN,httpCode=code,diagnostic=UploadDiagnostic.CONFLICTING_RECEIPT,responseShape=info)
        val receipt=ids.singleOrNull()
        val receiptSlug=slugs.singleOrNull()
        if(json.opt("success")==true && receipt!=null && receipt==id(data?.opt("id")))
            return UploadResult(UploadState.SENT,receipt,responseShape=info)
        val reason=if(receipt==null) UploadDiagnostic.MISSING_ID else UploadDiagnostic.MISSING_SUCCESS
        return UploadResult(UploadState.UNCERTAIN,httpCode=code,diagnostic=reason,receiptId=receipt,
            receiptSlug=receiptSlug,responseShape=info)
    }
}

/** The slug must come from the creation receipt, never from similar text or a guessed URL. */
internal object ReceiptLookup {
    fun resolve(slug: String, page: (Int) -> Pair<List<Pair<Long,String>>,Boolean>, maxPages: Int=3): Long? {
        if(CreateReceipt.slug(slug)==null) return null
        val matches=linkedSetOf<Long>()
        for(index in 1..maxPages) {
            val (items,more)=page(index)
            items.filter { it.first>0 && it.second==slug }.forEach { matches.add(it.first) }
            if(matches.size>1) return null
            if(!more) return matches.singleOrNull()
            // A slug is a server-issued note identity. Verify it on the detail endpoint next.
            if(matches.isNotEmpty()) return matches.single()
        }
        return null
    }
}
