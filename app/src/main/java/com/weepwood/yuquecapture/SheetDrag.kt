package com.weepwood.yuquecapture

import kotlin.math.abs

/** Screen coordinates stay stable while the handle moves with its parent. */
internal class SheetDrag(private val slop: Float, private val threshold: Float) {
    private var startX = 0f
    private var startY = 0f
    private var active = false
    private var vertical = false

    fun start(x: Float, y: Float) {
        startX = x
        startY = y
        active = true
        vertical = false
    }

    fun move(x: Float, y: Float): Float {
        if (!active) return 0f
        val dy = y - startY
        if (!vertical) {
            val dx = abs(x - startX)
            if (dx > slop && dx > abs(dy)) cancel()
            if (!active || dy <= slop) return 0f
            vertical = true
        }
        return (dy - slop).coerceAtLeast(0f)
    }

    fun finish(x: Float, y: Float): Boolean {
        move(x, y)
        val dismiss = active && vertical && y - startY > threshold
        cancel()
        return dismiss
    }

    fun cancel() { active = false }
}

/** One IME focus request per opening. Losing window focus is not a new opening. */
internal class SheetWindowSession {
    private var active = false
    private var awaitingFocus = false

    fun start() {
        active = true
        awaitingFocus = true
    }

    fun takeFocus(): Boolean {
        if (!awaitingFocus) return false
        awaitingFocus = false
        return true
    }

    fun stop(): Boolean {
        if (!active) return false
        active = false
        awaitingFocus = false
        return true
    }
}
