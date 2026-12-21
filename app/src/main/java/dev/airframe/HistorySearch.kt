package dev.airframe

import java.text.Normalizer
import java.time.LocalDate
import java.time.Month
import java.time.YearMonth
import java.time.ZoneId
import java.time.Instant
import java.time.format.TextStyle
import java.util.Locale

/** Plain flight numbers remain exact library lookups. Structured history queries
 * stay on the device and only use the traveler's own log, including archived trips. */
internal enum class HistoryRank(val title:String, pattern:String) {
    LONG("Longest flights","longest|most time in the air"),
    SHORT("Shortest flights","shortest"),
    FAR("Farthest flights","farthest|furthest|most miles"),
    DELAY("Most delayed","most delayed|biggest delays?|worst delays?"),
    EARLY("Earliest arrivals","most early|earliest arrivals?"),
    OLDEST("First flights","first flights?|oldest"),
    NEWEST("Latest flights","latest|most recent|last flights?");

    val words=Regex("\\b(?:"+pattern+")\\b")
    fun value(f:Flight):Long?=when(this){
        LONG, SHORT->if(f.dateOnly)null else f.blockMinutes.toLong()
        FAR->(f.kilometers*1000).toLong()
        DELAY,EARLY->f.arrivalDelta?.toLong()
        NEWEST,OLDEST->f.originalStart
    }
    fun metric(f:Flight,km:Boolean)=when(this){
        LONG,SHORT->duration(f.blockMinutes*MINUTE)
        FAR->distanceText(f.kilometers,km)
        DELAY,EARLY->f.arrivalDelta?.let{when{it<0->duration(-it*MINUTE)+" early";it>0->duration(it*MINUTE)+" late";else->"On time"}}.orEmpty()
        else->""
    }
}

internal data class HistoryMatches(val rows:List<Flight>,val rank:HistoryRank?=null,val filtered:Boolean=false)
private val removeMarks=Regex("\\p{M}+")
private val spaces=Regex("\\s+")
private fun String.folded():String = Normalizer.normalize(lowercase(Locale.ROOT),Normalizer.Form.NFD)
    .replace(removeMarks,"").replace('’','\'').trim().replace(spaces," ")
internal val monthNames=buildMap<String,Int>{
    for(month in Month.entries){
        put(month.getDisplayName(TextStyle.FULL,Locale.US).lowercase(Locale.US),month.value)
        put(month.getDisplayName(TextStyle.SHORT,Locale.US).lowercase(Locale.US),month.value)
    }
    put("sept",9)
}
private val datePart=Regex("\\b(?:this year|last year|this month|last month|yesterday|today|(?:19|20)\\d{2}(?:-\\d{2}-\\d{2})?|"+
    monthNames.keys.joinToString("|")+")\\b")
private val dateRange=Regex("\\b(?:since|before|after|in|during|on|through|until)\\s+((?:19|20)\\d{2}(?:-\\d{2}-\\d{2})?)\\b")
private val conditions=mapOf(
    "premium economy" to "Premium economy","premium class" to "Premium economy",
    "business class" to "Business","in business" to "Business",
    "first class" to "First","in first" to "First","economy class" to "Economy",
    "economy" to "Economy","in coach" to "Economy","private jet" to "Private",
)
private val cabinFilter=Regex("\\b(?:"+conditions.keys.joinToString("|")+")\\b")
private val termFilter=Regex("\\b(?:on time|delayed|late|early|cancell?ed|diverted|long[ -]haul|short[ -]haul|"+
    "domestic|international|overnight|red[ -]?eye|window(?: seat)?|middle seat|aisle(?: seat)?|"+
    "for work|for business|for leisure|business trips?|vacation|nonstop|non-stop|manual)\\b")
private val places=Regex("\\b(from|departing|to|arriving in|via|through|connecting in|layover in|on|with|in|flying|aboard|airline|seat|tail|aircraft)\\s+")
private val fillers=Regex("\\b(?:show me|show|find|search|past|my|the|all|which|flights?|trips?|i took|i flew|i had|i was|me|was|were|did i fly|where did i go|class|during|of|and)\\b")
private val searchHints=listOf(cabinFilter,termFilter,datePart,places)
private fun Airport.matchesPlace(name:String,metros:Map<String,MetroArea>):Boolean {
    if(name.length<=3) {
        if(code.equals(name,true) || cityCode.equals(name,true) || country.equals(name,true))return true
        if(code in metros[name.uppercase(Locale.US)]?.airports.orEmpty())return true
        if(name=="uk" && country=="GB" || name=="usa" && country=="US")return true
        return city.folded()==name
    }
    return icao.equals(name,true) || city.folded().contains(name) || this.name.folded().contains(name) ||
        region.folded().contains(name) || country.countryName().folded().contains(name) ||
        metros.values.any{code in it.airports && it.name.folded()==name}
}

private fun Flight.matchesTerm(term:String):Boolean {
    return when(term) {
        "cancelled","canceled" -> cancelled
        "diverted" -> divertedTo!=null
        "on time" -> arrivalDelta==0
        "delayed","late" -> (arrivalDelta?:0)>0
        "early" -> (arrivalDelta?:0)<0
        "long-haul","long haul" -> !dateOnly && originalEnd-originalStart>=6*HOUR
        "short-haul","short haul" -> !dateOnly && originalEnd-originalStart<6*HOUR
        "domestic" -> from.country.isNotBlank() && from.country==destination.country
        "international" -> from.country.isNotBlank() && destination.country.isNotBlank() && from.country!=destination.country
        "overnight" -> !dateOnly && signedDays>0
        "red eye","redeye","red-eye" -> !dateOnly &&
            Instant.ofEpochMilli(start).atZone(from.zone).hour.let{it>=20 || it<5} &&
            Instant.ofEpochMilli(end).atZone(destination.zone).hour<12
        "window","window seat" -> ticket.seatPosition==2
        "aisle","aisle seat" -> ticket.seatPosition==0
        "middle seat" -> ticket.seatPosition==1
        "for work","for business","business trip","business trips" -> ticket.reason==1
        "for leisure","vacation" -> ticket.reason==0
        "as crew","crew flights","crew duty","deadhead" -> crewMode
        "manual" -> manual
        else -> false
    }
}

private data class JourneyTerm(val relation:String,val text:String)

// Search keys never escape the immutable flight that supplied them. Copies
// produced by edits and incoming diversions therefore cannot reuse stale names.
private fun StringBuilder.addKey(value:String) {
    for(c in value)if(c!=' ')append(c.uppercaseChar().lowercaseChar())
}
internal class FlightNeedle(raw:String) {
    val key=buildString{addKey(raw.trim())}
    val date=key.isNotEmpty() && key.all{it.isDigit() || it=='-'}
}

internal class FlightTerms(private val flight:Flight) {
    // Use a delimiter so e.g. the end of a carrier name and the start of a
    // city never create a false positive. Route and flight number are pairs.
    private val compact=with(flight){buildString(192){
        fun field(value:String){if(value.isNotEmpty()){append('\u0000');addKey(value)}}
        addKey(carrier);addKey(number)
        field(operatingCode);field(callsign);field(equipment.tail)
        append('\u0000');addKey(from.code);addKey(to.code)
        field(airline);field(from.city);field(to.city);field(from.name);field(to.name)
        field(owner);field(equipment.model)
        for(code in codeshares)field(code)
        divertedTo?.let {field(it.code);field(it.city);field(it.name)}
    }}
    private val padded=with(flight){buildList{
        fun include(value:String) {
            if('0' !in value)return
            val n=Lookup.parse(value) as? Lookup.Number ?: return
            if(n.digits.startsWith("0"))add(n.carrier+n.digits.trimStart('0'))
        }
        if(number.startsWith("0"))include(carrier+number)
        include(operatingCode)
        for(code in codeshares)include(code)
    }}
    private val date by lazy(LazyThreadSafetyMode.PUBLICATION){flight.travelDate.toString()}
    val words by lazy(LazyThreadSafetyMode.PUBLICATION){with(flight){
        (listOf(code,airline,from.name,from.city,to.city,to.name,from.code,to.code,
            equipment.manufacturer,equipment.model,equipment.name,equipment.tail,equipment.icao,
            equipment.statsName,equipment.iata,ticket.cabin,callsign,destination.code,destination.city)+codeshares)
            .joinToString(" ").folded()
    }}
    fun contains(q:FlightNeedle)= '\u0000' !in q.key &&
        (q.key in compact || (q.date && q.key in date))
    fun hasNumber(number:String)=number in padded
}

// Prepare cheap keys for the full library before folding words. A fast tap
// can still search the current flight during preparation, without a spinner.
internal suspend fun prepareFlightTerms(rows:List<Flight>)=kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default){
    for(i in rows.indices) {
        if(i%64==0)kotlinx.coroutines.yield()
        rows[i].terms
    }
    for(i in rows.indices) {
        if(i%32==0)kotlinx.coroutines.yield()
        rows[i].terms.words
    }
}

private fun Flight.matchesWords(text:String):Boolean =
    matches(text) || text.split(" ").all { it in terms.words }

private fun journeyTerms(text:String):List<JourneyTerm> {
    val cleaned=text.replace(fillers," ").replace(spaces," ").trim()+" "
    val positions=places.findAll(cleaned).toList()
    val parts=mutableListOf<JourneyTerm>()
    fun add(relation:String,s:String) {
        val term=s.trim().removeSuffix(".").trim()
        if(term.isNotEmpty())parts.add(JourneyTerm(relation,term))
    }
    add("",cleaned.take(positions.firstOrNull()?.range?.first?:cleaned.length))
    positions.forEachIndexed { i,item->
        add(item.groupValues[1],cleaned.substring(item.range.last+1,positions.getOrNull(i+1)?.range?.first?:cleaned.length))
    }
    return parts
}

private fun Flight.matchesPart(term:JourneyTerm,metros:Map<String,MetroArea>):Boolean {
    val text=term.text
    return when(term.relation) {
        "from","departing"->from.matchesPlace(text,metros)
        "to","arriving in"->destination.matchesPlace(text,metros)
        "in"->from.matchesPlace(text,metros) || destination.matchesPlace(text,metros) || ticket.cabin.equals(text,true)
        "seat"->ticket.seat.equals(text,true)
        "tail"->equipment.tail.contains(text,true)
        "aircraft"->listOf(equipment.model,equipment.icao,equipment.manufacturer,equipment.statsName)
            .any{it.folded().contains(text)}
        else->matchesWords(text)
    }
}

internal fun historyMatches(
    input:String,rows:List<Flight>,current:Long,
    metros:Map<String,MetroArea> = emptyMap(),transfers:(()->List<Transfer>)?=null,
):HistoryMatches {
    val original=input.trim().take(180)
    if(original.isBlank())return HistoryMatches(rows)
    val number=Lookup.parse(original) as? Lookup.Number
    // A carrier and number have no date grammar. Keep letter suffixes, allow
    // leading zeroes, and include the operating airline for codeshares.
    if(number!=null && !original.isTimePhrase()){
        val digits=number.digits.trimStart('0').ifEmpty{number.digits}
        val plain=number.carrier+digits
        val typed=FlightNeedle(original)
        val shortened=FlightNeedle(plain).takeUnless{it.key==typed.key}
        val hits=rows.filter{f->
            val keys=f.terms
            keys.contains(typed) || shortened!=null && keys.contains(shortened) || keys.hasNumber(plain)
        }
        return HistoryMatches(hits.sortedByDescending{it.start})
    }
    var terms=normalizeWrittenDates(original.folded()).replace(Regex("[?,!]")," ")
        .replace("→"," to ").replace(Regex("\\s+")," ")
    val rank=HistoryRank.entries.firstOrNull{it.words.containsMatchIn(terms)}
    if(rank==null && searchHints.none{it.containsMatchIn(terms)} &&
        !Regex("\\b(?:past|my|flights?|trips?)\\b").containsMatchIn(terms)){
        val typed=FlightNeedle(original)
        val hits=rows.filter{it.terms.contains(typed)}
        val list=if(hits.isEmpty() && original.length>=3){
            val words=terms.split(" ")
            val folded=FlightNeedle(terms)
            rows.filter{f->f.terms.contains(folded) || words.all{it in f.terms.words}}
        } else hits
        return HistoryMatches(list.sortedByDescending{it.start})
    }
    val today=Instant.ofEpochMilli(current).atZone(ZoneId.systemDefault()).toLocalDate()
    if(rank!=null)terms=terms.replace(rank.words," ")
    val cabin=cabinFilter.find(terms)?.let{conditions[it.value]}
    terms=terms.replace(cabinFilter," ")
    val constraints=termFilter.findAll(terms).map{it.value}.toList()
    terms=terms.replace(termFilter," ")
    var year:Int?=null
    var month:Int?=null
    var day:LocalDate?=null
    var firstDate=LocalDate.MIN
    var lastDate=LocalDate.MAX
    for(m in dateRange.findAll(terms)){
        val raw=m.groupValues[1]
        val start=runCatching{if(raw.length==4)LocalDate.of(raw.toInt(),1,1) else LocalDate.parse(raw)}.getOrNull()
            ?:return HistoryMatches(emptyList(),rank,true)
        val end=if(raw.length==4)start.withDayOfYear(start.lengthOfYear()) else start
        when(m.value.substringBefore(' ')){
            "before","until"->lastDate=minOf(lastDate,start.minusDays(1))
            "after"->firstDate=maxOf(firstDate,end.plusDays(1))
            "since"->firstDate=maxOf(firstDate,start)
            "through"->lastDate=minOf(lastDate,end)
            else-> {firstDate=maxOf(firstDate,start);lastDate=minOf(lastDate,end)}
        }
    }
    terms=terms.replace(dateRange," ")
    for(found in datePart.findAll(terms)) {
        when(val d=found.value){
            "today"-> day=today
            "yesterday"-> day=today.minusDays(1)
            "this year"-> year=today.year
            "last year"-> year=today.year-1
            "last month","this month"-> {
                val part=YearMonth.from(today).minusMonths(if(d=="this month")0L else 1L)
                year=part.year
                month=part.monthValue
            }
            in monthNames->month=monthNames[d]
            else -> if(d.length==4)year=d.toInt() else day=runCatching{LocalDate.parse(d)}.getOrNull()
                ?:return HistoryMatches(emptyList(),rank,true)
        }
    }
    terms=terms.replace(datePart," ")
    val parts=journeyTerms(terms)
    val via=parts.firstOrNull{it.relation in setOf("via","through","connecting in","layover in")}
    val nonStop=constraints.any{it=="non-stop" || it=="nonstop"}
    val otherConstraints=constraints.filterNot{it=="non-stop" || it=="nonstop"}
    val from=parts.firstOrNull{it.relation=="from" || it.relation=="departing"}
    val to=parts.firstOrNull{it.relation=="to" || it.relation=="arriving in"}
    val filter=if(via!=null)parts.filterNot{it==from || it==via || it==to} else parts
    val history=rows.filter{it.mine && it.inLog && !it.sharedTraveler && it.isPast(current)}
    val connectionKeys=if(via!=null || nonStop){
        val all=transfers?.invoke() ?: Library(local=history,cloud=Snapshot(metros=metros)).transfers
        all.filter{t->
            t.arrival.mine && t.departure.mine && t.valid &&
                (via==null || ((t.arrival.destination.matchesPlace(via.text,metros) ||
                    t.departure.from.matchesPlace(via.text,metros)) &&
                    (from==null || t.arrival.matchesPart(from,metros)) &&
                    (to==null || t.departure.matchesPart(to,metros))))
        }.flatMapTo(hashSetOf()){listOf(it.arrival.key,it.departure.key)}
    } else emptySet()
    val includeCanceled=constraints.any{it in setOf("cancelled","canceled")}
    val results=history.filter { f->
        val d=f.travelDate
        (includeCanceled || !f.cancelled) &&
            (year==null || d.year==year) && (month==null || d.monthValue==month) &&
            (day==null || d==day) && d>=firstDate && d<=lastDate &&
            (cabin==null || cabin.equals(f.ticket.cabin,true)) &&
            otherConstraints.all{f.matchesTerm(it)} && filter.all{f.matchesPart(it,metros)} &&
            (via==null || f.key in connectionKeys) && (!nonStop || f.key !in connectionKeys) &&
            (rank==null || rank.value(f)!=null)
    }
    val byDate=compareByDescending<Flight>{it.originalStart}
    val sorted=if(rank==null)results.sortedWith(byDate) else {
        val byMetric=compareBy<Flight>{rank.value(it)}
        val order=if(rank==HistoryRank.SHORT || rank==HistoryRank.OLDEST || rank==HistoryRank.EARLY)
            byMetric else byMetric.reversed()
        results.sortedWith(order.then(byDate))
    }
    return HistoryMatches(sorted,rank,true)
}

fun smartSearch(input:String, rows:List<Flight>, current:Long):List<Flight> =
    historyMatches(input,rows,current).rows
