package com.weepwood.yuquecapture

import kotlin.math.abs

/** Coordinates are relative to the fixed parent, never to a moving child. */
internal class FeedPullGesture(private val slop: Float, private val threshold: Float) {
    private var x = 0f
    private var y = 0f
    private var eligible = false
    var dragging = false
        private set
    var armed = false
        private set
    var progress = 0f
        private set

    fun begin(x: Float, y: Float, atTopAndIdle: Boolean) {
        cancel()
        this.x = x
        this.y = y
        eligible = atTopAndIdle
    }

    fun move(x: Float, y: Float, atTopAndIdle: Boolean): Boolean {
        if (!eligible || !atTopAndIdle) {
            cancel()
            return false
        }
        val dy = y - this.y
        val dx = abs(x - this.x)
        if (dragging && dx > slop && dx >= abs(dy)) {
            cancel()
            return false
        }
        if (!dragging) {
            if (maxOf(dx, abs(dy)) <= slop) return false
            if (dy <= dx * 1.5f) {
                cancel()
                return false
            }
            dragging = true
        }
        progress = ((dy - slop) / threshold).coerceIn(0f, 1f)
        armed = if (armed) progress >= 56f / 72f else progress >= 1f
        return true
    }

    fun release(x: Float, y: Float, atTopAndIdle: Boolean): Boolean {
        val fire = dragging && move(x, y, atTopAndIdle) && armed
        cancel()
        return fire
    }

    fun cancel() {
        eligible = false
        dragging = false
        progress = 0f
        armed = false
    }
}
