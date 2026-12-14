package com.weepwood.yuquecapture

import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Launcher feed. The capture Activity remains a separate fast path for system shortcuts. */
class HistoryActivity : Activity() {
    private var page = 1
    private var generation = 0
    private var loading = false
    private var hasMore = false
    private var localRows = emptyList<LocalNote>()
    private val cloudRows = linkedMapOf<Long,CloudNote>()
    private lateinit var status: TextView
    private lateinit var list: ListView
    private lateinit var adapter: FeedAdapter
    private lateinit var more: TextView
    private lateinit var root: FrameLayout
    private var firstResume = true
    private val dark get() = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    private val backgroundColor get() = if(dark) 0xff151815.toInt() else 0xfff2f4f3.toInt()
    private val cardColor get() = if(dark) 0xff222622.toInt() else Color.WHITE
    private val mainColor get() = if(dark) 0xffe6ebe7.toInt() else 0xff242826.toInt()
    private val mutedColor get() = if(dark) 0xffa0ada3.toInt() else 0xff7d8580.toInt()

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        root = FrameLayout(this).apply { setBackgroundColor(backgroundColor) }
        setContentView(root)
        insets(root,0)
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(column,FrameLayout.LayoutParams(-1,-1))
        val header = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20),dp(8),dp(12),dp(8))
        }
        header.addView(TextView(this).apply {
            text = "小记"; textSize = 27f; setTextColor(mainColor); gravity = Gravity.CENTER_VERTICAL
            setTypeface(null,Typeface.BOLD)
        },LinearLayout.LayoutParams(0,dp(48),1f).apply { gravity = Gravity.CENTER_VERTICAL })
        val menu = ImageButton(this).apply {
            setImageResource(R.drawable.ic_more); setColorFilter(mainColor)
            contentDescription = "更多选项"
            background = ripple(Color.TRANSPARENT,24)
            setOnClickListener { anchor ->
                PopupMenu(this@HistoryActivity,anchor).apply {
                    menu.add("刷新")
                    menu.add("设置")
                    setOnMenuItemClickListener { item ->
                        if (item.title == "刷新") refresh()
                        else startActivity(Intent(this@HistoryActivity,SettingsActivity::class.java))
                        true
                    }
                    show()
                }
            }
        }
        header.addView(menu,LinearLayout.LayoutParams(dp(48),dp(48)))
        column.addView(header,LinearLayout.LayoutParams(-1,-2))
        status = TextView(this).apply {
            textSize = 13f; setTextColor(mutedColor); gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20),0,dp(20),dp(6)); visibility = View.GONE
            setOnClickListener { refresh() }
        }
        column.addView(status,LinearLayout.LayoutParams(-1,-2))
        list = ListView(this).apply {
            divider = null; dividerHeight = 0; clipToPadding = false
            setPadding(dp(12),0,dp(12),dp(92))
            isVerticalScrollBarEnabled = false
            setBackgroundColor(Color.TRANSPARENT)
        }
        more = TextView(this).apply {
            gravity = Gravity.CENTER; textSize = 14f; setTextColor(mutedColor)
            setPadding(0,dp(12),0,dp(12)); text = ""
            setOnClickListener { if (!loading) { if (hasMore) loadPage() else refresh() } }
        }
        list.addFooterView(more,null,false)
        // Footer is a child click target; keep rows recyclable and avoid a full ScrollView inflation.
        adapter = FeedAdapter()
        list.adapter = adapter
        column.addView(list,LinearLayout.LayoutParams(-1,0,1f))
        val add = ImageButton(this).apply {
            contentDescription = "创建小记"
            setImageResource(R.drawable.ic_tile)
            setColorFilter(Color.WHITE)
            scaleType = ImageView.ScaleType.CENTER
            background = ripple(0xff287a55.toInt(),28)
            elevation = dp(5).toFloat()
            setOnClickListener { startActivity(Intent(this@HistoryActivity,CaptureActivity::class.java).putExtra("from_feed",true)) }
        }
        root.addView(add,FrameLayout.LayoutParams(dp(56),dp(56),Gravity.BOTTOM or Gravity.END).apply {
            marginEnd = dp(20); bottomMargin = dp(20)
        })
        list.setOnScrollListener(object : AbsListView.OnScrollListener {
            override fun onScrollStateChanged(view: AbsListView?, scrollState: Int) {}
            override fun onScroll(view: AbsListView?, first: Int, visible: Int, total: Int) {
                if (hasMore && !loading && visible > 0 && first+visible >= total-2) loadPage()
            }
        })
        refresh()
        root.postDelayed({ schedulerIo.execute { runCatching { SyncWorker.schedule(applicationContext) } } },700)
    }

    override fun onResume() {
        super.onResume()
        if (firstResume) firstResume = false else refresh()
    }

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radius).toFloat()
    }
    private fun ripple(color: Int, radius: Int) = RippleDrawable(
        ColorStateList.valueOf(0x22000000),rounded(color,radius),rounded(Color.WHITE,radius))
    private fun message(text: String) {
        status.text = text; status.visibility = if (text.isBlank()) View.GONE else View.VISIBLE
    }
    private fun render() {
        adapter.rows = FeedModel.merge(localRows,cloudRows.values.toList())
        adapter.notifyDataSetChanged()
    }
    private fun refresh() {
        generation++
        loading = true
        hasMore = false
        page = 1
        val current = generation
        more.text = ""
        io.execute {
            val local = runCatching { Store(applicationContext).use { it.list() to it.cachedCloud() } }
            runOnUiThread {
                if (isDestroyed || generation != current) return@runOnUiThread
                local.getOrNull()?.let { (rows,cache) ->
                    localRows = rows
                    cloudRows.clear()
                    cache.forEach { cloudRows[it.id] = it }
                    render()
                }
                if (local.isFailure) message("本地读取失败")
                loadPage(true)
            }
        }
    }
    private fun loadPage(first: Boolean = false) {
        if (loading && !first) return
        loading = true
        val current = generation
        val requested = page
        more.text = if (requested == 1) "" else "加载中…"
        if (requested == 1 && adapter.count == 0) message("正在读取小记…")
        networkIo.execute {
            val result = runCatching {
                val token = TokenVault(applicationContext).read() ?: error("未连接语雀")
                YuqueApi(token).list(requested)
            }
            runOnUiThread {
                if (isDestroyed || generation != current) return@runOnUiThread
                val data = result.getOrNull()
                if (data == null) {
                    loading = false; hasMore = false
                    message(if(result.exceptionOrNull()?.message == "未连接语雀") "尚未连接语雀 · 请在设置中连接" else "云端读取失败 · 点击重试")
                    more.text = ""
                    return@runOnUiThread
                }
                if (requested == 1) cloudRows.clear()
                data.notes.forEach { cloudRows[it.id] = it }
                val snapshot = cloudRows.values.toList()
                io.execute {
                    runCatching { Store(applicationContext).use { it.cacheCloud(snapshot) } }
                    val latest = runCatching { Store(applicationContext).use { it.list() } }.getOrNull()
                    runOnUiThread {
                        if (isDestroyed || generation != current) return@runOnUiThread
                        if (latest != null) localRows = latest
                        hasMore = data.more
                        page = requested+1
                        loading = false
                        message(if (localRows.isEmpty() && cloudRows.isEmpty()) "还没有小记，点击右下角开始记录" else "")
                        more.text = if(hasMore) "加载更多" else ""
                        render()
                    }
                }
            }
        }
    }

    private fun time(epoch: Long): String {
        if (epoch <= 0) return ""
        val zone = ZoneId.systemDefault()
        val time = Instant.ofEpochMilli(epoch).atZone(zone)
        val date = time.toLocalDate()
        val today = LocalDate.now(zone)
        val pattern = when(date) { today -> "'今天' HH:mm"; today.minusDays(1) -> "'昨天' HH:mm"; else -> "yyyy-MM-dd HH:mm" }
        return time.format(DateTimeFormatter.ofPattern(pattern))
    }
    private data class RowViews(val body: TextView, val footer: TextView)

    private inner class FeedAdapter : BaseAdapter() {
        var rows = emptyList<FeedRow>()
        override fun getCount() = rows.size
        override fun getItem(position: Int) = rows[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val outer = convertView as? LinearLayout ?: LinearLayout(this@HistoryActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0,dp(5),0,dp(5))
                val card = LinearLayout(this@HistoryActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    background = rounded(cardColor,12)
                    setPadding(dp(16),dp(16),dp(16),dp(16))
                }
                val body = TextView(this@HistoryActivity).apply {
                    textSize = 16f; setTextColor(mainColor)
                    setLineSpacing(dp(4).toFloat(),1f)
                    setTextIsSelectable(true)
                }
                val footer = TextView(this@HistoryActivity).apply {
                    textSize = 12f; setTextColor(mutedColor)
                    setPadding(0,dp(16),0,0)
                }
                card.addView(body,LinearLayout.LayoutParams(-1,-2))
                card.addView(footer,LinearLayout.LayoutParams(-1,-2))
                addView(card,LinearLayout.LayoutParams(-1,-2))
                tag = RowViews(body,footer)
            }
            val (body,footer) = outer.tag as RowViews
            val row = getItem(position)
            body.text = row.body
            footer.text = listOf(time(row.created),row.status).filter { it.isNotBlank() }.joinToString(" · ")
            footer.visibility = if(footer.text.isEmpty()) View.GONE else View.VISIBLE
            return outer
        }
    }
}
