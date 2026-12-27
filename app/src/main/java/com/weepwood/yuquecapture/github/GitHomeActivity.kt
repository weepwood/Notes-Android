package com.weepwood.yuquecapture

import android.content.Intent
import android.os.Bundle
import android.graphics.Color
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.*

internal fun TextView.watch(change: (String)->Unit) {
    addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?,start: Int,count: Int,after: Int) {}
        override fun onTextChanged(s: CharSequence?,start: Int,before: Int,count: Int) {}
        override fun afterTextChanged(s: Editable?) { change(s.toString()) }
    })
}

internal data class LibraryStatus(
    val repo: GitRepo?, val paused: Boolean, val disconnected: Boolean, val issue: GitIssue?,
    val counts: GitCounts, val last: String, val progress: String?, val skipped: Int,
    val batch: String?, val commit: String?, val nextTry: Long, val initial: Boolean
) {
    fun headline(active: Boolean): String = when {
        repo==null -> "本机 Markdown · 不联网"
        disconnected -> "已断开 · 更改仅保存在本机"
        paused -> "同步已暂停"
        active -> "正在同步…"
        batch!=null -> "提交待核对 · 不自动重发"
        issue==GitIssue.PARTIAL -> "分段下载 · ${progress.orEmpty()}"
        issue!=null -> issue.hint
        initial -> "等待首次同步"
        counts.conflicts>0 -> "${counts.conflicts} 篇需要处理"
        counts.waiting>0 -> "${counts.waiting} 篇待同步"
        counts.oversize>0 -> "${counts.oversize} 篇过大，尚未上传"
        skipped>0 -> "已核对 · 有 ${skipped} 个跳过项"
        else -> "最近同步 · $last"
    }
}

internal fun GitStore.status(): LibraryStatus = transaction {
    LibraryStatus(binding(),get("paused")!=null,get("credential")==null,get("problem")?.let(GitIssue::valueOf),
        counts(),gitDate(get("checked")?.toLongOrNull() ?: 0),get("progress"),get("skipped")?.toInt() ?: 0,
        get("batch"),get("lastCommit"),get("retryAt")?.toLongOrNull() ?: 0,get("head")==null)
}

internal class GitHomeActivity : GitWindow() {
    private lateinit var adapter: GitRows
    private lateinit var stateLine: Button
    private lateinit var empty: TextView
    private lateinit var search: EditText
    private lateinit var title: TextView
    private lateinit var searchAction: ImageButton
    private lateinit var list: ListView
    private lateinit var add: Button
    private lateinit var tabs: Spinner
    private var generation=0
    private var mode=0
    private var position=0
    private var top=0
    private val update = Runnable { if (openWindow) refreshView() }
    private val modes = arrayOf("全部笔记","草稿","需要处理","已移除","恢复区")

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val name=GitLibraries(this).all()[libraryId]
        if (name==null) { finish(); return }
        mode=state?.getInt("mode") ?: intent.getIntExtra("mode",0)
        position=state?.getInt("pos") ?: 0
        top=state?.getInt("top") ?: 0
        val frame=FrameLayout(this).apply { setBackgroundColor(palette.background) }
        setContentView(frame)
        insets(frame,0)
        val root=GitColumn(this)
        frame.addView(root,FrameLayout.LayoutParams(-1,-1))
        val header=pageHeader("笔记库")
        val back=header.getChildAt(0)
        back.setOnClickListener { if (search.visibility==View.VISIBLE) toggleSearch(false) else openLibraries() }
        header.getChildAt(0).contentDescription="切换笔记库"
        title=header.getChildAt(1) as TextView
        title.text=name.substringAfter('/').replace("本机 Markdown · ","本机 · ")
        title.textSize=if (title.text.length>16) 18f else 22f
        title.maxLines=1
        title.contentDescription=name
        title.ellipsize=android.text.TextUtils.TruncateAt.MIDDLE
        searchAction=ImageButton(this).apply {
            setImageResource(R.drawable.ic_search); setColorFilter(palette.text)
            contentDescription="搜索笔记"
            background=designRipple(Color.TRANSPARENT,24)
            setOnClickListener {
                if (search.visibility==View.VISIBLE) search.setText("")
                toggleSearch(true)
            }
        }
        header.addView(searchAction,LinearLayout.LayoutParams(dp(48),dp(48)))
        header.addView(ImageButton(this).apply {
            setImageResource(R.drawable.ic_more); setColorFilter(palette.text)
            contentDescription="同步与备份"
            background=designRipple(Color.TRANSPARENT,24)
            setOnClickListener { settings() }
        },LinearLayout.LayoutParams(dp(48),dp(48)))
        root.addView(header)
        val band=stack().apply { setPadding(dp(14),0,dp(14),dp(4)) }
        root.addView(band)
        stateLine=designAction("查看同步状态",false,::settings).apply { textSize=14f }
        band.addView(stateLine,LinearLayout.LayoutParams(-1,-2))
        search=EditText(this).apply {
            hint="搜索正文或路径"
            textSize=16f
            inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            isSingleLine=true
            imeOptions=EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or
                EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
            if (android.os.Build.VERSION.SDK_INT>=30) importantForContentCapture=View.IMPORTANT_FOR_CONTENT_CAPTURE_NO
            setOnEditorActionListener { _,action,_ ->
                if (action!=EditorInfo.IME_ACTION_SEARCH) false else {
                    getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                        .hideSoftInputFromWindow(windowToken,0)
                    refreshView()
                    true
                }
            }
            visibility=View.GONE
            importantForAutofill=View.IMPORTANT_FOR_AUTOFILL_NO
            isSaveEnabled=false
            watch {
                generation++
                removeCallbacks(update)
                postDelayed(update,180)
                if (it.isNotEmpty() && mode!=0) tabs.setSelection(0)
            }
        }
        header.addView(search,2,LinearLayout.LayoutParams(0,-2,1f))
        tabs=Spinner(this).apply {
            contentDescription="笔记分类"
            adapter=ArrayAdapter(this@GitHomeActivity,android.R.layout.simple_spinner_dropdown_item,modes)
            setSelection(mode)
            minimumHeight=dp(48)
            onItemSelectedListener=object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?,v: View?,i: Int,id: Long) {
                    if (mode==i) return
                    mode=i
                    if (i!=0 && search.visibility==View.VISIBLE) toggleSearch(false)
                    list.setSelection(0)
                    refreshView()
                }
                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }
        band.addView(tabs,LinearLayout.LayoutParams(-1,-2))
        val space=FrameLayout(this)
        empty=mdLabel("正在读取…",16f,true).apply {
            gravity=Gravity.CENTER
            setPadding(dp(22),0,dp(22),dp(65))
        }
        space.addView(empty,FrameLayout.LayoutParams(-1,-1))
        adapter=GitRows(this)
        list=ListView(this).apply {
            dividerHeight=0; divider=null; clipToPadding=false
            setPadding(0,0,0,dp(96))
            this.adapter=this@GitHomeActivity.adapter
            emptyView=empty
            setOnItemClickListener { _,_,i,_ -> open(this@GitHomeActivity.adapter.getItem(i)) }
        }
        space.addView(list,FrameLayout.LayoutParams(-1,-1))
        root.addView(space,LinearLayout.LayoutParams(-1,0,1f))
        add=designAction("＋  写笔记",true) {
            startActivity(gitIntent(GitEditorActivity::class.java,libraryId))
        }.apply {
            elevation=dp(4).toFloat()
            minHeight=dp(56); background=designRipple(0xff287a55.toInt(),28)
            setPadding(dp(22),dp(10),dp(22),dp(10))
        }
        frame.addView(add,FrameLayout.LayoutParams(-2,-2,Gravity.END or Gravity.BOTTOM).apply {
            marginEnd=dp(20);bottomMargin=dp(20)
        })
        root.onCompact={ small ->
            band.visibility=if (small) View.GONE else View.VISIBLE
            val pad=dp(if (small) 2 else 8)
            header.setPadding(dp(8),pad,dp(12),pad)
        }
        val retained=lastNonConfigurationInstance as? String
        if (retained!=null) {
            toggleSearch(true)
            search.setText(retained)
            search.setSelection(retained.length)
        }
    }

    override fun onRetainNonConfigurationInstance(): Any? =
        if (::search.isInitialized && search.visibility==View.VISIBLE) search.text.toString() else null

    private fun toggleSearch(enabled: Boolean) {
        val keyboard=getSystemService(android.view.inputmethod.InputMethodManager::class.java)
        search.visibility=if (enabled) View.VISIBLE else View.GONE
        title.visibility=if (enabled) View.GONE else View.VISIBLE
        (title.parent as LinearLayout).getChildAt(0).contentDescription=if (enabled) "关闭搜索" else "切换笔记库"
        add.visibility=title.visibility
        searchAction.setImageResource(if (enabled) R.drawable.ic_close else R.drawable.ic_search)
        searchAction.contentDescription=if (enabled) "清空搜索" else "搜索笔记"
        if (enabled) {
            tabs.setSelection(0)
            search.requestFocus()
            search.post {
                if (openWindow && search.hasFocus())
                    keyboard.showSoftInput(search,0)
            }
        } else {
            keyboard.hideSoftInputFromWindow(search.windowToken,0)
            search.setText("")
        }
    }

    override fun onStart() {
        super.onStart()
        if (::list.isInitialized) scheduleGit(applicationContext,libraryId,foreground=true)
    }

    private fun open(item: GitSummary) {
        val edit=gitIntent(GitEditorActivity::class.java,libraryId).putExtra(DRAFT_KEY,item.key)
        if (mode==1) startActivity(edit)
        else startActivity(gitIntent(GitDetailActivity::class.java,libraryId,item.key).putExtra("recovery",mode==4))
    }
    private fun settings() = startActivity(gitIntent(GitSettingsActivity::class.java,libraryId))

    override fun refreshView() {
        if (!::adapter.isInitialized) return
        val token=++generation
        val filter=mode
        val q=search.text.toString()
        background(task={
            GitStore(applicationContext,libraryId).use { s ->
                val rows=when (filter) {
                    1 -> s.drafts()
                    2 -> s.summaries().filter { it.status=="待处理" }
                    3 -> s.summaries(trash=true)
                    4 -> s.recovered()
                    else -> s.summaries(q)
                }
                s.status() to rows
            }
        }) { (status,rows) ->
            if (generation!=token) return@background
            stateLine.text=status.headline(GitWorker.running(libraryId))
            adapter.rows=rows
            empty.text=when {
                q.isNotEmpty() -> "没有匹配的笔记"
                filter==0 && status.repo!=null && status.initial ->
                    if (status.disconnected || status.paused) "首次下载尚未完成，可在同步与备份中恢复。"
                    else "正在准备笔记库\n可先离线记录，首次核对完成后再同步"
                filter==0 -> "写下第一篇 Markdown 笔记\n保存后即使离线也能阅读"
                filter==4 -> "备份恢复和处理冲突时留存的版本会显示在这里"
                else -> "暂无${modes[filter]}"
            }
            if (position>0 && rows.isNotEmpty()) {
                list.setSelectionFromTop(position.coerceAtMost(rows.lastIndex),top)
                position=0
            }
        }
    }
    override fun onSaveInstanceState(out: Bundle) {
        if (::list.isInitialized) {
            out.putInt("mode",mode)
            out.putInt("pos",list.firstVisiblePosition)
            out.putInt("top",list.getChildAt(0)?.top ?: 0)
        }
        super.onSaveInstanceState(out)
    }
}
