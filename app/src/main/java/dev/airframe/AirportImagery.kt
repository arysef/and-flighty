package dev.airframe

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.AtomicFile
import android.util.LruCache
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import java.io.IOException
import android.os.SystemClock.elapsedRealtime
import kotlin.coroutines.resume
import kotlin.math.*

/** A gridded public aerial photo in EPSG:3857. Never include phone coordinates or flight identifiers. */
internal data class AirfieldSquare(val x:Int,val y:Int,val side:Int) {
    val filename get()="v2_${x}_${y}_$side.jpg"
    fun url(dynamic:Boolean=false):HttpUrl {
        val r=side/2
        return HttpUrl.Builder().scheme("https").host(if(dynamic)"imagery.nationalmap.gov" else "basemap.nationalmap.gov")
            .addPathSegments(if(dynamic)"arcgis/rest/services/USGSNAIPPlus/ImageServer/exportImage"
                else "arcgis/rest/services/USGSImageryOnly/MapServer/export")
            .addQueryParameter("bbox","${x-r},${y-r},${x+r},${y+r}")
            .addQueryParameter("bboxSR","3857").addQueryParameter("imageSR","3857")
            .addQueryParameter("size","1024,1024").addQueryParameter("format","jpg")
            .addQueryParameter("f","image").build()
    }
    companion object {
        fun forField(field:FieldLayout,focus:WorldPoint?,span:Double):AirfieldSquare? {
            val a=field.airport
            val pos=a.pos ?:return null
            if(a.country!="US" || pos.lat !in 18.0..72.0 || pos.lon !in -179.99..-65.0) return null
            val f=focus ?: WorldPoint(0.0,0.0)
            if(max(abs(f.x),abs(f.y))>field.radius+600)return null
            val size = listOf(896,1792,3584,7168,14336,28672,114688,1835008).firstOrNull{it>=span*1.35} ?:return null
            // Snap to a fixed, overlapping grid. Multiple stands share one public map square.
            val step=size/4
            fun center(v:Double)=(v/step).roundToInt()*step
            return AirfieldSquare(center(field.center.x+f.x),center(field.center.y+f.y),size)
        }
    }
}
internal data class FieldPhoto(val square:AirfieldSquare,val image:Bitmap,val detailed:Boolean=false)

// NAIP Plus appends an ArcGIS trailer (153 bytes on the tested exports)
// after the JPEG end marker. BitmapFactory alone accepts truncated scans.
internal fun completeAerialJpeg(data:ByteArray):Boolean {
    if(data.size !in 3000..MAX_JPEG || data[0].toInt()!=-1 || data[1].toInt()!=-40)return false
    for(i in data.size-2 downTo max(2048,data.size-4096))
        if(data[i].toInt()==-1 && data[i+1].toInt()==-39)return true
    return false
}

internal fun interface PhotoSource {
    suspend fun get(square:AirfieldSquare,detailed:Boolean):ByteArray?
}

private const val MAX_JPEG=2_097_152
private object PublicAerialPhotos:PhotoSource {
    private val quick by lazy { OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .connectTimeout(5,TimeUnit.SECONDS).callTimeout(18,TimeUnit.SECONDS)
        .readTimeout(16,TimeUnit.SECONDS).build() }
    private val detailedClient by lazy {quick.newBuilder()
        .readTimeout(35,TimeUnit.SECONDS).callTimeout(38,TimeUnit.SECONDS).build()}

    override suspend fun get(square:AirfieldSquare,detailed:Boolean):ByteArray? =
        suspendCancellableCoroutine { continuation->
            val req=Request.Builder().url(square.url(detailed))
                .header("User-Agent","Airframe/${BuildConfig.VERSION_NAME} (Android)").build()
            val call=(if(detailed)detailedClient else quick).newCall(req)
            continuation.invokeOnCancellation{call.cancel()}
            call.enqueue(object:Callback{
                override fun onFailure(call:Call,e:IOException){continuation.resume(null)}
                override fun onResponse(call:Call,response:Response){
                    val bytes=try{
                        response.use {r->
                            val body=r.body
                            if(!r.isSuccessful || body==null || body.contentLength()>MAX_JPEG)return@use null
                            val input=body.byteStream()
                            val out=java.io.ByteArrayOutputStream()
                            val buf=ByteArray(16*1024)
                            while(continuation.isActive && out.size()<=MAX_JPEG){
                                val read=input.read(buf)
                                if(read<0)return@use out.toByteArray()
                                out.write(buf,0,read)
                            }
                            null
                        }
                    }catch(_:IOException){null}
                    continuation.resume(bytes)
                }
            })
        }
}

/** Public-domain photographs use a separate, unauthenticated client, bounded disk cache and a
 * short in-memory cache. Failure never blocks the offline runway/terminal layer. */
internal class AirportImagery(
    context:Context,
    private val source:PhotoSource=PublicAerialPhotos,
    private val folder:File=File(context.cacheDir,"airfield-v2")
) {
    val lowMemory=context.getSystemService(android.app.ActivityManager::class.java).memoryClass<192
    private val memory=object:LruCache<String,FieldPhoto>((if(lowMemory)12 else 36)*1024*1024){
        override fun sizeOf(key:String,value:FieldPhoto)=value.image.allocationByteCount
    }
    private val lock=Mutex()
    private val requests=Array(6){Mutex()}
    private val refinement=Array(3){Mutex()}
    private val cooldown=LruCache<String,Long>(32)
    @Volatile private var generation=0

    private fun decode(data:ByteArray,square:AirfieldSquare):Bitmap? {
        if(!completeAerialJpeg(data))return null
        val info=BitmapFactory.Options().apply{inJustDecodeBounds=true}
        BitmapFactory.decodeByteArray(data,0,data.size,info)
        if(info.outWidth!=1024 || info.outHeight!=1024)return null
        val coastal=square.side in 14_336..458_752
        return BitmapFactory.decodeByteArray(data,0,data.size,BitmapFactory.Options().apply{inMutable=coastal})?.takeUnless{image->
            val t=image.getPixel(0,0)
            (1..9).all{image.getPixel(it*100,it*94)==t && image.getPixel(1023-it*90,it*90)==t} ||
                (square.side<=1792 && missingCenter(image))
        }?.also{
            if(coastal)maskNoData(it,square.side>=114688)
            it.prepareToDraw()
        }
    }
    // A tiny white aircraft or an isolated painted stripe is valid imagery.
    // A perfectly uniform neutral block across the central apron isn't.
    private fun missingCenter(image:Bitmap):Boolean {
        val first=image.getPixel(512,512)
        val v=first and 255
        if(first ushr 8 and 255!=v || first ushr 16 and 255!=v)return false
        for(y in 400..624 step 16)for(x in 400..624 step 16)
            if(image.getPixel(x,y)!=first)return false
        return true
    }
    /** Some exports encode missing coverage as opaque white. Detect solid JPEG blocks only
     * inside broad connected areas so clouds, runway paint and aircraft remain opaque. */
    private fun maskNoData(image:Bitmap,regional:Boolean) {
        val w=image.width;val h=image.height
        val px=IntArray(w*h)
        image.getPixels(px,0,w,0,0,w,h)
        val width=w/8
        val mask=BooleanArray(width*(h/8))
        for(y in 0 until h step 8)for(x in 0 until w step 8){
            // JPEG quantization shifts the solid no-data color. The real
            // JFK coastal export contains 253 gray. Match a uniform block,
            // not all bright pixels, to keep small ground details intact.
            val first=px[y*w+x]
            val shade=first and 255
            if(shade<251 || first ushr 8 and 255!=shade || first ushr 16 and 255!=shade)continue
            var identical=0
            for(j in 0..7)for(i in 0..7)if(px[(y+j)*w+x+i]==first)identical++
            if(identical>=62)mask[(y/8)*width+x/8]=true
        }
        if(mask.count{it}<9)return
        // Coverage stops part way through a block on the LAX coastal mosaic.
        // A three-pixel expansion left a bright staircase running out to sea.
        // Measure to the nearest solid gap, then soften the outermost part of
        // large images over the lower-resolution map underneath.
        val reach=if(regional)22 else 11
        val distance=ByteArray(w*h){reach.toByte()}
        fun adjacent(x:Int,y:Int)= x in 0 until width && y in 0 until h/8 && mask[y*width+x]
        for(y in 0 until h/8)for(x in 0 until width){
            if(!adjacent(x,y))continue
            var neighbors=0
            for(dx in -1..1)for(dy in -1..1)if(adjacent(x+dx,y+dy))neighbors++
            if(neighbors<4)continue
            for(j in 0..7){
                val from=(y*8+j)*w+x*8
                distance.fill(0,from,from+8)
            }
        }
        // Two linear passes, only once when decoding the tile off the UI thread.
        for(y in 0 until h)for(x in 0 until w){
            val i=y*w+x
            var value=distance[i].toInt()
            if(value==0)continue
            if(x>0)value=min(value,distance[i-1]+1)
            if(y>0)value=min(value,distance[i-w]+1)
            distance[i]=value.toByte()
        }
        val blend=IntArray(reach+1){k->
            val f=k.toFloat()/reach
            (f*f*(3-2*f)*255).roundToInt() shl 24
        }
        for(y in h-1 downTo 0)for(x in w-1 downTo 0){
            val i=y*w+x
            var value=distance[i].toInt()
            if(x+1<w)value=min(value,distance[i+1]+1)
            if(y+1<h)value=min(value,distance[i+w]+1)
            distance[i]=value.toByte()
            if(value==reach)continue
            val c=px[i]
            val gap=value==0 || value<=10 && (c and 255)>228 &&
                (c shr 8 and 255)>228 && (c shr 16 and 255)>228
            if(gap)px[i]=0
            else if(regional)px[i]=(c and 0x00ffffff) or blend[value]
        }
        image.setHasAlpha(true)
        image.setPixels(px,0,w,0,0,w,h)
    }
    fun peek(square:AirfieldSquare):FieldPhoto?=memory.get(square.filename)

    private fun file(square:AirfieldSquare,detailed:Boolean)=
        File(folder,if(detailed)"fine_"+square.filename else square.filename)

    private fun stored(square:AirfieldSquare,detailed:Boolean,online:Boolean):FieldPhoto? {
        val target=file(square,detailed)
        if(!target.isFile || target.length() !in 3000..MAX_JPEG.toLong())return null
        if(online && System.currentTimeMillis()-target.lastModified()>60*DAY)return null
        return runCatching{decode(target.readBytes(),square)}.getOrNull()?.let{FieldPhoto(square,it,detailed)}
    }

    private suspend fun keep(photo:FieldPhoto,data:ByteArray?,stamp:Int):FieldPhoto?=lock.withLock {
        if(generation!=stamp)return@withLock null
        val name=photo.square.filename
        val current=memory.get(name)
        if(current!=null && (current.detailed || !photo.detailed))return@withLock current
        if(data!=null)runCatching {
            folder.mkdirs()
            val atom=AtomicFile(file(photo.square,photo.detailed))
            val out=atom.startWrite()
            try {out.write(data);atom.finishWrite(out)}
            catch(e:Exception){atom.failWrite(out);throw e}
            var size=0L
            folder.listFiles()?.sortedByDescending{it.lastModified()}?.forEach{f->
                size+=f.length()
                if(size>28*1024*1024 || f.extension!="jpg")f.delete()
            }
        }
        memory.put(name,photo)
        photo
    }

    private suspend fun download(square:AirfieldSquare,detailed:Boolean,persist:Boolean,stamp:Int):FieldPhoto? {
        if(stamp!=generation)return null
        val data=try {source.get(square,detailed)}
            catch(e:CancellationException){throw e}catch(_:IOException){null} ?:return null
        currentCoroutineContext().ensureActive()
        if(stamp!=generation)return null
        val image=decode(data,square)?:return null
        currentCoroutineContext().ensureActive()
        return keep(FieldPhoto(square,image,detailed),data.takeIf{persist},stamp)
    }

    suspend fun fetch(square:AirfieldSquare,online:Boolean,persist:Boolean=true):FieldPhoto?=withContext(Dispatchers.IO) {
        val name=square.filename
        val stamp=generation
        requests[(name.hashCode() and Int.MAX_VALUE)%requests.size].withLock request@{
            if(generation!=stamp)return@request null
            peek(square)?.let{return@request it}
            if(persist){
                val cached=stored(square,true,online)?:stored(square,false,online)
                if(cached!=null)return@request keep(cached,null,stamp)
            }
            if(!online)return@request null
            val quick=download(square,false,persist,stamp)
            if(quick!=null)return@request quick
            if(persist){
                val fallback=stored(square,true,false)?:stored(square,false,false)
                if(fallback!=null)return@request keep(fallback,null,stamp)
            }
            if(square.side<=14336)download(square,true,persist,stamp) else null
        }
    }

    /** A large-scale NAIP export can take much longer than the tiled preview.
     * Only request it for the assigned stand. Never hold a preview's read lock,
     * block panning, or replace a usable photo on a failed or cancelled load. */
    suspend fun refine(square:AirfieldSquare):FieldPhoto?=withContext(Dispatchers.IO) {
        if(square.side !in setOf(896,1792))return@withContext null
        val stamp=generation
        val name=square.filename
        refinement[(name.hashCode() and Int.MAX_VALUE)%refinement.size].withLock request@{
            if(stamp!=generation)return@request null
            peek(square)?.takeIf{it.detailed}?.let{return@request it}
            stored(square,true,true)?.let{return@request keep(it,null,stamp)}
            val recent=cooldown.get(name)
            if(recent!=null && elapsedRealtime()-recent<10*MINUTE)return@request null
            val improved=download(square,true,true,stamp)
            if(improved==null && stamp==generation)cooldown.put(name,elapsedRealtime())
            improved
        }
    }
    suspend fun clear()=withContext(Dispatchers.IO) {
        lock.withLock {
            generation++
            memory.evictAll()
            cooldown.evictAll()
            folder.deleteRecursively()
        }
    }
}
