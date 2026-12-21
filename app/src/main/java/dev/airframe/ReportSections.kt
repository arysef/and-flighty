package dev.airframe

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.*
import kotlinx.coroutines.*


@Composable private fun FlightDistribution(book:LogBook) {
    val flights=book.flights
    var option by rememberSaveable {mutableIntStateOf(if(book.year==0)0 else 1)}
    BoxWithConstraints(Modifier.fillMaxWidth().padding(top=18.dp)) {
        val compact=maxWidth < 72.dp+222.dp*LocalDensity.current.fontScale
        val options=listOf("Year","Month","Weekday")
        if(compact) Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(6.dp)){
            Text("FLIGHTS PER",fontWeight=FontWeight.SemiBold,fontSize=12.sp)
            TinyChoices(options,option){option=it}
        } else Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Text("FLIGHTS PER",Modifier.weight(1f),fontWeight=FontWeight.SemiBold,fontSize=12.sp)
            TinyChoices(options,option){option=it}
        }
    }
    val series=remember(flights,option){
        val dates=flights.map {it.travelDate}
        when(option) {
            0 -> {
                val years=dates.groupingBy {it.year}.eachCount()
                val first=years.keys.minOrNull() ?: 0
                val last=years.keys.maxOrNull() ?: 0
                (max(first,last-79)..last).map {it.toString() to (years[it] ?: 0)}
            }
            1 -> (1..12).map {id -> Month.of(id).name.take(1) to dates.count { it.monthValue==id }}
            else -> listOf("Sun","Mon","Tue","Wed","Thu","Fri","Sat").mapIndexed {i,name ->
                name to dates.count {it.dayOfWeek.value%7==i}
            }
        }
    }
    var inspect by remember(book,option){mutableStateOf<Pair<String,List<Flight>>?>(null)}
    fun name(index:Int) = when(option) {
        0 -> series[index].first
        1 -> Month.of(index+1).getDisplayName(java.time.format.TextStyle.FULL,Locale.US)
        else -> DayOfWeek.of(if(index==0)7 else index).getDisplayName(java.time.format.TextStyle.FULL,Locale.US)
    }
    VerticalBars(series,describe=::name) {i->
        val matching=flights.filter {f->
            when(option) {
                0->f.travelDate.year.toString()==series[i].first
                1->f.travelDate.monthValue==i+1
                else->f.travelDate.dayOfWeek.value%7==i
            }
        }
        inspect=name(i) to matching
    }
    inspect?.let { Members(it.first,it.second){inspect=null} }
}

@Composable private fun DistanceRecord(title:String,rows:List<Flight>) {
    var more by rememberSaveable {mutableStateOf(false)}
    val n=nav
    if(rows.isEmpty())return
    Text(title,Modifier.padding(top=15.dp,bottom=8.dp),color=secondary,fontSize=16.sp)
    for(f in rows.take(if(more)10 else 1)) {
        Row(Modifier.fillMaxWidth().clickable {n.detail(f)}.padding(vertical=8.dp),
            horizontalArrangement=Arrangement.spacedBy(10.dp),verticalAlignment=Alignment.CenterVertically) {
            CarrierBadge(f.carrier,26)
            Column(Modifier.weight(1f)) {
                FitLine(f.from.city+" → "+f.destination.city,17,ink,Modifier.fillMaxWidth())
                Label(f.code+" · "+ f.from.format(f.originalStart,"d MMM uuuu"))
            }
            Text(distanceText(f.kilometers,prefs.kilometers),fontSize=16.sp,fontWeight=FontWeight.Medium)
        }
    }
    ShowAll(rows.size,1,more){more=!more}
}

internal fun LazyListScope.flightSections(book:LogBook,type:ReportType) {
    if(type==ReportType.YEAR) item("highlights"){
        ReportBlock("Your year in the air") {
            val month=remember(book){book.flights.ranked{it.travelDate.month.name.lowercase().replaceFirstChar(Char::uppercase)}.firstOrNull()}
            Facts(listOf("Busiest month" to (month?.label ?: "—"),"Most visited" to (book.airports.firstOrNull()?.label ?: "—"),
                "Top airline" to (book.busiest?.label ?: "—"),"Top route" to (book.topRoutes.firstOrNull()?.label ?: "—")))
            book.favorite?.let{ AircraftProfile(it,Modifier.fillMaxWidth().padding(top=21.dp)) }
            book.earliest?.let{Text("First flight",color=secondary); PastFlight(it)}
            if(book.recent!=book.earliest)book.recent?.let {Text("Last flight",color=secondary);PastFlight(it)}
        }
    }
    item("total"){
        ReportBlock("Flights","${book.range} · ${book.count} flights\n${book.domestic} domestic · ${book.international} international") {
            Headline(book.count.usNumber())
            for((value,label) in listOf(book.domestic to "domestic",book.international to "international",
                book.longHaul to "long haul")) {
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Text(value.usNumber(),fontSize=20.sp,fontWeight=FontWeight.SemiBold)
                    Text(" $label",fontSize=20.sp,color=secondary)
                }
            }
            if(book.domestic+book.international!=book.count) Label("Some flights are missing a country code.")
            // Reuse the report scroll position as years change, and reset
            // the chart scale even when this lazy item stays on screen.
            key(book.year){FlightDistribution(book)}
        }
    }
    item("distance") {
        val metric=prefs.kilometers
        val formatted=distanceText(book.totalKm,metric)
        ReportBlock("Flight Distance","${book.range} · $formatted on ${book.count} flights") {
            Headline(formatted)
            Facts(listOf("Around the world" to "${(book.totalKm/40075).decimal()}×",
                "To the Moon" to "${(book.totalKm/384400).decimal(2)}×",
                "Average distance" to distanceText(book.totalKm/book.count.coerceAtLeast(1),metric),
                "Total routes" to book.topRoutes.size.usNumber()))
            val sorted=remember(book){book.flights.filter{it.kilometers>0}.sortedBy{it.kilometers}}
            DistanceRecord("Shortest flight",sorted)
            DistanceRecord("Longest flight",remember(sorted){sorted.sortedByDescending{it.kilometers}})
        }
    }
    item("time") {
        val mins=book.stats.minutes
        val block=duration(mins*MINUTE)
        val days=mins/1440.0
        ReportBlock("Flight Time","${book.range} · $block on ${book.count} flights") {
            Headline(block)
            Facts(listOf("Days" to days.decimal(),"Weeks" to (days/7).decimal(),
                "Months" to (days/30.4375).decimal(),"Years" to (days/365.25).decimal(2),
                "Avg. Flight Time" to if(book.timedCount==0)"—" else duration(book.averageTime*MINUTE),
                "In Air" to if(book.airborne.isEmpty())"—" else duration(book.airborne.sum()),
                "Taxiing" to if(book.taxi.isEmpty()) "—" else duration(book.taxi.sum())))
            if(book.airborne.size<book.count || book.taxi.size<book.count*2)
                Label("Air and taxi time require valid takeoff and landing times.",Modifier.padding(top=11.dp))
        }
    }
    item("airports") {
        ReportBlock("Top Airports","${book.airports.size} airports · "+
            book.airports.take(5).joinToString(" · ") { it.label }) {
            Headline(book.airports.size.toString(),"airports")
            Text("Connections under 8 hours count once at the same airport. A round trip within 24 hours counts the stop twice.",Modifier.padding(top=5.dp,bottom=16.dp),
                fontSize=16.sp,color=secondary)
            Ranking(book.airports)
        }
    }
    item("airlines") {
        ReportBlock("Top Airlines","${book.stats.airlines.size} airlines · "+
            book.flights.ranked {it.airlineName}.take(4).joinToString(" · "){it.label}) {
            Headline(book.stats.airlines.size.toString(),"total airlines")
            RankedReport(book.flights,listOf(Measure.FLIGHTS,Measure.DISTANCE),airline=true) {it.airlineName}
        }
    }
    item("routes") {
        ReportBlock("Top Routes","${book.topRoutes.size} routes · "+book.topRoutes.take(4).joinToString(" · "){it.label}){
            Headline(book.topRoutes.size.toString(),"routes")
            var together by rememberSaveable {mutableStateOf(false)}
            TinyChoices(listOf("One way","Both directions"),if(together)1 else 0,Modifier.padding(vertical=10.dp)){together=it==1}
            val pairs=remember(book,together){ if(!together)book.topRoutes else book.flights.ranked{
                listOf(it.from.code,it.destination.code).sorted().joinToString("–")
            }}
            Ranking(pairs)
        }
    }
    item("countries"){
        ReportBlock("Countries & Territories","${book.countries.size} visited · "+
            book.countries.joinToString(" "){countryFlag(it.label)}){
            Headline(book.countries.size.toString(),"total")
            var more by rememberSaveable {mutableStateOf(false)}
            var open by remember(book) {mutableStateOf<RankedGroup?>(null)}
            for(country in if(more)book.countries else book.countries.take(3)) {
                Row(Modifier.fillMaxWidth().clickable {open=country}.padding(vertical=13.dp),
                    verticalAlignment=Alignment.CenterVertically) {
                    Text(countryFlag(country.label),fontSize=21.sp)
                    Text(country.label.countryName(),Modifier.weight(1f).padding(start=11.dp),
                        fontSize=18.sp,fontWeight=FontWeight.SemiBold)
                    Text("${country.flights.size} "+if(country.flights.size==1)"flight" else "flights",color=secondary)
                }
                Rule(0)
            }
            ShowAll(book.countries.size,3,more){more=!more}
            open?.let { Members(it.label.countryName(),it.flights){open=null} }
            val groups=remember(book){countryRegions(book.countries.map{it.label}.toSet())}
            for(row in groups.chunked(3)) Row(Modifier.fillMaxWidth().padding(top=8.dp),
                horizontalArrangement=Arrangement.spacedBy(7.dp)) {
                for(entry in row) Column(Modifier.weight(1f).border(.75.dp,divider,RoundedCornerShape(8.dp)).padding(8.dp)){
                    FitLine(entry.first,14,secondary,Modifier.fillMaxWidth(),FontWeight.Normal,10)
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Text(entry.second.toString(),Modifier.weight(1f),fontSize=20.sp,fontWeight=FontWeight.SemiBold)
                        Label(entry.second.percentOf(entry.third))
                    }
                }
            }
        }
    }
    if(type==ReportType.YEAR) {
        item("year-delay"){DelaySummaryCard(book,Modifier.padding(13.dp))}
        item("year-planes"){ AircraftSummaryCard(book,Modifier.padding(horizontal=13.dp)) }
        item("year-timeline"){ SectionTitle("Every flight") }
        items(book.rows,key={"year-"+it.key}) { f -> Box(Modifier.padding(horizontal=16.dp)){PastFlight(f)} }
    }
}
