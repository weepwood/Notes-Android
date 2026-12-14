package com.weepwood.yuquecapture

import org.json.JSONObject
import java.net.URL
import javax.net.ssl.HttpsURLConnection

data class CloudNote(val id: Long,val body: String,val created: String)
data class CloudPage(val notes: List<CloudNote>,val more: Boolean)
class YuqueApi(private val token: String) {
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
        val conn = connection("/notes","POST")
        return try {
            val bytes = JSONObject().put("body",body).toString().toByteArray(Charsets.UTF_8)
            conn.doOutput = true
            conn.setRequestProperty("Content-Type","application/json; charset=utf-8")
            conn.setFixedLengthStreamingMode(bytes.size)
            conn.outputStream.use { it.write(bytes) }
            val code = conn.responseCode
            when {
                code in 200..299 -> {
                    val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                    val id = json.optJSONObject("data")?.optLong("id",0) ?: 0
                    SyncPolicy.classify(code,json.optBoolean("success"),id)
                }
                else -> SyncPolicy.classify(code)
            }
        } catch (_: Exception) { UploadResult(UploadState.UNCERTAIN) } finally { conn.disconnect() }
    }
    fun list(page: Int = 1): CloudPage {
        val conn = connection("/notes?page=$page&limit=20","GET")
        try {
            check(conn.responseCode == 200) { "HTTP ${conn.responseCode}" }
            val data = JSONObject(conn.inputStream.bufferedReader().use { it.readText() }).getJSONObject("data")
            val notes = buildList {
                for (field in listOf("pin_notes","notes")) {
                    if (field == "pin_notes" && page != 1) continue
                    val arr = data.optJSONArray(field) ?: continue
                    for(i in 0 until arr.length()) {
                        val item = arr.getJSONObject(i)
                        val content = item.optJSONObject("content")
                        val body = content?.optString("source")?.takeIf { it.isNotBlank() }
                            ?: content?.optString("abstract")?.takeIf { it.isNotBlank() }
                            ?: content?.optString("html")?.takeIf { it.isNotBlank() }?.let { android.text.Html.fromHtml(it,0).toString() }
                            ?: "(无文本内容)"
                        add(CloudNote(item.getLong("id"),body,item.optString("created_at")))
                    }
                }
            }.distinctBy { it.id }
            return CloudPage(notes,data.optBoolean("has_more"))
        } finally { conn.disconnect() }
    }
}
