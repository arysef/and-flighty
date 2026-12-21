package dev.airframe

/** Select at most one eligible trip for a small read after an interrupted full download. */
internal fun DisplayState.recoveryCandidate(at:Long):Flight? {
    if(!connected || !online || settings.sample)return null
    val account=library.cloud
    val hidden=library.pendingChanges.mapTo(hashSetOf()){it.edit.id}
    return account.flights.asSequence()
        .filter{it.mine && !it.sharedTraveler && it.user==account.accountId && it.recordId.isNotBlank() &&
            !it.archived && !it.random && !it.manual && it.id !in hidden && it.onTripList(at) &&
            it.phase(at)!=Phase.CANCELLED && minOf(it.start,it.originalStart)-at<=6*HOUR &&
            at-it.end<6*HOUR }
        .minWithOrNull(compareBy<Flight>{it.key!=monitoring}.thenBy{!it.phase(at).flying}.thenBy{it.start})
}

internal fun Flight.lastRead(accountRead:Long):Long {
    if(manual)return 0
    if(recordId.isBlank() || user.isEmpty() || user=="saved")return checkedAt
    return maxOf(accountRead,checkedAt)
}

internal fun DisplayState.checked(f:Flight):Long =
    if(!connected || settings.sample)0 else f.lastRead(library.cloud.refreshedAt)

internal fun DisplayState.stale(f:Flight,at:Long):Boolean {
    if(!connected || settings.sample || f.manual)return false
    if(!online)return true
    val stamp=checked(f)
    return stamp<=0 || at-stamp !in -MINUTE..12*MINUTE ||
        issue!=null && f.checkedAt<=library.cloud.refreshedAt
}

internal fun DisplayState.timingNote(f:Flight,at:Long):String? {
    if(!connected || settings.sample || f.manual || !f.onTripList(at) || f.phase(at)==Phase.CANCELLED)return null
    if(!online)return if(f.atGateRecently(at))"Offline Mode · Last known arrival details" else "Offline Mode · Estimating all times"
    return when{
        stale(f,at)->"Last known times · Check airport displays"
        issue!=null && f.checkedAt>library.cloud.refreshedAt -> "Limited connection · Flight checked "+eventTime(f.checkedAt,
            if(settings.clock24)"HH:mm" else "h:mm a")
        else -> null
    }
}
