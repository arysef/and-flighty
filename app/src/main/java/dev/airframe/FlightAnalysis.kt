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

import android.content.Intent
import android.net.Uri
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

@Composable private fun SmallStat(title:String,text:String,modifier:Modifier=Modifier,accent:Color=ink){
    Column(modifier,verticalArrangement=Arrangement.spacedBy(4.dp)){
        Text(title,color=secondary,fontSize=12.sp,maxLines=2,lineHeight=15.sp)
        Text(text,color=accent,fontSize=16.sp,lineHeight=19.sp,fontWeight=FontWeight.SemiBold,
            maxLines=2,overflow=TextOverflow.Ellipsis)
    }
}

@Composable internal fun ArrivalForecast(f:Flight) {
    val r=f.history ?:return
    if(r.total<=0)return
    FlightPanel {
        PanelTitle("Arrival Forecast")
        Text(f.code+" performance over the last 60 days",fontSize=14.sp,lineHeight=18.sp,color=secondary)
        val mean=r.mean?.takeIf{it>0 && r.late>0}
        val detailed=r.late15!=null && r.late30!=null && r.late45!=null
        val parts=apportionedPercentages(listOf(r.early?:0,r.onTime-(r.early?:0),if(detailed) r.late15!! else r.late,
            if(detailed)r.late30!! else 0,if(detailed)r.late45!! else 0,r.cancelled,r.diverted))
        val late=parts[2]+parts[3]+parts[4]
        val bars=parts.filterIndexed{i,_->(i!=0 || r.early!=null) && (i !in 3..4 || detailed)}
        Row(Modifier.fillMaxWidth().padding(vertical=7.dp), horizontalArrangement=Arrangement.spacedBy(9.dp)){
            SmallStat("Late","$late%", Modifier.weight(.8f))
            SmallStat("Avg. delay",if(mean==null)"—" else duration(mean*MINUTE),Modifier.weight(1.3f))
            SmallStat("Flights",r.total.toString(),Modifier.weight(.9f))
        }
        val rows=buildList{
            if(r.early!=null)add(Triple("Early",r.early,jade))
            add(Triple("On time",r.onTime-(r.early ?:0),Color(0xff46d667)))
            if(r.late15!=null && r.late30!=null && r.late45!=null){
                add(Triple("15m late",r.late15,Color(0xfff4bc32)))
                add(Triple("30m late",r.late30,Color(0xffff8843)))
                add(Triple("45m+ late",r.late45,Color(0xffff3d3c)))
            }else add(Triple("Late",r.late,amber))
            add(Triple("Cancelled",r.cancelled,red))
            add(Triple("Diverted",r.diverted,Color(0xffaf8bf9)))
        }
        Column(verticalArrangement=Arrangement.spacedBy(7.dp)){
            for((idx,data) in rows.withIndex())Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.spacedBy(8.dp)){
                val (label,count,color)=data
                Text(label,Modifier.width(80.dp),fontSize=13.sp,lineHeight=16.sp)
                Box(Modifier.weight(1f).height(18.dp).clip(RoundedCornerShape(5.dp)).background(divider.copy(.64f))){
                    if(count>0)Box(Modifier.fillMaxHeight().fillMaxWidth((count.toFloat()/r.total).coerceIn(0f,1f))
                        .background(color,RoundedCornerShape(5.dp)))
                }
                Text("${bars[idx]}%",Modifier.width(42.dp),fontSize=13.sp,maxLines=1,
                    fontWeight=FontWeight.Medium,textAlign=TextAlign.End)
            }
        }
    }
}

@Composable internal fun InboundPanel(f:Flight){
    val eq=f.equipment
    if(f.inbound.isEmpty() && f.typeName.isBlank() && eq.tail.isBlank())return
    val n=nav
    val t=now
    val previous=f.inbound.firstOrNull()
    val changed=previous!=null && f.conflictsWith(previous)
    val next=previous?.takeUnless{changed}
    val legs=remember(f.inbound,f.equipment.tail){
        if(changed)emptyList() else f.inbound.filterNot{f.conflictsWith(it)}
    }
    val phase=f.phase(t)
    var extended by rememberSaveable(f.id){mutableStateOf(false)}
    val section=RoundedCornerShape(17.dp)
    val shade=if(night)canvas else paper
    Column(Modifier.fillMaxWidth().clip(section).background(shade).border(1.dp,divider,section)){
        Box(Modifier.fillMaxWidth().background(Brush.verticalGradient(
            if(night)listOf(Color(0xff021235),Color(0xff101a36),shade)
            else listOf(Color(0xff518bdd),Color(0xff91c4ef),shade)))){
            Canvas(Modifier.matchParentSize()){
                if(nightSky(shade)){
                    val rng=kotlin.random.Random(951)
                    repeat(93){
                        drawCircle(Color.White.copy(.12f+rng.nextFloat()*.56f),(.33f+.58f*rng.nextFloat()).dp.toPx(),
                            Offset(rng.nextFloat()*size.width,rng.nextFloat()*size.height))
                    }
                }
            }
            Column(Modifier.fillMaxWidth().padding(top=14.dp,start=13.dp,end=13.dp),
                verticalArrangement=Arrangement.spacedBy(6.dp)){
                Text(if(f.isPast(t) || f.manual)"Aircraft" else "Where’s My Plane?",color=Color.White,
                    fontSize=19.sp,letterSpacing=(-.38).sp,fontWeight=FontWeight.SemiBold)
                val model=eq.model.ifBlank{f.typeName}
                Text(listOf(model,eq.tail).filter{it.isNotBlank()}.joinToString(" · ").ifBlank{"Aircraft not assigned"},
                    color=Color.White.copy(.91f),fontSize=16.sp,lineHeight=20.sp,fontWeight=FontWeight.Medium)
                val born=f.localFirstFlight()?.format(DateTimeFormatter.ofPattern("MMM d, yyyy",Locale.US))
                val detail=listOfNotNull(born?.let{"First flight · $it"},f.ageMonths?.let{(if(it>=24)"${it/12} years" else ageString(it))+" old"}).joinToString(" · ")
                if(detail.isNotEmpty())Text(detail,fontSize=13.sp,lineHeight=16.sp,color=Color.White.copy(.83f))
                AircraftProfile(f,Modifier.fillMaxWidth().padding(top=8.dp,bottom=7.dp))
            }
        }
        Column(Modifier.fillMaxWidth().padding(horizontal=14.dp).padding(bottom=14.dp),
            verticalArrangement=Arrangement.spacedBy(9.dp)){
            val upcoming=phase==Phase.SCHEDULED || phase==Phase.BOARDING
            if(changed && upcoming) {
                Chip("AIRCRAFT CHANGE",amber)
                Text("Waiting for the new aircraft’s previous flight.",fontSize=15.sp,lineHeight=20.sp)
            }
            if(next!=null && upcoming){
                val event=next.event(t)
                val arrived=event.reached
                val matching=next.arrival.airport.code==f.from.code
                val at=next.arrival.airport
                val terminal=next.arrival.terminal
                val gate=next.arrival.gate
                val text=when{
                    next.divertedTo!=null->"Previous flight diverted to "+next.divertedTo.code
                    next.cancelled->"Previous flight cancelled"
                    !matching->(if(arrived)"Last arrived at " else "Last scheduled at ")+at.code
                    arrived->"Aircraft has arrived at "+at.code
                    event.landed->"Aircraft landed at "+at.code
                    event.overdue->"Arrival at "+at.code+" unconfirmed"
                    event.landingOverdue->"Landing at "+at.code+" unconfirmed"
                    else->"Inbound from "+next.departure.airport.code
                }
                val more=if(next.cancelled || !matching || next.divertedTo!=null || event.unconfirmed)"" else listOfNotNull(terminal.takeIf{it.isNotBlank()}?.let{at.terminalLabel(it)},
                    gate.takeIf{it.isNotBlank()}?.let{"Gate $it"}).joinToString(" · ")
                val note=when{
                    next.divertedTo!=null->"DIVERTED"
                    next.cancelled->"CANCELLED"
                    !matching->"PREVIOUS FLIGHT"
                    arrived->"ARRIVED AT GATE"
                    event.landed->"LANDED"
                    event.unconfirmed->"AWAITING UPDATE"
                    event.flying->"IN THE AIR"
                    else->"INBOUND AIRCRAFT"
                }
                val tone=when{
                    next.cancelled || next.divertedTo!=null->red
                    arrived && matching->jade
                    event.unconfirmed->amber
                    else->tint
                }
                Chip(note,tone)
                Text(text+(if(more.isNotBlank())"\n$more" else ""),fontSize=16.sp,lineHeight=21.sp)
            }
            if(legs.isNotEmpty()){
                Row(Modifier.fillMaxWidth().background(divider.copy(.38f),RoundedCornerShape(8.dp)).padding(8.dp),
                    verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    Icon(Icons.Rounded.FlightTakeoff,null,Modifier.size(17.dp))
                    Text("This flight",Modifier.weight(1f),fontSize=14.sp,fontWeight=FontWeight.SemiBold)
                    Text(f.status(t),fontSize=13.sp,color=f.color())
                }
                val shown=if(extended)legs else legs.take(2)
                shown.forEachIndexed{i,leg->
                    val arrival=leg.arrival
                    val row=leg.row(t,prefs.clock24)
                    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)
                        .clip(RoundedCornerShape(10.dp)).clickable(enabled=leg.id.isNotBlank(),
                            onClickLabel="Open previous flight "+leg.number) {
                            n.previousFlight(f,leg)
                        },horizontalArrangement=Arrangement.spacedBy(10.dp),verticalAlignment=Alignment.CenterVertically){
                        Box(Modifier.width(20.dp).fillMaxHeight(),contentAlignment=Alignment.Center){
                            Box(Modifier.align(Alignment.TopCenter).width(1.dp).fillMaxHeight(if(i==shown.lastIndex).62f else 1f)
                                .background(secondary.copy(.65f)))
                            Box(Modifier.size(10.dp).background(shade,CircleShape).border(2.dp,secondary,CircleShape))
                        }
                        Column(Modifier.weight(1f).padding(vertical=5.dp),verticalArrangement=Arrangement.spacedBy(3.dp)){
                            Label(leg.number+" · "+leg.departure.airport.code+" → "+arrival.airport.code)
                            Text(leg.departure.airport.city+" to "+arrival.airport.city,
                                fontSize=15.sp,lineHeight=18.sp,fontWeight=FontWeight.Medium)
                            Row(Modifier.fillMaxWidth()){
                                Text(row.clock,Modifier.weight(1f),fontSize=12.sp,
                                    color=if(row.warning && row.status.isEmpty())amber else secondary)
                                if(row.status.isNotBlank())Text(row.status,color=when{
                                    leg.cancelled || leg.divertedTo!=null->red
                                    row.warning->amber
                                    else->jade
                                },fontSize=12.sp)
                            }
                        }
                    }
                }
            }
            if(extended){
                Rule(0)
                if(eq.name.isNotBlank())Text(eq.name,fontSize=15.sp,fontWeight=FontWeight.SemiBold)
                if(eq.registrationCountry.isNotBlank())Label("Registered in "+countryFlag(eq.registrationCountry)+" "+eq.registrationCountry.countryName())
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp)){
                    if(eq.icao.isNotEmpty())SmallStat("ICAO",eq.icao,Modifier.weight(1f))
                    eq.rangeKm?.let{SmallStat("Range",distanceText(it.toDouble(),prefs.kilometers),Modifier.weight(1f))}
                    if(eq.manufacturer.isNotBlank())SmallStat("Maker",eq.manufacturer,Modifier.weight(1f))
                }
                if(f.inbound.isEmpty() && !f.isPast(t))Label("No earlier legs are available for this flight.")
            }
            Text(if(extended)"Show less" else if(legs.size>2)"More legs and aircraft details" else "Aircraft details",
                Modifier.clip(RoundedCornerShape(8.dp)).clickable{extended=!extended}.padding(vertical=5.dp),
                fontSize=14.sp,color=tint,fontWeight=FontWeight.SemiBold)
        }
    }
}

private fun nightSky(c:Color)=c.red<.35f

@Composable internal fun Timetable(f:Flight){
    val view=f.guidance(now)
    val rows=remember(view.departure,view.arrival){ f.timetable(view) }
    val cols=remember(rows){TimingColumn.entries.filter{col->rows.any{col in it.values}}}
    var all by rememberSaveable(f.id){mutableStateOf(false)}
    val hasMore=cols.size>2
    val clock24=prefs.clock24
    val side=rememberScrollState()
    val main=rows.map{it.latest}.filterNotNull().maxByOrNull{it.ordinal}
    FlightPanel{
        PanelTitle("Detailed Timetable")
        Text("Local airport times · "+f.from.code+" to "+view.code,
            fontSize=14.sp,color=secondary)
        if(view.diverted)Label(view.original+" · Only confirmed arrival times are shown",color=amber)
        if(hasMore){
            Switcher(listOf("Latest","All times"),if(all)1 else 0){all=it==1}
        }
        for((i,row) in rows.withIndex()){
            if(i==0 || rows[i-1].group!=row.group){
                if(i!=0)Rule(0)
                Text(row.group.uppercase(Locale.US),fontWeight=FontWeight.Medium,
                    color=secondary,fontSize=12.sp,letterSpacing=(.35).sp)
            }
            val order=if(all)cols else listOfNotNull(TimingColumn.SCHEDULED,row.latest ?: main)
            val available=order.filter{row.values.containsKey(it)}
            if(available.isEmpty() && row.baseline==null && !all) continue
            Row(Modifier.fillMaxWidth().padding(vertical=3.dp),verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.spacedBy(4.dp)){
                Text(row.label,Modifier.weight(1.13f),fontSize=14.sp,lineHeight=17.sp,
                    maxLines=2,overflow=TextOverflow.Ellipsis)
                Row(Modifier.weight(2.35f).then(if(all)Modifier.horizontalScroll(side) else Modifier),
                    horizontalArrangement=Arrangement.spacedBy(5.dp)){
                    for(col in order){
                        val value=row.values[col]
                        val base=row.values[TimingColumn.SCHEDULED]
                        val tone=when{
                            value==null->secondary
                            col==TimingColumn.SCHEDULED || col==TimingColumn.ORIGINAL->ink
                            col==TimingColumn.PREDICTED->tint
                            base!=null && value>base->amber
                            else->jade
                        }
                        Column(if(all)Modifier.width(95.dp) else Modifier.weight(1f),
                            horizontalAlignment=Alignment.End,verticalArrangement=Arrangement.spacedBy(3.dp)){
                            Text(col.label,color=secondary,fontSize=11.sp,lineHeight=14.sp)
                            val valueText=row.text(col,clock24)
                            Text(valueText,fontSize=if(valueText.length>9)12.sp else 13.5.sp,
                                color=tone,fontWeight=FontWeight.Medium,lineHeight=16.sp,textAlign=TextAlign.End)
                        }
                    }
                }
            }
        }
        if(all && cols.size>=3)Label("Swipe to see more times")
    }
}

private fun airlineSite(raw:String,social:String=""):Uri? {
    val clean=raw.trim()
    if(clean.isBlank() || clean.any{it.isWhitespace()})return null
    val candidate=when {
        clean.startsWith("https://")->clean
        clean.startsWith("http://")->"https://"+clean.substringAfter("://")
        social.isNotBlank() && clean.matches(Regex("@?[a-zA-Z0-9_.-]{1,96}")) &&
            !clean.endsWith(".com")->"https://"+social+"/"+clean.removePrefix("@")
        else->"https://"+clean
    }.toHttpUrlOrNull() ?:return null
    if(candidate.scheme!="https" || candidate.username.isNotEmpty() || candidate.password.isNotEmpty() ||
        candidate.port!=443 || !candidate.host.contains('.') || candidate.host.contains(':'))return null
    return Uri.parse(candidate.toString())
}

internal data class AirlineInfo(val airline:Carrier?,val actions:List<Pair<String,Uri>>)

internal fun Flight.airlineInfo(carriers:List<Carrier>):AirlineInfo? {
    val a=carriers.firstOrNull{carrierId.isNotBlank() && it.id==carrierId}
        ?: carriers.firstOrNull{carrier.isNotBlank() && it.code==carrier}
    if(a==null && airlineName.isBlank() && callsign.isBlank() && codeshares.isEmpty())return null
    val actions=buildList {
        if(a!=null){
            val dial=a.phone.filter {it.isDigit() || it=='+'}
            if(dial.length in 6..19)add("Phone" to Uri.fromParts("tel",dial,null))
            airlineSite(a.website)?.let{add("Website" to it)}
            airlineSite(a.twitter,"x.com")?.let{add("X / Twitter" to it)}
            airlineSite(a.facebook,"www.facebook.com")?.let{add("Facebook" to it)}
        }
    }
    return AirlineInfo(a,actions)
}

@Composable internal fun AirlinePanel(f:Flight,info:AirlineInfo){
    val n=nav
    val context=LocalContext.current
    val (a,actions)=info
    FlightPanel{
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(9.dp)){
            if(f.carrier.isNotBlank())CarrierBadge(f.carrier,30)
            Column{
                Text(f.airline.ifBlank{a?.name.orEmpty()}.ifBlank{f.carrier}.ifBlank{"Airline details"},fontWeight=FontWeight.SemiBold,fontSize=18.sp)
                if(!a?.alliance.isNullOrBlank())Label(a!!.alliance)
            }
        }
        for(pair in actions.chunked(2)){
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(7.dp)){
                for((title,url) in pair){
                    Box(Modifier.weight(1f).clip(RoundedCornerShape(8.dp)).background(divider.copy(.69f))
                        .clickable{
                            val intent=Intent(if(url.scheme=="tel")Intent.ACTION_DIAL else Intent.ACTION_VIEW,url)
                            runCatching{context.startActivity(intent)}.onFailure{n.message("Couldn’t open this link.")}
                        }.padding(vertical=9.dp,horizontal=3.dp),contentAlignment=Alignment.Center){
                        Text(title.uppercase(Locale.US),fontSize=12.sp,fontWeight=FontWeight.Medium)
                    }
                }
            }
        }
        val call=a?.callsign.orEmpty().ifBlank{f.callsign}
        if(call.isNotBlank() || f.carrier.isNotBlank() || !a?.icao.isNullOrBlank()){
            Label("ATC")
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(11.dp)){
                if(call.isNotBlank())SmallStat("Callsign",call,Modifier.weight(1.5f))
                if(!a?.icao.isNullOrBlank())SmallStat("ICAO",a!!.icao,Modifier.weight(1f))
                if(f.carrier.isNotBlank())SmallStat("IATA",f.carrier,Modifier.weight(1f))
            }
        }
        if(f.callsign.isNotBlank() && call!=f.callsign)Label("Flight callsign · "+f.callsign)
        if(f.codeshares.isNotEmpty()) {
            Rule(0)
            Label("CODESHARES")
            Text(f.codeshares.joinToString("  ·  "),fontSize=14.sp,lineHeight=20.sp)
        }
    }
}

@Composable internal fun RouteHistory(f:Flight) {
    val s=state
    val n=nav
    val t=now
    val source=s.library.visible
    val metric=prefs.kilometers
    val past=remember(f.id,f.from.code,f.destination.code,source,t/HOUR){f.ownHistory(source,t)}
    if(past.isEmpty())return
    var more by rememberSaveable(f.id){mutableStateOf(false)}
    FlightPanel(Modifier.padding(vertical=7.dp)){
        PanelTitle("My History on This Route"){more=!more}
        Text(f.from.code+" → "+f.destination.code,fontSize=15.sp,color=secondary)
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
            SmallStat("Flights",past.size.usNumber(),Modifier.weight(.8f))
            SmallStat("Distance",distanceText(past.sumOf{it.kilometers},metric),Modifier.weight(1.28f))
            SmallStat("Flight time",gateTimeText(past.sumOf{it.blockMinutes.toLong()}),Modifier.weight(1.05f))
        }
        if(more){
            for(record in past.take(12)){
                Rule(0)
                Row(Modifier.fillMaxWidth().clickable{n.detail(record)}.padding(vertical=5.dp),
                    verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    CarrierBadge(record.carrier,20)
                    Text(record.code,fontSize=14.sp,fontWeight=FontWeight.Medium,modifier=Modifier.weight(1f))
                    Label(record.from.format(record.originalStart,"MMM d, yyyy"))
                    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight,null,Modifier.size(16.dp),tint=secondary)
                }
            }
            if(past.size>12)TextButton({n.home(Section.PASSPORT)}){Text("Open Passport")}
        }
    }
}

@Composable internal fun UpdatesPanel(f:Flight,open:()->Unit){
    val first=f.updates.firstOrNull() ?:return
    FlightPanel(onClick=open){
        PanelTitle("Updates",open)
        Row(Modifier.height(IntrinsicSize.Min),horizontalArrangement=Arrangement.spacedBy(9.dp)){
            Box(Modifier.width(12.dp).fillMaxHeight(),contentAlignment=Alignment.TopCenter){
                Box(Modifier.fillMaxHeight().padding(top=7.dp).width(1.dp).background(divider))
                Box(Modifier.padding(top=4.dp).size(9.dp).background(canvas,CircleShape).border(2.dp,secondary,CircleShape))
            }
            Column(verticalArrangement=Arrangement.spacedBy(5.dp)){
                Text(first.title+if(first.body.isNotBlank())" · "+first.body else "",
                    fontSize=15.sp,lineHeight=19.sp,maxLines=3,overflow=TextOverflow.Ellipsis)
                Label(eventTime(first.at,if(prefs.clock24)"MMM d · HH:mm z" else "MMM d · h:mm a z"))
            }
        }
    }
}
