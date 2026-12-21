package dev.airframe

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.*
import org.junit.Test

class AircraftCameraTest {
    private val ireland=Point(52.7,-10.0).mercator()
    private val pivot=Offset(540f,800f)
    private fun projection(pose:GlobePose?,tile:WorldPoint=ireland,h:Float=1600f)=aircraftProjection(
        tile,REGIONAL_SIDE.toFloat(),1080f,h,150f,h-150f,0f,0f,.014f,1f,pose)
    private fun move(pose:GlobePose,pan:Float,scale:Float)=pose.transform(
        pivot,Offset(pan,0f),scale,projection(null).home.r,1600f,aircraft=true)

    @Test fun panCanTravelPastTheImageryAndBackWithoutClampingOrExposingItsEdge() {
        val start=projection(null)
        var target=start.pose
        var blended=false
        repeat(74) {
            val before=target.center.lon
            target=move(target,-50f,1f)
            assertTrue(target.center.lon>before)
            val frame=projection(target)
            if(frame.opacity>0) {
                assertTrue(frame.x+frame.unit*REGIONAL_SIDE/2>1080f)
                if(frame.opacity<1f)blended=true
            }
        }
        assertTrue(blended)
        assertEquals(0f,projection(target).opacity,0f)
        repeat(74){target=move(target,50f,1f)}
        assertEquals(1f,projection(target).opacity,0f)
        assertEquals(start.pose.center.lon,target.center.lon,.001)
    }

    @Test fun continuousZoomOutFitsEarthAndIsIndependentOfAnAircraftUpdateOrSheetResize() {
        var pose=projection(null).pose
        repeat(15){pose=move(pose,0f,.5f)}
        assertEquals(1080f*.39f,pose.r,.01f)
        assertEquals(-10.0,pose.center.lon,.001)
        val refreshed=projection(pose,Point(52.2,-7.0).mercator(),2340f)
        assertEquals(pose.center,refreshed.pose.center)
        assertEquals(pose.r,refreshed.pose.r,.01f)
        assertEquals(1170f,refreshed.pose.y,0f)
        assertEquals(0f,refreshed.opacity,0f)
        assertTrue(move(pose,90f,1f).center.lon<pose.center.lon)
    }

    @Test fun regionalAndSphereAgreeAcrossTheDateLine() {
        val center=Point(30.0,179.97).mercator()
        val start=projection(null,center).pose
        val across=move(start,-200f,1f)
        assertTrue(across.center.lon<0)
        val frame=projection(across,center)
        assertEquals(340f,frame.x,1f)
        assertEquals(1f,frame.opacity,0f)
    }
}
