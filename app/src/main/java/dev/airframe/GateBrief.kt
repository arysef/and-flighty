package dev.airframe

/** Ground truth and predictions are deliberately separate even in a short spoken answer. */
internal data class GateBrief(
    val stop:Stop,val departure:Boolean,val phase:Phase,val name:String,val value:String,
    val terminal:String,val time:Long?,val timeKind:String,val summary:String,val belt:String,
) {
    val assigned get()=name=="Gate" && value.isNotBlank()
    val possible get()=name.startsWith("Predicted") || name.startsWith("Likely")
    val direction get()=if(departure)"Departure" else "Arrival"
    fun speech(flight:Flight,warning:String?=null,day:DayOfBrief?=null):String = buildList {
        warning?.takeIf{it.isNotEmpty()}?.let(::add)
        val dest=flight.to
        add("Flight "+flight.code+" from "+flight.from.city+(if(phase==Phase.DIVERTED)" originally bound for " else " to ")+dest.city)
        val status=summary.replace(Regex("""(\d+)([hm])\b""")) {
            val n=it.groupValues[1]
            val unit=if(it.groupValues[2]=="h")"hour" else "minute"
            "$n $unit"+if(n=="1")"" else "s"
        }
        add(status)
        if(phase in setOf(Phase.CANCELLED,Phase.DIVERTED,Phase.UNCONFIRMED))return@buildList
        if(time!=null) {
            val local=stop.airport.format(time,"EEEE, MMMM d 'at' h:mm a")
            if(timeKind.startsWith("Last "))add("$timeKind for ${direction.lowercase()} was $local local time")
            else add("$timeKind ${direction.lowercase()}, $local local time")
        }
        if(terminal.isNotBlank())add(terminal)
        if(assigned)add("$direction gate $value")
        else if(possible)add("$name $value, not confirmed") else add("No gate assigned")
        if(belt.isNotBlank())add("Baggage claim $belt")
        day?.leave?.let{add("Leave for the airport, $it")}
        day?.summary?.let{add(it.title+". "+it.detail.replace(" · ",", "))}
        day?.airports?.forEach{port->
            val code=port.stop.airport.code
            if(!port.saved)port.forecast?.let{add("$code weather, $it")}
            if(!port.saved && port.warnings.isNotEmpty())add("Check weather alerts for $code")
            if(!port.stop.savedDelay(day.at))port.delay?.let{add("$code, $it")}
        }
        // Do not read free-form NOTAMs as instructions. Give the traveler
        // a short cue, preserving the distinction between now and later.
        if(day!=null && day.notices.isNotEmpty()){
            val airports=day.notices.map{it.airport}.filter{it.isNotBlank()}.distinct()
            val where=if(airports.isEmpty())"" else " for "+airports.joinToString(" and ")
            val kind=when{
                day.notices.all{it.starts!=null && it.starts>day.at} -> "scheduled"
                day.notices.all{it.starts==null && it.ends==null} -> "saved"
                else -> "flight"
            }
            add("Check $kind notices$where in flight details")
        }
    }.joinToString(". ",postfix=".")
}

internal fun Flight.brief(now:Long):GateBrief {
    val view=guidance(now)
    val status=view.phase
    val departs=status==Phase.SCHEDULED || status==Phase.BOARDING || status==Phase.CANCELLED
    val stop=if(departs)view.departure else view.arrival ?: Stop(to,Times())
    val unusable=status in setOf(Phase.DIVERTED,Phase.UNCONFIRMED,Phase.CANCELLED) || dateOnly
    val (name,value)=when {
        status==Phase.CANCELLED -> "Flight" to "Cancelled"
        status==Phase.DIVERTED && view.arrival==null -> "Diversion airport" to "Pending"
        status==Phase.DIVERTED -> "Diverted to" to view.code
        unusable -> "Gate" to ""
        stop.gate.isNotBlank()->"Gate" to stop.gate
        stop.predictedGate.isNotBlank()->"Predicted gate" to stop.predictedGate
        stop.gateRange.isNotBlank()->"Likely gates" to stop.gateRange
        stop.concourse.isNotBlank()->"Likely concourse" to stop.concourse
        else -> "Gate" to ""
    }
    val terminal=if(unusable)"" else stop.terminalLabel
    val kind=stop.gateTime.timeKind(now)
    return GateBrief(stop,departs,status,name,value,terminal,
        if(unusable)null else stop.gateTime.best,kind,if(view.diverted)view.detail else status(now),if(unusable || departs)"" else belt)
}

/** The last leg can end at another airport after a diversion or an aircraft swap. */
internal fun Flight.incomingAtOrigin():Inbound? =
    inbound.firstOrNull()?.takeIf { it.divertedTo==null && it.arrival.airport.code==from.code && !conflictsWith(it) }

internal data class InboundSummary(val title:String,val detail:String,val attention:Boolean)

internal fun Inbound.summaryAtOrigin(now:Long,clock24:Boolean):InboundSummary {
    val port=arrival.airport
    val event=event(now)
    val gate=event.gate
    val point=gate.best
    val reached=event.reached
    val origin=departure.airport.code
    val title=when{
        cancelled -> "Inbound flight cancelled"
        reached -> "Aircraft at ${port.code}"
        event.landed -> "Aircraft landed at ${port.code}"
        event.unconfirmed -> "Inbound status pending"
        event.flying -> "Flying in from $origin"
        else -> "Inbound from $origin"
    }
    if(cancelled)return InboundSummary(title,"$number · Check for an aircraft change",true)
    val overdue=event.unconfirmed
    val kind=when{
        reached -> "Arrived"
        event.overdue && event.landed -> "Gate arrival pending"
        event.overdue -> "Arrival unconfirmed"
        event.landingOverdue -> "Landing unconfirmed"
        point==null -> "No arrival time"
        gate.estimate!=null -> "Estimated"
        gate.prediction!=null -> "Predicted"
        else -> "Scheduled"
    }
    val time=point?.takeUnless{overdue}?.let{
        (if(port.date(it)==port.date(now))"" else port.format(it,"EEE ")) + port.clock(it,clock24)
    }
    val late=gate.delta?.takeIf{!overdue && it>0 && time!=null}?.let{duration(it*MINUTE)+" late"}
    val detail=listOfNotNull(number.takeIf{it.isNotBlank()},kind+if(time==null)"" else " $time",late)
    return InboundSummary(title,detail.joinToString(" · "),overdue || late!=null)
}

internal data class PortBrief(val stop:Stop,val forecast:String?,val saved:Boolean,val delay:String?,val warnings:List<String>) {
    val title get()=stop.airport.code+when{
        forecast==null && warnings.isEmpty()->" delays"
        saved->" · Saved weather"
        else->" weather"
    }
}

internal fun Stop.conditionsForBrief(t:Long,metric:Boolean):PortBrief? {
    val average=listOfNotNull(delayAt(t)?.let{"Delays average "+duration(it*MINUTE)},reasonAt(t))
        .takeIf{it.isNotEmpty()}?.joinToString(" · ")?.let{if(savedDelay(t))"Last report · "+it else it}
    val forecast=if(temperatureC!=null || weather.isNotBlank())weatherDescription(metric) else null
    val notices=warnings.filter{it.isNotBlank()}.distinct()
    if(forecast==null && notices.isEmpty() && average==null)return null
    val old=savedWeather(t)
    return PortBrief(this,forecast,old,average,notices)
}

internal data class DayOfBrief(
    val incoming:Inbound?,val summary:InboundSummary?,val leave:String?,val airports:List<PortBrief>,
    val notices:List<FlightNotice>, val at:Long,
)

internal fun Flight.dayOf(t:Long,metric:Boolean,clock24:Boolean):DayOfBrief? {
    if(manual || archived || dateOnly || random)return null
    val phase=phase(t)
    val before=phase==Phase.SCHEDULED || phase==Phase.BOARDING
    if(!phase.flying && !before || before && minOf(start,originalStart)-t>DAY)return null
    val incoming=if(before)incomingAtOrigin() else null
    val plan=if(before && mine && !sharedTraveler)leaveAt?.takeIf{it<=start}?.let {
        val prefix=if(it<t)"Planned " else ""
        val date=if(from.date(it)==from.date(t))"" else from.format(it,"EEE, MMM d · ")
        prefix+date+from.clock(it,clock24)+from.format(it," z")
    } else null
    val airports=(if(before)listOf(dep,arr) else listOf(arr)).mapNotNull{it.conditionsForBrief(t,metric)}
    val notices=currentNotices(t).filter{before || it.airport!=from.code || it.airport==to.code}
    return DayOfBrief(incoming,incoming?.summaryAtOrigin(t,clock24),plan,airports,notices,t)
        .takeIf{incoming!=null || plan!=null || airports.isNotEmpty() || notices.isNotEmpty()}
}
