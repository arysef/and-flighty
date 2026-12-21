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


@Composable internal fun MiniChoice(values:List<String>,selected:Int,modifier:Modifier=Modifier,choose:(Int)->Unit){
    Row(modifier,horizontalArrangement=Arrangement.spacedBy(4.dp)){
        values.forEachIndexed{i,label->
            val active=i==selected
            Text(label,Modifier.clip(RoundedCornerShape(10.dp)).background(if(active)divider else Color.Transparent)
                .clickable{choose(i)}.semantics{this.selected=active}.padding(horizontal=10.dp,vertical=8.dp),
                color=if(active)ink else secondary,fontWeight=if(active)FontWeight.SemiBold else FontWeight.Normal,fontSize=14.sp)
        }
    }
}

@Composable internal fun DayMenu(day:Int,days:List<String>,change:(Int)->Unit){
    var open by remember{mutableStateOf(false)}
    Box {
        Row(Modifier.clip(CircleShape).background(divider).clickable{open=true}.padding(start=12.dp,end=6.dp,top=6.dp,bottom=6.dp),
            verticalAlignment=Alignment.CenterVertically) {
            Text(days[day],fontSize=14.sp,fontWeight=FontWeight.SemiBold)
            Icon(Icons.Rounded.KeyboardArrowDown,null,Modifier.size(19.dp))
        }
        DropdownMenu(open,{open=false},shape=RoundedCornerShape(18.dp)) {
            days.forEachIndexed{i,title->DropdownMenuItem({Text(title)},{change(i);open=false},
                trailingIcon={if(day==i)Icon(Icons.Rounded.Check,null)})}
        }
    }
}

@Composable internal fun DailyStats(a:Airport,days:List<DailyPerformance>) {
    val date=a.date(now)
    val dates=remember(days){days.map{runCatching{LocalDate.parse(it.date)}.getOrNull()}}
    val labels=remember(dates,date){dates.mapIndexed{i,d->when(d){
        date->"Today";date.minusDays(1)->"Yesterday";date.plusDays(1)->"Tomorrow"
        null->days[i].date;else->d.format(DateTimeFormatter.ofPattern("MMM d",Locale.US))
    }}}
    var selected by rememberSaveable(days.map{it.date},date){mutableIntStateOf(dates.indexOf(date).coerceAtLeast(0))}
    val day=selected.coerceIn(days.indices)
    val data=days[day]
    var direction by rememberSaveable{ mutableIntStateOf(0) }
    val out=direction==0
    val phase=if(out)data.departures else data.arrivals
    AirportDivider()
    AirportHeading("Daily Performance","Operational overview of the entire day")
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){
        MiniChoice(listOf("Departures","Arrivals"),direction,Modifier.weight(1f).horizontalScroll(rememberScrollState())){direction=it}
        DayMenu(day,labels){selected=it}
    }
    Spacer(Modifier.height(13.dp))
    key(day,out) {
        if(phase!=null){
            val dateLabel=dates[day]?.format(DateTimeFormatter.ofPattern("EEEE, MMMM d",Locale.US))?:data.date
            Column(Modifier.fillMaxWidth().background(paper,RoundedCornerShape(12.dp)).padding(13.dp),
                verticalArrangement=Arrangement.spacedBy(6.dp)){
                Text(dateLabel,color=secondary,fontWeight=FontWeight.Medium,fontSize=16.sp)
                FitLine(phase.total.usNumber()+" "+if(out)"Departures" else "Arrivals",29,ink,Modifier.fillMaxWidth(),FontWeight.Bold)
                Spacer(Modifier.height(4.dp))
                OpsBar(phase.stats)
                Spacer(Modifier.height(3.dp))
                phase.stats.parts().take(if(phase.stats.diverted>0)4 else 3).forEachIndexed{i,value->
                    Row(verticalAlignment=Alignment.CenterVertically){
                        MetricName(i,Modifier.weight(1f),short=true)
                        Text(value.percent(phase.total),fontWeight=FontWeight.SemiBold,fontSize=16.sp)
                        Text(value.usNumber(),Modifier.width(54.dp),textAlign=TextAlign.End,color=secondary,fontSize=16.sp)
                    }
                }
            }
            ImpactPlot(phase.routes,false)
            ImpactPlot(phase.airlines,true)
        }else Label("No totals available for this date.")
    }
}

@Composable private fun ImpactPlot(rows:List<ImpactRow>,airlines:Boolean) {
    val all=remember(rows){rows.filter{it.impacted>0}}
    if(all.isEmpty())return
    val n=nav
    val largest=max(1,all.maxOf { it.impacted })
    var show by rememberSaveable {mutableStateOf(false)}
    val title=if(airlines)"airlines" else "routes"
    Spacer(Modifier.height(19.dp))
    Text("Which $title are most disrupted?",fontWeight=FontWeight.SemiBold,fontSize=17.sp,letterSpacing=(-.22).sp)
    Row(Modifier.padding(top=6.dp,bottom=10.dp),verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(5.dp)){
        Box(Modifier.size(10.dp).background(opRed,RoundedCornerShape(3.dp)))
        Label("Delayed")
        Box(Modifier.size(10.dp).background(ink,RoundedCornerShape(3.dp)))
        Label("Canceled")
        if(all.any{it.diverted>0}) {
            Box(Modifier.size(10.dp).background(opClosed,RoundedCornerShape(3.dp)))
            Label("Diverted")
        }
    }
    val edge=ink
    val bar=divider
    all.take(if(show)all.size else 5).forEach{r->
        val to=if(airlines)null else n.repo.index[r.code]
        Row(Modifier.fillMaxWidth().then(if(to!=null)Modifier.clickable{n.port(to)}else Modifier)
            .padding(vertical=5.dp),verticalAlignment=Alignment.CenterVertically) {
            if(airlines)Row(Modifier.width(56.dp),verticalAlignment=Alignment.CenterVertically){
                CarrierBadge(r.code,16)
                Text(" "+r.code,fontSize=15.sp,fontWeight=FontWeight.SemiBold,maxLines=1)
            }else Column(Modifier.width(68.dp).padding(end=4.dp)){
                Text(r.code,fontSize=16.sp,fontWeight=FontWeight.SemiBold)
                Text(r.label,fontSize=12.sp,color=secondary,maxLines=1,overflow=TextOverflow.Ellipsis)
            }
            Canvas(Modifier.weight(1f).height(14.dp).semantics{
                contentDescription="${r.label}. ${r.late} delayed, ${r.canceled} canceled, ${r.diverted} diverted"
            }) {
                drawLine(bar.copy(.58f),Offset(0f,size.height/2),Offset(size.width,size.height/2),density)
                val unit=size.width/largest
                val late=unit*r.late
                val canceled=unit*r.canceled
                val total=unit*r.impacted
                val clip=Path().apply{addRoundRect(RoundRect(Rect(0f,0f,total,size.height),CornerRadius(density*4)))}
                drawContext.canvas.save()
                drawContext.canvas.clipPath(clip)
                drawRect(opRed,size=Size(late,size.height))
                if(canceled>0){
                    drawRect(edge,Offset(late,0f),Size(canceled,size.height))
                    var x=late+2*density
                    while(x<late+canceled+size.height){
                        drawLine(bar.copy(.42f),Offset(max(late,x-size.height),size.height-max(0f,late+size.height-x)),
                            Offset(min(x,late+canceled),max(0f,x-(late+canceled))),.9f*density)
                        x+=3.1f*density
                    }
                }
                if(r.diverted>0)drawRect(opClosed,Offset(late+canceled,0f),Size(unit*r.diverted,size.height))
                drawContext.canvas.restore()
            }
            Text(r.impacted.usNumber(),Modifier.width(33.dp),fontSize=15.sp,textAlign=TextAlign.End,color=secondary)
        }
    }
    if(all.size>5)ExpandValues(show,title){show=!show}
}

@Composable private fun ExpandValues(open:Boolean,kind:String,click:()->Unit){
    Text(if(open)"Show Less" else "Show More",Modifier.clickable(onClickLabel=(if(open)"Collapse " else "Expand ")+kind,onClick=click)
        .padding(vertical=10.dp),fontSize=15.sp,fontWeight=FontWeight.Medium,color=tint)
}

internal data class FrequentTraveler(val name:String,val visits:List<Flight>,val mine:Boolean)
internal fun runwayRegulars(rows:List<Flight>,code:String,whenMs:Long):List<FrequentTraveler> {
    val relevant=rows.filter{it.inHistory(whenMs) && !it.cancelled && it.phase(whenMs)!=Phase.CANCELLED}
    return relevant.groupBy{if(it.mine)"You" else it.owner.ifBlank{"Following"}}.mapNotNull{(name,flights)->
        val visits=airportVisits(flights).firstOrNull{it.label==code}?:return@mapNotNull null
        FrequentTraveler(name,visits.flights,flights.first().mine)
    }.sortedByDescending{it.visits.size}
}

@Composable internal fun AirportRegulars(a:Airport) {
    val all=state.library.visible
    val time=now
    val rows=remember(all,a.code,time/(10*MINUTE)){runwayRegulars(all,a.code,time)}
    val mine=state.library.cloud.initial
    val n=nav
    var selected by rememberSaveable{mutableIntStateOf(-1)}
    if(rows.isEmpty())return
    AirportDivider()
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
        Column(Modifier.weight(1f)){
            Text("Runway Regulars",fontSize=20.sp,fontWeight=FontWeight.SemiBold,letterSpacing=(-.45).sp)
            Label("Who’s been here again and again")
        }
        val own=rows.firstOrNull{it.mine}
        if(own!=null)RoundIcon(Icons.Rounded.IosShare,"Share my visits",airportShare("Share my visits",
            "My visits to "+a.name+" ("+a.code+") · "+own.visits.size),size=35,fill=divider)
    }
    Row(Modifier.fillMaxWidth().padding(top=16.dp),verticalAlignment=Alignment.Bottom,horizontalArrangement=Arrangement.spacedBy(5.dp)){
        for(i in listOf(1,0,2)){
            val r=rows.getOrNull(i)
            Column(Modifier.weight(1f).then(if(r!=null)Modifier.clickable{selected=if(selected==i)-1 else i} else Modifier),
                horizontalAlignment=Alignment.CenterHorizontally){
                if(r!=null) {
                    val initial=(if(r.mine)mine.ifBlank{"Y"} else r.name.take(1)).uppercase(Locale.US)
                    Box(Modifier.size(46.dp).background(if(r.mine)opPurple else Color(0xff508cf2),CircleShape),
                        contentAlignment=Alignment.Center) {
                        Text(initial,color=Color.White,fontSize=19.sp,fontWeight=FontWeight.SemiBold)
                    }
                    Text(r.name,Modifier.padding(top=6.dp),fontWeight=FontWeight.Medium,fontSize=15.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                    Text("${r.visits.size} "+if(r.visits.size==1)"VISIT" else "VISITS",fontSize=12.sp,color=tint)
                    Label(a.format(r.visits.first().originalStart,"MMM yyyy"))
                }
                Spacer(Modifier.height(6.dp))
                Box(Modifier.fillMaxWidth().height(if(i==0)82.dp else 52.dp)
                    .background(Brush.verticalGradient(listOf(divider,canvas)),RoundedCornerShape(topStart=8.dp,topEnd=8.dp)),
                    contentAlignment=Alignment.TopCenter){
                    Text(listOf("1st","2nd","3rd")[i],Modifier.padding(top=8.dp),fontWeight=FontWeight.Bold)
                }
            }
        }
    }
    rows.getOrNull(selected)?.let{r->
        Column(verticalArrangement=Arrangement.spacedBy(5.dp)){
            r.visits.take(12).forEach{f->CompactFlight(f){n.detail(f)}}
        }
    }
    Row(Modifier.fillMaxWidth().padding(top=12.dp),horizontalArrangement=Arrangement.Center){
        FilledTonalButton({n.home(Section.FRIENDS)}) {Text("Flight Friends")}
    }
}

@Composable internal fun ServiceStats(info:DetailedAirport) {
    val n=nav
    val both=info.week!=null && info.today!=null
    var week by rememberSaveable{mutableStateOf(false)}
    val data=(if(week)info.week else info.today)?:info.today?:info.week?:return
    val numbers=listOf(data.departures,data.airlines.size,data.routes.size,data.countries)
    val labels=listOf("Departures","Airlines","Airports Served","Countries Served")
    AirportDivider()
    AirportHeading("Airport Stats","This airport by the numbers")
    if(both)MiniChoice(listOf("Today","Next 7 Days"),if(week)1 else 0){week=it==1}
    else Label(if(info.today==null)"Next 7 Days" else "Today")
    for(row in 0..1)Row(Modifier.fillMaxWidth().padding(top=15.dp,bottom=11.dp)){
        for(i in row*2..row*2+1) Column(Modifier.weight(1f)){
            Text(numbers[i].usNumber(),fontWeight=FontWeight.SemiBold,fontSize=23.sp)
            Text(labels[i],fontSize=14.sp)
        }
    }
    key(week) {
        val lines=remember(data){data.airlines.sortedByDescending{it.outgoing}}
        val routes=remember(data){data.routes.sortedByDescending{it.outgoing}}
        if(lines.isNotEmpty()){
            Spacer(Modifier.height(22.dp))
            Text("Busiest Airlines",fontWeight=FontWeight.SemiBold,fontSize=18.sp)
            val group=lines.take(4)
            val rest=lines.drop(group.size).sumOf{it.outgoing}
            val share=if(rest>0)group+Frequency("","Other",rest,0) else group
            val colors=listOf(Color(0xff104fce),Color(0xff2e93fb),Color(0xff75c8fa),Color(0xffc5d9fc),
                if(night)Color(0xffedf3fe)else Color(0xffa7b6ce))
            Row(Modifier.fillMaxWidth().padding(top=8.dp),horizontalArrangement=Arrangement.spacedBy(3.dp)){
                share.forEachIndexed{i,p->
                    Column(Modifier.weight(max(p.outgoing.toFloat(),max(1f,data.departures*.105f)))){
                        if(p.code.isBlank())Text("Other",fontSize=12.sp,maxLines=1)
                        else CarrierBadge(p.code,17)
                        FitLine(p.outgoing.percent(data.departures),14,ink,Modifier.fillMaxWidth(),minimum=9)
                        Box(Modifier.fillMaxWidth().height(20.dp).background(colors[i]))
                        FitLine(p.outgoing.usNumber(),14,secondary,Modifier.fillMaxWidth(),FontWeight.Normal,9)
                    }
                }
            }
            FrequencyTable(lines,true,0)
        }
        if(routes.isNotEmpty()){
            Spacer(Modifier.height(12.dp))
            Text("Busiest Routes",Modifier.padding(bottom=9.dp),fontWeight=FontWeight.SemiBold,fontSize=18.sp)
            FrequencyTable(routes,false,5)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun FrequencyTable(rows:List<Frequency>,airline:Boolean,limit:Int) {
    var open by rememberSaveable{mutableStateOf(false)}
    val label=if(airline)"Busiest Airlines" else "Busiest Routes"
    rows.take(limit).forEach { FrequencyLine(it,airline) }
    if(rows.size>limit)ExpandValues(false,label){open=true}
    if(open)AppBottomSheet(onDismissRequest={open=false},containerColor=canvas,
        sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true)){
        Row(Modifier.fillMaxWidth().padding(horizontal=16.dp),verticalAlignment=Alignment.CenterVertically){
            Text(label,Modifier.weight(1f),fontSize=23.sp,fontWeight=FontWeight.Bold)
            RoundIcon(Icons.Rounded.Close,"Close "+label,{open=false},size=35,fill=divider)
        }
        LazyColumn(Modifier.fillMaxWidth().fillMaxHeight(.82f),contentPadding=PaddingValues(16.dp)){
            items(rows){r->FrequencyLine(r,airline,full=true)}
        }
    }
}
@Composable private fun FrequencyLine(row:Frequency,airline:Boolean,full:Boolean=false) {
    val n=nav
    val a=if(!airline)n.repo.index[row.code] else null
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(7.dp)).background(if(full)paper else Color.Transparent)
        .then(if(a!=null)Modifier.clickable{n.port(a)} else Modifier)
        .padding(horizontal=if(full)10.dp else 2.dp,vertical=if(full)11.dp else 5.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)){
        if(airline)CarrierBadge(row.code,21) else AirportPill(row.code)
        Text(row.name.ifBlank{row.code},Modifier.weight(1f),maxLines=1,overflow=TextOverflow.Ellipsis,
            fontSize=15.sp,fontWeight=FontWeight.Medium)
        Text(row.outgoing.usNumber(),fontWeight=FontWeight.SemiBold,fontSize=16.sp)
        Text(if(row.outgoing==1)"FLIGHT" else "FLIGHTS",fontSize=11.sp,fontWeight=FontWeight.Medium)
    }
}
