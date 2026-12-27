package com.weepwood.yuquecapture

import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.TextView

internal class GitSettingsActivity : GitWindow() {
    private lateinit var body: LinearLayout
    private var generation=0
    private var busy=false
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        body=showForm("同步与备份")
    }
    override fun refreshView() {
        if (busy) return
        val n=++generation
        background(task={ GitStore(applicationContext,libraryId).use { it.status() } }) { status ->
            if (n==generation && !busy) render(status)
        }
    }
    private fun render(state: LibraryStatus) {
        body.removeAllViews()
        val id=libraryId
        val r=state.repo
        val counts=state.counts
        val active=GitWorker.running(id)
        val detail=if (r==null) "独立保存到本机，不会进入语雀或 GitHub 队列。" else buildString {
            appendLine("${r.fullName} · ${r.branch} · notes/")
            appendLine("上次完整检查  ${state.last}")
            append("待发 ${counts.waiting}   冲突 ${counts.conflicts}   超限 ${counts.oversize}   跳过 ${state.skipped}")
            state.commit?.let { append("\n上次提交  ${it.take(10)}") }
            if (state.nextTry>System.currentTimeMillis()) append("\n下次可重试  ${gitDate(state.nextTry)}")
        }
        val sync=columnCard(body,state.headline(active),detail)
        if (r!=null) {
            if (state.paused && state.issue!=null)
                sync.addView(mdLabel(state.issue.hint,14f).apply { setTextColor(palette.attention) },paddingAbove())
            if (state.skipped>0) sync.addView(mdLabel("有非 Markdown、无效路径、过大或格式不兼容的文件，已原样保留在仓库。",13f,true),paddingAbove())
            if (counts.oversize>0) sync.addView(mdLabel("单篇含文件头超过 1 MiB 暂不上传。请拆分正文，或先导出备份。",13f,true),paddingAbove())
            if (!state.disconnected) {
                if (state.paused) {
                    addButton(sync,"恢复同步",true) {
                        perform {
                            it.transaction {
                                gitRequire(it.get("credential")!=null && it.get("refreshing")==null,GitIssue.LOGIN)
                                it.put("paused",null)
                                it.put("problem",null)
                            }
                            scheduleGit(applicationContext,id,true)
                        }
                    }
                } else {
                    addButton(sync,"立即同步",true) {
                        scheduleGit(applicationContext,id,true)
                        message("同步已安排，联网后执行")
                    }.isEnabled=!active
                    addButton(sync,"暂停同步") {
                        perform { it.pause(false); GitWorker.cancel(applicationContext,id) }
                    }
                }
                if (state.batch!=null && !active && !state.paused) addButton(sync,"核对上次提交") { checkPending(state.batch) }
            }
            if (counts.conflicts>0) addButton(sync,"处理冲突（${counts.conflicts}）") { openMode(2) }
            val access=columnCard(body,"GitHub 授权",
                if (state.disconnected) "已清除这台设备上的凭据。本机原文和未核对的提交均保留。"
                else "访问范围由 GitHub 管理。私有仓库中的普通 Markdown 和历史版本对获准的人与应用可见。")
            addButton(access,"查看 GitHub 仓库") { external(r.url) }
            addButton(access,"重新连接原仓库") {
                startActivity(Intent(this,GitConnectActivity::class.java).putExtra("reconnect",id))
            }
            addButton(access,"在 GitHub 管理授权") {
                external(if (r.installation==0L) "https://github.com/settings/personal-access-tokens" else "https://github.com/settings/installations")
            }
            if (!state.disconnected) addButton(access,"断开此设备") {
                confirm("断开 GitHub 连接？",
                    "停用后台任务并清除这个库的本机凭据。已发送的请求仍可能成功，本机笔记和待发改动保留。要彻底撤销授权请前往 GitHub。","断开") {
                    perform { it.pause(true); GitWorker.cancel(applicationContext,id) }
                }
            }
        }
        val local=columnCard(body,"本机数据","可选复制原有小记，不改变原库状态。恢复备份只写入本机恢复区。")
        addButton(local,"从本机小记选择复制") { chooseSource() }
        if (r!=null) addButton(local,"从本机 Markdown 库复制") { chooseLocalLibrary() }
        addButton(local,"加密备份与恢复") { startActivity(gitIntent(ArchiveActivity::class.java,id)) }
        addButton(local,"查看已移除的笔记") { openMode(3) }
        addButton(local,"查看本机恢复区") { openMode(4) }
        val catalog=GitLibraries(this)
        val isDefault=catalog.default()==id
        val target=columnCard(body,"默认记录位置",if (isDefault) "本库用于启动、桌面组件和系统分享。" else "当前库不是默认记录位置。")
        if (!isDefault) addButton(target,"将本库设为默认") {
            confirm("更改默认记录位置？","今后启动应用、快捷记录和分享使用当前库。已有笔记和草稿保持原位。","设为默认") {
                perform { catalog.choose(id) }
            }
        }
        addButton(target,"切换或添加笔记库") { openLibraries() }
    }

    private fun openMode(mode: Int) {
        startActivity(gitIntent(GitHomeActivity::class.java,libraryId).putExtra("mode",mode))
    }

    private fun perform(executor: java.util.concurrent.Executor=gitDisk,task: (GitStore)->Unit) {
        if (busy) return
        busy=true
        background(executor,failed={ busy=false; message(it.explain());refreshView() },task={
            GitStore(applicationContext,libraryId).use(task)
            gitChanges.publish()
        }) { busy=false;refreshView() }
    }

    private fun checkPending(expected: String) {
        if (busy) return
        busy=true
        background(gitNetwork,failed={ busy=false;message(it.explain());refreshView() },task={
            withGitLock(libraryId) {
                GitStore(applicationContext,libraryId).use { s ->
                    val batch=checkNotNull(s.frozen())
                    check(batch.id==expected)
                    val r=checkNotNull(s.binding())
                    val epoch=checkNotNull(s.get("epoch"))
                    val api=s.connection(epoch)
                    val tip=api.verify(r)
                    val receipt=api.checkReceipt(r,batch,tip)
                    s.guard(epoch)
                    if (receipt!=null) {
                        s.acknowledge(epoch,batch,receipt)
                        scheduleGit(applicationContext,libraryId,true)
                        null
                    } else {
                        val tree=api.tree(r,tip)
                        gitRequire(tree.marker==s.get("vault") || batch.marker!=null && tree.marker==null,GitIssue.CHANGED)
                        s.guard(epoch)
                        epoch to buildString {
                            appendLine("批次 ${batch.id.take(8)} · 未找到完整回执")
                            appendLine("分支${if (tip==batch.parent) "仍在原版本" else "已经变化"}。请先在 GitHub 确认提交历史。")
                            for (c in batch.changes) {
                                val remote=tree.blobs[c.path]?.oid
                                val state=when {
                                    gitPathKey(c.path) in tree.blocked -> "需核对"
                                    remote==c.doc?.let { digestGitBlob(gitBytes(it.raw)) } -> "结果一致"
                                    remote==null -> "仓库未见"
                                    else -> "版本不同"
                                }
                                appendLine("$state · ${c.path}")
                            }
                            append("确认后将解除待核对标记，从当前分支重新比较。缺少的修改可能再次提交，冲突会保留。")
                        }
                    }
                }
            }
        }) { report ->
            busy=false
            if (report==null) { message("已核对提交"); refreshView() }
            else confirm("重新比较前请确认",report.second,"已核对，重新比较") {
                perform(gitNetwork) { s ->
                    withGitLock(libraryId) {
                        s.transaction {
                            s.guard(report.first)
                            s.releaseBatch(expected)
                            s.put("problem",null)
                        }
                        scheduleGit(applicationContext,libraryId,true)
                    }
                }
            }
        }
    }

    private fun chooseSource() {
        background(task={ LocalArchiveRepository.snapshot(applicationContext) }) { items ->
            if (items.isEmpty()) { message("当前没有可复制的本机小记"); return@background }
            val labels=mapOf("sent" to "已发","pending" to "待发","sending" to "发送中","uncertain" to "待核对",
                "blocked" to "被拒","restored" to "仅本机","draft" to "草稿","queued" to "暂存分享")
            val choices=items.map {
                "［${labels[it.state] ?: "已移除"}］${it.body.trim().replace('\n',' ').take(55)}"
            }.toTypedArray()
            val chosen=BooleanArray(items.size)
            AlertDialog.Builder(this).setTitle("仅复制勾选的本机原文")
                .setMultiChoiceItems(choices,chosen) { _,index,value -> chosen[index]=value }
                .setPositiveButton("预览") { _,_ ->
                    val selected=items.filterIndexed { index,_ -> chosen[index] }
                    if (selected.isEmpty()) { message("未选择笔记"); return@setPositiveButton }
                    val count=selected.count { it.state!="sent" }
                    val tooLarge=selected.count { gitBytes(it.body).size>GIT_FILE_LIMIT-120 }
                    val dest=GitLibraries(this).all()[libraryId]
                    confirm("复制到 $dest？",
                        "已选 ${selected.size} 篇，其中 $count 篇不是已发记录，约 $tooLarge 篇可能超过上传限制。" +
                        "\n\n原文和原队列不变。相同来源及内容会跳过。目标库若连接 GitHub，复制后会以普通 Markdown 自动同步。","确认复制") {
                        importSelected(selected)
                    }
                }.setNegativeButton("取消",null).showFor(this)
        }
    }
    private fun importSelected(items: List<BackupRecord>) {
        background(task={
            val current=LocalArchiveRepository.snapshot(applicationContext).associateBy { it.id }
            if (items.any { current[it.id]!=it }) throw ArchiveProblem("原记录已变化，请重新选择。")
            GitStore(applicationContext,libraryId).use { it.copyIntoLibrary(items) }.also {
                gitChanges.publish()
                scheduleGit(applicationContext,libraryId)
            }
        }) { report -> message("本机新增 ${report.added} 篇，跳过 ${report.skipped} 篇") }
    }

    private fun chooseLocalLibrary() {
        background(task={
            val app=applicationContext
            GitLibraries(app).all().filter { (id,_) ->
                id!=libraryId && GitStore(app,id).use { it.get("local")=="1" && it.binding()==null }
            }.entries.sortedBy { it.value }
        }) { choices ->
            when (choices.size) {
                0 -> message("没有其他本机 Markdown 库")
                1 -> chooseMarkdown(choices.first().key,choices.first().value)
                else -> AlertDialog.Builder(this).setTitle("选择本机来源库")
                    .setItems(choices.map { it.value }.toTypedArray()) { _,i ->
                        chooseMarkdown(choices[i].key,choices[i].value)
                    }.setNegativeButton("取消",null).showFor(this)
            }
        }
    }

    private fun chooseMarkdown(source: String,title: String) {
        background(task={ GitStore(applicationContext,source).use { it.localItems() } }) { items ->
            if (items.isEmpty()) { message("没有可复制的已保存笔记"); return@background }
            val selected=BooleanArray(items.size)
            AlertDialog.Builder(this).setTitle("从 $title 选择")
                .setMultiChoiceItems(items.map { it.label }.toTypedArray(),selected) { _,i,on -> selected[i]=on }
                .setNegativeButton("取消",null)
                .setPositiveButton("预览") { _,_ ->
                    val chosen=items.filterIndexed { i,_ -> selected[i] }
                    if (chosen.isEmpty()) { message("未选择笔记"); return@setPositiveButton }
                    val dest=GitLibraries(this).all()[libraryId]
                    val oversized=chosen.count { it.bytes>GIT_FILE_LIMIT }
                    confirm("复制到 $dest？",
                        "已选 ${chosen.size} 篇，超限 $oversized 篇。仅复制已保存的正文和文件头，使用新编号和新路径，原库保持不变。\n\n" +
                        "重复内容按来源和版本跳过。启用同步时，副本会写入 GitHub 历史。","确认复制") {
                        background(task={
                            GitStore(applicationContext,libraryId).use { it.copyLocalMarkdown(source,chosen) }
                                .also { afterGitChange(libraryId) }
                        }) { message("本机新增 ${it.added} 篇，跳过 ${it.skipped} 篇") }
                    }
                }.showFor(this)
        }
    }
}
