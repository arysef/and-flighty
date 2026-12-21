package dev.airframe

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import java.io.IOException
import java.lang.ref.WeakReference
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.*

internal const val MASS_SURVEY_URL="https://www.mass.gov/info-details/massgis-data-2025-aerial-imagery"
internal const val NYC_SURVEY_URL="https://maps.nyc.gov/tiles/"
internal const val SURVEY_LICENSE_URL="https://creativecommons.org/licenses/by/4.0/"

// The on-disk tiles use the standard north-up Web Mercator grid at zoom 19.
// Use doubles until subtracting the field origin to avoid sub-gate jitter.
private const val TILE_M=WORLD_M/524288
private const val WEST=3
private const val NORTH=4
private const val COLS=2*WEST+1
private const val ROWS=2*NORTH+1

internal data class SurveyWindow(val code:String,val x:Int,val y:Int) {
    val credit get()=if(code=="BOS")"MassGIS 2025" else "© NYC OTI 2024"
    val left=x*TILE_M-WORLD_M/2
    val top=WORLD_M/2-y*TILE_M
    val width=COLS*TILE_M
    val height=ROWS*TILE_M

    // The regional and federal surveys can have different aircraft parked.
    // Switch the whole viewport together, never splice two dates at a tile edge.
    fun margin(center:WorldPoint,camera:FieldCamera,aspect:Double):Double {
        val dx=center.x+camera.x-left
        val dy=top-center.y-camera.y
        return min(min(dx,width-dx)-camera.span/2,min(dy,height-dy)-camera.span*aspect/2)
    }
    fun covers(center:WorldPoint,camera:FieldCamera,aspect:Double)=margin(center,camera,aspect)>=1.0

    // Bound alpha on fast swipes. The time-based transition settles to
    // one date even if the user stops partway through a pinch.
    fun opacity(margin:Double):Float {
        val t=((margin-1)/40).coerceIn(0.0,1.0)
        return (t*t*(3-2*t)).toFloat()
    }
    fun visibleAtRest(margin:Double)=margin>48.0

    companion object {
        fun at(code:String,center:WorldPoint,gate:WorldPoint):SurveyWindow? {
            if(code!="BOS" && code!="JFK" && code!="LGA")return null
            val x=floor((center.x+gate.x+WORLD_M/2)/TILE_M).toInt()
            val y=floor((WORLD_M/2-center.y-gate.y)/TILE_M).toInt()
            return SurveyWindow(code,x-WEST,y-NORTH)
        }
    }
}

internal class GateSurvey(val window:SurveyWindow,val bitmap:Bitmap)

/** Build one texture on demand, off the main thread. A preview and its expanded
 * view may share the same immutable result. No separate disk cache or network. */
internal class GateSurveys(private val assets:AssetManager) {
    private val mutex=Mutex()
    @Volatile private var last=WeakReference<GateSurvey>(null)
    fun peek(window:SurveyWindow)=last.get()?.takeIf{it.window==window}

    suspend fun read(window:SurveyWindow):GateSurvey?=withContext(Dispatchers.IO) {
        mutex.withLock {
            peek(window)?.let{return@withLock it}
            val options=BitmapFactory.Options().apply{inMutable=true;inScaled=false}
            var mosaic:Bitmap?=null
            var dest:Canvas?=null
            var complete=false
            try{
                for(j in 0 until ROWS)for(i in 0 until COLS){
                    ensureActive()
                    val file="gate-surveys/${window.code}/${window.x+i}_${window.y+j}.jpg"
                    val tile=assets.open(file).use{BitmapFactory.decodeStream(it,null,options)}
                        ?:return@withLock null
                    options.inBitmap=tile
                    if(tile.width!=256 || tile.height!=256)return@withLock null
                    if(dest==null){
                        mosaic=Bitmap.createBitmap(COLS*256,ROWS*256,Bitmap.Config.ARGB_8888)
                        dest=Canvas(mosaic)
                    }
                    dest.drawBitmap(tile,i*256f,j*256f,null)
                }
                ensureActive()
                val result=GateSurvey(window,checkNotNull(mosaic))
                // Every pixel is covered by a decoded JPEG at this point.
                result.bitmap.setHasAlpha(false)
                result.bitmap.prepareToDraw()
                complete=true
                last=WeakReference(result)
                result
            }catch(_:IOException){null}
            catch(_:IllegalArgumentException){null}
            finally{
                options.inBitmap?.recycle()
                if(!complete)mosaic?.recycle()
            }
        }
    }
}

/** A smaller export from the same USGS survey restores the gate detail
 * that a portrait-sized rectangle loses. Feather the edges once in memory.
 * The cached original stays opaque when used on the main map. */
internal suspend fun FieldPhoto.apronDetail():FieldPhoto?=withContext(Dispatchers.Default) {
    if(!detailed || square.side!=896)return@withContext null
    val copy=image.copy(Bitmap.Config.ARGB_8888,true)?:return@withContext null
    copy.setHasAlpha(true)
    val w=copy.width
    val h=copy.height
    val line=IntArray(w)
    val ramp=IntArray(65){i->
        val t=i/64f
        (t*t*(3-2*t)*255).roundToInt() shl 24
    }
    for(y in 0 until h) {
        if(y%64==0)ensureActive()
        val dy=min(y,h-1-y)
        copy.getPixels(line,0,w,0,y,w,1)
        for(x in line.indices) {
            val margin=min(dy,min(x,w-1-x))
            if(margin<64)line[x]=(line[x] and 0x00ffffff) or ramp[margin]
        }
        copy.setPixels(line,0,w,0,y,w,1)
    }
    copy.prepareToDraw()
    FieldPhoto(square,copy,true)
}
