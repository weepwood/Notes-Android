package com.weepwood.yuquecapture

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.*

/** Launcher feed. The capture Activity remains a separate fast path for system shortcuts. */
class HistoryActivity : Activity() {
    private val repository by lazy { FeedRepository(applicationContext) }
    private lateinit var connect: Button
    private lateinit var feedFrame: FrameLayout
    private var welcome: FeedWelcome? = null
    private var hasDraft = false
    private lateinit var capture: Button
    private var cursor = NotesCursor()
    private val listed = hashSetOf<Long>()
    private companion object {
        val presenceIo = java.util.concurrent.Executors.newSingleThreadExecutor()
        val renderIo = java.util.concurrent.Executors.newSingleThreadExecutor()
    }
    @Volatile private var renderVersion = 0
    private var revealTop = false
    private var generation = 0
    private var loading = false
    private var hasMore = false
    private var localRows = emptyList<LocalNote>()
    private val cloudRows = linkedMapOf<Long,CloudNote>()
    private val sentTimes = hashMapOf<Long,Long>()
    private val sweeps = PresenceSweeps()
    private var notice = ""
    private var pageReady = false
    private var restoreAnchor: FeedAnchor? = null
    private data class RetainedFeed(
        val notes: List<CloudNote>,val times: Map<Long,Long>,val reading: ReadingAnchor?
    )
    private lateinit var status: TextView
    private lateinit var list: ListView
    private lateinit var adapter: NoteCardAdapter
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
    private lateinit var refreshLayout: FeedRefreshLayout
    private var needsConnection = false
    private var failedPage = false
    private var refreshQueued = false
    private var captureSheet: CaptureSheet? = null
    private var suspendedEditor: DraftSelection? = null
    private val backgroundColor get() = palette.background
    private val mainColor get() = palette.text
    private val mutedColor get() = palette.muted

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (state==null && intent.action==Intent.ACTION_MAIN) {
            GitLibraries(this).default()?.let {
                showLibrary(it)
                finish()
                return
            }
        }
        root = FrameLayout(this).apply { setBackgroundColor(backgroundColor) }
        setContentView(root)
        insets(root,0)
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(column,FrameLayout.LayoutParams(-1,-1))
        val header = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20),dp(8),dp(12),dp(8))
        }
        val title = TextView(this).apply {
            isAccessibilityHeading = true; minimumHeight = dp(NotesDesign.TOUCH)
            text = "小记"; textSize = 27f; setTextColor(mainColor); gravity = Gravity.CENTER_VERTICAL
            setTypeface(null,Typeface.BOLD)
        }
        header.addView(title,LinearLayout.LayoutParams(0,-2,1f))
        connect = designAction("连接语雀",false) {
            startActivity(Intent(this,SettingsActivity::class.java))
        }.apply {
            visibility = View.GONE
            textSize = 14f
            minWidth = 0
            minimumWidth = 0
            background = designRipple(Color.TRANSPARENT)
            // Give the title and the two 48dp actions priority on narrow, large-font screens.
            val room = dp(resources.configuration.screenWidthDp - 32 - 96) - title.paint.measureText("小记")
            if (room < paint.measureText("连接语雀") + paddingLeft + paddingRight) {
                text = "连接"
                contentDescription = "连接语雀"
                setPadding(dp(6),paddingTop,dp(6),paddingBottom)
            }
        }
        header.addView(connect,LinearLayout.LayoutParams(-2,-2))
        header.addView(ImageButton(this).apply {
            setImageResource(R.drawable.ic_search)
            setColorFilter(mainColor)
            contentDescription = "搜索小记"
            background = designRipple(Color.TRANSPARENT,24)
            setOnClickListener { startActivity(Intent(this@HistoryActivity,SearchActivity::class.java)) }
        },LinearLayout.LayoutParams(dp(48),dp(48)))
        val menu = ImageButton(this).apply {
            setImageResource(R.drawable.ic_more); setColorFilter(mainColor)
            contentDescription = "更多选项"
            background = designRipple(Color.TRANSPARENT,24)
            setOnClickListener { anchor ->
                PopupMenu(this@HistoryActivity,anchor).apply {
                    menu.add("刷新").isEnabled = !loading
                    menu.add("笔记库与 GitHub")
                    menu.add("设置")
                    setOnMenuItemClickListener { item ->
                        if (item.title == "刷新") refresh()
                        else if (item.title == "笔记库与 GitHub") startActivity(Intent(this@HistoryActivity,GitLibrariesActivity::class.java))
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
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            setOnClickListener {
                if (!loading) {
                    if (needsConnection) startActivity(Intent(this@HistoryActivity,SettingsActivity::class.java))
                    else refresh()
                }
            }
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
            minimumHeight = dp(48)
            isFocusable = true
            setOnClickListener { if (!loading && (hasMore || failedPage)) loadPage() }
        }
        list.addFooterView(more,null,false)
        // Footer is a child click target; keep rows recyclable and avoid a full ScrollView inflation.
        adapter = NoteCardAdapter(this)
        list.adapter = adapter
        list.setOnItemClickListener { _,_,position,_ ->
            adapter.rows.getOrNull(position)?.let(::openDetail)
        }
        refreshLayout = FeedRefreshLayout(this,list,{ !loading },{ refresh() })
        feedFrame = FrameLayout(this).apply {
            addView(refreshLayout,FrameLayout.LayoutParams(-1,-1))
        }
        column.addView(feedFrame,LinearLayout.LayoutParams(-1,0,1f))
        capture = Button(this).apply {
            textSize = 15f
            isAllCaps = false
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            minWidth = dp(56)
            minimumWidth = dp(56)
            minHeight = dp(56)
            setPadding(dp(16),dp(6),dp(16),dp(6))
            background = designRipple(0xff287a55.toInt(),28)
            stateListAnimator = null
            elevation = dp(5).toFloat()
            setOnClickListener { showCaptureSheet() }
        }
        showDraftAction(false)
        root.addView(capture,FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM or Gravity.END).apply {
            marginEnd = dp(20)
            bottomMargin = dp(20)
        })
        suspendedEditor = DraftSelection.read(state)
        (lastNonConfigurationInstance as? RetainedFeed)?.let { retained ->
            retained.notes.forEach { cloudRows[it.id] = it }
            sentTimes.putAll(retained.times)
            restoreReading = retained.reading
        }
        if (state != null) {
            restoreAnchor = state.getString("feed_key")?.let { key ->
                FeedAnchor(key,state.getLong("feed_remote").takeIf { it > 0 },
                    state.getInt("feed_position"),state.getInt("feed_top"))
            }
        }
        refresh()
        root.postDelayed({ schedulerIo.execute { runCatching { SyncWorker.schedule(applicationContext) } } },700)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action==Intent.ACTION_MAIN) GitLibraries(this).default()?.let {
            showLibrary(it)
            finish()
        }
    }

    override fun onStart() {
        super.onStart()
        if (!::root.isInitialized) return
        observingNotes = true
        noteChanges.add(noteListener)
        readDraftAction()
        if (!firstResume && loading) reloadLocal()
    }
    override fun onStop() {
        // Android 10+ can save instance state *after* onStop has dismissed the dialog.
        captureSheet?.takeIf { it.isShowing }?.let { suspendedEditor = it.currentSelection() }
        captureSheet?.dismiss()
        observingNotes = false
        noteChanges.remove(noteListener)
        mainHandler.removeCallbacks(reloadAfterChange)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        if (!::root.isInitialized) return
        if (suspendedEditor != null) root.post {
            if (!observingNotes || isFinishing || isDestroyed) return@post
            val selection = suspendedEditor ?: return@post
            suspendedEditor = null
            if (DraftJournal.read(applicationContext).id == selection.id) showCaptureSheet(selection)
        }
        if (firstResume) { firstResume = false; return }
        refresh()
    }

    // Retain already-loaded pages across a rotation, not across process death.
    override fun onRetainNonConfigurationInstance(): Any =
        RetainedFeed(cloudRows.values.toList(),sentTimes.toMap(),detail?.retain() ?: restoreReading)

    override fun onSaveInstanceState(out: Bundle) {
        if (!::root.isInitialized) { super.onSaveInstanceState(out); return }
        (captureSheet?.currentSelection() ?: suspendedEditor)?.save(out)
        (restoreAnchor ?: viewport())?.let { anchor ->
            out.putString("feed_key",anchor.key)
            anchor.remote?.let { out.putLong("feed_remote",it) }
            out.putInt("feed_position",anchor.position)
            out.putInt("feed_top",anchor.top)
        }
        super.onSaveInstanceState(out)
    }

    private fun showCaptureSheet(selection: DraftSelection? = null) {
        if(captureSheet?.isShowing == true || isFinishing || isDestroyed) return
        val atTop = !list.canScrollVertically(-1)
        captureSheet = CaptureSheet(this,selection,{ reloadLocal(revealNewest=atTop) }, {
            captureSheet = null
            readDraftAction()
        })
        captureSheet?.show()
    }

    private fun reloadLocal(revealNewest: Boolean = false) {
        val current = generation
        io.execute {
            val rows = runCatching { repository.local() }.getOrNull()
            runOnUiThread {
                if (isDestroyed || generation != current || rows == null) return@runOnUiThread
                localRows = rows
                render(revealNewest)
            }
        }
    }

    private fun showDraftAction(draft: Boolean) {
        hasDraft = draft
        capture.text = if (draft) "继续写" else ""
        capture.contentDescription = if (draft) "继续编辑草稿" else "创建小记"
        capture.setCompoundDrawablesRelativeWithIntrinsicBounds(
            if (draft) R.drawable.ic_write else R.drawable.ic_tile,0,0,0
        )
        capture.compoundDrawablePadding = if (draft) dp(8) else 0
        welcome?.describe(draft)
    }

    private fun readDraftAction() {
        io.execute {
            val draft = runCatching { DraftJournal.archiveDraft(applicationContext).state }.getOrNull()
                ?: return@execute
            val present = draft.body.isNotBlank() || draft.queued.isNotBlank()
            runOnUiThread { if (observingNotes && !isDestroyed && present != hasDraft) showDraftAction(present) }
        }
    }

    private fun message(issue: String) {
        notice = issue
        updateNotice(adapter.count)
    }

    private fun updateNotice(count: Int) {
        val empty = showEmptyFeed(notice,pageReady,count,hasMore || failedPage)
        // Most launches have notes. Inflate the illustration only if we actually need it.
        if (empty && welcome == null) {
            welcome = FeedWelcome(this).also {
                it.describe(hasDraft)
                feedFrame.addView(it,FrameLayout.LayoutParams(-1,-1).apply { bottomMargin = dp(84) })
            }
        }
        welcome?.visibility = if (empty) View.VISIBLE else View.GONE
        if (status.text != notice) status.text = notice
        status.visibility = if (notice.isBlank()) View.GONE else View.VISIBLE
    }

    private fun viewport(): FeedAnchor? {
        if (!list.canScrollVertically(-1)) return null
        val first = list.firstVisiblePosition
        val row = adapter.rows.getOrNull(first) ?: return null
        val remote = row.cloudId ?: row.localId?.let { id -> localRows.firstOrNull { it.id == id }?.remoteId }
        return FeedAnchor(row.key,remote,first,list.getChildAt(0)?.top ?: 0)
    }

    private fun render(revealNewest: Boolean = false) {
        // Sorting thousands of offline notes must not block typing or the SQLite writer.
        val version = ++renderVersion
        if (localRows.isEmpty() && cloudRows.isEmpty() && adapter.count == 0) {
            revealTop = false
            updateNotice(0)
            return
        }
        val current = generation
        val local = localRows
        val remote = cloudRows.values.toList()
        val times = sentTimes.toMap()
        val previous = adapter.rows
        revealTop = revealTop || revealNewest
        renderIo.execute {
            if (version != renderVersion) return@execute
            val rows = FeedModel.merge(local,remote,times)
            val changed = previous != rows
            runOnUiThread {
                if (version != renderVersion || current != generation || isDestroyed || isFinishing)
                    return@runOnUiThread
                // Read the viewport at delivery time, after any intervening user scroll.
                val top = revealTop
                revealTop = false
                updateNotice(rows.size)
                if (!changed) {
                    if (top) list.setSelection(0)
                    return@runOnUiThread
                }
                val anchor = if (top) null else restoreAnchor ?: viewport()
                adapter.rows = rows
                adapter.notifyDataSetChanged()
                if (rows.isEmpty()) return@runOnUiThread
                restoreAnchor = null
                if (anchor == null) list.setSelection(0)
                else list.setSelectionFromTop(anchor.indexIn(rows),anchor.top)
            }
        }
    }
    private fun refresh() {
        if(loading) { refreshQueued = true; return }
        refreshQueued = false
        generation++
        needsConnection = false
        notice = ""
        loading = true
        hasMore = false
        failedPage = false
        cursor = NotesCursor()
        listed.clear()
        pageReady = false
        updateNotice(adapter.count)
        val current = generation
        val visibleIds = cloudRows.keys.toList()
        footer("")
        refreshLayout.setRefreshing(true,initial = adapter.count == 0)
        io.execute {
            val snapshot = runCatching { repository.read(visibleIds) }.getOrNull()
            runOnUiThread {
                if (isDestroyed || isFinishing || generation != current) return@runOnUiThread
                if (snapshot == null) {
                    message("本地小记读取失败 · 点此重试")
                    finishLoading()
                    return@runOnUiThread
                }
                localRows = snapshot.local
                sentTimes.clear()
                sentTimes.putAll(snapshot.times)
                // The disk cache is capped. Never replace a deeper, live viewport with it.
                if (cloudRows.isEmpty()) snapshot.cache.forEach { cloudRows[it.id] = it }
                connect.visibility = if (snapshot.connected) View.GONE else View.VISIBLE
                pageReady = !snapshot.connected
                render()
                if (snapshot.connected) loadPage(true) else finishLoading()
            }
        }
    }

    private fun footer(label: String, enabled: Boolean = false) {
        more.text = label
        more.isEnabled = enabled
        more.visibility = if (label.isEmpty()) View.GONE else View.VISIBLE
    }
    private fun pageFooter() {
        val retained = cloudRows.keys.any { it !in listed }
        footer(when {
            retained && hasMore -> "继续读取 · 部分历史来自缓存"
            hasMore -> "加载更多"
            retained -> "部分历史来自缓存，尚未核验"
            else -> ""
        },hasMore)
    }

    private fun finishLoading() {
        loading = false
        refreshLayout.setRefreshing(false)
        if(refreshQueued && !isDestroyed && !isFinishing) root.post {
            if(refreshQueued && !loading && !isDestroyed && !isFinishing) refresh()
        }
    }
    private fun loadPage(first: Boolean = false) {
        if (loading && !first) return
        loading = true
        val current = generation
        val requested = cursor.offset
        failedPage = false
        footer(if (requested == 0) "" else "加载中…")
        if (requested == 0) refreshLayout.setRefreshing(true,initial = adapter.count == 0)
        networkIo.execute {
            val result = runCatching {
                val token = try { TokenVault(applicationContext).read() } catch (_: Exception) { null }
                    ?: throw CredentialUnavailable()
                YuqueApi(token).list(requested)
            }
            runOnUiThread {
                if (isDestroyed || generation != current) return@runOnUiThread
                val data = result.getOrNull()
                if (data == null) {
                    hasMore = false
                    failedPage = requested > 0
                    if(failedPage) {
                        footer("重试加载更多",true)
                        finishLoading()
                        return@runOnUiThread
                    }
                    val cause = result.exceptionOrNull()
                    val code = (cause as? YuqueReadFailure)?.code
                    needsConnection = cause is CredentialUnavailable || code == 401 || code == 403
                    message(when {
                        needsConnection -> "无法验证语雀连接 · 点此检查账号"
                        code == 429 -> "语雀请求受限 · 稍后点此重试"
                        cloudRows.isNotEmpty() -> "正在显示离线缓存 · 点此重试"
                        else -> "云端读取失败 · 点此重试"
                    })
                    footer("")
                    finishLoading()
                    return@runOnUiThread
                }
                if (!cursor.accept(data.ordinaryIds, data.more)) {
                    hasMore = false
                    failedPage = true
                    if (requested == 0) message("未能读取第一页 · 点击重试")
                    else footer("分页没有进展 · 重试本页",true)
                    finishLoading()
                    return@runOnUiThread
                }
                applyFeedPage(cloudRows,listed,data,first = requested == 0)
                sentTimes.keys.retainAll(cloudRows.keys)
                // Preserve any pin/time merged in memory, but only write the incoming page.
                val snapshot = data.notes.mapNotNull { cloudRows[it.id] }
                io.execute {
                    val latest = runCatching {
                        repository.commit(snapshot,data.deletedIds,requested == 0,data.more)
                    }.getOrNull()
                    runOnUiThread {
                        if (isDestroyed || generation != current) return@runOnUiThread
                        latest?.let { (rows,times) ->
                            localRows = rows
                            sentTimes.putAll(times)
                        }
                        hasMore = cursor.more
                        pageReady = true
                        notice = if (latest == null) "已读取云端，本地更新失败 · 点击重试" else ""
                        pageFooter()
                        render()
                        finishLoading()
                        if (requested == 0) verifyMissing(current)
                    }
                }
            }
        }
    }

    private fun verifyMissing(current: Int) {
        if (!sweeps.start(current)) return
        val excluded = listed.toSet()
        presenceIo.execute {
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
            }
            runOnUiThread {
                val next = sweeps.finish(current,generation)
                if (isDestroyed || isFinishing) return@runOnUiThread
                if (next != null) verifyMissing(next)
                if (generation != current) return@runOnUiThread
                // Main-thread acceptance and the single SQLite executor order all writes:
                // a later page either excludes this result or is persisted after it.
                val accepted = freshChecks(current,generation,listed,observations)
                if (accepted.isEmpty()) return@runOnUiThread
                io.execute {
                    val result = runCatching { repository.observe(accepted) }
                    runOnUiThread deliver@{
                        if (isDestroyed || isFinishing || current != generation) return@deliver
                        val rows = result.getOrNull()
                        if (rows == null) {
                            if (notice.isBlank()) message("本地核验结果更新失败 · 点此重试")
                            return@deliver
                        }
                        // A newer page can arrive while the database commits the sweep.
                        for ((id,state) in freshChecks(current,generation,listed,accepted)) {
                            if (state == RemotePresence.DELETED || state == RemotePresence.UNAVAILABLE) {
                                cloudRows.remove(id)
                                sentTimes.remove(id)
                            }
                        }
                        localRows = rows
                        if (!loading && !failedPage) pageFooter()
                        render()
                    }
                }
            }
        }
    }

    private var detail: ReadingDialog? = null
    private var restoreReading: ReadingAnchor? = null
    private var opening = false

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        val saved = restoreReading ?: return
        if (!hasFocus || opening || !observingNotes || isFinishing || isDestroyed) return
        // A previously loaded cloud page may no longer fit in the bounded disk cache.
        val id = saved.key.removePrefix("cloud:").toLongOrNull()
        val cloud = id?.let { cloudRows[it] }
        if (cloud == null) openStoredDetail(saved.key,saved)
        else showDetail(FeedModel.merge(emptyList(),listOf(cloud),sentTimes).single(),saved)
    }

    private fun openDetail(row: FeedRow) {
        if (opening || detail?.isShowing == true) return
        if (row.key.startsWith("cloud:")) {
            showDetail(row)
            return
        }
        openStoredDetail(row.key)
    }

    private fun openStoredDetail(key: String, anchor: ReadingAnchor? = null) {
        opening = true
        io.execute {
            val full = runCatching { repository.detail(key) }.getOrNull()
            runOnUiThread {
                opening = false
                if (isDestroyed || isFinishing || !observingNotes) return@runOnUiThread
                restoreReading = null
                if (full != null) showDetail(full,anchor)
                else {
                    Toast.makeText(this,"暂时无法打开，请刷新后重试",Toast.LENGTH_SHORT).show()
                    reloadLocal()
                }
            }
        }
    }

    private fun showDetail(row: FeedRow, anchor: ReadingAnchor? = null) {
        restoreReading = null
        detail = showNoteDetail(row,anchor) { reloadLocal() }.also { current ->
            current.setOnDismissListener { if (detail === current) detail = null }
        }
    }

    override fun onDestroy() {
        renderVersion++
        detail?.dismiss()
        super.onDestroy()
    }
}
