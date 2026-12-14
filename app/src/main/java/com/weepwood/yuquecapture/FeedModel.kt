package com.weepwood.yuquecapture

data class LocalNote(val id: String, val body: String, val state: String, val remoteId: Long?, val created: Long,val failureCode: Int? = null,val diagnostic: UploadDiagnostic? = null,val receiptId: Long? = null,val receiptSlug: String? = null,val responseShape: String? = null)
data class CloudNote(val id: Long,val body: String,val created: Long,val marks: List<NoteMark> = emptyList())

data class FeedRow(val key: String,val body: String,val created: Long,val status: String = "",val marks: List<NoteMark> = emptyList(),val reconcileId: String? = null,val diagnosticText: String? = null,val localId: String? = null,val localState: String? = null,val cloudId: Long? = null)

object FeedModel {
    fun merge(local: List<LocalNote>, cloud: List<CloudNote>): List<FeedRow> {
        val remote = cloud.associateBy { it.id }
        val pending = local.filter { it.state !in setOf("remote_missing","remote_deleted","discarded") && (it.remoteId == null || it.remoteId !in remote) }.map {
            val status = if(it.state=="sent") "曾已同步 · 云端待核验" else syncStateLabel(it.state,it.failureCode)
            FeedRow("local:${it.id}",it.body,it.created,status,reconcileId=it.id.takeIf { _ -> it.state == "uncertain" },
                diagnosticText=if(it.state=="uncertain") diagnosticLabel(it.diagnostic,it.failureCode) + (it.responseShape?.let { shape -> "\n响应结构：$shape" } ?: "") else null,localId=it.id,localState=it.state,cloudId=it.remoteId)
        }
        return (pending + remote.values.map { FeedRow("cloud:${it.id}",it.body,it.created,marks=it.marks,cloudId=it.id) })
            .sortedWith(compareByDescending<FeedRow> { it.created }.thenBy { it.key })
    }
}
