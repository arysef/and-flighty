package dev.airframe

import androidx.compose.ui.geometry.Offset
import java.io.File
import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class GlobeDetailTest {
    @Test fun turnKeepsDetailAndPanDoesNotClampAViewRestoredBeyondTheNewFit() {
        val tall=MapWindow(1080f,2340f,2340f*.464f)
        val wide=MapWindow(2340f,1080f,1080f*.464f)
        for(factor in listOf(.8f,1.8f,2.4f,4.9f,9.6f,22f)) {
            val before=GlobePose(tall.width,Point(-3.0,-106.0),540f,tall.middle,1080f*factor)
            val turned=tall.place(before,wide)
            assertEquals(factor,globeZoom(turned.r,turned.width,wide.height),.0001f)
            // The list can conceal part of the portrait window. That is
            // independent of the texture resolution and zoom scale.
            assertEquals(DetailWindow.at(before,970f,tall.height)?.level,
                DetailWindow.at(turned,wide.height,wide.height)?.level)
            val next=turned.transform(Offset(1170f,wide.middle),Offset(12f,0f),1f,
                if(factor<1f)2100f else 900f,wide.height,wide.height)
            assertEquals(turned.r,next.r,0f)
            assertNotEquals(turned.center.lon,next.center.lon,1e-6)
        }
    }

    @Test fun cellsSpanTheDateLineWithoutReflectingThePoles() {
        for(level in DetailLevel.entries) {
            assertTrue(level.width<=2400 && level.height<=3072)
            assertTrue(level.width*level.height*2<14*1024*1024)
            assertTrue(level.across<=20 && level.cell<=level.decoded)
            for(lat in listOf(-90.0,-46.7,0.0,78.4,90.0)){
                val a=DetailWindow.near(Point(lat,179.999),level)
                val b=DetailWindow.near(Point(lat,-179.999),level)
                assertEquals(a,b)
                assertTrue(a.contains(Point(lat,-179.97)))
                assertFalse(a.contains(Point(lat,0.0)))
                val ids=(0 until level.down).flatMap{a.keys(it)}
                assertTrue(ids.all{it in 0 until 72*144})
                assertEquals(level.down*level.across,ids.distinct().size)
                assertEquals(143,a.keys(0)[level.across/2-1]%144)
                assertEquals(0,a.keys(0)[level.across/2]%144)
                val expected=ids.map{it/288*72+it%144/2}.distinct().sorted()
                if(level==DetailLevel.RANGE)assertTrue(a.regionKeys().isEmpty())
                else assertEquals(expected,a.regionKeys())
            }
        }
    }

    @Test fun onlyLargeCamerasRequestTheVisibleGeography() {
        val view=GlobePose(1080f,Point(4.0,179.8),540f,1500f,990f)
        assertNull(DetailWindow.at(view,900f))
        for((scale,expected) in listOf(2.1f to DetailLevel.RANGE,6f to DetailLevel.REGION,12f to DetailLevel.LOCAL)){
            val pose=view.copy(r=view.width*scale)
            val area=DetailWindow.at(pose,900f)!!
            assertEquals(expected,area.level)
            val mark=Basis(pose.center).fromScreen(0f,(pose.y-.53f*900)/pose.r)!!.position()
            assertTrue(area.contains(mark))
            assertTrue(abs(wrapped(area.x*360.0-180.0-mark.lon))<=1.26)
            assertTrue(abs(90-area.y*180.0-mark.lat)<=1.26)
            assertTrue(area.x in 0f..1f && area.y in 0f..1f)
        }
    }

    @Test fun oneHandedZoomKeepsTheHeldTownThroughAllThreeDetailLevels(){
        for(lat in listOf(-49.0,3.2,34.0))for(lon in listOf(-179.9,-94.4,179.9)){
            val start=GlobePose(1080f,Point(lat,lon),540f,840f,1030f)
            for(finger in listOf(Offset(433f,601f),Offset(730f,465f))) {
                val pin=Basis(start.center).fromScreen((finger.x-start.x)/start.r,(start.y-finger.y)/start.r)!!
                for(steps in listOf(1,15,75,180)){
                    var at=start
                    val zoom=OneHandZoom(22f,2.625f,true)
                    for(i in 0..2*steps){
                        val dy=-(22f+4*140f*2.625f)*(1f-abs(i.toFloat()/steps-1f))
                        at=at.transform(finger,Offset.Zero,zoom.step(dy),start.r,987f)
                        val b=Basis(at.center)
                        val actual=Offset(at.x+at.r*b.right.dot(pin),at.y-at.r*b.up.dot(pin))
                        val drift=(actual-finger).getDistance()
                        assertTrue("At $i / $steps, drift $drift",drift<1.0f)
                        if(i==steps){
                            assertEquals(16f*start.r,at.r,.23f)
                            assertTrue(b.forward.dot(pin)>.988f)
                            assertTrue(DetailWindow.at(at,987f)!!.contains(pin.position()))
                        }
                    }
                    assertTrue("Failed to return to the original location",at.framedLike(start))
                }
            }
        }
    }

    @Test fun aDeepRouteResetIsReversibleAndUsesEvenMagnificationSteps(){
        val original=GlobePose(1080f,Point(35.6,174.0),530f,1280f,16_000f)
        val far=GlobePose(1080f,Point(40.0,-120.0),540f,1060f,1000f)
        val quarter=original.reframe(far,.25f)
        assertEquals(8000f,quarter.r,.01f)
        assertTrue(abs(wrapped(quarter.center.lon-original.center.lon))<8)
        val middle=original.reframe(far,.5f)
        assertEquals(4000f,middle.r,.01f)
        assertEquals(2000f,original.reframe(far,.75f).r,.01f)
        for(i in 0..120){
            val position=original.reframe(far,i/120f)
            assertTrue(position.framedLike(far.reframe(original,1f-i/120f)))
            assertTrue(position.r in far.r..original.r)
        }
    }

    @Test fun portraitsLeaveExtraDetailBeyondBothEnds(){
        val width=1080f
        val visible=2340f
        for(scale in listOf(2.8f,4.75f,4.8f,7.1f,9.55f,13f,18f)){
            val pose=GlobePose(width,Point(37.2,-106.8),width*.5f,visible*.487f,width*scale)
            val area=DetailWindow.at(pose,visible)!!
            val projection=Basis(pose.center)
            for(px in listOf(0f,width*.5f,width))for(py in listOf(0f,visible)){
                val map=projection.fromScreen((px-pose.x)/pose.r,(pose.y-py)/pose.r)!!.position()
                assertTrue("Uncovered corner at $scale, $map",area.contains(map))
            }
        }
    }

    @Test fun largerRegionSurvivesCacheTurnoverAndReverseOrder() {
        val area=DetailWindow.near(Point(39.9,-103.5),DetailLevel.REGION)
        val ids=area.regionKeys()
        val atlas=RegionAtlas{File("src/main/assets/regions.afm").inputStream()}
        val first=ids.flatMap{atlas.cells(listOf(it))}
        assertTrue(first.size>8)
        val expected=first.map{it.west to it.north}
        repeat(2){
            val actual=atlas.cells(ids.reversed()).map{it.west to it.north}
            assertEquals(expected.reversed(),actual)
        }
    }
}
