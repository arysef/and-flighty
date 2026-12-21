package dev.airframe

import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.Request

internal data class DriveEstimate(val seconds:Int,val metres:Int,val snapped:Double) {
    val minutes get()=ceil(seconds/300.0).toInt()*5
}

/** Optional, one-off OSRM estimate. The request has no identifiers, labels,
 * flight details or auth headers. Never start it from a worker or on a retry. */
internal object StreetRouting {
    private val gate=Mutex()
    private var allowAt=0L
    private val client by lazy {
        OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .retryOnConnectionFailure(true).connectTimeout(5,TimeUnit.SECONDS)
            .readTimeout(10,TimeUnit.SECONDS).callTimeout(14,TimeUnit.SECONDS).build()
    }
    private fun position(place:PlanPlace)=String.format(Locale.US,"%.3f,%.3f",place.longitude,place.latitude)
    internal fun request(start:PlanPlace,end:PlanPlace):Request {
        require(start.valid && end.valid)
        val endpoint="https://router.project-osrm.org/route/v1/driving/"+position(start)+";"+position(end)
        return Request.Builder().url(endpoint+"?overview=false&steps=false&generate_hints=false")
            .header("User-Agent","Airframe/${BuildConfig.VERSION_NAME} (Android; private non-commercial journey planner)").build()
    }
    internal fun parse(data:String):DriveEstimate? {
        val value=Json.parseToJsonElement(data).jsonObject
        if(value["code"]?.jsonPrimitive?.content!="Ok")return null
        val best=value["routes"]?.jsonArray?.firstOrNull()?.jsonObject ?:return null
        val time=best["duration"]?.jsonPrimitive?.doubleOrNull ?:return null
        val distance=best["distance"]?.jsonPrimitive?.doubleOrNull ?:return null
        val anchors=value["waypoints"]?.jsonArray?.mapNotNull{it.jsonObject["distance"]?.jsonPrimitive?.doubleOrNull}
            ?:return null
        if(time !in 1.0..43200.0 || distance !in 10.0..2_000_000.0 ||
            anchors.size!=2 || anchors.any{it !in 0.0..2000.0})return null
        return DriveEstimate(ceil(time).toInt(),distance.roundToInt(),anchors.max())
    }
    suspend fun estimate(start:PlanPlace,end:PlanPlace):DriveEstimate = withContext(Dispatchers.IO) {
        gate.withLock {
            val wait=allowAt-System.nanoTime()/1_000_000L
            if(wait>0)delay(wait)
            ensureActive()
            allowAt=System.nanoTime()/1_000_000L+1200L
            try{
                client.newCall(request(start,end)).execute().use{r->
                    if(!r.isSuccessful)throw PlanEstimateProblem("The routing service returned ${r.code}.")
                    val source=r.body?.source() ?:throw PlanEstimateProblem("The route response was empty.")
                    if(source.request(128*1024L+1))throw PlanEstimateProblem("The route response was too large.")
                    parse(source.readUtf8()) ?:throw PlanEstimateProblem("No nearby road or usable route.")
                }
            }catch(e:CancellationException){throw e}
            catch(e:PlanEstimateProblem){throw e}
            catch(_:java.net.UnknownHostException){throw PlanEstimateProblem("Couldn’t find the routing server on this network.")}
            catch(_:java.net.ConnectException){throw PlanEstimateProblem("Couldn’t connect to the routing server.")}
            catch(_:java.net.SocketTimeoutException){throw PlanEstimateProblem("The routing service timed out.")}
            catch(_:javax.net.ssl.SSLException){throw PlanEstimateProblem("Couldn’t verify the routing service.")}
            catch(_:Exception){throw PlanEstimateProblem("Couldn’t read the route. You can enter travel time manually.")}
        }
    }
}
