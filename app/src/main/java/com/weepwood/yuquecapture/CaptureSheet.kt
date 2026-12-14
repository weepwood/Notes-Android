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
import android.text.InputType
import android.widget.*

/** Native modal window anchored above the IME; no new Activity or duplicate draft store. */
internal class CaptureSheet(
    private val host: HistoryActivity,
    private val onSaved: () -> Unit,
    private val onClosed: () -> Unit
) : Dialog(host) {
    private lateinit var controller: CaptureController
    private val session = SheetWindowSession()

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
            // The separate 48dp close button is the keyboard / TalkBack equivalent.
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            val bar = View(host).apply { background = host.designRounded(palette.muted,3); alpha = .45f }
            addView(bar,FrameLayout.LayoutParams(d(32),d(4),Gravity.CENTER))
            val slop = android.view.ViewConfiguration.get(host).scaledTouchSlop.toFloat()
            val drag = SheetDrag(slop,d(48).toFloat())
            var offset = 0f
            fun settle() {
                panel.animate().cancel()
                if (!android.animation.ValueAnimator.areAnimatorsEnabled()) panel.translationY = 0f
                else if (panel.translationY != 0f) panel.animate().translationY(0f)
                    .setDuration(160L).setInterpolator(android.view.animation.DecelerateInterpolator()).start()
            }
            var tracking = false
            var downX = 0f
            var downY = 0f
            var tap = false
            fun withinSlop(x: Float, y: Float) = kotlin.math.abs(x - downX) <= slop && kotlin.math.abs(y - downY) <= slop
            setOnTouchListener { view, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        panel.animate().cancel()
                        offset = panel.translationY
                        downX = e.rawX; downY = e.rawY
                        drag.start(downX,downY)
                        tap = true
                        tracking = true
                    }
                    MotionEvent.ACTION_MOVE -> if (tracking) {
                        tap = tap && withinSlop(e.rawX,e.rawY)
                        panel.translationY = (offset + drag.move(e.rawX,e.rawY)).coerceAtMost(panel.height.toFloat())
                    }
                    MotionEvent.ACTION_UP -> if (tracking) {
                        tracking = false
                        if (drag.finish(e.rawX,e.rawY)) dismiss() else {
                            settle()
                            if (tap && withinSlop(e.rawX,e.rawY)) view.performClick()
                        }
                    }
                    MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                        tracking = false
                        drag.cancel()
                        settle()
                    }
                }
                true
            }
        }
        panel.addView(handle,LinearLayout.LayoutParams(-1,d(32)))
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
        val editor=EditText(host).apply {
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
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            // IME resize owns vertical motion; avoid adding another full-height slide.
            setWindowAnimations(if (android.animation.ValueAnimator.areAnimatorsEnabled()) R.style.NotesSheetAnimation else 0)
        }
        controller=CaptureController(host,editor,save,status,{ dismiss() },onSaved)
    }

    override fun onStart() {
        super.onStart()
        window?.setLayout(-1,-2)
        session.start()
        controller.activate()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && session.takeFocus()) controller.focus()
    }

    override fun onStop() {
        // Dialog dispatches OnDismiss asynchronously. A late callback could clear a
        // freshly reopened sheet or hide its keyboard. Let Android detach the IME.
        if (session.stop()) {
            controller.deactivate()
            onClosed()
        }
        super.onStop()
    }
}
