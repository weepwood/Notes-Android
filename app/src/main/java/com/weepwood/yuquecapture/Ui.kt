package com.weepwood.yuquecapture

import android.app.Activity
import android.content.Context
import android.os.Build
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.view.View
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.Executors

internal val io = Executors.newSingleThreadExecutor()
internal val networkIo = Executors.newSingleThreadExecutor()
internal val schedulerIo = Executors.newSingleThreadExecutor()
internal fun Context.dp(n: Int) = (n * resources.displayMetrics.density + .5f).toInt()

/** setSingleLine can replace the password transformation. Set the type and mask last. */
internal fun EditText.privateInput(action: Int = EditorInfo.IME_ACTION_DONE) {
    isSingleLine = true
    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
    transformationMethod = PasswordTransformationMethod.getInstance()
    importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
    if (Build.VERSION.SDK_INT >= 30) importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO
    isSaveEnabled = false
    imeOptions = action or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_FLAG_NO_EXTRACT_UI
}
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

internal object NotesDesign {
    const val CARD_RADIUS = 12
    const val CARD_PADDING = 16
    const val PAGE_MARGIN = 12
    const val ACTION_GAP = 12
    const val TOUCH = 48
}
internal data class NotesPalette(val dark: Boolean) {
    val background = if(dark) 0xff151815.toInt() else 0xfff2f4f3.toInt()
    val card = if(dark) 0xff222622.toInt() else android.graphics.Color.WHITE
    val text = if(dark) 0xffe6ebe7.toInt() else 0xff242826.toInt()
    val muted = if(dark) 0xffa0ada3.toInt() else 0xff657168.toInt()
    val accent = if(dark) 0xff83c6a0.toInt() else 0xff287a55.toInt()
    val attention = if(dark) 0xffecc481.toInt() else 0xff92520d.toInt()
    val accentSurface = if(dark) 0xff303a32.toInt() else 0xffe8f2eb.toInt()
}
internal val Context.palette get() = NotesPalette(
    resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK == android.content.res.Configuration.UI_MODE_NIGHT_YES)
internal fun Activity.designRounded(color: Int, radius: Int = NotesDesign.CARD_RADIUS) =
    android.graphics.drawable.GradientDrawable().apply { setColor(color); cornerRadius = dp(radius).toFloat() }
internal fun Activity.designRipple(color: Int, radius: Int = NotesDesign.CARD_RADIUS) =
    android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(if(palette.dark) 0x22ffffff else 0x22000000),
        designRounded(color,radius),designRounded(android.graphics.Color.WHITE,radius))
internal fun Activity.designAction(title: String, primary: Boolean, click: () -> Unit) =
    android.widget.Button(this).apply {
        text = title; textSize = 15f; isAllCaps = false
        setTextColor(if(primary) android.graphics.Color.WHITE else palette.accent)
        background = designRipple(if(primary) 0xff287a55.toInt() else palette.accentSurface)
        stateListAnimator = null
        minHeight = dp(NotesDesign.TOUCH)
        minimumHeight = dp(NotesDesign.TOUCH)
        setSingleLine(false)
        setPadding(dp(12),dp(8),dp(12),dp(8))
        setOnClickListener { click() }
    }

internal fun Activity.confirmLocalRemoval(id: String,state: String,after: () -> Unit) {
    val message = if(state=="uncertain") "此小记可能曾经上传成功。仅移除本地记录，不会再上传，也不会删除语雀中的内容。原文仍可在设置的已移除记录中查看。"
        else "仅从本地列表移除，不影响语雀。原文仍可在设置的已移除记录中查看。"
    android.app.AlertDialog.Builder(this).setTitle("移除本地小记？").setMessage(message)
        .setNegativeButton("取消",null).setPositiveButton("移除") { _,_ ->
            io.execute {
                val changed=runCatching { Store(applicationContext).use { it.removeLocal(id,state) } }.getOrDefault(false)
                runOnUiThread {
                    if(isDestroyed || isFinishing) return@runOnUiThread
                    android.widget.Toast.makeText(this,if(changed) "已移除本地记录" else "记录状态已变化，请刷新后重试",android.widget.Toast.LENGTH_SHORT).show()
                    if(changed) after()
                }
            }
        }.showFor(this)
}


internal fun Activity.pageHeader(title: String) = LinearLayout(this).apply {
    gravity = android.view.Gravity.CENTER_VERTICAL
    setPadding(dp(8),dp(8),dp(NotesDesign.PAGE_MARGIN),dp(8))
    val touch = dp(NotesDesign.TOUCH)
    addView(android.widget.ImageButton(context).apply {
        contentDescription = "返回"
        setImageResource(R.drawable.ic_back)
        setColorFilter(palette.text)
        background = designRipple(android.graphics.Color.TRANSPARENT,24)
        setOnClickListener { finish() }
    },LinearLayout.LayoutParams(touch,touch))
    addView(TextView(context).apply {
        text = title
        textSize = 24f
        setTypeface(null,android.graphics.Typeface.BOLD)
        setTextColor(palette.text)
        isAccessibilityHeading = true
        gravity = android.view.Gravity.CENTER_VERTICAL
        minimumHeight = touch
        setPaddingRelative(dp(4),0,0,0)
    },LinearLayout.LayoutParams(0,-2,1f))
}

internal fun Activity.actionBlock() = LinearLayout.LayoutParams(-1,-2).apply {
    topMargin = dp(NotesDesign.ACTION_GAP)
}
