package com.weepwood.yuquecapture

import org.json.JSONObject
import java.net.URL
import javax.net.ssl.HttpsURLConnection

internal class YuqueReadFailure(val code: Int) : java.io.IOException("HTTP $code")

/** A 200 error envelope is not evidence for an empty library, a deletion, or a binding. */
internal fun JSONObject.checkedData(): JSONObject {
    val data = getJSONObject("data")
    for (part in listOf(this,data)) check(!part.has("success") || part.opt("success") == true)
    return data
}

class YuqueApi internal constructor(private val open: (String) -> HttpsURLConnection) {
    // The production path alone has access to the credential. Test transports never receive it.
    constructor(token: String) : this({ path ->
        (URL("https://www.yuque.com/api/v2$path").openConnection() as HttpsURLConnection).apply {
            setRequestProperty("X-Auth-Token",token)
        }
    })
    private fun connection(path: String, method: String): HttpsURLConnection =
        open(path).apply {
            requestMethod = method
            instanceFollowRedirects = false
            useCaches = false
            connectTimeout = 10000; readTimeout = 15000
            setRequestProperty("User-Agent","Notes/Android")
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
                val json = try { request.inputStream.readJsonObject(4_000_000) } catch (_: org.json.JSONException) {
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
            val cursor = NotesCursor()
            result.receiptId ?: ReceiptLookup.resolve(checkNotNull(result.receiptSlug),page = { _ ->
                val data=listJson(cursor.offset)
                check(cursor.accept(ordinaryIds(data), data.getBoolean("has_more")))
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
            val note=decodeReview(item)?.note ?: return@runCatching false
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

    internal fun getData(path: String, limit: Int = 4_000_000): JSONObject {
        val conn = connection(path,"GET")
        return try {
            val code = conn.responseCode
            if (code != 200) throw YuqueReadFailure(code)
            conn.inputStream.readJsonObject(limit).checkedData()
        } finally { conn.disconnect() }
    }

    private fun listJson(offset: Int): JSONObject =
        getData(notesPagePath(offset)).also { data ->
            check(data.optJSONArray("notes") != null && data.opt("has_more") is Boolean)
        }

    private fun ordinaryIds(data: JSONObject): List<Long> {
        val rows = data.getJSONArray("notes")
        return List(rows.length()) { noteId(rows.getJSONObject(it)) }
    }

    fun list(offset: Int = 0): CloudPage = decodePage(listJson(offset),offset)

    internal fun decodePage(data: JSONObject, offset: Int): CloudPage {
        require(offset >= 0)
        check(data.optJSONArray("notes") != null && data.opt("has_more") is Boolean)
        check(data.isNull("pin_notes") || data.optJSONArray("pin_notes") != null)
        val deletedIds=linkedSetOf<Long>()
        val notes = buildList {
            for (field in listOf("pin_notes","notes")) {
                if (field == "pin_notes" && offset != 0) continue
                val arr = data.optJSONArray(field) ?: continue
                for(i in 0 until arr.length()) {
                    val item = arr.getJSONObject(i)
                    when (deletionState(item)) {
                        RemotePresence.DELETED -> { deletedIds.add(noteId(item)); continue }
                        RemotePresence.PRESENT -> Unit
                        else -> error("Invalid deletion marker")
                    }
                    add(parseNote(item,pinned = field == "pin_notes"))
                }
            }
        }
        val visible = distinctCloud(notes).values.filterNot { it.id in deletedIds }
        return CloudPage(visible,data.getBoolean("has_more"),deletedIds,ordinaryIds(data))
    }

    private fun noteId(item: JSONObject): Long =
        checkNotNull(strictRemoteId(item.opt("id"))) { "Invalid note identity" }

    private fun deletionState(item: JSONObject): RemotePresence =
        markerPresence(if (item.isNull("deleted_at")) null else item.opt("deleted_at"))

    internal fun presence(id: Long): RemotePresence {
        require(id>0)
        return try {
            val item = getData("/notes/$id")
            if (strictRemoteId(item.opt("id")) == id) deletionState(item) else RemotePresence.UNKNOWN
        } catch (failure: YuqueReadFailure) { remotePresence(failure.code) }
        catch (_: Exception) { RemotePresence.UNKNOWN }
    }
    fun detail(id: Long): CloudNote = parseNote(detailJson(id))
    internal fun review(id: Long): ReviewContent? = decodeReview(detailJson(id))

    internal fun decodeReview(item: JSONObject): ReviewContent? {
        if (deletionState(item) != RemotePresence.PRESENT) return null
        val content = item.optJSONObject("content") ?: return null
        fun value(key: String): String? = content.opt(key) as? String
        return reviewContent(noteId(item),creationTime(item),value("format"),value("source"),
            value("html"),item.opt("updated_at")?.toString())
    }

    private fun detailJson(id: Long): JSONObject {
        require(id > 0)
        val item = getData("/notes/$id")
        check(CreateReceipt.id(item.opt("id")) == id) { "Unexpected note identity" }
        check(deletionState(item) == RemotePresence.PRESENT) { "Note unavailable" }
        return item
    }
    private fun parseNote(item: JSONObject, pinned: Boolean = false): CloudNote {
        val content = item.optJSONObject("content")
        fun value(key: String): String? = content?.opt(key) as? String
        val rendered = NoteText.render(value("format"),value("source"),value("html"),value("abstract"))
        return CloudNote(noteId(item),rendered.text,creationTime(item),rendered.marks,pinned)
    }

    private fun creationTime(item: JSONObject): Long {
        val timestamp = item.optString("created_at")
        return runCatching { java.time.Instant.parse(timestamp).toEpochMilli() }
            .recoverCatching { java.time.OffsetDateTime.parse(timestamp).toInstant().toEpochMilli() }
            .getOrDefault(0)
    }
}
