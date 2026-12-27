package com.weepwood.yuquecapture

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Canvas
import android.graphics.Paint
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.ListView

/** A stable touch coordinate space and a non-clickable overlay, not a list header. */
// Created by HistoryActivity with its already-configured ListView and callbacks.
@SuppressLint("ViewConstructor")
internal class FeedRefreshLayout(
    host: Activity,
    private val list: ListView,
    private val canRefresh: () -> Boolean,
    private val requestRefresh: () -> Unit
) : FrameLayout(host) {
    private val pull = FeedPullGesture(ViewConfiguration.get(host).scaledTouchSlop.toFloat(), host.dp(72).toFloat())
    private val ring = object : View(host) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = host.palette.accent
            style = Paint.Style.STROKE
            strokeWidth = host.dp(3).toFloat()
            strokeCap = Paint.Cap.ROUND
        }
        override fun onDraw(canvas: Canvas) {
            val pad = width * .24f
            canvas.drawArc(pad,pad,width-pad,height-pad,-90f,
                if (refreshing) 265f else 20f + 320f * pull.progress,false,paint)
        }
    }
    private val travel = host.dp(48).toFloat()
    private var refreshing = false
    private var spinning: ValueAnimator? = null
    private var captured = false

    init {
        addView(list,LayoutParams(-1,-1))
        ring.background = host.designRounded(host.palette.card,20)
        ring.elevation = host.dp(3).toFloat()
        ring.visibility = INVISIBLE
        ring.accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        addView(ring,LayoutParams(host.dp(40),host.dp(40),Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = host.dp(8)
        })
    }

    private fun available() = !refreshing && canRefresh() && !list.canScrollVertically(-1)

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                captured = false
                pull.begin(event.x,event.y,available())
            }
            MotionEvent.ACTION_MOVE -> if (event.pointerCount == 1 && pull.move(event.x,event.y,available())) {
                captured = true
                parent?.requestDisallowInterceptTouchEvent(true)
                paintPull()
                return true // Framework sends one CANCEL to ListView.
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> pull.cancel()
        }
        return false
    }

    // This container only consumes vertical drags; the separate refresh menu is
    // the accessible click action. Treating a tap as refresh would be misleading.
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!captured) return super.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> if (pull.dragging) {
                if (event.pointerCount == 1 && pull.move(event.x,event.y,available())) paintPull()
                else abortPull()
            }
            MotionEvent.ACTION_POINTER_DOWN -> abortPull()
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_UP -> {
                captured = false
                parent?.requestDisallowInterceptTouchEvent(false)
                val fire = event.actionMasked == MotionEvent.ACTION_UP && event.pointerCount == 1 &&
                    pull.release(event.x,event.y,available())
                pull.cancel()
                if (fire) requestRefresh()
                if (!refreshing) hideRing()
            }
        }
        return true
    }

    private fun abortPull() {
        pull.cancel()
        if (!refreshing) hideRing()
    }

    private fun describe(text: String) {
        if (ring.contentDescription != text) ring.contentDescription = text
    }

    private fun paintPull() {
        ring.animate().cancel()
        ring.visibility = VISIBLE
        ring.alpha = pull.progress
        ring.translationY = if (ValueAnimator.areAnimatorsEnabled()) (pull.progress - 1f) * travel else 0f
        describe(if (pull.armed) "松开刷新" else "下拉刷新")
        ring.invalidate()
    }

    fun setRefreshing(value: Boolean, initial: Boolean = false) {
        if (value) describe(if (initial) "正在读取小记" else "正在刷新")
        if (refreshing == value) return
        refreshing = value
        pull.cancel()
        if (!value) {
            hideRing()
            return
        }
        ring.animate().cancel()
        ring.alpha = 1f
        ring.translationY = 0f
        ring.visibility = VISIBLE
        ring.invalidate()
        updateSpin()
    }

    private fun updateSpin() {
        spinning?.cancel()
        spinning = null
        ring.rotation = 0f
        if (!refreshing || !isAttachedToWindow || !isShown || windowVisibility != VISIBLE ||
            !ValueAnimator.areAnimatorsEnabled()) return
        spinning = ValueAnimator.ofFloat(0f,360f).apply {
            duration = 900L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener { ring.rotation = it.animatedValue as Float }
            start()
        }
    }

    private fun hideRing() {
        if (ring.visibility != VISIBLE) return
        updateSpin()
        ring.animate().cancel()
        if (ValueAnimator.areAnimatorsEnabled() && isAttachedToWindow) {
            ring.animate().alpha(0f).translationY(-travel).setDuration(140L)
                .withEndAction { ring.visibility = INVISIBLE }.start()
        } else ring.visibility = INVISIBLE
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (refreshing) updateSpin()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateSpin()
    }

    override fun onDetachedFromWindow() {
        spinning?.cancel()
        spinning = null
        ring.animate().cancel()
        captured = false
        pull.cancel()
        if (!refreshing) ring.visibility = INVISIBLE
        super.onDetachedFromWindow()
    }
}
