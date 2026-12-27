package com.weepwood.yuquecapture

import android.app.Activity
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.TextView
import java.time.Instant

/** Per-file history is read at an immutable tip. Recovery becomes a normal new revision. */
internal class GitHistoryActivity : Activity() {
    private lateinit var body: LinearLayout
    private lateinit var info: TextView
    private var generation=0
    private var multiplePaths=false
    private fun startPage() {
        generation++
        body.removeAllViews()
        info=notice(body)
    }
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        body=showForm("版本历史")
        showPaths()
    }
    private fun showPaths() {
        startPage()
        background(task={
            GitStore(applicationContext,libraryId).use { s ->
                val doc=checkNotNull(s.read(pageId)).doc
                (listOf(doc.path)+s.paths(pageId)).distinct()
            }
        }) { paths ->
            body.addView(mdLabel("按本机已知路径查看记录。更早的改名可能仅在 GitHub 历史中可见。",14f,true))
            for (path in paths) addButton(body,path) { versions(path,null,1) }
            multiplePaths=paths.size>1
            if (!multiplePaths) versions(paths.first(),null,1)
        }
    }
    private fun <T> remote(task: (GitStore,GitRepository,GitRepo,String)->T, done: (T)->Unit) {
        val token=++generation
        info.report("正在核对仓库与历史…")
        background(gitNetwork,failed={ if (token==generation) info.report(it.explain()) },task={
            withGitLock(libraryId) {
                GitStore(applicationContext,libraryId).use { store ->
                    val epoch=checkNotNull(store.get("epoch"))
                    val api=store.connection(epoch)
                    val repo=checkNotNull(store.binding())
                    val tip=api.verify(repo)
                    val tree=api.tree(repo,tip)
                    gitRequire(tree.marker==store.get("vault"),GitIssue.CHANGED)
                    store.get("head")?.let { api.descendant(repo,it,tip) }
                    val result=task(store,api,repo,tip)
                    store.guard(epoch)
                    result
                }
            }
        }) {
            if (token==generation) { info.report("");done(it) }
        }
    }
    private fun versions(path: String, anchor: String?, page: Int) {
        startPage()
        body.addView(mdLabel(path,14f,true))
        if (multiplePaths) addButton(body,"查看其他已知路径") { showPaths() }
        remote({ _,api,r,head ->
            val tip=anchor ?: head
            api.descendant(r,tip,head)
            tip to api.versions(r,tip,path,page)
        }) { (tip,rows) ->
            if (rows.isEmpty()) info.report("这里还没有更多已提交版本")
            for (row in rows) {
                val stamp=runCatching { noteTime(Instant.parse(row.date).toEpochMilli(),false) }.getOrDefault(row.date)
                addButton(body,"$stamp   ·   ${row.commit.take(9)}") { compare(row,tip,page) }
            }
            if (page>1) addButton(body,"较新记录") { versions(path,tip,page-1) }
            if (rows.size==50) addButton(body,"更早记录") { versions(path,tip,page+1) }
        }
    }
    private fun compare(entry: GitVersion, anchor: String, page: Int) {
        startPage()
        addButton(body,"返回版本列表") { versions(entry.path,anchor,page) }
        remote({ store,api,r,tip ->
            api.descendant(r,anchor,tip)
            val row=checkNotNull(store.read(pageId))
            val historical=api.version(r,entry)
            Triple(row,historical,store.get("head")==tip)
        }) { (current,old,latest) ->
            if (old==null) {
                info.report("此提交中该路径不存在或已移动。请查看较早的版本。")
                return@remote
            }
            if (old.stableId!=null && old.stableId!=current.doc.stableId) {
                info.report("相同路径属于另一篇笔记，不能恢复到这里。")
                return@remote
            }
            val headerChanged=old.raw.take(old.front.offset)!=current.doc.raw.take(current.doc.front.offset)
            markdownPreview(body,"选中的版本 · ${entry.commit.take(9)}",old,raw=headerChanged)
            markdownPreview(body,"当前版本",current.doc,raw=headerChanged)
            when {
                current.pending || current.conflict!=null || current.deleted || !latest ->
                    info.report("请先完成同步并核对本机修改，再恢复历史版本。")
                old.raw==current.doc.raw -> info.report("此版本与当前正文一致")
                else -> addButton(body,"恢复为新版本",true) {
                    confirm("恢复这篇笔记？","只恢复所选笔记。新版本将作为一次新的提交，其他文件和旧历史保持不变。","恢复") {
                        background(task={
                            GitStore(applicationContext,libraryId).use { it.restoreVersion(pageId,current.revision,old) }
                            afterGitChange(libraryId)
                        }) { message("已在本机恢复，等待同步");finish() }
                    }
                }
            }
        }
    }
}
