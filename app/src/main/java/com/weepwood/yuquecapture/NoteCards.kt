package com.weepwood.yuquecapture

import android.app.Activity
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.LinearLayout
import android.widget.TextView
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val timeFormat = DateTimeFormatter.ofPattern("HH:mm")
private val dateFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

internal fun noteTime(epoch: Long, relative: Boolean = true): String {
    if (epoch <= 0) return "时间未知"
    val zone = ZoneId.systemDefault()
    val time = Instant.ofEpochMilli(epoch).atZone(zone)
    val today = LocalDate.now(zone)
    if (relative) when (time.toLocalDate()) {
        today -> return "今天 ${time.format(timeFormat)}"
        today.minusDays(1) -> return "昨天 ${time.format(timeFormat)}"
    }
    return time.format(dateFormat)
}

internal fun FeedRow.metadata() = listOf(noteTime(created,false), if (pinned) "语雀置顶" else "",status)
    .filter { it.isNotBlank() }.joinToString(" · ")

/** Reusable feed and search cells. Only the visible preview is styled and measured. */
internal class NoteCardAdapter(private val host: Activity) : BaseAdapter() {
    var rows = emptyList<FeedRow>()
    private val colors = host.palette
    override fun getCount() = rows.size
    override fun getItem(position: Int) = rows[position]
    override fun getItemId(position: Int) = position.toLong()

    private inner class Cell {
        val body = TextView(host).apply {
            textSize = 16f
            setTextColor(colors.text)
            setLineSpacing(host.dp(4).toFloat(),1f)
            maxLines = 10
            ellipsize = TextUtils.TruncateAt.END
        }
        val time = TextView(host).apply { textSize = 12f; setTextColor(colors.muted) }
        val state = TextView(host).apply { textSize = 12f }
        val card = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            background = host.designRounded(colors.card)
            val pad = host.dp(NotesDesign.CARD_PADDING)
            setPadding(pad,pad,pad,host.dp(14))
            addView(body,LinearLayout.LayoutParams(-1,-2))
            addView(LinearLayout(host).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0,host.dp(12),0,0)
                addView(time,LinearLayout.LayoutParams(0,-2,1f))
                addView(state,LinearLayout.LayoutParams(-2,-2).apply { marginStart = host.dp(6) })
            },LinearLayout.LayoutParams(-1,-2))
        }
        val outer = LinearLayout(host).apply {
            setPadding(0,host.dp(5),0,host.dp(5))
            addView(card,LinearLayout.LayoutParams(-1,-2))
            tag = this@Cell
        }

        fun bind(row: FeedRow) {
            body.text = row.preview().styled(colors.dark)
            time.text = noteTime(row.created)
            val label = row.cardLabel()
            state.visibility = if (label.isEmpty()) View.GONE else View.VISIBLE
            state.text = label
            state.setTextColor(when {
                row.localState == "blocked" || row.localState == "uncertain" -> colors.attention
                row.pinned || row.localState == "sending" -> colors.accent
                else -> colors.muted
            })
        }
    }

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val cell = convertView?.tag as? Cell ?: Cell()
        cell.bind(getItem(position))
        return cell.outer
    }
}
