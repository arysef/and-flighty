package dev.airframe

import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/** An observation never becomes a flight status or a gate or arrival estimate. */
@kotlinx.serialization.Serializable
internal data class PlaneFix(
    val point:Point,val time:Long,val knots:Double?,val altitudeFt:Int?,val track:Double?,
) {
    fun current(at:Long)=at-time in -15_000L..90_000L
    val ahead:Point? get() = track?.let { point.along(it,3.0) }
    fun direction(config:Settings):String {
        val speed=knots?.let {
            when(config.speedUnit){
                "km/h"->(it*1.852).roundToInt().usNumber()+" km/h"
                "kt"->it.roundToInt().usNumber()+" kt"
                else->(it*1.15077945).roundToInt().usNumber()+" mph"
            }
        }
        val altitude=altitudeFt?.let {
            when(config.flightAltitudeUnit) {
                "km"->String.format(Locale.US,"%.2f km",it*.0003048)
                "m"->(it*.3048).roundToInt().usNumber()+" m"
                "FL"->"FL"+(it/100.0).roundToInt().toString().padStart(3,'0')
                else->it.usNumber()+" ft"
            }
        }
        return listOfNotNull(speed,altitude).joinToString("   ·   ")
    }
}

internal fun Point.along(bearing:Double,km:Double):Point {
    val d=km/6371.0088
    val b=Math.toRadians(bearing)
    val la=Math.toRadians(lat)
    val newLa=asin((sin(la)*cos(d)+cos(la)*sin(d)*cos(b)).coerceIn(-1.0,1.0))
    val newLo=atan2(sin(b)*sin(d)*cos(la),cos(d)-sin(la)*sin(newLa))
    return Point(Math.toDegrees(newLa),wrapped(lon+Math.toDegrees(newLo)))
}

internal val callPattern=Regex("[A-Z]{3}[0-9][0-9A-Z]{0,3}")
internal fun registration(value:String)=value.uppercase(Locale.US).replace("-","").trim()

@kotlinx.serialization.Serializable
internal data class TrackIdentity(
    val flightId:String,val call:String,val tail:String,val origin:Point,val destination:Point,val off:Long,
)
internal data class CommercialTrack(
    val flightId:String,val call:String,val tail:String,
    val from:Point,val to:Point,val off:Long,val due:Long,
) {
    // An arrival estimate can change repeatedly during a single flight.
    val identity=TrackIdentity(flightId,call,tail,from,to,off)
    companion object {
        fun forFlight(f:Flight,carriers:List<Carrier>,now:Long):CommercialTrack? {
            if(f.manual || f.random || f.phase(now)!=Phase.EN_ROUTE || f.isPast(now))return null
            val off=f.dep.runway.actual?:f.start
            val due=f.arr.runway.best?:f.end
            if(off<=0 || due<=off || now<off-2*MINUTE || now>due+3*HOUR)return null
            return identified(f,carriers,off,due)
        }
        // Reading an old track is strictly separate from eligibility to poll.
        // Scheduled or predicted landing times can't turn a live leg into history.
        fun landed(f:Flight,carriers:List<Carrier>,now:Long):CommercialTrack? {
            if(f.manual || f.random || f.cancelled || f.archived || !f.mine || f.sharedTraveler ||
                f.phase(now) !in listOf(Phase.TAXI_IN,Phase.ARRIVED))return null
            val off=f.dep.runway.actual?:f.start
            val landed=f.arr.runway.actual?:f.arr.gateTime.actual?:return null
            if(off<=0 || landed<=off || landed>now)return null
            return identified(f,carriers,off,landed)
        }
        private fun identified(f:Flight,carriers:List<Carrier>,off:Long,due:Long):CommercialTrack? {
            val code=Lookup.parse(f.operatingCode.ifBlank{f.code}) as? Lookup.Number?:return null
            val prefixes=carriers.asSequence().filter {
                (it.code==code.carrier || it.icao==code.carrier) && it.icao.matches(Regex("[A-Z]{3}"))
            }.map{it.icao}.distinct().toList()
            val supplied=f.callsign.trim().uppercase(Locale.US).replace(" ","")
            // Prefer the actual callsign (e.g. European alphanumeric flight identifiers).
            // Never treat a private registration, booking code or free form text as a callsign.
            val call=when {
                callPattern.matches(supplied) && (prefixes.isEmpty() || supplied.take(3) in prefixes)->supplied
                prefixes.size==1 -> prefixes.single()+code.digits.trimStart('0')
                else ->return null
            }
            if(!callPattern.matches(call) || call==registration(f.equipment.tail))return null
            return CommercialTrack(f.id,call,registration(f.equipment.tail),f.from.pos?:return null,
                f.destination.pos?:return null,off,due)
        }
    }
    fun nearRoute(point:Point,at:Long):Boolean {
        if(at<off-2*MINUTE || at>due+3*HOUR)return false
        val whole=distanceMiles(from,to)
        val flown=distanceMiles(from,point)
        val left=distanceMiles(point,to)
        val elapsed=(at-off).coerceAtLeast(0)/HOUR.toDouble()
        val remaining=(due-at).coerceAtLeast(0)/HOUR.toDouble()
        if(whole<3 || flown>elapsed*850+65 || left>remaining*850+175)return false
        return flown+left<=whole+max(85.0,whole*.16)
    }
}

internal fun JsonObject.part(name:String)=(get(name) as? JsonPrimitive)?.contentOrNull
internal fun JsonObject.number(name:String)=part(name)?.toDoubleOrNull()?.takeIf{it.isFinite()}

/** Validate time, identity, flight geometry and plausible motion. Ambiguity yields no observation. */
internal fun CommercialTrack.decodeFix(data:String,at:Long):PlaneFix? {
    val json=try { Json.parseToJsonElement(data) as? JsonObject } catch (_:Exception){null} ?: return null
    val raw=json.number("now")?:return null
    val whenRead=if(raw<100_000_000_000.0) (raw*1000).toLong() else raw.toLong()
    if(whenRead !in at-90_000..at+5_000)return null
    val aircraft=json["ac"] as? JsonArray?:return null
    return aircraft.mapNotNull { entry ->
        val record=entry as? JsonObject ?:return@mapNotNull null
        if(record.part("flight")?.trim()?.uppercase(Locale.US)!=call)return@mapNotNull null
        if(record.part("type") !in setOf("adsb_icao","adsb_icao_nt","adsr_icao","mlat"))return@mapNotNull null
        val registered=registration(record.part("r").orEmpty())
        if(registered.isNotBlank() && tail.isNotBlank() && tail!=registered)return@mapNotNull null
        val age=record.number("seen_pos")?.takeIf{it in 0.0..60.0}?:return@mapNotNull null
        val t=whenRead-(age*1000L).roundToLong()
        if(at-t>90_000L || record.part("alt_baro")=="ground")return@mapNotNull null
        val lat=record.number("lat")?.takeIf{it in -90.0..90.0}?:return@mapNotNull null
        val lon=record.number("lon")?.takeIf{it in -180.0..180.0}?:return@mapNotNull null
        val point=Point(lat,lon)
        if(!nearRoute(point,t))return@mapNotNull null
        val altitude=(record.number("alt_baro")?:record.number("alt_geom"))?.takeIf{it in -1500.0..62000.0}
        val speed=record.number("gs")?.takeIf{it in 0.0..810.0}
        val heading=record.number("track")?.takeIf{it in 0.0..360.0}
        if(speed!=null && speed<35.0 && (altitude?:0.0)<500.0)return@mapNotNull null
        PlaneFix(point,t,speed,altitude?.roundToInt(),heading)
    }.singleOrNull()
}

internal data class Observations(val samples:List<PlaneFix> = emptyList()) {
    fun fresh(at:Long)=samples.lastOrNull()?.takeIf{it.current(at)}
    fun include(next:PlaneFix):Observations {
        val last=samples.lastOrNull()?:return Observations(listOf(next))
        val dt=next.time-last.time
        if(dt<=0 || distanceMiles(last.point,next.point)>dt.toDouble()/HOUR*890+4)return this
        // One day at most, bounded even when a feed has a long outage.
        return Observations((samples+next).takeLast(1440))
    }
}

/** Optional public observations. An entirely separate HTTP client has no cookies, credentials,
 * Flighty headers or redirects. Only a public callsign or a rounded map region can leave it. */
internal class PublicPositions(
    private val origin:HttpUrl="https://api.adsb.lol/".toHttpUrl(),
    private val quota:ObservationQuota=ObservationQuota(),
    private val resolver:Dns=Dns.SYSTEM,
    private val clock:()->Long=System::currentTimeMillis,
) {
    private data class Read(val time:Long,val history:Observations)
    private val lock=Mutex()
    // Multiple IP addresses for the same host are common on airport and
    // mobile networks. Permit connection fallback before the HTTP request,
    // while keeping each quota reservation good for just one transmission.
    private class OneRequest {
        val sent=java.util.concurrent.atomic.AtomicBoolean()
    }
    private val client by lazy {
        OkHttpClient.Builder().dns(resolver).connectTimeout(4,TimeUnit.SECONDS).readTimeout(5,TimeUnit.SECONDS)
            .callTimeout(7,TimeUnit.SECONDS).retryOnConnectionFailure(true)
            .addNetworkInterceptor { chain->
                val request=chain.request()
                val permit=request.tag(OneRequest::class.java)
                if(permit==null || !permit.sent.compareAndSet(false,true))
                    throw java.net.ProtocolException("Observation already requested")
                chain.proceed(request)
            }
            .followRedirects(false).followSslRedirects(false).build()
    }
    @Volatile private var reads:Map<TrackIdentity,Read> = emptyMap()
    private val generation=java.util.concurrent.atomic.AtomicLong()
    private data class AreaRead(val time:Long,val data:TrafficRead?,val period:Long)
    private var taxi:TaxiTrace?=null

    @Synchronized fun observeTaxi(target:TaxiTarget,row:TrafficPoint):TaxiTrace {
        val updated=TaxiTrace.next(taxi,target,row)
        taxi=updated
        return updated
    }
    @Volatile private var areaReads:Map<TrafficArea,AreaRead> = emptyMap()
    @Synchronized fun clear() { generation.incrementAndGet(); reads=emptyMap(); areaReads=emptyMap();taxi=null }
    fun history(key:CommercialTrack):Observations = reads[key.identity]?.history?:Observations()

    // Shared quota and server backoff for both kinds of request. Called with lock held.
    private fun request(url:HttpUrl,at:Long,maxBytes:Long):String? {
        if(!quota.reserve(at))return null
        val request=Request.Builder().url(url).tag(OneRequest::class.java,OneRequest()).header("Accept","application/json")
            .header("User-Agent","Airframe/${BuildConfig.VERSION_NAME} (Android; personal flight tracker)").build()
        return try {
            client.newCall(request).execute().use { response ->
                if(response.code==429 || response.code==503) {
                    val value=response.header("Retry-After")
                    val until=value?.toLongOrNull()?.coerceIn(0,86400)?.let{at+it*1000} ?:
                        runCatching{ZonedDateTime.parse(value,DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()}.getOrNull()
                    val fallback=if(response.code==429)(at/DAY+1)*DAY else at+5*MINUTE
                    quota.pause((until?:fallback).coerceAtLeast(at+MINUTE))
                    return@use null
                }
                if(response.code!=200)return@use null
                val source=response.body?.source()?:return@use null
                if(source.request(maxBytes+1))return@use null
                source.readUtf8()
            }
        }catch(e:CancellationException){throw e}catch(_:Exception){null}
    }

    // Panning across a rounding boundary, entering full screen or closing it
    // must not cause a duplicate request or a fresh 60s wait for an old fix.
    private fun reusable(area:TrafficArea,at:Long,period:Long=MINUTE):AreaRead? {
        val snapshots=areaReads
        val direct=snapshots[area]
        if(direct!=null && at-direct.time in 0 until period)return direct
        if(area.milesNM!=60)return null
        val nearby=snapshots.entries.asSequence().filter{(region,read)->
            region.milesNM==60 && at-read.time in 0 until MINUTE && read.data!=null &&
                distanceMiles(region.center,area.center)<=25
        }.maxByOrNull{it.value.time}?.value ?: return null
        val data=nearby.data?:return null
        return nearby.copy(data=data.copy(points=data.points.filter{distanceMiles(it.fix.point,area.center)<=70}))
    }
    fun cachedArea(area:TrafficArea)=reusable(area,clock())?.data
    fun areaDelay(area:TrafficArea,taxiing:Boolean=false):Long {
        val at=clock()
        val last=reusable(area,at) ?: areaReads[area] ?: return 60_250L
        val period=if(taxiing)last.period else MINUTE
        return (last.time+period+250L-at).coerceIn(750L,60_250L)
    }
    fun positionDelay(key:CommercialTrack):Long {
        // Let a visible area query complete first. If it already found the
        // passenger's plane, its fix can supply this cycle without a second GET.
        val last=reads[key.identity]?.time ?: return 60_250L
        val interval=if(areaReads.any{it.key.milesNM==60})63_000L else 60_250L
        return (last+interval-clock()).coerceIn(900L,interval)
    }

    private fun regionalFix(key:CommercialTrack,at:Long,history:Observations):Pair<Long,PlaneFix>? {
        val batch=areaReads.entries.asSequence()
            .filter{it.key.milesNM==60 && at-it.value.time in 0L..16_000L}
            .maxByOrNull{it.value.time}?.value ?: return null
        val row=batch.data?.points?.singleOrNull{it.call==key.call} ?: return null
        if(row.ground || row.fix.altitudeFt==null || at-row.fix.time !in -5_000L..20_000L)return null
        if(key.tail.isNotEmpty() && row.tail!=key.tail)return null
        if(row.fix.knots!=null && row.fix.knots<35 && row.fix.altitudeFt<500)return null
        if(!key.nearRoute(row.fix.point,row.fix.time) || history.include(row.fix)===history)return null
        return batch.time to row.fix
    }

    suspend fun traffic(area:TrafficArea,taxiing:Boolean=false):TrafficRead?=withContext(Dispatchers.IO) {
        val before=generation.get()
        lock.withLock{
            ensureActive()
            val at=clock()
            val prior=areaReads[area]
            if(before!=generation.get())return@withLock null
            val period=if(taxiing && area.milesNM==9 && quota.shortInterval(at))20_000L else MINUTE
            reusable(area,at,period)?.let { saved->
                // A quota threshold or change of phase can lengthen the next
                // wait without producing a fresh network request.
                if(prior===saved && saved.period!=period)synchronized(this@PublicPositions){
                    if(before==generation.get())areaReads=areaReads+(area to saved.copy(period=period))
                }
                return@withLock saved.data
            }
            val target=origin.newBuilder().addPathSegments(area.path).build()
            val read=request(target,at,1024*1024L)?.let{area.decodeTraffic(it,clock())}
            synchronized(this@PublicPositions) {
                if(before!=generation.get())return@withLock null
                val data=read?:prior?.data?.takeIf{at-it.at in 0..90_000L}
                areaReads=areaReads.filterValues{at-it.time in 0 until 3*MINUTE}
                    .entries.sortedByDescending{it.value.time}.take(7).associate{it.key to it.value}+
                    (area to AreaRead(at,data,if(read==null)MINUTE else period))
                data
            }
        }
    }

    suspend fun update(key:CommercialTrack,restored:Observations=Observations()):Observations=withContext(Dispatchers.IO) {
        val before=generation.get()
        lock.withLock {
            ensureActive()
            val at=clock()
            val previous=reads[key.identity] ?: restored.samples.lastOrNull()?.let{Read(it.time,restored)}
            val history=previous?.history?:Observations()
            if(before!=generation.get())return@withLock Observations()
            if((previous!=null && at-previous.time in 0 until MINUTE) ||
                !callPattern.matches(key.call) || at !in key.off-2*MINUTE..key.due+3*HOUR)
                return@withLock history
            val regional=regionalFix(key,at,history)
            val fix=regional?.second ?: run {
                val url=origin.newBuilder().addPathSegments("v2/callsign").addPathSegment(key.call).build()
                request(url,at,192*1024L)?.let{key.decodeFix(it,clock())}
            }
            val result=if(fix==null)history else history.include(fix)
            // Commit and clear are mutually exclusive. The network operation is
            // outside the monitor so switching off the feed never waits on it.
            synchronized(this@PublicPositions) {
                if(before!=generation.get())return@withLock Observations()
                reads=reads.filterValues{at-it.time in 0..DAY}.entries.sortedByDescending{it.value.time}
                    .take(11).associate{it.key to it.value} + (key.identity to Read(regional?.first ?: at,result))
                result
            }
        }
    }
}

internal const val OBSERVATION_GAP=4*MINUTE

/** A continuous solid stroke means two consecutive measurements. Missing
 * intervals, the lead-in and the remaining route use the dashed base path.
 * Use the real time at the last observation for progress during signal loss. */
internal data class ObservedArc(
    val points:List<Point>,val index:Float,val ahead:Point?,val first:Int,val last:Int,
    val breaks:Set<Int>,val estimated:Boolean,
)

internal fun PositionDisplay.observedArc(f:Flight,count:Int):ObservedArc? {
    val leg=key?:return null
    if(!permitted || leg.flightId!=f.id || count<6)return null
    val from=f.from.pos?:return null
    val to=f.destination.pos?:return null
    val trail=readings.samples
    val fix=trail.lastOrNull()?:return null
    if(active!=null && fix!=active)return null
    val stale=active==null
    val at=if(landed)leg.due else if(stale)estimatedAt?:return null else fix.time
    if(at<fix.time || at>leg.due+3*HOUR)return null
    val start=trail.first()
    val before=distanceMiles(from,start.point).toDouble()
    val after=distanceMiles(fix.point,to).toDouble()
    val prefix=(count*before/(before+after).coerceAtLeast(1.0)).roundToInt().coerceIn(2,count-2)
    val suffix=count-prefix
    val points=ArrayList<Point>(count+trail.size)
    val breaks=mutableSetOf<Int>()
    for(i in 0 until prefix)points.add(greatCircle(from,start.point,i.toDouble()/prefix))
    for((i,reading)in trail.withIndex()){
        if(i>0 && reading.time-trail[i-1].time>OBSERVATION_GAP){
            // Subdivide the geographic gap to keep a long connector close
            // to the earth even when it crosses the date line.
            val p=trail[i-1].point
            val steps=(distanceMiles(p,reading.point)/80).coerceIn(1,80)
            for(j in 1 until steps){
                breaks+=points.size
                points.add(greatCircle(p,reading.point,j.toDouble()/steps))
            }
            breaks+=points.size
        }
        points.add(reading.point)
    }
    val last=points.lastIndex
    for(i in 1..suffix)points.add(greatCircle(fix.point,to,i.toDouble()/suffix))
    val remaining=leg.due-fix.time
    val fraction=if(landed)1.0 else if(stale && remaining>0)((at-fix.time).toDouble()/remaining).coerceIn(0.0,.995) else 0.0
    return ObservedArc(points,last+(fraction*suffix).toFloat(),if(stale)null else fix.ahead,
        prefix,last,breaks,stale && !landed)
}
