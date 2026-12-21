package dev.airframe

import org.junit.Assert.*
import org.junit.Test

class SheetPullTest {
    @Test fun visibleSpaceSetsTheRequiredPullWhenTheKeyboardIsStillClosing(){
        // Distances from a 360 x 640 dp display with a large font.
        assertTrue(acceptSheetPull(148.75f,675f,2f,832f,308f))
        assertTrue(acceptSheetPull(371.6f,1828f,2f,832f,834f))
        assertFalse(acceptSheetPull(148.75f,675f,2f,832f,834f))
        assertFalse(acceptSheetPull(47f,110f,2f,832f,42f))
        assertFalse(acceptSheetPull(148.75f,-900f,2f,832f,308f))
    }

    @Test fun pageGesturesKeepTheNormalDistanceAndFlingThreshold(){
        val room=Float.POSITIVE_INFINITY
        assertTrue(acceptSheetPull(330f,15f,2f,1600f,room))
        assertFalse(acceptSheetPull(310f,15f,2f,1600f,room))
        assertTrue(acceptSheetPull(66f,1900f,2f,1600f,room))
        assertFalse(acceptSheetPull(57f,1900f,2f,1600f,room))
    }
}
