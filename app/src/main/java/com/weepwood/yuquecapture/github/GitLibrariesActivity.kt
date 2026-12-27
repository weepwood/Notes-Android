package com.weepwood.yuquecapture

import android.content.Intent
import android.os.Bundle
import android.widget.LinearLayout

internal class GitLibrariesActivity : GitWindow() {
    private lateinit var body: LinearLayout
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        body=showForm("笔记库")
    }

    override fun refreshView() {
        val catalogue=GitLibraries(this)
        val selected=catalogue.default()
        body.removeAllViews()
        body.addView(mdLabel("每个库独立保存笔记和草稿。默认库用于启动、快捷记录和系统分享。",14f,true))
        val old=columnCard(body,"本机小记与语雀"+if (selected==null) " · 默认" else "",
            "保留原有小记、语雀同步和加密备份。")
        addButton(old,"打开小记") {
            startActivity(Intent(this,HistoryActivity::class.java).setAction(LIBRARY_YUQUE)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            finish()
        }
        if (selected!=null) addButton(old,"设为默认库") { change(null) }
        for ((id,title) in catalogue.all().entries.sortedBy { it.value }) {
            val card=columnCard(body,title+if (selected==id) " · 默认" else "")
            addButton(card,"打开笔记库",true) { showLibrary(id) }
            if (selected!=id) addButton(card,"设为默认库") { change(id) }
            addButton(card,"同步与备份") { startActivity(gitIntent(GitSettingsActivity::class.java,id)) }
        }
        val create=columnCard(body,"添加笔记库","新库留空。连接 GitHub 不会把已有小记发到仓库。")
        addButton(create,"连接 GitHub 私有仓库",true) {
            startActivity(Intent(this,GitConnectActivity::class.java))
        }
        addButton(create,"新建本机 Markdown 库") {
            background(task={ GitLibraries(applicationContext).createLocal() }) { showLibrary(it) }
        }
    }
    private fun change(id: String?) {
        val label=id?.let { GitLibraries(this).all()[it] } ?: "本机小记与语雀"
        confirm("更改默认库？","今后打开应用、桌面组件、快捷入口和系统分享将使用 $label。已有笔记和草稿不会搬移。","设为默认") {
            background(task={ GitLibraries(applicationContext).choose(id) }) { message("已更改默认库") }
        }
    }
}
