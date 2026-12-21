package dev.airframe

/**
 * Operational completion, the last hour at the airport and moving into history
 * are separate events. The clock can move the card. It never writes an archive
 * command. Only an explicit action may change the user's subscription.
 */
internal const val ARRIVAL_WINDOW = HOUR

/** No countdown from touchdown, an estimate or a scheduled arrival. An
 * aircraft may still be taxiing or waiting for a stand after any of them. */
internal fun Flight.atGateRecently(at:Long):Boolean {
    val parked = arr.gateTime.actual ?: return false
    if (archived || manual || cancelled || parked > at || at - parked !in 0 until ARRIVAL_WINDOW)
        return false
    return when (phase(at)) {
        Phase.ARRIVED -> true
        Phase.DIVERTED -> divertedTo != null
        else -> false
    }
}

internal fun Flight.onTripList(at:Long):Boolean =
    !archived && (!isPast(at) || atGateRecently(at) || waitingForFinal(at))

internal fun Flight.inHistory(at:Long):Boolean =
    inLog && isPast(at) && !atGateRecently(at) && !waitingForFinal(at)

/** Local arrivals can be put away early too. Keep the older local "hide
 * from log" choice intact for entries deliberately hidden elsewhere. */
internal fun Library.archiveLocally(f:Flight,at:Long):Library =
    edit(f) { it.copy(archived = !f.archived, archivedFromArrivals = f.atGateRecently(at)) }
