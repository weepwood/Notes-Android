package com.weepwood.yuquecapture

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.*

/** Standalone editor remains available to share targets, widgets and quick settings. */
class CaptureActivity : Activity() {
    private lateinit var controller: CaptureController
    private var fromFeed = false
    private var incoming: String? = null
    private var selection: DraftSelection? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (state==null || state.getBoolean("routing")) {
            val target=state?.getString("library") ?: GitLibraries(this).default()
            if (target!=null) {
                route(target,intent,state?.getString("routing_draft") ?: newGitId())
                return
            }
        }
        DraftJournal.prepare(applicationContext)
        val root = FrameLayout(this).apply { setBackgroundColor(palette.card) }
        val panel = layoutInflater.inflate(R.layout.activity_capture,root,false) as CapturePanel
        root.addView(panel)
        setContentView(root)
        insets(root,0)
        fromFeed = state?.getBoolean("from_feed") ?: intent.getBooleanExtra("from_feed",false)
        incoming = if(state == null) sharedText(intent) else null
        selection = DraftSelection.read(state)
        controller = panel.bind(this,false,::returnFromEditor)
        findViewById<EditText>(R.id.editor).postDelayed({
            schedulerIo.execute { runCatching { SyncWorker.schedule(applicationContext) } }
        },700)
    }

    override fun onStart() {
        super.onStart()
        if (!::controller.isInitialized) return
        controller.activate(incoming,selection)
        selection = null
        incoming = null
    }
    override fun onStop() {
        if (::controller.isInitialized) {
            selection = controller.selection()
            controller.deactivate()
        }
        super.onStop()
    }
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if(hasFocus && ::controller.isInitialized) controller.focus()
    }

    private fun returnFromEditor() {
        if(fromFeed) startActivity(Intent(this,HistoryActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        finish()
    }
    private fun sharedText(intent: Intent): String? = when(intent.action) {
        Intent.ACTION_SEND -> intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
        Intent.ACTION_PROCESS_TEXT -> intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()
        else -> null
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val target=GitLibraries(this).default()
        if (target!=null) {
            route(target,intent,newGitId())
            return
        }
        if (!::controller.isInitialized) { finish(); return }
        fromFeed = fromFeed || intent.getBooleanExtra("from_feed",false)
        setIntent(intent)
        sharedText(intent)?.let(controller::receive)
    }
    private var routing: String? = null
    private var routeDraft: String? = null
    private fun route(target: String,source: Intent,id: String) {
        routing=target
        routeDraft=id
        val shared=sharedText(source)
        val edit=gitIntent(GitEditorActivity::class.java,target).putExtra(DRAFT_KEY,id)
        if (shared.isNullOrBlank()) {
            startActivity(edit); finish(); return
        }
        setIntent(source)
        background(task={
            GitStore(applicationContext,target).use { vault ->
                vault.transaction {
                    if (vault.draft(id)==null && vault.read(id)==null)
                        vault.saveDraft(GitDraft(id,null,0,shared,System.currentTimeMillis()))
                }
            }
        },failed={ message("分享尚未保存，请在来源应用重新分享"); finish() }) {
            startActivity(edit)
            finish()
        }
    }
    override fun onSaveInstanceState(out: Bundle) {
        if (routing!=null) {
            out.putBoolean("routing",true); out.putString("library",routing); out.putString("routing_draft",routeDraft)
            super.onSaveInstanceState(out); return
        }
        out.putBoolean("from_feed",fromFeed)
        (selection ?: controller.selection()).save(out)
        super.onSaveInstanceState(out)
    }
}
