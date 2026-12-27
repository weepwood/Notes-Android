package com.weepwood.yuquecapture

internal enum class ArchiveWrite(val progress: String, val failure: String, val unknown: String) {
    EXPORT(
        "正在写入并校验…",
        "文件写入或校验失败。本次文件可能不完整，请另选文件名重新导出。",
        "上次导出结果未确认。文件可能为空或不完整，请先打开核对，必要时重新导出。"
    ),
    RESTORE(
        "正在恢复到本地…",
        "恢复失败，请核对本地记录后重试。",
        "上次恢复结果未确认。请重新选择同一备份预览，已恢复的记录会跳过。"
    )
}

/**
 * Main-thread status for one confirmed operation. Only this object crosses a
 * configuration change. It never owns the password, URI, records or IO task.
 */
internal class ArchiveReceipt(private val action: ArchiveWrite) {
    private var result: String? = null
    private var observer: ((String, Boolean) -> Unit)? = null

    // A saved Bundle may outlive the process. It must never reissue an operation.
    val pendingKind: String? get() = if (result == null) action.name else null

    fun attach(render: (String, Boolean) -> Unit) {
        observer = render
        render(result ?: action.progress, result == null)
    }

    fun detach(render: (String, Boolean) -> Unit) {
        if (observer === render) observer = null
    }

    fun complete(message: String) {
        check(result == null)
        result = message
        observer?.invoke(message, false)
    }

    companion object {
        fun interrupted(kind: String?): ArchiveReceipt? {
            val action = ArchiveWrite.entries.firstOrNull { it.name == kind } ?: return null
            return ArchiveReceipt(action).apply { complete(action.unknown) }
        }
    }
}
