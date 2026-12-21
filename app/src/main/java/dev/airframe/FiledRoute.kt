package dev.airframe

import kotlin.math.ceil

/** Flight identity is deliberately narrower than a trip. The service only needs
 * the operating number and scheduled departure window. Airports are checked locally. */
internal data class PlanLeg(
    val query:RouteQuery, val origin:Point, val destination:Point, val revision:Long?,
)

private val iataPort=Regex("[A-Z]{3}")
private val publicNumber=Regex("[1-9][0-9]{0,3}[A-Z]?")

internal fun Flight.planLeg(carriers:List<Carrier>,at:Long):PlanLeg? {
    if(manual || random || archived || cancelled || divertedTo!=null || !hasRoute ||
        phase(at) !in listOf(Phase.SCHEDULED,Phase.BOARDING))return null
    val scheduled=dep.gateTime.scheduled ?: return null
    if(scheduled !in (at-12*HOUR)..(at+36*HOUR) || start<at || end<=start)return null
    if(!from.code.matches(iataPort) || !to.code.matches(iataPort) || from.code==to.code)return null
    val a=from.pos?:return null
    val b=to.pos?:return null
    if(!a.validFix() || !b.validFix() || distanceMiles(a,b)<25)return null
    val flight=Lookup.parse(operatingCode.ifBlank{code}) as? Lookup.Number?:return null
    val digits=flight.digits.trimStart('0')
    if(!digits.matches(publicNumber))return null
    val prefix=carriers.asSequence().filter{it.code==flight.carrier || it.icao==flight.carrier}
        .map{it.icao}.filter{it.matches(iataPort)}.distinct().singleOrNull() ?: return null
    return PlanLeg(RouteQuery(prefix+digits,from.code,to.code,scheduled),a,b,
        updates.asSequence().filter{it.kind=="plan"}.maxOfOrNull{it.at})
}

private fun Point.validFix()=lat in -90.0..90.0 && lon in -180.0..180.0

/** Reject incomplete paths as a unit. Never draw an arbitrary middle fragment
 * as the entire filed route or fill a missing fix with an invented turn. */
internal fun PlanLeg.path(fixes:List<Point>):List<Point>? {
    if(fixes.size !in 2..256 || fixes.any{!it.validFix()})return null
    val direct=distanceMiles(origin,destination)
    if(direct<25)return null
    val nodes=buildList {
        add(origin)
        for(p in fixes)if(last()!=p)add(p)
        if(last()!=destination)add(destination)
    }
    if(nodes.size<4 || nodes.distinct().size!=nodes.size)return null
    val legs=nodes.zipWithNext(::distanceMiles)
    val terminalLimit=(direct*.32).coerceIn(40.0,350.0)
    val length=legs.sum()
    if(legs.first()>terminalLimit || legs.last()>terminalLimit ||
        legs.any{it>maxOf(100.0,direct*.68)} || length>direct*1.5+40 || length==0)return null
    // Subdivide each leg separately. Every turn remains a vertex at any zoom,
    // and greatCircle follows the short direction across the date line.
    return buildList {
        add(origin)
        for(i in legs.indices) {
            val steps=ceil(84.0*legs[i]/length).toInt().coerceAtLeast(1)
            for(j in 1..steps)add(greatCircle(nodes[i],nodes[i+1],j.toDouble()/steps))
        }
    }
}
