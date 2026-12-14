package com.weepwood.yuquecapture

internal data class DraftState(val id: String, val body: String, val queued: String = "", val saving: Boolean = false) {
    fun withShare(text: String, defer: Boolean): DraftState =
        if (defer || saving) copy(queued=joinDraft(queued,text)) else copy(body=joinDraft(body,text))
    fun recover(savedBody: String?, freshId: String): DraftState = when {
        savedBody == null -> copy(body=joinDraft(body,queued),queued="",saving=false)
        savedBody == body -> DraftState(freshId,queued)
        else -> DraftState(freshId,joinDraft(body,queued))
    }
}
private fun joinDraft(a: String,b: String): String =
    listOf(a,b).filter { it.isNotBlank() }.joinToString("\n\n")
