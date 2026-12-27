package com.weepwood.yuquecapture

import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout

/** Native modal window anchored above the IME; no new Activity or duplicate draft store. */
internal class CaptureSheet(
    private val host: HistoryActivity,
    private val selection: DraftSelection?,
    private val onSaved: () -> Unit,
    private val onClosed: () -> Unit
) : Dialog(host) {
    private lateinit var controller: CaptureController
    private val session = SheetWindowSession()

    fun currentSelection() = controller.selection()

    override fun onCreate(state: android.os.Bundle?) {
        super.onCreate(state)
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        val d = host::dp
        val palette = host.palette
        val radius = d(NotesDesign.CARD_RADIUS).toFloat()
        val panel = View.inflate(host,R.layout.activity_capture,null) as CapturePanel
        panel.background = GradientDrawable().apply {
            setColor(palette.card)
            cornerRadii = floatArrayOf(radius,radius,radius,radius,0f,0f,0f,0f)
        }
        controller = panel.bind(host,true,{ dismiss() },onSaved)
        panel.findViewById<FrameLayout>(R.id.drag_handle).apply {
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
        setContentView(panel)
        setCanceledOnTouchOutside(true)
        window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(.28f)
            setGravity(Gravity.BOTTOM)
            setLayout(-1,-2)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
            // IME resize owns vertical motion; avoid adding another full-height slide.
            setWindowAnimations(if (android.animation.ValueAnimator.areAnimatorsEnabled()) R.style.NotesSheetAnimation else 0)
        }
    }

    override fun onStart() {
        super.onStart()
        window?.setLayout(-1,-2)
        session.start()
        controller.activate(selection = selection)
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
