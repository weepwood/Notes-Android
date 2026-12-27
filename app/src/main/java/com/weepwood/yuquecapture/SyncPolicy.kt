package com.weepwood.yuquecapture

enum class UploadState { SENT, BLOCKED, UNCERTAIN }
enum class UploadDiagnostic {
    INTERRUPTED, TRANSPORT_BEFORE_BODY, TRANSPORT_DURING_BODY, RESPONSE_LOST, INVALID_JSON,
    MISSING_SUCCESS, EXPLICIT_FAILURE, MISSING_ID, HTTP_UNCERTAIN, RECEIPT_NOT_VERIFIED, CONFLICTING_RECEIPT
}
data class UploadResult(val state: UploadState,val id: Long? = null,val httpCode: Int? = null,
    val diagnostic: UploadDiagnostic? = null,val receiptId: Long? = null,val receiptSlug: String? = null,val responseShape: String? = null)

/** A non-idempotent POST is never repeated unless the server explicitly rejected it. */
object SyncPolicy {
    fun classify(code: Int, success: Boolean = false, id: Long = 0): UploadResult =
        when {
            code in 200..299 && success && id > 0 -> UploadResult(UploadState.SENT,id)
            code in listOf(400,401,403,404,422,429) -> UploadResult(UploadState.BLOCKED,httpCode=code)
            else -> UploadResult(UploadState.UNCERTAIN,httpCode=code,diagnostic=if(code in 200..299) { if(!success) UploadDiagnostic.MISSING_SUCCESS else UploadDiagnostic.MISSING_ID } else UploadDiagnostic.HTTP_UNCERTAIN)
        }
}

/** Authentication, endpoint and throttling errors pause the entire queue until explicit retry. */
internal fun pausesQueue(code: Int?): Boolean = code in setOf(401,403,404,429)

internal fun syncStateLabel(state: String, code: Int?): String = when(state) {
    "sent" -> "已同步"
    "pending" -> "待同步"
    "sending" -> "同步中"
    "restored" -> "仅本机"
    "blocked" -> when(code) {
        401,403 -> "连接权限异常 · 请检查设置"
        404 -> "语雀接口不可用 · 请检查设置"
        429 -> "语雀限流 · 稍后手动重试"
        400,422 -> "内容被拒绝 · 请核对"
        else -> "同步被拒绝"
    }
    else -> "同步结果不确定，请在语雀核对"
}

internal fun diagnosticLabel(reason: UploadDiagnostic?,code: Int?): String {
    val text = when(reason) {
        UploadDiagnostic.INTERRUPTED -> "上传时进程中断"
        UploadDiagnostic.TRANSPORT_BEFORE_BODY -> "连接或请求准备异常"
        UploadDiagnostic.TRANSPORT_DURING_BODY -> "请求发送中断"
        UploadDiagnostic.RESPONSE_LOST -> "未完整收到服务端响应"
        UploadDiagnostic.INVALID_JSON -> "服务端响应无法解析"
        UploadDiagnostic.MISSING_SUCCESS -> "响应缺少成功确认"
        UploadDiagnostic.EXPLICIT_FAILURE -> "响应未确认创建成功"
        UploadDiagnostic.MISSING_ID -> "响应缺少有效小记 ID"
        UploadDiagnostic.HTTP_UNCERTAIN -> "服务端返回不确定状态"
        UploadDiagnostic.CONFLICTING_RECEIPT -> "响应包含相互冲突的小记标识"
        UploadDiagnostic.RECEIPT_NOT_VERIFIED -> "收到小记 ID，但只读核验未通过"
        null -> "历史记录未保存具体错误原因"
    }
    return if(code==null) text else "$text · HTTP $code"
}
