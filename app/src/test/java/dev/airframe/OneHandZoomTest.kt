package dev.airframe

import org.junit.Assert.*
import org.junit.Test

class OneHandZoomTest {
    @Test fun downMagnifiesAndUpReversesWithoutLifting() {
        val zoom=OneHandZoom(8f,1f,upToZoomIn=false)
        assertEquals(1f,zoom.step(7f),0f)
        assertEquals(2f,zoom.step(148f),1e-6f)
        assertEquals(.25f,zoom.step(-148f),1e-6f)
        assertEquals(2f,zoom.step(.2f),1e-6f)
    }
    @Test fun mapScaleMatchesTheReferenceAcrossShortAndLongDrags() {
        // Measured relative to the fixed point at the second press.
        val reference=listOf(129.504f to .5448f,-140.58f to 1.9088f,100.536f to .6301f,
            34.08f to .8829f,63.90f to .7600f,136.32f to .5275f,154.212f to .4807f)
        for((dy,expected) in reference) {
            val zoom=OneHandZoom(8f,1f,upToZoomIn=true)
            assertEquals("Drag distance $dy",expected,zoom.step(dy),.013f*expected)
        }
    }
    @Test fun slowGesturesAndHighDpiKeepTheSameSpeed() {
        for(density in listOf(1f,2.75f,3f,4f))for(count in listOf(1,6,35,105,230)) {
            val zoom=OneHandZoom(8f*density,density,true)
            var scale=1f
            for(i in 0..count)scale*=zoom.step(-148f*density*i/count)
            assertEquals(2f,scale,.00004f)
            for(i in count downTo 0)scale*=zoom.step(-148f*density*i/count)
            assertEquals(1f,scale,.00004f)
        }
    }
}
