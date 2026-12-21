package dev.airframe

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * A crew roster or booking can group several legs under one provider id.
 * Require a complete flight number and both ports on each line. Only a
 * connected, ordered itinerary with unambiguous local departure clocks can
 * be looked up automatically. Never copy a line of notes into the journal.
 */
internal object ItineraryEvents {
    private val provisional=Regex("""(?i)\b(?:alternatives?|options?|standby|tentative|unconfirmed|cancell?ed|proposed|example|quote|waitlist(?:ed)?|sample)\b""")
    private val divider=Regex("""[\r\n;|]+""")
    private val itinerary=Regex("""(?i)\b(?:itinerary|roster|flight schedule|connecting flights)\b""")
    private val clock=Regex("""(?i)(?<![a-z0-9:])(\d{1,2}):(\d{2})(?:\s*(am|pm))?(?![a-z0-9:])""")
    private val date=Regex("""(?<!\d)\d{4}-\d\d-\d\d(?!\d)""")
    private val prefix=Regex("""(?i)^(?:flights?|itinerary|crew duty|roster|leg \d+)\s*[:·]\s*""")
    private val number="""(?:[a-z][a-z0-9]|[0-9][a-z]|[a-z]{3})[ \t#\-]{0,3}[0-9]{1,4}[a-z]?"""
    private val complete=Regex("""(?i)^(?:flight\s+)?$number[\s,.·:\-]+[a-z]{3,4}\s*(?:→|➝|⇒|➜|->|/|-|to)\s*[a-z]{3,4}$""")
    private val looksLikeFlight=Regex("""(?i)(?<![a-z0-9])$number(?![a-z0-9])""")
    private val airportPair=Regex("""(?i)(?<![a-z])[a-z]{3,4}\s*(?:→|➝|⇒|➜|->|/|-|to)\s*[a-z]{3,4}(?![a-z])""")

    private data class Leg(val candidate:FlightCandidate,val departure:Long?,val arrival:Long?,val certain:Boolean)

    private fun localTime(match:MatchResult):LocalTime? {
        val h=match.groupValues[1].toIntOrNull()?:return null
        val m=match.groupValues[2].toIntOrNull()?:return null
        val ampm=match.groupValues[3]
        if(m !in 0..59)return null
        if(ampm.isEmpty())return if(h in 0..23)LocalTime.of(h,m) else null
        if(h !in 1..12)return null
        return LocalTime.of(h%12+if(ampm.equals("pm",true))12 else 0,m)
    }

    /** Search in the airport's time zone, including overnight connections
     * and dateline crossings. A repeated local hour needs human review. */
    private fun resolve(port:Airport?,time:LocalTime?,start:Long,end:Long,date:LocalDate?=null):Long? {
        if(port==null || time==null || start>end)return null
        val zone=runCatching{ZoneId.of(port.zoneName)}.getOrNull()?:return null
        val first=Instant.ofEpochMilli(start).atZone(zone).toLocalDate()
        val last=Instant.ofEpochMilli(end).atZone(zone).toLocalDate()
        val results=mutableListOf<Long>()
        var day=first
        while(day<=last){
            if(date==null || day==date){
                val stamp=day.atTime(time)
                val offset=zone.rules.getValidOffsets(stamp).singleOrNull()
                if(offset!=null){
                    val value=stamp.toInstant(offset).toEpochMilli()
                    if(value in start..end)results.add(value)
                }
            }
            day=day.plusDays(1)
        }
        return results.singleOrNull()
    }

    /** Null means the event does not contain a structured group. */
    fun parse(event:DeviceEvent,title:String,notes:String,cue:Boolean,airports:AirportIndex,
              identify:(String)->FlightCandidate?):List<FlightCandidate>? {
        // Some providers put the first leg in the title and the second
        // in a single plain-text note. The title/body boundary is a divider
        // in its own right when both fields contain an airport pair.
        val rowTitle=divider.containsMatchIn(title)
        val firstInTitle=airportPair.containsMatchIn(title)
        if(!cue && !rowTitle && !firstInTitle && !itinerary.containsMatchIn(title))return null
        if(!rowTitle && !divider.containsMatchIn(notes) &&
            (!firstInTitle || !airportPair.containsMatchIn(notes)))return null
        val lines=divider.split("$title\n$notes").map(String::trim).filter(String::isNotBlank).distinct()
        val legs=mutableListOf<Leg>()
        var routeLines=0
        var uncertain=provisional.containsMatchIn(title) || provisional.containsMatchIn(notes)
        for(line in lines){
            val dates=date.findAll(line).toList()
            val times=clock.findAll(line).toList()
            val cleaned=prefix.replaceFirst(date.replace(clock.replace(line," ")," ").trim(),"")
                .trim(' ', '\t','·','-',',',':','•')
            if(!looksLikeFlight.containsMatchIn(cleaned))continue
            if(!airportPair.containsMatchIn(cleaned)){
                uncertain=true
                continue
            }
            routeLines++
            val candidate=identify(cleaned)
            if(candidate==null || candidate.source.from.isBlank() || candidate.source.to.isBlank()){
                uncertain=true
                continue
            }
            val source=candidate.source
            val day=dates.firstOrNull()?.let{runCatching{LocalDate.parse(it.value)}.getOrNull()}
            val depart=resolve(airports[source.from],times.firstOrNull()?.let(::localTime),
                event.start,event.end-1,day)
            val arrive=if(times.size==2 && depart!=null)
                resolve(airports[source.to],localTime(times.last()),depart+1,event.end) else null
            val certain=complete.matches(cleaned) && dates.size<=1 && (dates.isEmpty() || day!=null) &&
                times.size in 1..2 && depart!=null && (times.size==1 || arrive!=null)
            legs.add(Leg(candidate,depart,arrive,certain))
        }
        if(routeLines<2)return null
        // Many invitations repeat the same flight in the subject and the
        // body. Do not turn an ordinary booking into a multi-leg event.
        if(legs.size==routeLines && legs.distinctBy{it.candidate.source}.size==1 &&
            legs.mapNotNull{it.departure}.distinct().size<=1)return null
        val auto=legs.size>=2 && !uncertain && event.notes.length<=EVENT_NOTES_LIMIT &&
            event.title.length<=EVENT_TITLE_LIMIT &&
            legs.all{it.certain} &&
            legs.distinctBy{it.candidate.source.from to it.candidate.source.to}.size==legs.size &&
            legs.zipWithNext().all{(a,b)->
                a.candidate.source.to==b.candidate.source.from &&
                    a.departure!=null && b.departure!=null && a.departure<b.departure &&
                    (a.arrival==null || a.arrival<=b.departure)
            }
        return legs.mapIndexed{index,leg->
            val row=leg.candidate
            val instant=leg.departure?:event.start
            val stop=if(auto)leg.arrival?:legs.getOrNull(index+1)?.departure?:event.end else event.end
            row.copy(source=row.source.copy(time=instant,grouped=true),
                day=airports[row.source.from]?.date(instant)?:row.day,end=stop,automatic=auto,
                leg=ItineraryLeg(event.start,index+1,if(routeLines==legs.size)legs.size else 0,
                    leg.certain && leg.departure!=null),
                previousArrival=legs.getOrNull(index-1)?.arrival,
                nextDeparture=legs.getOrNull(index+1)?.departure)
        }
    }
}
