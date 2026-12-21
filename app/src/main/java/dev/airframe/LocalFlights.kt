package dev.airframe

import java.io.Reader
import java.time.*
import java.util.*
import kotlinx.serialization.Serializable

@Serializable
data class Overlay(
    val note: String? = null,
    val seat: String? = null,
    val cabin: String? = null,
    val archived: Boolean? = null,
    val mine: Boolean? = null,
    val personalTicket:Ticket?=null,
    val archivedFromArrivals:Boolean=false,
) {
    fun apply(f: Flight): Flight =
        f.copy(
            ticket = personalTicket ?: f.ticket.copy(seat = seat ?: f.ticket.seat, cabin = cabin ?: f.ticket.cabin, note = note ?: f.ticket.note),
            archived = archived ?: f.archived,
            archivedFromArrivals = archivedFromArrivals && archived==true,
            mine = mine ?: f.mine,
            owner =
                when (mine) {
                    true -> ""
                    false -> "Following"
                    null -> f.owner
                },
        )
}

internal fun Flight.sameManualEntry(other:Flight):Boolean {
    if(itineraryKey()==other.itineraryKey())return true
    if(!dateOnly && !other.dateOnly)return false
    return from.code==other.from.code && to.code==other.to.code && travelDate==other.travelDate &&
        (number.isBlank() || other.number.isBlank() || code==other.code)
}

internal fun Flight.itineraryKey() =
    listOf(code.replace(" ", "").uppercase(Locale.ROOT), from.code, to.code, Math.floorDiv(originalStart, MINUTE))
        .joinToString("|")

/** Flighty exports can contain a route and day without a clock or flight number.
 * Bucket by local departure day so a dated placeholder and the precise flight
 * reconcile, while two scheduled flights on the same route can coexist. */
private class PersonalItineraries(existing: List<Flight>) {
    private data class Day(val origin:String, val destination:String, val date: LocalDate)
    private fun day(f: Flight) = Day(f.from.code, f.to.code, f.travelDate)
    private val exact = hashSetOf<String>()
    private val byDay = hashMapOf<Day,MutableList<Flight>>()
    private val untimed = hashMapOf<Day,MutableList<Flight>>()

    init {
        existing.filter { it.mine && !it.sharedTraveler }.forEach(::include)
    }

    fun include(f: Flight) {
        exact += f.itineraryKey()
        byDay.getOrPut(day(f)) { mutableListOf() } += f
        if (f.dateOnly) untimed.getOrPut(day(f)) { mutableListOf() } += f
    }

    operator fun contains(f: Flight): Boolean {
        if (f.itineraryKey() in exact) return true
        val others = (if (f.dateOnly) byDay else untimed)[day(f)].orEmpty()
        return others.any { f.sameManualEntry(it) }
    }
}

@Serializable
data class Library(
    val cloud: Snapshot = Snapshot(),
    val local: List<Flight> = emptyList(),
    val edits: Map<String, Overlay> = emptyMap(),
    val airports: Map<String, AirportReport> = emptyMap(),
    val favorites: List<String> = emptyList(),
    val conditions: Map<String, Conditions> = emptyMap(),
    val pendingChanges: List<PendingChange> = emptyList(),
    val localPlans: Map<String,LocalLeavePlan> = emptyMap(),
    val airportEdits:List<AirportEdit> = emptyList(),
    val calendarReceipts:List<CalendarReceipt> = emptyList(),
    val friendOrder:List<String> = emptyList(),
) {
    // Keep the local copy for disconnect. One journey only contributes once to Passport.
    val visible: List<Flight> by lazy {
        val projected = projectFlights(cloud, pendingChanges)
        val account = projected.filter { it.user == cloud.accountId }
        val hosted = account.map { it.id }.toSet()
        val personal by lazy { PersonalItineraries(account) }
        (projected +
                local.filterNot { it.id in hosted || (it.mine && it in personal) })
            .map { item ->
                val f=edits[item.key]?.apply(item) ?: item
                val plan=localPlans[f.key]
                if(plan!=null && f.leavePlan==null && (f.leaveAt==null || f.user=="sample"))f.copy(leaveAt=plan.at(f)) else f
            }
    }

    fun add(f: Flight) = copy(local = local.filterNot { it.key == f.key } + f)

    fun drop(key: String) = copy(local = local.filterNot { it.key == key }, edits = edits - key,localPlans=localPlans-key)

    fun edit(f: Flight, new: (Overlay) -> Overlay): Library =
        copy(edits = edits + (f.key to new(edits[f.key] ?: Overlay())))

    internal val transfers:List<Transfer> by lazy { transfers() }

    val starred:List<String> by lazy {
        val codes=(cloud.stars.keys+favorites).toMutableList()
        for(edit in airportEdits)if(edit.owner==cloud.accountId && edit.problem==null){
            codes.remove(edit.code)
            if(edit.desired!=null)codes.add(0,edit.code)
        }
        codes.distinct()
    }

    fun favorite(code: String) =
        copy(
            favorites =
                if (code in favorites) favorites - code else (listOf(code) + favorites).distinct()
        )

    fun merge(s: Snapshot): Library {
        require(cloud.accountId.isEmpty() || cloud.accountId == s.accountId)
        if(s.skipped!=0)throw AccessProblem(AccessProblem.Reason.PARTIAL)
        val stillVisible = (s.flights + local).map { it.key }.toSet()
        val syncedPlans = s.flights.filter{it.leavePlan!=null}.mapTo(hashSetOf()){it.key}
        val receipts=calendarReceiptsAfter(s)
        val reconciled=pendingChanges.reconciled(s)
        // One chance, after this phone's addition is verified. Never change an
        // existing flight, override a manual edit, or reapply a cleared reason.
        val assignments=receipts.mapNotNull { receipt ->
            if(!receipt.source.crew || receipt in calendarReceipts ||
                reconciled.any{it.edit.id==receipt.flightId})return@mapNotNull null
            val row=s.own(receipt.flightId)?:return@mapNotNull null
            if(row.ticket!=Ticket() || row.key in edits || !row.mine)return@mapNotNull null
            PendingChange(FlightEdit(s.accountId,row,ChangeKind.TICKET,Ticket(reason=CREW_REASON),
                calendarSource=receipt.source),false,s.refreshedAt)
        }
        return copy(
            cloud = s,
            friendOrder=friendOrder.filter{id->s.friends.any{it.id==id}},
            edits = edits.filterKeys { it in stillVisible },
            calendarReceipts=receipts,
            pendingChanges = reconciled+assignments,
            airportEdits=airportEdits.filterNot{it.satisfied(s)},
            localPlans=localPlans.filterKeys {it !in syncedPlans && (it in stillVisible || pendingChanges.any {p->p.edit.id==it.substringAfter('|')}) },
        )
    }

    fun clearAccount() =
        Library(
            local = local.filter { it.user == "local" },
            edits = edits.filterKeys { it.startsWith("local|") },
            favorites = favorites,
            conditions = conditions,
            localPlans=localPlans.filterKeys {it.startsWith("local|")},
        )
}

/** A day can begin after midnight, and a date can be absent entirely after a
 * change of time zone. Do not quietly move a skipped date into the next day. */
internal fun LocalDate.departureMarker(airport:Airport):Long? =
    atStartOfDay(airport.zone).takeIf{it.toLocalDate()==this}?.toInstant()?.toEpochMilli()

fun manualFlight(
    code: String,
    from: Airport,
    to: Airport,
    start: Long,
    end: Long?,
    mine: Boolean = true,
    seat: String = "",
    note: String = "",
    airline: String = "",
): Flight {
    require(from.date(start).year in 1900..9999 &&
        if(end!=null)end>start && end-start<=48*HOUR
        else start==from.date(start).atStartOfDay(from.zone).toInstant().toEpochMilli()){
        "Check the arrival date and local times."
    }
    val parsed = Lookup.parse(code) as? Lookup.Number
    val carrier = parsed?.carrier ?: ""
    val number = parsed?.digits ?: code.trim().uppercase(Locale.US)
    val key =
        UUID.nameUUIDFromBytes(
            "airframe/$mine/$carrier/$number/${from.code}/${to.code}/$start".toByteArray()
        )
    return Flight(
        "local-$key",
        carrier,
        number,
        airline.ifBlank { carrier },
        Stop(from, Times(start)),
        Stop(to, Times(end)),
        user = "local",
        owner = if (mine) "" else "Following",
        mine = mine,
        manual = true,
        ticket = Ticket(seat.trim(), note = note),
    )
}

data class Imported(val flights: List<Flight>, val invalid: Int, val duplicates: Int,
    val repeatedHours:Int=0)

object FlightCsv {
    private fun rows(data: String): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        val cells = mutableListOf<String>()
        val buf = StringBuilder()
        var quoted = false
        fun endCell() {
            cells.add(buf.toString())
            buf.clear()
            require(cells.size <= 128) { "Too many CSV columns." }
        }
        fun endRow() {
            endCell()
            if (cells.any { it.isNotBlank() }) rows.add(cells.toList())
            cells.clear()
            require(rows.size <= 20_001) { "Import up to 20,000 trips at a time." }
        }
        var i = 0
        while (i < data.length) {
            val ch = data[i++]
            when {
                ch == '"' && quoted && data.getOrNull(i) == '"' -> {
                    buf.append('"')
                    i++
                }
                ch == '"' -> quoted = !quoted
                quoted -> buf.append(ch)
                ch == ',' -> endCell()
                ch == '\n' -> endRow()
                ch != '\r' -> buf.append(ch)
            }
        }
        require(!quoted) { "This CSV has an unfinished quoted field." }
        if (buf.isNotEmpty() || cells.isNotEmpty()) endRow()
        return rows
    }

    fun parse(reader: Reader, index: AirportIndex, existing: List<Flight>): Imported {
        val data = StringBuilder()
        val buf = CharArray(8192)
        while (true) {
            val n = reader.read(buf)
            if (n < 0) break
            require(data.length + n <= 8 * 1024 * 1024) { "Use a CSV smaller than 8 MB." }
            data.append(buf, 0, n)
        }
        val rows = rows(data.toString().removePrefix("\uFEFF"))
        val header = rows.firstOrNull()?.map { it.trim().lowercase() }.orEmpty()
        require(
            listOf("from", "to").all { it in header } &&
                header.any { it.startsWith("gate departure") }
        ) {
            "Choose an unmodified Flighty CSV with From, To and Gate Departure columns."
        }
        val seen = PersonalItineraries(existing)
        val valid = mutableListOf<Flight>()
        var invalid = 0
        var duplicates = 0
        var repeatedHours = 0
        for (row in rows.drop(1)) {
            var repeated=false
            fun field(vararg keys: String) =
                keys
                    .asSequence()
                    .map { row.getOrNull(header.indexOf(it.lowercase()))?.trim().orEmpty() }
                    .firstOrNull { it.isNotEmpty() }
                    .orEmpty()
            val item =
                runCatching {
                        val from = requireNotNull(index[field("From")])
                        val to = requireNotNull(index[field("To")])
                        fun moment(port:Airport,col:String):Long? {
                            val raw=field(col)
                            if(raw.isBlank())return null
                            return requireNotNull(localInstant(raw,port){repeated=true})
                        }
                        fun time(port: Airport, col: String) =
                            Times(
                                moment(port,"$col (Scheduled)"),
                                actual = moment(port,"$col (Actual)"),
                            )
                        val rawDate=field("Gate Departure (Scheduled)")
                        val day=runCatching{LocalDate.parse(rawDate)}.getOrNull()
                        val dateOnly=day!=null && field("Gate Departure (Actual)","Gate Arrival (Scheduled)",
                            "Gate Arrival (Actual)","Take off (Scheduled)","Take off (Actual)","Landing (Scheduled)","Landing (Actual)").isBlank()
                        val departure = if(dateOnly)Times(requireNotNull(day!!.departureMarker(from)))
                            else time(from, "Gate Departure")
                        val arrival = time(to, "Gate Arrival")
                        val carrier = field("Airline", "Airline Code").uppercase(Locale.US)
                        val num = field("Flight", "Flight Number")
                        val full = if (num.startsWith(carrier, true)) num else carrier + num
                        val flight =
                            manualFlight(
                                full,
                                from,
                                to,
                                requireNotNull(departure.scheduled ?: departure.actual),
                                if(dateOnly)null else requireNotNull(arrival.scheduled ?: arrival.actual),
                                seat = field("Seat"),
                                note = field("Notes").take(4000),
                                airline = field("Airline Name").ifEmpty { carrier },
                            )
                        flight.copy(
                            dep =
                                Stop(
                                    from,
                                    departure,
                                    time(from, "Take off"),
                                    field("Departure Terminal"),
                                    field("Departure Gate"),
                                ),
                            arr =
                                Stop(
                                    to,
                                    arrival,
                                    time(to, "Landing"),
                                    field("Arrival Terminal"),
                                    field("Arrival Gate"),
                                ),
                            equipment =
                                Equipment(
                                    field("Aircraft Type Name", "Aircraft Type"),
                                    field("Tail Number"),
                                ),
                            cancelled =
                                field("Cancelled", "Canceled").lowercase() in
                                    setOf("true", "yes", "1"),
                            ticket =
                                flight.ticket.copy(
                                    cabin =
                                        field("Cabin Class")
                                            .replace('_', ' ')
                                            .lowercase()
                                            .replaceFirstChar { it.uppercase() }
                                ),
                        )
                    }
                    .getOrNull()
            if(repeated)repeatedHours++
            if (item == null) invalid++
            else if (item in seen) duplicates++ else {
                seen.include(item)
                valid.add(item)
            }
        }
        return Imported(valid, invalid, duplicates,repeatedHours)
    }
}

object Sample {
    fun library(index: AirportIndex, clock: Long): Library {
        fun port(code: String) = requireNotNull(index[code])
        val now = clock / MINUTE * MINUTE
        fun sample(
            id: String,
            number: String,
            carrier: String,
            airline: String,
            from: String,
            to: String,
            start: Long,
            minutes: Int,
            model: String,
            tail: String,
            delay: Int = 0,
            friend: String = "",
        ): Flight {
            val end = start + minutes * MINUTE
            val off = delay * MINUTE
            fun time(t: Long, adjust: Long) = Times(t, t + adjust, (t + adjust).takeIf { it < now })
            val arrived = end + off < now
            val atGate = time(start, off)
            return Flight(
                id,
                carrier,
                number,
                airline,
                Stop(
                    port(from),
                    atGate,
                    time(start + 16 * MINUTE, off),
                    "2",
                    "B14",
                    weather = "Mostly sunny",
                    checkInOpen = start - DAY,
                ),
                Stop(
                    port(to),
                    time(end, off),
                    time(end - 12 * MINUTE, off),
                    "4",
                    "B22",
                    weather = "Partly cloudy",
                ),
                user = if (friend.isEmpty()) "sample" else "guest-$friend",
                owner = friend,
                mine = friend.isEmpty(),
                equipment = Equipment(model, tail, "2021-03-08", 5, "US"),
                belt = if (arrived) "5" else "",
                callsign = carrier + number,
                updates =
                    listOfNotNull(
                            Update(
                                minOf(now - MINUTE, start - DAY),
                                "schedule",
                                "Schedule confirmed",
                                "Gate departure",
                                start,
                            ),
                            if (start - 3 * HOUR < now)
                                Update(
                                    start - 3 * HOUR,
                                    "gate",
                                    "Departure gate",
                                    "Terminal 2 · Gate B14",
                                )
                            else null,
                            if (arrived)
                                Update(
                                    end + off,
                                    "status",
                                    "Arrived",
                                    "Baggage claim 5",
                                    end + off,
                                    true,
                                    Phase.ARRIVED,
                                )
                            else null,
                        )
                        .sortedByDescending { it.at },
                ticket = if (friend.isEmpty()) Ticket("12A", "Economy") else Ticket(),
                history = Record(46, 11, 1, 1, 13),
            )
        }
        val start = now - 152 * MINUTE
        val end = start + 334 * MINUTE
        val origin =
            sample(
                "feed",
                "268",
                "AA",
                "American Airlines",
                "LAX",
                "SFO",
                start - 173 * MINUTE,
                93,
                "Airbus A321",
                "N102NN",
                4,
            )
        val crossing =
            sample(
                "coast",
                "16",
                "AA",
                "American Airlines",
                "SFO",
                "JFK",
                start,
                334,
                "Airbus A321",
                "N102NN",
                6,
            )
        val next =
            crossing.copy(
                dep = crossing.dep.copy(terminal = "1", gate = "B23", weather = "Clear · 63°F"),
                arr =
                    crossing.arr.copy(
                        terminal = "8",
                        gate = "38",
                        weather = "Partly cloudy · 46°F",
                        gateTime = Times(end, end - 9 * MINUTE, prediction = end - 11 * MINUTE),
                        runway =
                            Times(
                                end - 12 * MINUTE,
                                end - 23 * MINUTE,
                                prediction = end - 24 * MINUTE,
                            ),
                    ),
                inbound =
                    listOf(
                        Inbound(origin.id, origin.code, origin.dep, origin.arr, origin.equipment)
                    ),
                callsign = "AAL16",
                codeshares = listOf("BA 2462", "IB 4103"),
                ticket = Ticket("8A", "Business"),
                updates =
                    listOf(
                        Update(
                            now - 5 * MINUTE,
                            "schedule",
                            "Gate arrival",
                            "Estimated",
                            end - 9 * MINUTE,
                            true,
                            source = "Airline",
                        ),
                        Update(
                            now - 15 * MINUTE,
                            "prediction",
                            "Landing",
                            "Predicted",
                            end - 24 * MINUTE,
                            true,
                            source = "Prediction",
                        ),
                        Update(
                            start + 22 * MINUTE,
                            "status",
                            "Takeoff",
                            "Runway departure",
                            start + 22 * MINUTE,
                            phase = Phase.EN_ROUTE,
                        ),
                        Update(
                            start + 6 * MINUTE,
                            "status",
                            "Pushed back",
                            "Gate B23",
                            start + 6 * MINUTE,
                            phase = Phase.TAXI_OUT,
                        ),
                        Update(
                            start - 31 * MINUTE,
                            "status",
                            "Boarding started",
                            "Terminal 1 · Gate B23",
                        ),
                        Update(
                            start - 67 * MINUTE,
                            "inbound",
                            "Inbound aircraft arrived",
                            "AA 268 from Los Angeles",
                        ),
                        Update(start - 2 * HOUR, "gate", "Departure gate changed", "B19 → B23"),
                        Update(start - 4 * HOUR, "plan", "Flight plan filed", "SFO → JFK"),
                        Update(
                            start - 11 * HOUR,
                            "tail",
                            "Aircraft assigned",
                            "N102NN · Airbus A321",
                        ),
                        Update(start - DAY, "checkin", "Check-in opened", "American Airlines"),
                    ),
            )
        fun local(code: String, days: Long, h: Int, m: Int): Long {
            val p = port(code)
            return p.local(p.date(now).plusDays(days), LocalTime.of(h, m))
        }
        val london =
            sample(
                    "atlantic",
                    "100",
                    "AA",
                    "American Airlines",
                    "JFK",
                    "LHR",
                    local("JFK", 2, 18, 10),
                    427,
                    "Boeing 777-300ER",
                    "N723AN",
                )
                .let { f ->
                    f.copy(
                        dep = f.dep.copy(terminal = "8", gate = "14"),
                        arr = f.arr.copy(terminal = "3", gate = ""),
                        leaveAt = f.start - 4 * HOUR,
                    )
                }
        val returnFlight =
            sample(
                "return",
                "285",
                "BA",
                "British Airways",
                "LHR",
                "SFO",
                local("LHR", 7, 10, 45),
                670,
                "Airbus A380",
                "G-XLEA",
                24,
            )
        val history =
            listOf(
                    Triple("SFO", "SEA", "AS"),
                    Triple("SEA", "YVR", "AC"),
                    Triple("YVR", "SFO", "UA"),
                    Triple("SFO", "HND", "JL"),
                    Triple("HND", "ICN", "KE"),
                    Triple("ICN", "LAX", "KE"),
                    Triple("LAX", "JFK", "DL"),
                    Triple("JFK", "CDG", "AF"),
                    Triple("CDG", "FCO", "AF"),
                    Triple("FCO", "LHR", "BA"),
                    Triple("LHR", "SFO", "UA"),
                    Triple("SFO", "LAX", "AS"),
                )
                .mapIndexed { i, (a, b, c) ->
                    val name =
                        mapOf(
                            "JL" to "Japan Airlines",
                            "AS" to "Alaska Airlines",
                            "AC" to "Air Canada",
                            "UA" to "United Airlines",
                            "KE" to "Korean Air",
                            "DL" to "Delta Air Lines",
                            "AF" to "Air France",
                            "BA" to "British Airways",
                        )
                    sample(
                        "trip-$i",
                        (320 + i * 7).toString(),
                        c,
                        name.getValue(c),
                        a,
                        b,
                        now - (402L - 36L * i) * DAY,
                        42 + distanceMiles(port(a).pos, port(b).pos) / 8,
                        if (i % 2 == 0) "Boeing 787-9" else "Airbus A320",
                        "N${167+i}AA",
                        listOf(-4, 13, 0, 23, 2, -11, 33, -3, 14, 17, 0, 0)[i],
                    )
                }
        val friends =
            listOf(
                sample(
                    "f1",
                    "34",
                    "AS",
                    "Alaska Airlines",
                    "SEA",
                    "JFK",
                    now - HOUR,
                    324,
                    "Boeing 737-900",
                    "N405AS",
                    0,
                    "Alex",
                ),
                sample(
                    "f2",
                    "905",
                    "UA",
                    "United Airlines",
                    "EWR",
                    "LHR",
                    local("EWR", 1, 19, 15),
                    416,
                    "Boeing 767-300",
                    "N674UA",
                    35,
                    "Sam",
                ),
            )
        val flights = listOf(next, london, returnFlight) + history + friends
        val reports =
            listOf("SFO", "JFK", "LHR", "SEA", "EWR").associateWith { c ->
                AirportReport(
                    port(c),
                    now,
                    if (c == "LHR") "Minor delays" else "Normal operations",
                    "Sample airport conditions for exploring this view.",
                    if (c == "SFO") "Clear · 63°F" else "Partly cloudy · 48°F",
                    "",
                    Ops(174, 18, 2),
                    Ops(153, 21, 1, 1),
                    board =
                        flights.filter { it.from.code == c || it.to.code == c } +
                            if (c == "SFO") listOf(origin) else emptyList(),
                )
            }
        return Library(
            Snapshot(flights, now, "sample"),
            airports = reports,
            favorites = listOf("SFO", "JFK", "LHR"),
        )
    }
}

/** Ignore a late result if a new sync, a local edit or a deletion has superseded its input. */
internal fun Library.mergeDetail(base:Flight,loaded:Flight):Library {
    if(loaded.key!=base.key || loaded.recordId!=base.recordId || loaded.ticket!=base.ticket ||
        loaded.mine!=base.mine || loaded.archived!=base.archived || loaded.manual!=base.manual ||
        loaded.leavePlan!=base.leavePlan || loaded.from.code!=base.from.code || loaded.to.code!=base.to.code ||
        base.updatedAt!=null && (loaded.updatedAt==null || base.updatedAt>loaded.updatedAt))return this
    if(cloud.flights.any{it==base})
        return copy(cloud=cloud.copy(flights=cloud.flights.map{if(it==base)loaded else it}))
    if(local.any{it==base})return copy(local=local.map{if(it==base)loaded else it})
    return this
}
