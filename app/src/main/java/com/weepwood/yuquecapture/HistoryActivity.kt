package com.weepwood.yuquecapture

import android.app.Activity
import android.os.Bundle
import android.widget.*

class HistoryActivity : Activity() {
    private var page=1
    private var generation=0
    private var loading=false
    private val seen=mutableSetOf<Long>()
    private lateinit var cloud: LinearLayout
    private lateinit var local: LinearLayout
    private lateinit var status: TextView
    private lateinit var more: Button
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val root=column(); setContentView(root); insets(root)
        root.addView(label("小记历史",26f))
        val refresh=Button(this).apply { text="刷新" }; root.addView(refresh)
        status=label("读取本地记录…",14f); root.addView(status)
        val scroll=ScrollView(this)
        val content=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
        content.addView(label("本地记录（最近 200 条）",18f))
        local=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }; content.addView(local)
        content.addView(label("语雀小记",18f))
        cloud=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }; content.addView(cloud)
        more=Button(this).apply { text="加载更多"; isEnabled=false }; content.addView(more)
        scroll.addView(content); root.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        refresh.setOnClickListener { load(true) }; more.setOnClickListener { load(false) }
        load(true)
    }
    private fun load(reset: Boolean) {
        if(loading && !reset) return
        loading=true
        if(reset) { generation++; page=1; seen.clear(); cloud.removeAllViews() }
        val requestGeneration=generation
        val requested=page
        more.isEnabled=false
        status.text="读取中…"
        io.execute {
            val rows=runCatching { Store(applicationContext).use { it.list() } }
            runOnUiThread {
                if(isDestroyed || generation!=requestGeneration) return@runOnUiThread
                local.removeAllViews()
                if(rows.isFailure) local.addView(label("本地读取失败，请刷新"))
                rows.getOrNull()?.forEach {
                    val state=when(it.state) { "sent"->"已同步"; "pending"->"待同步"; "sending"->"同步中"; "blocked"->"请求被拒绝"; else->"结果不确定，请在语雀核对，勿重复提交" }
                    local.addView(label(state,12f)); local.addView(label(it.body))
                }
            }
        }
        networkIo.execute {
            val result=runCatching { val token=TokenVault(applicationContext).read() ?: error("未连接语雀"); YuqueApi(token).list(requested) }
            runOnUiThread {
                if(isDestroyed || generation!=requestGeneration || page!=requested) return@runOnUiThread
                loading=false
                val data=result.getOrNull()
                if(data!=null) {
                    data.notes.filter { seen.add(it.id) }.forEach { cloud.addView(label(it.created,12f)); cloud.addView(label(it.body)) }
                    status.text="已读取第 $requested 页"
                    page++; more.isEnabled=data.more
                } else { status.text="云端读取失败或尚未连接；本地记录仍可用"; more.isEnabled=true }
            }
        }
    }
}
