package dev.airframe

import dev.airframe.wire.Wire.*
import kotlinx.serialization.Serializable
import java.time.LocalDate
import kotlin.math.roundToInt

@Serializable data class AirportNotice(val title:String,val text:String,val icon:Int=3,
    val note:String="",val raw:String="")
@Serializable data class AirportBriefing(
    val today:List<AirportNotice>,val tomorrow:List<AirportNotice>,
    val departures:List<AirportNotice>,val arrivals:List<AirportNotice>,
    val current:List<AirportNotice>,val outlook:List<AirportNotice>,
) {
    val any get()=listOf(today,tomorrow,departures,arrivals,current,outlook).any{it.isNotEmpty()}
}
@Serializable data class DelaySample(val at:Long,val delay:Int,val phase:Int)
@Serializable data class AirTrend(val values:List<DelaySample>,val uncertain:Long?){
    val current get()=values.lastOrNull{it.phase==1}
}
@Serializable data class AirportClimate(
    val temperature:Double?, val icon:Int?,val rules:Int?,
    val ceiling:Int?,val wind:Int?,val gust:Int?,val direction:Int?,val variable:Boolean,
    val visibility:Double?,val unlimited:Boolean,
    val updated:Long?,val parsed:String,val warnings:List<AirportNotice>,
    val ceilingLevel:Double?=null,val visionLevel:Double?=null,
)
@Serializable data class ImpactRow(val code:String,val label:String,val late:Int,
    val canceled:Int,val diverted:Int,val total:Int) {
    val impacted get()=late+canceled+diverted
}
@Serializable data class PhasePerformance(
    val stats:Ops,val total:Int,val routes:List<ImpactRow>,val airlines:List<ImpactRow>)
@Serializable data class DailyPerformance(
    val date:String,val departures:PhasePerformance?,val arrivals:PhasePerformance?)
@Serializable data class Frequency(val code:String,val name:String,val outgoing:Int,val incoming:Int)
@Serializable data class ServiceCounts(
    val departures:Int,val countries:Int,val routes:List<Frequency>,val airlines:List<Frequency>,
    val ranks:List<Int>
)
@Serializable data class DetailedAirport(
    val category:Int, val overview:List<AirportNotice>, val briefing:AirportBriefing?,
    val departureTrend:AirTrend?,val arrivalTrend:AirTrend?,val weather:AirportClimate?,
    val days:List<DailyPerformance>,val today:ServiceCounts?,val week:ServiceCounts?,val link:String,
)

private fun RemoteAirportCardResponseProtoCurrentStatusChart.trend():AirTrend {
    val periods=listOf(pastList,nowList,futureList)
    val values=periods.flatMapIndexed{phase,list ->
        list.mapNotNull{v-> v.time.ms?.let{t->DelaySample(t,v.value,phase)}}
    }.sortedBy{it.at}
    return AirTrend(values,futureUncertaintyDate.ms)
}
private fun RemoteAirportCardResponseProtoDayPhasePerformance.phase():PhasePerformance {
    val stats=Ops(onTime.absolute,delayed.absolute,canceled.absolute,diverted.absolute)
    val routes=disruptedRoutesList.map { ImpactRow(it.airport.iata,it.airport.city,
        it.delayed.absolute,it.canceled.absolute,it.diverted.absolute,it.total) }
    val airlines=disruptedAirlinesList.map { ImpactRow(it.airline.iata,it.airline.name,
        it.delayed.absolute,it.canceled.absolute,it.diverted.absolute,it.total)}
    return PhasePerformance(stats,numOperations.takeIf{it>0}?:stats.total,routes,airlines)
}
private fun RemoteAirportCardResponseProtoDayPerformance.summary()=DailyPerformance(date,
    departurePerformance.takeIf{hasDeparturePerformance()}?.phase(),
    arrivalPerformance.takeIf{hasArrivalPerformance()}?.phase())
private fun RemoteAirportCardResponseProtoGoodToKnow.services()=ServiceCounts(numDepartures,numCountries,
    destinationsList.map{Frequency(it.airport.iata,it.airport.name,it.countDepartures,it.countArrivals)},
    airlinesList.map{Frequency(it.airline.iata,it.airline.name,it.countDepartures,it.countArrivals)},
    listOf(numDeparturesRank.rank,airlinesRank.rank,destinationsRank.rank,numCountriesRank.rank))
private fun RemoteAirportCardResponseProtoDetailedReport.structured():AirportBriefing {
    fun RemoteAirportCardResponseProtoDetailedReportItem.line()=AirportNotice(title,body,3,footer,raw)
    fun RemoteAirportCardResponseProtoDetailedReportWeatherSection.lines()=
        itemsList.mapIndexed{i,item->AirportNotice(item.title,item.body,2,
            if(i==itemsCount-1)footer else "",if(i==itemsCount-1)raw else "")}.ifEmpty {
            if(raw.isBlank() && footer.isBlank())emptyList() else listOf(AirportNotice("",footer,2,raw=raw)) }
    return AirportBriefing(notices.todayList.map{it.line()},notices.tomorrowList.map{it.line()},
        departuresList.map{it.line()},arrivalsList.map{it.line()},
        weather.current.lines(),weather.future.lines())
}
private fun RemoteAirportCardResponseProtoCurrentWeather.climate()=AirportClimate(
    temperature.takeIf{hasTemperature() && it.isFinite()},conditionIcon.takeIf{hasConditionIcon()},
    flightRules.takeIf{hasFlightRules()},ceiling.takeIf{hasCeiling()},
    windSpeed.takeIf{hasWindSpeed()},windGustSpeed.takeIf{hasWindGustSpeed()},
    windDirectionValue.takeIf{hasWindDirectionValue()},hasVariableWind(),
    if(hasPerfectVisibility())perfectVisibility.value else visibilityValue.takeIf {hasVisibilityValue()},
    hasPerfectVisibility(),metarLastUpdated.ms,parsedMetar,
    warningsList.map{AirportNotice(it.title,it.description,2)},ceilingBucket.takeIf{hasCeilingBucket()},
    visibilityBucket.takeIf{hasVisibilityBucket()})
internal fun RemoteAirportCardResponseProto.extended()=DetailedAirport(
    if(hasSummary())summary.airportStatus else -1,
    summary.sectionList.map{AirportNotice(it.title,it.body,it.icon)},
    if(hasDetailedReport())detailedReport.structured()else null,
    if(hasDepartureCurrentStatusChart())departureCurrentStatusChart.trend()else null,
    if(hasArrivalCurrentStatusChart())arrivalCurrentStatusChart.trend()else null,
    if(hasCurrentWeather())currentWeather.climate()else null,
    listOfNotNull(yesterdayPerformance.takeIf{hasYesterdayPerformance()}?.summary(),
        todayPerformance.takeIf{hasTodayPerformance()}?.summary(),
        tomorrowPerformance.takeIf{hasTomorrowPerformance()}?.summary()),
    if(hasGoodToKnowToday())goodToKnowToday.services()else null,
    if(hasGoodToKnowWeek())goodToKnowWeek.services()else null,
    shareLink.takeIf{it.startsWith("https://flighty.com/")||it.startsWith("https://flighty.app/")}.orEmpty())

@Serializable data class AirportRegion(val name:String,val codes:List<String>,val countries:List<String>,
    val polygon:List<Point> = emptyList())
@Serializable data class AirportDirection(
    val onTime:Double,val canceled:Double,val delay:Int,val today:Ops?,
)
@Serializable data class AirportSignal(
    val port:Airport,val status:Int,val departures:AirportDirection,val arrivals:AirportDirection,
    val warnings:List<String>,val size:Int,val cumulative:Int,
)
@Serializable data class AirportFeed(
    val fetched:Long,val regions:List<AirportRegion>,val rows:List<AirportSignal>,
    val requested:List<String> = emptyList(),
)
internal fun RemoteAirportsHomeResponseProtoAirportData.signal(mapper:FlightMapping):AirportSignal? {
    val a=mapper.port(airport,airport.id) ?:return null
    val dep=AirportDirection(departureCurrentOnTimePercentage,departureCurrentCancelledPercentage,
        departureCurrentDelay,if(!hasDepartureTodayOnTime() && !hasDepartureTodayCanceled() && !hasDepartureTodayDelayed())null else
            Ops(departureTodayOnTime.absolute,departureTodayDelayed.absolute,departureTodayCanceled.absolute))
    val arr=AirportDirection(arrivalCurrentOnTimePercentage,arrivalCurrentCancelledPercentage,
        arrivalCurrentDelay,if(!hasArrivalTodayOnTime() && !hasArrivalTodayCanceled() && !hasArrivalTodayDelayed())null else
            Ops(arrivalTodayOnTime.absolute,arrivalTodayDelayed.absolute,arrivalTodayCanceled.absolute))
    return AirportSignal(a,airportStatus,dep,arr,warningsList.toList(),size,cumulativeDelay)
}
internal fun RemoteAirportsHomeResponseProto.feed(mapper:FlightMapping,at:Long,request:List<String>):AirportFeed {
    val airports=airportsList.mapNotNull{it.signal(mapper)}.distinctBy{it.port.code}
    if(airports.isEmpty())throw AccessProblem(AccessProblem.Reason.CHANGED)
    val codes=airports.associate{it.port.id to it.port.code}
    val regions=sectionsList.map{s->AirportRegion(s.name,s.airportIdsList.mapNotNull{codes[it]},
        s.countryCodeAllowListList.toList(),s.zoomPolygonList.map{Point(it.latitude,it.longitude)})}
    return AirportFeed(at,regions,airports,request)
}

// Relative values stay in the encrypted snapshot and are resolved against the
// viewing time, including when an older report is reopened without a signal.
private val relativeMarker=Regex("""<(pastRelativeTime|futureRelativeTime)>\s*(\d{9,13})\s*</\1>""",RegexOption.IGNORE_CASE)
private val plainMarker=Regex("""</?[A-Za-z][A-Za-z0-9]*(?:\s+[^<>]{0,256})?>""")
internal fun String.airportText(at:Long):String {
    if(!contains('<'))return this
    return relativeMarker.replace(this){match->
        val value=match.groupValues[2].toLong()
        val stamp=if(value<10_000_000_000L)value*1000L else value
        val elapsed=if(match.groupValues[1].startsWith("past",true))at-stamp else stamp-at
        val diff=elapsed.coerceAtLeast(0L)
        if(diff>=24*HOUR)"${diff/(24*HOUR)}d "+duration(diff%(24*HOUR)) else duration(diff)
    }.replace(plainMarker,"")
}
