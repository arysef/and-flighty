package dev.airframe

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.ceil

/** Keep the complex FAA polygons in one texture while moving the camera.
 * The service's live terminals, gates, labels and runways stay vector sharp.
 * In a close-up go back to drawing the unscaled source geometry. */
internal class DiagramInk(val image:Bitmap,val frame:RectF) {
    fun covers(scale:Float)=frame.width()*scale <= 1.55f*image.width
}

/** The JFK diagram alone has almost 14,000 vertices. Build a local
 * subset for a close view. Include entire rings, in source winding order,
 * so crossing or surrounding the window doesn't create a false edge.
 * Each surface owns its own window. Panning one cannot mutate another. */
internal class DiagramWindow(private val data:AirportDiagram) {
    private val bounds=data.layers.map { layer->layer.map{ring->
        RectF(ring[0],ring[1],ring[0],ring[1]).apply{
            for(i in 2 until ring.size step 2)union(ring[i],ring[i+1])
        }
    }}
    private var visible:List<Path>?=null
    private val area=RectF()
    fun shapes(left:Float,top:Float,width:Float,height:Float,unit:Float):List<Path>{
        val edge=5f*unit
        val right=left+width+edge
        val bottom=top+height+edge
        val old=visible
        if(old!=null && area.contains(left-edge,top-edge,right,bottom) &&
            area.width()<width*3.5f && area.height()<height*3.5f)return old
        area.set(left-edge,top-edge,right,bottom)
        area.inset(-width*.21f,-height*.21f)
        return data.pathsWhere{layer,i->RectF.intersects(bounds[layer][i],area)}.also{visible=it}
    }
}

internal fun AirportDiagram.drawShapes(c:Canvas,paint:Paint,unit:Float,paths:List<Path> = this.paths) {
    paint.shader=null
    paint.pathEffect=null
    paint.strokeJoin=Paint.Join.ROUND
    fun draw(layer:Int, color:Long, width:Float=0f) {
        paint.style=if(width==0f) Paint.Style.FILL else Paint.Style.STROKE
        paint.color=color.toInt()
        paint.strokeWidth=width*unit
        c.drawPath(paths[layer],paint)
    }
    draw(0,0xff415761)
    draw(0,0xff59717b,.65f)
    draw(1,0xff536771)
    draw(1,0xff768994,.52f)
    c.save()
    c.translate(1.15f*unit,2.25f*unit)
    draw(2,0x68081320)
    c.restore()
    draw(2,0xff8195a4)
    draw(2,0xffafc3d1,.63f)
}

internal class DiagramCache(context: Context) {
    private val compact=context.getSystemService(ActivityManager::class.java).let{it.isLowRamDevice || it.memoryClass<192}
    private val cache=object:LruCache<AirportDiagram,DiagramInk>((if(compact)10 else 28)*1024){
        override fun sizeOf(key:AirportDiagram,value:DiagramInk)=value.image.allocationByteCount/1024
    }
    private val lock=Mutex()
    fun peek(diagram:AirportDiagram?)=diagram?.let(cache::get)
    fun clear()=cache.evictAll()
    suspend fun load(diagram:AirportDiagram):DiagramInk?=withContext(Dispatchers.Default){
        lock.withLock {
            cache.get(diagram)?.let{return@withLock it}
            val (lo,hi)=diagram.corners
            val frame=RectF(lo.x.toFloat(),-hi.y.toFloat(),hi.x.toFloat(),-lo.y.toFloat())
            if(frame.isEmpty)return@withLock null
            val unit=maxOf(frame.width(),frame.height())/560f
            frame.inset(-4f*unit,-4f*unit)
            val density=(if(compact)1280f else 2048f)/maxOf(frame.width(),frame.height())
            val w=ceil(frame.width()*density).toInt().coerceAtMost(2048)
            val h=ceil(frame.height()*density).toInt().coerceAtMost(2048)
            // The map is fully usable without the texture under memory pressure.
            val image=try{Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)}
                catch(_:OutOfMemoryError){clear();return@withLock null}
            val canvas=Canvas(image)
            canvas.scale(w/frame.width(),h/frame.height())
            canvas.translate(-frame.left,-frame.top)
            diagram.drawShapes(canvas,Paint(Paint.ANTI_ALIAS_FLAG),unit)
            canvas.setBitmap(null)
            image.prepareToDraw()
            DiagramInk(image,frame).also{cache.put(diagram,it)}
        }
    }
}
