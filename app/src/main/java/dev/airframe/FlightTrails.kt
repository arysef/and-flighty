package dev.airframe

import kotlinx.serialization.Serializable

/** Restricted to the current account's saved commercial flights. Never include
 * nearby traffic, a temporary preview or a location supplied by the phone. */
@Serializable
internal data class RetainedTrail(val identity:TrackIdentity,val samples:List<PlaneFix>)

@Serializable
internal data class FlightTrails(val owner:String="",val rows:List<RetainedTrail> = emptyList()) {
    fun get(key:CommercialTrack,t:Long):Observations {
        val values=rows.firstOrNull{it.identity==key.identity}?.samples.orEmpty()
        return Observations(values.filter{t-it.time in -15_000L..DAY})
    }

    fun retained(library:Library,t:Long):FlightTrails {
        if(rows.isEmpty() || owner.isEmpty() || owner!=library.cloud.accountId)return FlightTrails()
        // Projected removals can still be withdrawn or rejected. Even if the
        // process dies, retain the last confirmed journey until sync resolves it.
        val valid=rows.mapNotNull{row->
            val saved=library.cloud.flights.singleOrNull{
                it.id==row.identity.flightId && it.user==owner
            } ?:return@mapNotNull null
            val flight=library.edits[saved.key]?.apply(saved)?:saved
            if(flight.archived || flight.sharedTraveler)return@mapNotNull null
            val key=CommercialTrack.forFlight(flight,library.cloud.carriers,t) ?:return@mapNotNull null
            if(key.identity!=row.identity)return@mapNotNull null
            val samples=row.samples.takeLast(1440).filter{t-it.time in -15_000L..DAY}
            if(samples.isEmpty())null else RetainedTrail(row.identity,samples)
        }.distinctBy{it.identity.flightId}.sortedByDescending{it.samples.last().time}.take(4)
        return if(valid.isEmpty())FlightTrails() else FlightTrails(owner,valid)
    }

    fun including(library:Library,key:CommercialTrack,history:Observations,t:Long):FlightTrails {
        val next=FlightTrails(library.cloud.accountId,listOf(RetainedTrail(key.identity,history.samples))).retained(library,t)
        if(next.rows.isEmpty())return retained(library,t)
        val prior=if(owner==next.owner)rows.filter{it.identity.flightId!=key.flightId} else emptyList()
        return next.copy(rows=prior+next.rows).retained(library,t)
    }
}
