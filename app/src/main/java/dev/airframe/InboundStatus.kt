package dev.airframe

/** The operating aircraft can change before the linked flight history does. */
internal fun Flight.conflictsWith(leg:Inbound):Boolean {
    val tail=registration(equipment.tail)
    val other=registration(leg.equipment.tail)
    return tail.isNotEmpty() && other.isNotEmpty() && tail!=other
}

internal data class InboundEvent(
    val gate:Times,val landed:Boolean,val flying:Boolean,val overdue:Boolean,val landingOverdue:Boolean
) {
    val reached get()=gate.actual!=null
    val delta get()=gate.delta?.takeUnless{overdue}
    val unconfirmed get()=overdue || landingOverdue
}

// Gate and runway events are independent. Use only confirmations the device
// clock has reached. Never describe a missed estimate as an actual arrival.
internal fun Inbound.event(at:Long):InboundEvent {
    val gate=arrival.gateTime.asOf(at)
    val runway=arrival.runway.asOf(at)
    val landed=runway.actual!=null || gate.actual!=null
    val off=departure.runway.actual?.let{it<=at}==true
    val overdue=gate.elapsedUnconfirmed(at)
    val missingLanding=!landed && runway.elapsedUnconfirmed(at)
    val arrivalKnown=gate.best!=null || runway.best!=null
    return InboundEvent(gate,landed,off && arrivalKnown && !landed && !overdue && !missingLanding,overdue,missingLanding)
}

/** The inbound list runs backwards from the leg delivering our aircraft.
 * Count remaining landings, ending at the first confirmed position. An
 * elapsed ETA alone is insufficient to drop a stop or claim an arrival. */
internal fun Flight.inboundStopsAway(at:Long,stage:Phase=phase(at)):Int? {
    if(manual || (stage!=Phase.SCHEDULED && stage!=Phase.BOARDING) || inbound.isEmpty())return null
    var expected=from.code
    var tail=registration(equipment.tail)
    var nextStart=dep.gateTime.scheduled ?: dep.runway.scheduled
    var stops=0
    val seen=mutableSetOf(id)
    for(leg in inbound){
        if(leg.cancelled || leg.divertedTo!=null)return null
        if(expected.isBlank() || leg.arrival.airport.code!=expected || leg.departure.airport.code.isBlank())return null
        if(leg.id.isNotBlank() && !seen.add(leg.id))return null
        val aircraft=registration(leg.equipment.tail)
        if(tail.isNotEmpty() && aircraft.isNotEmpty() && tail!=aircraft)return null
        if(tail.isEmpty())tail=aircraft
        val start=leg.departure.gateTime.scheduled ?: leg.departure.runway.scheduled
        if(start!=null && nextStart!=null && start>=nextStart)return null
        // A confirmed landing can anchor this chain only if the same
        // aircraft landed where the next flight departs.
        val event=leg.event(at)
        if(event.landed)break
        if(event.unconfirmed || event.gate.best==null && leg.arrival.runway.asOf(at).best==null)return null
        val departed=leg.departure.gateTime.asOf(at).actual!=null || event.flying
        stops++
        if(departed)break
        nextStart=start
        expected=leg.departure.airport.code
    }
    return stops.takeIf{it>0}
}

internal fun Int.stopsAwayLabel()=if(this==1)"1 stop away" else "$this stops away"

internal data class InboundRow(val clock:String,val status:String,val warning:Boolean)

internal fun Inbound.row(at:Long,clock24:Boolean):InboundRow {
    if(cancelled)return InboundRow("","Cancelled",true)
    if(divertedTo!=null)return InboundRow("To "+divertedTo.code,"Diverted",true)
    val event=event(at)
    val port=arrival.airport
    val gate=event.gate
    fun local(ms:Long):String {
        val date=if(port.date(ms)==port.date(at))"" else port.format(ms,"EEE ")
        return date+port.clock(ms,clock24)
    }
    val timing=when{
        gate.actual!=null->"Arrived "+local(gate.actual)
        event.overdue->if(event.landed)"Landed · Gate arrival pending" else "Arrival unconfirmed"
        event.landingOverdue->"Landing unconfirmed"
        gate.estimate!=null->"Est. "+local(gate.estimate)
        gate.prediction!=null->"Pred. "+local(gate.prediction)
        gate.scheduled!=null->"Sched. "+local(gate.scheduled)
        event.landed->"Landed · Gate arrival pending"
        else->"Arrival time pending"
    }
    val delta=event.delta?.takeUnless{event.unconfirmed}
    val delay=when{
        delta==null->""
        delta==0->"On time"
        delta>0->duration(delta*MINUTE)+" late"
        else->duration(-delta*MINUTE)+" early"
    }
    return InboundRow(timing,delay,event.unconfirmed || (delta?:0)>0)
}
