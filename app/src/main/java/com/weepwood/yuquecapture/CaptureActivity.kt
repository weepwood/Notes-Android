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

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setContentView(R.layout.activity_capture)
        insets(findViewById(R.id.root),NotesDesign.CARD_PADDING)
        findViewById<LinearLayout>(R.id.root).setBackgroundColor(palette.background)
        fromFeed = state?.getBoolean("from_feed") ?: intent.getBooleanExtra("from_feed",false)
        incoming = if(state == null) sharedText(intent) else null
        controller = CaptureController(this,findViewById(R.id.editor),findViewById(R.id.save),
            findViewById(R.id.status),::returnFromEditor)
        findViewById<Button>(R.id.history).setOnClickListener { returnFromEditor() }
        findViewById<EditText>(R.id.editor).postDelayed({
            schedulerIo.execute { runCatching { SyncWorker.schedule(applicationContext) } }
        },700)
    }

    override fun onStart() {
        super.onStart()
        controller.activate(incoming)
        incoming = null
    }
    override fun onStop() {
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
        super.onSaveInstanceState(out)
    }
}
