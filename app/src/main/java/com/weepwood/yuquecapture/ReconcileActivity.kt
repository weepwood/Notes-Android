package com.weepwood.yuquecapture

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.graphics.Typeface
import android.widget.*
import android.view.View

/** Read-only cloud comparison; the only mutation is an explicitly confirmed local ID binding. */
class ReconcileActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var list: ListView
    private lateinit var more: Button
    private val adapter = ReviewAdapter()
    private var local: LocalNote? = null
    private val cursor = NotesCursor()
    private var busy = false
    private val removedMode get() = intent.getBooleanExtra("removed",false)
    private val overview get() = intent.getStringExtra("local_id") == null
    private val localRows = arrayListOf<LocalNote>()
    private val candidates = linkedMapOf<Long,ReviewCandidate>()
    private var candidateRows = emptyList<ReviewCandidate>()
    private var priorityId: Long? = null
    private var selectedId: String? = null
    private var nextLocal: Store.ReviewKey? = null
    private var localGeneration = 0
    private class UnboundAccount : IllegalStateException()
    private var requiresConnection = false
    private var returningFromSettings = false
    private var reading = false
    private var detail: ReadingDialog? = null
    private var restoreReading: ReadingAnchor? = null

    private fun removalReason(state: String) = when (state) {
        "remote_deleted" -> "云端已删除"
        "remote_missing" -> "云端不存在或不可访问"
        else -> "手动移除 · 仅本地"
    }

    private fun label(value: String, size: Float = 14f, muted: Boolean = false) = TextView(this).apply {
        text = value; textSize = size; setTextColor(if(muted) palette.muted else palette.text)
        setLineSpacing(dp(3).toFloat(),1f)
    }
    private fun time(value: Long) = noteTime(value,false)

    /** Only visible cards own views; the two action buttons are reused when rows scroll. */
    private inner class CardViews {
        val title = label("",16f).apply { setTypeface(null,Typeface.BOLD) }
        val body = label("",16f).apply {
            maxLines = 6
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0,dp(8),0,dp(8))
        }
        val info = label("",13f,true)
        val read = designAction("查看完整正文",false) {}
        val remove = designAction(if (removedMode) "停止跟踪此本地记录" else "移除本地记录",false) {}
        val restore = designAction("恢复到首页",true) {}
        val card = LinearLayout(this@ReconcileActivity).apply {
            orientation = LinearLayout.VERTICAL
            val padding = dp(NotesDesign.CARD_PADDING)
            setPadding(padding,padding,padding,padding)
            addView(title)
            addView(body)
            addView(info)
            addView(read,actionBlock())
            addView(remove,actionBlock())
            addView(restore,actionBlock())
        }
        val outer = FrameLayout(this@ReconcileActivity).apply {
            setPadding(0,0,0,dp(12))
            addView(card,FrameLayout.LayoutParams(-1,-2))
            tag = this@CardViews
        }

        fun bind(item: Any) {
            val note = item as? LocalNote
            val candidate = item as? ReviewCandidate
            val canOpen = candidate != null || (overview && !removedMode)
            card.background = if (canOpen) designRipple(palette.card) else designRounded(palette.card)
            card.setOnClickListener(null)
            card.isFocusable = canOpen
            card.isClickable = canOpen
            read.visibility = View.GONE
            remove.visibility = View.GONE
            restore.visibility = View.GONE
            if (candidate != null) {
                title.text = when {
                    candidate.id == priorityId -> "服务端返回的小记 ID · 优先核对"
                    candidate.sameText -> "预览文字一致 · 请核对"
                    else -> "云端候选"
                }
                body.text = candidate.preview
                info.text = time(candidate.created)
                card.setOnClickListener { compare(candidate.id) }
                return
            }
            checkNotNull(note)
            val row = FeedRow(note.id,note.body,note.created)
            body.text = row.preview().body
            info.text = time(note.created)
            when {
                !overview -> title.text = "本地待核对"
                removedMode -> {
                    title.text = removalReason(note.state)
                    if (note.state == "discarded") {
                        restore.visibility = View.VISIBLE
                        restore.setOnClickListener { confirmRestore(note.id) }
                    }
                }
                else -> {
                    title.text = "待核对"
                    info.text = listOf(time(note.created),diagnosticLabel(note.diagnostic,note.failureCode)).joinToString(" · ")
                    card.setOnClickListener {
                        selectedId = note.id
                        startActivity(Intent(this@ReconcileActivity,ReconcileActivity::class.java).putExtra("local_id",note.id))
                    }
                    return
                }
            }
            read.visibility = View.VISIBLE
            read.setOnClickListener { readOriginal(note.id,note.state,title.text.toString()) }
            if (canRemoveLocal(note.state)) {
                remove.visibility = View.VISIBLE
                remove.setOnClickListener {
                    confirmLocalRemoval(note.id,note.state) {
                        if (overview) refreshOne(note.id) else finish()
                    }
                }
            }
        }
    }

    /** A recycled card may hold only a preview. Never hand its text to the clipboard. */
    private fun readOriginal(id: String, state: String, reason: String, anchor: ReadingAnchor? = null) {
        if (reading || detail?.isShowing == true) return
        reading = true
        io.execute {
            val result = runCatching { Store(applicationContext).use { it.find(id) } }
            runOnUiThread {
                reading = false
                if (isDestroyed || isFinishing || !hasWindowFocus()) return@runOnUiThread
                restoreReading = null
                val full = result.getOrNull()
                if (full == null || full.state != state) {
                    val message = if (result.isFailure) "读取原文失败，请重试" else "记录状态已变化，请重新查看"
                    Toast.makeText(this,message,Toast.LENGTH_SHORT).show()
                    if (result.isSuccess && overview) refreshOne(id)
                    return@runOnUiThread
                }
                detail = showNoteDetail(FeedRow(id,full.body,full.created,status = reason),anchor) {}.also { dialog ->
                    dialog.setOnDismissListener { if (detail === dialog) detail = null }
                }
            }
        }
    }

    override fun onDestroy() {
        detail?.dismiss()
        super.onDestroy()
    }

    private fun confirmRestore(id: String) {
        AlertDialog.Builder(this).setTitle("恢复到首页？")
            .setMessage("恢复为仅本机的小记，保留原文和记录时间，不会重新上传或修改语雀中的内容。")
            .setNegativeButton("取消",null)
            .setPositiveButton("恢复到首页") { _,_ ->
                io.execute {
                    val result = runCatching { Store(applicationContext).use { it.restoreLocal(id) } }
                    runOnUiThread {
                        if (isDestroyed || isFinishing) return@runOnUiThread
                        val message = when {
                            result.isFailure -> "恢复失败，请稍后重试"
                            result.getOrNull() == true -> "已恢复到首页 · 仅本机"
                            else -> "记录状态已变化"
                        }
                        Toast.makeText(this,message,Toast.LENGTH_SHORT).show()
                        if (result.isSuccess) refreshOne(id)
                    }
                }
            }.showFor(this)
    }

    private inner class ReviewAdapter : BaseAdapter() {
        override fun getCount(): Int = if (overview) localRows.size else if (local == null) 0 else 1 + candidateRows.size
        override fun getItem(position: Int): Any = when {
            overview -> localRows[position]
            position == 0 -> checkNotNull(local)
            else -> candidateRows[position-1]
        }
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: android.view.ViewGroup): View {
            val holder = convertView?.tag as? CardViews ?: CardViews()
            holder.bind(getItem(position))
            return holder.outer
        }
    }

    private data class LocalAnchor(val key: String,val position: Int,val offset: Int)
    private data class LocalWindow(val rows: List<LocalNote>,val next: Store.ReviewKey?,
                                   val selected: String?, val anchor: LocalAnchor?)
    private class Retained(val page: LocalWindow?, val reading: ReadingAnchor?)

    private fun localAnchor(): LocalAnchor? {
        val index = list.firstVisiblePosition - list.headerViewsCount
        val row = localRows.getOrNull(index) ?: return null
        return LocalAnchor(row.id,index,list.getChildAt(0)?.top ?: 0)
    }

    override fun onRetainNonConfigurationInstance(): Any {
        val page = if (overview && localRows.isNotEmpty())
            LocalWindow(localRows.toList(),nextLocal,selectedId,localAnchor()) else null
        return Retained(page,detail?.retain() ?: restoreReading)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        val saved = restoreReading ?: return
        if (!hasFocus || isDestroyed || isFinishing) return
        if (!overview && saved.key == intent.getStringExtra("local_id"))
            readOriginal(saved.key,"uncertain","本地待核对",saved)
        else {
            val note = localRows.firstOrNull { it.id == saved.key } ?: return
            readOriginal(note.id,note.state,removalReason(note.state),saved)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val previous = lastNonConfigurationInstance as? Retained
        restoreReading = previous?.reading
        val root = LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setBackgroundColor(palette.background) }
        setContentView(root)
        insets(root,0)
        root.addView(pageHeader(if (removedMode) "已移除的本地记录" else "核对同步结果"))
        status = label("正在读取本地记录…",14f,true).apply {
            setPadding(dp(4),dp(4),dp(4),dp(12))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val id = intent.getStringExtra("local_id")
        more = designAction("加载下一页",false) {
            when {
                id == null -> showUnresolved(nextLocal)
                requiresConnection -> {
                    returningFromSettings = true
                    startActivity(Intent(this,SettingsActivity::class.java))
                }
                else -> loadPage()
            }
        }
        more.visibility = View.GONE
        list = ListView(this).apply {
            val margin = dp(NotesDesign.PAGE_MARGIN)
            setPadding(margin,0,margin,dp(24))
            divider = null
            dividerHeight = 0
            addHeaderView(status,null,false)
            addFooterView(more,null,false)
            adapter = this@ReconcileActivity.adapter
        }
        root.addView(list,LinearLayout.LayoutParams(-1,0,1f))
        if (id == null) {
            val retained = previous?.page
            if (retained == null) showUnresolved()
            else {
                localRows.addAll(retained.rows)
                nextLocal = retained.next
                selectedId = retained.selected
                renderLocal(retained.anchor)
            }
            return
        }
        io.execute {
            val note=runCatching { Store(applicationContext).use { it.find(id) } }.getOrNull()
            runOnUiThread {
                if(isDestroyed || isFinishing) return@runOnUiThread
                if(note==null || note.state!="uncertain") { status.text="记录已处理或不存在"; return@runOnUiThread }
                local=note
                adapter.notifyDataSetChanged()
                status.text = listOfNotNull(
                    diagnosticLabel(note.diagnostic,note.failureCode),
                    note.responseShape?.let { getString(R.string.receipt_shape,it) },
                    getString(R.string.review_guidance)
                ).joinToString("\n")
                if(note.receiptId!=null) lookupReceipt(note.receiptId) else loadPage()
            }
        }
    }

    private fun renderLocal(anchor: LocalAnchor?) {
        more.visibility = if (nextLocal == null) View.GONE else View.VISIBLE
        more.text = "加载下一批"
        val count = localRows.size
        val prefix = if (nextLocal == null) "共" else "已加载"
        status.text = when {
            removedMode && count == 0 && nextLocal == null -> "暂无已移除的记录"
            removedMode -> "$prefix $count 条保留记录 · 手动移除的原文可恢复到首页，不会重新上传"
            count == 0 && nextLocal == null -> "没有待核对的小记"
            else -> "$prefix $count 条待核对 · 选择小记查看云端对应记录"
        }
        adapter.notifyDataSetChanged()
        if (anchor != null && localRows.isNotEmpty()) {
            val index = localRows.indexOfFirst { it.id == anchor.key }.takeIf { it >= 0 }
                ?: minOf(anchor.position,localRows.lastIndex)
            list.setSelectionFromTop(index + list.headerViewsCount,anchor.offset)
        }
    }

    private fun showUnresolved(after: Store.ReviewKey? = null) {
        val request = ++localGeneration
        val removed = removedMode
        nextLocal = after
        more.isEnabled = false
        more.text = "正在读取…"
        io.execute {
            val result = runCatching { Store(applicationContext).use { it.reviewPage(removed,after,preview = true) } }
            runOnUiThread {
                if (isDestroyed || isFinishing || request != localGeneration) return@runOnUiThread
                more.isEnabled = true
                val batch = result.getOrNull()
                if (batch == null) {
                    status.text = "本地记录读取失败"
                    more.visibility = View.VISIBLE
                    more.text = "重试本批"
                    return@runOnUiThread
                }
                val anchor = localAnchor()
                if (after == null) localRows.clear()
                localRows.addAll(batch.rows)
                nextLocal = batch.next
                renderLocal(anchor)
            }
        }
    }

    /** Returning from a detail page should not replace 300 loaded rows with the first 30. */
    private fun refreshOne(id: String) {
        val removed = removedMode
        io.execute {
            val result = runCatching { Store(applicationContext).use { it.reviewPreview(id) } }
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                if (result.isFailure) {
                    status.text = "本地记录读取失败，列表可能未更新"
                    return@runOnUiThread
                }
                val index = localRows.indexOfFirst { it.id == id }
                if (index < 0) return@runOnUiThread
                val item = result.getOrNull()
                if (item == localRows[index]) return@runOnUiThread
                val anchor = localAnchor()
                val states = if (removed) setOf("remote_missing","remote_deleted","discarded") else setOf("uncertain")
                if (item != null && item.state in states) localRows[index] = item
                else localRows.removeAt(index)
                renderLocal(anchor)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (returningFromSettings) {
            returningFromSettings = false
            requiresConnection = false
            local?.receiptId?.let(::lookupReceipt) ?: loadPage()
        }
        selectedId?.let { id ->
            selectedId = null
            refreshOne(id)
        }
    }

    private fun lookupReceipt(id: Long) {
        if(busy) return
        val note = local ?: return
        busy=true; more.visibility=View.VISIBLE; more.isEnabled=false; more.setText(R.string.verify_receipt)
        networkIo.execute {
            val result=runCatching { reviewCandidates(note,listOf(api().detail(id))).single() }
            runOnUiThread {
                if(isDestroyed || isFinishing) return@runOnUiThread
                busy=false
                result.getOrNull()?.let { candidate ->
                    priorityId = candidate.id
                    candidates[candidate.id] = candidate
                    candidateRows = candidates.values.toList()
                    adapter.notifyDataSetChanged()
                }
                loadPage()
            }
        }
    }
    private fun api() = YuqueApi(TokenVault(applicationContext).read() ?: throw UnboundAccount())
    private fun loadPage() {
        if(busy || !cursor.more) return
        val note = local ?: return
        busy=true; more.isEnabled=false; more.visibility=View.VISIBLE; more.text="正在读取语雀…"
        val requested=cursor.offset
        networkIo.execute {
            val result=runCatching {
                val page = api().list(requested)
                page to reviewCandidates(note,page.notes)
            }
            runOnUiThread {
                if(isDestroyed || isFinishing) return@runOnUiThread
                busy=false; more.isEnabled=true
                val page=result.getOrNull()
                if (page == null) {
                    val error = result.exceptionOrNull()
                    requiresConnection = error is UnboundAccount ||
                        (error is YuqueReadFailure && error.code in listOf(401,403))
                    more.text = if (requiresConnection) "请先在设置中验证账号" else "读取失败 · 重试"
                    return@runOnUiThread
                }
                val (data,rows) = page
                if (!cursor.accept(data.ordinaryIds, data.more)) {
                    more.text = "分页没有进展 · 重试本页"
                    return@runOnUiThread
                }
                val hasNewCandidate = rows.any { it.id !in candidates }
                for (candidate in rows) {
                    val previous = candidates[candidate.id]
                    candidates[candidate.id] = if (candidate.created > 0 || previous == null) candidate
                        else candidate.copy(created = previous.created)
                }
                data.deletedIds.forEach { candidates.remove(it) }
                candidateRows = candidates.values.toList()
                adapter.notifyDataSetChanged()
                more.text=if(data.more) "加载下一页" else "已到列表末尾 · 未找到也不要重复上传"
                more.isEnabled=data.more
                if(!hasNewCandidate && data.more) more.text="本页无新候选 · 继续查找"
            }
        }
    }
    private fun compare(id: Long) {
        if(busy) return
        val note=local ?: return
        busy=true
        status.text="正在获取云端完整正文…"
        networkIo.execute {
            val result=runCatching { api().review(id) }
            runOnUiThread {
                if(isDestroyed || isFinishing) return@runOnUiThread
                busy=false
                val proof=result.getOrNull()
                if(proof==null) {
                    status.text=if(result.isFailure) "无法读取云端详情，请重试"
                        else "未能取得可核对的完整正文，无法确认关联。请在语雀查看原文。"
                    return@runOnUiThread
                }
                val candidate=proof.note
                status.text="请核对两份正文与时间，再确认关联。"
                val comparison = ReviewComparison(this,note,candidate)
                AlertDialog.Builder(this).setTitle("确认是同一条小记？")
                    .setView(comparison.reader())
                    .setNegativeButton("取消",null)
                    .setPositiveButton("确认关联") { _,_ -> confirm(note,proof) }.showFor(this)
            }
        }
    }
    private fun confirm(note: LocalNote,proof: ReviewContent) {
        if(busy) return
        busy=true; more.isEnabled=false
        status.text="正在核验并关联…"
        networkIo.execute {
            val result=runCatching {
                val id=proof.note.id
                check(proof.matches(api().review(id))) { "Cloud content changed or incomplete" }
                Store(applicationContext).use { it.confirmUncertain(note.id,id) }
            }
            runOnUiThread {
                if(isDestroyed || isFinishing) return@runOnUiThread
                busy=false
                if(result.getOrDefault(false)) {
                    Toast.makeText(this,"已关联 · 未重新上传",Toast.LENGTH_SHORT).show()
                    finish()
                } else {
                    status.text="未关联：记录状态已变化、远端已关联其他小记或网络异常。请重新核对。"
                    more.isEnabled=cursor.more
                }
            }
        }
    }
}
