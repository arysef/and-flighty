package dev.airframe

import org.junit.Test
import org.junit.Assert.*
import kotlin.math.*

class LandingViewportTest {
    @Test fun landingDuringOpenKeepsTheAircraftPivotAndScaleAcrossBothRenderers() {
        for((width,height) in listOf(1080f to 873f,2244f to 462f,720f to 1398f)){
            for(focus in listOf(Point(33.94,-118.41),Point(-41.4,179.9),Point(65.0,-152.5))){
                val view=LandingViewport.approach(focus,width,height,2.8f,92f)
                for(i in 0..100) {
                    val p=i/100f
                    if(AirborneApproach.opacityAt(p)<=0)continue
                    val current=view.opening(focus,p)
                    val scale=regionalScale(width,height)*AirborneApproach.regionalRatio(p)
                    assertEquals(width/scale,current.span.toFloat(),.04f)
                    val offset=focus.mercator().relativeTo(current.center)
                    assertEquals(0.0,offset.x,1e-6)
                    assertEquals(regionalPivot(height,2.8f,92f),height*.5f-offset.y.toFloat()*scale,.002f)
                }
                assertSame(view,view.opening(focus,1f))
            }
        }
    }

    @Test fun matchesTheLastFrameAcrossTheDateLineAndFinishesExactlyOnTheField() {
        val field=Point(1.0,179.97).mercator()
        val start=LandingViewport(Point(1.08,-179.89).mercator(),78500.0)
        val gate=FieldCamera(-1640.0,2157.0,648.0)
        assertTrue(start.near(field))
        val a=start.camera(field,gate,0f)
        assertTrue(a.x in 15000.0..16000.0)
        assertEquals(78500.0,a.span,0.0)
        assertEquals(sqrt(a.span*gate.span),start.camera(field,gate,.5f).span,.001)
        assertEquals(gate,start.camera(field,gate,1f))
        var before=a
        for(i in 1..120) {
            val next=start.camera(field,gate,i/120f)
            assertTrue(next.span<before.span)
            assertTrue(abs(next.x-gate.x)<=abs(before.x-gate.x))
            assertTrue(abs(next.y-gate.y)<=abs(before.y-gate.y))
            before=next
        }
    }
    @Test fun noCrossContinentFlightForAnUnrelatedFieldOrPannedViewport() {
        val frame=LandingViewport(Point(33.95,-118.37).mercator(),78500.0)
        assertTrue(frame.near(Point(33.941,-118.409).mercator()))
        assertFalse(frame.near(Point(40.64,-73.78).mercator()))
        assertFalse(frame.copy(span=6000.0).near(Point(33.91,-118.51).mercator()))
        assertFalse(frame.copy(span=Double.NaN).near(frame.center))
        val same=frame.camera(frame.center,FieldCamera(1000.0,300.0,frame.span),.5f)
        assertEquals(FieldCamera(500.0,150.0,frame.span),same)
    }
}
