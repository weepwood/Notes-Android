package com.weepwood.yuquecapture

import org.json.JSONArray
import org.json.JSONObject

/** Replay release metadata locally. Never make a GitHub request during instrumentation. */
internal fun updateMetadata() {
    val tag = "v1.2.3"
    val asset = JSONObject().put("name",UpdatePolicy.APK_NAME).put("size",1223)
        .put("browser_download_url",UpdatePolicy.assetUrl(tag))
    val json = JSONObject().put("draft",false).put("prerelease",false).put("tag_name",tag)
        .put("html_url","https://example.invalid/untrusted")
        .put("assets",JSONArray().put(asset))
    val text = json.toString()
    val response = text.byteInputStream().readJsonObject(text.length)
    check(UpdateChecker.parse("1.2.2",response) == ReleaseUpdate(tag,checkNotNull(UpdatePolicy.releaseUrl(tag))))
    check(UpdateChecker.parse("1.2.3",response) == null)
    check(UpdateChecker.parse("1.2.3-dev",response)?.tag == tag)
    check(UpdateChecker.parse("1.2.4-dev",response) == null)
    val development = JSONObject(text).put("tag_name","v1.3.0-dev")
    check(runCatching { UpdateChecker.parse("1.2.3-dev",development) }.isFailure)
    check(runCatching { text.byteInputStream().readJsonObject(text.length-1) }.isFailure)
    for (suffix in listOf("{}", "garbage", "\u0000")) {
        check(runCatching { (text + suffix).byteInputStream().readJsonObject(1024) }.isFailure)
    }
    val malformed = byteArrayOf(123,34,120,34,58,34,-61,40,34,125)
    check(runCatching { malformed.inputStream().readJsonObject(1024) }.isFailure)
    for (field in listOf("draft","prerelease")) {
        for (value in listOf(true,"false",JSONObject.NULL)) {
            val invalid = JSONObject(text).put(field,value)
            check(runCatching { UpdateChecker.parse("0.1.0",invalid) }.isFailure)
        }
    }
    for ((field,value) in listOf("size" to 0,"size" to 4.5,"size" to "1","name" to "another.apk",
         "browser_download_url" to "https://example.invalid/Notes.apk")) {
        val invalid = JSONObject(text)
        invalid.getJSONArray("assets").getJSONObject(0).put(field,value)
        check(runCatching { UpdateChecker.parse("0.1.0",invalid) }.isFailure)
    }
}
