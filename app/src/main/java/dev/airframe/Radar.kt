package dev.airframe

import android.app.ActivityManager
import android.content.Context
import android.graphics.*
import android.util.AtomicFile
import java.io.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.*

internal data class WeatherTile(val grid:RadarGrid,val pixels:Bitmap)
internal data class WeatherLayer(
    val product:Int,val fetched:Long,val refreshAt:Long,val tiles:List<WeatherTile>,val incomplete:Boolean=false
)
internal data class RadarStatus(
    val layer:WeatherLayer?=null, val loading:Boolean=false, val failed:Boolean=false
)
private data class WeatherFile(val grid:RadarGrid,val bytes:ByteArray)

internal fun radarTile(grid:RadarGrid,bytes:ByteArray,small:Boolean=false):WeatherTile? {
    if(!grid.valid || bytes.size !in 16..4_194_304)return null
    val o=BitmapFactory.Options().apply{inJustDecodeBounds=true}
    BitmapFactory.decodeByteArray(bytes,0,bytes.size,o)
    if(o.outMimeType!="image/webp" || o.outWidth !in 2..16384 || o.outHeight !in 2..16384 ||
        o.outWidth.toLong()*o.outHeight>120_000_000L)return null
    val maxWidth=when{
        grid.width>200 -> if(small) 1536 else 3072
        grid.width>40 -> if(small) 1024 else 2048
        else -> if(small) 512 else 960
    }
    val w=min(maxWidth,o.outWidth)
    val h=min(o.outHeight,(w*grid.height/grid.width).roundToInt().coerceIn(1,if(small) 900 else 1800))
    var sample=1
    while(o.outWidth/sample>maxWidth*1.3 || o.outWidth.toLong()*o.outHeight/sample/sample>
        (if(small)2_500_000L else 7_000_000L))sample*=2
    o.inJustDecodeBounds=false
    o.inSampleSize=sample
    o.inScaled=false
    val raster=BitmapFactory.decodeByteArray(bytes,0,bytes.size,o) ?:return null
    if(!raster.hasAlpha()){raster.recycle();return null}
    val rows=grid.rows(raster.width,raster.height,h)
    val out=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
    val c=Canvas(out)
    val paint=Paint(Paint.FILTER_BITMAP_FLAG)
    val src=Rect()
    val dst=Rect()
    for(y in 0 until h) {
        src.set(0,rows[y],raster.width,rows[y]+1)
        dst.set(0,y,w,y+1)
        c.drawBitmap(raster,src,dst,paint)
    }
    raster.recycle()
    out.prepareToDraw()
    return WeatherTile(grid,out)
}

/** Only radar pixels, extent and timestamps are stored. Each product is replaced atomically. */
internal class WeatherStore(context:Context){
    private val root=File(context.cacheDir,"weather-layers")
    private val manager=context.getSystemService(ActivityManager::class.java)
    private val limited=manager.isLowRamDevice || manager.memoryClass<196
    private val gate=Mutex()
    private val current=MutableStateFlow(RadarStatus())
    val status=current.asStateFlow()
    private val cooldown=LongArray(2)
    private fun path(product:Int)=AtomicFile(File(root,"rain-$product.bin"))
    private fun read(product:Int):WeatherLayer?=runCatching {
        path(product).openRead().use{stream->
            val s=DataInputStream(BufferedInputStream(stream))
            check(s.readInt()==1)
            val time=s.readLong()
            val next=s.readLong()
            val count=s.readInt()
            check(count in 1..4 && time in 1..System.currentTimeMillis()+MINUTE)
            val partial=s.readBoolean()
            val tiles=List(count){
                val grid=RadarGrid(s.readDouble(),s.readDouble(),s.readDouble(),s.readDouble())
                val size=s.readInt()
                check(size in 16..4_194_304)
                val bytes=ByteArray(size)
                s.readFully(bytes)
                checkNotNull(radarTile(grid,bytes,limited))
            }
            WeatherLayer(product,time,next.coerceIn(time,time+HOUR),tiles,partial)
        }
    }.getOrNull()
    private fun write(layer:WeatherLayer,files:List<WeatherFile>){
        root.mkdirs()
        val file=path(layer.product)
        val stream=file.startWrite()
        try{
            val s=DataOutputStream(BufferedOutputStream(stream))
            s.writeInt(1)
            s.writeLong(layer.fetched)
            s.writeLong(layer.refreshAt)
            s.writeInt(files.size)
            s.writeBoolean(layer.incomplete)
            for((grid,data) in files){
                s.writeDouble(grid.west)
                s.writeDouble(grid.south)
                s.writeDouble(grid.east)
                s.writeDouble(grid.north)
                s.writeInt(data.size)
                s.write(data)
            }
            s.flush()
            file.finishWrite(stream)
        }catch(e:Exception){file.failWrite(stream);throw e}
    }
    suspend fun clear()=withContext(Dispatchers.IO){
        gate.withLock {
            current.value=RadarStatus()
            cooldown.fill(0)
            root.deleteRecursively()
        }
    }
    suspend fun maintain(repo:Repository,product:Int,online:Boolean){
        if(product !in 0..1)return
        while(currentCoroutineContext().isActive){
            val wait=withContext(Dispatchers.IO) {gate.withLock { update(repo,product,online) }}
            if(!online)return
            delay(wait.coerceIn(20_000L,HOUR))
        }
    }
    private suspend fun update(repo:Repository,product:Int,online:Boolean):Long{
        val now=System.currentTimeMillis()
        val cached=current.value.layer?.takeIf{it.product==product} ?: read(product)
        if(!online || cached!=null && cached.refreshAt>now){
            current.value=RadarStatus(cached)
            return (cached?.refreshAt ?: now+HOUR)-now
        }
        if(cooldown[product]>now) {
            current.value=RadarStatus(cached,failed=true)
            return cooldown[product]-now
        }
        current.value=RadarStatus(cached,loading=true)
        try{
            val result=repo.radar()
            val layers=result.layersList.filter{it.productId==product}
            if(layers.isEmpty() || layers.size>4)throw IOException()
            val source=mutableListOf<WeatherFile>()
            val decoded=mutableListOf<WeatherTile>()
            for(l in layers){
                val grid=RadarGrid.from(l.polygonList.map{Point(it.latitude,it.longitude)}) ?: continue
                try {
                    val data=repo.media(l.downloadUrl,"webp",4_194_304)
                    val tile=radarTile(grid,data,limited) ?:continue
                    source.add(WeatherFile(grid,data))
                    decoded+=tile
                }catch(e:AccessProblem) {
                    if(e.reason in setOf(AccessProblem.Reason.SESSION,AccessProblem.Reason.LIMITED))throw e
                }
            }
            currentCoroutineContext().ensureActive()
            if(decoded.isEmpty())throw IOException()
            val partial=decoded.size!=layers.size
            val next=if(partial)now+2*MINUTE else (result.nextRefresh.ms ?: now+5*MINUTE).coerceIn(now+MINUTE,now+HOUR)
            val loaded=WeatherLayer(product,now,next,decoded,partial)
            current.value=RadarStatus(loaded)
            runCatching {write(loaded,source)}
            return next-now
        }catch(e:CancellationException){
            current.value=RadarStatus(cached)
            throw e
        }catch(e:Exception){
            val retry=if(e is AccessProblem && e.reason==AccessProblem.Reason.LIMITED) 15*MINUTE else 2*MINUTE
            cooldown[product]=now+retry
            current.value=RadarStatus(cached,failed=true)
            return retry
        }
    }
}
