package com.weepwood.yuquecapture

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** User-selected files only. This screen never contacts Yuque or schedules uploads. */
class ArchiveActivity : Activity() {
    private val gitLibrary by lazy { intent.getStringExtra(LIBRARY) }
    private lateinit var status: TextView
    private lateinit var exportButton: Button
    private lateinit var importButton: Button
    private var pendingExport: ByteArray? = null
    private val archiveIo = java.util.concurrent.Executors.newSingleThreadExecutor()
    private var receipt: ArchiveReceipt? = null
    private val renderReceipt: (String, Boolean) -> Unit = { message, busy ->
        if (!isFinishing && !isDestroyed) showStatus(message, busy)
    }

    private class Retained(val encrypted: ByteArray?, val receipt: ArchiveReceipt?)

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val retained = lastNonConfigurationInstance as? Retained
        pendingExport = retained?.encrypted
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.background)
        }
        setContentView(root)
        insets(root, 0)
        root.addView(pageHeader(if (gitLibrary==null) "备份与恢复" else "Markdown 备份"))
        val body = column()
        root.addView(ScrollView(this).apply { addView(body) }, LinearLayout.LayoutParams(-1, 0, 1f))
        status = label("", 14f).apply {
            visibility = View.GONE
            setTextColor(palette.text)
            setPadding(0, 0, 0, dp(12))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        body.addView(status)
        body.addView(label(if (gitLibrary!=null) "仅备份当前 Markdown 库。含文件、草稿、已删除原文和冲突版本，不含账号凭据。恢复仅放入本机恢复区，不会上传。请妥善保管口令。" else "导出本地小记、已移除的原文、草稿和暂存分享。备份不含语雀凭据、云端缓存和同步诊断。请妥善保管口令，遗忘后无法找回。", 14f).apply {
            setTextColor(palette.text)
        })
        exportButton = designAction("导出加密备份", true) {
            val id=gitLibrary
            if (id==null) prepareExport(null)
            else work("正在检查笔记库…","无法读取笔记库，请检查存储空间。",{
                GitArchive.parts(applicationContext,id)
            }) { parts ->
                when (parts.size) {
                    0 -> showStatus("当前库还没有可备份的内容")
                    1 -> prepareExport(parts.single())
                    else -> {
                        showStatus("此库需分 ${parts.size} 卷保存。请依次导出，期间避免修改或同步。恢复时逐卷导入。")
                        AlertDialog.Builder(this).setTitle("选择本次导出的分卷")
                            .setItems(parts.map {
                                "第 ${it.number} 卷 · ${it.entries.size} 份 · 约 ${(it.bytes+1023)/1024} KiB"
                            }.toTypedArray()) { _,index -> prepareExport(parts[index]) }
                            .setNegativeButton("取消",null).showFor(this)
                    }
                }
            }
        }
        importButton = designAction("选择备份文件", false) {
            observe(null)
            status.visibility = View.GONE
            openDocument(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                type = "*/*"
                addCategory(Intent.CATEGORY_OPENABLE)
            }, OPEN)
        }
        body.addView(exportButton, actionBlock())
        body.addView(importButton, actionBlock())
        body.addView(label("恢复前可预览，新增内容只保存在本机。每个备份文件上限为 10,000 条，正文与元数据合计 8 MiB（按 UTF-8 计算）。",13f).apply {
            setTextColor(palette.muted)
        })
        observe(if (retained != null) retained.receipt else ArchiveReceipt.interrupted(state?.getString(PENDING_WRITE)))
    }

    // DocumentsUI can rotate the stopped Activity. Keep the encrypted bytes in
    // memory only while picking a file. A confirmed write has its own status.
    override fun onRetainNonConfigurationInstance(): Any =
        Retained(pendingExport, receipt).also { pendingExport = null }

    override fun onSaveInstanceState(out: Bundle) {
        receipt?.pendingKind?.let { out.putString(PENDING_WRITE, it) }
        super.onSaveInstanceState(out)
    }

    private fun showStatus(message: String, busy: Boolean = false) {
        status.visibility = View.VISIBLE
        status.text = message
        exportButton.isEnabled = !busy
        importButton.isEnabled = !busy
    }

    private fun observe(next: ArchiveReceipt?) {
        receipt?.detach(renderReceipt)
        receipt = next
        next?.attach(renderReceipt)
    }

    // Only writes explicitly confirmed by the user survive a configuration
    // change. The worker posts to the receipt, never to the original window.
    private fun write(action: ArchiveWrite, operation: () -> String) {
        val current = ArchiveReceipt(action)
        observe(current)
        val main = Handler(mainLooper)
        archiveIo.execute {
            val message = runCatching(operation).getOrElse { (it as? ArchiveProblem)?.message ?: action.failure }
            main.post { current.complete(message) }
        }
    }

    private fun inventory(records: List<BackupRecord>): String {
        if (gitLibrary!=null) return "共 ${records.size} 份 Markdown 内容，含 ${records.count { it.state=="draft" }} 份草稿。相同路径与内容只保留一份。"
        val counts = records.groupingBy { it.state }.eachCount()
        fun count(state: String) = counts[state] ?: 0
        return buildString {
            appendLine("共 ${records.size} 条，含隐藏原文 ${records.count { it.hidden }} 条")
            appendLine("草稿 ${count("draft")} · 暂存分享 ${count("queued")}")
            appendLine("待发送 ${count("pending")} · 发送中 ${count("sending")} · 待核对 ${count("uncertain")}")
            append("已获回执 ${count("sent")} · 被拒绝 ${count("blocked")} · 仅本地 ${count("restored")}")
        }
    }

    private fun prepareExport(part: GitArchive.Part?) {
        work("正在读取本地记录…","无法读取本地数据，请检查可用空间后重试。",{
            val rows=gitLibrary?.let { GitArchive.export(applicationContext,it,part) }
                ?: LocalArchiveRepository.snapshot(applicationContext)
            rows to BackupCodec.layout(rows).version
        }) { (records,version) ->
            showStatus("已生成预览，尚未导出")
            val format=if (version==2) "\n\n含超长正文，将使用 v2 格式。恢复时需使用支持 v2 的版本。" else ""
            val volume=if (part!=null && part.total>1) "第 ${part.number} / ${part.total} 卷，仅含部分内容。请依次保存所有分卷。\n\n" else ""
            val suffix=if (part!=null && part.total>1) "-${part.number}of${part.total}" else ""
            AlertDialog.Builder(this).setTitle("预览导出")
                .setMessage(volume+inventory(records)+format+"\n\n只导出此刻的快照，之后的修改不会写入本次备份。")
                .setNegativeButton("取消", null)
                .setPositiveButton("设置口令") { _,_ -> encryptSnapshot(records,suffix) }
                .showFor(this)
        }
    }

    private fun encryptSnapshot(records: List<BackupRecord>, suffix: String) {
        askPassword("设置备份口令", confirm = true) { pass ->
            work("正在加密…", "无法加密，请重新导出。", {
                try { BackupCodec.encrypt(records, pass) } finally { pass.fill('\u0000') }
            }) { bytes ->
                pendingExport = bytes
                openDocument(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    type = "application/octet-stream"
                    addCategory(Intent.CATEGORY_OPENABLE)
                    putExtra(Intent.EXTRA_TITLE, "Notes-${java.time.LocalDate.now()}$suffix.notesbackup")
                }, SAVE)
            }
        }
    }

    private fun openDocument(intent: Intent, request: Int) {
        try { startActivityForResult(intent, request) }
        catch (_: android.content.ActivityNotFoundException) {
            pendingExport?.fill(0); pendingExport = null
            showStatus("设备未提供可用的文件选择器")
        }
    }

    private fun askPassword(title: String, confirm: Boolean = false, next: (CharArray) -> Unit) {
        val container = column()
        fun field(prompt: String, nextField: Boolean = false) = EditText(this).apply {
            hint = prompt
            privateInput(if (nextField) EditorInfo.IME_ACTION_NEXT else EditorInfo.IME_ACTION_DONE)
            minimumHeight = dp(NotesDesign.TOUCH)
        }
        val input = field("备份口令（至少 8 个字符）",confirm)
        val repeat = if (confirm) field("再输入一次备份口令") else null
        container.addView(input)
        repeat?.let { container.addView(it, actionBlock()) }
        val dialog = AlertDialog.Builder(this).setTitle(title).setView(ScrollView(this).apply { addView(container) })
            .setNegativeButton("取消", null).setPositiveButton("继续", null).create()
        if (!dialog.showFor(this) { input.text?.clear(); repeat?.text?.clear() }) return
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val text = input.text
            if (text.length > BackupCodec.MAX_PASSWORD) {
                input.error = "口令不能超过 1024 个字符，请重新输入"; return@setOnClickListener
            }
            if (text.length < BackupCodec.MIN_PASSWORD || text.all { it.isWhitespace() }) {
                input.error = "请输入至少 8 个字符的口令"; return@setOnClickListener
            }
            val second = repeat?.text
            if (second != null && (text.length != second.length || text.indices.any { text[it] != second[it] })) {
                repeat.error = "两次口令不同"; return@setOnClickListener
            }
            val pass = CharArray(text.length)
            text.getChars(0, text.length, pass, 0)
            text.clear()
            dialog.dismiss()
            next(pass)
        }
    }

    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        super.onActivityResult(request, result, data)
        val uri = data?.data?.takeIf { result == RESULT_OK && it.scheme == "content" }
        if (request == SAVE) {
            val bytes = pendingExport
            pendingExport = null
            if (bytes == null || uri == null) {
                bytes?.fill(0)
                if (uri == null) showStatus("未写入备份")
                else observe(ArchiveReceipt(ArchiveWrite.EXPORT).apply {
                    complete("导出已中断，所选位置可能留下空文件。请重新加密并另选文件名。")
                })
                return
            }
            val resolver = applicationContext.contentResolver
            write(ArchiveWrite.EXPORT) {
                try {
                    requireNotNull(resolver.openOutputStream(uri, "w")).use { it.write(bytes) }
                    val saved = try {
                        resolver.openInputStream(uri)?.use { BackupCodec.read(it) }
                    } catch (_: SecurityException) { null } catch (_: java.io.IOException) { null }
                    if (saved == null) "文件已写入，但无法回读。请用「选择备份文件」确认可以打开。"
                    else {
                        try { check(saved.contentEquals(bytes)) } finally { saved.fill(0) }
                        "加密备份已保存并校验"
                    }
                } finally { bytes.fill(0) }
            }
        } else if (request == OPEN) {
            if (uri == null) showStatus("未选择备份文件") else importPreview(uri)
        }
    }

    private fun importPreview(uri: Uri) {
        askPassword("打开加密备份") { pass ->
            work("正在校验备份…", "无法打开：口令不正确，或文件损坏、不受支持。没有写入任何记录。", {
                val records = try {
                    val bytes = requireNotNull(contentResolver.openInputStream(uri)).use { BackupCodec.read(it) }
                    try { BackupCodec.decrypt(bytes, pass) } finally { bytes.fill(0) }
                } finally { pass.fill('\u0000') }
                val target = gitLibrary
                val plan = if (target!=null) GitArchive.preview(applicationContext,target,records)
                else {
                    if (records.any(GitArchive::belongs)) throw ArchiveProblem("请从对应 Markdown 笔记库的备份与恢复入口导入。")
                    LocalArchiveRepository.preview(applicationContext, records)
                }
                records to plan
            }) { (records, plan) ->
                val hidden = plan.additions.count { it.hidden }
                showStatus("已校验，尚未恢复")
                AlertDialog.Builder(this)
                    .setTitle("预览恢复")
                    .setMessage(if (gitLibrary!=null) inventory(records) + "\n将新增 ${plan.additions.size} 份到本机恢复区，跳过 ${plan.existing} 份已有内容。不覆盖笔记或安排上传。"
                        else inventory(records) + "\n\n" +
                        "将新增 ${plan.additions.size - hidden} 条可见记录、${hidden} 条隐藏记录，跳过重复 ${plan.existing} 条。" +
                        "新增中有 ${plan.conflictsKept} 条同 ID 冲突，已按另存副本计算。\n\n" +
                        "仅恢复到本地，不覆盖原文或当前草稿，不安排上传。已有同步队列不变。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("恢复到本地") { _, _ ->
                        val app = applicationContext
                        write(ArchiveWrite.RESTORE) {
                            val summary = gitLibrary?.let { GitArchive.restore(app,it,records,plan) }
                                ?: LocalArchiveRepository.restore(app, records, plan)
                            if (gitLibrary!=null) "恢复区新增 ${summary.inserted} 份，已有 ${summary.existing} 份，未发布"
                            else app.getString(R.string.backup_import_result, summary.inserted, summary.existing, summary.conflictsKept)
                        }
                    }.showFor(this)
            }
        }
    }

    private fun <T> work(label: String, error: String, operation: () -> T, success: (T) -> Unit) {
        observe(null)
        showStatus(label, busy = true)
        archiveIo.execute {
            val result = runCatching(operation)
            runOnUiThread {
                if (isDestroyed || isFinishing) {
                    (result.getOrNull() as? ByteArray)?.fill(0)
                    return@runOnUiThread
                }
                exportButton.isEnabled = true; importButton.isEnabled = true
                result.fold(success) { showStatus((it as? ArchiveProblem)?.message ?: error) }
            }
        }
    }

    override fun onDestroy() {
        observe(null)
        pendingExport?.fill(0); pendingExport = null
        archiveIo.shutdown()
        super.onDestroy()
    }

    private companion object {
        const val PENDING_WRITE = "archive_pending_write"
        const val SAVE = 901
        const val OPEN = 902
    }
}
