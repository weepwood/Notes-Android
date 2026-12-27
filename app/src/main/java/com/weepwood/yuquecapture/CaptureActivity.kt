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
        controller.activate(incoming,selection)
        selection = null
        incoming = null
    }
    override fun onStop() {
        selection = controller.selection()
        controller.deactivate()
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
        fromFeed = fromFeed || intent.getBooleanExtra("from_feed",false)
        setIntent(intent)
        sharedText(intent)?.let(controller::receive)
    }
    override fun onSaveInstanceState(out: Bundle) {
        out.putBoolean("from_feed",fromFeed)
        (selection ?: controller.selection()).save(out)
        super.onSaveInstanceState(out)
    }
}
