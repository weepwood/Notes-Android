package com.weepwood.yuquecapture

import android.app.Activity
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.*
import java.util.concurrent.Executors

/** A local-only screen. Query text is kept out of intents, logs and saved instance state. */
class SearchActivity : Activity() {
    private val searchIo = Executors.newSingleThreadExecutor()
    private lateinit var input: EditText
    private lateinit var clear: ImageButton
    private lateinit var status: TextView
    private lateinit var list: ListView
    private lateinit var cards: NoteCardAdapter
    private lateinit var more: Button
    private lateinit var filterStrip: HorizontalScrollView
    private val filters = linkedMapOf<SearchScope,Button>()
    private var scope = SearchScope.ALL
    private var active: CancellationSignal? = null
    private var next: SearchKey? = null
    private var detail: ReadingDialog? = null
    private var restoreReading: ReadingAnchor? = null
    private var started = false
    private val runFirstPage = Runnable { if (started) load(null) }
    private val changed: () -> Unit = { runOnUiThread { if (started) refresh(150,keepPosition = true) } }
    private var restore: Viewport? = null
    private var retryFromStart = false
    private var opening = false

    private class Viewport(val shown: Int, val anchor: FeedAnchor?)
    private class Retained(
        val query: String, val scope: SearchScope, val start: Int, val end: Int,
        val viewport: Viewport, val tabX: Int, val reading: ReadingAnchor?
    )

    private fun viewport(): Viewport {
        restore?.let { return it }
        val first = list.firstVisiblePosition
        val row = cards.rows.getOrNull(first)
        val anchor = if (row == null || !list.canScrollVertically(-1)) null else
            FeedAnchor(row.key,null,first,list.getChildAt(0)?.top ?: 0)
        return Viewport(cards.count,anchor)
    }

    override fun onRetainNonConfigurationInstance(): Any =
        Retained(input.text.toString(),scope,input.selectionStart,input.selectionEnd,viewport(),
            filterStrip.scrollX,detail?.retain() ?: restoreReading)

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val previous = lastNonConfigurationInstance as? Retained
        scope = previous?.scope ?: SearchScope.ALL
        restore = previous?.viewport
        restoreReading = previous?.reading
        if (restore?.anchor != null || restoreReading != null) {
            // A list or a detail was being read. Don't cover it with the keyboard on rotation.
            val options = window.attributes.softInputMode and WindowManager.LayoutParams.SOFT_INPUT_MASK_STATE.inv()
            window.setSoftInputMode(options or WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        }
        filterStrip = HorizontalScrollView(this)
        val root = object : LinearLayout(this) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val height = MeasureSpec.getSize(heightMeasureSpec) - paddingTop - paddingBottom
                // An open landscape IME can leave less than 160dp for the whole activity.
                val compact = height < dp(235)
                filterStrip.visibility = if (compact) GONE else VISIBLE
                status.visibility = if (compact && cards.count > 0) GONE else VISIBLE
                super.onMeasure(widthMeasureSpec,heightMeasureSpec)
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.background)
        }
        setContentView(root)
        insets(root,0)
        val header = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4),dp(8),dp(12),dp(4))
        }
        header.addView(icon(R.drawable.ic_back,"返回") { finish() },LinearLayout.LayoutParams(dp(48),dp(48)))
        val field = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = designRounded(palette.card)
        }
        input = EditText(this).apply {
            hint = "搜索小记"
            textSize = 16f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or
                EditorInfo.IME_FLAG_NO_EXTRACT_UI
            isSingleLine = true
            isSaveEnabled = false
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            if (Build.VERSION.SDK_INT >= 30) importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO
            background = null
            minHeight = dp(48)
            setTextColor(palette.text)
            setHintTextColor(palette.muted)
            setPaddingRelative(dp(16),dp(4),dp(4),dp(4))
            previous?.let {
                setText(it.query)
                setSelection(it.start.coerceIn(0,length()),it.end.coerceIn(0,length()))
            }
            setOnEditorActionListener { _,action,_ ->
                if (action != EditorInfo.IME_ACTION_SEARCH) false else {
                    hideKeyboard()
                    refresh()
                    true
                }
            }
        }
        clear = icon(R.drawable.ic_close,"清空搜索") {
            input.text.clear()
            input.requestFocus()
            getSystemService(InputMethodManager::class.java).showSoftInput(input,0)
        }
        field.addView(input,LinearLayout.LayoutParams(0,-2,1f))
        field.addView(clear,LinearLayout.LayoutParams(dp(48),dp(48)))
        header.addView(field,LinearLayout.LayoutParams(0,-2,1f))
        root.addView(header)
        val tabs = LinearLayout(this).apply { setPadding(dp(12),0,dp(12),0) }
        for (filter in SearchScope.entries) {
            val button = designAction(filter.label,false) {
                if (scope != filter) {
                    scope = filter
                    hideKeyboard()
                    refresh()
                }
            }.apply {
                textSize = 14f
                minWidth = dp(48)
                minimumWidth = dp(48)
            }
            filters[filter] = button
            tabs.addView(button,LinearLayout.LayoutParams(-2,-2))
        }
        root.addView(filterStrip.apply {
            isHorizontalScrollBarEnabled = false
            addView(tabs)
        },LinearLayout.LayoutParams(-1,-2))
        previous?.let { state -> filterStrip.post { filterStrip.scrollTo(state.tabX,0) } }
        status = label("",13f).apply {
            setTextColor(palette.muted)
            setPadding(dp(20),dp(6),dp(20),dp(6))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        root.addView(status)
        cards = NoteCardAdapter(this)
        more = designAction("加载更多",false) {
            load(if (retryFromStart) null else next)
        }.apply { visibility = View.GONE }
        list = ListView(this).apply {
            divider = null
            dividerHeight = 0
            setPadding(dp(12),0,dp(12),dp(24))
            clipToPadding = false
            selector = designRipple(Color.TRANSPARENT)
            setDrawSelectorOnTop(true)
            addFooterView(more,null,false)
            adapter = cards
            setOnItemClickListener { _,_,position,_ -> cards.rows.getOrNull(position)?.let { open(it.key) } }
            setOnScrollListener(object : AbsListView.OnScrollListener {
                override fun onScroll(v: AbsListView,first: Int,visible: Int,total: Int) = Unit
                override fun onScrollStateChanged(v: AbsListView,state: Int) {
                    if (state == AbsListView.OnScrollListener.SCROLL_STATE_TOUCH_SCROLL) hideKeyboard()
                }
            })
        }
        root.addView(list,LinearLayout.LayoutParams(-1,0,1f))
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) { refresh(160) }
        })
        input.requestFocus()
    }

    private fun icon(resource: Int, label: String, click: () -> Unit) = ImageButton(this).apply {
        setImageResource(resource)
        setColorFilter(palette.text)
        contentDescription = label
        background = designRipple(Color.TRANSPARENT,24)
        setOnClickListener { click() }
    }

    private fun hideKeyboard() {
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(input.windowToken,0)
    }

    private fun refresh(delay: Long = 0, keepPosition: Boolean = false) {
        active?.cancel()
        input.removeCallbacks(runFirstPage)
        clear.visibility = if (input.text.isEmpty()) View.GONE else View.VISIBLE
        for ((filter,button) in filters) {
            val selected = filter == scope
            if (button.isSelected == selected && button.tag != null) continue
            button.tag = filter
            button.isSelected = selected
            button.setTextColor(if (selected) palette.accent else palette.muted)
            button.background = designRipple(if (selected) palette.accentSurface else Color.TRANSPARENT)
        }
        if (!keepPosition) {
            restore = null
            next = null
            cards.rows = emptyList()
            cards.notifyDataSetChanged()
        }
        more.isEnabled = false
        if (cards.count == 0) {
            more.visibility = View.GONE
            status.text = "搜索本机小记和离线缓存"
        }
        input.hint = if (scope == SearchScope.ALL) "搜索小记" else "搜索「${scope.label}」"
        input.postDelayed(runFirstPage,delay)
    }

    private fun load(after: SearchKey?) {
        val query = input.text.toString().trim()
        val selected = scope
        val shown = restore?.shown ?: cards.count
        val signal = CancellationSignal()
        active?.cancel()
        active = signal
        more.isEnabled = false
        searchIo.execute {
            if (signal.isCanceled) return@execute
            val result = runCatching {
                Store(applicationContext).use { store ->
                    if (after == null) store.refreshSearch(query,selected,shown,signal)
                    else store.search(query,selected,after,signal = signal)
                }
            }
            runOnUiThread {
                if (signal.isCanceled || !started) return@runOnUiThread
                more.isEnabled = true
                val page = result.getOrNull()
                if (page == null) {
                    retryFromStart = after == null
                    status.text = "读取本机小记失败"
                    more.text = "重试"
                    more.visibility = View.VISIBLE
                    return@runOnUiThread
                }
                val anchor = if (after == null) viewport().anchor else null
                restore = null
                retryFromStart = false
                next = page.next
                cards.rows = if (after == null) page.previews else
                    (cards.rows + page.previews).distinctBy { it.key }
                cards.notifyDataSetChanged()
                if (after == null) {
                    if (anchor == null || cards.count == 0) list.setSelection(0)
                    else list.setSelectionFromTop(anchor.indexIn(cards.rows),anchor.top)
                }
                more.text = "加载更多"
                more.visibility = if (next == null) View.GONE else View.VISIBLE
                val count = cards.count
                status.text = when {
                    count == 0 && query.isNotEmpty() -> "没有匹配的小记，试试其他关键词或分类"
                    count == 0 -> "此分类暂无小记"
                    next != null -> "已显示 $count 条 · 本机和离线缓存"
                    else -> "共 $count 条 · 本机和离线缓存"
                }
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        val saved = restoreReading ?: return
        if (hasFocus && started && !isFinishing && !isDestroyed) open(saved.key,saved)
    }

    private fun open(key: String, anchor: ReadingAnchor? = null) {
        if (opening || detail?.isShowing == true) return
        opening = true
        hideKeyboard()
        val term = input.text.toString().trim()
        val selected = scope
        searchIo.execute {
            val row = runCatching { Store(applicationContext).use { it.searchDetail(key,selected,term) } }.getOrNull()
            runOnUiThread {
                opening = false
                if (!started || isFinishing) return@runOnUiThread
                restoreReading = null
                if (selected != scope || term != input.text.toString().trim() ||
                    detail?.isShowing == true)
                    return@runOnUiThread
                if (row == null) {
                    Toast.makeText(this,"记录已变化，请重新查找",Toast.LENGTH_SHORT).show()
                    refresh(keepPosition = true)
                } else {
                    detail = showNoteDetail(row,anchor) { refresh(keepPosition = true) }.also { dialog ->
                        dialog.setOnDismissListener { if (detail === dialog) detail = null }
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        started = true
        noteChanges.add(changed)
        refresh(keepPosition = true)
    }
    override fun onStop() {
        started = false
        noteChanges.remove(changed)
        input.removeCallbacks(runFirstPage)
        active?.cancel()
        super.onStop()
    }
    override fun onDestroy() {
        detail?.dismiss()
        searchIo.shutdown()
        super.onDestroy()
    }
}
