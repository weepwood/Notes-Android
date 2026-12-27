package com.weepwood.yuquecapture

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ListView
import android.widget.TextView

/** Both sides of a manual association are complete. Only the visible parts are laid out. */
internal class ReviewComparison(
    private val context: Context, original: LocalNote, candidate: CloudNote
) : BaseAdapter() {
    private val local = NoteSections(FeedRow("",original.body,original.created))
    private val remote = NoteSections(FeedRow("",candidate.body,candidate.created))
    private val localLabel = "本地 · " + noteTime(original.created,false)
    private val remoteLabel = "语雀 · " + noteTime(candidate.created,false)
    val remoteHeader = local.count + 1

    override fun getCount() = local.count + remote.count + 3
    override fun getItem(position: Int): String = when (position) {
        0 -> localLabel
        remoteHeader -> remoteLabel
        count - 1 -> "确认后仅关联本地记录与此远端 ID，保留本地原文，不发送、不删除语雀内容。"
        in 1 until remoteHeader -> local[position - 1].body
        else -> remote[position - remoteHeader - 1].body
    }

    override fun getItemId(position: Int) = position.toLong()
    override fun isEnabled(position: Int) = false
    override fun areAllItemsEnabled() = false
    override fun getViewTypeCount() = 2
    override fun getItemViewType(position: Int) =
        if (position == 0 || position == remoteHeader || position == count - 1) 0 else 1

    override fun getView(position: Int, recycled: View?, parent: ViewGroup): View {
        val heading = getItemViewType(position) == 0
        val label = recycled as? TextView ?: TextView(context).apply {
            textSize = if (heading) 14f else 16f
            setTextColor(if (heading) context.palette.muted else context.palette.text)
            setLineSpacing(context.dp(3).toFloat(),1f)
            if (!heading) {
                includeFontPadding = false
                setTextIsSelectable(true)
            }
        }
        if (heading) {
            label.isAccessibilityHeading = position != count - 1
            label.setPadding(0,if (position == 0) 0 else context.dp(18),0,context.dp(4))
        }
        label.text = getItem(position)
        return label
    }

    fun reader() = ListView(context).apply {
        divider = null
        dividerHeight = 0
        setPadding(context.dp(20),context.dp(8),context.dp(20),context.dp(16))
        isFastScrollEnabled = this@ReviewComparison.count > 10
        adapter = this@ReviewComparison
    }
}
