package com.weepwood.yuquecapture

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.*

class SettingsActivity : Activity() {
    private lateinit var connectionStatus: TextView
    private lateinit var syncTitle: TextView
    private lateinit var syncStatus: TextView
    private lateinit var syncGuidance: TextView
    private lateinit var retry: Button
    private lateinit var review: Button
    private lateinit var removed: Button
    private var overview: SyncOverview? = null
    private var retryInProgress = false
    private lateinit var token: EditText
    private lateinit var verify: Button
    private lateinit var rotate: Button

    private fun textLabel(value: String, size: Float = 14f, muted: Boolean = false, bold: Boolean = false) =
        TextView(this).apply {
            text = value; textSize = size
            setTextColor(if(muted) palette.muted else palette.text)
            if(bold) setTypeface(null,Typeface.BOLD)
            setLineSpacing(dp(3).toFloat(),1f)
        }

    private fun LinearLayout.addBlock(view: View, gap: Int = NotesDesign.ACTION_GAP) {
        addView(view,LinearLayout.LayoutParams(-1,-2).apply { topMargin = dp(gap) })
    }

    private fun section(parent: LinearLayout, title: String): LinearLayout {
        parent.addBlock(textLabel(title,13f,true,true).apply { isAccessibilityHeading = true; setPadding(dp(4),0,dp(4),0) },if(parent.childCount==0) 4 else 20)
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = designRounded(palette.card)
            val p = dp(NotesDesign.CARD_PADDING)
            setPadding(p,p,p,p)
            parent.addBlock(this,8)
        }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.background)
        }
        setContentView(root)
        insets(root,0)
        root.addView(pageHeader("设置"))

        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(NotesDesign.PAGE_MARGIN),0,dp(NotesDesign.PAGE_MARGIN),dp(24))
        }
        root.addView(ScrollView(this).apply {
            isFillViewport = true; isVerticalScrollBarEnabled = false
            addView(body,FrameLayout.LayoutParams(-1,-2))
        },LinearLayout.LayoutParams(-1,0,1f))

        body.addBlock(designAction("笔记库与 GitHub",false) {
            startActivity(Intent(this,GitLibrariesActivity::class.java))
        },4)
        val account = section(body,"账户")
        account.addView(textLabel("语雀",18f,bold=true))
        connectionStatus = textLabel("正在读取连接配置…",14f,true)
        account.addBlock(connectionStatus,6)
        account.addBlock(textLabel("Personal Token 仅在本机加密保存。当前支持单一语雀账户。",13f,true),10)
        token = EditText(this).apply {
            minimumHeight = dp(NotesDesign.TOUCH)
            hint = "输入 Token"; textSize = 15f
            privateInput()
            setOnEditorActionListener { _,action,_ ->
                if (action != EditorInfo.IME_ACTION_DONE) false else {
                    if (verify.isEnabled) verifyConnection()
                    true
                }
            }
            // The system keyboard may display the last entered character briefly.
            setOnFocusChangeListener { _,focused ->
                if (focused) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
            setTextColor(palette.text); setHintTextColor(palette.muted)
            background = designRounded(palette.background,NotesDesign.CARD_RADIUS)
            setPadding(dp(12),dp(8),dp(12),dp(8))
        }
        account.addBlock(token)
        verify = designAction("验证并连接",true) { verifyConnection() }
        account.addBlock(verify)
        rotate = designAction("更换同账号 Token",false) {
            token.setText("")
            val editing = token.visibility != View.VISIBLE
            token.visibility = if (editing) View.VISIBLE else View.GONE
            verify.text = if (editing) "验证并更换" else "验证连接"
            rotate.text = if (editing) "取消更换" else "更换同账号 Token"
            connectionStatus.text = if (editing) "仅允许更换为原语雀账号的 Token" else "已取消更换，原连接状态未变"
        }
        rotate.visibility = View.GONE
        account.addBlock(rotate)

        val sync = section(body,"同步")
        syncTitle = textLabel("正在读取同步状态…",18f,bold=true).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        sync.addView(syncTitle)
        syncStatus = textLabel("",14f,true).apply { visibility = View.GONE }
        sync.addBlock(syncStatus,8)
        syncGuidance = textLabel("",13f,true).apply { visibility = View.GONE }
        sync.addBlock(syncGuidance,8)
        retry = designAction("按原因重试",false) {
            overview?.takeIf { it.retryEnabled }?.let(::chooseRetry)
        }.apply { visibility = View.GONE }
        sync.addBlock(retry)
        review = designAction("查看待核对记录",false) {
            startActivity(Intent(this,ReconcileActivity::class.java))
        }.apply { visibility = View.GONE }
        sync.addBlock(review)
        removed = designAction("已移除的本地记录",false) {
            startActivity(Intent(this,ReconcileActivity::class.java).putExtra("removed",true))
        }.apply { visibility = View.GONE }
        sync.addBlock(removed)

        val backup = section(body,"本地数据")
        backup.addView(textLabel("加密备份包含本地小记和草稿。恢复的副本不会上传语雀。",13f,true))
        backup.addBlock(designAction("备份与恢复",false) {
            startActivity(Intent(this,ArchiveActivity::class.java))
        })

        val about = section(body,"关于")
        about.addView(textLabel("Notes · 小记",18f,bold=true))
        val version = packageManager.getPackageInfo(packageName,0).versionName ?: "0.0.0"
        about.addBlock(textLabel("当前版本 v$version",14f,true),6)
        val updateStatus = textLabel(if (BuildConfig.DEBUG) "检查 GitHub 正式版。内测版与正式版分开安装，笔记互不共享。"
            else "从 GitHub 官方发布检查更新",13f,true)
        about.addBlock(updateStatus,8)
        lateinit var update: Button
        update = designAction("检查更新",false) {
            update.isEnabled = false
            updateStatus.setText(R.string.checking_updates)
            networkIo.execute {
                val result = runCatching { UpdateChecker.check(version) }
                runOnUiThread {
                    if (isDestroyed || isFinishing) return@runOnUiThread
                    update.isEnabled = true
                    if (result.isFailure) updateStatus.text = "检查更新失败，请检查网络后重试"
                    else {
                        val release = result.getOrNull()
                        if (release == null) updateStatus.text =
                            if (version.endsWith("-dev")) "暂无更新的正式版本" else "当前已是最新版本"
                        else {
                            val available = getString(R.string.update_available,release.tag)
                            updateStatus.text = available
                            AlertDialog.Builder(this)
                                .setTitle(available)
                                .setMessage(if (BuildConfig.DEBUG)
                                    "Notes.apk 是正式版，和本内测版分开安装。安装后不会自动带入这里的笔记，请先备份未同步内容。"
                                else "打开官方 GitHub Release 页面，下载 Notes.apk 后通过 Android 系统安装器更新。")
                                .setNegativeButton("稍后",null)
                                .setPositiveButton("查看发布") { _,_ ->
                                    runCatching { startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(release.url))) }
                                        .onFailure { updateStatus.text = "无法打开浏览器" }
                                }.showFor(this)
                        }
                    }
                }
            }
        }
        about.addBlock(update)
        verify.isEnabled = false
        token.isEnabled = false
        io.execute {
            val result = runCatching { TokenVault(applicationContext).status() }
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                val state = result.getOrNull()
                when {
                    state == null -> connectionStatus.text = "凭据状态读取失败，未更换连接"
                    state.bound || state.hasLegacy -> {
                        verify.isEnabled = true
                        token.isEnabled = true
                        rotate.visibility = if (state.canRotate) View.VISIBLE else View.GONE
                        connectionStatus.text = when {
                            state.bound -> "已绑定 · 可验证连接"
                            state.canRotate -> "旧账号已保存身份，暂未联网。请验证原 Token 或更换同账号 Token。"
                            else -> "旧账号暂未核验，已暂停联网。请先验证原 Token。"
                        }
                        connectionStatus.setTextColor(if (state.bound) palette.accent else palette.muted)
                        token.visibility = View.GONE
                        verify.text = if (state.bound) "验证连接" else "验证原 Token"
                    }
                    state.needsOriginal -> {
                        connectionStatus.text = "未找到旧库的原凭据，已暂停联网。仍可在本机记录或加密备份。"
                        verify.visibility = View.GONE
                        token.visibility = View.GONE
                    }
                    else -> {
                        connectionStatus.text = "尚未连接"
                        token.isEnabled = true
                        verify.isEnabled = true
                    }
                }
            }
        }
    }

    private fun chooseRetry(snapshot: SyncOverview) {
        val options = snapshot.batches.map { it.option }.toMutableList()
        if (snapshot.legacy > 0) options.add("历史拒绝 · ${snapshot.legacy} 条，逐条核对")
        fun select(index: Int) {
            val batch = snapshot.batches.getOrNull(index)
            if (batch == null) {
                showLegacyRefusal()
                return
            }
            AlertDialog.Builder(this).setTitle(batch.reason.label)
                .setMessage(batch.details)
                .setNegativeButton("取消",null)
                .setPositiveButton(if (batch.refused.isEmpty()) "解除暂停" else "确认重试") { _,_ ->
                    retryRefusals(batch)
                }.showFor(this)
        }
        if (options.size == 1) select(0)
        else AlertDialog.Builder(this).setTitle("选择已解决的原因")
            .setItems(options.toTypedArray()) { _,i -> select(i) }
            .setNegativeButton("取消",null).showFor(this)
    }

    private fun showLegacyRefusal(after: Store.ReviewKey? = null) {
        io.execute {
            val result = runCatching { Store(applicationContext).use { it.legacyRefusal(after) } }
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                val note = result.getOrNull()
                if (note == null) {
                    val message = if (result.isFailure) "读取历史记录失败" else "没有更多历史拒绝记录"
                    Toast.makeText(this,message,Toast.LENGTH_SHORT).show()
                    return@runOnUiThread
                }
                AlertDialog.Builder(this).setTitle("核对历史拒绝记录")
                    .setMessage("旧版本未记录拒绝原因。请先在语雀确认未创建，再仅重试这一条。\n\n" + note.body)
                    .setNegativeButton("取消",null)
                    .setNeutralButton("下一条") { _,_ -> showLegacyRefusal(Store.ReviewKey(note.created,note.id)) }
                    .setPositiveButton("仅重试此条") { _,_ -> retryRefusals(null,note.id) }.showFor(this)
            }
        }
    }

    private fun retryRefusals(batch: RetryBatch?, legacyId: String? = null) {
        if (retryInProgress) return
        retryInProgress = true
        retry.isEnabled = false
        schedulerIo.execute {
            val result = runCatching {
                SyncWorker.withQueueLock {
                    if (TokenVault(applicationContext).read().isNullOrBlank())
                        return@withQueueLock "请先验证本机绑定的语雀账号"
                    val (count,resumed) = Store(applicationContext).use { store ->
                        if (batch == null) {
                            val changed = store.retryLegacyRefusal(checkNotNull(legacyId))
                            (if (changed) 1 else 0) to false
                        } else {
                            store.retryBlocked(batch.reason,batch) to batch.paused.isNotEmpty()
                        }
                    }
                    if (count > 0 || resumed) SyncWorker.schedule(applicationContext)
                    when {
                        count > 0 -> "已将 $count 条小记转为待同步"
                        resumed -> "已解除该原因的队列暂停"
                        else -> "此类没有可重试的记录"
                    }
                }
            }
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                retryInProgress = false
                val message = result.getOrElse { failure ->
                    if (failure is QueueChanged) "拒绝记录已变化，请重新确认" else "请检查队列状态后重试"
                }
                Toast.makeText(this,message,Toast.LENGTH_SHORT).show()
                readSyncStatus()
            }
        }
    }

    private val refreshStatus = Runnable { readSyncStatus() }
    private val syncListener: () -> Unit = {
        runOnUiThread {
            if (!isDestroyed && !isFinishing && syncTitle.isAttachedToWindow) {
                syncTitle.removeCallbacks(refreshStatus)
                syncTitle.postDelayed(refreshStatus,150)
            }
        }
    }
    override fun onStart() { super.onStart(); noteChanges.add(syncListener); readSyncStatus() }
    override fun onStop() {
        noteChanges.remove(syncListener)
        syncTitle.removeCallbacks(refreshStatus)
        super.onStop()
    }

    private fun readSyncStatus() {
        io.execute {
            val result = runCatching { Store(applicationContext).use { it.syncOverview() } }
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                val snapshot = result.getOrNull()
                overview = snapshot
                syncTitle.text = snapshot?.title ?: "无法读取同步状态"
                syncStatus.text = listOfNotNull(
                    snapshot?.summary?.takeIf { it.isNotBlank() },
                    snapshot?.confirmedAt?.let { getString(R.string.last_upload,noteTime(it)) }
                ).joinToString("\n")
                syncStatus.visibility = if (syncStatus.text.isEmpty()) View.GONE else View.VISIBLE
                syncGuidance.text = snapshot?.guidance ?: "请稍后重新打开设置查看。"
                syncGuidance.visibility = View.VISIBLE
                retry.visibility = if (snapshot?.retryEnabled == true) View.VISIBLE else View.GONE
                retry.isEnabled = !retryInProgress
                val unresolved = snapshot?.uncertain ?: 0
                review.text = getString(R.string.review_count,unresolved)
                review.visibility = if (unresolved > 0) View.VISIBLE else View.GONE
                val hidden = snapshot?.removed ?: 0
                removed.text = getString(R.string.removed_count,hidden)
                removed.visibility = if (hidden > 0) View.VISIBLE else View.GONE
            }
        }
    }

    private fun setVerifying(busy: Boolean) {
        verify.isEnabled = !busy
        rotate.isEnabled = !busy
        token.isEnabled = !busy
    }

    private fun verifyConnection() {
        val value = if (token.visibility == View.VISIBLE) token.text.toString().trim() else ""
        if (token.visibility == View.VISIBLE && value.isBlank()) {
            connectionStatus.setText(R.string.enter_token); return
        }
        setVerifying(true)
        connectionStatus.text = "正在验证…"
        networkIo.execute {
            val result = runCatching { TokenVault(applicationContext).verify(value) }
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                val proof = result.getOrNull()
                if (proof == null) {
                    connectionFailed(result.exceptionOrNull())
                    return@runOnUiThread
                }
                val count = proof.previous.pending.size
                if (count == 0) {
                    activateConnection(proof,false)
                    return@runOnUiThread
                }
                fun cancel() {
                    setVerifying(false)
                    connectionStatus.text = "未绑定账号，本地记录未上传"
                }
                AlertDialog.Builder(this).setTitle("确认待同步小记的归属")
                    .setMessage("本机有 $count 条待同步小记。确认它们属于语雀账号 ${proof.owner} 并允许上传吗？待核对和仅本地的记录不会上传。")
                    .setNegativeButton("暂不绑定") { _,_ -> cancel() }
                    .setOnCancelListener { cancel() }
                    .setPositiveButton("绑定并允许上传") { _,_ -> activateConnection(proof,true) }.showFor(this)
            }
        }
    }

    private fun activateConnection(proof: TokenVault.VerifiedConnection, consent: Boolean) {
        connectionStatus.text = "正在保存连接…"
        schedulerIo.execute {
            val result = runCatching { TokenVault(applicationContext).activate(proof,consent) }
            if (result.isSuccess) runCatching { SyncWorker.schedule(applicationContext) }
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                if (result.isFailure) {
                    connectionFailed(result.exceptionOrNull())
                    return@runOnUiThread
                }
                setVerifying(false)
                connectionStatus.text = "已验证并绑定账号 · 连接正常"
                connectionStatus.setTextColor(palette.accent)
                rotate.visibility = View.VISIBLE
                rotate.setText(R.string.rotate_token)
                token.setText(""); token.clearFocus(); token.visibility = View.GONE; verify.text = "验证连接"
                readSyncStatus()
            }
        }
    }

    private fun connectionFailed(failure: Throwable?) {
        setVerifying(false)
        connectionStatus.text = when (failure) {
            is AccountMismatch -> "账号不一致，未更换凭据"
            is VerifyOriginal -> "请先验证原 Token，不能直接更换账号"
            is OriginalCredentialMissing -> "未找到旧库的原凭据。仍可在本机记录或加密备份。"
            is QueueChanged -> "待同步记录已变化，请重新验证并确认"
            is YuqueReadFailure -> when (failure.code) {
                401 -> "凭据未通过验证，请检查 Token 是否有效"
                403 -> "语雀拒绝访问，请检查账号和小记读取权限"
                429 -> "语雀请求过于频繁，请稍后再验证"
                else -> "语雀暂时无法验证连接，请稍后重试"
            }
            is java.net.SocketTimeoutException -> "语雀连接超时，请稍后再验证"
            is java.io.IOException -> "无法连接语雀，请检查网络后重试"
            else -> "未完成账号验证或保存，请检查连接与凭据"
        }
        connectionStatus.setTextColor(palette.muted)
    }
}
