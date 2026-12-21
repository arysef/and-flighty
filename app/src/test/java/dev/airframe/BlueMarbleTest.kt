package dev.airframe

import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.File
import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class BlueMarbleTest {
    private val file=File("src/main/assets/surface.afi")
    private val side=229376

    @Test fun allCellsAreBoundedIndependentWebpImages() {
        DataInputStream(file.inputStream().buffered()).use { src ->
            assertEquals(0x41464931,src.readInt())
            val sizes=IntArray(144*72){src.readInt()}
            assertTrue(sizes.all{it in 20..512_000})
            assertEquals(file.length(),4L*(sizes.size+1)+sizes.sum())
            for(size in sizes){
                assertEquals(0x52494646,src.readInt()) // RIFF
                assertEquals(size-8,Integer.reverseBytes(src.readInt()))
                assertEquals(0x57454250,src.readInt()) // WEBP
                assertEquals(size-12,src.skipBytes(size-12))
            }
            assertEquals(-1,src.read())
        }
    }

    @Test fun reusesTheLocalCellsAndWrapsTheInternationalDateLine() {
        var opened=0
        val data=BlueMarble{opened++;file.inputStream()}
        val a=Point(0.0,179.998).mercator()
        val b=Point(0.0,-179.998).mercator()
        val east=data.around(a,side)
        val west=data.around(b,side)
        assertEquals(4,east.size)
        assertEquals(east,west)
        assertEquals(2,opened)
        assertEquals(setOf(0,143),east.map{it.id%144}.toSet())
        for(tile in east) {
            val mesh=tile.mesh(a)
            assertTrue(mesh.all{it.isFinite() && abs(it)<280000})
        }
    }

    @Test fun adjacentCornersMatchAndALatitudeBandDoesNotDrift() {
        val atlas=BlueMarble{file.inputStream()}
        for(lat in listOf(-70.0,0.0,35.0,65.0,80.0)) {
            val center=Point(lat,-75.0).mercator()
            val cells=atlas.around(center,side)
            assertEquals(4,cells.size)
            val (a,b,c,d)=cells.map{it.mesh(center)}
            for(i in a.indices step 4){
                assertEquals(a[i+2],b[i],.02f)
                assertEquals(c[i+2],d[i],.02f)
                if(i>0)assertTrue(a[i+1]>a[i-3])
            }
            assertEquals(a.last(),c[1],.02f)
            assertEquals(0f,c[1],.02f)
            assertEquals(0f,b[0],.02f)
            assertEquals(-75.0,cells.last().west,.00001)
            assertEquals(lat,cells.last().north,.00001)
        }
    }

    @Test fun approachMosaicContainsThePlaneAndReadsSeamCellsInDrawingOrder(){
        val data=BlueMarble{file.inputStream()}
        for(lat in listOf(-85.0,-57.0,-1.25,0.0,35.1,66.1,85.0))
            for(lon in listOf(-180.0,-179.9,-103.9,0.0,1.25,178.74,179.999,180.0)){
                val focus=Point(lat,lon)
                val window=ReliefWindow.near(focus)
                val u=(lon-window.west)*.1
                val v=(window.north-lat)*.1
                assertTrue(u in .375..0.625 && v in .375..0.625)
                val normal=window.normal(u,v)
                assertEquals(1f,focus.vector().dot(normal),.000001f)
                val ids=window.keys()
                assertEquals(16,ids.distinct().size)
                assertTrue(ids.all{it in 0 until 144*72})
                val cells=data.read(ids)
                assertEquals(ids,cells.map{it.id})
                for((i,cell) in cells.withIndex()){
                    val corner=window.normal(i%4*.25,i/4*.25)
                    assertEquals(1f,Point(cell.north,cell.west).vector().dot(corner),.000001f)
                }
            }
    }

    @Test fun readingTheApproachMosaicDoesNotEvictTheRegionalCells(){
        val data=BlueMarble{file.inputStream()}
        val plane=Point(35.0,-110.0)
        val small=data.around(plane.mercator(),side)
        val large=data.read(ReliefWindow.near(plane).keys())
        assertTrue(large.containsAll(small))
        data.read(ReliefWindow.near(Point(-22.0,151.0)).keys())
        assertEquals(small,data.around(plane.mercator(),side))
    }

    @Test fun widerFlightCameraIsCoveredWithinTheDecoderLimit() {
        for(lat in -84..84 step 4)for(lon in -180..180 step 5) {
            val keys=surfaceKeys(Point(lat.toDouble(),lon.toDouble()).mercator(),REGIONAL_SIDE)
            assertTrue(keys.size in 1..9)
            assertEquals(keys.distinct(),keys)
        }
    }

    @Test fun smallSquareNeverNeedsMoreThanFourCells() {
        for(lat in -84..84 step 3)for(lon in -180..180 step 7){
            val center=Point(lat.toDouble(),lon.toDouble()).mercator()
            val keys=surfaceKeys(center,side)
            assertTrue(keys.size in 1..4)
            assertTrue(keys.all{it in 0 until 144*72})
            assertEquals(keys.distinct(),keys)
        }
        assertThrows(IllegalStateException::class.java){
            BlueMarble{ByteArrayInputStream(ByteArray(20))}.around(WorldPoint(0.0,0.0),side)
        }
    }
}
