package com.weepwood.yuquecapture

import org.json.JSONObject
import java.net.URL
import javax.net.ssl.HttpsURLConnection

data class CloudPage(val notes: List<CloudNote>,val more: Boolean,val deletedIds: Set<Long> = emptySet())
class YuqueApi(private val token: String) {
    // A corrupt or unexpectedly huge response cannot consume unbounded memory.
    private fun readJson(conn: HttpsURLConnection): JSONObject =
        conn.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
            val out = StringBuilder()
            val buffer = CharArray(8192)
            while(true) {
                val count = reader.read(buffer)
                if(count < 0) break
                check(out.length + count <= 4_000_000) { "Notes response too large" }
                out.append(buffer,0,count)
            }
            JSONObject(out.toString())
        }
    private fun connection(path: String, method: String): HttpsURLConnection =
        (URL("https://www.yuque.com/api/v2"+path).openConnection() as HttpsURLConnection).apply {
            requestMethod = method
            instanceFollowRedirects = false
            connectTimeout = 10000; readTimeout = 15000
            setRequestProperty("X-Auth-Token",token)
            setRequestProperty("User-Agent","Notes/0.1")
            setRequestProperty("Accept","application/json")
        }
    fun create(body: String): UploadResult {
        var conn: HttpsURLConnection? = null
        var phase = UploadDiagnostic.TRANSPORT_BEFORE_BODY
        var code: Int? = null
        val started = System.currentTimeMillis()
        val result = try {
            val request = connection("/notes","POST")
            conn = request
            val bytes = JSONObject().put("body",body).toString().toByteArray(Charsets.UTF_8)
            request.doOutput = true
            request.setRequestProperty("Content-Type","application/json; charset=utf-8")
            request.setFixedLengthStreamingMode(bytes.size)
            phase = UploadDiagnostic.TRANSPORT_DURING_BODY
            request.outputStream.use { it.write(bytes) }
            phase = UploadDiagnostic.RESPONSE_LOST
            code = request.responseCode
            if(code in 200..299) {
                val json = try { readJson(request) } catch (_: org.json.JSONException) {
                    return UploadResult(UploadState.UNCERTAIN,httpCode=code,diagnostic=UploadDiagnostic.INVALID_JSON)
                }
                CreateReceipt.parse(code,json)
            } else SyncPolicy.classify(code)
        } catch (_: Exception) {
            UploadResult(UploadState.UNCERTAIN,httpCode=code,diagnostic=phase)
        } finally { conn?.disconnect() }
        // Resolve only identities actually returned by this POST. Never send a second POST.
        if(result.state != UploadState.UNCERTAIN) return result
        return verifyReceipt(result,body,started)
    }

    internal fun verifyReceipt(result: UploadResult,body: String,started: Long): UploadResult {
        if(result.state!=UploadState.UNCERTAIN || (result.receiptId==null && result.receiptSlug==null)) return result
        val receipt = runCatching {
            result.receiptId ?: ReceiptLookup.resolve(checkNotNull(result.receiptSlug),page = { page ->
                val data=listJson(page)
                val identities=buildList {
                    for(field in listOf("notes","pin_notes")) {
                        val arr=data.optJSONArray(field) ?: continue
                        for(i in 0 until arr.length()) {
                            val item=arr.getJSONObject(i)
                            val id=CreateReceipt.id(item.opt("id")) ?: continue
                            val slug=CreateReceipt.slug(item.opt("slug")) ?: continue
                            add(id to slug)
                        }
                    }
                }
                identities to data.getBoolean("has_more")
            })
        }.getOrNull()
        val verified=receipt!=null && runCatching {
            val item=detailJson(receipt)
            val note=parseNote(item)
            val content=item.optJSONObject("content")
            val source=content?.opt("source") as? String
            val slugMatches=result.receiptSlug==null || CreateReceipt.slug(item.opt("slug"))==result.receiptSlug
            // For a server-issued slug, the exact GET identity is the correlation evidence.
            // For an undocumented numeric-only receipt, require exact source and time as before.
            val bodyMatches=source==body || (result.receiptSlug!=null &&
                content?.optString("format") in setOf("lake","html") &&
                note.body.replace("\r\n","\n").trim()==body.replace("\r\n","\n").trim())
            note.id==receipt && slugMatches && bodyMatches &&
                note.created>0 && kotlin.math.abs(note.created-started)<=5*60_000L
        }.getOrDefault(false)
        return if(verified) UploadResult(UploadState.SENT,receipt,responseShape=result.responseShape) else
            result.copy(diagnostic=UploadDiagnostic.RECEIPT_NOT_VERIFIED,receiptId=receipt)
    }

    private fun listJson(page: Int): JSONObject {
        val conn=connection("/notes?page=$page&limit=20","GET")
        try {
            check(conn.responseCode==200) { "HTTP ${conn.responseCode}" }
            val data=readJson(conn).getJSONObject("data")
            check(data.optJSONArray("notes")!=null && data.opt("has_more") is Boolean)
            return data
        } finally { conn.disconnect() }
    }

    fun list(page: Int = 1): CloudPage {
        val conn = connection("/notes?page=$page&limit=20","GET")
        try {
            check(conn.responseCode == 200) { "HTTP ${conn.responseCode}" }
            val data = readJson(conn).getJSONObject("data")
            // A malformed success response must never be mistaken for an empty account.
            check(data.optJSONArray("notes") != null && data.opt("has_more") is Boolean) { "Invalid notes response" }
            val deletedIds=linkedSetOf<Long>()
            val notes = buildList {
                for (field in listOf("pin_notes","notes")) {
                    if (field == "pin_notes" && page != 1) continue
                    val arr = data.optJSONArray(field) ?: continue
                    for(i in 0 until arr.length()) {
                        val item = arr.getJSONObject(i)
                        if(isDeleted(item)) { CreateReceipt.id(item.opt("id"))?.let(deletedIds::add); continue }
                        add(parseNote(item))
                    }
                }
            }.distinctBy { it.id }
            return CloudPage(notes.filterNot { it.id in deletedIds },data.optBoolean("has_more"),deletedIds)
        } finally { conn.disconnect() }
    }
    private fun isDeleted(item: JSONObject): Boolean =
        (item.opt("deleted_at") as? String)?.let { value ->
            runCatching { java.time.OffsetDateTime.parse(value) }.isSuccess || runCatching { java.time.Instant.parse(value) }.isSuccess
        } == true
    internal fun presence(id: Long): RemotePresence {
        require(id>0)
        val conn=connection("/notes/$id","GET")
        return try {
            val code=conn.responseCode
            if(code!=200) remotePresence(code)
            else {
                val item=readJson(conn).getJSONObject("data")
                remotePresence(code,CreateReceipt.id(item.opt("id"))==id,isDeleted(item))
            }
        } catch (_: Exception) { RemotePresence.UNKNOWN } finally { conn.disconnect() }
    }
    fun detail(id: Long): CloudNote = parseNote(detailJson(id))
    private fun detailJson(id: Long): JSONObject {
        require(id > 0)
        val conn = connection("/notes/$id","GET")
        try {
            check(conn.responseCode == 200) { "HTTP ${conn.responseCode}" }
            val item = readJson(conn).getJSONObject("data")
            check(CreateReceipt.id(item.opt("id")) == id) { "Unexpected note identity" }
            check(!isDeleted(item)) { "Note deleted" }
            return item
        } finally { conn.disconnect() }
    }
    private fun parseNote(item: JSONObject): CloudNote {
        val content = item.optJSONObject("content")
        fun value(key: String): String? = content?.opt(key) as? String
        val rendered = NoteText.render(value("format"),value("source"),value("html"),value("abstract"))
        val timestamp = item.optString("created_at")
        val created = runCatching { java.time.Instant.parse(timestamp).toEpochMilli() }
            .recoverCatching { java.time.OffsetDateTime.parse(timestamp).toInstant().toEpochMilli() }
            .getOrDefault(0)
        val id = item.getLong("id")
        check(id > 0) { "Invalid note identity" }
        return CloudNote(id,rendered.text,created,rendered.marks)
    }
}
