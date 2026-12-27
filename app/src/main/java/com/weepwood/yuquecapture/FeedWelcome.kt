package com.weepwood.yuquecapture

import android.content.Context
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** Empty-state artwork and instructions never cover the floating capture action. */
internal class FeedWelcome(private val host: Context) : LinearLayout(host) {
    private val artwork = ImageView(host).apply {
        setImageResource(R.drawable.ic_first_note)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val title = TextView(host).apply {
        setTextColor(host.palette.text)
        setTypeface(null,Typeface.BOLD)
        textSize = 20f
        gravity = Gravity.CENTER
    }
    private val hint = TextView(host).apply {
        setTextColor(host.palette.muted)
        textSize = 14f
        gravity = Gravity.CENTER
        setPadding(0,host.dp(8),0,0)
    }
    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        visibility = GONE
        setPadding(host.dp(20),0,host.dp(20),0)
        addView(artwork,LayoutParams(-2,-2).apply { bottomMargin = host.dp(16) })
        addView(title)
        addView(hint)
    }
    fun describe(draft: Boolean) {
        title.text = if (draft) "还有一条草稿" else "写下第一条小记"
        hint.text = if (draft) "点「继续写」，接着上次的想法。" else "轻点加号开始记录，离线也能保存。"
    }
    override fun onMeasure(widthMeasureSpec: Int,heightMeasureSpec: Int) {
        val available = MeasureSpec.getSize(heightMeasureSpec)
        artwork.visibility = if (available >= host.dp(300)) VISIBLE else GONE
        super.onMeasure(widthMeasureSpec,heightMeasureSpec)
    }
}
