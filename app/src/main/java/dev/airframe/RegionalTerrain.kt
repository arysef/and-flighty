package dev.airframe

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import java.lang.ref.WeakReference
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.*

/** One public map square in Web Mercator. No aircraft, routes, account state
 * or screen labels in the image. Keep those interactive at device resolution. */
internal data class TerrainKey(val square:AirfieldSquare,val photo:FieldPhoto?,
    val edge:Int,val density:Float,val ports:AirportIndex)

internal class RegionalTerrain(
    val key:TerrainKey,val center:WorldPoint,val image:Bitmap,
    val places:List<AerialPlace>,val roads:List<RoadNumber>,val titles:List<MapName>,
)

/** Share an in-use tile between detail and full-screen views during navigation.
 * No disk cache for these images. The reference does not extend their lifetime. */
internal class TerrainRenderer(private val world:BlueMarble,private val names:MapNames) {
    private val lock=Mutex()
    @Volatile private var recent=WeakReference<RegionalTerrain>(null)
    fun peek(key:TerrainKey)=recent.get()?.takeIf{it.key==key}

    suspend fun render(key:TerrainKey,earth:Earth,atlas:RegionAtlas):RegionalTerrain = lock.withLock {
        peek(key)?.let{return@withLock it}
        val tile=key.square
        val center=WorldPoint(tile.x.toDouble(),tile.y.toDouble())
        val cells=withContext(Dispatchers.IO) {
            try { atlas.around(center,tile.side) }
            catch(_:java.io.IOException) { emptyList() }
            catch(_:IllegalStateException) { emptyList() }
        }
        val titles=withContext(Dispatchers.IO){
            try { names.near(center,tile.side) } catch(_:java.io.IOException){emptyList()}
        }
        // An opaque aerial square covers every pixel. Otherwise retain real
        // terrain underneath, including around transparent coastal cutouts.
        val surface=if(key.photo?.image?.hasAlpha()==false)emptyList() else withContext(Dispatchers.IO) {
            try { world.around(center,tile.side) }
            catch(_:java.io.IOException) { emptyList() }
            catch(_:IllegalStateException) { emptyList() }
            catch(_:ArithmeticException) { emptyList() }
        }
        val result=withContext(Dispatchers.Default) {
            // Each source cell spans five degrees. A map may only need a
            // small corner of it. Filter, rank and project once per square.
            fun local(point:WorldPoint,name:String,population:Int):AerialPlace? {
                val d=point.relativeTo(center)
                if(max(abs(d.x),abs(d.y))>tile.side*.53)return null
                return AerialPlace(d.x.toFloat(),-d.y.toFloat(),name,population)
            }
            val towns=if(cells.isNotEmpty())cells.asSequence().flatMap{it.cities}
                .mapNotNull{local(it.point,it.name,it.population)}
                .sortedByDescending{it.population}.distinctBy{it.name}.toList()
            else earth.places.mapNotNull {local(it.v.position().mercator(),it.name,0)}
            val airports=key.ports.around(center.geographic(),145).mapNotNull { airport->
                airport.pos?.mercator()?.let{local(it,airport.code,-1)}
            }.sortedBy{abs(it.x)+abs(it.y)}
            ensureActive()
            val chart=RegionalLayers(earth,center,tile.side,cells,surface)
            // Replaying all the curved relief meshes, outlines and roads under
            // an opaque photo on every pan is much more expensive than a blit.
            val edge=key.edge.toFloat()
            val image=Bitmap.createBitmap(key.edge,key.edge,Bitmap.Config.ARGB_8888)
            val paint=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            paintRegion(Canvas(image),chart,edge*.5f,edge*.5f,edge/tile.side,key.density,
                key.photo?.image,RectF(0f,0f,edge,edge),paint)
            image.prepareToDraw()
            RegionalTerrain(key,center,image,towns+airports,roadNumbers(cells,center,tile.side),titles)
        }
        recent=WeakReference(result)
        result
    }
}
