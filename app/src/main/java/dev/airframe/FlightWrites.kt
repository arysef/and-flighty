package dev.airframe

import com.google.protobuf.Timestamp
import dev.airframe.AccessProblem.Reason
import dev.airframe.wire.Wire.*
import kotlin.math.roundToInt
import kotlinx.serialization.Serializable

val cabins = listOf("Economy", "Premium economy", "Business", "First", "Crew", "Private")
val positions = listOf("Aisle", "Middle", "Window", "Jumpseat", "Pilot", "Captain")
val purposes = listOf("Leisure", "Business", "Crew")

@Serializable
enum class ChangeKind { ADD, FOLLOW, ARCHIVE, RESTORE, MINE, FOLLOWING, REMOVE, TICKET, MANUAL, LEAVE }

private fun stop(reason: Reason = Reason.CONFLICT): Nothing = throw AccessProblem(reason)

internal fun stamp(epoch: Long) =
    Timestamp.newBuilder().setSeconds(Math.floorDiv(epoch,1000L))
        .setNanos(Math.floorMod(epoch,1000L).toInt()*1_000_000).build()

internal fun Snapshot.own(id: String) =
    flights.singleOrNull { it.id == id && it.user == accountId }

private fun snapshotCheck(snapshot: Snapshot, owner: String) {
    if (owner.isBlank() || owner != snapshot.accountId) stop(Reason.IDENTITY)
    if (snapshot.skipped != 0) stop(Reason.PARTIAL)
}

/**
 * This is an intention, never a network retry job. The durable copy is encrypted along with the
 * cache. A previously attempted write may only be checked, never sent by a worker or on restart.
 */
@Serializable
data class FlightEdit(
    val account: String,
    val source: Flight,
    val kind: ChangeKind,
    val ticket: Ticket? = null,
    val plan: PlanMutation? = null,
    val calendarSource:CalendarSource? = null,
    val calendarDeletion:CalendarReceipt? = null,
) {
    val id get() = source.id
    val adding get() = kind == ChangeKind.ADD || kind == ChangeKind.FOLLOW || kind == ChangeKind.MANUAL
    val caption get() = when(kind) {
        ChangeKind.ADD -> "Add flight"
        ChangeKind.FOLLOW -> "Follow flight"
        ChangeKind.ARCHIVE -> "Archive"
        ChangeKind.RESTORE -> "Unarchive"
        ChangeKind.MINE -> "Move to My Flights"
        ChangeKind.FOLLOWING -> "Move to Friends"
        ChangeKind.REMOVE -> "Remove flight"
        ChangeKind.TICKET -> "Edit ticket"
        ChangeKind.MANUAL -> "Add manual flight"
        ChangeKind.LEAVE -> if(plan?.options==null)"Remove departure plan" else "Plan when to leave"
    }
    private fun aligned(row: Flight) =
        row.id == source.id && row.from.code == source.from.code && row.to.code == source.to.code &&
            row.manual == source.manual && row.travelDate == source.travelDate

    /** Returns false for a satisfied idempotent edit. A conflicting edit is never overwritten. */
    internal fun needsWrite(s: Snapshot): Boolean {
        snapshotCheck(s, account)
        if(calendarSource!=null && kind!=ChangeKind.ADD &&
            !(kind==ChangeKind.TICKET && calendarSource.crew && source.mine &&
                source.ticket==Ticket() && ticket==Ticket(reason=CREW_REASON)))stop(Reason.UNSUPPORTED)
        if(calendarDeletion!=null && (kind!=ChangeKind.REMOVE || !calendarDeletion.canRemove(source,account)))stop()
        if (!id.matches(Regex("[0-9a-fA-F]{8}-(?:[0-9a-fA-F]{4}-){3}[0-9a-fA-F]{12}")))
            stop(Reason.UNSUPPORTED)
        if (!adding && (source.user != account || source.recordId.isBlank())) stop(Reason.NOT_OWNED)
        if (adding && source.user.isNotBlank()) stop(Reason.NOT_OWNED)
        if (s.flights.count { it.user == account && it.id == id } > 1) stop()
        val row = s.own(id)
        if (adding) {
            if (row != null) {
                if (matches(s)) return false
                stop()
            }
            if (kind == ChangeKind.MANUAL && s.flights.any {
                    it.user == account && it.mine && it.sameManualEntry(source)
                }) stop()
            if (source.manual != (kind == ChangeKind.MANUAL)) stop(Reason.UNSUPPORTED)
            return true
        }
        if (row == null) {
            if (kind == ChangeKind.REMOVE) return false
            stop()
        }
        if (!aligned(row) || row.recordId != source.recordId) stop()
        if(calendarDeletion!=null && !calendarDeletion.canRemove(row,account))stop()
        if (matches(s)) return false
        if (kind == ChangeKind.LEAVE) (plan ?: stop(Reason.UNSUPPORTED)).check(source,row)
        if (kind == ChangeKind.TICKET) {
            if (ticket == null || ticket.note.length > 4000 || ticket.seat.length > 12 ||
                ticket.booking.length > 32 || ticket.cabin.isNotBlank() && ticket.cabin !in cabins)
                stop(Reason.UNSUPPORTED)
            if (source.ticket != row.ticket) stop()
        }
        if (kind == ChangeKind.REMOVE && (source.ticket != row.ticket ||
                source.mine != row.mine || source.archived != row.archived ||
                source.originalStart != row.originalStart)) stop()
        return true
    }

    internal fun matches(s: Snapshot): Boolean {
        if (s.accountId != account || account.isBlank() || s.skipped > 0) return false
        if (kind == ChangeKind.REMOVE) return s.flights.none { it.user == account && it.id == id }
        val f = s.own(id) ?: return false
        if (!aligned(f)) return false
        if (!adding && f.recordId != source.recordId) return false
        return when (kind) {
            ChangeKind.ADD, ChangeKind.MINE -> f.mine
            ChangeKind.FOLLOW, ChangeKind.FOLLOWING -> !f.mine
            ChangeKind.ARCHIVE -> f.archived
            ChangeKind.RESTORE -> !f.archived
            ChangeKind.TICKET -> f.ticket == ticket
            ChangeKind.LEAVE -> plan?.matches(f.leavePlan)==true
            ChangeKind.MANUAL -> f.manual && f.mine && f.originalStart == source.originalStart &&
                f.dateOnly == source.dateOnly && f.originalEnd == source.originalEnd &&
                f.number == source.number && f.carrier == source.carrier &&
                f.cancelled==source.cancelled && listOf(f.dep to source.dep,f.arr to source.arr).all{(saved,sent)->
                    (sent.gate.isBlank() || sent.gate==saved.gate) &&
                        (sent.terminal.isBlank() || sent.terminal==saved.terminal)
                } && (source.equipment.tail.isBlank() || f.equipment.tail==source.equipment.tail) &&
                (source.equipment.modelId.isBlank() || f.equipment.modelId==source.equipment.modelId)
            ChangeKind.REMOVE -> false
        }
    }
}

@Serializable
data class PendingChange(
    val edit: FlightEdit,
    val attempted: Boolean,
    val time: Long,
    val problem: String? = null,
    val operation: String = java.util.UUID.randomUUID().toString(),
)

/** The review is transient. If an in-flight save finishes during it, bind
 * only to that exact save's verified membership. Retain the ticket, owner,
 * date and archive checks in FlightEdit.needsWrite. */
internal data class RemovalReview(val trip:Flight,val adding:String?) {
    companion object {
        fun from(row:Flight,library:Library):RemovalReview {
            val start=library.pendingChanges.lastOrNull{p->
                p.edit.adding && p.edit.id==row.id && p.edit.account==row.user && p.problem==null
            }
            return RemovalReview(row,start?.operation)
        }
    }
}

/** Called under the repository's disk lock. Only opaque operation IDs and
 * verified membership IDs are kept, only for the current profile session. */
internal class AdditionReceipts {
    private data class Binding(val account:String,val flight:String,val record:String)
    private val recent=linkedMapOf<String,Binding>()
    fun clear()=recent.clear()

    fun committed(before:Library,after:Library) {
        val snapshot=after.cloud
        if(before.cloud.accountId!=snapshot.accountId){clear();return}
        if(before.cloud===snapshot)return
        recent.entries.removeAll{(_,b)->snapshot.own(b.flight)?.recordId!=b.record}
        for(item in before.pendingChanges) {
            if(item.problem!=null || !item.attempted || !item.edit.adding ||
                after.pendingChanges.any{it.operation==item.operation} || !item.edit.matches(snapshot))continue
            val record=snapshot.own(item.edit.id)?.recordId?.takeIf{it.isNotBlank()}?:continue
            recent[item.operation]=Binding(item.edit.account,item.edit.id,record)
        }
        while(recent.size>16)recent.remove(recent.keys.first())
    }

    fun removal(review:RemovalReview,library:Library):FlightEdit {
        val f=review.trip
        val id=review.adding
        val source=when {
            id==null || library.pendingChanges.any{it.operation==id && it.edit.adding}->f
            else->{
                val b=recent[id]?:stop()
                if(b.flight!=f.id || b.account!=f.user || f.recordId!=f.id ||
                    library.cloud.own(f.id)?.recordId!=b.record)stop()
                f.copy(recordId=b.record)
            }
        }
        return FlightEdit(f.user,source,ChangeKind.REMOVE)
    }
}

/** A prepared request is bound to the just-read owner and never serialized or scheduled. */
internal class PreparedEdit private constructor(
    val edit: FlightEdit,
    val message: SyncRequestProto?,
) {
    companion object {
        fun plan(edit: FlightEdit, before: Snapshot, epoch: Long): PreparedEdit? {
            if (!edit.needsWrite(before)) return null
            val flight = edit.source
            val id = edit.id
            val request = SyncRequestProto.newBuilder()
            fun change(create: SyncChangeRequestProto.Builder.() -> Unit) {
                request.addChanges(SyncChangeRequestProto.newBuilder().setTimestamp(stamp(epoch)).apply(create))
            }
            when (edit.kind) {
                ChangeKind.ADD, ChangeKind.FOLLOW -> return PreparedEdit(edit, null)
                ChangeKind.ARCHIVE -> change {
                    flightArchiveAction = FlightArchiveAction.newBuilder().setFlightId(id)
                        .setOwnerUserId(before.accountId).build()
                }
                ChangeKind.RESTORE -> change {
                    flightUnarchiveAction = FlightUnarchiveAction.newBuilder().setFlightId(id)
                        .setOwnerUserId(before.accountId).build()
                }
                ChangeKind.MINE -> change {
                    flightSetMineAction = FlightSetMineAction.newBuilder().setFlightId(id).build()
                }
                ChangeKind.FOLLOWING -> change {
                    flightUnsetMineAction = FlightUnsetMineAction.newBuilder().setFlightId(id).build()
                }
                ChangeKind.REMOVE -> change {
                    if(flight.manual) deleteManualFlightAction = DeleteManualFlightAction.newBuilder()
                        .setFlightId(id).build()
                    else flightDeleteAction = FlightDeleteAction.newBuilder().setFlightId(id).build()
                }
                ChangeKind.LEAVE -> change {
                    whenToLeavePlanChangeAction = (edit.plan ?: stop(Reason.UNSUPPORTED)).wire(flight,before)
                }
                ChangeKind.TICKET -> {
                    val updated = edit.ticket ?: stop(Reason.UNSUPPORTED)
                    val old = before.own(id)?.ticket ?: stop()
                    if (updated.copy(note = old.note) != old) change {
                        ticketInfoAction = TicketInfoAction.newBuilder().setFlightId(id).apply {
                            if (updated.booking.isNotBlank()) pnr = updated.booking
                            if (updated.seat.isNotBlank()) seatNumber = updated.seat
                            updated.seatPosition?.let { seatPosition = it }
                            updated.reason?.let { flightReason = it }
                            val code = cabins.indexOf(updated.cabin).takeIf { it >= 0 } ?: updated.unknownCabin
                            if(code != null) cabinClass = code
                        }.build()
                    }
                    if (updated.note != old.note) change {
                        userFlightNoteUploadChangeAction =
                            UserFlightNoteUploadChangeAction.newBuilder().setFlightId(id)
                                .setNote(updated.note).build()
                    }
                }
                ChangeKind.MANUAL -> change {
                    fun airport(code: String) = before.airportIds[code]?.takeIf { it.isNotBlank() }
                        ?: stop(Reason.UNKNOWN_AIRPORT)
                    if (!flight.mine || flight.ticket != Ticket() || flight.dep.gateTime.scheduled==null ||
                        flight.travelDate.year !in 1900..9999 ||
                        flight.dateOnly && (flight.originalStart!=flight.travelDate.atStartOfDay(flight.from.zone)
                            .toInstant().toEpochMilli() || flight.travelDate>=flight.from.date(epoch)) ||
                        !flight.dateOnly && flight.originalEnd-flight.originalStart !in 1L..48*HOUR)
                        stop(Reason.UNSUPPORTED)
                    val destination = airport(flight.to.code)
                    manualFlightChangeAction = ManualFlightChangeAction.newBuilder().setFlightId(id)
                        .setDepartureAirportId(airport(flight.from.code))
                        .setDepartureGateOriginal(stamp(flight.originalStart))
                        .setArrivalScheduledAirportId(destination)
                        .setArrivalActualAirportId(destination)
                        .setDistanceKm((flight.miles * 1.609344).roundToInt())
                        .setIsCanceled(flight.cancelled).apply {
                            if(flight.number.isNotBlank())flightNumber=flight.number
                            if(!flight.dateOnly)arrivalGateOriginal=stamp(flight.originalEnd)
                            if(flight.dep.gate.isNotBlank())departureGate=flight.dep.gate
                            if(flight.arr.gate.isNotBlank())arrivalGate=flight.arr.gate
                            if(flight.dep.terminal.isNotBlank())departureTerminal=flight.dep.terminal
                            if(flight.arr.terminal.isNotBlank())arrivalTerminal=flight.arr.terminal
                            if(flight.equipment.tail.isNotBlank())tailNumber=flight.equipment.tail
                            if(flight.equipment.modelId.isNotBlank())equipmentId=flight.equipment.modelId
                            if (flight.carrier.isNotBlank()) airlineId = before.carriers
                                .filter { it.code == flight.carrier }.map { it.id }.distinct().singleOrNull()
                                ?: stop(Reason.UNKNOWN_AIRLINE)
                        }.build()
                }
            }
            if (request.changesCount == 0) stop()
            return PreparedEdit(edit, request.build())
        }
    }
}

enum class SaveState(val text: String) {
    CONFIRMED("Saved to Flighty"),
    DRAFT("Saved as a draft on this phone. Send from Settings when online."),
    CHECK("Save unconfirmed. Open Settings to check Flighty."),
}

/** Exactly one POST with a change. Reconciliation uses a separate, complete account read. */
internal suspend fun sendFlightChange(
    service: FlightService,
    auth: String,
    edit: FlightEdit,
    online: Boolean,
    now: () -> Long,
    previous: Snapshot? = null,
    store: suspend (Snapshot?, PendingChange?) -> Unit,
): SaveState {
    fun queue(attempted: Boolean) = PendingChange(edit, attempted, now())
    if (!online) {
        store(null, queue(false))
        return SaveState.DRAFT
    }
    val before = try {
        service.verifiedSync(auth, edit.account, previous)
    } catch (e: AccessProblem) {
        if (e.reason !in setOf(Reason.OFFLINE, Reason.DNS, Reason.ROUTE)) throw e
        store(null, queue(false))
        return SaveState.DRAFT
    }
    val plan = try {
        PreparedEdit.plan(edit, before, now())
    } catch (e: AccessProblem) {
        // Make a concurrent change visible before telling the user to review it.
        store(before, null)
        throw e
    }
    if (plan == null) {
        store(before, null)
        return SaveState.CONFIRMED
    }
    // Persist first. A process death at any subsequent point can only lead to a read.
    store(before, queue(true))
    try {
        service.submit(auth, plan)
    } catch (e: AccessProblem) {
        if (e.reason == Reason.SESSION || e.reason == Reason.LIMITED) {
            store(null, queue(false))
            throw e
        }
        // An I/O failure, bad response or gateway error can occur after the server committed.
    }
    val after = try { service.verifiedSync(auth, edit.account, before, edit) } catch (e: AccessProblem) {
        if (e.reason == Reason.SESSION || e.reason == Reason.LIMITED) throw e
        return SaveState.CHECK
    }
    store(after, null)
    return if (edit.matches(after)) SaveState.CONFIRMED else SaveState.CHECK
}

/** Apply only local intent to the visible list. The last complete server snapshot remains untouched. */
internal fun projectFlights(s: Snapshot, changes: List<PendingChange>): List<Flight> {
    if (changes.isEmpty()) return s.flights
    val entries = s.flights.associateByTo(linkedMapOf()) { it.key }
    val held = mutableSetOf<String>()
    for (p in changes) {
        val e = p.edit
        if (e.account != s.accountId || e.account.isEmpty() || e.id in held) continue
        if (p.problem != null) {
            held += e.id
            continue
        }
        val key = e.account + "|" + e.id
        val old = entries[key]
        if (e.adding) {
            if (old == null) {
                val mine = e.kind != ChangeKind.FOLLOW
                entries[key] = e.source.copy(user=e.account,recordId=e.id,mine=mine,
                    owner=if(mine) "" else "Following",archived=false)
            }
            continue
        }
        if (old == null || old.user != e.account || e.source.user != e.account) continue
        when (e.kind) {
            ChangeKind.REMOVE -> entries.remove(key)
            ChangeKind.LEAVE -> e.plan?.let { entries[key]=it.project(old) }
            ChangeKind.TICKET -> e.ticket?.let { entries[key] = old.copy(ticket = it) }
            ChangeKind.MINE -> entries[key] = old.copy(mine=true,owner="")
            ChangeKind.FOLLOWING -> entries[key] = old.copy(mine=false,owner="Following")
            ChangeKind.ARCHIVE -> entries[key] = old.copy(archived=true)
            ChangeKind.RESTORE -> entries[key] = old.copy(archived=false)
            else -> Unit
        }
    }
    return entries.values.toList()
}

/**
 * A later change to the same flight waits for the earlier one. An add shown locally can have a
 * provisional record id. Only a verified, attempted add can supply that id to its dependents.
 * Automatic archiving of already-flown records is metadata. Never rebase a ticket, route, owner,
 * departure time or explicit archive choice over a change on another device.
 */
internal fun List<PendingChange>.reconciled(s: Snapshot): List<PendingChange> {
    if (isEmpty() || s.skipped != 0) return this
    val waiting = mutableSetOf<String>()
    val added = mutableMapOf<String, Flight>()
    val explicitArchive = mutableSetOf<String>()
    return buildList {
        for (item in this@reconciled) {
            val e = item.edit
            val addedRow = added[e.id]
            val next = if (addedRow != null && !e.adding && !item.attempted &&
                e.account == s.accountId && e.source.user == e.account && e.source.recordId == e.id) {
                val serverArchived = addedRow.archived && addedRow.end <= item.time &&
                    e.id !in explicitArchive
                item.copy(edit = e.copy(source = e.source.copy(recordId = addedRow.recordId,
                    archived = e.source.archived || serverArchived)))
            } else item
            if (e.kind == ChangeKind.ARCHIVE || e.kind == ChangeKind.RESTORE) explicitArchive += e.id
            if (e.id !in waiting && next.edit.matches(s)) {
                if (e.adding && item.attempted) s.own(e.id)?.let { added[e.id] = it }
                if (e.kind == ChangeKind.REMOVE) added.remove(e.id)
                continue
            }
            waiting += e.id
            add(next)
        }
    }
}

internal fun Library.enqueue(edit: FlightEdit, clock: Long): Library {
    snapshotCheck(cloud, edit.account)
    // The manual record and any ticket/notes use different service messages.
    // Publish both intents together or neither. Only the verified creation can
    // release the ticket write, which still checks its owner and old contents.
    if(edit.kind==ChangeKind.MANUAL && edit.ticket!=null){
        val first=enqueue(edit.copy(ticket=null),clock)
        if(edit.ticket==Ticket())return first
        if(first===this)stop()
        val record=first.visible.singleOrNull{it.user==edit.account && it.id==edit.id} ?: stop()
        if(record.ticket!=Ticket())stop()
        return first.enqueue(FlightEdit(edit.account,record,ChangeKind.TICKET,edit.ticket),clock)
    }
    if (pendingChanges.any { it.edit.id == edit.id && it.problem != null }) stop(Reason.PENDING)
    val view = cloud.copy(flights = projectFlights(cloud, pendingChanges))
    if (!edit.needsWrite(view)) return this
    if (edit.kind == ChangeKind.MANUAL || edit.kind == ChangeKind.LEAVE) PreparedEdit.plan(edit, view, clock)
    // Undoing an unsent addition is purely local. Supersede the preflight (if any) with it.
    if (edit.kind == ChangeKind.REMOVE) {
        val start = pendingChanges.indexOfLast {
            it.edit.account == edit.account && it.edit.id == edit.id && it.edit.adding
        }
        if (start >= 0 && pendingChanges.drop(start).none { it.edit.id == edit.id && it.attempted }) {
            return copy(pendingChanges = pendingChanges.filterIndexed { i, p ->
                i < start || p.edit.account != edit.account || p.edit.id != edit.id
            })
        }
    }
    // Coalesce unsent edits to the same ticket, preserving the original conflict comparison.
    val last = pendingChanges.lastOrNull { it.edit.id == edit.id }
    if (last != null && !last.attempted && last.edit.kind == ChangeKind.TICKET && edit.kind == ChangeKind.TICKET) {
        // A manual edit always takes precedence over an unsent calendar suggestion.
        val replacement = PendingChange(last.edit.copy(ticket=edit.ticket,calendarSource=edit.calendarSource),false,clock)
        return copy(pendingChanges = (pendingChanges - last) + replacement)
    }
    return copy(pendingChanges = pendingChanges + PendingChange(edit,false,clock))
}

internal fun List<PendingChange>.sendable(): PendingChange? {
    val checked = mutableSetOf<String>()
    return firstOrNull { checked.add(it.edit.id) && it.problem == null }
}
