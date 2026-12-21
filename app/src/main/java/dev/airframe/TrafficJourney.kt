package dev.airframe

import java.util.Locale

/** These are labels for observed aircraft, never a source of positions. Do
 * not infer a route from a callsign, heading or location alone. */
internal data class TrafficJourney(val from:String,val to:String,val carrier:String,val likely:Boolean=false) {
    val label get()="$from–$to"
}

internal class TrafficSchedule private constructor(
    val airport:String, val received:Long, private val candidates:Map<String,List<Movement>>,
) {
    private data class Movement(
        val call:String,val tail:String,val explicit:Boolean,val departure:Boolean,
        val origin:Long,val anchor:Long,val airborne:Long?,val landed:Long?,
        val route:TrafficJourney,
    ) {
        fun plausible(observation:TrafficPoint):Boolean {
            val at=observation.fix.time
            if(tail.isNotBlank() && observation.tail.isNotBlank() && observation.tail!=tail)return false
            // A callsign assembled from the operating airline and number
            // has to be corroborated by the airframe at both sources.
            if(!explicit && (tail.isBlank() || tail!=observation.tail))return false
            if(departure) {
                if(at-anchor !in -90*MINUTE..90*MINUTE)return false
                if(airborne!=null && at-airborne>if(observation.ground)2*MINUTE else 16*MINUTE)return false
                if(!observation.ground && at < (airborne?:anchor)-8*MINUTE)return false
            } else {
                if(at-anchor !in -45*MINUTE..35*MINUTE)return false
                if(landed!=null && at-landed>if(observation.ground)48*MINUTE else 2*MINUTE)return false
                if(observation.ground && at < (landed?:anchor)-18*MINUTE)return false
            }
            return true
        }
    }

    fun recent(now:Long)=now-received in -MINUTE..12*MINUTE
    fun resolve(point:TrafficPoint,now:Long):TrafficJourney? {
        if(!recent(now) || !point.recent(now))return null
        val rows=candidates[point.call]?:return null
        val matches=rows.filter{it.plausible(point)}
        val first=matches.firstOrNull()?:return null
        // Multiple marketing rows for the same operation are harmless.
        if(matches.any{it.origin!=first.origin || it.route!=first.route || it.departure!=first.departure})return null
        return first.route
    }

    companion object {
        private val carrierKey=Regex("[A-Z]{3}")
        private val portKey=Regex("[A-Z0-9]{3,4}")
        fun fromBoards(port:Airport,departures:BoardSnapshot,arrivals:BoardSnapshot,
            carriers:List<Carrier>,now:Long):TrafficSchedule? {
            if(!departures.departures || arrivals.departures || listOf(departures,arrivals).any{
                it.code!=port.code || now-it.fetched !in -MINUTE..12*MINUTE})return null
            val operating=carriers.filter{it.icao.matches(carrierKey)}
                .groupBy{it.code}.mapValues{(_,rows)->rows.map{it.icao}.distinct()}
            val list=mutableListOf<Movement>()
            fun add(f:Flight,out:Boolean) {
                if(f.manual || f.random || f.cancelled || f.divertedTo!=null || !f.hasRoute ||
                    !portKey.matches(f.from.code) || !portKey.matches(f.to.code) || f.to.code==f.from.code)return
                if((if(out)f.from else f.to).code!=port.code)return
                val anchor=if(out)f.start else f.end
                if(anchor-now !in -100*MINUTE..105*MINUTE || f.phase(now) in setOf(Phase.CANCELLED,Phase.DIVERTED))return
                val number=Lookup.parse(f.operatingCode.ifBlank{f.code}) as? Lookup.Number ?:return
                val prefixes=operating[number.carrier] ?: if(number.carrier.matches(carrierKey))
                    listOf(number.carrier) else return
                val tail=registration(f.equipment.tail)
                val explicit=f.callsign.isNotBlank()
                val call=if(explicit)f.callsign.uppercase(Locale.ROOT).replace(" ","")
                    else (prefixes.singleOrNull()?:return)+number.digits.trimStart('0')
                if(!callPattern.matches(call) || call.take(3) !in prefixes || call==tail || !explicit && tail.isEmpty())return
                list+=Movement(call,tail,explicit,out,f.originalStart,anchor,f.dep.runway.actual,f.arr.runway.actual,
                    TrafficJourney(f.from.code,f.to.code,number.carrier))
            }
            departures.flights.forEach{add(it,true)}
            arrivals.flights.forEach{add(it,false)}
            return TrafficSchedule(port.code,minOf(departures.fetched,arrivals.fetched),list.groupBy{it.call})
        }
    }
}
