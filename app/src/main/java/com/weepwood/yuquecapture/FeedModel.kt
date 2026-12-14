package com.weepwood.yuquecapture

data class LocalNote(val id: String, val body: String, val state: String, val remoteId: Long?, val created: Long)
data class CloudNote(val id: Long,val body: String,val created: Long)

data class FeedRow(val key: String,val body: String,val created: Long,val status: String = "")

object FeedModel {
    fun merge(local: List<LocalNote>, cloud: List<CloudNote>): List<FeedRow> {
        val remote = cloud.associateBy { it.id }
        val pending = local.filter { it.remoteId == null || it.remoteId !in remote }.map {
            val status = when(it.state) {
                "sent" -> "已同步"
                "pending" -> "待同步"
                "sending" -> "同步中"
                "blocked" -> "同步被拒绝"
                else -> "同步结果不确定，请在语雀核对"
            }
            FeedRow("local:${it.id}",it.body,it.created,status)
        }
        return (pending + remote.values.map { FeedRow("cloud:${it.id}",it.body,it.created) })
            .sortedWith(compareByDescending<FeedRow> { it.created }.thenBy { it.key })
    }
}
