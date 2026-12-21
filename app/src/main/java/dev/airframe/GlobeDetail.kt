package dev.airframe

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.runtime.*
import java.io.IOException
import java.lang.ref.WeakReference
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.*

/** A subset of the on-device 500 m mosaic. The GPU samples the subset in the
 * same latitude and longitude space as the global day texture. No map tiles,
 * screen coordinates, or flight information leave the phone. */
// Cover the whole portrait viewport, including a feathered margin
// beyond the top and bottom. Keep each RGB565 bitmap below 14 MiB.
internal enum class DetailLevel(val across:Int,val down:Int,val sample:Int,val cell:Int) {
    RANGE(20,24,4,120), REGION(10,14,2,208), LOCAL(6,8,1,384);
    val decoded:Int get()=600/sample
    val width:Int get()=across*cell
    val height:Int get()=down*cell
}

internal data class DetailWindow(val level:DetailLevel,val column:Int,val row:Int) {
    val x get()=column/144f
    val y get()=row/72f
    fun keys(line:Int):List<Int> {
        require(line in 0 until level.down)
        val first=(row+line-level.down/2)*144
        return List(level.across){first+Math.floorMod(column+it-level.across/2,144)}
    }
    /** Cities are indexed in five-degree cells, twice the size of a photo cell. */
    fun regionKeys():List<Int> {
        if(level==DetailLevel.RANGE)return emptyList()
        return buildSet {
            for(i in 0 until level.down)for(tile in keys(i))add((tile/144/2)*72+(tile%144)/2)
        }.sorted()
    }
    fun contains(point:Point):Boolean {
        val longitude=abs(wrapped(point.lon-(column*2.5-180)))
        val latitude=abs(point.lat-(90-row*2.5))
        return longitude<=level.across*1.25 && latitude<=level.down*1.25
    }
    companion object {
        fun near(point:Point,level:DetailLevel):DetailWindow {
            val x=Math.floorMod(((point.lon+180.0)/2.5).roundToInt(),144)
            val y=((90.0-point.lat)/2.5).roundToInt().coerceIn(level.down/2,72-level.down/2)
            return DetailWindow(level,x,y)
        }
        fun at(pose:GlobePose,visible:Float,windowHeight:Float=pose.width):DetailWindow? {
            if(pose.width<=0f || visible<=0f || pose.r<1100f)return null
            val ratio=globeZoom(pose.r,pose.width,windowHeight)
            val level=when {
                ratio<1.64f -> return null
                ratio<4.8f -> DetailLevel.RANGE
                ratio<9.5f -> DetailLevel.REGION
                else -> DetailLevel.LOCAL
            }
            // The center of the visible part of the map can be far above
            // the center of the sphere, especially in Passport.
            val dy=((pose.y-visible*.53f)/pose.r).coerceIn(-.965f,.965f)
            val point=Basis(pose.center).fromScreen(0f,dy)?.position()?:return null
            return near(point,level)
        }
    }
}

internal class GlobeDetail(val window:DetailWindow,val pixels:Bitmap,val towns:List<MapLabel>)

/** Decode no more than one row of compressed cells or one source bitmap
 * at a time. Only the active cameras keep strong references to the result.
 * A full-screen camera can use its preview's already decoded surface. */
internal class GlobeDetailCache(
    private val world:BlueMarble,private val regions:RegionAtlas,private val global:List<MapLabel>
) {
    private val capitals by lazy{global.groupBy{it.name.lowercase()}}
    private fun towns(window:DetailWindow):List<MapLabel> {
        val keys=window.regionKeys()
        if(keys.isEmpty())return emptyList()
        val minimum=if(window.level==DetailLevel.LOCAL)15_000 else 60_000
        return keys.chunked(5).asSequence().flatMap{regions.cells(it)}
            .flatMap{it.cities}.filter{it.population>=minimum}.mapNotNull{city->
                val point=city.point.geographic()
                if(city.name.length>22 || !window.contains(point))return@mapNotNull null
                val v=point.vector()
                if(capitals[city.name.lowercase()]?.any{it.v.dot(v)>.9998f}==true)return@mapNotNull null
                MapLabel(city.name,v,city.population)
            }.sortedByDescending{it.population}.distinctBy{it.name}.take(260).toList()
    }
    private val lock=Mutex()
    @Volatile private var recent=WeakReference<GlobeDetail>(null)
    fun find(window:DetailWindow)=recent.get()?.takeIf{it.window==window}

    suspend fun read(window:DetailWindow):GlobeDetail?=withContext(Dispatchers.IO) {
        lock.withLock {
            find(window)?.let{return@withLock it}
            val level=window.level
            val bitmap=Bitmap.createBitmap(level.width,level.height,Bitmap.Config.RGB_565)
            val canvas=Canvas(bitmap)
            val options=BitmapFactory.Options().apply{
                inScaled=false
                inSampleSize=level.sample
                inPreferredConfig=Bitmap.Config.RGB_565
            }
            val paint=Paint(Paint.FILTER_BITMAP_FLAG)
            val rect=Rect()
            var complete=false
            try {
                for(row in 0 until level.down) {
                    ensureActive()
                    val cells=window.keys(row).chunked(16).flatMap(world::read)
                    for((col,cell) in cells.withIndex()){
                        ensureActive()
                        val data=cell.webp
                        val source=BitmapFactory.decodeByteArray(data,0,data.size,options)?:return@withLock null
                        try {
                            if(source.width !in (level.decoded-1)..(level.decoded+1) ||
                                source.height !in (level.decoded-1)..(level.decoded+1))return@withLock null
                            rect.set(col*level.cell,row*level.cell,(col+1)*level.cell,(row+1)*level.cell)
                            canvas.drawBitmap(source,null,rect,paint)
                        } finally { source.recycle() }
                    }
                }
                ensureActive()
                bitmap.prepareToDraw()
                val labels=try { towns(window) }
                    catch(_:IOException){ emptyList() }
                    catch(_:IllegalStateException){ emptyList() }
                ensureActive()
                GlobeDetail(window,bitmap,labels).also{
                    recent=WeakReference(it)
                    complete=true
                }
            } finally {
                if(!complete)bitmap.recycle()
            }
        }
    }
}

/** Keep the existing projection during a fast pan. Discard superseded
 * requests and sharpen only after the user slows in the new area. */
internal class GlobeDetailState(private val cache:GlobeDetailCache) {
    private val request=MutableStateFlow<DetailWindow?>(null)
    private val fade=Animatable(0f)
    var image by mutableStateOf<GlobeDetail?>(null)
        private set
    fun target(camera:GlobePose?,height:Float,windowHeight:Float=Float.POSITIVE_INFINITY) {
        request.value=camera?.let{DetailWindow.at(it,height,windowHeight)}
    }
    fun opacity(ratio:Float)=if(image==null)0f else fade.value*mapFade((ratio-1.64f)/.68f)
    suspend fun follow(){
        request.collectLatest { next->
            if(next==null){
                if(image==null)return@collectLatest
                yield()
                image=null
                fade.snapTo(0f)
                return@collectLatest
            }
            // Never publish Compose state from the active draw callback.
            yield()
            if(image?.window==next){
                if(fade.value<1f)fade.animateTo(1f,tween(140))
                return@collectLatest
            }
            val existing=cache.find(next)
            val result=existing?:try {
                delay(135)
                cache.read(next)
            } catch(e:CancellationException){throw e}
              catch(_:IOException){null}
              catch(_:IllegalStateException){null}
              catch(_:ArithmeticException){null}
              catch(_:OutOfMemoryError){null}
            if(result!=null && request.value==next){
                // A resolution change uses the same geography. Preserve
                // its opacity instead of blurring a fully loaded hillside.
                val center=Point(90-next.row*2.5,next.column*2.5-180)
                val initial=when {
                    existing!=null -> 1f
                    image?.window?.contains(center)==true -> fade.value
                    else -> 0f
                }
                if(initial!=fade.value)fade.snapTo(initial)
                image=result
                if(initial<1f)fade.animateTo(1f,tween(170))
            }
        }
    }
}

@Composable internal fun rememberGlobeDetail(enabled:Boolean):GlobeDetailState? {
    if(!enabled || nav.repo.imagery.lowMemory)return null
    val cache=nav.repo.globeDetail
    val state=remember(cache){GlobeDetailState(cache)}
    LaunchedEffect(state){state.follow()}
    return state
}
