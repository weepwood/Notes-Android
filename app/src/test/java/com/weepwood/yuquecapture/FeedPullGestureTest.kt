package com.weepwood.yuquecapture

import org.junit.Assert.*
import org.junit.Test

class FeedPullGestureTest {
    private val g = FeedPullGesture(8f,72f)
    private fun down(ok: Boolean = true) = g.begin(0f,0f,ok)
    private fun move(y: Int, x: Int = 0) = g.move(x.toFloat(),y.toFloat(),true)
    private fun up(y: Int) = g.release(0f,y.toFloat(),true)

    @Test fun preservesTapAndDoesNotFireFromUpAlone() {
        down(); assertFalse(move(8)); assertFalse(up(100))
    }
    @Test fun rejectsMidListBusyHorizontalAndUpwardStarts() {
        down(false); assertFalse(move(100)); assertFalse(up(100))
        down(); assertFalse(move(10,22)); assertFalse(move(120)); assertFalse(up(120))
        down(); assertFalse(move(-20)); assertFalse(move(120)); assertFalse(up(120))
    }
    @Test fun thresholdWithHysteresisFiresOnce() {
        down(); assertTrue(move(44)); assertEquals(.5f,g.progress,0f)
        move(79); assertFalse(g.armed)
        move(80); assertTrue(g.armed)
        move(65); assertTrue(g.armed)
        assertTrue(up(64)); assertFalse(up(100))
    }
    @Test fun reversingAndShortPullCancel() {
        down(); move(77); assertFalse(up(77))
        down(); move(100); move(63); assertFalse(g.armed); assertFalse(up(75))
        down(); move(100); assertFalse(up(10))
    }
    @Test fun interruptionOrSecondPointerCannotRestart() {
        down(); move(90); g.cancel(); assertFalse(move(100)); assertFalse(up(100))
        down(); move(90); assertFalse(g.release(0f,90f,false))
        down(); move(90); assertFalse(g.move(0f,90f,false)); assertFalse(up(90))
    }

    @Test fun dominantSidewaysMotionAfterTheFirstVerticalMoveAbortsTheGesture() {
        down()
        assertTrue(move(12))
        assertFalse(move(90,210))
        assertFalse(up(100))
        down()
        assertTrue(move(90))
        assertFalse(g.release(220f,90f,true))
    }
}
