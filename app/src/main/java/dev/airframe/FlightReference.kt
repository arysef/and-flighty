package dev.airframe

/** A preview from search or an airport board has no library owner. For a
 * saved trip the owner is part of the key. A missing subscription, including
 * a withdrawn share, must never fall back to an old copy of a personal trip. */
internal fun Flight.resolveIn(rows:List<Flight>):Flight? =
    if(user.isEmpty())this else rows.firstOrNull{it.key==key}

// An aircraft leg is a projection of its parent trip. Never look up a
// different passenger's ticket by flight ID or resurrect an old shared leg.
private fun List<Flight>.leg(parent:String,id:String,accountRead:Long):Flight? {
    val trip=firstOrNull{it.key==parent} ?:return null
    if(id.isBlank())return null
    val row=trip.inbound.singleOrNull{it.id==id} ?:return null
    return if(trip.conflictsWith(row))null else row.asFlight(trip.lastRead(accountRead))
}

internal fun Page.Detail.resolveIn(rows:List<Flight>,accountRead:Long=0):Flight? =
    if(inboundOf==null)original.resolveIn(rows) else rows.leg(inboundOf,original.id,accountRead)

internal fun Page.Field.resolveIn(rows:List<Flight>,accountRead:Long=0):Flight? {
    val key=tripKey?:return null
    return if(inboundOf==null)rows.firstOrNull{it.key==key}
        else rows.leg(inboundOf,key.removePrefix("|"),accountRead)
}

internal fun Library.priorLeg(parent:Flight,leg:Inbound):Page.Detail? {
    if(leg.id.isBlank() || parent.conflictsWith(leg))return null
    val original=if(parent.user.isEmpty())leg.asFlight(parent.checkedAt)
        else visible.leg(parent.key,leg.id,cloud.refreshedAt)?:return null
    val owned=existingTrip(original)
    return if(owned!=null)Page.Detail(owned)
        else Page.Detail(original,parent.key.takeIf{parent.user.isNotBlank()})
}

internal fun Navigation.previousFlight(parent:Flight,leg:Inbound) {
    val target=repo.ui.value.library.priorLeg(parent,leg)
    if(target==null)message("Aircraft assignment updated") else go(target)
}

internal fun Page.MapView.resolveIn(rows:List<Flight>,accountRead:Long=0):List<Flight> {
    if(inboundOf!=null) return listOfNotNull(flights.singleOrNull()?.let{rows.leg(inboundOf,it.id,accountRead)})
    if(flights.size==1)return listOfNotNull(flights.first().resolveIn(rows))
    val index=rows.associateBy{it.key}
    return flights.mapNotNull{if(it.user.isEmpty())it else index[it.key]}
}

internal data class FieldAssignment(val target:Page.Field,val note:String?=null,val interrupted:Boolean=false)

/** Resolve the exact original owner and direction each time the library
 * changes. Never carry the original gate across a diversion or cancellation. */
internal fun Page.Field.assignment(entry:Flight?,at:Long,previous:FieldAssignment?=null):FieldAssignment? {
    if(departing==null || tripKey==null || inboundOf==null && tripKey.startsWith("|"))return FieldAssignment(this)
    if(entry==null || entry.key!=tripKey)return null
    val view=entry.guidance(at)
    val stop=if(departing)view.departure else view.arrival
    val current=copy(port=stop?.airport?:port,terminal=stop?.terminal.orEmpty(),gate=stop?.gate.orEmpty())
    if(view.canceled)return FieldAssignment(current,"Flight cancelled",true)
    if(view.diverted)return FieldAssignment(current,view.detail,true)
    // Compare to the last assignment actually shown on this map. A change
    // back to the original gate is as important as the first reassignment.
    val shown=previous?.takeIf{it.target.tripKey==tripKey && it.target.departing==departing}
    if(shown!=null && !shown.interrupted && shown.target==current)return shown
    val last=shown?.target ?: this
    val change=when{
        current.port.code!=last.port.code -> "Airport changed to "+current.port.code
        current.gate!=last.gate && current.gate.isEmpty() -> "Gate assignment removed"
        current.gate!=last.gate && last.gate.isEmpty() -> "Gate "+current.gate+" assigned"
        current.gate!=last.gate -> "Gate changed from "+last.gate+" to "+current.gate
        current.terminal!=last.terminal && current.terminal.isBlank() -> "Terminal assignment removed"
        current.terminal!=last.terminal -> "Terminal changed to "+current.terminal
        else -> null
    }
    return FieldAssignment(current,change)
}
