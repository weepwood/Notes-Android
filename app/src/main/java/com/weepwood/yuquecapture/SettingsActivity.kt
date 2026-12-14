package com.weepwood.yuquecapture

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.widget.*

class SettingsActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val root = column(); setContentView(root); insets(root)
        root.addView(label("连接语雀",26f))
        root.addView(label("在语雀开发者设置创建 Personal Token。凭据仅在设备上加密存储。"))
        val token = EditText(this).apply { hint = "Personal Token"; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD; importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO; isSaveEnabled = false }
        val status = label("仅支持单一语雀账户；首次连接后不可在此版本切换账户。",14f)
        val save = Button(this).apply { text = "验证并连接" }
        val retry = Button(this).apply { text = "重试明确拒绝的记录" }
        root.addView(token); root.addView(save); root.addView(retry); root.addView(status)
        val version = packageManager.getPackageInfo(packageName,0).versionName ?: "0.0.0"
        root.addView(label("Notes · v$version",14f))
        val update = Button(this).apply { text = "检查更新" }
        root.addView(update)
        update.setOnClickListener {
            update.isEnabled = false
            status.text = "正在检查 GitHub 发布版本…"
            networkIo.execute {
                val result = runCatching { UpdateChecker.check(version) }
                runOnUiThread {
                    if (isDestroyed || isFinishing) return@runOnUiThread
                    update.isEnabled = true
                    if (result.isFailure) {
                        status.text = "检查更新失败：" + (result.exceptionOrNull()?.message ?: "网络异常")
                    } else {
                        val release = result.getOrNull()
                        if (release == null) status.text = "当前已是最新版本"
                        else {
                            status.text = "发现新版本 ${release.tag}"
                            AlertDialog.Builder(this)
                                .setTitle("发现新版本 ${release.tag}")
                                .setMessage("打开官方 GitHub Release 页面，下载 Notes.apk 后通过 Android 系统安装器更新。")
                                .setNegativeButton("稍后",null)
                                .setPositiveButton("查看发布") { _, _ ->
                                    runCatching { startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(release.url))) }
                                        .onFailure { status.text = "无法打开浏览器" }
                                }.show()
                        }
                    }
                }
            }
        }
        save.setOnClickListener {
            val value = token.text.toString().trim()
            if(value.isBlank()) return@setOnClickListener
            save.isEnabled=false
            status.text="正在验证…"
            networkIo.execute {
                val result=runCatching {
                    val vault=TokenVault(applicationContext)
                    val old=vault.read()
                    check(old==null || old==value) { "此版本不支持更换 Token" }
                    YuqueApi(value).list()
                    vault.save(value)
                    Store(applicationContext).use { it.retryBlocked() }
                    SyncWorker.schedule(applicationContext)
                }
                runOnUiThread {
                    if(isDestroyed) return@runOnUiThread
                    save.isEnabled=true
                    status.text=if(result.isSuccess) "连接成功，已安排后台同步" else "连接失败：请检查网络、权限或 Token；暂不支持更换账户"
                    if(result.isSuccess) token.setText("")
                }
            }
        }
        retry.setOnClickListener {
            io.execute {
                val r=runCatching { Store(applicationContext).use { it.retryBlocked() }; SyncWorker.schedule(applicationContext) }
                runOnUiThread { if(!isDestroyed) status.text=if(r.isSuccess) "已安排重试；不确定记录不会自动重试" else "安排失败" }
            }
        }
    }
}
