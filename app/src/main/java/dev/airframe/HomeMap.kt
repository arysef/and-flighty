package dev.airframe

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

// A neutral Pacific view for an empty travel day. It needs no device
// location and should never imply that the previous route is still active.
internal val quietGlobe=Point(15.0,-98.0)

/** Only inputs to the preview drawing. Separate from flight actions and
 * the expanded map, which always resolve their full records at tap time. */
internal data class MapLeg(val ownerKey:String,val from:Airport,val to:Airport,val distance:Int,
    val hasRoute:Boolean,val fraction:Float?)
internal fun Flight.mapLeg(at:Long):MapLeg {
    val step=phase(at)
    return MapLeg(key,from,destination,miles,hasRoute,
        if(step==Phase.EN_ROUTE && mayEstimatePosition(at))progress(at) else null)
}

internal class HomeRoutes(val rows:List<Flight>,val reference:Flight?,val time:Long)

@Composable
internal fun rememberHomeRoutes(rows:List<Flight>,reference:Flight?,at:Long):HomeRoutes {
    // Use a consistent flight and clock for a given picture. A minute tick
    // updates the sun. Observations and map preferences update independently.
    val legs=rows.map { it.mapLeg(at) }
    return remember(legs,reference?.mapLeg(at),at/MINUTE){HomeRoutes(rows,reference,at)}
}
