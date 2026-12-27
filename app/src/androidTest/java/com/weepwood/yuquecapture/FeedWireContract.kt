package com.weepwood.yuquecapture

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

/** Synthetic JSON only. The decoder never opens a connection or reads a credential. */
internal fun feedWireContract() {
    val api = YuqueApi("")
    val stamp = "2026-12-14T09:02:03+08:00"
    val epoch = Instant.parse("2026-12-14T01:02:03Z").toEpochMilli()
    fun note(id: Long, created: String, text: String): JSONObject = JSONObject()
        .put("id",id).put("created_at",created).put("updated_at","2026-12-15T01:02:03Z")
        .put("content",JSONObject().put("format","markdown").put("source",text))

    val payload = JSONObject()
        .put("pin_notes",JSONArray().put(note(7,"unknown","pin")).put(note(8,stamp,"pin-only")))
        .put("notes",JSONArray().put(note(7,stamp,"complete"))
            .put(note(9,stamp,"deleted").put("deleted_at",stamp)))
        .put("has_more",true)
    val first = api.decodePage(payload,0)
    check(first.ordinaryIds == listOf(7L,9L) && first.deletedIds == setOf(9L))
    check(first.notes.size == 2 && first.notes.all { it.pinned })
    val actual = first.notes.single { it.id == 7L }
    check(actual.body == "complete" && actual.created == epoch)
    val next = api.decodePage(payload,2)
    check(next.notes.single() == actual.copy(pinned = false))
    check(runCatching { api.decodePage(JSONObject(payload.toString()).put("pin_notes",false),0) }.isFailure)

    val summary = note(7,stamp,"unused").put("content",JSONObject()
        .put("format","lake").put("source","data:opaque").put("abstract","summary"))
    check(api.decodeReview(summary) == null)
    check(api.decodeReview(note(7,stamp,"full").put("deleted_at",stamp)) == null)
    val full = checkNotNull(api.decodeReview(note(7,stamp,"full")))
    check(full.matches(api.decodeReview(note(7,stamp,"full"))))
    check(!full.matches(api.decodeReview(note(7,stamp,"changed"))))
}
