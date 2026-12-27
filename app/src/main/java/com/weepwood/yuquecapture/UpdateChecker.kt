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
            conn.useCaches = false
            conn.connectTimeout = 10000
            conn.readTimeout = 10000
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            conn.setRequestProperty("User-Agent", "Notes-Android")
            val code = conn.responseCode
            if (code == 404) error("暂无可用发布版本")
            check(code == 200) { "GitHub HTTP $code" }
            return parse(current,conn.inputStream.readJsonObject(1_048_576))
        } finally { conn.disconnect() }
    }

    /** Always derive the destination from the known repository and a validated version. */
    internal fun parse(current: String, json: JSONObject): ReleaseUpdate? {
        check(json.opt("draft") == false && json.opt("prerelease") == false) { "非正式版本" }
        val tag = json.opt("tag_name") as? String ?: error("无效版本号")
        val url = UpdatePolicy.releaseUrl(tag) ?: error("无效版本号")
        if (!UpdatePolicy.isNewer(current,tag)) return null
        val expected = UpdatePolicy.assetUrl(tag)
        val assets = json.getJSONArray("assets")
        check((0 until assets.length()).any {
            val asset = assets.optJSONObject(it) ?: return@any false
            val size = when (val n = asset.opt("size")) {
                is Int -> n.toLong()
                is Long -> n
                else -> 0L
            }
            asset.opt("name") == UpdatePolicy.APK_NAME &&
                asset.opt("browser_download_url") == expected && size > 0
        }) { "未发现有效 APK" }
        return ReleaseUpdate(tag,url)
    }
}
