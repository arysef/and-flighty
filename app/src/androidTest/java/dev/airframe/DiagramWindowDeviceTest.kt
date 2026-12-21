package dev.airframe

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DiagramWindowDeviceTest {
    @Test fun aMovingGateViewMatchesTheFullAirportDrawing() {
        val app=InstrumentationRegistry.getInstrumentation().targetContext
        Assume.assumeTrue(app.packageName=="dev.airframe.personal.debug")
        val repo=app.repository()
        runBlocking{repo.waitReady()}
        Assume.assumeTrue(repo.ui.value.settings.sample && !repo.ui.value.connected)
        val width=432
        val height=612
        val previous=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888)
        val current=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888)
        try{
            var visibleAirports=0
            for((code,terminal,gate) in listOf(Triple("JFK","8","1"),Triple("LAX","TB","154"))){
                val airport=repo.index[code]!!
                val layout=runBlocking{repo.atlas.load(airport,null)}!!
                val source=layout.diagram!!
                assertNotNull(layout.findGate(terminal,gate))
                val target=layout.camera(terminal,gate)
                val crop=DiagramWindow(source)
                var painted=false
                fun verify(span:Float,dx:Float,dy:Float){
                    val scale=width/span
                    val left=target.x.toFloat()+dx-.5f*span
                    val top=-target.y.toFloat()+dy-height/(2f*scale)
                    val unit=1.7f/scale
                    fun draw(image:Bitmap,partial:Boolean){
                        image.eraseColor(0xff1d2834.toInt())
                        val c=Canvas(image)
                        c.scale(scale,scale)
                        c.translate(-left,-top)
                        val p=Paint(Paint.ANTI_ALIAS_FLAG)
                        val paths=if(partial)crop.shapes(left,top,span,height/scale,unit) else source.paths
                        source.drawShapes(c,p,unit,paths)
                        c.setBitmap(null)
                    }
                    draw(previous,false)
                    draw(current,true)
                    if(!painted){
                        painted=(0 until height step 20).any{y->(0 until width step 20).any{x->
                            previous.getPixel(x,y)!=0xff1d2834.toInt()
                        }}
                    }
                    if(!previous.sameAs(current)){
                        val a=IntArray(width*height)
                        val b=IntArray(width*height)
                        previous.getPixels(a,0,width,0,0,width,height)
                        current.getPixels(b,0,width,0,0,width,height)
                        var changed=0
                        var high=0
                        var error=0L
                        for(i in a.indices)if(a[i]!=b[i]){
                            changed++
                            val diff=(0..16 step 8).maxOf{shift->
                                kotlin.math.abs((a[i] shr shift and 255)-(b[i] shr shift and 255))
                            }
                            high=maxOf(diff,high)
                            error+=diff.toLong()
                        }
                        // Android rasterizers quantize AA coverage slightly differently
                        // with a smaller path bound. Bound every channel and the total
                        // error, including a single displaced edge with a larger delta.
                        assertTrue("$code $span $dx $dy count=$changed max=$high total=$error",
                            high<=3 && error*100<=width*height)
                    }
                }
                verify(649f,0f,0f)
                verify(585f,9f,14f)
                verify(315f,0f,0f)
                verify(130f,-210f,162f)
                verify(2000f,850f,-610f)
                verify(1450f,850f,-545f)
                verify(649f,0f,0f)
                if(painted)visibleAirports++
            }
            assertEquals(2,visibleAirports)
        }finally{previous.recycle();current.recycle()}
    }
}
