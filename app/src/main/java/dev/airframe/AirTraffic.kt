package dev.airframe

import java.util.Locale
import kotlin.math.*
import kotlinx.serialization.json.*

/** Public airport or rounded aircraft areas. Never pass device location to this provider. */
@ConsistentCopyVisibility
internal data class TrafficArea private constructor(val center:Point,val milesNM:Int) {
    val path get()=String.format(Locale.US,"v2/point/%.2f/%.2f/%d",center.lat,center.lon,milesNM)
    companion object {
        private fun rounded(p:Point?,cells:Double,radius:Int):TrafficArea? {
            if(p==null || p.lat !in -85.0..85.0 || p.lon !in -180.0..180.0)return null
            return TrafficArea(Point(round(p.lat*cells)/cells,round(p.lon*cells)/cells),radius)
        }
        fun airport(port:Airport)=rounded(port.pos,100.0,9)
        fun around(fix:PlaneFix?,now:Long)=rounded(fix?.takeIf{it.current(now)}?.point,4.0,60)
    }
}

internal data class TrafficPoint(
    val call:String,val model:String,val fix:PlaneFix,val ground:Boolean,
    // Used only in memory to reject a mismatched plane in this batch.
    val tail:String="", val journey:TrafficJourney?=null,
) {
    fun recent(now:Long)=fix.current(now) && now-fix.time<=if(ground)75_000L else 90_000L
}

internal data class TrafficRead(val at:Long,val points:List<TrafficPoint>) {
    fun fresh(now:Long)=points.filter{it.recent(now)}
}

internal data class TrafficSelection(val call:String,val tail:String) {
    fun identify(points:List<TrafficPoint>):TrafficPoint? {
        val candidate=points.singleOrNull{it.call==call}?:return null
        if(tail.isNotBlank() && candidate.tail.isNotBlank() && candidate.tail!=tail)return null
        return candidate
    }
}

// The list is only a fallback when no catalog is available. Do not label an
// unrecognized or private identifier as an airline, or guess passenger identity.
internal val commonAirlines=setOf(
    "AAL","ASA","JBU","DAL","UAL","SWA","NKS","FFT","HAL","SKW","ENY","RPA","JIA","ASH","EDV","PDT",
    "GJS","QXE","AAY","ACA","WJA","JZA","AMX","AVN","LAN","TAM","BAW","VIR","AFR","DLH","EWG","KLM",
    "SAS","IBE","BEL","SWR","AUA","FIN","EIN","THY","EZY","RYR","WZZ","TAP","ICE","LOT","ITA",
    "ANA","JAL","KAL","AAR","CPA","CCA","CSN","CES","EVA","CAL","SIA","QFA","ANZ","UAE","QTR","ETD",
    "AIC","IGO","SVA","ELY","ETH","SAA","FDX","UPS","GTI","SIA","CXA","VJC","MAS","GIA","PAL"
)
internal fun List<Carrier>.airlinePrefixes()=asSequence()
    .filter{it.icao.length==3 && it.code.length==2 && it.name.isNotBlank()}
    .map{it.icao.uppercase(Locale.ROOT)}.toSet()+commonAirlines

internal fun Flight.airfieldTarget(airport:Airport,carriers:List<Carrier>,now:Long):TrafficSelection? {
    val stage=phase(now)
    if(manual || random || cancelled || dateOnly || stage in setOf(Phase.CANCELLED,Phase.UNCONFIRMED))return null
    val departing=stage in setOf(Phase.BOARDING,Phase.SCHEDULED,Phase.TAXI_OUT) &&
        from.code==airport.code && now-start in -90*MINUTE..120*MINUTE
    // A reported landing can precede a stale scheduled gate time by an hour,
    // or follow an overdue estimate. The landing starts the actual taxi window.
    val landing=arr.runway.actual
    val arriving=destination.code==airport.code && when {
        stage==Phase.TAXI_IN && landing!=null -> now-landing in 0..45*MINUTE
        stage in setOf(Phase.EN_ROUTE,Phase.TAXI_IN,Phase.ARRIVED) -> now-end in -45*MINUTE..30*MINUTE
        else -> false
    }
    if(!departing && !arriving)return null
    val line=Lookup.parse(operatingCode.ifBlank{code}) as? Lookup.Number ?:return null
    val prefixes=carriers.filter{it.code==line.carrier || it.icao==line.carrier}
        .map{it.icao}.filter{it.length==3}.distinct()
    val actual=callsign.uppercase(Locale.ROOT).replace(" ","")
    val tail=registration(equipment.tail)
    val target=when {
        callPattern.matches(actual) && (prefixes.isEmpty() || actual.take(3) in prefixes) -> actual
        prefixes.size==1 && tail.isNotEmpty()->prefixes.single()+line.digits.trimStart('0')
        else->return null
    }
    if(target==tail || !callPattern.matches(target))return null
    return TrafficSelection(target,tail)
}

private val txTypes=setOf("adsb_icao","adsb_icao_nt","adsr_icao","mlat")
private val aircraftCode=Regex("[A-Z0-9]{2,5}")
internal fun TrafficArea.decodeTraffic(data:String,at:Long):TrafficRead? {
    val json=try{Json.parseToJsonElement(data) as? JsonObject}catch(_:Exception){null}?:return null
    val raw=json.number("now")?:return null
    val stamp=if(raw<100_000_000_000.0)(raw*1000).toLong()else raw.toLong()
    if(stamp !in at-90_000L..at+5_000L)return null
    val rows=json["ac"] as? JsonArray?:return null
    val points=rows.asSequence().take(4096).mapNotNull { e->
        val row=e as? JsonObject ?:return@mapNotNull null
        if(row.part("type") !in txTypes)return@mapNotNull null
        val call=row.part("flight")?.trim()?.uppercase(Locale.ROOT)?:return@mapNotNull null
        val tail=registration(row.part("r").orEmpty())
        if(!callPattern.matches(call) || call==tail)return@mapNotNull null
        val age=row.number("seen_pos")?.takeIf{it in 0.0..60.0}?:return@mapNotNull null
        val t=stamp-(age*1000).roundToLong()
        val lat=row.number("lat")?.takeIf{it in -85.0..85.0}?:return@mapNotNull null
        val lon=row.number("lon")?.takeIf{it in -180.0..180.0}?:return@mapNotNull null
        val pt=Point(lat,lon)
        if(distanceMiles(pt,center)>milesNM*1.151+1)return@mapNotNull null
        val ground=row.part("alt_baro")=="ground"
        val altitude=if(ground)null else (row.number("alt_baro")?:row.number("alt_geom"))
            ?.takeIf{it in -1500.0..62000.0}?.roundToInt()?:return@mapNotNull null
        val speed=row.number("gs")?.takeIf{it in 0.0..810.0}
        val heading=(row.number("track")?:row.number("true_heading"))?.takeIf { it in 0.0..360.0 }
        val model=row.part("t")?.takeIf(aircraftCode::matches).orEmpty()
        TrafficPoint(call,model,PlaneFix(pt,t,speed,altitude,heading),ground,tail).takeIf{it.recent(at)}
    }.groupBy{it.call}.values.mapNotNull{it.singleOrNull()}
    return TrafficRead(stamp,points)
}
