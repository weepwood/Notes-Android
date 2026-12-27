package com.weepwood.yuquecapture

import android.app.Activity
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.*

/** A saved editor state contains ids and cursor position only. Content lives in its original library. */
internal class GitEditorActivity : Activity() {
    private lateinit var editor: EditText
    private lateinit var info: TextView
    private lateinit var save: Button
    private lateinit var drop: Button
    private lateinit var draft: GitDraft
    private lateinit var writer: GitDraftWriter
    private lateinit var id: String
    private var writing=false
    private var dirty=false
    private val stash=Runnable { keepDraft() }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val title=GitLibraries(this).all()[libraryId] ?: run { finish(); return }
        id=state?.getString(DRAFT_KEY) ?: intent.getStringExtra(DRAFT_KEY) ?: newGitId()
        val root=GitColumn(this).apply { setBackgroundColor(palette.card) }
        setContentView(root)
        insets(root,0)
        val header=pageHeader("写笔记")
        save=designAction("保存",true) { submit(false) }.apply { isEnabled=false }
        header.addView(save)
        root.addView(header)
        val destination=mdLabel("保存到  $title",13f,true).apply {
            setPadding(dp(20),0,dp(20),dp(8))
            maxLines=2
            ellipsize=android.text.TextUtils.TruncateAt.END
        }
        root.addView(destination)
        editor=EditText(this).apply {
            setBackgroundColor(palette.card)
            setTextColor(palette.text)
            setHintTextColor(palette.muted)
            isSaveEnabled=false
            importantForAutofill=View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            if (android.os.Build.VERSION.SDK_INT>=30) importantForContentCapture=View.IMPORTANT_FOR_CONTENT_CAPTURE_NO
            inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions=EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            gravity=Gravity.TOP or Gravity.START
            textSize=18f
            setLineSpacing(dp(5).toFloat(),1f)
            setPadding(dp(20),dp(12),dp(20),dp(12))
            hint="用 Markdown 记录此刻的想法…"
            isEnabled=false
        }
        root.addView(editor,LinearLayout.LayoutParams(-1,0,1f))
        val footer=LinearLayout(this).apply {
            gravity=Gravity.CENTER_VERTICAL
            setPadding(dp(16),dp(4),dp(12),dp(6))
        }
        info=mdLabel("正在读取草稿…",13f,true)
        footer.addView(info,LinearLayout.LayoutParams(0,-2,1f))
        drop=designAction("丢弃草稿",false) { discard() }.apply { visibility=View.GONE }
        footer.addView(drop)
        root.addView(footer)
        // On short screens keep the library, durable draft status and actions reachable without
        // letting keyboard insets consume the editor. Expanded mode restores the original controls.
        val heading=header.getChildAt(1)
        val compactTitle=mdLabel("",14f,true).apply {
            maxLines=1
            ellipsize=android.text.TextUtils.TruncateAt.MIDDLE
        }
        info.watch { compactTitle.text=getString(R.string.md_status,title,it) }
        var compare: Button?=null
        val more=ImageButton(this).apply {
            contentDescription="笔记操作"
            setImageResource(R.drawable.ic_more)
            setColorFilter(palette.text)
            background=designRipple(android.graphics.Color.TRANSPARENT,24)
            setOnClickListener {
                PopupMenu(this@GitEditorActivity,this).apply {
                    compare?.let { button ->
                        menu.add(button.text).setOnMenuItemClickListener { button.performClick() }
                    }
                    if (drop.visibility==View.VISIBLE)
                        menu.add(drop.text).setOnMenuItemClickListener { drop.performClick() }.isEnabled=drop.isEnabled
                    if (menu.size()>0) show() else message("当前还没有可以丢弃的草稿")
                }
            }
        }
        header.addView(compactTitle,2,LinearLayout.LayoutParams(0,-2,1f))
        header.addView(more,3,LinearLayout.LayoutParams(dp(48),dp(48)))
        root.onCompact={ small ->
            val extra=if (small) View.GONE else View.VISIBLE
            heading.visibility=extra
            destination.visibility=extra
            footer.visibility=extra
            compare?.visibility=extra
            compactTitle.visibility=if (small) View.VISIBLE else View.GONE
            more.visibility=compactTitle.visibility
            val pad=dp(if (small) 2 else 8)
            header.setPadding(dp(8),pad,dp(12),pad)
            val spacing=dp(if (small) 3 else 12)
            editor.setPadding(dp(20),spacing,dp(20),spacing)
        }
        val note=intent.getStringExtra(NOTE_KEY)
        val cursor=state?.getInt("cursor")
        background(failed={ message(it.explain());finish() },task={
            GitStore(applicationContext,libraryId).use { s ->
                val current=s.draft(id)
                if (current!=null) current to true
                else {
                    if (s.read(id)!=null || state?.getBoolean("saving")==true) throw GitStaleEditor()
                    val row=note?.let { checkNotNull(s.read(it)) }
                    val merge=intent.getBooleanExtra("merge",false)
                    if ((row?.conflict!=null)!=merge || (!merge && row?.deleted==true)) throw GitStaleEditor()
                    GitDraft(id,row?.key,row?.revision ?: 0,row?.doc?.body?.replace("\r\n","\n").orEmpty(),0,merge) to false
                }
            }
        }) { (loaded,fromDraft) ->
            draft=loaded
            writer=GitDraftWriter(loaded.takeIf { fromDraft })
            if (loaded.merging) {
                save.text="保存合并版"
                (header.getChildAt(1) as TextView).apply { text="合并"; textSize=20f }
                destination.text=getString(R.string.md_merge_target,title)
                compare=designAction("查看仓库版本",false) {
                    background(task={ GitStore(applicationContext,libraryId).use { it.read(checkNotNull(loaded.note)) } }) { row ->
                        val remote=row?.conflict?.remote
                        if(remote==null) message("当前仓库版本已删除或变化")
                        else showNoteDetail(FeedRow(id,remote.body,0,"仓库版本")) {}
                    }
                }
                compare?.visibility=if (root.compact) View.GONE else View.VISIBLE
                root.addView(compare,2,LinearLayout.LayoutParams(-1,-2))
            }
            editor.isEnabled=true
            editor.setText(loaded.body)
            editor.setSelection((cursor ?: loaded.body.length).coerceIn(0,loaded.body.length))
            info.text=if (fromDraft) "已恢复本机草稿" else "正文先保存在本机"
            drop.visibility=if (fromDraft) View.VISIBLE else View.GONE
            save.isEnabled=loaded.body.isNotBlank()
            editor.watch { text ->
                if (!writing) {
                    dirty=true
                    save.isEnabled=text.isNotBlank()
                    info.text=getString(R.string.md_editing,text.length)
                    editor.removeCallbacks(stash)
                    editor.postDelayed(stash,220)
                }
            }
            editor.requestFocus()
            editor.post {
                if (openWindow) getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                    .showSoftInput(editor,android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
            }
        }
    }
    private fun capture(): GitDraft {
        val content=editor.text.toString()
        return draft.copy(body=content,updated=maxOf(System.currentTimeMillis(),draft.updated+1))
    }
    private fun keepDraft() {
        if (writing || !dirty || !::draft.isInitialized) return
        editor.removeCallbacks(stash)
        val current=capture()
        draft=current
        dirty=false
        background(failed={
            dirty=true
            info.text="草稿保存失败，请保留输入并检查空间"
        },task={
            GitStore(applicationContext,libraryId).use { s -> writer.persist(s,current) }
        }) { saved ->
            id=saved.id
            if (!writing && !dirty && current==draft) {
                info.text=if (current.id==saved.id) getString(R.string.md_drafted,current.body.length)
                    else "原草稿有变化，已保留两份"
                draft=saved
                drop.visibility=View.VISIBLE
            }
        }
    }
    private fun setBusy(value: Boolean) {
        writing=value
        save.isEnabled=!value && editor.text.isNotBlank()
        drop.isEnabled=!value
        editor.isEnabled=!value
        editor.removeCallbacks(stash)
    }
    private fun submit(asCopy: Boolean) {
        if (writing || !::draft.isInitialized || editor.text.isBlank()) return
        val current=capture()
        setBusy(true)
        info.text="正在写入本机…"
        val lib=libraryId
        val app=applicationContext
        background(failed={ error ->
            setBusy(false)
            info.text=error.explain()
            if (error is GitStaleEditor && !asCopy) {
                confirm("原笔记已经变动","你的输入已保留为草稿。另存为一篇新笔记，原笔记保持不变。","另存副本") { submit(true) }
            }
        },task={
            GitStore(app,lib).use { store ->
                val saved=writer.persist(store,current)
                store.finishDraft(saved,asCopy)
            }
            gitChanges.publish()
            scheduleGit(app,lib)
        }) {
            message("已保存到本机")
            finish()
        }
    }
    private fun discard() {
        confirm("丢弃本机草稿？","只移除这份尚未提交的输入，已经保存的笔记保持不变。","丢弃") {
            setBusy(true)
            background(failed={ setBusy(false);message(it.explain()) },task={
                GitStore(applicationContext,libraryId).use { writer.discard(it) }
            }) { finish() }
        }
    }
    override fun onPause() {
        if (::editor.isInitialized) keepDraft()
        super.onPause()
    }
    override fun onSaveInstanceState(out: Bundle) {
        if (::editor.isInitialized) {
            out.putString(DRAFT_KEY,id)
            out.putBoolean("saving",writing)
            out.putInt("cursor",editor.selectionStart)
        }
        super.onSaveInstanceState(out)
    }
}
