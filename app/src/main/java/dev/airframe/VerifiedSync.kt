package dev.airframe

/**
 * A successful response can end at an earlier page or lose a family of records.
 * Re-read a suspicious loss before letting it settle a pending change. Two normal
 * reads may legitimately agree on a deletion performed on another device.
 *
 * The second request is always an empty full-sync read. No POST carrying a change
 * can be repeated here. Compare personal fields only, so a moving aircraft, a new
 * gate or a corrected schedule cannot invalidate an otherwise complete response.
 */
internal fun FlightService.verifiedSync(
    auth: String,
    owner: String,
    previous: Snapshot? = null,
    sent: FlightEdit? = null,
    routeRead: RouteRead? = null,
): Snapshot {
    fun read(): Snapshot {
        val fresh = sync(auth, owner, routeRead)
        if (fresh.skipped != 0) throw AccessProblem(AccessProblem.Reason.PARTIAL)
        return fresh
    }
    val first = read()
    if (previous == null || previous.accountId.isBlank()) return first
    if (previous.accountId != first.accountId) throw AccessProblem(AccessProblem.Reason.IDENTITY)
    val missing = previous.losses(first, sent)
    if (missing.isEmpty()) return first
    val second = read()
    val check = previous.losses(second, sent)
    // A directory is not user data. Neither removing all flights nor ending a
    // subscription should erase an entire catalog from a previously full response.
    if ("catalog" in check || !missing.containsAll(check))
        throw AccessProblem(AccessProblem.Reason.PARTIAL)
    return second
}

private fun Snapshot.losses(after: Snapshot, sent: FlightEdit?): Set<String> = buildSet {
    if (hasAirportCatalog && !after.hasAirportCatalog ||
        hasAirlineCatalog && !after.hasAirlineCatalog) add("catalog")
    val rows = after.flights.associateBy { it.key }
    val shared = after.friends.filter { it.accessible }.mapTo(hashSetOf()) { it.id }
    for (old in flights) {
        val next = rows[old.key]
        if (old.user != accountId) {
            // A withdrawn friendship is authoritative. Never splice old shared
            // data back into a new snapshot after its permission disappears.
            if (old.user in shared && next == null) add("shared:" + old.key)
            continue
        }
        val expected = sent?.takeIf { it.account == accountId && it.id == old.id }?.kind
        if (next == null) {
            if (expected != ChangeKind.REMOVE) add("flight:" + old.id)
            continue
        }
        if (expected != ChangeKind.TICKET) {
            val before = old.ticket
            val ticket = next.ticket
            if (before != ticket && (
                    before.booking.isNotBlank() && ticket.booking.isBlank() ||
                    before.note.isNotBlank() && ticket.note.isBlank() ||
                    before.seat.isNotBlank() && ticket.seat.isBlank() ||
                    before.reason != null && ticket.reason == null ||
                    before.cabin.isNotBlank() && ticket.cabin.isBlank() ||
                    before.seatPosition != null && ticket.seatPosition == null
                )) add("ticket:" + old.id)
        }
        if (expected != ChangeKind.LEAVE && old.leavePlan != null && next.leavePlan == null)
            add("leave:" + old.id)
    }
}
