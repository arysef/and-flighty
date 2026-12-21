package dev.airframe

/** The two shortcuts on Add Flight. Rebooking a cancelled trip can still
 * be useful. A flight that has left the gate is no longer a next departure. */
internal data class SearchShortcuts(val alternate:Flight?,val returning:Flight?)

internal fun List<Flight>.shortcutsAt(at:Long):SearchShortcuts {
    var next:Flight?=null
    var active:Flight?=null
    var inbound:Flight?=null
    for(f in this){
        if(!f.mine || f.archived || f.random || f.dateOnly || !f.hasRoute ||
            f.from.code==f.to.code || f.start<=0L)continue
        val phase=f.phase(at)
        val gone=(f.dep.gateTime.actual?:Long.MAX_VALUE)<=at || (f.dep.runway.actual?:Long.MAX_VALUE)<=at
        if(!gone && when(phase){
            Phase.SCHEDULED,Phase.BOARDING -> f.stillExpected(true,at)
            Phase.CANCELLED -> f.end>=at
            else -> false
        }){
            if(next==null || f.start<next.start)next=f
            if(phase!=Phase.CANCELLED && (active==null || f.start<active.start))active=f
        }
        if((phase.flying || f.atGateRecently(at)) && (inbound==null || f.start>inbound.start))inbound=f
    }
    return SearchShortcuts(next,active?:inbound)
}

/** Codeshare records keep distinct server IDs. Suppress all listings of the
 * selected service only while looking for a different flight. */
internal fun List<Flight>.otherDepartures(exclude:Flight?):List<Flight> =
    if(exclude==null)this else filterNot{it.sameService(exclude)}
