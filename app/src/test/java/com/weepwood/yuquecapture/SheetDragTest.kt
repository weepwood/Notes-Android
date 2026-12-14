package com.weepwood.yuquecapture

import org.junit.Assert.*
import org.junit.Test

class SheetDragTest {
    private val drag = SheetDrag(8f,48f)

    @Test fun followsAfterSlopAndReturnsIfReversed() {
        drag.start(10f,100f)
        assertEquals(0f,drag.move(10f,106f),0f)
        assertEquals(52f,drag.move(10f,160f),0f)
        assertFalse(drag.finish(10f,120f))
    }

    @Test fun sidewaysGestureNeverClosesSheet() {
        drag.start(0f,0f)
        assertEquals(0f,drag.move(50f,12f),0f)
        assertFalse(drag.finish(0f,90f))
    }

    @Test fun cancelledTouchCannotDismissAndNextGestureWorks() {
        drag.start(0f,0f)
        drag.move(0f,80f)
        drag.cancel()
        assertFalse(drag.finish(0f,100f))
        drag.start(0f,0f)
        assertTrue(drag.finish(0f,60f))
        assertFalse(drag.finish(0f,60f))
    }

    @Test fun preservesOriginalDistanceAndClampsUpwardMovement() {
        drag.start(0f,0f)
        assertEquals(0f,drag.move(0f,-30f),0f)
        assertFalse(drag.finish(0f,48f))
        drag.start(0f,0f)
        assertTrue(drag.finish(0f,49f))
    }

    @Test fun focusOnlyOncePerOpening() {
        val session = SheetWindowSession()
        assertFalse(session.takeFocus())
        session.start()
        assertTrue(session.takeFocus())
        assertFalse(session.takeFocus())
        assertTrue(session.stop())
        assertFalse(session.takeFocus())
        assertFalse(session.stop())
        session.start()
        assertTrue(session.takeFocus())
    }

    @Test fun immediateClosureInvalidatesPendingFocus() {
        val session = SheetWindowSession()
        session.start()
        assertTrue(session.stop())
        assertFalse(session.takeFocus())
    }
}
