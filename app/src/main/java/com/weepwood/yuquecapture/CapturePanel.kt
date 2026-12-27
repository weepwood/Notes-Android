package com.weepwood.yuquecapture

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.util.AttributeSet
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView

/** Keep the editor and both actions reachable above the IME, including in split screen. */
internal class CapturePanel(context: Context, attrs: AttributeSet) : LinearLayout(context,attrs) {
    private var sheet = false
    private var compactMode: Boolean? = null
    private val density = resources.displayMetrics.density
    private fun dp(n: Int) = (density * n + .5f).toInt()

    fun bind(host: Activity, sheet: Boolean, close: () -> Unit, saved: () -> Unit = {}): CaptureController {
        this.sheet = sheet
        findViewById<TextView>(R.id.capture_title).apply {
            setTextColor(host.palette.text)
            if (!sheet) textSize = 24f
        }
        for (id in listOf(R.id.close_capture,R.id.compact_close)) {
            findViewById<ImageButton>(id).apply {
                setColorFilter(host.palette.text)
                background = host.designRipple(Color.TRANSPARENT)
                setOnClickListener { close() }
            }
        }
        return CaptureController(host,findViewById(R.id.editor),findViewById(R.id.save),
            findViewById(R.id.status),close,saved)
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val available = MeasureSpec.getSize(heightSpec)
        val height = when {
            MeasureSpec.getMode(heightSpec) == MeasureSpec.UNSPECIFIED -> dp(340)
            sheet -> minOf(dp(340),available)
            else -> available
        }
        val largeFont = resources.configuration.fontScale >= 1.4f
        val compact = height < dp(if (largeFont) 260 else 210)
        if (compactMode != compact) {
            compactMode = compact
            val side = dp(if (compact) 12 else 16)
            setPadding(side,dp(if (compact) 2 else 8),side,dp(if (compact) 4 else 12))
            findViewById<View>(R.id.drag_handle).visibility = if (sheet && !compact) VISIBLE else GONE
            findViewById<View>(R.id.capture_header).visibility = if (compact) GONE else VISIBLE
            findViewById<View>(R.id.compact_close).visibility = if (compact) VISIBLE else GONE
            findViewById<EditText>(R.id.editor).apply {
                val vertical = dp(if (compact) 2 else 6)
                setPadding(0,vertical,0,vertical)
            }
            findViewById<TextView>(R.id.status).maxLines = if (compact) 1 else 3
            findViewById<Button>(R.id.save).setText(
                if (compact || largeFont) R.string.capture_save_short else R.string.capture_save
            )
        }
        super.onMeasure(widthSpec,MeasureSpec.makeMeasureSpec(height,MeasureSpec.EXACTLY))
    }
}
