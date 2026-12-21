package dev.airframe

import java.time.LocalDate
import kotlinx.serialization.Serializable

@Serializable
data class BoardHour(val at:Long,val on:Int,val late15:Int,val late45:Int,val canceled:Int,val diverted:Int) {
    val levels get()=listOf(on,late15,late45,canceled,diverted)
    val total get()=on+late15+late45+canceled+diverted
}

@Serializable
data class BoardSnapshot(
    val code:String,
    val departures:Boolean,
    val fetched:Long,
    val flights:List<Flight>,
    val hourly:List<BoardHour> = emptyList(),
    val link:String = "",
    val version:Int = 0,
) {
    val cacheKey get()=code+if(departures)"-D" else "-A"
    fun covers(airport:Airport,date:LocalDate):Boolean =
        code==airport.code && date in airport.date(fetched).minusDays(1)..airport.date(fetched).plusDays(1)
}

internal fun boardRows(
    airport:Airport, outgoing:Boolean, day:LocalDate, data:List<Flight>, saved:List<Flight>,
):List<Flight> {
    val start=day.atStartOfDay(airport.zone).toInstant().toEpochMilli()
    val end=day.plusDays(1).atStartOfDay(airport.zone).toInstant().toEpochMilli()
    val result=linkedMapOf<String,Flight>()
    fun consider(f:Flight) {
        // A manual date-only entry uses local midnight as a sort key. A
        // missing arrival also falls back to the departure in Flight.end.
        // Neither is an event to put on the clock or in an hourly chart.
        val side=f.boardOrigin(outgoing)
        if(f.dateOnly || (side.gateTime.best==null && side.runway.best==null))return
        val origin = if(outgoing) f.from else f.to
        val scheduled = if(outgoing) f.originalStart else f.originalEnd
        if(origin.code==airport.code && scheduled in start until end) result.putIfAbsent(f.id,f)
    }
    data.forEach(::consider)
    saved.filterNot {it.archived || it.random}.forEach(::consider)
    return result.values.sortedBy { if(outgoing) it.originalStart else it.originalEnd }
}


internal enum class BoardFilter(val label:String) {
    ALL("All flights"), LATE("Delayed"), FLYING("In the air"), CANCELLED("Cancelled");
    fun matches(f:Flight, outgoing:Boolean, at:Long):Boolean {
        if(this==ALL) return true
        val phase=f.phase(at)
        return when(this) {
            LATE -> phase!=Phase.CANCELLED &&
                ((if(outgoing) f.dep else f.arr).gateTime.delta ?: 0)>0
            FLYING -> phase==Phase.EN_ROUTE
            CANCELLED -> phase==Phase.CANCELLED
            else -> true
        }
    }
}

internal fun List<Flight>.filterBoard(query:String,outgoing:Boolean,filter:BoardFilter,at:Long): List<Flight> {
    val q = query.trim()
    if(q.isBlank() && filter==BoardFilter.ALL) return this
    return filter { f->
        val stop = if(outgoing) f.dep else f.arr
        filter.matches(f,outgoing,at) && (q.isBlank() || f.matches(q) ||
            (stop.gate.isNotBlank() && ("Gate "+stop.gate).contains(q,true)) ||
            (stop.terminal.isNotBlank() && (stop.terminalLabel.contains(q,true) || stop.terminal.contains(q,true))))
    }
}

internal fun Flight.boardOrigin(out:Boolean)=if(out)dep else arr
internal fun Flight.boardOther(out:Boolean)=if(out)to else from
internal fun Flight.boardTime(out:Boolean)=if(out)originalStart else originalEnd

internal fun Flight.stillExpected(out:Boolean,time:Long):Boolean {
    if(boardTime(out)>=time)return true
    val side=boardOrigin(out)
    if(cancelled || side.gateTime.actual!=null || side.runway.actual!=null && out)return false
    val status=phase(time)
    if(status in setOf(Phase.DIVERTED,Phase.CANCELLED,Phase.ARRIVED))return false
    if(out && status in setOf(Phase.TAXI_OUT,Phase.EN_ROUTE,Phase.TAXI_IN))return false
    val expected=side.gateTime.best?:boardTime(out)
    return expected>time || time-expected<=2*HOUR
}

internal fun boardHours(a:Airport,date:LocalDate,rows:List<Flight>,out:Boolean,at:Long):List<BoardHour> {
    val day=date.atStartOfDay(a.zone).toInstant().toEpochMilli()
    val end=date.plusDays(1).atStartOfDay(a.zone).toInstant().toEpochMilli()
    val counts=Array(((end-day+HOUR-1)/HOUR).toInt()){IntArray(5)}
    for(f in rows) {
        val t=f.boardTime(out)
        if(t !in day until end)continue
        val offset=((t-day)/HOUR).toInt()
        val delta=f.boardOrigin(out).gateTime.delta?:0
        val phase=f.phase(at)
        counts[offset][when {
            phase==Phase.CANCELLED->3
            phase==Phase.DIVERTED->4
            delta>=45->2
            delta>=15->1
            else->0
        }]++
    }
    return counts.mapIndexed{i,x->BoardHour(day+i*HOUR,x[0],x[1],x[2],x[3],x[4])}
}

internal val Flight.partnerOnly:Boolean get()=operatingCode.isNotBlank() &&
    !operatingCode.replace(" ","").equals(code.replace(" ",""),true)

internal fun Flight.sameService(other:Flight):Boolean {
    if(id==other.id)return true
    if(manual || other.manual || from.code!=other.from.code || to.code!=other.to.code ||
        originalStart!=other.originalStart || originalStart==0L)return false
    val original=operatingCode.ifBlank{code}
    val second=other.operatingCode.ifBlank{other.code}
    return (partnerOnly || other.partnerOnly) &&
        original.replace(" ","").equals(second.replace(" ",""),true)
}

internal fun Library.existingTrip(result:Flight):Flight? {
    fun owned(f:Flight)=f.user=="saved" || f.user=="sample" || (f.user.isNotBlank() && f.user==cloud.accountId)
    return visible.firstOrNull{it.id==result.id && owned(it)} ?:
        visible.firstOrNull{owned(it) && it.sameService(result)}
}

/** Board aggregates encode local clock fields in a UTC timestamp. This is NOT
 * the encoding of gate times, runway times, or delay chart observations.
 * Drop any spring gap, give two genuine repeated fall hours distinct instants. */
internal fun List<BoardHour>.atAirport(a:Airport,date:LocalDate):List<BoardHour> {
    val repeated=mutableMapOf<java.time.LocalDateTime,Int>()
    return mapNotNull{slot->
        val wall=java.time.Instant.ofEpochMilli(slot.at).atZone(java.time.ZoneOffset.UTC).toLocalDateTime()
        if(wall.toLocalDate()!=date)return@mapNotNull null
        val offsets=a.zone.rules.getValidOffsets(wall)
        if(offsets.isEmpty())return@mapNotNull null
        val n=repeated[wall]?:0
        repeated[wall]=n+1
        val offset=offsets.getOrNull(n)?:return@mapNotNull null
        slot.copy(at=wall.toInstant(offset).toEpochMilli())
    }.sortedBy{it.at}
}
