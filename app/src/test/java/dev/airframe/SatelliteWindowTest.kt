package dev.airframe

import org.junit.Assert.*
import org.junit.Test

class SatelliteWindowTest {
    private fun map(lat:Double,lon:Double,scale:Float,w:Float=1080f,h:Float=1600f):SatelliteWindow? {
        val r=AirborneApproach.globeRadius(1f,1f,scale,lat)
        return SatelliteWindow.at(GlobePose(w,Point(lat,lon),w*.5f,h*.5f,r),h)
    }

    @Test fun gradualZoomLoadsBetterDetailAndEveryPreviewCoversItsTarget() {
        val initial=map(51.95,-4.0,1080f/140000)!!
        val close=map(51.95,-4.0,8f*1080/140000)!!
        assertTrue(initial.z>=10)
        assertTrue(close.z>=initial.z+2)
        assertTrue(initial.coarser().covers(initial))
        assertTrue(close.coarser().covers(close))
        assertTrue(initial.covers(close))
        assertEquals(initial,map(51.95001,-4.00001,1080f/140000))
        assertNull(map(51.95,-4.0,.0003f))
    }

    @Test fun oceanDateLineAndTabletsStayWithinTheTileAndMemoryBudget() {
        for(w in listOf(675f,1080f,1600f,2560f,3200f))for(z in listOf(.002f,.012f,.03f,.099f)){
            for(lat in listOf(-81.0,0.0,52.0,82.0)){
                val a=map(lat,179.999,z,w,w*2.12f)?:continue
                val b=map(lat,-179.999,z,w,w*2.12f)!!
                assertTrue(a.cols*a.rows<=48 && maxOf(a.cols,a.rows)<=12)
                assertTrue(a.coarser().covers(b))
                assertTrue(a.tiles.any{it.x==0})
                assertTrue(a.tiles.any{it.x==(1 shl a.z)-1})
                assertEquals(a.tiles.size,a.tiles.distinct().size)
                assertTrue(a.tiles.all{it.y in 0 until (1 shl a.z)})
            }
        }
        assertNull(map(86.0,0.0,.015f))
    }

    @Test fun previousDownloadFadesBeforeItCanBecomeAnInsetRectangle() {
        val area=map(51.95,-4.0,.032f)!!
        val initial=GlobePose(1080f,Point(51.95,-4.0),540f,800f,
            AirborneApproach.globeRadius(1f,1f,.032f,51.95))
        val weights=(100 downTo 25).map{area.coverage(initial.copy(r=initial.r*it/100f),1600f)}
        assertEquals(1f,weights.first(),.001f)
        assertTrue(weights.any{it>.1f && it<.9f})
        assertTrue(weights.zipWithNext().all{(a,b)->a>=b})
        assertEquals(0f,weights.last(),.001f)
        assertEquals(0f,area.coverage(initial.copy(center=Point(51.95,1.0)),1600f),.001f)
    }

    @Test fun offlineTitlesDistinguishLandAndWaterNearTheFlight() {
        val names=MapNames{java.io.File("src/main/assets/map-names.tsv").inputStream()}
        val wales=names.near(Point(51.95,-4.0).mercator(),REGIONAL_SIDE)
        assertTrue(wales.any{it.name=="WALES" && !it.water})
        assertTrue(wales.any{it.name=="Bristol Channel" && it.water})
        assertFalse(wales.any{it.name=="NEW SOUTH WALES"})
    }

    @Test fun roadsAndBordersKeepTheSamePhysicalWidthAsThePreviewSharpens() {
        for(z in 7..14){
            val area=SatelliteWindow(z,6,6,4,5)
            val coarse=area.coarser()
            assertEquals(area.strokeScale(z)*area.side,coarse.strokeScale(z)*coarse.side,.001)
        }
    }

    @Test fun onlyAStandardTileIndexIsInThePublicUrl() {
        val tile=SatelliteTile(9,250,169)
        assertEquals("https://a.tiles.maps.eox.at/wmts/1.0.0/s2cloudless-2025_3857/default/g/9/169/250.jpg",tile.url.toString())
        assertNull(tile.url.query)
    }
}
