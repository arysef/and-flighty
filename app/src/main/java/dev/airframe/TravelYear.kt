package dev.airframe

import java.util.Locale
import kotlin.math.*

internal enum class LeafKind{
    PASSPORT,DEPARTURES,DISTANCE,AIRPORTS,HOME,AIRLINES,CLOCK,COUNTRIES,LONGEST,SHORTEST,MODEL,REPEAT,REUNION,DELAYS,NEW_AIRPORTS,NEW_COUNTRIES,CARRIER
}

internal data class Leaf(
    val kind:LeafKind,val label:String,val value:String,val unit:String="",val detail:String="",
    val foot:String="",val percentile:Int?=null,val trip:Flight?=null,
) {
    val display get()=listOf(value,unit).filter{it.isNotEmpty()}.joinToString(" ")
    val description get()=listOf(label,display,detail,foot,percentile?.let{"Top $it percent"}.orEmpty())
        .filter{it.isNotBlank()}.joinToString(". ")
}

private fun Flight.tailKey()=registration(equipment.tail).takeUnless{it in setOf("UNKNOWN","NA","N/A","—","TBD","")}
    ?.takeIf{it.length in 3..12 && it.all{c->c.isLetterOrDigit()}}
private fun plural(count:Int,noun:String)=if(count==1)noun else noun+"s"

/** All figures here come from the same completed trips as the year filter.
 * Changing distance units only changes the presentation, never a ranking. */
internal class TravelYear(
    val book:LogBook,history:List<Flight>,snapshot:Snapshot,val metric:Boolean,
    ranks:AnnualRanks?,val sample:Boolean,val now:Long,
) {
    val year=book.year
    val unit=if(metric)"km" else "mi"
    val rows=book.flights
    val ports=rows.flatMap{ listOf(it.from,it.destination) }.distinctBy{it.code}.associateBy{it.code}
    val airlines=rows.ranked{it.airlineName}
    val heat=PassportHeat(rows)
    val home=book.airports.firstOrNull()?.let{ports[it.label]}
    val homeFlights=home?.let{h->rows.filter{it.from.code==h.code || it.destination.code==h.code}}.orEmpty()
    val homeRoutes=homeFlights.ranked {if(it.from.code==home?.code)it.destination.code else it.from.code}
    val months=IntArray(12).apply{for(f in rows)this[f.travelDate.monthValue-1]++}
    val peakMonth=months.indices.singleOrNull{months[it]>0 && months[it]==months.max()}
    val distinctDays=rows.map{it.travelDate}.toSet().size
    val titles=book.countries.map{it.label}
    val pages:List<Leaf>
    val first get()=book.earliest
    val totalDistance get()=distance(book.totalKm).usNumber()
    val flightTime get()=gateTimeText(book.stats.minutes)
    val previousYear:Int
    private val compare:LogBook?
    val newPorts:List<String>
    val newPlaces:List<String>
    val repetitions:List<RankedGroup>
    val reunited:List<Flight>
    val benchmark=if(sample || book.member!=null)null else ranks?.takeIf{it.year==year}
    val planeTypes=rows.ranked{it.typeCode}

    fun distance(km:Double)=if(metric)km.roundToLong() else (km/1.609344).roundToLong()

    init {
        previousYear=year-1
        val prior=history.filter{it.travelDate.year<year && !it.cancelled && it.inHistory(now) &&
            it.forPassenger(book.member) && it.phase(now)!=Phase.CANCELLED}
        compare=if(prior.any{it.travelDate.year==previousYear})LogBook(prior,previousYear,now,book.member)else null
        val visited=prior.flatMap{ listOf(it.from,it.destination) }
        val oldPorts=visited.map{it.code}.toSet()
        val oldPlaces=visited.map{it.country}.toSet()
        newPorts=book.airports.map{it.label}.filterNot{it in oldPorts}
        newPlaces=titles.filterNot{it in oldPlaces}
        val tails=prior.mapNotNull{it.tailKey()}.toSet()
        repetitions=rows.ranked{it.tailKey().orEmpty()}.filter{it.flights.size>1}
        reunited=rows.filter{it.tailKey() in tails}
        fun top(m:YearMetric,value:Long)=benchmark?.top(year,m,value)
        fun change(a:Long,b:Long?,word:String=""):String {
            if(b==null)return ""
            val delta=a-b
            return if(delta==0L)"Same as $previousYear" else abs(delta).usNumber()+
                (if(word.isEmpty())"" else " $word")+(if(delta<0)" fewer" else " more")+" than $previousYear"
        }
        val record=prior.isNotEmpty()
        val hubs=homeRoutes.size
        val firstFlight=book.earliest
        val peak=months.indices.maxByOrNull{months[it]}?:0
        val month=java.time.Month.of(peak+1).getDisplayName(java.time.format.TextStyle.FULL,Locale.US)
        val tied=months.count{it==months[peak]}
        val busiest=when{
            tied==1->"$month was busiest with ${months[peak]} "+plural(months[peak],"flight")+"."
            months[peak]==1->"One flight in each of $tied months."
            else->"$tied months tied at ${months[peak]} flights each."
        }
        val dayTitle=if(distinctDays==1)"One departure day" else "$distinctDays departure days"
        val longest=book.longest
        val shortest=rows.filter{it.kilometers>0}.minByOrNull{it.kilometers}
        val tail=repetitions.firstOrNull()
        val photo=tail?.head?:book.favorite
        val clockSeconds=rows.sumOf{((it.end-it.start)/1000).coerceAtLeast(0L)}
        val secondsComplete=book.timedCount==book.count && book.count>0
        val known=rows.filter{it.kilometers>0.0}.size==book.count && book.count>0
        val observed=book.airborne.size
        val frontRoutes=homeRoutes.takeWhile{it.value==homeRoutes.first().value}
        val frontPorts=book.airports.takeWhile{it.value==book.airports.first().value}
        val homePort=home?.code?.let{snapshot.airportIds[it]}?.takeIf{it.isNotBlank()}
        pages=buildList {
            add(Leaf(LeafKind.PASSPORT,"Flight Passport",year.toString(),detail="${book.count} "+plural(book.count,"flight"),
                foot=if(book.count>0)"$totalDistance $unit · $flightTime" else "No completed flights"))
            if(rows.isEmpty())return@buildList
            add(Leaf(LeafKind.DEPARTURES,"You took",book.count.usNumber(),plural(book.count,"flight"),
                change(book.count.toLong(),compare?.count?.toLong()).ifBlank{dayTitle},
                busiest,
                top(YearMetric.FLIGHTS,book.count.toLong())))
            if(book.totalKm>0.0)add(Leaf(LeafKind.DISTANCE,"Around the world",totalDistance,unit,
                change(distance(book.totalKm),compare?.let{distance(it.totalKm)},unit),
                "Enough for ${(book.totalKm/40075).decimal(2)} trips around the equator.",
                if(known)top(YearMetric.METERS,(book.totalKm*1000).roundToLong())else null))
            val visitedCount=book.airports.size
            add(Leaf(LeafKind.AIRPORTS,"You visited",visitedCount.toString(),plural(visitedCount,"airport"),
                change(visitedCount.toLong(),compare?.airports?.size?.toLong()),
                if(record)"${newPorts.size} new to your logbook this year." else "Your first recorded year of flying.",
                top(YearMetric.AIRPORTS,visitedCount.toLong())))
            if(record && newPorts.isNotEmpty())add(Leaf(LeafKind.NEW_AIRPORTS,"First visits",newPorts.size.toString(),
                if(newPorts.size==1)"new airport" else "new airports","In your recorded history",
                if(newPorts.size>8)"Showing your eight most visited new airports." else "Your first recorded visits to these airports.",
                top(YearMetric.NEW_AIRPORTS,newPorts.size.toLong())))
            if(home!=null && hubs>0)add(Leaf(LeafKind.HOME,
                if(frontPorts.size==1)"Most visited airport" else "A top airport",home.code,home.city,
                "${homeFlights.size} "+plural(homeFlights.size,"flight")+" · $hubs "+plural(hubs,"route"),
                if(frontRoutes.size==1)"Most frequent route   ${home.code} ↔ ${homeRoutes.first().label}"
                    else "${frontRoutes.size} routes tied at ${frontRoutes.first().flights.size} "+plural(frontRoutes.first().flights.size,"flight")+" each.",
                homePort?.let{benchmark?.top(year,YearMetric.FLIGHTS,homeFlights.size.toLong(),airport=it)}))
            if(airlines.isNotEmpty()) {
                val leading=airlines.first()
                val ties=airlines.count{it.value==leading.value}
                val count=leading.flights.size
                val share=count.percentOf(book.count)
                add(Leaf(LeafKind.AIRLINES,"You flew with",airlines.size.toString(),plural(airlines.size,"airline"),
                    change(airlines.size.toLong(),compare?.stats?.airlines?.size?.toLong()),
                    if(ties==1)leading.label+" made up $share of your flights."
                    else "$ties airlines tied with $count "+plural(count,"flight")+" each.",
                    top(YearMetric.AIRLINES,airlines.size.toLong()),leading.head))
                val carrier=leading.flights.map{it.carrierId}.distinct().singleOrNull()?.takeIf{it.isNotBlank()}
                if(count>1 && (ties==1 || carrier!=null && benchmark!=null))add(Leaf(LeafKind.CARRIER,
                    if(ties==1)"Most frequent airline" else "A top airline",leading.label,detail="$count flights · $share of your flying",
                    foot=distanceText(leading.flights.sumOf{it.kilometers},metric)+" flown on "+leading.label+".",
                    percentile=carrier?.let{benchmark?.top(year,YearMetric.FLIGHTS,count.toLong(),airline=it)},trip=leading.head))
            }
            if(book.timedCount>0) {
                val detail=if(compare!=null && compare.timedCount==compare.count && secondsComplete){
                    val minutes=book.stats.minutes-compare.stats.minutes
                    if(minutes==0L)"Same as $previousYear" else gateTimeText(abs(minutes))+
                        (if(minutes>0)" more" else " less")+" than $previousYear"
                }else "From gate to gate"
                add(Leaf(LeafKind.CLOCK,"Your flight time",flightTime,detail=detail,
                    foot=if(observed==0)"Based on ${book.timedCount} timed "+plural(book.timedCount,"flight")+"."
                        else "Airborne time recorded for $observed of ${book.count} "+plural(book.count,"flight")+".",
                    percentile=if(secondsComplete)top(YearMetric.SECONDS,clockSeconds)else null))
            }
            if(titles.isNotEmpty())add(Leaf(LeafKind.COUNTRIES,"Countries visited",titles.size.toString(),
                if(titles.size==1)"country" else "countries",change(titles.size.toLong(),compare?.countries?.size?.toLong()),
                if(record)"${newPlaces.size} new to your travel history." else "From "+(firstFlight?.from?.country?.countryName()?:"your first departure")+".",
                top(YearMetric.COUNTRIES,titles.size.toLong())))
            if(record && newPlaces.isNotEmpty())add(Leaf(LeafKind.NEW_COUNTRIES,"First visits",newPlaces.size.toString(),
                if(newPlaces.size==1)"new country" else "new countries","In your recorded history",
                if(newPlaces.size>8)"Showing your eight most visited new countries." else "Your first recorded visits to these countries.",
                top(YearMetric.NEW_COUNTRIES,newPlaces.size.toLong())))
            fun recordLeaf(kind:LeafKind,code:YearMetric,f:Flight) {
                val title=if(kind==LeafKind.LONGEST)"Your longest flight" else "Your shortest flight"
                val time=if(f.dateOnly || f.blockMinutes<=0)"" else " · "+duration(f.blockMinutes*MINUTE)
                add(Leaf(kind,title,distance(f.kilometers).usNumber(),unit,f.code+" · "+f.from.format(f.originalStart,"MMM d")+time,
                    f.from.city+" to "+f.destination.city,if(known)top(code,(f.kilometers*1000).roundToLong())else null,f))
            }
            if(longest!=null && longest.kilometers>0)recordLeaf(LeafKind.LONGEST,YearMetric.LONGEST,longest)
            if(shortest!=null && shortest!=longest)recordLeaf(LeafKind.SHORTEST,YearMetric.SHORTEST,shortest)
            if(book.favorite!=null && planeTypes.isNotEmpty()){
                val f=book.favorite!!
                val name=if(planeTypes.count{it.value==planeTypes.first().value}>1)"A frequent aircraft" else "Your favorite aircraft"
                add(Leaf(LeafKind.MODEL,name,f.typeName.ifBlank{f.typeCode},
                    detail="${planeTypes.first().flights.size} "+plural(planeTypes.first().flights.size,"flight")+" this year",
                    foot="${planeTypes.size} aircraft "+plural(planeTypes.size,"type")+" in your logbook this year.",trip=f))
            }
            if(photo!=null && tail!=null){
                val n=tail.flights.size
                add(Leaf(LeafKind.REPEAT,"Same plane",n.toString(),"flights",photo.equipment.tail+"  ·  "+photo.airlineName,
                    "You flew on ${repetitions.size} "+plural(repetitions.size,"plane")+" more than once.",
                    top(YearMetric.FAVORITE_PLANE,n.toLong()),photo))
            }
            if(reunited.isNotEmpty()){
                val n=reunited.size
                add(Leaf(LeafKind.REUNION,"Back on board",n.toString(),plural(n,"flight"),
                    "On planes you flew before $year",reunited.first().equipment.tail+"  ·  "+reunited.first().typeName,
                    top(YearMetric.REUNION,n.toLong()),reunited.first()))
            }
            if(book.arrivals.isNotEmpty()){
                val n=book.arrivals.count{(it.arrivalDelta?:0)<15}
                add(Leaf(LeafKind.DELAYS,"On time",n.percentOf(book.arrivals.size),detail="$n of ${book.arrivals.size} recorded arrivals",
                    foot="Arrivals under 15 minutes late count as on time."))
            }
        }
    }
}
