package dev.airframe

import java.io.InputStream
import java.time.*
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.*
import kotlinx.serialization.Serializable

const val MINUTE = 60_000L
const val HOUR = 60 * MINUTE
const val DAY = 24 * HOUR

@Serializable data class Point(val lat: Double, val lon: Double)

@Serializable
data class Airport(
    val code: String,
    val city: String,
    val name: String,
    val country: String,
    val pos: Point?,
    val zoneName: String,
    val id: String = "",
    val icao: String = "",
    val website:String="",
    val region:String="",
    val cityCode:String="",
    val schengen:Boolean=false,
) {
    val zone: ZoneId
        get() = runCatching { ZoneId.of(zoneName) }.getOrDefault(ZoneOffset.UTC)

    fun date(t: Long) = Instant.ofEpochMilli(t).atZone(zone).toLocalDate()

    fun format(ms: Long?, pattern: String): String =
        if (ms == null) "—"
        else
            Instant.ofEpochMilli(ms)
                .atZone(zone)
                .format(DateTimeFormatter.ofPattern(pattern, Locale.US))

    fun clock(ms: Long?, clock24: Boolean = false) = format(ms, if (clock24) "HH:mm" else "h:mm a")

    fun local(date: LocalDate, time: LocalTime): Long =
        date.atTime(time).atZone(zone).toInstant().toEpochMilli()
}

private val searchMarks=Regex("\\p{M}+")
internal fun String.searchTerm():String {
    val upper=trim().uppercase(Locale.ROOT)
    if(upper.all{it.code<128})return upper
    return java.text.Normalizer.normalize(upper,java.text.Normalizer.Form.NFD).replace(searchMarks,"")
        .replace("Ø","O").replace("Ł","L").replace("Æ","AE").replace("Đ","D")
}
class AirportIndex(private val byCode: Map<String, Airport>) {
    constructor(
        input: InputStream
    ) : this(
        input.bufferedReader().useLines { lines ->
            lines
                .map { row ->
                    val a = row.split('\t')
                    Airport(
                        a[0],
                        a[1],
                        a[2],
                        a[3],
                        Point(a[4].toDouble(), a[5].toDouble()),
                        a[6],
                        icao = a.getOrNull(7).orEmpty(),
                    )
                }
                .associateBy(Airport::code)
        }
    )

    val size
        get() = byCode.size

    // One airport may be named by an IATA or an ICAO designator. A four-letter
    // code is only an alias where the directory identifies exactly one airport.
    private val icao by lazy {
        byCode.values.filter{it.icao.length==4}.groupBy{it.icao.uppercase(Locale.ROOT)}
            .mapNotNull{(code,ports)->ports.singleOrNull()?.let{code to it}}.toMap()
    }
    operator fun get(raw: String): Airport? {
        val code=raw.trim().uppercase(Locale.ROOT)
        return byCode[code] ?: if(code.length==4)icao[code] else null
    }
    internal fun supplemented(extra:Map<String,Airport>):AirportIndex =
        if(extra.isEmpty())this else AirportIndex(byCode+extra)

    // Android addresses lack an IANA zone. Use the directory only where
    // nearby airports agree, leaving boundary cases unspecified.
    internal fun localize(place:PlanPlace):PlanPlace {
        val p=Point(place.latitude,place.longitude)
        val nearby=byCode.values.filter{airport->
            airport.pos!=null && kotlin.math.abs(p.lat-airport.pos.lat)<.86 &&
                distanceMiles(p,airport.pos)<=50
        }
        val countries=nearby.map{it.country}.filter{it.length==2}.distinct()
        val country=place.country.ifBlank{countries.singleOrNull().orEmpty()}
        val zones=nearby.filter{country.isBlank() || it.country==country}.map{it.zoneName}
            .filter{it.isNotBlank()}.distinct()
        return place.copy(zone=place.zone.ifBlank{zones.singleOrNull().orEmpty()},country=country,
            quality=if(place.quality==0)1 else place.quality)
    }

    internal fun around(center:Point,radius:Int):List<Airport> =
        byCode.values.filter{it.pos!=null && abs(it.pos.lat-center.lat)<=radius/65.0+0.1 &&
            distanceMiles(center,it.pos)<=radius && it.city.isNotBlank()}.distinctBy{it.city}

    private class SearchRow(val airport:Airport) {
        val city=airport.city.searchTerm()
        val name=airport.name.searchTerm()
    }
    private val directory by lazy { byCode.values.map(::SearchRow) }
    internal fun warmSearch() { directory.size }

    fun search(query: String, limit: Int = 24): List<Airport> {
        val term=query.searchTerm()
        if(term.isEmpty() || limit<=0)return emptyList()
        // Keep the original catalog order within each rank. Bound every bucket
        // even for a single letter that occurs in thousands of airport names.
        val result=ArrayList<Airport>(minOf(limit,byCode.size))
        byCode[term]?.let{result.add(it)}
        if(result.size==limit)return result
        val groups=Array(4){ArrayList<Airport>()}
        for(row in directory) {
            val airport=row.airport
            if(airport.code==term)continue
            val rank=when{
                airport.icao.equals(term,true) || row.city==term->0
                airport.code.startsWith(term)->1
                airport.icao.startsWith(term,true) || row.city.startsWith(term)->2
                row.name.contains(term) || row.city.contains(term)->3
                else->continue
            }
            if(groups[rank].size<limit)groups[rank].add(airport)
        }
        for(group in groups)for(airport in group){
            result.add(airport)
            if(result.size==limit)return result
        }
        return result
    }
}

@Serializable
data class Times(
    val scheduled: Long? = null,
    val estimate: Long? = null,
    val actual: Long? = null,
    val prediction: Long? = null,
    val initial: Long? = null,
) {
    val official
        get() = actual ?: estimate ?: scheduled

    val best
        get() = actual ?: estimate ?: prediction ?: scheduled

    val delta: Int?
        get() = diffMinutes(scheduled, actual ?: estimate)

    /** For a displayed clock only. A prediction is never a recorded delay. */
    internal val liveDelta: Int?
        get() = diffMinutes(scheduled, actual ?: estimate ?: prediction)
    internal val predictedOnly: Boolean
        get() = actual==null && estimate==null && prediction!=null
}

fun diffMinutes(a: Long?, b: Long?) =
    if (a == null || b == null) null else ((b - a) / MINUTE).toInt()

@Serializable
data class Stop(
    val airport: Airport,
    val gateTime: Times,
    val runway: Times = Times(),
    val terminal: String = "",
    val gate: String = "",
    val predictedGate: String = "",
    val weather: String = "",
    val checkInOpen: Long? = null,
    val checkInClose: Long? = null,
    val boarding: String = "",
    val atcSlot: Long? = null,
    val gateRange: String = "",
    val concourse: String = "",
    val temperatureC: Int? = null,
    val weatherNight: Boolean = false,
    val weatherUpdated: Long? = null,
    val warnings: List<String> = emptyList(),
    val airportDelay: Int? = null,
    val delayExpires: Long? = null,
    val boardingUpdated:Long? = null,
    val delayReason:String = "",
    val delayUpdated:Long? = null,
)

internal val Stop.boardingUrgent get()=boarding=="Gate closed" || boarding=="Last call"

internal fun Stop.boardingTime(at:Long,clock24:Boolean):String? {
    val stamp=boardingUpdated?.takeIf{it<=at && boarding.isNotBlank()} ?: return null
    val day=if(airport.date(stamp)==airport.date(at))"" else airport.format(stamp,"MMM d")+", "
    return day+airport.clock(stamp,clock24)+" "+airport.format(stamp,"z")
}

internal fun Stop.boardingReport(at:Long,clock24:Boolean):String =
    boardingTime(at,clock24)?.let{boarding+" · "+it} ?: boarding

internal fun Flight.urgentBoarding(at:Long):String? {
    if(!dep.boardingUrgent)return null
    val state=phase(at)
    return dep.boarding.takeIf{state==Phase.SCHEDULED || state==Phase.BOARDING}
}

@Serializable
data class Equipment(
    val model: String = "",
    val tail: String = "",
    val firstFlight: String = "",
    val age: Int = 0,
    val registrationCountry: String = "",
    val name: String = "",
    val manufacturer: String = "",
    val icao: String = "",
    val statsName: String = "",
    val rangeKm: Int? = null,
    val cruisingSpeed: Int? = null,
    val modelId:String = "",
    val iata:String = "",
)

internal const val CREW_REASON = 2
internal val Flight.crewMode get() = ticket.reason == CREW_REASON

@Serializable
data class Ticket(
    val seat: String = "",
    val cabin: String = "",
    val note: String = "",
    val booking: String = "",
    val seatPosition: Int? = null,
    val reason: Int? = null,
    val unknownCabin: Int? = null,
)

@Serializable
data class Inbound(
    val id: String,
    val number: String,
    val departure: Stop,
    val arrival: Stop,
    val equipment: Equipment = Equipment(),
    val cancelled: Boolean = false,
    val divertedTo: Airport? = null,
)

@Serializable
data class Update(
    val at: Long,
    val kind: String,
    val title: String,
    val body: String = "",
    val valueTime: Long? = null,
    val atDestination: Boolean = false,
    val phase: Phase? = null,
    val source: String = "",
) {
    val signature
        get() =
            listOf(
                    at.toString(),
                    kind,
                    title,
                    body,
                    valueTime?.toString().orEmpty(),
                    phase?.name.orEmpty(),
                    atDestination.toString(),
                    source,
                )
                .joinToString("\u001f")
}

@Serializable
enum class Phase(val label: String) {
    SCHEDULED("Scheduled"),
    BOARDING("Boarding"),
    TAXI_OUT("Taxiing out"),
    EN_ROUTE("In the air"),
    TAXI_IN("Taxiing in"),
    ARRIVED("Arrived"),
    CANCELLED("Cancelled"),
    DIVERTED("Diverted"),
    UNCONFIRMED("No final status");

    val flying
        get() = this == EN_ROUTE || this == TAXI_IN || this == TAXI_OUT
}

@Serializable
data class Record(
    val onTime: Int = 0,
    val late: Int = 0,
    val cancelled: Int = 0,
    val diverted: Int = 0,
    val mean: Int? = null,
    val early: Int? = null,
    val late15: Int? = null,
    val late30: Int? = null,
    val late45: Int? = null,
) {
    val total
        get() = onTime + late + cancelled + diverted

    val percent
        get() = if (total > 0) (100.0 * onTime / total).roundToInt() else null
}

@Serializable
data class Flight(
    val id: String,
    val carrier: String,
    val number: String,
    val airline: String,
    val dep: Stop,
    val arr: Stop,
    val user: String = "",
    val owner: String = "",
    val mine: Boolean = true,
    val archived: Boolean = false,
    val cancelled: Boolean = false,
    val manual: Boolean = false,
    val divertedTo: Airport? = null,
    val equipment: Equipment = Equipment(),
    val belt: String = "",
    val callsign: String = "",
    val codeshares: List<String> = emptyList(),
    val inbound: List<Inbound> = emptyList(),
    val updates: List<Update> = emptyList(),
    val ticket: Ticket = Ticket(),
    val history: Record? = null,
    val notices: List<String> = emptyList(),
    val leaveAt: Long? = null,
    val milesOverride: Int? = null,
    val updatedAt: Long? = null,
    val recordId: String = "",
    val distanceKm: Int? = null,
    val random: Boolean = false,
    val originalId: String = "",
    val importSource: Int? = null,
    val carrierId: String = "",
    val sharingUrl: String = "",
    val leavePlan: SavedLeavePlan? = null,
    val operatingCode:String = "",
    val sharedTraveler:Boolean=false,
    val addedAt:Long?=null,
    // Time this individual flight was checked between full account reads.
    val checkedAt:Long=0L,
    @kotlinx.serialization.Transient internal val archivedFromArrivals:Boolean=false,
    val operations:List<FlightNotice> = emptyList(),
) {
    /** An archived account flight is off the active map, but still part of the logbook. */
    val inLog get() = !random && (!archived || recordId.isNotEmpty() || archivedFromArrivals)
    val key
        get() = user + "|" + id

    val code
        get() =
            listOf(carrier, number)
                .filter { it.isNotBlank() }
                .joinToString(" ")
                .ifBlank { "Manual flight" }

    val from
        get() = dep.airport

    val to
        get() = arr.airport

    val start
        get() = dep.gateTime.best ?: dep.runway.best ?: 0L

    val end
        get() = arr.gateTime.best ?: arr.runway.best ?: start

    val originalStart
        get() = dep.gateTime.scheduled ?: start

    val originalEnd
        get() = arr.gateTime.scheduled ?: end

    val travelDate
        get() = from.date(originalStart)

    // A date-only log entry uses the first instant in its departure zone as
    // a sorting key. Never turn that key into a clock or a zero-length trip.
    val dateOnly get() = manual && arr.gateTime.best==null && arr.runway.best==null
    val signedDays
        get() = if(dateOnly)0 else ChronoUnit.DAYS.between(from.date(start), destination.date(end)).toInt()

    val miles
        get() = distanceKm?.let { (it / 1.609344).roundToInt() }
            ?: milesOverride ?: distanceMiles(from.pos, (divertedTo ?: to).pos)

    val kilometers get() = distanceKm?.toDouble() ?: (miles * 1.609344)

    val blockMinutes
        get() = ((end - start).coerceAtLeast(0L) / MINUTE).toInt()

    fun phase(now: Long): Phase {
        if (cancelled) return Phase.CANCELLED
        val explicit =
            updates
                .asSequence()
                .filter { it.at <= now && it.phase != null }
                .maxByOrNull { it.at }
                ?.phase
        if (explicit == Phase.CANCELLED) return explicit
        if (divertedTo != null && divertedTo.code != to.code || explicit == Phase.DIVERTED)
            return Phase.DIVERTED
        if ((arr.gateTime.actual ?: Long.MAX_VALUE) <= now) return Phase.ARRIVED
        if ((arr.runway.actual ?: Long.MAX_VALUE) <= now || explicit == Phase.TAXI_IN)
            return Phase.TAXI_IN
        if (explicit == Phase.ARRIVED) return Phase.ARRIVED
        if ((dep.runway.actual ?: Long.MAX_VALUE) <= now || explicit == Phase.EN_ROUTE)
            return Phase.EN_ROUTE
        if ((dep.gateTime.actual ?: Long.MAX_VALUE) <= now || explicit == Phase.TAXI_OUT)
            return Phase.TAXI_OUT
        if (now > end) return Phase.UNCONFIRMED
        if (dep.boarding == "Boarding" || dep.boarding == "Last call") return Phase.BOARDING
        return Phase.SCHEDULED
    }

    fun isPast(now: Long): Boolean {
        val state = phase(now)
        if(state==Phase.DIVERTED) {
            // A diversion can remain airborne well after the scheduled arrival.
            val arrived=arr.gateTime.actual
            return if(arrived!=null)arrived<=now else now>end && now-end>6*HOUR
        }
        return state == Phase.ARRIVED || (end < now && (!state.flying || now - end > 6 * HOUR))
    }

    fun progress(now: Long): Float {
        val a = dep.runway.actual ?: start
        val b = arr.runway.best ?: end
        return when (phase(now)) {
            Phase.ARRIVED,
            Phase.TAXI_IN -> 1f
            Phase.EN_ROUTE ->
                if (b > a) ((now - a).toDouble() / (b - a)).toFloat().coerceIn(0f, 0.99f) else 0f
            else -> 0f
        }
    }

    fun status(now: Long): String {
        val state = phase(now)
        pendingReport(now,state)?.let{return it.title}
        val gate = dep.gateTime.asOf(now)
        val delta = gate.liveDelta ?: 0
        return when {
            state == Phase.EN_ROUTE -> {
                val landing=arr.runway.asOf(now).best
                val due=landing ?: arr.gateTime.asOf(now).best ?: return state.label
                val verb=if(landing!=null)"Lands" else "Arrives"
                when {
                    due<=now -> state.label
                    due-now<MINUTE -> "$verb now"
                    else -> "$verb in "+duration(due-now)
                }
            }
            state == Phase.DIVERTED && divertedTo != null -> "Diverted to " + divertedTo.code
            (state==Phase.SCHEDULED || state==Phase.BOARDING) && dep.boarding.isNotBlank() -> dep.boarding
            state == Phase.SCHEDULED && gate.predictedOnly && delta != 0 ->
                "Predicted "+duration(kotlin.math.abs(delta)*MINUTE)+(if(delta>0)" late" else " early")
            state == Phase.SCHEDULED && delta > 0 -> "Delayed " + duration(delta * MINUTE)
            state == Phase.SCHEDULED && delta < 0 -> duration(-delta * MINUTE) + " early"
            state == Phase.SCHEDULED && dep.gateTime.estimate != null -> "On time"
            else -> state.label
        }
    }

    internal val terms by lazy(LazyThreadSafetyMode.PUBLICATION){FlightTerms(this)}
    fun matches(query:String)=terms.contains(FlightNeedle(query))
}

@Serializable
data class Connection(
    val user: String,
    val first: String,
    val second: String,
    val minimum: Int?,
    val steps: List<String>,
    val id:String="",
    val airport:String="",
    val rangeMin:Int?=null,
    val rangeMax:Int?=null,
    val relaxedMin:Int?=null,
    val stages:List<TransferStage> = emptyList(),
    val preparing:Boolean=false,
    val updated:Long?=null,
)

@Serializable
data class Carrier(
    val id: String,
    val code: String,
    val name: String,
    val icao: String="",
    val callsign: String="",
    val phone: String="",
    val website: String="",
    val twitter: String="",
    val facebook: String="",
    val alliance: String="",
)

@Serializable
data class Snapshot(
    val flights: List<Flight> = emptyList(),
    val refreshedAt: Long = 0,
    val accountId: String = "",
    val airportIds: Map<String, String> = emptyMap(),
    val carriers: List<Carrier> = emptyList(),
    val connections: List<Connection> = emptyList(),
    val skipped: Int = 0,
    val activeAccess: Boolean = false,
    val accessUntil: Long? = null,
    val initial: String = "",
    val stars:Map<String,AirportFavorite> = emptyMap(),
    val displayName:String="",
    val friends:List<TravelFriend> = emptyList(),
    val profile:TravellerProfile = TravellerProfile(),
    val metros:Map<String,MetroArea> = emptyMap(),
    val forwarding:List<ForwardingAddress> = emptyList(),
    val tripit:List<TripLink> = emptyList(),
    val additionalAirports:Map<String,Airport> = emptyMap(),
    val hasAirportCatalog:Boolean=false,
    val hasAirlineCatalog:Boolean=false,
    val aircraft:Map<String,Equipment> = emptyMap(),
    val suggestedAirlines:List<String> = emptyList(),
    val suggestedAirports:List<String> = emptyList(),
    val memberSince:Long?=null,
)

@Serializable
data class Ops(
    val on: Int = 0,
    val delayed: Int = 0,
    val cancelled: Int = 0,
    val diverted: Int = 0,
) {
    val total
        get() = on + delayed + cancelled + diverted
}

@Serializable
data class AirportReport(
    val airport: Airport,
    val updated: Long,
    val title: String = "",
    val body: String = "",
    val weather: String = "",
    val metar: String = "",
    val departures: Ops = Ops(),
    val arrivals: Ops = Ops(),
    val observations: List<String> = emptyList(),
    val board: List<Flight> = emptyList(),
    val details: DetailedAirport? = null,
)

@Serializable
data class Stats(
    val flights: Int,
    val miles: Long,
    val minutes: Long,
    val airports: Set<String>,
    val countries: Set<String>,
    val airlines: Map<String, Int>,
    val delayMinutes: Int,
    val aircraft: Map<String, Int>,
    val kilometers: Long = (miles * 1.609344).roundToLong(),
)

fun summarize(flights: List<Flight>, now: Long,member:String?=null): Stats {
    val actual =
        flights.filter {
            it.forPassenger(member) &&
                it.inHistory(now) &&
                !it.cancelled &&
                it.phase(now) != Phase.CANCELLED
        }
    val airports = actual.flatMap { listOf(it.from, it.divertedTo ?: it.to) }
    return Stats(
        actual.size,
        (actual.sumOf { it.kilometers } / 1.609344).roundToLong(),
        actual.sumOf { it.blockMinutes.toLong() },
        airports.map { it.code }.toSet(),
        airports.map { it.country }.filter { it.isNotBlank() }.toSet(),
        actual
            .map { it.airline.ifBlank { it.carrier } }
            .filter { it.isNotBlank() }
            .groupingBy { it }
            .eachCount(),
        actual.sumOf {
            (it.arrivalDelta ?: 0).coerceAtLeast(0)
        },
        actual.map { it.equipment.model }.filter { it.isNotBlank() }.groupingBy { it }.eachCount(),
        actual.sumOf { it.kilometers }.roundToLong(),
    )
}

fun duration(ms: Long): String {
    val mins = (ms / MINUTE).coerceAtLeast(0)
    return if (mins < 60) "${mins}m"
    else if (mins % 60 == 0L) "${mins/60}h" else "${mins/60}h ${mins%60}m"
}

fun distanceMiles(a: Point?, b: Point?): Int {
    if (a == null || b == null) return 0
    val dLat = Math.toRadians(b.lat - a.lat)
    val dLon = Math.toRadians(b.lon - a.lon)
    val k =
        sin(dLat / 2).pow(2) +
            cos(Math.toRadians(a.lat)) * cos(Math.toRadians(b.lat)) * sin(dLon / 2).pow(2)
    return (3958.76 * 2 * asin(sqrt(k.coerceIn(0.0, 1.0)))).roundToInt()
}

fun Long.usNumber() = String.format(Locale.US, "%,d", this)

fun Int.usNumber() = toLong().usNumber()

fun countryFlag(code: String): String {
    if (code.length != 2 || code.any { it !in 'A'..'Z' }) return ""
    return code.map { String(Character.toChars(0x1F1E6 + (it - 'A'))) }.joinToString("")
}

fun relativeDate(date: LocalDate, localToday: LocalDate): String =
    when (date) {
        localToday -> "Today"
        localToday.plusDays(1) -> "Tomorrow"
        localToday.minusDays(1) -> "Yesterday"
        else ->
            date.format(
                DateTimeFormatter.ofPattern(
                    if (date.year == localToday.year) "EEE, MMM d" else "MMM d, yyyy",
                    Locale.US,
                )
            )
    }

internal fun Int.flightCountText()=if(this==1)"1 flight" else usNumber()+" flights"
