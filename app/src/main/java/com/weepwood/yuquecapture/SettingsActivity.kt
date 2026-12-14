package com.weepwood.yuquecapture

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.*

class SettingsActivity : Activity() {
    private lateinit var connectionStatus: TextView
    private lateinit var syncStatus: TextView
    private lateinit var token: EditText
    private lateinit var verify: Button

    private fun textLabel(value: String, size: Float = 14f, muted: Boolean = false, bold: Boolean = false) =
        TextView(this).apply {
            text = value; textSize = size
            setTextColor(if(muted) palette.muted else palette.text)
            if(bold) setTypeface(null,Typeface.BOLD)
            setLineSpacing(dp(3).toFloat(),1f)
        }

    private fun LinearLayout.addBlock(view: View, gap: Int = 12, height: Int = -2) {
        addView(view,LinearLayout.LayoutParams(-1,height).apply { topMargin = dp(gap) })
    }

    private fun section(parent: LinearLayout, title: String): LinearLayout {
        parent.addBlock(textLabel(title,13f,true,true).apply { setPadding(dp(4),0,dp(4),0) },20)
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
        val header = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8),dp(8),dp(12),dp(8))
        }
        header.addView(ImageButton(this).apply {
            contentDescription = "返回"; setImageResource(R.drawable.ic_back); setColorFilter(palette.text)
            background = designRipple(Color.TRANSPARENT,24)
            setOnClickListener { finish() }
        },LinearLayout.LayoutParams(dp(48),dp(48)))
        header.addView(textLabel("设置",27f,bold=true).apply { gravity = Gravity.CENTER_VERTICAL },
            LinearLayout.LayoutParams(0,dp(48),1f))
        root.addView(header,LinearLayout.LayoutParams(-1,-2))

        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(NotesDesign.PAGE_MARGIN),0,dp(NotesDesign.PAGE_MARGIN),dp(24))
        }
        root.addView(ScrollView(this).apply {
            isFillViewport = true; isVerticalScrollBarEnabled = false
            addView(body,FrameLayout.LayoutParams(-1,-2))
        },LinearLayout.LayoutParams(-1,0,1f))

        val account = section(body,"账户")
        account.addView(textLabel("语雀",18f,bold=true))
        connectionStatus = textLabel("正在读取连接配置…",14f,true)
        account.addBlock(connectionStatus,6)
        account.addBlock(textLabel("Personal Token 仅在本机加密保存。当前支持单一语雀账户。",13f,true),10)
        token = EditText(this).apply {
            hint = "输入 Personal Token"; textSize = 15f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            isSaveEnabled = false; isSingleLine = true
            setTextColor(palette.text); setHintTextColor(palette.muted)
            background = designRounded(palette.background,NotesDesign.CARD_RADIUS)
            setPadding(dp(12),dp(8),dp(12),dp(8))
        }
        account.addBlock(token,12,dp(48))
        verify = designAction("验证并连接",true) { verifyConnection() }
        account.addBlock(verify,10,dp(48))

        val sync = section(body,"同步")
        sync.addView(textLabel("本地优先 · 后台同步",18f,bold=true))
        syncStatus = textLabel("查看同步状态…",14f,true)
        sync.addBlock(syncStatus,8)
        sync.addBlock(textLabel("仅重试服务器明确拒绝的记录。结果不确定的记录请在语雀核对，避免重复创建。",13f,true),10)
        val retry = designAction("重试明确拒绝的记录",false) {
            io.execute {
                val result = runCatching {
                    Store(applicationContext).use { it.retryBlocked() }
                    SyncWorker.schedule(applicationContext)
                }
                runOnUiThread {
                    if (!isDestroyed && !isFinishing) {
                        Toast.makeText(this,if(result.isSuccess) "已安排重试" else "安排失败",Toast.LENGTH_SHORT).show()
                        readSyncStatus()
                    }
                }
            }
        }
        sync.addBlock(retry,12,dp(48))
        sync.addBlock(designAction("查看待核对记录",false) {
            startActivity(Intent(this,ReconcileActivity::class.java))
        },10,dp(48))

        sync.addBlock(designAction("已移除的本地记录",false) {
            startActivity(Intent(this,ReconcileActivity::class.java).putExtra("removed",true))
        },10,dp(48))
        sync.addBlock(textLabel("云端删除请在语雀中操作。刷新后核验已上传记录；无法访问时保留本地原文，不会重新上传。",13f,true),10)

        val about = section(body,"关于")
        about.addView(textLabel("Notes · 小记",18f,bold=true))
        val version = packageManager.getPackageInfo(packageName,0).versionName ?: "0.0.0"
        about.addBlock(textLabel("当前版本 v$version",14f,true),6)
        val updateStatus = textLabel("从 GitHub 官方发布检查更新",13f,true)
        about.addBlock(updateStatus,8)
        lateinit var update: Button
        update = designAction("检查更新",false) {
            update.isEnabled = false
            updateStatus.text = "正在检查 GitHub 发布版本…"
            networkIo.execute {
                val result = runCatching { UpdateChecker.check(version) }
                runOnUiThread {
                    if (isDestroyed || isFinishing) return@runOnUiThread
                    update.isEnabled = true
                    if (result.isFailure) updateStatus.text = "检查更新失败，请检查网络后重试"
                    else {
                        val release = result.getOrNull()
                        if (release == null) updateStatus.text = "当前已是最新版本"
                        else {
                            updateStatus.text = "发现新版本 ${release.tag}"
                            AlertDialog.Builder(this)
                                .setTitle("发现新版本 ${release.tag}")
                                .setMessage("打开官方 GitHub Release 页面，下载 Notes.apk 后通过 Android 系统安装器更新。")
                                .setNegativeButton("稍后",null)
                                .setPositiveButton("查看发布") { _,_ ->
                                    runCatching { startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(release.url))) }
                                        .onFailure { updateStatus.text = "无法打开浏览器" }
                                }.show()
                        }
                    }
                }
            }
        }
        about.addBlock(update,12,dp(48))
        verify.isEnabled = false
        io.execute {
            val result = runCatching { !TokenVault(applicationContext).read().isNullOrBlank() }
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                verify.isEnabled = true
                if (result.getOrDefault(false)) {
                    connectionStatus.text = "已配置 · 可验证连接"
                    connectionStatus.setTextColor(palette.accent)
                    token.visibility = View.GONE
                    verify.text = "验证连接"
                } else connectionStatus.text = if(result.isFailure) "凭据读取失败" else "尚未连接"
            }
        }
    }

    private val syncListener: () -> Unit = { runOnUiThread { if (!isDestroyed && !isFinishing) readSyncStatus() } }
    override fun onStart() { super.onStart(); noteChanges.add(syncListener); readSyncStatus() }
    override fun onStop() { noteChanges.remove(syncListener); super.onStop() }

    private fun readSyncStatus() {
        io.execute {
            val result = runCatching { Store(applicationContext).use { it.stateCounts() to it.queuePaused() } }
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                val snapshot = result.getOrNull()
                syncStatus.text = if (snapshot == null) "状态读取失败" else {
                    val (counts,paused) = snapshot
                    listOf("sent" to "已同步","pending" to "待同步","sending" to "同步中","blocked" to "被拒绝","uncertain" to "待核对")
                        .joinToString(" · ") { (key,title) -> "$title ${counts[key] ?: 0}" } +
                        (if (paused) "\n队列已暂停 · 检查连接后手动重试" else "") +
                        "\n云端移除或不可访问 ${(counts["remote_missing"] ?: 0)+(counts["remote_deleted"] ?: 0)} · 本地移除 ${counts["discarded"] ?: 0}"
                }
            }
        }
    }

    private fun verifyConnection() {
        val value = token.text.toString().trim()
        if (token.visibility == View.VISIBLE && value.isBlank()) {
            connectionStatus.text = "请输入 Personal Token"; return
        }
        verify.isEnabled = false
        connectionStatus.text = "正在验证…"
        networkIo.execute {
            val result = runCatching {
                val vault = TokenVault(applicationContext)
                val old = vault.read()
                val credential = if (value.isBlank()) checkNotNull(old) else value
                check(old == null || old == credential) { "此版本不支持更换 Token" }
                YuqueApi(credential).list()
                if (old == null) {
                    vault.save(credential)
                    Store(applicationContext).use { it.retryBlocked() }
                    SyncWorker.schedule(applicationContext)
                }
            }
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                verify.isEnabled = true
                connectionStatus.text = if(result.isSuccess) "连接正常" else "连接失败，请检查网络或 Token 权限"
                connectionStatus.setTextColor(if(result.isSuccess) palette.accent else palette.muted)
                if(result.isSuccess) {
                    token.setText(""); token.visibility = View.GONE; verify.text = "验证连接"
                }
            }
        }
    }
}
