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

internal val Boolean.flightListTitle get() = if(this) "My Flights" else "Friends’ Flights"

@Composable
internal fun SearchDestination(mine:Boolean, change:(Boolean)->Unit) {
    var opened by remember { mutableStateOf(false) }
    Box {
        Row(Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClickLabel="Change flight list"){opened=true}
            .padding(vertical=6.dp).testTag("search-destination"),verticalAlignment=Alignment.CenterVertically) {
            BasicText(buildAnnotatedString {
                withStyle(SpanStyle(color=secondary)) { append("Tap flight to add to ") }
                withStyle(SpanStyle(color=ink,fontWeight=FontWeight.SemiBold)) { append(mine.flightListTitle) }
            },modifier=Modifier.weight(1f,fill=false),style=LocalTextStyle.current.copy(fontSize=16.sp,lineHeight=20.sp),
              autoSize=TextAutoSize.StepBased(13.sp,16.sp,.5.sp),maxLines=2)
            Icon(Icons.Rounded.ExpandMore,null,Modifier.size(20.dp))
        }
        DropdownMenu(opened,{opened=false},shape=RoundedCornerShape(20.dp),containerColor=paper) {
            for(personal in listOf(true,false)) {
                DropdownMenuItem({Text(personal.flightListTitle,fontWeight=FontWeight.Medium)},
                    onClick={opened=false;change(personal)},
                    leadingIcon={Icon(if(personal)Icons.Rounded.Person else Icons.Rounded.PeopleAlt,null,tint=if(personal)iris else tint)},
                    trailingIcon={if(personal==mine) Icon(Icons.Rounded.Check,null,tint=tint)})
            }
        }
    }
}

@Composable
internal fun FlightTimes(f:Flight,modifier:Modifier=Modifier) {
    if(f.dateOnly){
        Text(f.from.format(f.originalStart,"MMM d, yyyy"),modifier,fontWeight=FontWeight.Medium,fontSize=15.sp)
        return
    }
    Row(modifier,horizontalArrangement=Arrangement.spacedBy(6.dp),verticalAlignment=Alignment.CenterVertically) {
        val view=f.guidance(now)
        val waiting=f.pendingReport(now,view.phase)
        for (departure in listOf(true,false)) {
            val stop=if(departure)view.departure else view.arrival
            val tone=when {
                view.disrupted -> red
                waiting?.departure==departure || (stop?.gateTime?.liveDelta ?: 0)>0 -> amber
                else -> jade
            }
            Row(Modifier.weight(1f),verticalAlignment=Alignment.CenterVertically) {
                Icon(Icons.AutoMirrored.Rounded.Outbound,null,Modifier.size(18.dp)
                    .rotate(if(departure) 0f else 90f),tint=tone)
                Spacer(Modifier.width(4.dp))
                val time=if(departure)f.from.clock(view.start,prefs.clock24) else if(view.disrupted)view.clock(prefs.clock24) else f.to.clock(view.end,prefs.clock24)
                BasicText(time,
                    modifier=Modifier.weight(1f,fill=false),
                    style=LocalTextStyle.current.copy(color=tone,fontSize=16.sp,fontWeight=FontWeight.Medium,
                        letterSpacing=(-.38).sp),
                    maxLines=1,autoSize=TextAutoSize.StepBased(11.sp,16.sp,.5.sp))
                if(!departure && !view.disrupted && f.signedDays!=0)
                    Text((if(f.signedDays>0) "+" else "")+f.signedDays,fontSize=10.sp,
                        modifier=Modifier.align(Alignment.Top).padding(start=1.dp),color=tone)
            }
        }
    }
}

@Composable internal fun AirborneLabel(f:Flight,t:Long,phase:Phase) {
    val next=f.nextAirEvent(phase,t)
    if(next==null) {
        FitLine(if(phase==Phase.EN_ROUTE)"In the air" else phase.label,14,secondary,minimum=10)
        return
    }
    val (name,at)=next
    val verb=if(name=="Gate Arrival")"Arriving" else name
    val remaining=at-t
    val delay=(if(phase==Phase.TAXI_OUT)f.dep else f.arr).gateTime.asOf(t).liveDelta
    BasicText(buildAnnotatedString {
        withStyle(SpanStyle(color=secondary)) {append(if(remaining<MINUTE)"$verb " else "$verb in ")}
        withStyle(SpanStyle(color=if((delay?:0)>0) amber else jade,fontWeight=FontWeight.Medium)){
            append(if(remaining<MINUTE)"now" else duration(remaining))
        }
    },style=LocalTextStyle.current.copy(fontSize=14.sp),maxLines=1,
        autoSize=TextAutoSize.StepBased(11.sp,14.sp,.5.sp),overflow=TextOverflow.Ellipsis)
}

@Composable internal fun FlightStage(phase:Phase,modifier:Modifier=Modifier,traveller:Flight?=null,countdown:String="",waiting:Boolean=false) {
    val (icon,label) = if(waiting) Icons.Rounded.Schedule to "PENDING" else when(phase) {
        Phase.EN_ROUTE -> Icons.Rounded.Flight to "IN AIR"
        Phase.TAXI_IN -> Icons.Rounded.FlightLand to "TAXIING"
        Phase.TAXI_OUT -> Icons.Rounded.FlightTakeoff to "TAXIING"
        Phase.ARRIVED -> Icons.Rounded.FlightLand to "LANDED"
        Phase.BOARDING -> Icons.AutoMirrored.Rounded.AirplaneTicket to "BOARD"
        Phase.CANCELLED -> Icons.Rounded.Close to "CANCELED"
        Phase.DIVERTED -> Icons.Rounded.Directions to "DIVERTED"
        Phase.UNCONFIRMED -> Icons.Rounded.History to "PAST"
        Phase.SCHEDULED -> Icons.Rounded.FlightTakeoff to countdown
    }
    val color=if(waiting)amber else if(phase==Phase.CANCELLED || phase==Phase.DIVERTED)red else secondary
    Column(modifier,horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(6.dp)) {
        if(traveller!=null) {
            Box(Modifier.size(48.dp)) {
                val account=state.library.cloud
                val person=traveller.sharedTraveler || account.accountId=="sample" && traveller.user.startsWith("guest-")
                if(person || traveller.mine) {
                    val name=if(traveller.mine)account.initial.ifBlank{"Me"} else traveller.owner.ifBlank{"?"}
                    TravellerImage(if(traveller.mine)account.accountId else traveller.user,name,37)
                } else UnknownTraveller(37)
                Box(Modifier.align(Alignment.BottomEnd).size(25.dp).background(canvas,CircleShape)
                    .padding(2.dp).background(divider,CircleShape),contentAlignment=Alignment.Center) {
                    Icon(icon,null,Modifier.size(13.dp).rotate(if(!waiting && phase==Phase.EN_ROUTE)90f else 0f),tint=color)
                }
            }
        } else Box(Modifier.size(28.dp).background(divider.copy(.62f),CircleShape),contentAlignment=Alignment.Center){
            Icon(icon,null,Modifier.size(17.dp).rotate(if(!waiting && phase==Phase.EN_ROUTE)90f else 0f),tint=color)
        }
        if(label.isNotEmpty())BasicText(label,style=LocalTextStyle.current.copy(color=color,fontSize=12.sp,
            fontWeight=FontWeight.Medium,textAlign=TextAlign.Center),
            autoSize=TextAutoSize.StepBased(9.sp,12.sp,.5.sp),maxLines=1)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ScheduleResult(f:Flight,existing:Flight?,direct:Boolean,mine:Boolean,select:()->Unit) {
    val n=nav
    val t=now
    val phase=f.phase(t)
    val waiting=f.pendingReport(t,phase)
    val action=if(direct)"Add ${f.code} to ${mine.flightListTitle}" else "Open ${f.code}"
    val preview="Preview ${f.code}"
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).testTag("result-"+f.id)
        .combinedClickable(interactionSource=null,indication=RowPress,onClickLabel=action,onLongClickLabel=preview,onLongClick={n.detail(f)},onClick=select)
        .padding(top=12.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(7.dp)){
        val countdown=departureCountdown(f,t)
        if(countdown==null)FlightStage(phase,Modifier.width(56.dp).padding(bottom=12.dp),waiting=waiting!=null)
        else Column(Modifier.width(60.dp).padding(bottom=12.dp),horizontalAlignment=Alignment.CenterHorizontally,
            verticalArrangement=Arrangement.spacedBy(3.dp)){
            BasicText(countdown.first,style=LocalTextStyle.current.copy(color=ink,fontSize=32.sp,
                fontWeight=FontWeight.SemiBold,letterSpacing=(-.92).sp),maxLines=1,autoSize=TextAutoSize.StepBased(21.sp,32.sp,.5.sp))
            Text(countdown.second,fontSize=if(countdown.second.length>5)11.sp else 12.sp,
                fontWeight=FontWeight.Medium,color=secondary,maxLines=1)
        }
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(7.dp)) {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                CarrierBadge(f.carrier,17)
                Spacer(Modifier.width(4.dp))
                Text(f.code,color=secondary,fontSize=14.sp,fontWeight=FontWeight.Medium,maxLines=1)
                Spacer(Modifier.width(6.dp))
                Box(Modifier.weight(1f),contentAlignment=Alignment.CenterEnd){
                    when {
                        existing!=null -> Text(when{existing.archived->"Archived";existing.id!=f.id->"Saved as "+existing.code;existing.mine->"In My Flights";else->"Following"},
                            color=jade,fontSize=14.sp,fontWeight=FontWeight.SemiBold,maxLines=1)
                        waiting!=null -> FitLine(waiting.brief,14,amber,minimum=10)
                        phase.flying -> AirborneLabel(f,t,phase)
                        phase==Phase.SCHEDULED && (f.dep.gateTime.asOf(t).liveDelta?:0)==0->BasicText(buildAnnotatedString{
                            withStyle(SpanStyle(color=secondary)){append("Departs ")}
                            withStyle(SpanStyle(color=jade,fontWeight=FontWeight.Medium)){append("On Time")}
                        },style=LocalTextStyle.current.copy(fontSize=14.sp),maxLines=1,autoSize=TextAutoSize.StepBased(11.sp,14.sp,.5.sp))
                        phase==Phase.ARRIVED && f.arr.gateTime.delta!=null -> {
                            val delay=f.arr.gateTime.delta?:0
                            Text(when {delay==0->"On time";delay>0->duration(delay*MINUTE)+" late"
                                else->duration(-delay*MINUTE)+" early"},fontSize=14.sp,color=if(delay>0)amber else jade)
                        }
                        else -> Text(f.status(t),color=f.color(),fontSize=14.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                    }
                }
            }
            Row(verticalAlignment=Alignment.CenterVertically) {
                Text(f.from.code,fontWeight=FontWeight.SemiBold,fontSize=19.sp)
                Text(" to ",fontSize=17.sp)
                Text(f.guidance(t).code,fontWeight=FontWeight.SemiBold,fontSize=19.sp)
                Spacer(Modifier.weight(1f))
                IconButton({n.detail(f)},modifier=Modifier.size(27.dp)){
                    Icon(Icons.Rounded.Info,preview,Modifier.size(19.dp),tint=secondary)
                }
            }
            FlightTimes(f)
            if(f.operatingCode.isNotBlank() && f.operatingCode!=f.code)Label("Operated as "+f.operatingCode)
            Spacer(Modifier.height(1.dp))
            Rule(0)
        }
    }
}

@Composable internal fun ArrivalChoice(
    title:String,subtitle:String,country:String,city:Boolean=false,airport:Airport?=null,matched:Boolean=false,select:()->Unit,
) {
    val n=nav
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(11.dp)).clickable(onClick=select).padding(vertical=5.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(11.dp)) {
        Box(Modifier.size(26.dp)) {
            val flag=countryFlag(country)
            Box(Modifier.size(24.dp).clip(CircleShape).background(divider),contentAlignment=Alignment.Center){
                if(flag.isNotEmpty())Text(flag,fontSize=20.sp,lineHeight=23.sp)
                else Icon(Icons.Rounded.Place,null,Modifier.size(17.dp))
            }
            if(city)Icon(Icons.Rounded.LocationCity,"All airports",Modifier.align(Alignment.BottomEnd)
                .background(canvas,CircleShape).size(13.dp).padding(1.dp),tint=secondary)
        }
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(2.dp)){
            Text(title,fontSize=17.sp,lineHeight=22.sp,letterSpacing=(-.38).sp,maxLines=1,
                overflow=TextOverflow.Ellipsis,fontWeight=FontWeight.Medium)
            Text(buildAnnotatedString {
                val initial=subtitle.substringBefore(" · ")
                withStyle(SpanStyle(color=if(matched)tint else secondary)){append(initial)}
                append(subtitle.drop(initial.length))
            },color=secondary,fontSize=14.sp,lineHeight=18.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
        }
        if(airport!=null)IconButton({n.port(airport)},Modifier.size(39.dp)){
            Icon(Icons.Rounded.Info,"View "+airport.code+" airport",Modifier.size(19.dp),tint=secondary)
        }
    }
}
@Composable internal fun AirportChoice(a:Airport,q:String,select:()->Unit){
    ArrivalChoice(a.searchName(),listOf(a.code,a.icao,a.city).filter{it.isNotBlank()}.joinToString(" · "),
        a.country,airport=a,matched=a.code.equals(q,true),select=select)
}
@Composable internal fun CityChoice(m:MetroArea,q:String,select:()->Unit){
    ArrivalChoice(m.name,m.code+" · "+m.count+" airports",m.country,city=true,
        matched=m.code.equals(q,true),select=select)
}

@Composable internal fun RouteOptions(
    rows:List<Flight>,showCodeshares:Boolean,carrier:String,toggle:()->Unit,select:(String)->Unit,
) {
    val companies=remember(rows){
        rows.filter{it.carrier.isNotBlank()}.distinctBy{it.carrier}
            .map{it.carrier to it.airline.ifBlank{it.carrier}}.sortedBy{it.second}
    }
    var open by remember{mutableStateOf(false)}
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical=6.dp),
        horizontalArrangement=Arrangement.spacedBy(7.dp),verticalAlignment=Alignment.CenterVertically) {
        if(carrier.isBlank()){
            BoardButton("Codeshares",if(showCodeshares)Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff,
                showCodeshares,drop=false,click=toggle)
        }
        Box {
            val title=if(carrier.isBlank())"All Airlines" else companies.find{it.first==carrier}?.second?:carrier
            Row(Modifier.clip(CircleShape).border(.75.dp,divider,CircleShape).clickable{open=true}
                .padding(start=12.dp,end=7.dp,top=7.dp,bottom=7.dp),verticalAlignment=Alignment.CenterVertically) {
                Text(title,fontSize=14.sp,lineHeight=17.sp,maxLines=1,fontWeight=FontWeight.Medium)
                Icon(Icons.Rounded.ExpandMore,null,Modifier.size(17.dp))
            }
            DropdownMenu(open,{open=false},Modifier.heightIn(max=420.dp),shape=RoundedCornerShape(22.dp),containerColor=paper) {
                for((code,name) in listOf("" to "All Airlines")+companies){
                    DropdownMenuItem(text={Text(name,maxLines=2,overflow=TextOverflow.Ellipsis)},
                        onClick={select(code);open=false},
                        leadingIcon={if(code.isNotBlank())CarrierBadge(code,23) else Icon(Icons.Rounded.Flight,null)},
                        trailingIcon={if(code==carrier)Icon(Icons.Rounded.Check,null,tint=tint)})
                }
            }
        }
    }
}
