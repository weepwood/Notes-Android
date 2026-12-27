package com.weepwood.yuquecapture

import android.app.Activity
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast

/** Never put editable content in saved instance state. The journal owns the text. */
internal data class DraftSelection(val id: String, val start: Int, val end: Int) {
    fun save(out: Bundle) {
        out.putString("editor_id",id)
        out.putInt("editor_start",start)
        out.putInt("editor_end",end)
    }
    companion object {
        fun read(state: Bundle?): DraftSelection? = state?.getString("editor_id")?.let {
            DraftSelection(it,state.getInt("editor_start"),state.getInt("editor_end"))
        }
    }
}

/** Shared editor for the feed sheet and the standalone system capture entry. */
internal class CaptureController(
    private val activity: Activity,
    private val editor: EditText,
    private val save: Button,
    private val status: TextView,
    private val close: () -> Unit,
    private val onSaved: () -> Unit = {}
) {
    private val app = activity.applicationContext
    private var active = false
    private var epoch = 0
    private var busy = false
    private var binding = false
    private var draftId = ""
    private var displayedBody = ""
    private var changedElsewhere = false

    init {
        editor.setTextColor(activity.palette.text)
        editor.setHintTextColor(activity.palette.muted)
        editor.imeOptions = editor.imeOptions or EditorInfo.IME_FLAG_NO_EXTRACT_UI or
            EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        if (Build.VERSION.SDK_INT >= 30)
            editor.importantForContentCapture = android.view.View.IMPORTANT_FOR_CONTENT_CAPTURE_NO
        status.setTextColor(activity.palette.muted)
        save.background = activity.designRipple(0xff287a55.toInt())
        save.setTextColor(android.graphics.Color.WHITE)
        save.isAllCaps = false
        save.stateListAnimator = null
        editor.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (active && !binding && !busy) {
                    val edited = s.toString()
                    if (DraftJournal.update(app,draftId,edited,expected = displayedBody)) {
                        displayedBody = edited
                    } else {
                        // Another entry point changed the same journal. Keep both texts for review.
                        if (edited.isNotBlank() && edited != DraftJournal.read(app).body)
                            DraftJournal.share(app,edited,true)
                        changedElsewhere = true
                        recoverDraft()
                    }
                }
                updateButton()
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        save.setOnClickListener { persist() }
        updateButton()
    }

    fun selection() = DraftSelection(draftId,editor.selectionStart,editor.selectionEnd)

    fun activate(incoming: String? = null, selection: DraftSelection? = null) {
        if(active) { incoming?.let(::receive); return }
        active = true
        epoch++
        val initial = DraftJournal.read(app)
        val recover = initial.body.isNotEmpty() || initial.queued.isNotEmpty() || initial.saving
        val current = if(!incoming.isNullOrBlank()) DraftJournal.share(app,incoming,recover) else initial
        bind(current)
        if (selection?.id == current.id && incoming.isNullOrBlank()) {
            val length = editor.length()
            editor.setSelection(selection.start.coerceIn(0,length),selection.end.coerceIn(0,length))
        }
        if(recover) recoverDraft() else {
            setBusy(false)
            status.text = "本地优先 · 后台同步"
            focus()
        }
    }

    fun deactivate() {
        active = false
        epoch++
        updateButton()
    }

    fun receive(text: String) {
        if(text.isBlank()) return
        val next = DraftJournal.share(app,text,!active || busy)
        if(active && !busy) { bind(next); focus() }
        else if(active) status.text = "分享内容已暂存"
    }

    fun focus() {
        if(!active || busy) return
        editor.requestFocus()
        val current = epoch
        editor.post {
            if (!valid(current) || busy || !editor.hasWindowFocus() || !editor.hasFocus()) return@post
            if (Build.VERSION.SDK_INT >= 30) editor.windowInsetsController?.show(WindowInsets.Type.ime())
            else activity.getSystemService(InputMethodManager::class.java)
                .showSoftInput(editor,InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun valid(current: Int) = active && current == epoch && !activity.isDestroyed && !activity.isFinishing

    private fun bind(state: DraftState) {
        binding = true
        draftId = state.id
        displayedBody = state.body
        if(editor.text.toString() != state.body) {
            editor.setText(state.body)
            editor.setSelection(editor.length())
        }
        binding = false
        updateButton()
    }

    private fun updateButton() {
        save.isEnabled = active && !busy && editor.text.isNotBlank()
        save.alpha = if(save.isEnabled) 1f else .5f
    }

    private fun setBusy(value: Boolean) {
        busy = value
        editor.isEnabled = !value
        updateButton()
    }

    private fun recoverDraft() {
        setBusy(true)
        status.text = "正在恢复草稿…"
        val current = epoch
        io.execute {
            val result = runCatching { DraftJournal.recover(app) }
            activity.runOnUiThread {
                if(!valid(current)) return@runOnUiThread
                if(result.isSuccess) {
                    val latest = DraftJournal.read(app)
                    if(latest.queued.isNotBlank() || latest.saving) { recoverDraft(); return@runOnUiThread }
                    bind(latest)
                    setBusy(false)
                    status.text = if (changedElsewhere) "草稿在其他窗口有改动，请核对内容" else "已恢复草稿"
                    changedElsewhere = false
                    focus()
                } else status.text = "草稿恢复失败 · 关闭后重新打开重试"
            }
        }
    }

    private fun persist() {
        if(!active || busy) return
        val id = draftId
        val body = editor.text.toString()
        if(body.isBlank()) return
        if(!DraftJournal.begin(app,id,body)) { recoverDraft(); return }
        setBusy(true)
        status.text = "正在保存到本地…"
        val current = epoch
        io.execute {
            val result = runCatching { DraftJournal.persist(app,id,body) }
            // Confirm the exact stored UUID and body, not just a newly allocated draft ID.
            val saved = result.isSuccess || runCatching {
                Store(app).use { it.find(id)?.body == body }
            }.getOrDefault(false)
            val recovered = if(result.isFailure) runCatching { DraftJournal.recover(app) } else result
            schedulerIo.execute { runCatching { SyncWorker.schedule(app) } }
            activity.runOnUiThread {
                if(!valid(current)) return@runOnUiThread
                if(recovered.isFailure) {
                    status.text = "保存结果需恢复 · 关闭后重新打开"
                    return@runOnUiThread
                }
                val latest = DraftJournal.read(app)
                if(latest.queued.isNotBlank() || latest.saving) { recoverDraft(); return@runOnUiThread }
                bind(latest)
                setBusy(false)
                if(saved) {
                    Toast.makeText(activity,"已保存到本地",Toast.LENGTH_SHORT).show()
                    onSaved()
                    if(latest.body.isBlank()) close() else {
                        status.text = "本地优先 · 后台同步"
                        focus()
                    }
                } else {
                    status.text = "本地保存失败，草稿仍保留，请重试"
                    focus()
                }
            }
        }
    }
}
