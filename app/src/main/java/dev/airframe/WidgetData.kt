package dev.airframe

import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.math.roundToInt

internal enum class WidgetKind(val title:String,val route:String){
    NEXT("Next Flight","next"),MEMORY("Travel Memories","memory"),PASS("Flight Progress","progress"),
}

internal const val OPEN_PASSPORT="airframe_widget_passport"
internal const val OPEN_HOME="airframe_widget_home"

internal data class TripTile(
    val key:String,val header:String,val badge:String,
    val from:String,val to:String,val departure:String,val arrival:String,
    val primary:String,val secondary:String,val bottom:String,val progress:Float?=null,
    val alert:Boolean=false,val warning:Boolean=false,val plane:String="",
    val route:Pair<Point,Point>?=null,
){
    val description get()=listOf(header,badge,from,departure,to,arrival,primary,secondary,bottom)
        .filter{it.isNotEmpty()}.joinToString(", ")
}

private fun Flight.widgetRoute()=from.pos?.let{a->destination.pos?.let{b->a to b}}
private fun memoryTile(s:DisplayState,t:Long):TripTile{
    val rows=s.library.visible
    val past=rows.filter{it.mine && !it.cancelled && it.inHistory(t) && it.phase(t)!=Phase.CANCELLED}
        .sortedBy{it.originalStart}
    val today=Instant.ofEpochMilli(t).atZone(ZoneId.systemDefault()).toLocalDate()
    val matches=past.filter{it.travelDate.monthValue==today.monthValue &&
        it.travelDate.dayOfMonth==today.dayOfMonth && it.travelDate.year!=today.year}
    val choices=matches.ifEmpty{past}
    if(choices.isEmpty())return TripTile(OPEN_PASSPORT,"Passport","","","","","","Your travel history",
        "See your first trip here","Open Passport")
    val pick=choices[Math.floorMod(today.toEpochDay(),choices.size.toLong()).toInt()]
    val stats=summarize(rows,t)
    val label=when{
        s.settings.sample->"Sample memory"
        matches.isEmpty()->"Travel memory"
        else->"On this day"
    }
    val distance=distanceText(stats.kilometers.toDouble(),s.settings.kilometers)
    val tripCount="${stats.flights} "+if(stats.flights==1)"flight" else "flights"
    return TripTile(OPEN_PASSPORT,label,pick.from.format(pick.originalStart,"MMM d, yyyy"),
        pick.from.code,pick.destination.code,pick.from.city,pick.destination.city,tripCount,distance,
        "${stats.countries.size} "+if(stats.countries.size==1)"country" else "countries",
        plane=pick.carrier,route=pick.widgetRoute())
}

private fun timeBadge(f:Flight,t:Long):String {
    val phase=f.phase(t)
    val delta=f.start-t
    return when {
        f.cancelled||phase==Phase.CANCELLED->"Canceled"
        phase==Phase.ARRIVED->"Arrived"
        f.pendingReport(t,phase)!=null->"Check status"
        phase==Phase.EN_ROUTE->"In the air"
        phase==Phase.DIVERTED->"Diverted"
        (phase==Phase.BOARDING || phase==Phase.SCHEDULED) && f.dep.boarding.isNotBlank()->f.dep.boarding
        phase==Phase.BOARDING->"Boarding"
        phase.flying->phase.label
        delta<=0->"Check status"
        delta<=6*HOUR->f.status(t)
        else->{
            val days=ChronoUnit.DAYS.between(f.from.date(t),f.travelDate)
            when{
                days==1L->"Tomorrow"
                days<1L->"Today"
                days<365->"$days days"
                else->f.from.format(f.originalStart,"MMM d, yyyy")
            }
        }
    }
}

internal fun nextForWidget(rows:List<Flight>,now:Long,friends:Boolean):Flight? {
    val candidates=rows.asSequence().filter{!it.random && !it.dateOnly && (it.mine || friends) && it.onTripList(now) &&
        (it.end+6*HOUR>now || it.start>now)}
    // Keep the cancellation visible unless there's a replacement trip in the same
    // departure window. A canceled original should never hide its boarding gate.
    val trips=candidates.toList()
    return trips.minWithOrNull(compareBy<Flight>{
        val phase=it.phase(now)
        val replaced=phase==Phase.CANCELLED && trips.any{other->
            other.mine==it.mine && other.user==it.user && it.from.code==other.from.code &&
                other.phase(now) in setOf(Phase.SCHEDULED,Phase.BOARDING) &&
                kotlin.math.abs(other.start-it.start)<=DAY
        }
        when {
            replaced->5
            it.mine && phase.flying->0
            it.mine && !it.isPast(now) && it.start-now<6*HOUR->1
            phase.flying->2
            it.isPast(now)->3
            else->4
        }
    }.thenBy{it.start}.thenByDescending{it.mine})
}

internal fun widgetData(s:DisplayState,kind:WidgetKind,locked:Boolean,t:Long):TripTile {
    if(!s.ready || s.failure)return TripTile(OPEN_HOME,"Airframe","","","","","","Open Airframe","Unlock to refresh","")
    if(kind==WidgetKind.MEMORY)return memoryTile(s,t)
    val prefs=s.settings
    val include=if(locked || kind==WidgetKind.PASS)prefs.widgetLockFriends else prefs.widgetHomeFriends
    val f=nextForWidget(s.library.visible,t,include)?:return TripTile(OPEN_HOME,
        if(prefs.sample)"Sample trips" else "Airframe","","","","","","No upcoming flights","Add a flight","My Flights")
    val view=f.guidance(t)
    val phase=view.phase
    val destination=phase.flying || phase==Phase.ARRIVED || phase==Phase.UNCONFIRMED
    val stop=if(destination)view.arrival ?: view.departure else view.departure
    val stale=s.stale(f,t)
    val waiting=f.pendingReport(t,phase)
    val badge=when{
        s.connected && !s.online->"Offline"
        stale->"Last known"
        else->timeBadge(f,t)
    }
    val personal=!view.disrupted && kind==WidgetKind.PASS && f.mine && !f.sharedTraveler && prefs.widgetTicket
    val flightInfo=buildList {
        if(stop.gate.isNotBlank())add("Gate "+stop.gate)
        if(stop.terminal.isNotBlank())add(if(stop.terminal.length<=4)"T "+stop.terminal else stop.terminal)
        if(destination && f.belt.isNotBlank())add("Belt "+f.belt)
    }.joinToString("  ·  ")
    val temp=if(stop.temperatureC!=null && (stop.weatherUpdated==null || t-stop.weatherUpdated in 0..3*HOUR)){
        if(prefs.kilometers)"${stop.temperatureC}°C" else "${(stop.temperatureC*1.8+32).roundToInt()}°F"
    }else ""
    val day=f.from.format(f.originalStart,"EEE, MMM d")
    val extra=if(personal)listOfNotNull(f.ticket.seat.takeIf{it.isNotEmpty()}?.let{"Seat $it"},
        f.ticket.booking.takeIf{it.isNotEmpty()}).joinToString("  ·  ") else ""
    val airline=if(prefs.sample)f.code+" · Sample" else if(!f.mine)f.code+" · "+f.owner.ifBlank{"Friend"} else f.code
    val age=if(stale && s.checked(f)>0)f.from.format(s.checked(f),"MMM d · HH:mm z") else ""
    val info=when{
        f.cancelled || phase==Phase.CANCELLED->"Canceled"
        phase==Phase.DIVERTED->view.detail
        flightInfo.isNotEmpty()->flightInfo
        stale->"Saved $age"
        else->day
    }
    val extraInfo=extra.ifEmpty { if(info==day)temp else day }
    val bottom=when {
        view.diverted->view.original
        view.canceled->day
        stale && age.isNotEmpty()->"Updated $age"
        extra.isNotEmpty()->day
        info!=day && temp.isNotBlank()->temp
        else->duration(f.end-f.start)
    }
    return TripTile(f.key,airline,badge,f.from.code,view.code,
        f.from.clock(view.start,prefs.clock24),view.clock(prefs.clock24),info,extraInfo,bottom,
        if(phase.flying && waiting==null || phase==Phase.ARRIVED)f.progress(t) else null,
        alert=f.cancelled || phase==Phase.CANCELLED || phase==Phase.DIVERTED,
        warning=waiting!=null || (stop.gateTime.delta?:0)>0 || stale || view.before && f.dep.boardingUrgent,plane=f.carrier,route=if(view.arrival!=null) f.widgetRoute() else null)
}
