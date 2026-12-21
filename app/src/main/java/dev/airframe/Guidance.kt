package dev.airframe

/**
 * Project the scheduled record into what can be said about this trip now.
 * A diversion changes the airport, but the upstream arrival fields don't
 * identify which airport a gate, estimate, or weather report belongs to.
 * Keep them in the original record for reconciliation and history. Only
 * reported actuals can describe an arrival at the diversion airport.
 */
internal class FlightGuidance(private val trip:Flight,val phase:Phase,at:Long) {
    val diverted get()=phase==Phase.DIVERTED
    val canceled get()=phase==Phase.CANCELLED
    val disrupted get()=canceled || diverted
    val before get()=phase==Phase.SCHEDULED || phase==Phase.BOARDING
    val departure=when {
        canceled -> Stop(trip.from,Times(scheduled=trip.dep.gateTime.scheduled))
        diverted -> Stop(trip.from,trip.dep.gateTime.copy(estimate=null,prediction=null),trip.dep.runway)
        else -> trip.dep.asOf(at)
    }
    val arrival=when {
        canceled -> Stop(trip.to,Times(scheduled=trip.arr.gateTime.scheduled))
        diverted -> trip.divertedTo?.takeIf{it.code!=trip.to.code}?.let {
            Stop(it, Times(actual=trip.arr.gateTime.actual?.takeIf{ms->ms<=at}),
                Times(actual=trip.arr.runway.actual?.takeIf{ms->ms<=at}))
        }
        else -> trip.arr.asOf(at)
    }
    val code get()=arrival?.airport?.code ?: "—"
    val city get()=arrival?.airport?.city?.ifBlank{code} ?: "Awaiting airport"
    val belt get()=if(disrupted)"" else trip.belt
    val start get()=departure.gateTime.best ?: departure.runway.best ?: trip.originalStart
    val end get()=arrival?.gateTime?.best ?: if(disrupted)null else arrival?.runway?.best
    val original get()="Originally scheduled for "+trip.to.code
    val detail get()=when{
        diverted && arrival==null -> "Diversion airport pending"
        diverted -> "Diverted to "+code
        else -> phase.label
    }
    fun clock(clock24:Boolean):String {
        val t=end ?:return "—"
        val port=arrival?.airport ?:return "—"
        return port.clock(t,clock24)+dayShift(trip.from.date(start),port.date(t))
    }
}
internal fun Flight.guidance(at:Long)=FlightGuidance(this,phase(at),at)

/** The compact status is used by progress notifications on all API levels. */
internal fun Flight.trackingSummary(at:Long,clock24:Boolean):String {
    val guidance=guidance(at)
    if(guidance.diverted)return guidance.detail+"  ·  "+guidance.original
    if(guidance.canceled || guidance.phase==Phase.UNCONFIRMED)return status(at)
    pendingReport(at,guidance.phase)?.let{return it.title+"  ·  "+it.note(this,at,clock24)}
    val departed=guidance.phase.flying || guidance.phase==Phase.ARRIVED
    val stop=if(departed)guidance.arrival ?:return status(at) else guidance.departure
    val time=(stop.gateTime.best ?: stop.runway.best)?.let{stop.airport.clock(it,clock24)}
    return listOfNotNull(status(at),time,stop.gate.takeIf{it.isNotBlank()}?.let{"Gate $it"})
        .joinToString("  ·  ")
}

internal val Flight.hasRoute get()=divertedTo!=null || updates.none{it.phase==Phase.DIVERTED} ||
    phase(Long.MAX_VALUE)!=Phase.DIVERTED
