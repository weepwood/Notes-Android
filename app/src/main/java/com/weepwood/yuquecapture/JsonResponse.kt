package com.weepwood.yuquecapture

import java.io.InputStream
import java.io.InputStreamReader
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

/** Limit decoded text before parsing, reject damaged UTF-8 and require a single object. */
internal fun InputStream.readJsonObject(maxChars: Int): JSONObject =
    InputStreamReader(this,Charsets.UTF_8.newDecoder()).buffered().use { reader ->
        require(maxChars > 0)
        val text = StringBuilder()
        val buffer = CharArray(8192)
        while (true) {
            val n = reader.read(buffer)
            if (n < 0) break
            check(n in 1..maxChars - text.length) { "Response too large" }
            text.append(buffer,0,n)
        }
        val input = JSONTokener(text.toString())
        val json = input.nextValue() as? JSONObject ?: throw JSONException("Expected object")
        if (input.nextClean() != '\u0000' || '\u0000' in text) throw JSONException("Invalid response suffix")
        json
    }
