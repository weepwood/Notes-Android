package com.weepwood.yuquecapture

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.text.TextWatcher
import android.text.Editable
import java.util.UUID
import android.widget.*
import android.view.inputmethod.InputMethodManager

class CaptureActivity : Activity() {
    private lateinit var editor: EditText
    private lateinit var save: Button
    private lateinit var status: TextView
    private var saving = false
    private var queuedShare: String? = null
    private var draftId = UUID.randomUUID().toString()
    private val prefs by lazy { getSharedPreferences("draft", MODE_PRIVATE) }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setContentView(R.layout.activity_capture)
        insets(findViewById(R.id.root))
        editor = findViewById(R.id.editor)
        save = findViewById(R.id.save)
        status = findViewById(R.id.status)
        val incoming = if (state == null) sharedText(intent) else null
        val draft = state?.getString("body") ?: prefs.getString("body", "").orEmpty()
        val recoveredShare = prefs.getString("queued_share",null)
        draftId = state?.getString("draftId") ?: prefs.getString("id",null) ?: draftId
        editor.setText(listOfNotNull(draft.takeIf { it.isNotBlank() }, recoveredShare?.takeIf { it.isNotBlank() }, incoming?.takeIf { it.isNotBlank() }).joinToString("\n\n"))
        editor.setSelection(editor.length())
        if (recoveredShare != null || incoming != null) {
            prefs.edit().putString("id",draftId).putString("body",editor.text.toString()).remove("queued_share").apply()
        }
        editor.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (!saving) prefs.edit().putString("id",draftId).putString("body",s.toString()).apply()
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        editor.requestFocus()
        editor.post { if (!isFinishing) getSystemService(InputMethodManager::class.java).showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT) }
        findViewById<Button>(R.id.history).setOnClickListener { if (!saving) returnFromEditor() }
        save.setOnClickListener { persist() }
        // Enqueue recovery off the first-frame path; offline jobs remain durable.
        editor.postDelayed({ schedulerIo.execute { runCatching { SyncWorker.schedule(applicationContext) } } },700)
    }
    private fun returnFromEditor() {
        if (intent.getBooleanExtra("from_feed",false)) {
            startActivity(Intent(this,HistoryActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }
        finish()
    }
    private fun sharedText(intent: Intent): String? = when (intent.action) {
        Intent.ACTION_SEND -> intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
        Intent.ACTION_PROCESS_TEXT -> intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()
        else -> null
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        editor.requestFocus()
        editor.post { if (!isFinishing) getSystemService(InputMethodManager::class.java).showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT) }
        val incoming = sharedText(intent)?.takeIf { it.isNotBlank() } ?: return
        if (saving) {
            queuedShare = listOfNotNull(queuedShare,incoming).joinToString("\n\n")
            prefs.edit().putString("queued_share",queuedShare).apply()
        } else {
            editor.append(if (editor.text.isBlank()) incoming else "\n\n"+incoming)
            editor.setSelection(editor.length())
        }
    }
    private fun persist() {
        val body = editor.text.toString()
        if (saving || body.isBlank()) return
        saving = true
        save.isEnabled = false
        editor.isEnabled = false
        status.text = "正在保存到本地…"
        io.execute {
            val result = runCatching {
                check(prefs.edit().putString("id",draftId).putString("body",body).commit())
                Store(applicationContext).use { it.add(draftId,body) }
            }
            if (result.isSuccess) {
                if (prefs.getString("id",null)==draftId) prefs.edit().remove("id").remove("body").commit()
                schedulerIo.execute { runCatching { SyncWorker.schedule(applicationContext) } }
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (result.isSuccess) {
                    val next = queuedShare
                    queuedShare = null
                    Toast.makeText(this, "已保存到本地", Toast.LENGTH_SHORT).show()
                    if (next == null) { editor.setText(""); returnFromEditor() }
                    else {
                        draftId = UUID.randomUUID().toString()
                        saving = false
                        editor.isEnabled = true; save.isEnabled = true
                        editor.setText(next); editor.setSelection(editor.length())
                        prefs.edit().putString("id",draftId).putString("body",next).remove("queued_share").apply()
                        status.text = "本地优先 · 后台同步"
                        editor.requestFocus()
                    }
                } else {
                    saving = false
                    queuedShare?.let { editor.append("\n\n"+it) }; queuedShare = null
                    prefs.edit().putString("id",draftId).putString("body",editor.text.toString()).remove("queued_share").apply()
                    if (result.exceptionOrNull() is DraftAlreadySavedException) {
                        draftId = UUID.randomUUID().toString()
                        prefs.edit().putString("id",draftId).putString("body",editor.text.toString()).apply()
                        status.text = "原草稿已保存；当前内容保留。确认后再次保存为新小记。"
                    } else status.text = "本地保存失败，内容仍保留，请重试"
                    editor.isEnabled = true
                    save.isEnabled = true
                }
            }
        }
    }
    override fun onPause() {
        if (::editor.isInitialized && !saving) prefs.edit().putString("id",draftId).putString("body",editor.text.toString()).apply()
        super.onPause()
    }
    override fun onSaveInstanceState(out: Bundle) {
        out.putString("body",editor.text.toString())
        out.putString("draftId",draftId)
        super.onSaveInstanceState(out)
    }
}
