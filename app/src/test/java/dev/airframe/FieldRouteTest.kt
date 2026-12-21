package dev.airframe

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class FieldRouteTest {
    private val bounds=IntSize(1080,1480)
    private val pivot=Offset(540f,740f)
    private val gate=FieldCamera(630.0,1130.0,649.0)
    private val jfk=Point(40.6413,-73.7781).mercator()
    private val route=FieldRoute(jfk,4200.0)

    @Test fun rapidMinusPressesFromHeathrowCountEvenBetweenFrames() {
        val lhr=FieldRoute(Point(51.47,-.4543).mercator(),4200.0)
        val buttons=FieldZoomButtons()
        var target=gate
        repeat(14){
            // All taps arrive while the display still shows the same gate.
            target=requireNotNull(buttons.press(gate,.55f,bounds,lhr))
        }
        assertEquals(gate.span/.55f.toDouble().pow(14),target.span,target.span*.00001)
        assertEquals(gate.center,target.center)
        assertEquals(1f,lhr.blend(target),0f)
        repeat(10){target=buttons.press(gate,.55f,bounds,lhr)?:target}
        assertEquals(1080f*.39f,lhr.frame(target,bounds).pose.r,.01f)
        assertNull(buttons.press(gate,.55f,bounds,lhr))
        val closer=requireNotNull(buttons.press(gate,1.9f,bounds,lhr))
        assertEquals(target.span/1.9f,closer.span,closer.span*.00001)
    }

    @Test fun gesturesAndRecenterDiscardTheUnfinishedZoom() {
        val buttons=FieldZoomButtons()
        repeat(8){buttons.press(gate,.55f,bounds,route)}
        val panned=route.transform(gate,pivot,Offset(202f,-85f),.79f,bounds)
        buttons.clear()
        val next=requireNotNull(buttons.press(panned,1.9f,bounds,route))
        assertEquals(panned.center,next.center)
        assertEquals(panned.span/1.9f,next.span,.00001)
        buttons.clear()
        assertEquals(gate.span/.55f,requireNotNull(buttons.press(gate,.55f,bounds,route)).span,.00001)
    }

    @Test fun standaloneAirportButtonsAccumulateOnlyWithinTheAirfieldLimits() {
        val buttons=FieldZoomButtons()
        var target=gate
        repeat(8){target=requireNotNull(buttons.press(gate,.55f,bounds,null))}
        assertEquals(48000.0,target.span,0.0)
        assertNull(buttons.press(gate,.55f,bounds,null))
        repeat(10){target=requireNotNull(buttons.press(gate,1.9f,bounds,null))}
        assertEquals(125.0,target.span,0.0)
        assertNull(buttons.press(gate,1.9f,bounds,null))
        assertEquals(gate.center,target.center)
    }

    @Test fun zoomAtGateKeepsTheHeldPointAndRetainsMetrePrecision() {
        val anchor=Offset(265.25f,480.75f)
        fun position(c:FieldCamera)=WorldPoint(
            c.x+(anchor.x-pivot.x)*c.span/bounds.width,
            c.y-(anchor.y-pivot.y)*c.span/bounds.width)
        val fixed=position(gate)
        var c=gate
        repeat(240){c=route.transform(c,anchor,Offset.Zero,.988f,bounds)}
        assertEquals(fixed.x,position(c).x,.00001)
        assertEquals(fixed.y,position(c).y,.00001)
        assertEquals(125.0,route.transform(gate,anchor,Offset.Zero,32f,bounds).span,0.0)
    }

    @Test fun zoomOutAndBackNeverStopsAtTheFormerAirportBoundary() {
        var c=gate
        var blended=false
        val initial=route.frame(c,bounds).pose
        repeat(74) {
            val before=route.frame(c,bounds).pose
            c=route.transform(c,pivot,Offset.Zero,.84f,bounds)
            val pose=route.frame(c,bounds).pose
            assertEquals(max(1080f*.39f,before.r*.84f),pose.r,pose.r*.0002f)
            assertTrue(distanceMiles(initial.center,pose.center)<.06)
            if(route.blend(c)>0f && route.blend(c)<1f)blended=true
        }
        assertTrue(blended)
        assertEquals(1f,route.blend(c),0f)
        assertEquals(1080f*.39f,route.frame(c,bounds).pose.r,.1f)
        val shifted=route.transform(c,pivot,Offset(318f,0f),1f,bounds)
        assertTrue(distanceMiles(initial.center,route.frame(shifted,bounds).pose.center)>1000)
        assertEquals(shifted,route.animate(shifted,gate,bounds,0f))
        assertEquals(gate,route.animate(shifted,gate,bounds,1f))
        assertEquals(0f,route.blend(gate),0f)
    }

    @Test fun panAloneLeavesTheFieldAndComesBackAcrossTheDateLine() {
        val airport=FieldRoute(Point(54.0,179.97).mercator(),1800.0)
        var c=gate
        repeat(36){c=airport.transform(c,pivot,Offset(-430f,0f),1f,bounds)}
        assertEquals(1f,airport.blend(c),0f)
        assertTrue(airport.frame(c,bounds).pose.center.lon<0)
        repeat(36){c=airport.transform(c,pivot,Offset(430f,0f),1f,bounds)}
        assertEquals(gate.x,c.x,.0001)
        assertEquals(0f,airport.blend(c),0f)
    }

    @Test fun scheduledShortFlightCanReachTheWholeEarthWithoutAnAirportPlan() {
        val pose=GlobePose(1080f,Point(51.5,-.5),540f,740f,3200f)
        val wide=pose.transform(pivot,Offset.Zero,.02f,3200f,1480f,wholeEarth=true)
        assertEquals(1080f*.39f,wide.r,.01f)
        assertTrue(wide.transform(pivot,Offset(340f,0f),1f,3200f,1480f,wholeEarth=true).center.lon< -30)
    }

    @Test fun globeKeepsItsCenterAcrossExpansionAndThePolarTileLimit() {
        val airport=FieldRoute(Point(82.0,164.0).mercator(),3000.0)
        var c=FieldCamera(0.0,0.0,3_000_000.0)
        repeat(9){c=airport.transform(c,pivot,Offset(0f,165f),1f,bounds)}
        val start=airport.frame(c,bounds).pose
        assertTrue(start.center.lat>85.05 && start.center.lat<=89.851)
        val larger=airport.frame(c,IntSize(1536,2100)).pose
        assertEquals(start.center,larger.center)
        assertEquals(start.r/start.width,larger.r/larger.width,.001f)
        assertEquals(1050f,larger.y,0f)
    }
}
