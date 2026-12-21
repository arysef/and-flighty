package dev.airframe

import kotlin.math.abs

data class Alert(val key: String, val title: String, val body: String, val category: String)

/** Compare the last committed record with a complete new one. Never replay the whole timeline. */
fun alertsBetween(
    old: List<Flight>,
    fresh: List<Flight>,
    settings: Settings,
    now: Long,
    people:List<TravelFriend> = emptyList(),
): List<Alert> {
    if (!settings.alerts || settings.sample) return emptyList()
    val before = old.associateBy { it.key }
    return fresh.flatMap { f ->
        val previous = before[f.key] ?: return@flatMap emptyList()
        if (
            f.archived ||
                previous.archived ||
                (if(f.mine)!settings.personalAlerts else !settings.friendAlerts) ||
                now - f.end > DAY
        )
            return@flatMap emptyList()
        val person=if(f.sharedTraveler)people.firstOrNull{it.id==f.user} else null
        if(f.sharedTraveler && person?.accessible!=true)return@flatMap emptyList()
        val tier=person?.alerts?.tier ?: 3
        if(tier==0)return@flatMap emptyList()
        val rules=settings.choices(!f.mine)
        val phase = f.phase(now)
        val prior = previous.phase(now)
        val route = if(phase==Phase.DIVERTED)f.guidance(now).original else f.from.code + " → " + f.to.code
        buildList {
            fun addChange(category: String, heading: String, body: String = "") {
                val code = if (!f.mine && f.owner.isNotBlank()) f.owner + " · " + f.code else f.code
                add(Alert(f.key, code + " · " + heading, body.ifBlank { route }, category))
            }
            if(tier==1) {
                // A touchdown and the subsequent arrival at gate are a single landing.
                if(rules.noticeStatus && phase in listOf(Phase.ARRIVED,Phase.TAXI_IN) &&
                    prior !in listOf(Phase.ARRIVED,Phase.TAXI_IN))addChange("landed","Landed")
                return@buildList
            }
            if (phase == Phase.CANCELLED || prior == Phase.CANCELLED) {
                if (rules.noticeStatus && phase != prior)
                    addChange(
                        "cancel",
                        if (phase == Phase.CANCELLED) "Flight cancelled" else "Flight reinstated",
                    )
                return@buildList
            }
            // A late plan message can predate the latest schedule revision.
            val history = previous.updates.toSet()
            val lastByType =
                history.groupBy { it.kind }.mapValues { (_, items) -> items.maxOf { it.at } }
            val changed =
                f.updates.filter {
                    it.at >= maxOf(lastByType[it.kind] ?: 0L, now - 6 * HOUR) &&
                        it.at <= now &&
                        it !in history
                }
            if (rules.noticeStatus) {
                when {
                    f.divertedTo?.code != previous.divertedTo?.code && f.divertedTo != null ->
                        addChange(
                            "diversion",
                            "Diverted to " + f.divertedTo.code,
                            f.divertedTo.name,
                        )
                    phase==Phase.DIVERTED && f.divertedTo==null && (prior!=phase || previous.divertedTo!=null) ->
                        addChange("diversion","Flight diverted","Diversion airport pending · "+route)
                    phase != prior && phase != Phase.UNCONFIRMED -> addChange("status", phase.label)
                    f.dep.boarding.isNotBlank() &&
                        f.dep.boarding != previous.dep.boarding &&
                        phase in listOf(Phase.BOARDING, Phase.SCHEDULED) ->
                        addChange(
                            "boarding",
                            f.dep.boarding,
                            f.dep.gate
                                .takeIf { it.isNotBlank() }
                                ?.let { f.from.code + " · Gate " + it }
                                .orEmpty(),
                        )
                }
            }
            if (phase==Phase.DIVERTED || tier==2) return@buildList
            if (!f.crewMode && previous.belt != f.belt && f.belt.isNotBlank() && rules.noticeGate) {
                addChange("belt", "Baggage claim", f.to.code + " · Belt " + f.belt)
            }
            for ((a, b, depart) in
                listOf(Triple(previous.dep, f.dep, true), Triple(previous.arr, f.arr, false))) {
                val code = b.airport.code
                val start = a.gateTime.official
                val end = b.gateTime.official
                val kind = if (depart) "Departure" else "Arrival"
                if (
                    rules.noticeStatus &&
                        b.gateTime.actual == null &&
                        start != null &&
                        end != null &&
                        abs(end - start) >= MINUTE
                ) {
                    addChange(
                        if (depart) "depart" else "arrive",
                        "$kind time changed",
                        code +
                            " · " +
                            b.airport.clock(start, settings.clock24) +
                            " → " +
                            b.airport.clock(end, settings.clock24),
                    )
                }
                val prediction = b.gateTime.prediction
                if (
                    rules.noticePredictions &&
                        prediction != null &&
                        b.gateTime.actual == null &&
                        a.gateTime.prediction != prediction &&
                        prediction != end
                ) {
                    addChange(
                        "prediction-$code",
                        "$kind prediction",
                        code + " · " + b.airport.clock(prediction, settings.clock24),
                    )
                }
                if (rules.noticeGate && (a.gate != b.gate || a.terminal != b.terminal)) {
                    val info =
                        listOfNotNull(
                                b.terminalLabel.takeIf { it.isNotBlank() },
                                b.gate.takeIf { it.isNotBlank() }?.let { "Gate $it" },
                            )
                            .joinToString(" · ")
                    addChange(
                        "gate-$code",
                        "$code gate update",
                        info.ifEmpty { "Gate assignment cleared" },
                    )
                } else if (
                    rules.noticePredictions &&
                        b.gate.isBlank() &&
                        b.predictedGate.isNotBlank() &&
                        a.predictedGate != b.predictedGate
                ) {
                    addChange(
                        "predicted-gate-$code",
                        "$code gate prediction",
                        "Predicted gate " + b.predictedGate,
                    )
                }
            }
            if (
                rules.noticeAircraft &&
                    (previous.equipment.tail != f.equipment.tail ||
                        previous.equipment.model != f.equipment.model)
            ) {
                val aircraft =
                    listOf(f.equipment.model, f.equipment.tail)
                        .filter { it.isNotBlank() }
                        .joinToString(" · ")
                if (aircraft.isNotEmpty()) addChange("aircraft", "Aircraft changed", aircraft)
            }
            if (rules.noticeInbound) {
                val prev = previous.incomingAtOrigin()
                val next = f.incomingAtOrigin()
                val diversion = f.inbound.firstOrNull()?.takeUnless{f.conflictsWith(it)}?.divertedTo
                val change = changed.filter { it.kind == "inbound" }.maxByOrNull { it.at }
                when {
                    diversion != null && previous.inbound.firstOrNull()?.divertedTo?.code != diversion.code ->
                        addChange("inbound", "Incoming flight diverted", "To " + diversion.code)
                    next != null && prev?.id != next.id ->
                        addChange("inbound", "Incoming aircraft assigned", next.number)
                    next != null && prev != null && next.cancelled && !prev.cancelled ->
                        addChange("inbound", "Inbound flight cancelled", next.number)
                    next != null &&
                        next.arrival.gateTime.best != prev?.arrival?.gateTime?.best &&
                        next.arrival.gateTime.best != null ->
                        addChange(
                            "inbound",
                            "Inbound arrival updated",
                            next.number +
                                " · " +
                                next.arrival.airport.clock(
                                    next.arrival.gateTime.best,
                                    settings.clock24,
                                ),
                        )
                    change != null ->
                        addChange(
                            "inbound",
                            change.title,
                            listOfNotNull(
                                    change.body.takeIf { it.isNotBlank() },
                                    change.valueTime?.let { f.from.clock(it, settings.clock24) },
                                )
                                .joinToString(" · "),
                        )
                }
            }
            if (!f.crewMode && rules.noticePlan && changed.any { it.kind == "plan" })
                addChange("plan", "Flight plan filed")
        }
    }
}
