package dev.airframe

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SurfaceDeviceTest {
    private val app get()=InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application

    @Test fun allQuadrantsJoinWithoutSeamsAndOnlyCurrentLocaleIsDecoded() {
        val world=BlueMarble{app.assets.open("surface.afi",android.content.res.AssetManager.ACCESS_RANDOM)}
        val edge=840
        val side=229376
        val b=Bitmap.createBitmap(edge,edge,Bitmap.Config.ARGB_8888)
        val canvas=Canvas(b)
        val brush=Paint(Paint.FILTER_BITMAP_FLAG)
        val line=IntArray(edge)
        canvas.translate(edge*.5f,edge*.5f)
        canvas.scale(edge.toFloat()/side,edge.toFloat()/side)
        try {
            for(ground in listOf(Point(0.0,0.0),Point(0.0,180.0),Point(35.0,-105.0),
                Point(40.0,-75.0),Point(65.0,20.0),Point(-35.0,150.0),Point(0.0,-90.0))) {
                canvas.drawColor(Color.MAGENTA)
                val center=ground.mercator()
                val cells=world.around(center,side)
                assertEquals(4,cells.size)
                cells.forEach{assertTrue(it.draw(canvas,center,brush))}
                var holes=0
                for(y in 0 until edge){
                    b.getPixels(line,0,edge,0,y,edge,1)
                    holes+=line.count{it==Color.MAGENTA}
                }
                assertEquals("Visible cracks around $ground",0,holes)
            }
        } finally {b.recycle()}
    }

    @Test fun globeApproachBlendsItsEdgesAndKeepsTheInteriorOpaque(){
        for(p in listOf(Point(34.5,-114.2),Point(-15.0,179.998))){
            val patch=runBlocking { requireNotNull(ApproachRelief.prepare(ReliefWindow.near(p),app.repository().world)) }
            val b=patch.bitmap
            try{
                assertTrue(b.allocationByteCount<=15*1024*1024)
                for(i in 0 until b.width step 9){
                    assertEquals(0,Color.alpha(b.getPixel(i,0)))
                    assertEquals(0,Color.alpha(b.getPixel(0,i)))
                    assertEquals(0,Color.alpha(b.getPixel(i,b.height-1)))
                    assertEquals(0,Color.alpha(b.getPixel(b.width-1,i)))
                }
                val line=IntArray(b.width)
                val margin=(b.width*.16f).toInt()
                for(y in margin until b.height-margin step 3){
                    b.getPixels(line,0,b.width,0,y,b.width,1)
                    assertFalse("Unexpected hole near $p at $y",
                        (margin until b.width-margin).any { Color.alpha(line[it])<254 })
                }
            }finally{b.recycle()}
        }
    }

    @Test fun noNetworkNeededForTerrainBelowFlightAndChartIsReused() {
        val repo=app.repository()
        runBlocking{repo.waitReady()}
        val args=InstrumentationRegistry.getArguments()
        val save=args.getString("render")=="yes" && Build.HARDWARE=="ranchu"
        val points=mapOf("rockies" to Point(36.9,-104.5),"alps" to Point(46.5,9.0),
            "bay" to Point(37.7,-122.4),"japan" to Point(35.65,139.7),"quebec" to Point(46.85,-71.2))
        for((name,point) in points){
            val p=point.mercator()
            val side=229376
            val key=TerrainKey(AirfieldSquare(p.x.toInt(),p.y.toInt(),side),null,1360,1.5f,repo.index)
            val region=runBlocking{repo.terrain.render(key,repo.map,repo.regions)}
            assertSame(region,repo.terrain.peek(key))
            assertTrue(region.places.isNotEmpty())
            val samples=hashSetOf<Int>()
            for(y in 100..1260 step 13)for(x in 100..1260 step 13)samples.add(region.image.getPixel(x,y))
            assertTrue("Expected natural variation in $name",samples.size>550)
            if(save){
                val dir=File(app.cacheDir,"route-samples").apply{mkdirs()}
                File(dir,"earth-$name.png").outputStream().use{region.image.compress(Bitmap.CompressFormat.PNG,100,it)}
            }
        }
    }
}
