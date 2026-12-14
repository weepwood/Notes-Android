package com.weepwood.yuquecapture

enum class UploadState { SENT, BLOCKED, UNCERTAIN }
data class UploadResult(val state: UploadState,val id: Long? = null)

/** A non-idempotent POST is never repeated unless the server explicitly rejected it. */
object SyncPolicy {
    fun classify(code: Int, success: Boolean = false, id: Long = 0): UploadResult =
        when {
            code in 200..299 && success && id > 0 -> UploadResult(UploadState.SENT,id)
            code in listOf(400,401,403,404,422,429) -> UploadResult(UploadState.BLOCKED)
            else -> UploadResult(UploadState.UNCERTAIN)
        }
}
