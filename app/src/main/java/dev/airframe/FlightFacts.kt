package dev.airframe

import java.time.*
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Optional links only come from this user's own saved record, never from inferred identifiers. */
internal fun Flight.liveUrl():String? {
    val u=sharingUrl.toHttpUrlOrNull() ?:return null
    return sharingUrl.takeIf{
        u.scheme=="https" && u.host in setOf("live.flighty.app","flighty.app","flighty.com","live.flighty.com") &&
            u.username.isEmpty() && u.password.isEmpty() && u.port==443 &&
            u.encodedPath.length>1 && u.fragment==null && it.length<=2048 && it.none{c->c.isWhitespace()}
    }
}

internal fun Flight.shareText(now:Long,clock24:Boolean,sample:Boolean,includeLink:Boolean):String {
    val view=guidance(now)
    val endPort=destination
    if(dateOnly)return (if(sample)"Sample trip · " else "")+code+" · "+from.format(originalStart,"EEE, MMM d, yyyy")+
        "\n"+from.code+" → "+endPort.code+if(cancelled)"\nCanceled" else ""
    // The header identifies the scheduled service. When its departure
    // crosses midnight, date both local clocks explicitly.
    val shifted=from.date(view.start)!=travelDate
    fun leg(a:Airport,at:Long)=a.code+" "+(if(shifted)a.format(at,"MMM d, ") else "")+
        a.clock(at,clock24)+" "+a.format(at,"z")
    return buildList {
        add((if(sample)"Sample trip · " else "")+code+" · "+from.format(originalStart,"EEE, MMM d"))
        val last=view.end
        val legEnd=if(last==null)view.code else leg(view.arrival?.airport?:to,last)+
            if(shifted)"" else dayShift(from.date(view.start),(view.arrival?.airport?:to).date(last))
        add(leg(from,view.start)+" → "+legEnd)
        if(view.diverted) {
            add(view.detail)
            add(view.original)
        } else add(status(now))
        if(includeLink && !sample)liveUrl()?.let{add(it)}
    }.joinToString("\n")
}

internal fun dayShift(start:LocalDate,end:LocalDate):String {
    val days=ChronoUnit.DAYS.between(start,end)
    return when{days>0->" +$days";days<0->" $days";else->""}
}

internal fun Flight.zoneChange():Int {
    val instant=Instant.ofEpochMilli(end)
    return (destination.zone.rules.getOffset(instant).totalSeconds-from.zone.rules.getOffset(instant).totalSeconds)/60
}
internal fun zoneDuration(delta:Int):String {
    val mins=abs(delta)
    val sign=if(delta<0)"−" else if(delta>0)"+" else ""
    val h=mins/60
    return sign+when{
        mins%60==0 -> if(h==1)"1 Hour" else "$h Hours"
        h==0 -> "$mins min"
        else -> "${h}h ${mins%60}m"
    }
}
/** One clock for the row, search and detail. Ignore reported events
 * in the future and never let a takeoff time stand in for an arrival. */
internal fun Flight.nextAirEvent(stage:Phase,at:Long):Pair<String,Long>? {
    val arrival=arr.asOf(at)
    val gate=arrival.gateTime.best
    return when(stage){
        Phase.TAXI_OUT->dep.runway.asOf(at).best?.let{"Takeoff" to it}
        Phase.EN_ROUTE->arrival.runway.best?.let{"Landing" to it} ?:gate?.let{"Gate Arrival" to it}
        Phase.TAXI_IN->gate?.let{"Gate Arrival" to it}
        else->null
    }
}

internal fun Flight.countdown(t:Long):String {
    val stage=phase(t)
    pendingReport(t,stage)?.let{return it.title}
    if(manual && !cancelled && stage==Phase.UNCONFIRMED)return "Recorded flight"
    val (label,at)=when(stage){
        Phase.CANCELLED -> return "Flight cancelled"
        Phase.DIVERTED -> return if(divertedTo!=null)"Diverted to "+divertedTo.code else "Flight diverted"
        Phase.ARRIVED -> return if((arrivalDelta?:0)>0)"Arrived "+duration(arrivalDelta!!*MINUTE)+" late"
            else if((arrivalDelta?:0)<0)"Arrived "+duration(-arrivalDelta!!*MINUTE)+" early" else "Arrived"
        Phase.UNCONFIRMED -> return "Awaiting final status"
        Phase.EN_ROUTE,Phase.TAXI_IN,Phase.TAXI_OUT -> nextAirEvent(stage,t) ?: return stage.label
        else->dep.gateTime.asOf(t).best?.let{"Gate Departure" to it}
            ?:dep.runway.asOf(t).best?.let{"Takeoff" to it} ?:return stage.label
    }
    val left=at-t
    if(left<=-MINUTE)return when(stage){
        Phase.EN_ROUTE->"In the air"
        Phase.BOARDING->if(dep.boardingUrgent)"Awaiting departure" else "Boarding"
        Phase.TAXI_IN,Phase.TAXI_OUT->stage.label
        else->"Awaiting departure"
    }
    return when{
        left<MINUTE -> "$label now"
        left>=48*HOUR -> "$label in ${left/DAY} days"
        else->"$label in "+duration(left)
    }
}

internal fun Stop.weatherDescription(metric:Boolean):String {
    val temp=temperatureC?.let{if(metric)"$it°C" else "${(it*1.8+32).roundToInt()}°F"}
    return when {
        temp!=null && weather.isNotBlank() -> temp+" and "+weather.lowercase(Locale.US)
        temp!=null -> temp
        weather.isNotBlank()->weather
        else->"No forecast available"
    }
}

internal enum class TimingColumn(val label:String){
    ORIGINAL("Initial"),SCHEDULED("Scheduled"),PREDICTED("Predicted"),ESTIMATED("Estimated"),ACTUAL("Actual");
    fun get(times:Times):Long?=when(this){
        ORIGINAL->times.initial
        SCHEDULED->times.scheduled
        PREDICTED->times.prediction
        ESTIMATED->times.estimate
        ACTUAL->times.actual
    }
}
internal data class TimingRow(
    val label:String,val group:String,val port:Airport?,val values:Map<TimingColumn,Long>,val baseline:Long?
) {
    fun text(column:TimingColumn,clock24:Boolean):String {
        val ms=values[column] ?:return "—"
        if(port==null)return duration(ms)
        val shift=baseline?.let{dayShift(port.date(it),port.date(ms))}.orEmpty()
        return port.clock(ms,clock24)+shift
    }
    val latest get()=TimingColumn.entries.reversed().firstOrNull {it in values && it!=TimingColumn.SCHEDULED && it!=TimingColumn.ORIGINAL}
}

internal fun Flight.timetable(view:FlightGuidance=guidance(Long.MAX_VALUE)):List<TimingRow>{
    val out=view.departure.gateTime
    val off=view.departure.runway
    val on=view.arrival?.runway ?: Times()
    val inside=view.arrival?.gateTime ?: Times()
    val port=view.arrival?.airport
    fun row(label:String,group:String,a:Airport?,times:Times,minus:Times?=null):TimingRow{
        val values=TimingColumn.entries.mapNotNull{col->
            val ms=col.get(times) ?:return@mapNotNull null
            if(col==TimingColumn.ORIGINAL && ms==times.scheduled)return@mapNotNull null
            val value=if(minus==null) ms else {
                // Once a leg starts, an updated finish must use the actual
                // start even when an earlier start estimate remains on file.
                val forecast=col==TimingColumn.PREDICTED || col==TimingColumn.ESTIMATED
                val first=if(forecast && times.actual==null)minus.actual ?: col.get(minus)
                    else col.get(minus) ?: minus.actual?.takeIf{forecast}
                if(first==null)return@mapNotNull null
                (ms-first).takeIf{it>=0} ?:return@mapNotNull null
            }
            col to value
        }.toMap()
        return TimingRow(label,group,a,values,times.scheduled)
    }
    return listOf(
        row("Gate departure","Depart",from,out),
        row("Taxi","Depart",null,off,out),
        row("Takeoff","Depart",from,off),
        row("Landing","Arrive",port,on),
        row("Taxi","Arrive",null,inside,on),
        row("Gate arrival","Arrive",port,inside),
        row("Air time","Totals",null,on,off),
        row("Total time","Totals",null,inside,out),
    )
}

internal fun Inbound.asFlight(checked:Long=0):Flight {
    val line=number.substringBefore(' ',"")
    return Flight(id,line,number.substringAfter(' '),"Inbound flight",departure,arrival,
        equipment=equipment,cancelled=cancelled,divertedTo=divertedTo,checkedAt=checked)
}

internal fun Flight.ownHistory(records:List<Flight>,now:Long)=records.asSequence()
    .filter{it.id!=id && it.mine && !it.cancelled && it.inLog && it.isPast(now)}
    .filter{it.from.code==from.code && it.destination.code==destination.code}
    .distinctBy{it.itineraryKey()}.sortedByDescending{it.start}.toList()

// Largest remainder gives an integer chart totaling 100, with a stable display-order tie break.
internal fun apportionedPercentages(values:List<Int>):List<Int> {
    val total=values.sumOf{it.coerceAtLeast(0).toLong()}
    if(total==0L)return List(values.size){0}
    val unit=values.map{it.coerceAtLeast(0)*100L}
    val result=unit.map{(it/total).toInt()}.toMutableList()
    val remainder=100-result.sum()
    for(i in values.indices.sortedByDescending{unit[it]%total}.take(remainder))result[i]++
    return result
}

internal fun eventTime(time:Long,mask:String,zone:ZoneId=ZoneId.systemDefault()):String =
    Instant.ofEpochMilli(time).atZone(zone)
        .format(java.time.format.DateTimeFormatter.ofPattern(mask,Locale.US))
internal fun Flight.localFirstFlight(zone:ZoneId=ZoneId.systemDefault()):LocalDate? =
    born?.atStartOfDay(ZoneOffset.UTC)?.withZoneSameInstant(zone)?.toLocalDate()

internal fun Flight.justTookOff(t:Long):Boolean =
    dep.runway.actual?.let{t-it in 0L until 5*MINUTE}==true &&
        phase(t)==Phase.EN_ROUTE && pendingReport(t,Phase.EN_ROUTE)==null

internal fun Flight.departureHeadline(t:Long):String? {
    if(justTookOff(t))return "Took Off Just Now"
    val elapsed=t-(dep.runway.actual ?: return null)
    if(elapsed !in 5*MINUTE until 10*MINUTE ||
        phase(t)!=Phase.EN_ROUTE || pendingReport(t,Phase.EN_ROUTE)!=null)return null
    return "Took Off "+duration(elapsed/MINUTE*MINUTE)+" ago"
}

/** The airport-wide observation is independent of this flight's ETA.
 * Keep the reason, the average and the airport shortcut on one clock. */
private fun Stop.delayValid(at:Long):Boolean =
    (delayExpires==null || at<delayExpires) && (delayUpdated==null || delayUpdated<=at+MINUTE)

internal fun Stop.delayAt(at:Long):Int?=airportDelay?.takeIf{it>0 && delayValid(at)}
internal fun Stop.reasonAt(at:Long):String?=delayReason.takeIf{it.isNotBlank() && delayValid(at)}

internal enum class DelaySource { SAVED, REPORT, MONITORING }

internal fun Stop.savedDelay(at:Long)=delayExpires==null && delayUpdated?.let{at-it>12*MINUTE}==true
internal fun Stop.savedWeather(at:Long)=weatherUpdated?.let{at-it !in -5*MINUTE..3*HOUR}==true

internal fun DisplayState.delaySource(f:Flight,at:Long,stop:Stop=f.arr):DelaySource {
    if(!online || stale(f,at) || !connected && !settings.sample || stop.savedDelay(at))return DelaySource.SAVED
    return if(listening && connected && !settings.sample && issue==null &&
        f.recordId.isNotBlank() && library.cloud.flights.any{it.key==f.key && it.recordId==f.recordId})
        DelaySource.MONITORING else DelaySource.REPORT
}

internal fun Flight.arrivalDelayAt(t:Long):Int? {
    if(manual || phase(t)!=Phase.EN_ROUTE || pendingReport(t,Phase.EN_ROUTE)!=null)return null
    return arr.delayAt(t)?.takeIf{it>=15}
}

internal fun Flight.gateOutlook(t:Long,clock24:Boolean=false):String {
    pendingReport(t)?.let{return it.note(this,t,clock24)}
    val times=arr.gateTime.asOf(t)
    val official=times.delta
    val delta=times.liveDelta
    val prefix=if(official==null)"Gate arrival predicted " else "Arrives at gate "
    return when{
        times.best==null -> "Gate arrival time pending"
        delta==null -> (if(times.predictedOnly)
            "Gate arrival predicted at " else "Gate arrival at ")+destination.clock(times.best,clock24)
        delta==0 -> prefix+"on time"
        delta>0 -> prefix+duration(delta*MINUTE)+" late"
        else -> prefix+duration(-delta*MINUTE)+" early"
    }
}

internal fun Flight.inAirSummary(t:Long,clock24:Boolean=false,source:DelaySource=DelaySource.REPORT):String {
    val status=gateOutlook(t,clock24)
    val average=arrivalDelayAt(t)?:return status
    val delay=duration(average*MINUTE)
    val port=destination.code
    return when(source) {
        DelaySource.SAVED -> "$status. The last $port report showed arrivals averaging $delay late."
        DelaySource.REPORT -> "$status. $port arrivals are running $delay late."
        DelaySource.MONITORING -> "$status. $port arrivals are running $delay late. Watching for changes to $code."
    }
}
