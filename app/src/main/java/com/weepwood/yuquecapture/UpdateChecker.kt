package com.weepwood.yuquecapture

import java.net.URL
import javax.net.ssl.HttpsURLConnection
import org.json.JSONObject

data class ReleaseUpdate(val tag: String, val url: String)

object UpdateChecker {
    fun check(current: String): ReleaseUpdate? {
        val conn = URL("https://api.github.com/repos/${UpdatePolicy.REPOSITORY}/releases/latest")
            .openConnection() as HttpsURLConnection
        try {
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 10000
            conn.readTimeout = 10000
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            conn.setRequestProperty("User-Agent", "Notes-Android")
            val code = conn.responseCode
            if (code == 404) error("暂无可用发布版本")
            check(code == 200) { "GitHub HTTP $code" }
            val response = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(response)
            check(!json.optBoolean("draft") && !json.optBoolean("prerelease")) { "非正式版本" }
            val tag = json.getString("tag_name")
            val url = UpdatePolicy.releaseUrl(tag) ?: error("无效版本号")
            if (!UpdatePolicy.isNewer(current, tag)) return null
            val expected = UpdatePolicy.assetUrl(tag)
            val assets = json.getJSONArray("assets")
            check((0 until assets.length()).any {
                val asset = assets.getJSONObject(it)
                asset.optString("name") == UpdatePolicy.APK_NAME &&
                    asset.optString("browser_download_url") == expected &&
                    asset.optLong("size") > 0
            }) { "未发现有效 APK" }
            return ReleaseUpdate(tag,url)
        } finally { conn.disconnect() }
    }
}
