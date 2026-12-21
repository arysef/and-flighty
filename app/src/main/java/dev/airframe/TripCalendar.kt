package dev.airframe

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs
import kotlinx.serialization.Serializable

/** Calendar selections never move between accounts or phones. Use the provider id AND
 * account identity, since Android providers can reuse ids after an account is removed. */
@Serializable
data class CalendarRef(val id:Long,val account:String,val type:String)

@Serializable
data class CalendarConfig(
    val sources:Set<CalendarRef> = emptySet(),
    val importFlights:Boolean=false,
    val syncDeletions:Boolean=false,
    val target:CalendarRef?=null,
    val exportFlights:Boolean=false,
    val includeFriends:Boolean=false,
    val reservations:Boolean=false,
    val history:Boolean=false,
    // Profiles saved before this switch shipped already scan past events.
    // The picker makes the initial choice explicit on a new setup.
    val includePastImports:Boolean=true,
) {
    val importing get()=importFlights && sources.isNotEmpty()
    val exporting get()=exportFlights && target!=null
    val active get()=importing || exporting
}

internal data class TripCalendar(val ref:CalendarRef,val name:String,val writable:Boolean,val color:Int)
// Retain one extra character in provider reads so the detector can tell
// a complete itinerary from a clipped one without keeping a long email.
internal const val EVENT_TITLE_LIMIT=600
internal const val EVENT_NOTES_LIMIT=2200
internal data class DeviceEvent(
    val id:Long,val calendar:CalendarRef,val title:String,val location:String,val notes:String,
    val start:Long,val end:Long,val zone:String,val allDay:Boolean=false,val repeating:Boolean=false,
    val canceled:Boolean=false,val app:String="",val marker:String="",val free:Boolean=false,
    val endZone:String="",val attendees:Boolean=false,val declined:Boolean=false,
)

@Serializable data class CalendarSource(
    val calendar:CalendarRef,val eventId:Long,val flightCode:String,val time:Long,
    val from:String,val to:String,val crew:Boolean=false,
    val grouped:Boolean=false,
) {
    // Keep the real provider id for source checks and withdrawals. A
    // reliably identified group has one distinct route per calendar leg.
    internal val slot get()=Triple(calendar,eventId,if(grouped)Pair(from,to) else null)
    fun sameEvent(other:CalendarSource)=calendar==other.calendar && eventId==other.eventId
}

@Serializable data class CalendarReceipt(
    val source:CalendarSource,val flightId:String,val membership:String,val scheduled:Long,
    // Timestamp of the account read that proved this addition. An older
    // receipt has no timestamp. Never replace it with a later scan time.
    val confirmedAt:Long=0L,
)

internal data class ConfirmedImport(val flight:Flight,val time:Long)

internal fun Library.latestCalendarImport(config:CalendarConfig):ConfirmedImport? {
    if(!config.importing || cloud.accountId.isBlank() || calendarReceipts.isEmpty())return null
    val owned=visible.asSequence().filter{it.mine && it.user==cloud.accountId}.associateBy{it.id}
    return calendarReceipts.asSequence().filter{it.confirmedAt>0L && it.source.calendar in config.sources}
        .mapNotNull { receipt ->
            val row=owned[receipt.flightId]?.takeIf{it.recordId==receipt.membership}?:return@mapNotNull null
            ConfirmedImport(row,receipt.confirmedAt)
        }.maxByOrNull{it.time}
}

internal fun Library.calendarReceiptsAfter(s:Snapshot):List<CalendarReceipt> {
    if(s.skipped!=0 || s.accountId.isBlank() || s.accountId!=cloud.accountId)return calendarReceipts
    val owned=s.flights.filter{it.user==s.accountId}.associateBy{it.id}
    val keep=calendarReceipts.filter{owned[it.flightId]?.recordId==it.membership}.toMutableList()
    for(write in pendingChanges){
        val edit=write.edit
        val source=edit.calendarSource?:continue
        // A read that found an already-saved flight never transfers deletion rights to a calendar.
        if(!write.attempted || write.problem!=null || edit.kind!=ChangeKind.ADD ||
            cloud.own(edit.id)!=null || !edit.matches(s))continue
        val row=owned[edit.id]?:continue
        if(!row.mine || row.recordId.isBlank() || keep.any{it.flightId==row.id})continue
        keep.add(CalendarReceipt(source,row.id,row.recordId,row.originalStart,s.refreshedAt))
    }
    return keep
}

internal fun CalendarReceipt.canRemove(row:Flight,owner:String):Boolean =
    row.user==owner && row.id==flightId && row.recordId==membership && membership.isNotBlank() &&
        row.mine && !row.archived && !row.manual && !row.random && row.ticket==Ticket() &&
        row.leavePlan==null && row.leaveAt==null && row.originalStart==scheduled

// UI and scan ordering only. Neither the copied receipt nor a pending
// account edit needs the original event text or the order of its lines.
internal data class ItineraryLeg(val start:Long,val number:Int,val total:Int,val hasTime:Boolean)

internal data class FlightCandidate(
    val source:CalendarSource,val query:Lookup.Number,val day:LocalDate,val end:Long,
    val automatic:Boolean=true,val previousArrival:Long?=null,val nextDeparture:Long?=null,
    val leg:ItineraryLeg?=null
) {
    fun matches(row:Flight):Boolean {
        if(row.manual || row.random || row.cancelled ||
            source.from.isNotBlank() && source.from!=row.from.code ||
            source.to.isNotBlank() && source.to!=row.to.code)return false
        val codes=sequenceOf(row.code,row.operatingCode)+row.codeshares.asSequence()
        if(!codes.any { c->(Lookup.parse(c) as? Lookup.Number)?.let{
            it.carrier==query.carrier && it.digits.trimStart('0')==query.digits.trimStart('0')
        }==true })return false
        // Shorter tolerance without a known originating airport, to avoid a multi-stop
        // continuation with the same flight number. Never guess between several valid legs.
        if(source.grouped && (row.originalStart>=end || row.originalEnd<=row.originalStart ||
                previousArrival!=null && row.originalStart<previousArrival ||
                nextDeparture!=null && row.originalEnd>nextDeparture))return false
        val minutes=if(source.from.isBlank() || source.grouped)90L else 180L
        return abs(row.originalStart-source.time)<=minutes*MINUTE &&
            (source.from.isBlank() || row.travelDate==day)
    }
    fun possibleDays():List<LocalDate> {
        if(source.from.isNotBlank())return listOf(day)
        val utc=Instant.ofEpochMilli(source.time).atZone(java.time.ZoneOffset.UTC)
        return buildList{
            add(day)
            add(utc.toLocalDate())
            if(utc.hour<12)add(utc.toLocalDate().minusDays(1))
            if(utc.hour>=10)add(utc.toLocalDate().plusDays(1))
        }.distinct()
    }
}

internal data class ImportPreview(val upcoming:Int,val previous:Int,val inLibrary:Int,val earlierInLibrary:Int) {
    fun total(past:Boolean)=upcoming+if(past)previous else 0
    fun saved(past:Boolean)=inLibrary+if(past)earlierInLibrary else 0
}

internal fun importPreview(events:List<FlightCandidate>,library:Library,at:Long):ImportPreview {
    val own=library.visible.filter{ it.user==library.cloud.accountId || it.user=="saved" }
    val unique=events.asSequence().filter{it.automatic}
        .distinctBy { Triple(it.query.copy(digits=it.query.digits.trimStart('0')),it.source.time,it.source.from) }
    var current=0
    var past=0
    var saved=0
    var savedPast=0
    for(event in unique) {
        val found=own.any(event::matches)
        if(event.end<at){ past++;if(found)savedPast++ }
        else{ current++;if(found)saved++ }
    }
    return ImportPreview(current,past,saved,savedPast)
}

/** Only a flight number and date are used for a schedule search. Titles, calendar identities,
 * meeting descriptions and attendee details never go to the flight service. */
internal class CalendarDetector(private val airports:AirportIndex,carriers:List<Carrier>) {
    private val codes=carriers.map{it.code}.filter{it.isNotEmpty()}.toHashSet()
    private val icao=carriers.filter{it.icao.length==3 && it.code.isNotBlank()}
        .groupBy{it.icao}.mapNotNull{(key,values)->values.singleOrNull()?.let{key to it.code}}.toMap()
    private val airlineByName=carriers.filter{it.name.length>=4 && it.code.length in 2..3}
        .sortedByDescending{it.name.length}
    private val flight=Regex("""(?<![A-Za-z0-9])([A-Z][A-Z0-9]|[0-9][A-Z]|[A-Z]{3})[ \t\-#]{0,3}([0-9]{1,4}[A-Z]?)(?![A-Za-z0-9])""")
    private val air=Regex("""(?i)\b(?:flight|flights|flug|avion|vuelo|vol|voo|airways|airlines|boarding|departing|airline|aéroport|airport|terminal|boarding pass)\b|[✈🛫🛬]""")
    // Leave the destination unconsumed so SEA → MIA → LAX gives two
    // distinct legs. A single event time cannot anchor both of them.
    private val route=Regex("""(?<![A-Za-z])([A-Z]{3,4})\)?\s*(?:[→➝\-/⇒➜]|->|(?i:to|nach|vers))\s*\(?(?=([A-Z]{3,4})(?![A-Za-z]))""")
    private val code=Regex("""(?<![A-Za-z0-9])([A-Z]{3,4})(?![A-Za-z0-9])""")
    private val nameNumber=Regex("""^\s*(?:(?:flight|flug|vuelo|vol)\s*)?[#\- ]*(\d{1,4}[A-Za-z]?)\b""",RegexOption.IGNORE_CASE)
    private val airportTerms=Regex("""(?i)\b(?:gate|terminal|seat|stand|zone|row|claim|baggage|belt|reference|reservation|confirmation|pnr|code|room|booking|boarding group|at|until)\s*[:#\-]?\s*$""")
    private val excluded=Regex("""(?i)\b(?:hotel|parking|airport transfer|shuttle|car rental|meet(?:ing)?|zoom call|pick[- ]?up|drop[- ]?off|reminder|check[- ]?in opens|cancel(?:led|ed)|reschedule(?:d)?|birthday|training|simulation|airport ride|car service|bag drop|lounge|rental car|check[- ]?in deadline|remind|football|class|presentation)\b""")
    // Only explicit duty labels count. An airline's generic mention of its crew, a
    // cabin, pilot name, or a calendar name cannot change the user's travel reason.
    private val duty=Regex("""(?i)\b(?:crew (?:duty|roster|pairing)|(?:flight|cabin) duty|dead[- ]?head(?:ing)?|operating crew)\b""")
    private val role=Regex("""(?im)^(?:role|duty|position|travel reason)\s*[:=]\s*(?:crew|cabin crew|flight deck|pilot|captain|first officer|flight attendant|deadhead|DH)\s*$""")
    // Calendars populated by email can preserve typographic spaces or
    // nonbreaking hyphens. Fold only separators in the bounded local text,
    // including for exclusion rules. Keep role lines and event identity intact.
    private fun text(value:String,limit:Int):String {
        val s=value.take(limit)
        if(s.none{it.code>=0x80})return s
        return buildString(s.length){
            for(c in s)append(when(c){
                '\u00a0',in '\u2000'..'\u200b','\u202f','\u205f','\u2060','\u3000' -> ' '
                in '\u2010'..'\u2014','\u2212' -> '-'
                else -> c
            })
        }
    }
    fun detect(event:DeviceEvent)=bookings(event).singleOrNull()?.takeUnless{it.source.grouped}

    fun bookings(event:DeviceEvent):List<FlightCandidate> {
        if(event.id<=0 || event.allDay || event.canceled || event.declined || event.repeating ||
            event.start<=0 || event.end<=event.start || event.end-event.start>30*HOUR ||
            event.marker.startsWith("airframe://") || event.app.startsWith("dev.airframe.") ||
            event.notes.endsWith("Updated by Airframe"))return emptyList()
        val title=text(event.title,EVENT_TITLE_LIMIT).trim()
        if(title.isBlank() || excluded.containsMatchIn(title))return emptyList()
        val place=text(event.location,320)
        val notes=text(event.notes,EVENT_NOTES_LIMIT)
        val crew=duty.containsMatchIn(title) || role.containsMatchIn(notes)
        ItineraryEvents.parse(event,title,notes,crew || air.containsMatchIn(title),airports){line->
            if(excluded.containsMatchIn(line))null else single(event,line,"","",crew)
        }?.let{return it}
        return listOfNotNull(single(event,title,place,notes,crew))
    }

    private fun single(event:DeviceEvent,title:String,place:String,notes:String,crew:Boolean):FlightCandidate? {
        val headings="$title\n$place"
        val ports=route.findAll(headings.uppercase(Locale.US)).mapNotNull{
            val a=airports[it.groupValues[1]]?.code?:return@mapNotNull null
            val b=airports[it.groupValues[2]]?.code?:return@mapNotNull null
            if(a==b)null else a to b
        }.distinct().toList()
        if(ports.size>1)return null
        val itinerary=ports.singleOrNull()
        val cue=air.containsMatchIn(headings) || itinerary!=null || crew
        val found=mutableSetOf<Lookup.Number>()
        fun hunt(s:String){
            val normalized=if(cue || s==title && title.length<=10)s.uppercase(Locale.US) else s
            for(match in flight.findAll(normalized)){
                val symbol=match.groupValues[1]
                val digits=match.groupValues[2]
                val carrier=icao[symbol]?:symbol
                val i=match.range.first
                if(carrier !in codes || !digits.any{it in '1'..'9'} ||
                    airportTerms.containsMatchIn(normalized.substring(maxOf(0,i-28),i)) ||
                    symbol in listOf("TO","AS","AT","IN","ON","BY","OR","OF","AN","IT","THE","AND","VIA","FOR") &&
                        !s.regionMatches(i,symbol,0,symbol.length,false))continue
                if(symbol.length==3 && airports[symbol]!=null &&
                    (symbol==itinerary?.first || symbol==itinerary?.second))continue
                found.add(Lookup.Number(carrier,digits))
            }
        }
        hunt(title)
        if(found.isEmpty() && cue) {
            hunt(place)
            if(found.isEmpty())hunt(notes)
        }
        if(found.isEmpty() && title.any{it.isDigit()}) {
            for(line in airlineByName){
                val i=title.indexOf(line.name,ignoreCase=true)
                if(i<0)continue
                val after=title.drop(i+line.name.length)
                val number=nameNumber.find(after)?.groupValues?.get(1)?.uppercase(Locale.US)?:continue
                found.add(Lookup.Number(line.code,number))
                break
            }
        }
        val id=found.singleOrNull()?:return null
        val origin=itinerary?.first ?: code.findAll(if(place.trim().length in 3..4)place.uppercase(Locale.US) else place)
            .mapNotNull{airports[it.groupValues[1]]?.code}.distinct().singleOrNull().orEmpty()
        val destination=itinerary?.second.orEmpty()
        val airlineNamed=airlineByName.any{it.code==id.carrier && title.startsWith(it.name,true)}
        val clear=cue || origin.isNotBlank() || airlineNamed
        if(!clear && !title.replace(" ","").equals(id.carrier+id.digits,ignoreCase=true))return null
        val zone=airports[origin]?.zone?:runCatching{ZoneId.of(event.zone)}.getOrNull()?:ZoneId.systemDefault()
        val date=Instant.ofEpochMilli(event.start).atZone(zone).toLocalDate()
        return FlightCandidate(CalendarSource(event.calendar,event.id,id.carrier+" "+id.digits,
            event.start,origin,destination,crew),id,date,event.end,clear)
    }
}

@Serializable
internal data class FlightAppointment(val title:String,val location:String,val body:String,
    val start:Long,val end:Long,val startZone:String,val endZone:String,val free:Boolean) {
    fun sameDetails(e:DeviceEvent)=e.title==title && e.location==location && e.notes==body &&
        start==e.start && end==e.end && startZone==e.zone && endZone==e.endZone && !e.attendees &&
        !e.repeating && !e.allDay && free==e.free
}

internal fun Flight.appointment(reservations:Boolean,at:Long=Long.MAX_VALUE):FlightAppointment? {
    val view=guidance(at)
    val first=view.start
    val last=view.end ?: originalEnd
    if(first<=0 || last<=first || random || view.canceled)return null
    val who=if(!mine && owner.isNotBlank() && owner!="Following")owner+" · " else if(!mine)"Following · " else ""
    val title=who+code+" · "+from.code+" → "+view.code+if(view.diverted)" · Diverted" else ""
    fun summary(p:Stop,tag:String,at:Long)=buildList {
        add(tag+" "+p.airport.name)
        add(p.airport.format(at,"EEE, MMM d · HH:mm z"))
        if(p.terminal.isNotBlank())add(p.terminalLabel)
        if(p.gate.isNotBlank())add("Gate "+p.gate)
    }.joinToString(" · ")
    val body=buildList {
        if(airline.isNotBlank())add(airline)
        add(summary(view.departure,"Depart",first))
        if(view.diverted) {
            add(view.detail+" · "+view.original)
            if(view.end==null)add("The event still ends at the original scheduled time. Arrival unconfirmed.")
        }
        if(view.end!=null && view.arrival!=null)add(summary(view.arrival,"Arrive",last))
        if(view.belt.isNotBlank())add("Baggage claim "+view.belt)
        if(mine && reservations){
            if(ticket.seat.isNotBlank())add("Seat "+ticket.seat)
            if(ticket.booking.isNotBlank())add("Reservation "+ticket.booking)
        }
        add("Updated by Airframe")
    }.joinToString("\n")
    return FlightAppointment(title,from.name,body,first,last,from.zoneName,if(view.end==null)to.zoneName else destination.zoneName,!mine)
}
