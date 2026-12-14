package com.weepwood.yuquecapture

import android.app.Activity
import android.os.Build
import android.view.View
import android.view.WindowInsets
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.Executors

internal val io = Executors.newSingleThreadExecutor()
internal val networkIo = Executors.newSingleThreadExecutor()
internal val schedulerIo = Executors.newSingleThreadExecutor()
internal fun Activity.dp(n: Int) = (n * resources.displayMetrics.density + .5f).toInt()
internal fun Activity.insets(view: View, padding: Int = 20) {
    if (Build.VERSION.SDK_INT >= 30) {
        window.setDecorFitsSystemWindows(false)
        view.setOnApplyWindowInsetsListener { v, i ->
            val b = i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
            val p = dp(padding)
            v.setPadding(p+b.left,p+b.top,p+b.right,p+b.bottom)
            i
        }
        view.requestApplyInsets()
    }
}
internal fun Activity.column(): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    setPadding(dp(20),dp(20),dp(20),dp(20))
}
internal fun Activity.label(s: String, size: Float = 16f) = TextView(this).apply { text = s; textSize = size; setPadding(0,dp(8),0,dp(8)) }
