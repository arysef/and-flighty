package dev.airframe

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock.elapsedRealtime
import android.util.LruCache
import java.io.IOException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import okhttp3.*

/** The EOX Web Mercator matrix addresses each tile by level, row, column. */
internal data class SatelliteTile(val z:Int,val x:Int,val y:Int) {
    init {
        require(z in 0..21 && x in 0 until (1 shl z) && y in 0 until (1 shl z))
    }
    val url:HttpUrl get()=HttpUrl.Builder().scheme("https").host("a.tiles.maps.eox.at")
        .addPathSegments("wmts/1.0.0/s2cloudless-2025_3857/default/g/$z/$y/$x.jpg").build()
}

internal fun interface SatelliteSource {
    suspend fun fetch(tile:SatelliteTile):ByteArray?
}

private const val MAX_TILE_BYTES=256*1024

/** Separate client with no account headers, cookies, disk cache or redirects. */
private object EoxSource:SatelliteSource {
    private val client by lazy {
        OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .connectTimeout(4,TimeUnit.SECONDS).readTimeout(8,TimeUnit.SECONDS)
            .callTimeout(12,TimeUnit.SECONDS).build()
    }
    @Volatile private var pausedUntil=0L

    @Synchronized private fun pause(response:Response) {
        val fallback=if(response.code==429)60_000L else 10_000L
        val delay=response.header("Retry-After")?.let { value->
            value.toLongOrNull()?.coerceIn(0L,86_400L)?.times(1000L) ?: runCatching {
                ZonedDateTime.parse(value,DateTimeFormatter.RFC_1123_DATE_TIME)
                    .toInstant().toEpochMilli()-System.currentTimeMillis()
            }.getOrNull()
        }?:fallback
        pausedUntil=maxOf(pausedUntil,elapsedRealtime()+delay.coerceIn(1_000L,86_400_000L))
    }

    override suspend fun fetch(tile:SatelliteTile):ByteArray? {
        if(elapsedRealtime()<pausedUntil)return null
        return suspendCancellableCoroutine { cont->
            val request=Request.Builder().url(tile.url)
                .header("User-Agent","Airframe/${BuildConfig.VERSION_NAME} (Android)")
                .header("Accept","image/jpeg").build()
            val call=client.newCall(request)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object:Callback {
                override fun onFailure(call:Call,e:IOException){cont.resume(null)}
                override fun onResponse(call:Call,response:Response) {
                    val data=try {
                        response.use { r->
                            if(r.code==429 || r.code in 500..599)pause(r)
                            val body=r.body?:return@use null
                            if(r.code!=200 || body.contentLength()>MAX_TILE_BYTES)return@use null
                            val input=body.source()
                            if(input.request(MAX_TILE_BYTES+1L))null else input.readByteArray()
                        }
                    }catch(_:IOException){null}
                    cont.resume(data)
                }
            })
        }
    }
}

/** Only the visible map requests tiles. Eviction never recycles an image a
 * renderer could still be using. A late response cannot repopulate a cleared cache. */
internal class SatelliteTiles(private val source:SatelliteSource=EoxSource) {
    private val images=object:LruCache<SatelliteTile,Bitmap>(16*1024*1024) {
        override fun sizeOf(key:SatelliteTile,value:Bitmap)=value.allocationByteCount
    }
    private val failed=LruCache<SatelliteTile,Long>(128)
    private val slots=Semaphore(4)
    private val locks=Array(127){Mutex()}
    @Volatile private var generation=0

    fun peek(tile:SatelliteTile):Bitmap?=images.get(tile)

    @Synchronized fun clear() {
        generation++
        images.evictAll()
        failed.evictAll()
    }

    suspend fun get(tile:SatelliteTile):Bitmap? {
        val stamp=generation
        peek(tile)?.let{return it}
        // Serialize duplicate requests before acquiring one of the network slots.
        return locks[Math.floorMod(tile.hashCode(),locks.size)].withLock {
            if(stamp!=generation)return@withLock null
            peek(tile)?.let{return@withLock it}
            if((failed.get(tile)?:0L)>elapsedRealtime())return@withLock null
            slots.withPermit {
                if(stamp!=generation)return@withPermit null
                val image=try {
                    val data=source.fetch(tile)
                    if(data==null || stamp!=generation)null else withContext(Dispatchers.Default){decode(data)}
                }catch(e:CancellationException){throw e}
                catch(_:IOException){null}
                catch(_:IllegalArgumentException){null}
                catch(_:OutOfMemoryError){null}
                currentCoroutineContext().ensureActive()
                synchronized(this) {
                    if(stamp!=generation)return@withPermit null
                    if(image==null)failed.put(tile,elapsedRealtime()+15_000L)
                    else images.put(tile,image)
                    image
                }
            }
        }
    }

    private fun decode(data:ByteArray):Bitmap? {
        if(data.size !in 4..MAX_TILE_BYTES || data[0].toInt()!=-1 || data[1].toInt()!=-40 ||
            data[data.size-2].toInt()!=-1 || data.last().toInt()!=-39)return null
        val info=BitmapFactory.Options().apply { inJustDecodeBounds=true }
        BitmapFactory.decodeByteArray(data,0,data.size,info)
        if(info.outMimeType!="image/jpeg" || info.outWidth!=256 || info.outHeight!=256)return null
        val options=BitmapFactory.Options().apply { inMutable=true }
        return BitmapFactory.decodeByteArray(data,0,data.size,options)?.also { image->
            val px=IntArray(256*256)
            image.getPixels(px,0,256,0,0,256,256)
            SatelliteColor.grade(px)
            image.setPixels(px,0,256,0,0,256,256)
            image.prepareToDraw()
        }
    }
}
