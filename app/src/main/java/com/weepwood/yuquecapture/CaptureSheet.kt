package com.weepwood.yuquecapture

import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.text.InputType
import android.widget.*

/** Native modal window anchored above the IME; no new Activity or duplicate draft store. */
internal class CaptureSheet(
    private val host: HistoryActivity,
    private val onSaved: () -> Unit,
    private val onClosed: () -> Unit
) : Dialog(host) {
    private lateinit var controller: CaptureController
    private lateinit var editor: EditText

    override fun onCreate(state: android.os.Bundle?) {
        super.onCreate(state)
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        val d = host::dp
        val palette = host.palette
        val radius = d(NotesDesign.CARD_RADIUS).toFloat()
        val panel = object : LinearLayout(host) {
            override fun onMeasure(w: Int,h: Int) {
                val preferred = d(340)
                val available = View.MeasureSpec.getSize(h)
                val height = if(View.MeasureSpec.getMode(h)==View.MeasureSpec.UNSPECIFIED) preferred else minOf(preferred,available)
                super.onMeasure(w,View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY))
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(palette.card)
                cornerRadii = floatArrayOf(radius,radius,radius,radius,0f,0f,0f,0f)
            }
            setPadding(d(16),d(8),d(16),d(12))
        }
        val handle = FrameLayout(host).apply {
            contentDescription = "下滑关闭编辑窗口，保留草稿"
            val bar = View(host).apply { background = host.designRounded(palette.muted,3); alpha = .45f }
            addView(bar,FrameLayout.LayoutParams(d(32),d(4),Gravity.CENTER))
            var start = 0f
            setOnTouchListener { v,e ->
                when(e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { start=e.rawY; true }
                    MotionEvent.ACTION_UP -> {
                        if(e.rawY-start>d(48)) dismiss() else v.performClick()
                        true
                    }
                    MotionEvent.ACTION_MOVE,MotionEvent.ACTION_CANCEL -> true
                    else -> false
                }
            }
        }
        panel.addView(handle,LinearLayout.LayoutParams(-1,d(20)))
        val header = LinearLayout(host).apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(TextView(host).apply {
            text = "新建小记"; textSize=20f; setTypeface(null,Typeface.BOLD); setTextColor(palette.text)
        },LinearLayout.LayoutParams(0,-2,1f))
        header.addView(ImageButton(host).apply {
            contentDescription = "关闭编辑窗口"
            setImageResource(R.drawable.ic_close); setColorFilter(palette.text)
            background=host.designRipple(Color.TRANSPARENT,NotesDesign.CARD_RADIUS)
            setOnClickListener { dismiss() }
        },LinearLayout.LayoutParams(d(48),d(48)))
        panel.addView(header)
        editor=EditText(host).apply {
            id=R.id.editor
            hint="记录此刻的想法…"; textSize=16f
            gravity=Gravity.TOP or Gravity.START
            inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            background=null
            setPadding(0,d(6),0,d(8))
            setTextColor(palette.text); setHintTextColor(palette.muted)
            importantForAutofill=View.IMPORTANT_FOR_AUTOFILL_NO
            isSaveEnabled=false
            isVerticalScrollBarEnabled=true
        }
        panel.addView(editor,LinearLayout.LayoutParams(-1,0,1f))
        val footer=LinearLayout(host).apply { gravity=Gravity.CENTER_VERTICAL }
        val status=TextView(host).apply { textSize=12f; setTextColor(palette.muted); setPadding(0,0,d(8),0) }
        footer.addView(status,LinearLayout.LayoutParams(0,-2,1f))
        val save=Button(host).apply { id=R.id.save; text="保存小记"; textSize=15f; minWidth=d(112) }
        footer.addView(save,LinearLayout.LayoutParams(-2,d(48)))
        panel.addView(footer)
        setContentView(panel)
        setCanceledOnTouchOutside(true)
        window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(.28f)
            setGravity(Gravity.BOTTOM)
            setLayout(-1,-2)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
            setWindowAnimations(R.style.NotesSheetAnimation)
        }
        controller=CaptureController(host,editor,save,status,{ dismiss() },onSaved)
        setOnDismissListener {
            controller.deactivate()
            host.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(editor.windowToken,0)
            onClosed()
        }
    }

    override fun onStart() {
        super.onStart()
        window?.setLayout(-1,-2)
        controller.activate()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if(hasFocus && ::controller.isInitialized) controller.focus()
    }

    override fun onStop() {
        if(::controller.isInitialized) controller.deactivate()
        super.onStop()
    }
}
