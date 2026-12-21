package dev.airframe

/** Server event clocks sometimes lead the device clock. The source
 * record remains intact for the next tick and for reconciliation. */
internal fun Times.asOf(at:Long) =
    if(actual==null || actual<=at)this else copy(actual=null)

internal fun Stop.asOf(at:Long):Stop {
    val gate=gateTime.asOf(at)
    val strip=runway.asOf(at)
    return if(gate===gateTime && strip===runway)this else copy(gateTime=gate,runway=strip)
}

internal fun Times.elapsedUnconfirmed(at:Long):Boolean =
    actual==null && best?.let{it>0 && at-it>=MINUTE}==true

internal fun Times.timeKind(at:Long):String = when {
    actual!=null && actual<=at->"Actual"
    estimate!=null->if(elapsedUnconfirmed(at))"Last estimate" else "Estimated"
    prediction!=null->if(elapsedUnconfirmed(at))"Last prediction" else "Predicted"
    else -> "Scheduled"
}

/** A scheduled or estimated time going by doesn't prove that event happened.
 * Keep the last reported phase for tracking and reconciliation. The passenger
 * needs to know which update is missing, especially with intermittent Wi-Fi. */
internal enum class PendingReport(
    val title:String, val brief:String, val departure:Boolean,
) {
    DEPARTURE("Awaiting departure","Awaiting departure",true),
    TAKEOFF("Awaiting takeoff","Awaiting takeoff",true),
    LANDING("Awaiting landing","Awaiting landing",false),
    GATE("Awaiting gate arrival","Awaiting gate",false),
    ARRIVAL("Awaiting arrival update","Awaiting arrival",false),
    FINAL("Awaiting final status","Check status",false);

    fun note(f:Flight,at:Long,clock24:Boolean):String {
        val port=if(departure)f.from else f.to
        fun local(ms:Long):String {
            val date=if(port.date(ms)==port.date(at))"" else port.format(ms,"MMM d")+", "
            return date+port.clock(ms,clock24)+" "+port.format(ms,"z")
        }
        when(this) {
            GATE->f.arr.runway.actual?.takeIf{it<=at}?.let{return "Landed at "+local(it)}
            TAKEOFF->f.dep.gateTime.actual?.takeIf{it<=at}?.let{return "Left gate at "+local(it)}
            else->Unit
        }
        val primary=when(this){
            DEPARTURE->f.dep.gateTime
            TAKEOFF->f.dep.runway
            LANDING->f.arr.runway
            GATE,ARRIVAL,FINAL->f.arr.gateTime
        }.asOf(at)
        val fallback=when(this){
            DEPARTURE->f.dep.runway
            ARRIVAL,FINAL->f.arr.runway
            else->null
        }
        val info=if(primary.best!=null)primary else fallback?.asOf(at)
        val value=info?.best ?:return "Check with the airline"
        val kind=when{
            info.estimate!=null -> "Last estimate"
            info.prediction!=null -> "Last prediction"
            else -> "Scheduled"
        }
        val event=when {
            primary.best!=null -> ""
            departure -> " takeoff"
            else -> " landing"
        }
        return kind+event+" "+local(value)
    }
}

internal fun Flight.pendingReport(at:Long,stage:Phase=phase(at)):PendingReport? {
    if(manual || cancelled)return null
    fun expired(point:Long?)=point!=null && point>0 && at-point>=MINUTE
    val departure=dep.asOf(at)
    val arrival=arr.asOf(at)
    val start=departure.gateTime.best ?: departure.runway.best
    val end=arrival.gateTime.best ?: arrival.runway.best
    return when(stage){
        Phase.SCHEDULED,Phase.BOARDING->
            if(!dep.boardingUrgent && expired(start)) PendingReport.DEPARTURE else null
        Phase.TAXI_OUT->when{
            expired(end)->PendingReport.ARRIVAL
            expired(departure.runway.best)->PendingReport.TAKEOFF
            else->null
        }
        Phase.EN_ROUTE->when{
            expired(end)->PendingReport.ARRIVAL
            expired(arrival.runway.best)->PendingReport.LANDING
            else->null
        }
        Phase.TAXI_IN->if(expired(end))PendingReport.GATE else null
        Phase.UNCONFIRMED->if(waitingForFinal(at))PendingReport.FINAL else null
        Phase.ARRIVED,Phase.CANCELLED,Phase.DIVERTED->null
    }
}

/** Retain a saved service with no operational events for one hour after its
 * last ETA, so a dropped connection cannot remove it from the refresh list.
 * This does not switch to an arrival card, notify, or write to the account. */
internal fun Flight.waitingForFinal(at:Long):Boolean =
    !archived && !random && !manual && recordId.isNotEmpty() && end>start &&
        at-end in 1L until ARRIVAL_WINDOW && phase(at)==Phase.UNCONFIRMED


/** A real, recent observation is still useful when an ETA has elapsed.
 * Don't keep estimating a plane at 99% of a route indefinitely. */
internal fun Flight.mayEstimatePosition(at:Long):Boolean {
    val arrival=arr.asOf(at)
    val deadline=arrival.gateTime.best ?: arrival.runway.best ?: return false
    return at<(arrival.runway.best ?: deadline) && at<deadline
}

internal fun Flight.showAircraft(at:Long,observed:ObservedArc?):Boolean =
    phase(at)==Phase.EN_ROUTE && !isPast(at) &&
        (observed?.estimated==false || mayEstimatePosition(at))
