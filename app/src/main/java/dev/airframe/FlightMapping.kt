package dev.airframe

import com.google.protobuf.Timestamp
import dev.airframe.wire.Wire.*
import java.time.ZoneId
import java.util.Locale

internal val Timestamp.ms: Long?
    get() =
        if (seconds > 0 && seconds < 253402300800L) seconds * 1000 + nanos / 1_000_000L else null

// Unlike a missing field or an absent update, a timestamp supplied in
// historical schedules can be before the Unix epoch, or exactly at it.
private fun Timestamp.historyMs(present:Boolean):Long? =
    if(present && seconds in -62135596800L..253402300799L && nanos in 0..999999999)
        seconds*1000+nanos/1_000_000 else null

private fun RemoteFlightSchedule.gateTimes(prediction: Long?,history:Boolean=false) =
    Times(
        if(history)gateOriginal.historyMs(hasGateOriginal()) else gateOriginal.ms,
        gateEstimated.ms.takeUnless { gatePredicted },
        if(history)gateActual.historyMs(hasGateActual()) else gateActual.ms,
        prediction ?: gateEstimated.ms.takeIf { gatePredicted },
        gateInitial.ms,
    )

private fun RemoteFlightSchedule.runwayTimes(prediction: Long?,history:Boolean=false) =
    Times(
        if(history)runwayOriginal.historyMs(hasRunwayOriginal()) else runwayOriginal.ms,
        runwayEstimated.ms.takeUnless { runwayPredicted },
        if(history)runwayActual.historyMs(hasRunwayActual()) else runwayActual.ms,
        prediction ?: runwayEstimated.ms.takeIf { runwayPredicted },
    )

internal fun RemoteAircraftType.description():Equipment? {
    if(hasDeleted() || id.isBlank() || id.length>128 || name.isBlank() || name.length>128)return null
    return Equipment(name.trim(),manufacturer=manufacturer,icao=icao,iata=iata,statsName=statsModelName,modelId=id)
}

private fun RemoteFlightEquipment.toEquipment(type:Equipment?) =
    Equipment(
        modelName.ifBlank { type?.model ?: icao.ifBlank { iata } },
        tailNumber,
        firstFlightDate,
        age,
        registrationCountryCode,
        planeName,
        manufacturer.ifBlank{type?.manufacturer.orEmpty()},
        icao.ifBlank{type?.icao.orEmpty()},
        statsModelName.ifBlank{type?.statsName.orEmpty()},
        range.takeIf { it > 0 },
        cruisingSpeed.takeIf { it > 0 },
        modelId,
        iata.ifBlank{type?.iata.orEmpty()},
    )

private fun RemoteFlightFlightRating.record() =
    Record(
            early + ontime,
            late15 + late30 + late45,
            cancelled,
            diverted,
            delayMean.takeIf { hasDelayMean() },
            early,late15,late30,late45,
        )
        .takeIf { it.total > 0 }

private fun RemoteFlightWeather.summary() = conditionName

private fun RemoteFlightWeather.advisories() = warningsList.mapNotNull{w->
    listOf(w.title,w.description).filter{it.isNotBlank()}.joinToString(" · ").takeIf{it.isNotBlank()}
}

private fun RemoteAirline.carrier()=Carrier(
    id,iata.ifBlank {icao},name,icao,callsign,formattedPhone.ifBlank {phone},website,twitter,facebook,alliance
)

private fun RemoteFlightGateRange.allowedRange():String =
    if (isUnlocked) listOf(start,end).filter{it.isNotBlank()}.distinct().joinToString("–") else ""

private fun RemoteFlightGatePrediction.allowedGate() = gate.takeIf { isUnlocked }.orEmpty()

private fun RemoteFlightChange.phaseAt(code: Int) =
    when (code) {
        0 -> Phase.SCHEDULED
        1 -> Phase.EN_ROUTE
        2 -> Phase.TAXI_IN
        3 -> Phase.TAXI_OUT
        4 -> Phase.TAXI_IN
        5 -> Phase.CANCELLED
        6 -> Phase.DIVERTED
        else -> null
    }

private fun RemoteFlightChange.event(departure:Airport,arrival:Airport): Update? {
    val at = eventTime.ms ?: return null
    fun time(phase: Int, kind: Int, basis: Int, ms: Long?, inbound: Boolean = false): Update {
        val arrival = phase == 1
        val point =
            when {
                !arrival && kind == 0 -> "Gate departure"
                !arrival -> "Takeoff"
                kind == 0 -> "Gate arrival"
                else -> "Landing"
            }
        val label =
            listOf("Scheduled", "Estimated", "Actual", "Predicted").getOrNull(basis) ?: "Updated"
        return Update(
            at,
            if (inbound) "inbound" else "schedule",
            (if (inbound) "Inbound · " else "") + point,
            label,
            ms,
            arrival && !inbound,
        )
    }
    return when {
        hasGateEventsPayload() ->
            gateEventsPayload.let { p ->
                Update(
                    at,
                    "gate",
                    if (p.flightPhase == 0) "Departure gate" else "Arrival gate",
                    listOf((if(p.flightPhase==0)departure else arrival).terminalLabel(p.terminal),
                        p.gate.takeIf{it.isNotBlank()}?.let{"Gate "+it}.orEmpty())
                        .filter { it.isNotBlank() }
                        .joinToString(" · ")
                        .ifBlank { "Assignment cleared" },
                )
            }
        hasBaggageEventPayload() ->
            Update(
                at,
                "baggage",
                "Baggage claim",
                baggageEventPayload.newBelt.ifBlank { "Assignment cleared" },
            )
        hasEquipmentChangedEventPayload() ->
            Update(at, "equipment", "Aircraft changed", equipmentChangedEventPayload.modelName)
        hasFlightPlanFilledEventPayload() -> Update(at, "plan", "Flight plan filed")
        hasTailNumberChangedEventPayload() ->
            Update(at, "tail", "Aircraft registration", tailNumberChangedEventPayload.tailNumber)
        hasFlightStatusChangedEventPayload() ->
            flightStatusChangedEventPayload.let { v ->
                val phase = phaseAt(v.flightStatus)
                Update(
                    at,
                    "status",
                    if (v.flightStatus == 2) "Landed" else phase?.label ?: "Status changed",
                    valueTime = v.time.ms,
                    atDestination = v.flightStatus in listOf(2, 4),
                    phase = phase,
                )
            }
        hasInboundFlightStatusChangeEventPayload() ->
            Update(
                at,
                "inbound",
                "Inbound aircraft",
                phaseAt(inboundFlightStatusChangeEventPayload.status)?.label ?: "Status changed",
            )
        hasScheduleChangeEventPayload() ->
            scheduleChangeEventPayload.let {
                time(it.flightPhase, it.scheduleKind, it.scheduleTimeKind, it.time.ms)
            }
        hasInboundFlightScheduleChangeEventPayload() ->
            inboundFlightScheduleChangeEventPayload.let {
                time(it.flightPhase, it.scheduleKind, it.scheduleTimeKind, it.time.ms, true)
            }
        hasTurnaroundPredictionChangeEventPayload() ->
            Update(
                at,
                "prediction",
                "Turnaround prediction",
                valueTime = turnaroundPredictionChangeEventPayload.predictedTime.ms,
            )
        else -> Update(at, "other", "Flight updated")
    }
}

internal class FlightMapping(
    val index: AirportIndex,
    private val ports: Map<String, Airport> = emptyMap(),
    private val lines: Map<String, Carrier> = emptyMap(),
    private val aircraft:Map<String,Equipment> = emptyMap(),
) {
    internal fun port(embedded: RemoteAirport, id: String): Airport? {
        val known = ports[id] ?: ports[embedded.id]
        val icao=embedded.icao.trim().uppercase(Locale.ROOT).takeIf{validIcao.matches(it)}
        val code=embedded.iata.trim().uppercase(Locale.ROOT).takeIf{validIata.matches(it)}
            ?: known?.code ?: icao?.let{index[it]?.code ?: it} ?: return null
        val base = known ?: index[code]
        val zone =
            embedded.timezone.takeIf { runCatching { ZoneId.of(it) }.isSuccess }
                ?: base?.zoneName
                ?: "UTC"
        val pos =
            if (
                embedded.hasLocation() &&
                    embedded.location.hasLatitude() &&
                    embedded.location.hasLongitude() &&
                    (embedded.location.latitude != 0.0 || embedded.location.longitude != 0.0) &&
                    embedded.location.latitude in -90.0..90.0 &&
                    embedded.location.longitude in -180.0..180.0
            )
                Point(embedded.location.latitude, embedded.location.longitude)
            else base?.pos
        return Airport(
            code,
            embedded.city.ifBlank { base?.city ?: code },
            embedded.name.ifBlank { base?.name ?: code },
            embedded.countryCode.ifBlank { base?.country.orEmpty() },
            pos,
            zone,
            id.ifBlank { embedded.id },
            icao ?: base?.icao.orEmpty(),
            embedded.website.ifBlank {base?.website.orEmpty()},
            embedded.region.ifBlank {base?.region.orEmpty()},
            embedded.cityCode.ifBlank {base?.cityCode.orEmpty()},
            if(embedded.hasIsSchengen()) embedded.isSchengen else base?.schengen==true,
        )
    }

    private fun line(row: RemoteAirline, id: String) =
        lines[id] ?: lines[row.id] ?: row.carrier()

    fun flight(r: RemoteFlight, withInbound: Boolean = true, history:Boolean=false): Flight? {
        if (r.id.isBlank() || r.hasDeleted()) return null
        val d = r.departure
        val a = r.arrival
        val prediction = r.turnaroundPrediction.takeIf { it.published }
        val start = port(d.airport, d.airportId) ?: return null
        val end = port(a.scheduledAirport, a.scheduledAirportId) ?: return null
        val diversion = port(a.actualAirport, a.actualAirportId)?.takeIf { it.code != end.code }
        val board =
            if (d.boardingInfo.hasBoardingStatus())
                listOf("Gate open", "Boarding", "Last call", "Gate closed")
                    .getOrNull(d.boardingInfo.boardingStatus)
                    .orEmpty()
            else ""
        val dep =
            Stop(
                start,
                d.schedule.gateTimes(prediction?.gateDeparture?.ms,history),
                d.schedule.runwayTimes(prediction?.runwayDeparture?.ms,history),
                d.terminal,
                d.gate,
                d.predicted.allowedGate(),
                d.weather.summary(),
                d.checkInSchedule.open.ms,
                d.checkInSchedule.close.ms,
                board,
                d.schedule.atcSlotEstimated.ms,
                gateRange = d.predictedRange.allowedRange(),
                concourse = d.predictedConcourse.let { if(it.isUnlocked) it.concourse else "" },
                temperatureC = d.weather.temperature.takeIf{d.weather.hasTemperature()},
                weatherNight = d.weather.isNight,
                weatherUpdated = d.weather.lastUpdated.ms,
                warnings = d.weather.advisories(),
                airportDelay = d.airportDelay.averageDelayMinutes.takeIf{ it>0 },
                delayExpires = d.airportDelay.expirationTime.ms,
                delayReason = d.airportDelay.reason.trim(),
                delayUpdated = d.airportDelay.lastUpdated.ms,
                boardingUpdated = d.boardingInfo.lastUpdated.ms,
            )
        val arr =
            Stop(
                end,
                a.schedule.gateTimes(prediction?.gateArrival?.ms,history),
                a.schedule.runwayTimes(prediction?.runwayArrival?.ms,history),
                a.terminal,
                a.gate,
                a.predicted.allowedGate(),
                a.weather.summary(),
                atcSlot = a.schedule.atcSlotEstimated.ms,
                gateRange = a.predictedRange.allowedRange(),
                concourse = a.predictedConcourse.let { if(it.isUnlocked) it.concourse else "" },
                temperatureC = a.weather.temperature.takeIf{a.weather.hasTemperature()},
                weatherNight = a.weather.isNight,
                weatherUpdated = a.weather.lastUpdated.ms,
                warnings = a.weather.advisories(),
                airportDelay = a.airportDelay.averageDelayMinutes.takeIf{ it>0 },
                delayExpires = a.airportDelay.expirationTime.ms,
                delayReason = a.airportDelay.reason.trim(),
                delayUpdated = a.airportDelay.lastUpdated.ms,
            )
        if (dep.gateTime.best == null && dep.runway.best == null) return null
        val carrier = line(r.airline, r.airlineId)
        val incoming =
            if (withInbound)
                r.inboundsList
                    .mapNotNull { sub ->
                        flight(sub, false)?.let {
                            Inbound(it.id, it.code, it.dep, it.arr, it.equipment, it.cancelled, it.divertedTo)
                        }
                    }
                    // Preserve the planned sequence through delayed estimates.
                    // A runway-only final leg still delivers the aircraft.
                    .sortedByDescending {
                        it.departure.gateTime.scheduled ?: it.departure.runway.scheduled
                            ?: it.departure.gateTime.best ?: it.departure.runway.best
                    }
            else emptyList()
        val notices = buildList {
            if (r.hasFaaTmiInfo() && r.faaTmiInfo.flightIsTargeted)with(r.faaTmiInfo){
                add(FlightNotice("FAA · "+reason.ifBlank{"Traffic management"},
                    starts=startTime.ms,ends=endTime.ms))
            }
            if (r.hasEurocontrolRegulation())with(r.eurocontrolRegulation){
                add(FlightNotice("EUROCONTROL · "+reason.ifBlank{"Airspace restriction"},
                    starts=startTime.ms,ends=endTime.ms))
            }
            fun airportReports(code:String,closed:RemoteFlightAerodromeClosed?,
                terminal:RemoteFlightFaaTerminalConstraint,items:List<RemoteFlightNotam>) {
                if(closed!=null)add(FlightNotice("Airport closure",closed.reason.trim(),code,
                    closed.startTime.ms,closed.endTime.ms))
                terminal.reasonsList.filter{it.isNotBlank()}.forEach{
                    add(FlightNotice(it.trim(),airport=code,ends=terminal.expirationTime.ms))
                }
                for(item in items){
                    if(item.title.isBlank() && item.body.isBlank())continue
                    add(FlightNotice(item.title.trim().ifBlank{"Airport notice"},
                        item.body.trim(),code,item.start.ms,item.end.ms))
                }
            }
            airportReports(start.code,d.aerodromeClosed.takeIf{d.hasAerodromeClosed()},
                d.faaTerminalConstraints,d.notamsList)
            airportReports(end.code,a.aerodromeClosed.takeIf{a.hasAerodromeClosed()},
                a.faaTerminalConstraints,a.notamsList)
            if(a.hasFaaPlannedInitiative()){
                val p=a.faaPlannedInitiative
                val status=listOf("Possible","Probable","Expected").getOrNull(p.probability) ?: "Planned"
                p.tmiTypeList.forEach{code->
                    val initiative=listOf("ground stop","ground delay").getOrNull(code)
                    if(initiative!=null)add(FlightNotice(status+" "+initiative,airport=end.code,
                        ends=p.expirationTime.ms))
                }
            }
        }
        return Flight(
            r.id,
            carrier.code,
            r.flightNumber,
            carrier.name,
            dep,
            arr,
            cancelled = r.isCanceled,
            divertedTo = diversion,
            equipment = r.equipment.toEquipment(aircraft[r.equipment.modelId]),
            belt = a.baggageBelt,
            callsign = r.callsign,
            operatingCode=r.codesharesList.firstOrNull{it.operatesAircraft}?.let {
                val op=line(it.airline,it.airlineId).code
                if(op.isNotBlank() && it.flightNumber.isNotBlank())op+" "+it.flightNumber else ""
            }.orEmpty(),
            codeshares =
                r.codesharesList
                    .map { line(it.airline, it.airlineId).code + " " + it.flightNumber }
                    .distinct(),
            inbound = incoming,
            updates = r.changesList.mapNotNull { it.event(start,end) }.sortedByDescending { it.at },
            history = r.rating.record(),
            carrierId = carrier.id,
            operations = notices.distinct(),
            updatedAt = r.updated.ms,
            distanceKm = r.distance.takeIf { it in 1..60000 },
        )
    }

    private fun manual(r: RemoteUserManualFlight): Flight? {
        val d = r.departure
        val a = r.arrival
        val mapped =
            RemoteFlight.newBuilder()
                .setId(r.id)
                .setAirline(r.airline)
                .setAirlineId(r.airlineId)
                .setFlightNumber(r.flightNumber)
                .setEquipment(r.equipment)
                .setIsCanceled(r.isCanceled)
                .addAllCodeshares(r.codesharesList)
                .addAllInbounds(r.inboundsList)
                .setUpdated(r.updated)
                .setDeparture(
                    RemoteFlightDeparture.newBuilder()
                        .setAirport(d.airport)
                        .setAirportId(d.airportId)
                        .setGate(d.gate)
                        .setTerminal(d.terminal)
                        .setSchedule(d.schedule)
                        .setWeather(d.weather)
                )
                .setArrival(
                    RemoteFlightArrival.newBuilder()
                        .setScheduledAirport(a.scheduledAirport)
                        .setScheduledAirportId(a.scheduledAirportId)
                        .setActualAirport(a.actualAirport)
                        .setActualAirportId(a.actualAirportId)
                        .setGate(a.gate)
                        .setTerminal(a.terminal)
                        .setBaggageBelt(a.baggageBelt)
                        .setSchedule(a.schedule)
                        .setWeather(a.weather)
                )
                .build()
        return flight(mapped,history=true)
            ?.copy(
                manual = true,
                originalId = r.originalFlightId,
                distanceKm = r.distanceKm.takeIf { it > 0 },
                milesOverride =
                    if (r.distanceKm > 0) (r.distanceKm * 0.621371 + 0.5).toInt() else null,
            )
    }

    fun report(r: RemoteAirportCardResponseProto, fallback: Airport, now: Long): AirportReport {
        fun ops(s: RemoteAirportCardResponseProtoCurrentStatus) =
            Ops(s.onTime.absolute, s.delayed.absolute, s.canceled.absolute, s.diverted.absolute)
        return AirportReport(
            port(r.airport, fallback.id) ?: fallback,
            now,
            r.summary.title,
            r.summary.body,
            r.currentWeather.conditionTitle,
            r.currentWeather.rawMetar,
            ops(r.departureCurrentStatus),
            ops(r.arrivalCurrentStatus),
            r.summary.sectionList.map {
                listOf(it.title, it.body).filter { v -> v.isNotBlank() }.joinToString(" · ")
            },
            details=r.extended(),
        )
    }

    companion object {
        private val validIata=Regex("[A-Z]{3}")
        private val validIcao=Regex("[A-Z][A-Z0-9]{3}")

        fun from(s: Snapshot, index: AirportIndex): FlightMapping =
            FlightMapping(
                index,
                s.airportIds
                    .mapNotNull { (code, id) -> (s.additionalAirports[code]?:index[code])?.let { id to it.copy(id = id) } }
                    .toMap(),
                s.carriers.associateBy { it.id },
                s.aircraft,
            )

        private fun <T> List<T>.current(
            key: (T) -> String,
            updated: (T) -> Long?,
            deleted: (T) -> Long?,
        ): List<T> =
            groupBy(key)
                .values
                .map { group ->
                    group.maxWith(
                        compareBy<T> { maxOf(updated(it) ?: 0L, deleted(it) ?: 0L) }
                            .thenBy { deleted(it) != null }
                    )
                }
                .filter { deleted(it) == null }

        fun snapshot(
            data: List<SyncResponseData>,
            ownerId: String,
            index: AirportIndex,
            now: Long,
        ): Snapshot {
            require(ownerId.isNotBlank()) { "Missing account identity" }
            val plain = FlightMapping(index)
            val ports =
                data
                    .filter { it.hasRemoteAirport() }
                    .map { it.remoteAirport }
                    .current({ it.id }, { it.updated.ms }, { it.deleted.ms })
                    .filter{it.id.isNotBlank()}
                    .mapNotNull { plain.port(it, it.id) }
                    .associateBy { it.id }
            val lines =
                data
                    .filter { it.hasRemoteAirline() }
                    .map { it.remoteAirline }
                    .current({ it.id }, { it.updated.ms }, { it.deleted.ms })
                    .associate { it.id to it.carrier() }
            val aircraft=data.filter{it.hasRemoteAircraftType()}.map{it.remoteAircraftType}
                .current({it.id},{it.updated.ms},{it.deleted.ms})
                .sortedByDescending{it.relevance}.mapNotNull{it.description()}.associateBy{it.modelId}
            val suggestions=data.filter{it.hasRemoteInitialPersonalizationSettings()}.map{it.remoteInitialPersonalizationSettings}
                .current({"owner"},{it.updated.ms},{it.deleted.ms}).singleOrNull()
            val mapper = FlightMapping(index, ports, lines, aircraft)
            val profiles =
                data
                    .filter { it.hasRemoteProfile() }
                    .map { it.remoteProfile }
                    .current({ it.id }, { it.updated.ms }, { it.deleted.ms })
                    .associateBy { it.id }
            val relations =
                data
                    .filter { it.hasRemoteConnectedFriendRelationship() }
                    .map { it.remoteConnectedFriendRelationship }
                    .current(
                        { it.senderUserId + "|" + it.receiverUserId },
                        { it.updated.ms },
                        { it.deleted.ms },
                    )
            val tiers=data.asSequence().filter{it.hasRemoteConnectedFriendPushSetting()}
                .map{it.remoteConnectedFriendPushSetting}.filter{it.userId==ownerId && !it.followedUserId.isNullOrEmpty()}
                .toList().current({it.followedUserId},{it.updated.ms},{it.deleted.ms}).associateBy{it.followedUserId}
            val people=peopleFrom(relations,ownerId,profiles).map {p->
                val rule=tiers[p.id]
                if(rule==null || rule.tier !in 0..3)p else p.copy(alerts=FriendAlerts(rule.tier,rule.newFlightAlert,rule.isDefault))
            }
            val details=data.filter{it.hasRemoteUserDetails()}.map{it.remoteUserDetails}
                .current({"owner"},{it.updated.ms},{it.deleted.ms}).singleOrNull()
            val friends=people.filter{it.accessible}.associate{it.id to it.first}
            val favorites=data.asSequence().filter{it.hasRemoteFavoriteAirport()}.map{it.remoteFavoriteAirport}.toList()
                .current({it.id.ifBlank{it.airport.id}}, {it.updated.ms}, {it.deleted.ms})
                .mapNotNull{row->
                    val port=mapper.port(row.airport,row.airport.id)?:return@mapNotNull null
                    AirportFavorite(port.code,port.id,row.id,row.notifications,row.updated.ms?:row.created.ms)
                }.sortedByDescending{it.updated}.groupBy{it.code}.mapValues{(_,items)->
                    items.first().copy(ambiguous=items.size>1)
                }
            val ownNames=relations.mapNotNull{r->when(ownerId){
                r.senderUserId->r.senderProfile.displayFirst().ifBlank{r.senderFirstName}
                r.receiverUserId->r.receiverProfile.displayFirst().ifBlank{r.receiverFirstName}
                else->null
            }}.filter{it.isNotBlank()}.distinct()
            val myName=profiles[ownerId]?.displayFirst().orEmpty().ifBlank{ownNames.singleOrNull().orEmpty()}.trim()
            val tickets =
                data
                    .filter { it.hasRemoteTicket() }
                    .map { it.remoteTicket }
                    .filter { it.userId == ownerId }
                    .current({ it.flightId }, { it.updated.ms }, { it.deleted.ms })
                    .associateBy { it.flightId }
            val notes =
                data
                    .filter { it.hasRemoteUserFlightNote() }
                    .map { it.remoteUserFlightNote }
                    .current({ it.flightId }, { it.updated.ms }, { it.deleted.ms })
                    .associate { it.flightId to it.note }
            val plans =
                data
                    .filter { it.hasRemoteWhenToLeavePlan() }
                    .map { it.remoteWhenToLeavePlan }
                    .filter { it.userId == ownerId }
                    .current({ it.planId }, { it.updated.ms }, { it.deleted.ms })
                    .filter { it.lifecycle == 1 && it.flight.flightId.isNotBlank() }
                    .groupBy { it.flight.flightId }
                    .mapValues { (_,rows) ->
                        SavedLeavePlan.from(rows.maxBy { it.updated.ms ?: 0L }).copy(collision=rows.size>1)
                    }
            val regular =
                data
                    .filter { it.hasRemoteUserFlight() }
                    .map { it.remoteUserFlight }
                    .current(
                        { it.userId + "|" + it.id.ifBlank { it.flight.id } },
                        { it.updated.ms },
                        { it.deleted.ms },
                    )
            val manuals =
                data
                    .filter { it.hasRemoteUserManualFlight() }
                    .map { it.remoteUserManualFlight }
                    .current({ it.userId + "|" + it.id }, { it.updated.ms }, { it.deleted.ms })
            var skipped = 0
            fun bind(
                f: Flight?,
                uid: String,
                mine: Boolean,
                archived: Boolean,
                recordId: String,
            ): Flight? {
                if (uid != ownerId && uid !in friends) return null
                if (f == null) {
                    skipped++
                    return null
                }
                val own = uid == ownerId
                val ticket = if (own) tickets[f.id] ?: tickets[recordId] else null
                val cabin =
                    ticket
                        ?.takeIf { it.hasCabinClass() }
                        ?.let {
                            listOf(
                                    "Economy",
                                    "Premium economy",
                                    "Business",
                                    "First",
                                    "Crew",
                                    "Private",
                                )
                                .getOrNull(it.cabinClass)
                        }
                        .orEmpty()
                return f.copy(
                    user = uid,
                    mine = own && mine,
                    sharedTraveler = !own && mine,
                    owner = if (own) (if (mine) "" else "Following") else friends[uid]!!,
                    archived = archived,
                    recordId = recordId.ifBlank { f.id },
                    leaveAt = if (own) plans[f.id]?.displayed else null,
                    leavePlan = if (own) plans[f.id] else null,
                    ticket =
                        Ticket(
                            ticket?.seatNumber.orEmpty(),
                            cabin,
                            if (own) notes[f.id] ?: notes[recordId].orEmpty() else "",
                            ticket?.pnr.orEmpty(),
                            ticket?.takeIf { it.hasSeatPosition() }?.seatPosition,
                            ticket?.takeIf { it.hasFlightReason() }?.flightReason,
                            ticket?.takeIf { it.hasCabinClass() && cabin.isEmpty() }?.cabinClass,
                        ),
                )
            }
            val flights =
                regular.mapNotNull {
                    bind(mapper.flight(it.flight), it.userId, it.isMine, it.archived, it.id)?.copy(
                        sharingUrl = if(it.userId==ownerId)it.sharingUrl else "",
                        addedAt=it.created.ms,random = it.random, importSource = if (it.hasImportSource()) it.importSource else null,
                    )
                } +
                    manuals.mapNotNull {
                        bind(mapper.manual(it), it.userId, it.isMine, it.archived, it.id)?.copy(
                            addedAt=it.created.ms,sharingUrl=if(it.userId==ownerId)it.sharingUrl else "",
                            importSource=if(it.hasImportSource())it.importSource else null
                        )
                    }
            val connections = transferGuides(data,ownerId,friends.keys)
            val unique=ports.values.groupBy{it.code}
            val directory=unique.mapNotNull{(code,rows)->
                val primary=rows.singleOrNull() ?: index[code]?.icao?.takeIf{it.isNotBlank()}?.let{icao->
                    rows.singleOrNull{it.icao==icao}
                }
                primary?.let{code to it}
            }.toMap()
            val ids=directory.mapValues{it.value.id}.toMutableMap()
            val extras=directory.filter{(code,port)->
                val base=index[code]
                base==null || base.pos==null && port.pos!=null || base.icao.isBlank() && port.icao.isNotBlank()
            }.toMutableMap()
            val metros=data.filter{it.hasRemoteMetroArea()}.map{it.remoteMetroArea}
                .current({it.iata},{it.updated.ms},{it.deleted.ms})
                .filter{it.iata.matches(Regex("[A-Z]{3}")) && it.name.isNotBlank() && it.airportIdCount>0}
                .associate{m->m.iata to MetroArea(m.iata,m.name,m.countryCode,
                    m.airportIdList.mapNotNull{ports[it]?.code}.distinct(),m.airportIdCount,m.relevance)}
            val carriers = lines.toMutableMap()
            regular.forEach {
                val row = it.flight
                val a = row.airline
                if (a.id.isNotBlank() && a.iata.isNotBlank())
                    carriers.putIfAbsent(a.id,a.carrier())
                for (raw in listOf(row.departure.airport,row.arrival.scheduledAirport)) {
                    if(raw.id.isBlank())continue
                    val port=mapper.port(raw,raw.id)?:continue
                    if(port.code in unique && port.code !in directory)continue
                    ids.putIfAbsent(port.code,raw.id)
                    if(index[port.code]==null && ids[port.code]==raw.id)extras.putIfAbsent(port.code,port)
                }
            }
            // The protocol's ACTIVE status is zero, including omitted proto3 defaults.
            // Never turn an absent, expired or deleted record into a positive confirmation.
            val active = data.filter { it.hasRemoteSubscription() }
                .map { it.remoteSubscription }
                .current({ it.id }, { it.updated.ms }, { it.deleted.ms })
                .filter { it.id.isNotBlank() && it.productId.isNotBlank() && it.status == 0 }
                .filter { !it.hasExpirationDate() || (it.expirationDate.ms ?: 0L) > now }
                .maxByOrNull { it.expirationDate.ms ?: Long.MAX_VALUE }
            val distinct=flights.distinctBy { it.key }
            // Different live memberships for a single flight would collapse in the
            // UI and make a write ambiguous. Never treat that as a full snapshot.
            skipped+=flights.size-distinct.size
            // Only the account record carries the date this account joined.
            // A subscription, a profile edit or the first imported trip may
            // be years apart from it.
            val since=data.filter{it.hasRemoteUser() && it.remoteUser.id==ownerId}.map{it.remoteUser}
                .current({it.id},{it.updated.ms},{it.deleted.ms}).singleOrNull()
                ?.created?.takeIf{it.nanos in 0..999999999}?.ms?.takeIf{it<=now}
            return Snapshot(
                distinct,
                now,
                ownerId,
                ids,
                carriers.values.toList(),
                connections,
                skipped,
                activeAccess = active != null,
                accessUntil = active?.expirationDate?.ms,
                initial = myName.take(1).uppercase(Locale.ROOT),
                displayName=myName,
                memberSince=since,
                profile=travellerProfile(profiles[ownerId],myName,details),
                stars=favorites,
                friends=people,
                metros=metros,
                additionalAirports=extras,
                hasAirportCatalog=ports.isNotEmpty(),
                hasAirlineCatalog=lines.isNotEmpty(),
                aircraft=aircraft,
                suggestedAirlines=suggestions?.airlineIdsList.orEmpty().mapNotNull{lines[it]?.code}
                    .filter{it.isNotBlank()}.distinct(),
                suggestedAirports=suggestions?.airportIdsList.orEmpty().mapNotNull{ports[it]?.code}.distinct(),
                forwarding=data.filter{it.hasRemoteEmailForwardingAddress()}.map{it.remoteEmailForwardingAddress}
                    .current({it.id.ifBlank { it.email.lowercase() }},{it.updated.ms},{it.deleted.ms})
                    .filter{it.email.isNotBlank()}.map{ForwardingAddress(it.id,it.email,it.status,it.updated.ms)},
                tripit=data.filter{it.hasRemoteTripitAccount()}.map{it.remoteTripitAccount}
                    .current({it.id},{it.updated.ms},{it.deleted.ms})
                    .map{TripLink(it.id,it.username,it.status,it.updated.ms)},
            )
        }
    }
}
