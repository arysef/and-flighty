package dev.airframe

import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.*

enum class ReportType(val title: String) {
    PASSPORT("Flight Passport"), DELAYS("Delay Report"), AIRCRAFT("Aircraft Stats"), YEAR("Year in Review")
}

internal val Flight.destination get() = divertedTo ?: to
internal val Flight.airlineName get() = airline.ifBlank { carrier }
// When a gate clock is missing, compare two recorded runway clocks on the same basis.
internal val Stop.observedDelta get() =
    diffMinutes(gateTime.scheduled,gateTime.actual) ?: diffMinutes(runway.scheduled,runway.actual)
internal val Flight.arrivalDelta get() = arr.observedDelta ?: arr.gateTime.delta
internal val Flight.departureDelta get() = dep.observedDelta ?: dep.gateTime.delta
internal val Flight.routeName get() = from.code+"–"+destination.code
internal val Flight.typeCode get() = equipment.icao.ifBlank { equipment.model }
internal val Flight.typeName get() = equipment.statsName.ifBlank { equipment.model }.ifBlank {equipment.icao}
internal val Flight.delayed get() = (arrivalDelta ?: 0) > 0
internal val Flight.born: LocalDate? get() =
    runCatching { LocalDate.parse(equipment.firstFlight.take(10)) }.getOrNull()

/** Travel age, not the aircraft's current age. An inconsistent date is omitted. */
internal val Flight.ageMonths: Int? get() {
    val first = born ?: return equipment.age.takeIf { it in 1..110 }?.times(12)
    if(first>travelDate) return null
    return ChronoUnit.MONTHS.between(first,travelDate).toInt().takeIf { it in 0..1320 }
}

internal fun ageString(months:Int?):String = when {
    months==null -> "—"
    months==0 -> "< 1 month"
    months==1 -> "1 month"
    months<12 -> "$months months"
    months<24 -> "1 year"
    else -> "${(months+6)/12} years"
}

internal fun Int.percentOf(denominator:Int) =
    if(denominator<=0) "—" else "${(this*100.0/denominator).roundToInt()}%"
internal fun Double.decimal(digits:Int=1) = String.format(Locale.US,"%." + digits + "f",this)
internal fun distanceText(km:Double,metric:Boolean):String =
    if(metric) "${km.roundToLong().usNumber()} km" else "${(km/1.609344).roundToLong().usNumber()} mi"
internal fun gateTimeText(minutes:Long):String =
    if(minutes >= 1440) "${(minutes+30)/1440}d ${(minutes+30)/60%24}h" else duration(minutes*MINUTE)
internal fun String.countryName()= if(length==2 && all {it in 'A'..'Z'}) Locale.Builder().setRegion(this).build().getDisplayCountry(Locale.US) else this

internal data class RankedGroup(val label:String,val flights:List<Flight>,val value:Double) {
    val head get() = flights.first()
}
internal enum class Measure(val text:String) { FLIGHTS("Flights"), DISTANCE("Distance"), TIME("Time"), DELAY("Delays") }

internal fun List<Flight>.ranked(measure:Measure=Measure.FLIGHTS,group:(Flight)->String):List<RankedGroup> =
    groupBy(group).filterKeys { it.isNotBlank() }.map { (label,items) ->
        RankedGroup(label,items, when(measure) {
            Measure.FLIGHTS -> items.size.toDouble()
            Measure.DISTANCE -> items.sumOf{it.kilometers}
            Measure.TIME -> items.sumOf{it.blockMinutes.toDouble()}
            Measure.DELAY -> items.sumOf{(it.arrivalDelta ?: 0).coerceAtLeast(0).toDouble()}
        })
    }.sortedByDescending {it.value}

internal data class DelayRow(val name:String,val flights:List<Flight>,val late:Int) {
    val ratio get()=if(flights.isEmpty()) 0.0 else late.toDouble()/flights.size
    val percent get()=late.percentOf(flights.size)
}

internal fun List<Flight>.performance(
    leave:Boolean=false, key:(Flight)->String
):List<DelayRow> {
    fun value(f:Flight)=if(leave) f.departureDelta else f.arrivalDelta
    return filter { value(it)!=null }.groupBy(key).filterKeys { it.isNotBlank() }.map { (label,rows) ->
        DelayRow(label,rows,rows.count { value(it)!!>0 })
    }.sortedWith(compareByDescending<DelayRow>{it.ratio}.thenByDescending{it.flights.size})
}

/** Both charts and the Passport masthead use this definition of a transfer.
 * A brief stay followed by a round trip is still a destination. */
internal fun List<Flight>.shortTransfer(i:Int):Boolean {
    val a=getOrNull(i)?:return false
    val b=getOrNull(i+1)?:return false
    return a.user==b.user && a.mine==b.mine && !a.dateOnly && !b.dateOnly &&
        a.destination.code==b.from.code && a.originalEnd>a.originalStart &&
        b.originalStart-a.originalEnd in 0L until 8*HOUR && !roundTripStop(this,i)
}

/** One departure and one arrival from a short connection are a single airport visit. */
internal fun airportVisits(rows:List<Flight>):List<RankedGroup> {
    val groups=linkedMapOf<String,MutableList<Flight>>()
    val ordered=rows.sortedBy {it.originalStart}
    for((i,f) in ordered.withIndex()) {
        val connected=ordered.shortTransfer(i-1)
        if(!connected) groups.getOrPut(f.from.code){ mutableListOf() }.add(f)
        groups.getOrPut(f.destination.code){ mutableListOf() }.add(f)
    }
    return groups.filterKeys { it.isNotBlank() }.map { (key,list) ->
        RankedGroup(key,list.asReversed(),list.size.toDouble())
    }.sortedByDescending {it.value}
}

internal fun countryGroups(rows:List<Flight>):List<RankedGroup> {
    val groups=linkedMapOf<String,MutableList<Flight>>()
    for (f in rows) for (code in setOf(f.from.country,f.destination.country)) {
        if(code.length==2 && code.all {it in 'A'..'Z'}) groups.getOrPut(code) { mutableListOf() }.add(f)
    }
    return groups.map { (k,v) -> RankedGroup(k,v,v.size.toDouble()) }.sortedByDescending {it.value}
}

internal fun Flight.forPassenger(member:String?)= if(member==null)mine else
    !mine && member.isNotBlank() && user==member && (sharedTraveler || user.startsWith("guest-"))
internal fun historicalFlights(rows:List<Flight>,time:Long,member:String?=null) =
    rows.filter{ it.forPassenger(member) && it.inHistory(time) }.sortedByDescending { it.originalStart }
internal fun historyYears(rows:List<Flight>) = listOf(0)+rows.map {it.travelDate.year}.distinct().sortedDescending()

/** Single source for the cards, share sheet and drill-down reports. Only completed, personal trips
 * contribute to mileage. Cancellations are kept for the timeline and cancellation breakdown. */
internal class LogBook(all:List<Flight>,val year:Int,time:Long,val member:String?=null) {
    val range = if(year==0) "All-Time" else year.toString()
    val rows = historicalFlights(all,time,member).filter { year==0 || it.travelDate.year==year }
    val flights = rows.filterNot {it.cancelled || it.phase(time)==Phase.CANCELLED}
    val network by lazy { PassportNetwork(flights) }
    val count = flights.size
    val cancelled = rows.size-count
    val stats = summarize(flights,time,member)
    val totalKm=flights.sumOf {it.kilometers}
    val domestic=flights.count {it.from.country.isNotBlank() && it.from.country==it.destination.country}
    val international=flights.count {it.from.country.isNotBlank() && it.destination.country.isNotBlank() &&
        it.from.country!=it.destination.country}
    val longHaul=flights.count {it.originalEnd-it.originalStart>=6*HOUR}
    val arrivals=flights.filter {it.arrivalDelta!=null}
    val departures=flights.filter {it.departureDelta!=null}
    val delayed=arrivals.filter {it.delayed}
    val worst=delayed.maxByOrNull {it.arrivalDelta ?: 0}
    val averageDelay=if(delayed.isEmpty()) 0 else stats.delayMinutes/delayed.size
    val netDelay=arrivals.sumOf {it.arrivalDelta!!.toLong()}
    val lostHours=(stats.delayMinutes/60.0).roundToInt()
    val timedCount=flights.count{!it.dateOnly && it.end>it.start}
    val averageTime=if(timedCount>0) (stats.minutes.toDouble()/timedCount).roundToLong() else 0L
    // Some airline histories contain a landing earlier than takeoff. Those records cannot
    // establish either a runway interval or taxi intervals. Keep milliseconds to the final sum.
    private val withRunway=flights.filter {f->
        val start=f.dep.runway.actual
        val finish=f.arr.runway.actual
        start!=null && finish!=null && finish-start in 1..48*HOUR
    }
    val airborne=withRunway.map {it.arr.runway.actual!!-it.dep.runway.actual!!}
    val taxi=withRunway.flatMap {f->
        listOfNotNull(
            (f.dep.gateTime.actual ?: f.dep.gateTime.estimate)?.let{f.dep.runway.actual!!-it},
            (f.arr.gateTime.actual ?: f.arr.gateTime.estimate)?.let{it-f.arr.runway.actual!!})
    }.filter {it in 0L..12*HOUR}
    val airports by lazy { airportVisits(flights) }
    val homeCode by lazy { passportBase(flights) }
    val countries by lazy { countryGroups(flights) }
    val aircraft by lazy { flights.ranked {it.typeCode} }
    val tails by lazy { flights.ranked {it.equipment.tail} }
    val favorite by lazy { aircraft.firstOrNull()?.flights?.ranked {it.carrier}?.firstOrNull()?.head
        ?: aircraft.firstOrNull()?.head }
    val ages by lazy { flights.mapNotNull {f->f.ageMonths?.let { it to f }}.sortedBy{it.first} }
    val medianAge:Int? by lazy {
        if(ages.isEmpty()) null else (ages[(ages.size-1)/2].first + ages[ages.size/2].first)/2
    }
    val busiest by lazy { flights.ranked {it.airlineName}.firstOrNull() }
    val topRoutes by lazy { flights.ranked {it.routeName} }
    val delayTotals by lazy { delayed.ranked(Measure.DELAY) {it.airlineName} }
    val longest by lazy { flights.maxByOrNull {it.kilometers} }
    val earliest by lazy { flights.minByOrNull {it.originalStart} }
    val recent by lazy { flights.maxByOrNull {it.originalStart} }
    val performance by lazy {
        val count=IntArray(7)
        for(f in rows) {
            val m=f.arrivalDelta
            val bin=when {
                f.cancelled || f.phase(time)==Phase.CANCELLED -> 5
                f.divertedTo!=null || f.phase(time)==Phase.DIVERTED -> 6
                m==null -> continue
                m<0 -> 0
                m<15 -> 1
                m<30 -> 2
                m<45 -> 3
                else -> 4
            }
            count[bin]++
        }
        listOf("Early","On Time","15m Late","30m Late","45m+ Late","Canceled","Diverted")
            .mapIndexed {i,title -> title to count[i]}
    }
}

// Regional breakdown in the travel log. These are application groupings of ISO airport country
// codes. Percentages always use the size of the displayed region's inventory as denominator.
private val regions=listOf(
    "Europe" to "AD AL AT AX BA BE BG BY CH CY CZ DE DK EE ES FI FO FR GB GG GI GR HR HU IE IM IS IT JE LI LT LU LV MC MD ME MK MT NL NO PL PT RO RS RU SE SI SJ SK SM UA VA XK",
    "N. America" to "BM CA GL MX PM US",
    "Asia" to "AF AM AZ BD BN BT CN GE HK ID IN JP KG KH KP KR KZ LA LK MM MN MO MV MY NP PH PK SG TH TJ TL TM TW UZ VN",
    "C. America" to "BZ CR GT HN NI PA SV",
    "Oceania" to "AS AU CC CK CX FJ FM GU KI MH MP NC NF NR NU NZ PF PG PN PW SB TK TO TV UM VU WF WS",
    "Africa" to "AO BF BI BJ BW CD CF CG CI CM CV DJ DZ EG EH ER ET GA GH GM GN GQ GW IO KE KM LR LS LY MA MG ML MR MU MW MZ NA NE NG RE RW SC SD SH SL SN SO SS ST SZ TD TG TN TZ UG YT ZA ZM ZW",
    "Caribbean" to "AG AI AW BB BL BQ BS CU CW DM DO GD GP HT JM KN KY LC MF MQ MS PR SX TC TT VC VG VI",
    "Middle East" to "AE BH IL IQ IR JO KW LB OM PS QA SA SY TR YE",
    "S. America" to "AR BO BR CL CO EC FK GF GY PE PY SR UY VE",
).map{it.first to it.second.split(' ').toSet()}
internal fun countryRegions(visited:Set<String>)=regions.map{(label,codes)->
    Triple(label,codes.count {it in visited},codes.size)
}
