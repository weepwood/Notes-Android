package com.weepwood.yuquecapture

/** A decision covers only the failures and pauses the user saw, even if the count stays equal. */
internal data class RetryBatch(
    val reason: RetryClass,
    val refused: Map<String,Int>,
    val paused: Set<Int>
) {
    val available get() = refused.isNotEmpty() || paused.isNotEmpty()
    val option get() = if (refused.isEmpty()) "${reason.label} · 解除暂停" else "${reason.label} · ${refused.size} 条"

    val details: String get() = buildList {
        add(when (reason) {
            RetryClass.AUTH -> "请确认已验证原账号，且有写入小记的权限。"
            RetryClass.ENDPOINT -> "请确认语雀小记接口已恢复。"
            RetryClass.LIMIT -> "请确认语雀的请求限流已解除。"
            RetryClass.CONTENT -> "请确认语雀可以接收这些原文。内容没有修改，仍可能被拒绝。"
        })
        if (refused.isNotEmpty()) add("将把此类被明确拒绝的 ${refused.size} 条小记转为待同步。")
        if (paused.isNotEmpty()) add("将解除此原因的暂停。没有其他暂停原因时，后台会继续发送待同步小记。")
        add("待核对和仅本机的小记不会发送。")
    }.joinToString("\n\n")

    companion object {
        fun forReason(reason: RetryClass, codes: Map<String,Int>, paused: Set<Int>) =
            RetryBatch(reason,codes.filterValues { it in reason.codes },paused.intersect(reason.codes.toSet()))
    }
}

/** State of local records only. A receipt count is not a live count of the remote library. */
internal class SyncOverview(
    private val counts: Map<String,Int>,
    val binding: LibraryBinding,
    refusals: Map<String,Int>,
    paused: Set<Int>,
    val legacy: Int,
    val confirmedAt: Long? = null
) {
    private fun count(state: String) = counts[state] ?: 0
    val batches = RetryClass.entries.map { RetryBatch.forReason(it,refusals,paused) }.filter { it.available }
    val retryEnabled = binding.owner != null && (batches.isNotEmpty() || legacy > 0)
    val uncertain = count("uncertain")
    val removed = count("remote_missing") + count("remote_deleted") + count("discarded")
    private val pausedReasons = batches.filter { it.paused.isNotEmpty() }
    private val pending = count("pending")
    private val refused = count("blocked")

    val title = when {
        paused.isNotEmpty() -> "同步已暂停"
        uncertain > 0 -> "有小记需要核对"
        refused > 0 -> "有小记被拒绝"
        count("sending") > 0 -> "正在同步"
        pending > 0 && binding.owner == null -> "小记已保存在本机"
        pending > 0 -> "等待后台同步"
        else -> "没有待发送的小记"
    }

    val summary = listOf("pending" to "待同步","sending" to "同步中","blocked" to "被拒绝",
        "uncertain" to "待核对","restored" to "仅本机","sent" to "已获回执")
        .mapNotNull { (state,label) -> count(state).takeIf { it > 0 }?.let { "$label $it" } }
        .joinToString("  ·  ")

    val guidance = buildList {
        if (binding.owner == null && (pending > 0 || refused > 0 || uncertain > 0 || paused.isNotEmpty())) {
            add(if (binding.requiresOriginal) "请先验证原语雀账号。验证前不会上传小记。"
                else "在上方连接语雀，确认归属后才会上传待同步小记。")
        }
        if (pausedReasons.isNotEmpty()) {
            add("暂停原因为" + pausedReasons.joinToString("、") { it.reason.label } + "。解决后请手动重试。")
        } else if (refused > 0) {
            add("仅可重试语雀明确拒绝的小记。")
        }
        if (uncertain > 0) add("部分小记可能已上传。请到语雀核对，系统不会自动重发。")
        if (isEmpty()) add("新小记先保存在本机，连接语雀后在后台同步。")
    }.joinToString("\n")
}
