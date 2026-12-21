package dev.airframe

import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import kotlinx.serialization.Serializable

/** Look up city groups from the account directory, including groups whose IATA code
 * also names an individual airport. Keep the selected kind through navigation. */
@Serializable
data class MetroArea(
    val code:String,val name:String,val country:String,val airports:List<String>,val count:Int,val rank:Int,
)

private val timePhrase=Regex("""(?i)^(?:in|on|during|since|until|before|after|through|jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)\s+(?:19|20)\d{2}$""")
internal fun String.isTimePhrase()=timePhrase.matches(trim())

internal class SearchCatalog(private val data:Snapshot,private val index:AirportIndex) {
    private val byRoute=Regex("""^([A-Z]{3,4})\s+TO\s+([A-Z]{3,4})$""")
    private val separators=Regex("""\s*(?:[➝→–—/]|->)\s*""")
    private val byFlight=Regex("""^(.+?)\s+(?:FLIGHT\s+)?#?(\d{1,5}[A-Z]?)$""")
    private val known=data.carriers.filter{it.code.isNotBlank()}
    private val byIata=known.groupBy{it.code}
    private val byIcao=known.filter{it.icao.length==3}.groupBy{it.icao}
    private val byName=known.groupBy{it.name.uppercase(Locale.US)}
    private val metro=data.metros
    fun carrier(code:String)=byIata[code]?.firstOrNull()
    fun carrierName(code:String,saved:List<Flight>)=carrier(code)?.name?.takeIf{it.isNotBlank()}
        ?:saved.firstOrNull{it.carrier==code}?.airline?.takeIf{it.isNotBlank()}?:code
    fun airlineCodes(code:String)=listOfNotNull(code,carrier(code)?.icao?.takeIf{it.isNotBlank() && it!=code})
        .joinToString(" · ")
    fun airlines(input:String):List<Carrier> {
        val q=input.trim()
        if(q.isEmpty())return emptyList()
        return known.asSequence().mapNotNull{line->
            val score=when {
                line.code.equals(q,true) || line.icao.equals(q,true)->0
                line.name.startsWith(q,true)->1
                line.code.startsWith(q,true)->2
                line.icao.startsWith(q,true) || line.name.contains(q,true)->3
                else->return@mapNotNull null
            }
            score to line
        }.sortedBy{it.first}.map{it.second}.distinctBy{it.code}.take(9).toList()
    }
    fun cities(input:String):List<MetroArea> {
        val q=input.trim()
        if(q.length<2)return emptyList()
        return metro.values.filter{it.name.startsWith(q,true) || it.code.startsWith(q,true)}.sortedWith(
            compareByDescending<MetroArea>{it.code.equals(q,true) || it.name.equals(q,true)}
                .thenByDescending{it.rank}.thenBy{it.name}).take(5)
    }
    fun metroOnly(code:String)=code in metro && code !in data.airportIds && index[code]==null
    fun zone(code:String,city:Boolean):ZoneId? =
        if(city)metro[code]?.airports?.firstNotNullOfOrNull{index[it]?.zone} else index[code]?.zone
    fun detect(input:String):Lookup? {
        val s=input.trim().uppercase(Locale.US)
        if(s.isEmpty() || input.isTimePhrase())return null
        val id=Lookup.parse(s.replace(byRoute,"$1 $2").replace(separators," ").replace("#",""))
        if(id is Lookup.Number)return id.copy(carrier=standardCode(id.carrier))
        if(id is Lookup.Route) {
            fun canonical(code:String):String?=when{
                code in data.airportIds || code in metro->code
                else->index[code]?.code
            }
            val from=canonical(id.from)?:return null
            val to=canonical(id.to)?:return null
            if(from==to)return null
            if(input.none{!it.isLetter()} && index.search(s,3).any{it.city.equals(s,true)})return null
            return Lookup.Route(from,to,metroOnly(from),metroOnly(to))
        }
        val named=byFlight.matchEntire(s)?:return null
        val code=byName[named.groupValues[1]]?.singleOrNull()?.code?:return null
        return Lookup.Number(code,named.groupValues[2])
    }
    private fun standardCode(code:String)=if(code.length==3 && code !in byIata)
        byIcao[code]?.singleOrNull()?.code?:code else code

    fun supportsRoute(query:Lookup):Boolean {
        if(query !is Lookup.Route)return true
        fun known(code:String,city:Boolean)=if(city)code in metro else !data.airportIds[code].isNullOrBlank()
        return known(query.from,query.fromCity) && known(query.to,query.toCity)
    }
    fun matches(query:Lookup,f:Flight):Boolean {
        fun includes(code:String,city:Boolean,a:Airport)=
            if(city)metro[code]?.airports?.contains(a.code)==true else a.code==code
        return when(query) {
            is Lookup.Route->includes(query.from,query.fromCity,f.from) &&
                (includes(query.to,query.toCity,f.to) || f.divertedTo?.let{includes(query.to,query.toCity,it)}==true)
            is Lookup.Number->(sequenceOf(f.code,f.operatingCode)+f.codeshares.asSequence()).any{value->
                val n=Lookup.parse(value) as? Lookup.Number
                n!=null && standardCode(n.carrier)==standardCode(query.carrier) &&
                    n.digits.trimStart('0')==query.digits.trimStart('0')
            }
        }
    }
    fun saved(query:Lookup,day:LocalDate,rows:List<Flight>):List<Flight> =
        rows.filter{it.travelDate==day && matches(query,it)}.sortedBy{it.originalStart}
}

internal fun numberOnly(value:String,carrier:String):String {
    val n=value.trim().uppercase(Locale.US).replace(Regex("""[\s#\-]"""),"")
    return n.removePrefix(carrier).takeIf{it.matches(Regex("""\d{0,5}[A-Z]?"""))}.orEmpty()
}
internal fun Lookup.asText()=when(this){
    is Lookup.Number->carrier+digits
    is Lookup.Route->"$from $to"
}
internal fun Airport.searchName() = name.replace("International","Intl.",ignoreCase=true)
    .removeSuffix(" Airport").replace("-"," ")

// Keep the exact server id for each marketing record. A codeshare named only by a
// string in another flight is never made into a synthetic, subscribable result.
internal fun List<Flight>.forSchedule(query:Lookup?,showCodeshares:Boolean,airline:String):List<Flight> {
    val unique=distinctBy{it.id}
    if(query !is Lookup.Route)return unique
    if(airline.isNotEmpty())return unique.filter{it.carrier==airline}
    if(showCodeshares)return unique
    fun tag(f:Flight,code:String)=listOf(f.from.code,f.to.code,f.travelDate.toString(),code.replace(" ","").uppercase(Locale.US))
    val operated=unique.filterNot{it.partnerOnly}.mapTo(hashSetOf()){tag(it,it.code)}
    // Keep a marketing record visible if its operating service is missing.
    return unique.filter{!it.partnerOnly || tag(it,it.operatingCode) !in operated}
}

internal fun departureCountdown(f:Flight,t:Long):Pair<String,String>? {
    val v=f.start-t
    if(f.phase(t)!=Phase.SCHEDULED || v<MINUTE)return null
    val minutes=(v+MINUTE-1)/MINUTE
    return when {
        minutes<60->minutes.toString() to "MIN"
        minutes<6*60->"${minutes/60}h" to "${minutes%60} MIN"
        minutes<24*60->((minutes+30)/60).toString() to "HOURS"
        else->{
            val days=java.time.temporal.ChronoUnit.DAYS.between(f.from.date(t),f.travelDate)
            if(days in 1..14)days.toString() to if(days==1L)"DAY" else "DAYS"
            else f.travelDate.dayOfMonth.toString() to f.from.format(f.originalStart,"MMM").uppercase(Locale.US)
        }
    }
}
