package com.weepwood.yuquecapture

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.widget.LinearLayout

private fun Activity.openLocalDocument(path: String) {
    if (!validGitPath(path)) return
    background(task={
        GitStore(applicationContext,libraryId).use { s ->
            s.db.rawQuery("SELECT id FROM pages WHERE path=? AND deleted=0 AND hidden=0 AND clash IS NULL LIMIT 2",
                arrayOf(path)).use { c -> if (c.count==1 && c.moveToFirst()) c.getString(0) else null }
        }
    }) { key ->
        when (key) {
            null -> message("当前库未找到可打开的笔记")
            pageId -> message("链接指向当前笔记")
            else -> startActivity(gitIntent(GitDetailActivity::class.java,libraryId,key))
        }
    }
}

private fun readingRow(path: String,text: String,label: String): FeedRow {
    val parsed=GitReading.render(path,text)
    return FeedRow(path,parsed.text,0,label,parsed.marks)
}

internal fun Activity.markdownPreview(parent: LinearLayout,label: String,doc: GitDoc?,raw: Boolean=false,
                                      formatted: Boolean=false) {
    val panel=columnCard(parent,label,doc?.path ?: "此版本不存在")
    if (doc==null) return
    val text=if (raw) doc.raw else doc.body
    val preview=if (text.length>1600) text.take(1600).dropLastWhile { it.isHighSurrogate() }+"…" else text
    val host=this
    val view=mdLabel(preview.ifBlank { "（空文件）" },16f).apply { setTextIsSelectable(true) }
    if (formatted && preview.isNotBlank()) {
        val row=readingRow(doc.path,preview,label)
        view.text=row.styled(palette.dark,host::openLocalDocument) { url ->
            confirm("打开链接？",url,"打开") { openNoteLink(url) }
        }
        if (row.marks.any { it.kind=="link" || it.kind=="git-note" })
            view.movementMethod=android.text.method.LinkMovementMethod.getInstance()
    }
    panel.addView(view,paddingAbove())
    if (text.length>1600) addButton(panel,"阅读全文") {
        if (formatted) background(gitNetwork,task={ readingRow(doc.path,text,label) }) {
            showNoteDetail(it,openDocument=host::openLocalDocument) {}
        } else showNoteDetail(FeedRow(doc.path,text,0,label)) {}
    }
}

internal class GitDetailActivity : Activity() {
    private lateinit var body: LinearLayout
    private var version=0
    private var busy=false
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        body=showForm("笔记详情")
    }
    override fun onResume() { super.onResume(); reload() }
    private fun reload() {
        val token=++version
        val recovered=intent.getBooleanExtra("recovery",false)
        background(task={
            GitStore(applicationContext,libraryId).use { store ->
                if (recovered) GitNote(pageId,store.rescued(pageId),null,0,0) to false
                else checkNotNull(store.read(pageId)) to (store.binding()!=null)
            }
        }) { (row,connected) ->
            if (token!=version) return@background
            body.removeAllViews()
            if (recovered) {
                markdownPreview(body,"恢复区 · 仅本机",row.doc)
                addButton(body,"另存为新笔记",true) {
                    confirm("另存副本？","新笔记会使用独立文件和编号。当前库启用同步时，副本会提交到仓库。","另存") {
                        modify { it.transaction { it.addCopy(row.doc) } }
                    }
                }
                return@background
            }
            if (row.conflict!=null) showConflict(row,row.conflict)
            else {
                markdownPreview(body,when {
                    row.hidden -> "已隐藏"
                    row.deleted -> "已移除"
                    row.pending && connected -> "本机待同步"
                    else -> gitDate(row.updated)
                },row.doc,formatted=true)
                if (row.deleted || row.hidden) {
                    addButton(body,if(row.gone) "恢复为新笔记" else "恢复显示并撤回删除",true) {
                        confirm("恢复这篇笔记？","如果仓库中已删除，将使用新路径保存副本并参加同步。","恢复") {
                            modify { it.unhideOrRecover(pageId,row.revision) }
                        }
                    }
                } else {
                    addButton(body,"编辑正文",true) {
                        val open={ startActivity(gitIntent(GitEditorActivity::class.java,libraryId,pageId)) }
                        if (row.doc.stableId==null) confirm("给这篇笔记添加编号？",
                            "保存时会在 Markdown 文件头中加入 notes_id，方便其他设备在改名后识别。原有文件头字段会保留。","继续编辑",open)
                        else open()
                    }
                }
                if (connected) addButton(body,"版本历史") {
                    startActivity(gitIntent(GitHistoryActivity::class.java,libraryId,pageId))
                }
                addButton(body,"查看 Markdown 原文件") {
                    showNoteDetail(FeedRow(pageId,row.doc.raw,row.updated,"Markdown")) {}
                }
                if (!row.deleted && !row.hidden) {
                    addButton(body,"仅在本机隐藏") {
                        confirm("隐藏这篇笔记？","不会删除仓库内容。已保存的待发修改仍会同步，可从已移除列表找回。","隐藏") {
                            modify { it.setRemoved(pageId,row.revision,true) }
                        }
                    }
                    addButton(body,if(connected) "从所有设备删除" else "移到已移除") {
                        confirm("确认删除？",if(connected) "联网后将从仓库当前版本删除，并同步到其他设备。本机恢复区和 Git 历史仍可能保留原文。"
                            else "原文将移到这个库的已移除列表，可从那里恢复。","确认删除") {
                            modify { it.setRemoved(pageId,row.revision,false) }
                        }
                    }
                }
            }
        }
    }
    private fun showConflict(note: GitNote, clash: GitConflict) {
        body.addView(mdLabel("需要处理 · ${clash.kind.label}",16f,bold=true).apply { setTextColor(palette.attention) })
        val headerChanged=clash.remote?.let { note.doc.raw.take(note.doc.front.offset)!=it.raw.take(it.front.offset) } == true
        markdownPreview(body,if (note.deleted) "本机要求删除 · 原文" else "本机版本",note.doc,raw=headerChanged)
        markdownPreview(body,if (clash.remote==null) "仓库已删除或移动" else "仓库版本",clash.remote,raw=headerChanged)
        if (note.base!=null) addButton(body,"查看上次一致版本") {
            showNoteDetail(FeedRow(pageId,note.base.raw,0,"共同基础版本")) {}
        }
        if (clash.kind==Clash.BLOCKED) {
            body.addView(mdLabel("请在电脑检查重复的 notes_id、路径、文件格式或大小，再刷新。本机版本可独立另存。",14f,true),paddingAbove())
            addButton(body,"另存本机副本") {
                confirm("另存副本？","新副本会自动参加同步。原文件继续暂停，等待在电脑核对。","另存") {
                    modify { it.transaction { it.addCopy(note.doc) } }
                }
            }
            return
        }
        body.addView(mdLabel("解决前的版本会留在本机恢复区。下次同步还会核对仓库是否再次变化。",14f,true),paddingAbove())
        addButton(body,if (clash.remote==null) "保留本机副本，接受远端删除" else "保留两份",true) {
            choose(note,GitChoice.BOTH,"在仓库版以外另存一份本机内容，使用全新编号和路径。")
        }
        if (clash.kind!=Clash.IDENTITY) {
            addButton(body,"手动合并") {
                startActivity(gitIntent(GitEditorActivity::class.java,libraryId,pageId).putExtra("merge",true))
            }
            addButton(body,if (note.deleted) "确认删除仓库版本" else "采用本机版本") {
                choose(note,GitChoice.LOCAL,if (note.deleted) "同步后删除这篇仓库笔记。" else "下次同步会将本机内容提交到仓库。")
            }
        }
        addButton(body,if (clash.remote==null) "接受删除" else "采用仓库版本") {
            choose(note,GitChoice.REMOTE,"本机跟随仓库版本。原本机内容保留在恢复区。")
        }
    }
    private fun choose(row: GitNote, how: GitChoice, description: String) {
        confirm("确认处理？",description,"确认") { modify { it.resolve(row.key,row.revision,how) } }
    }
    private fun modify(change: (GitStore)->Unit) {
        if (busy) return
        busy=true
        val app=applicationContext
        val id=libraryId
        background(failed={ busy=false;message(it.explain());reload() },task={
            GitStore(app,id).use(change)
            gitChanges.publish()
            scheduleGit(app,id)
        }) { message("本机已更新"); finish() }
    }
}
