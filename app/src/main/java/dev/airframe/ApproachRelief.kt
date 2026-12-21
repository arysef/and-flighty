package dev.airframe

import android.graphics.*
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import kotlin.math.*

/** A 10-degree piece of the existing day mosaic. Center on a cell boundary so
 * each edge stays at least 3.75 degrees from the tracked position. Wrap input
 * cell ids at the dateline. Geometry stays continuous in its original order. */
internal data class ReliefWindow(val column:Int,val row:Int) {
    val north=90.0-row*2.5
    val west=column*2.5-180.0
    val center=Point(north-5.0,west+5.0).vector()
    fun keys()=List(16){k->(row+k/4)*144+Math.floorMod(column+k%4,144)}
    fun normal(u:Double,v:Double)=Point(north-v*10.0,west+u*10.0).vector()
    companion object {
        fun near(p:Point):ReliefWindow {
            val x=((p.lon+180.0)/2.5).roundToInt()
            val y=((90.0-p.lat)/2.5).roundToInt().coerceIn(2,70)
            return ReliefWindow(x-2,y-2)
        }
    }
}

/** Draw only during the handoff. The large globe would otherwise stretch a
 * few dozen source pixels over the whole display before the regional map
 * becomes visible. Use the exact same 3D projection as the flight path. */
internal class ApproachRelief(val window:ReliefWindow,val bitmap:Bitmap) {
    private val paint=Paint(Paint.FILTER_BITMAP_FLAG)
    private var firstDraw=-1f
    private val mesh=FloatArray((DIVISIONS+1)*(DIVISIONS+1)*2)
    private val normals=Array(mesh.size/2) { i ->
        window.normal((i%(DIVISIONS+1)).toDouble()/DIVISIONS,(i/(DIVISIONS+1)).toDouble()/DIVISIONS)
    }
    fun draw(c:Canvas,x:Float,y:Float,r:Float,basis:Basis,light:Vector3,style:String,progress:Float){
        if(firstDraw<0f)firstDraw=progress
        if(progress<=.22f || firstDraw>=.72f || window.center.dot(basis.forward)<.22f)return
        // Keep the city lights until just before the regional chart at night.
        val day=when(style){
            "Day"->1f
            "Night"->0f
            else->smooth((light.dot(window.center)+.19f)/.42f)
        }
        val alpha=smooth((progress-.22f)/.32f)*(.23f+day*.77f)+
            .77f*(1f-day)*smooth((progress-.58f)/.31f)
        if(alpha<=0f)return
        for(i in normals.indices){
            val n=normals[i]
            mesh[2*i]=x+r*n.dot(basis.right)
            mesh[2*i+1]=y-r*n.dot(basis.up)
        }
        // If storage was slow, let the image arrive gently even after
        // the camera has already begun its descent.
        paint.alpha=(255f*alpha*smooth((progress-firstDraw)/.13f)).roundToInt().coerceIn(0,255)
        c.drawBitmapMesh(bitmap,DIVISIONS,DIVISIONS,mesh,0,null,0,paint)
    }

    companion object {
        private const val DIVISIONS=36
        private const val EDGE=1920
        private fun smooth(v:Float)=v.coerceIn(0f,1f).let{it*it*(3f-2f*it)}

        suspend fun prepare(window:ReliefWindow,world:BlueMarble):ApproachRelief? {
            val cells=withContext(Dispatchers.IO){world.read(window.keys())}
            return withContext(Dispatchers.Default){
                val b=Bitmap.createBitmap(EDGE,EDGE,Bitmap.Config.ARGB_8888)
                val c=Canvas(b)
                val p=Paint(Paint.FILTER_BITMAP_FLAG).apply {
                    colorFilter=ColorMatrixColorFilter(floatArrayOf(
                        1.04f,0f,0f,0f,13f,
                        0f,1.07f,0f,0f,16f,
                        0f,0f,1.03f,0f,13f,
                        0f,0f,0f,1f,0f))
                }
                var done=false
                try {
                    for((i,tile) in cells.withIndex()){
                        ensureActive()
                        val src=BitmapFactory.decodeByteArray(tile.webp,0,tile.webp.size)
                            ?:return@withContext null
                        try{
                            if(src.width!=600 || src.height!=600)return@withContext null
                            val size=EDGE/4
                            val left=i%4*size
                            val top=i/4*size
                            c.drawBitmap(src,null,Rect(left,top,left+size,top+size),p)
                        }finally{src.recycle()}
                    }
                    // A feathered margin keeps the edge invisible at every angle.
                    p.colorFilter=null
                    p.xfermode=PorterDuffXfermode(PorterDuff.Mode.DST_IN)
                    val stops=floatArrayOf(0f,.025f,.09f,.15f,.85f,.91f,.975f,1f)
                    val colors=intArrayOf(0,0,0x80000000.toInt(),Color.BLACK,Color.BLACK,0x80000000.toInt(),0,0)
                    for(i in 0..1){
                        p.shader=LinearGradient(0f,0f,if(i==0)EDGE.toFloat() else 0f,
                            if(i==1)EDGE.toFloat() else 0f,colors,stops,Shader.TileMode.CLAMP)
                        c.drawPaint(p)
                    }
                    ensureActive()
                    b.prepareToDraw()
                    ApproachRelief(window,b).also{done=true}
                }finally{
                    if(!done)b.recycle()
                }
            }
        }
    }
}

/** The short animation owns the bitmap. A slow read never holds up the flight. */
@Composable internal fun rememberApproachRelief(flight:AirborneApproach?):ApproachRelief? {
    if(flight==null || nav.repo.imagery.lowMemory)return null
    val world=nav.repo.world
    return key(flight) {
        produceState<ApproachRelief?>(null,world) {
            value=try { ApproachRelief.prepare(ReliefWindow.near(flight.focus),world) }
            catch(_:java.io.IOException){null}
            catch(e:CancellationException){throw e}
            catch(_:IllegalStateException){null}
            catch(_:ArithmeticException){null}
            catch(_:OutOfMemoryError){null}
        }.value
    }
}
