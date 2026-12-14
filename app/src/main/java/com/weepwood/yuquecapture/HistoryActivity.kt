package com.weepwood.yuquecapture

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.os.Handler
import android.os.Looper
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.text.TextUtils
import android.text.method.LinkMovementMethod
import android.view.MotionEvent
import android.view.ViewConfiguration
import kotlin.math.abs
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
    private val mainHandler = Handler(Looper.getMainLooper())
    private var observingNotes = false
    private val reloadAfterChange = Runnable { if (observingNotes && !isDestroyed) reloadLocal() }
    private val noteListener: () -> Unit = {
        mainHandler.removeCallbacks(reloadAfterChange)
        mainHandler.postDelayed(reloadAfterChange,100)
    }
    private var firstResume = true
    private var dragX = 0f
    private var dragY = 0f
    private var pullEligible = false
    private var pullTriggered = false
    private var resetToTop = false
    private var failedPage = false
    private var feedStatus = ""
    private var refreshQueued = false
    private var captureSheet: CaptureSheet? = null
    private var restoreCapture = false
    private val dark get() = palette.dark
    private val backgroundColor get() = palette.background
    private val cardColor get() = palette.card
    private val mainColor get() = palette.text
    private val mutedColor get() = palette.muted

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
            isAccessibilityHeading = true; minimumHeight = dp(NotesDesign.TOUCH)
            text = "小记"; textSize = 27f; setTextColor(mainColor); gravity = Gravity.CENTER_VERTICAL
            setTypeface(null,Typeface.BOLD)
        },LinearLayout.LayoutParams(0,-2,1f).apply { gravity = Gravity.CENTER_VERTICAL })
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
                        else {
                            startActivity(Intent(this@HistoryActivity,SettingsActivity::class.java))
                        }
                        true
                    }
                    show()
                }
            }
        }
        header.addView(menu,LinearLayout.LayoutParams(dp(48),dp(48)))
        column.addView(header,LinearLayout.LayoutParams(-1,-2))
        status = TextView(this).apply {
            minimumHeight = dp(NotesDesign.TOUCH)
            textSize = 13f; setTextColor(mutedColor); gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20),0,dp(20),dp(6)); visibility = View.GONE
            setOnClickListener { if(!loading) { if(failedPage) loadPage() else refresh() } }
        }
        column.addView(status,LinearLayout.LayoutParams(-1,-2))
        list = ListView(this).apply {
            divider = null; dividerHeight = 0; clipToPadding = false
            setPadding(dp(12),0,dp(12),dp(92))
            isVerticalScrollBarEnabled = false
            setBackgroundColor(Color.TRANSPARENT)
            selector = designRipple(Color.TRANSPARENT,NotesDesign.CARD_RADIUS)
            setDrawSelectorOnTop(true)
        }
        more = TextView(this).apply {
            gravity = Gravity.CENTER; textSize = 14f; setTextColor(mutedColor)
            setPadding(0,dp(12),0,dp(12)); text = ""
            setOnClickListener { if (!loading) { if (hasMore || failedPage) loadPage() else refresh() } }
        }
        list.addFooterView(more,null,false)
        list.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragX = event.x; dragY = event.y
                    pullEligible = !list.canScrollVertically(-1) && !loading
                    setPullReady(false)
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = event.y - dragY
                    val dx = abs(event.x - dragX)
                    if (dx > ViewConfiguration.get(this).scaledTouchSlop && dx > abs(dy)) pullEligible = false
                    val ready = pullEligible && !loading && dy > dp(72) && dy > dx * 1.5f && !list.canScrollVertically(-1)
                    setPullReady(ready)
                }
                MotionEvent.ACTION_UP -> {
                    val shouldRefresh = pullTriggered && !loading
                    setPullReady(false)
                    if (shouldRefresh) {
                        pullEligible = false
                        val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
                        list.onTouchEvent(cancel)
                        cancel.recycle()
                        refresh()
                        return@setOnTouchListener true
                    }
                }
                MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                    setPullReady(false)
                    pullEligible = false
                }
            }
            false
        }
        // Footer is a child click target; keep rows recyclable and avoid a full ScrollView inflation.
        adapter = FeedAdapter()
        list.adapter = adapter
        list.setOnItemClickListener { _,_,position,_ ->
            adapter.rows.getOrNull(position)?.let(::openDetail)
        }
        column.addView(list,LinearLayout.LayoutParams(-1,0,1f))
        val add = ImageButton(this).apply {
            contentDescription = "创建小记"
            setImageResource(R.drawable.ic_tile)
            setColorFilter(Color.WHITE)
            scaleType = ImageView.ScaleType.CENTER
            background = ripple(0xff287a55.toInt(),28)
            elevation = dp(5).toFloat()
            setOnClickListener { showCaptureSheet() }
        }
        root.addView(add,FrameLayout.LayoutParams(dp(56),dp(56),Gravity.BOTTOM or Gravity.END).apply {
            marginEnd = dp(20); bottomMargin = dp(20)
        })
        list.setOnScrollListener(object : AbsListView.OnScrollListener {
            override fun onScrollStateChanged(view: AbsListView?, scrollState: Int) {}
            override fun onScroll(view: AbsListView?, first: Int, visible: Int, total: Int) {
                if (hasMore && !failedPage && !loading && visible > 0 && first+visible >= total-2) loadPage()
            }
        })
        restoreCapture = state?.getBoolean("capture_sheet") == true
        refresh()
        root.postDelayed({ schedulerIo.execute { runCatching { SyncWorker.schedule(applicationContext) } } },700)
    }

    override fun onStart() {
        super.onStart()
        observingNotes = true
        noteChanges.add(noteListener)
        reloadLocal()
    }
    override fun onStop() {
        captureSheet?.dismiss()
        observingNotes = false
        noteChanges.remove(noteListener)
        mainHandler.removeCallbacks(reloadAfterChange)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        if(restoreCapture) {
            restoreCapture = false
            root.post { if(!isFinishing && !isDestroyed) showCaptureSheet() }
        }
        if (firstResume) { firstResume = false; return }
        refresh(preservePosition=true)
    }

    override fun onSaveInstanceState(out: Bundle) {
        out.putBoolean("capture_sheet",captureSheet?.isShowing == true)
        super.onSaveInstanceState(out)
    }

    private fun showCaptureSheet() {
        if(captureSheet?.isShowing == true || isFinishing || isDestroyed) return
        val atTop = !list.canScrollVertically(-1)
        captureSheet = CaptureSheet(this,{ reloadLocal(revealNewest=atTop) },{ captureSheet=null })
        captureSheet?.show()
    }

    private fun reloadLocal(revealNewest: Boolean = false) {
        val current = generation
        io.execute {
            val rows = runCatching { Store(applicationContext).use { it.list() } }.getOrNull()
            runOnUiThread {
                if (isDestroyed || generation != current || rows == null) return@runOnUiThread
                if (localRows != rows) {
                    localRows = rows
                    render()
                }
                if(revealNewest) list.setSelection(0)
            }
        }
    }

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radius).toFloat()
    }
    private fun ripple(color: Int, radius: Int) = RippleDrawable(
        ColorStateList.valueOf(0x22000000),rounded(color,radius),rounded(Color.WHITE,radius))
    private fun setPullReady(ready: Boolean) {
        if (ready == pullTriggered) return
        pullTriggered = ready
        renderStatus()
    }
    private fun message(text: String) {
        feedStatus = text
        renderStatus()
    }
    private fun renderStatus() {
        // The temporary gesture hint must not overwrite a concurrent feed result.
        val text = if (pullTriggered && !loading) "松开刷新" else feedStatus
        status.text = text; status.visibility = if (text.isBlank()) View.GONE else View.VISIBLE
    }
    private fun render() {
        val first = list.firstVisiblePosition
        val anchor = adapter.rows.getOrNull(first)?.key
        val offset = list.getChildAt(0)?.top ?: 0
        val nextRows = FeedModel.merge(localRows,cloudRows.values.toList())
        if (adapter.rows == nextRows) { if(resetToTop) list.setSelection(0); return }
        adapter.rows = nextRows
        adapter.notifyDataSetChanged()
        if (resetToTop) list.setSelection(0)
        else if (anchor != null) {
            val alternative = localRows.firstOrNull { "local:${it.id}" == anchor }?.remoteId?.let { "cloud:$it" }
            val next = adapter.rows.indexOfFirst { it.key == anchor || it.key == alternative }
            if (next >= 0) list.setSelectionFromTop(next,offset)
        }
    }
    private fun refresh(preservePosition: Boolean = false) {
        if(loading) { refreshQueued = true; return }
        refreshQueued = false
        generation++
        resetToTop = !preservePosition
        loading = true
        hasMore = false
        failedPage = false
        page = 1
        val current = generation
        more.text = ""
        message("正在刷新…")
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
    private fun finishLoading() {
        loading = false
        if(refreshQueued && !isDestroyed && !isFinishing) root.post {
            if(refreshQueued && !loading && !isDestroyed && !isFinishing) refresh()
        }
    }
    private fun loadPage(first: Boolean = false) {
        if (loading && !first) return
        loading = true
        val current = generation
        val requested = page
        failedPage = false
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
                    hasMore = false; resetToTop = false
                    failedPage = requested > 1
                    if(failedPage) {
                        message("加载更多失败 · 点击重试")
                        more.text = "重试加载更多"
                        finishLoading()
                        return@runOnUiThread
                    }
                    message(if(result.exceptionOrNull()?.message == "未连接语雀") "尚未连接语雀 · 请在设置中连接" else if (cloudRows.isNotEmpty()) "云端读取失败 · 正在显示离线缓存 · 点击重试" else "云端读取失败 · 点击重试")
                    more.text = ""
                    finishLoading()
                    return@runOnUiThread
                }
                if (requested == 1) cloudRows.clear()
                val before = cloudRows.size
                data.notes.forEach { cloudRows[it.id] = it }
                data.deletedIds.forEach { cloudRows.remove(it) }
                val advanced = requested == 1 || cloudRows.size > before
                val snapshot = cloudRows.values.toList()
                io.execute {
                    runCatching { Store(applicationContext).use {
                        it.cacheCloud(snapshot,complete = requested == 1 && !data.more)
                        it.observeRemote(data.notes.associate { note -> note.id to RemotePresence.PRESENT } +
                            data.deletedIds.associateWith { RemotePresence.DELETED })
                    } }
                    val latest = runCatching { Store(applicationContext).use { it.list() } }.getOrNull()
                    runOnUiThread {
                        if (isDestroyed || generation != current) return@runOnUiThread
                        if (latest != null) localRows = latest
                        hasMore = data.more && advanced
                        page = if(data.more && !advanced) requested else requested+1
                        failedPage = data.more && !advanced
                        message(if(failedPage) "分页未取得新记录 · 点击重试" else if (localRows.isEmpty() && cloudRows.isEmpty()) "还没有小记，点击右下角开始记录" else "")
                        more.text = if(failedPage) "重试加载更多" else if(hasMore) "加载更多" else ""
                        render()
                        resetToTop = false
                        finishLoading()
                        if(requested==1) verifyMissing(data.notes.map { it.id }.toSet()+data.deletedIds,current)
                    }
                }
            }
        }
    }

    private var verifyingMissing=false
    private fun verifyMissing(excluded: Set<Long>,current: Int) {
        if(verifyingMissing) return
        verifyingMissing=true
        networkIo.execute {
            val observations=linkedMapOf<Long,RemotePresence>()
            runCatching {
                val token=TokenVault(applicationContext).read() ?: return@runCatching
                val api=YuqueApi(token)
                // A successful list request precedes this check. Missing list items are NOT deletion evidence.
                val ids=Store(applicationContext).use { it.remoteCheckCandidates(excluded) }
                val started=android.os.SystemClock.elapsedRealtime()
                for(id in ids) {
                    if(android.os.SystemClock.elapsedRealtime()-started>8_000) break
                    val outcome=api.presence(id)
                    observations[id]=outcome
                    if(outcome==RemotePresence.UNKNOWN) break
                }
                Store(applicationContext).use { it.observeRemote(observations) }
            }
            runOnUiThread {
                verifyingMissing=false
                if(isDestroyed || generation!=current) return@runOnUiThread
                observations.filterValues { it==RemotePresence.DELETED || it==RemotePresence.UNAVAILABLE }.keys.forEach { cloudRows.remove(it) }
                reloadLocal()
                render()
            }
        }
    }

    private fun openDetail(row: FeedRow) {
        val dialog = Dialog(this)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(cardColor,NotesDesign.CARD_RADIUS)
            clipToOutline = true
            setPadding(dp(NotesDesign.CARD_PADDING),dp(NotesDesign.CARD_PADDING),dp(NotesDesign.CARD_PADDING),dp(NotesDesign.CARD_PADDING))
        }
        val heading = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        heading.addView(TextView(this).apply {
            gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(NotesDesign.TOUCH)
            text = "小记详情"; textSize = 20f; setTypeface(null,Typeface.BOLD); setTextColor(mainColor)
        },LinearLayout.LayoutParams(0,-2,1f).apply { gravity = Gravity.CENTER_VERTICAL })
        val close = ImageButton(this).apply {
            contentDescription = "关闭"
            setImageResource(R.drawable.ic_close)
            setColorFilter(mainColor)
            background = ripple(Color.TRANSPARENT,NotesDesign.CARD_RADIUS)
            setOnClickListener { dialog.dismiss() }
        }
        heading.addView(close,LinearLayout.LayoutParams(dp(48),dp(48)))
        content.addView(heading,LinearLayout.LayoutParams(-1,-2))
        val metadata = listOf(time(row.created),row.status).filter { it.isNotBlank() }.joinToString(" · ")
        if(metadata.isNotBlank()) content.addView(TextView(this).apply {
            text = metadata; textSize = 12f; setTextColor(mutedColor)
            setPadding(0,0,0,dp(12))
        })
        val scroll = object : ScrollView(this) {
            override fun onMeasure(w: Int,h: Int) {
                val maximum = (root.height * .58f).toInt().coerceAtLeast(dp(120))
                val height = if (View.MeasureSpec.getMode(h)==View.MeasureSpec.UNSPECIFIED) maximum
                    else minOf(View.MeasureSpec.getSize(h),maximum)
                super.onMeasure(w,View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.AT_MOST))
            }
        }.apply { isFillViewport = false }
        scroll.addView(TextView(this).apply {
            text = row.styled(dark) { url ->
                AlertDialog.Builder(this@HistoryActivity).setTitle("打开链接？")
                    .setMessage(url).setNegativeButton("取消",null)
                    .setPositiveButton("打开") { _,_ ->
                        runCatching { startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(url))) }
                            .onFailure { Toast.makeText(this@HistoryActivity,"无法打开链接",Toast.LENGTH_SHORT).show() }
                    }.show()
            }
            textSize = 16f; setTextColor(mainColor)
            setLineSpacing(dp(4).toFloat(),1f)
            setTextIsSelectable(true)
            movementMethod = LinkMovementMethod.getInstance()
        },FrameLayout.LayoutParams(-1,-2))
        content.addView(scroll,LinearLayout.LayoutParams(-1,-2))
        row.reconcileId?.let { id ->
            row.diagnosticText?.let { detail -> content.addView(TextView(this).apply {
                text=detail; textSize=12f; setTextColor(mutedColor); setPadding(0,dp(12),0,0)
            }) }
            content.addView(designAction("核对同步结果",true) {
                dialog.dismiss()
                startActivity(Intent(this,ReconcileActivity::class.java).putExtra("local_id",id))
            },actionBlock())
        }
        val actions=LinearLayout(this).apply { gravity=Gravity.CENTER_VERTICAL }
        val copy = designAction("复制正文",false) {
            val clip = android.content.ClipData.newPlainText("小记",row.body)
            if(android.os.Build.VERSION.SDK_INT >= 33) clip.description.extras =
                android.os.PersistableBundle().apply { putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE,true) }
            getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(clip)
            dialog.dismiss()
        }
        actions.addView(copy,LinearLayout.LayoutParams(0,-2,1f))
        if(row.localId!=null && row.localState!=null && canRemoveLocal(row.localState)) {
            actions.addView(designAction("移除本地",false) {
                confirmLocalRemoval(row.localId,row.localState) { dialog.dismiss(); reloadLocal() }
            }.apply { setTextColor(if(dark) 0xffffa8a0.toInt() else 0xffad332d.toInt()) },
                LinearLayout.LayoutParams(0,-2,1f).apply { marginStart=dp(NotesDesign.ACTION_GAP) })
        } else if(row.cloudId!=null) {
            actions.addView(designAction("去语雀管理",false) {
                dialog.dismiss()
                runCatching { startActivity(Intent(Intent.ACTION_VIEW,Uri.parse("https://www.yuque.com/dashboard/notes"))) }
                    .onFailure { Toast.makeText(this,"无法打开语雀",Toast.LENGTH_SHORT).show() }
            },LinearLayout.LayoutParams(0,-2,1f).apply { marginStart=dp(NotesDesign.ACTION_GAP) })
        }
        content.addView(actions,actionBlock())
        dialog.setContentView(content)
        dialog.setCanceledOnTouchOutside(true)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dialog.show()
        dialog.window?.setLayout(minOf(root.width-dp(NotesDesign.PAGE_MARGIN*2),dp(560)),ViewGroup.LayoutParams.WRAP_CONTENT)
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
                    background = rounded(cardColor,NotesDesign.CARD_RADIUS)
                    setPadding(dp(NotesDesign.CARD_PADDING),dp(NotesDesign.CARD_PADDING),dp(NotesDesign.CARD_PADDING),dp(NotesDesign.CARD_PADDING))
                }
                val body = TextView(this@HistoryActivity).apply {
                    textSize = 16f; setTextColor(mainColor)
                    setLineSpacing(dp(4).toFloat(),1f)
                    maxLines = 10
                    ellipsize = TextUtils.TruncateAt.END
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
            body.text = row.styled(dark)
            footer.text = listOf(time(row.created),row.status).filter { it.isNotBlank() }.joinToString(" · ")
            footer.visibility = if(footer.text.isEmpty()) View.GONE else View.VISIBLE
            return outer
        }
    }
}
