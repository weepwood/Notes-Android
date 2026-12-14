package com.weepwood.yuquecapture

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.graphics.Typeface
import android.view.Gravity
import android.widget.*
import android.view.View
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Read-only cloud comparison; the only mutation is an explicitly confirmed local ID binding. */
class ReconcileActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var list: LinearLayout
    private lateinit var more: Button
    private var local: LocalNote? = null
    private var page = 1
    private var busy = false
    private val removedMode get() = intent.getBooleanExtra("removed",false)
    private val seen = hashSetOf<Long>()
    private fun label(value: String, size: Float = 14f, muted: Boolean = false) = TextView(this).apply {
        text = value; textSize = size; setTextColor(if(muted) palette.muted else palette.text)
        setLineSpacing(dp(3).toFloat(),1f)
    }
    private fun time(value: Long) = if(value <= 0) "时间未知" else
        Instant.ofEpochMilli(value).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
    private fun card(title: String, body: String, footer: String): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = designRounded(palette.card)
        setPadding(dp(16),dp(16),dp(16),dp(16))
        addView(label(title,15f).apply { setTypeface(null,Typeface.BOLD) })
        addView(label(body,16f).apply {
            maxLines=6; ellipsize=android.text.TextUtils.TruncateAt.END
            setPadding(0,dp(8),0,dp(8))
        })
        addView(label(footer,12f,true))
    }
    private fun append(view: View) {
        list.addView(view,LinearLayout.LayoutParams(-1,-2).apply { bottomMargin=dp(12) })
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setBackgroundColor(palette.background) }
        setContentView(root); insets(root,0)
        val header=LinearLayout(this).apply { gravity=Gravity.CENTER_VERTICAL; setPadding(dp(8),dp(8),dp(12),dp(8)) }
        header.addView(ImageButton(this).apply {
            contentDescription="返回"; setImageResource(R.drawable.ic_back); setColorFilter(palette.text)
            background=designRipple(android.graphics.Color.TRANSPARENT,24); setOnClickListener { finish() }
        },LinearLayout.LayoutParams(dp(48),dp(48)))
        header.addView(label(if(removedMode) "已移除的本地记录" else "核对同步结果",24f).apply { setTypeface(null,Typeface.BOLD) },LinearLayout.LayoutParams(0,-2,1f))
        root.addView(header)
        val content=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setPadding(dp(12),0,dp(12),dp(16)) }
        root.addView(ScrollView(this).apply { addView(content) },LinearLayout.LayoutParams(-1,0,1f))
        status=label("正在读取本地记录…",14f,true)
        content.addView(status)
        list=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setPadding(0,dp(12),0,0) }
        content.addView(list)
        more=designAction("加载下一页",false) { loadPage() }
        more.visibility=View.GONE
        content.addView(more,LinearLayout.LayoutParams(-1,dp(48)))
        val id=intent.getStringExtra("local_id")
        if(id==null) {
            showUnresolved()
            return
        }
        io.execute {
            val note=runCatching { Store(applicationContext).use { it.find(id) } }.getOrNull()
            runOnUiThread {
                if(isDestroyed || isFinishing) return@runOnUiThread
                if(note==null || note.state!="uncertain") { status.text="记录已处理或不存在"; return@runOnUiThread }
                local=note
                append(card("本地待核对",note.body,time(note.created)).apply {
                    addView(designAction("移除本地记录",false) {
                        confirmLocalRemoval(note.id,note.state) { finish() }
                    },LinearLayout.LayoutParams(-1,dp(48)).apply { topMargin=dp(8) })
                })
                status.text=diagnosticLabel(note.diagnostic,note.failureCode)+(note.responseShape?.let { "\n响应结构：$it" } ?: "")+"\n请从语雀选择已经存在的对应小记。相似正文仅供参考；找不到不代表上传失败。"
                if(note.receiptId!=null) lookupReceipt(note.receiptId) else loadPage()
            }
        }
    }
    private fun showUnresolved() {
        io.execute {
            val result=runCatching { Store(applicationContext).use { if(removedMode) it.removedNotes() else it.uncertainNotes() } }
            runOnUiThread {
                if(isDestroyed || isFinishing) return@runOnUiThread
                list.removeAllViews()
                val rows=result.getOrNull()
                status.text=if(removedMode) {
                    if(rows==null) "读取失败" else "${rows.size} 条本地保留记录 · 不参与上传，云端恢复可重新显示"
                } else when {
                    rows==null -> "读取待核对记录失败"
                    rows.isEmpty() -> "没有待核对的小记"
                    else -> "${rows.size} 条待核对 · 选择小记查看云端对应记录"
                }
                rows.orEmpty().forEach { note ->
                    if(removedMode) {
                        val reason=when(note.state) { "remote_deleted" -> "云端已删除"; "remote_missing" -> "云端不存在或不可访问"; else -> "手动移除 · 仅本地" }
                        append(card(reason,note.body,time(note.created)).apply {
                            addView(designAction("查看完整正文",false) {
                                AlertDialog.Builder(this@ReconcileActivity).setTitle(reason).setMessage(note.body)
                                    .setPositiveButton("关闭",null).show()
                            },LinearLayout.LayoutParams(-1,dp(48)))
                            if(canRemoveLocal(note.state)) addView(designAction("停止跟踪此本地记录",false) {
                                confirmLocalRemoval(note.id,note.state) { showUnresolved() }
                            },LinearLayout.LayoutParams(-1,dp(48)))
                        })
                    } else append(card("待核对",note.body,time(note.created)+" · "+diagnosticLabel(note.diagnostic,note.failureCode)).apply {
                        setOnClickListener {
                            startActivity(Intent(this@ReconcileActivity,ReconcileActivity::class.java).putExtra("local_id",note.id))
                        }
                    })
                }
            }
        }
    }
    override fun onResume() {
        super.onResume()
        if(::status.isInitialized && intent.getStringExtra("local_id")==null) showUnresolved()
    }

    private fun lookupReceipt(id: Long) {
        if(busy) return
        busy=true; more.visibility=View.VISIBLE; more.isEnabled=false; more.text="正在核验响应中的小记 ID…"
        networkIo.execute {
            val result=runCatching { api().detail(id) }
            runOnUiThread {
                if(isDestroyed || isFinishing) return@runOnUiThread
                busy=false
                result.getOrNull()?.let { candidate ->
                    if(seen.add(candidate.id)) append(card("服务端返回的小记 ID · 优先核对",candidate.body,time(candidate.created)).apply {
                        setOnClickListener { compare(candidate.id) }
                    })
                }
                loadPage()
            }
        }
    }
    private fun api()=YuqueApi(checkNotNull(TokenVault(applicationContext).read()) { "未连接语雀" })
    private fun loadPage() {
        if(busy || local==null) return
        busy=true; more.isEnabled=false; more.visibility=View.VISIBLE; more.text="正在读取语雀…"
        val requested=page
        networkIo.execute {
            val result=runCatching { api().list(requested) }
            runOnUiThread {
                if(isDestroyed || isFinishing) return@runOnUiThread
                busy=false; more.isEnabled=true
                val data=result.getOrNull()
                if(data==null) { more.text="读取失败 · 重试"; return@runOnUiThread }
                val note=local ?: return@runOnUiThread
                val rows=data.notes.filter { seen.add(it.id) }.sortedWith(
                    compareByDescending<CloudNote> { it.body.trim()==note.body.trim() }
                        .thenBy { if(it.created>0) kotlin.math.abs(it.created-note.created) else Long.MAX_VALUE })
                for(candidate in rows) {
                    val exact=candidate.body.trim()==note.body.trim()
                    append(card(if(exact) "正文一致 · 请核对" else "云端候选",candidate.body,time(candidate.created)).apply {
                        setOnClickListener { compare(candidate.id) }
                    })
                }
                page++
                more.text=if(data.more) "加载下一页" else "已到列表末尾 · 未找到也不要重复上传"
                more.isEnabled=data.more
                if(rows.isEmpty() && data.more) more.text="本页无新候选 · 继续查找"
            }
        }
    }
    private fun compare(id: Long) {
        if(busy) return
        val note=local ?: return
        busy=true
        status.text="正在获取云端完整正文…"
        networkIo.execute {
            val result=runCatching { api().detail(id) }
            runOnUiThread {
                if(isDestroyed || isFinishing) return@runOnUiThread
                busy=false
                val candidate=result.getOrNull()
                if(candidate==null) { status.text="无法读取云端详情，请重试"; return@runOnUiThread }
                status.text="请核对两份正文与时间，再确认关联。"
                val compare=LinearLayout(this).apply {
                    orientation=LinearLayout.VERTICAL; setPadding(dp(20),dp(8),dp(20),dp(16))
                    addView(label("本地 · "+time(note.created),14f,true))
                    addView(label(note.body,16f).apply { setTextIsSelectable(true) })
                    addView(label("语雀 · "+time(candidate.created),14f,true).apply { setPadding(0,dp(20),0,0) })
                    addView(label(candidate.body,16f).apply { setTextIsSelectable(true) })
                    addView(label("确认后仅关联本地记录与此远端 ID，保留本地原文，不发送、不删除语雀内容。",13f,true).apply { setPadding(0,dp(16),0,0) })
                }
                AlertDialog.Builder(this).setTitle("确认是同一条小记？")
                    .setView(ScrollView(this).apply { addView(compare) })
                    .setNegativeButton("取消",null)
                    .setPositiveButton("确认关联") { _,_ -> confirm(note,candidate) }.show()
            }
        }
    }
    private fun confirm(note: LocalNote,candidate: CloudNote) {
        if(busy) return
        busy=true; more.isEnabled=false
        status.text="正在核验并关联…"
        networkIo.execute {
            val result=runCatching {
                val latest=api().detail(candidate.id)
                check(latest.body==candidate.body && latest.created==candidate.created) { "Cloud changed" }
                Store(applicationContext).use { it.confirmUncertain(note.id,candidate.id) }
            }
            runOnUiThread {
                if(isDestroyed || isFinishing) return@runOnUiThread
                busy=false
                if(result.getOrDefault(false)) {
                    Toast.makeText(this,"已关联 · 未重新上传",Toast.LENGTH_SHORT).show()
                    finish()
                } else {
                    status.text="未关联：记录状态已变化、远端已关联其他小记或网络异常。请重新核对。"
                    more.isEnabled=true
                }
            }
        }
    }
}
