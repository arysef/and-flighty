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


@Composable internal fun FlightPanel(
    modifier:Modifier=Modifier, onClick:(()->Unit)?=null,
    content:@Composable ColumnScope.()->Unit
){
    val shape=RoundedCornerShape(17.dp)
    Column(modifier.fillMaxWidth().clip(shape)
        .background(if(night)canvas else paper).border(1.dp,divider,shape)
        .then(if(onClick!=null)Modifier.clickable(onClick=onClick) else Modifier)
        .padding(horizontal=14.dp,vertical=13.dp),
        verticalArrangement=Arrangement.spacedBy(9.dp),content=content)
}

@Composable internal fun PanelTitle(text:String,action:(()->Unit)?=null) {
    Row(Modifier.fillMaxWidth().then(if(action!=null)Modifier.clickable(onClick=action) else Modifier),
        verticalAlignment=Alignment.CenterVertically) {
        Text(text,Modifier.weight(1f),fontWeight=FontWeight.SemiBold,fontSize=19.sp,
            lineHeight=23.sp,letterSpacing=(-.38).sp)
        if(action!=null)Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight,"Open "+text,
            Modifier.size(20.dp),tint=secondary)
    }
}
@Composable internal fun DetailTitle(f:Flight,copyNumber:()->Unit,close:()->Unit) {
    val day=remember(f.from,f.originalStart) {f.from.format(f.originalStart,"EEE, MMM d").uppercase(Locale.US)}
    val large=LocalDensity.current.fontScale>1.18f
    Column(Modifier.fillMaxWidth()
        .background(canvas,RoundedCornerShape(topStart=28.dp,topEnd=28.dp))
        .padding(start=15.dp,end=14.dp,top=if(large)11.dp else 15.dp,bottom=if(large)6.dp else 9.dp)){
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(9.dp)){
            CarrierBadge(f.carrier,32)
            Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment=Alignment.CenterVertically){
                    Text(f.code,modifier=if(f.number.isBlank())Modifier else Modifier.clip(RoundedCornerShape(5.dp))
                        .clickable(onClickLabel="Copy flight number",onClick=copyNumber),
                        color=secondary,fontWeight=FontWeight.SemiBold,fontSize=13.sp,lineHeight=16.sp,maxLines=1)
                    Text("  ·  $day",color=secondary,fontWeight=FontWeight.SemiBold,
                        fontSize=13.sp,lineHeight=16.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                }
                val from=f.from.city.ifBlank{f.from.code}
                val view=f.guidance(now)
                val to=view.city
                val wrapTo=if(to.length<=15)to.replace(' ','\u00a0') else to
                Text(if(view.arrival==null)"$from departure" else "$from to $wrapTo",fontWeight=FontWeight.SemiBold,
                    fontSize=22.sp,lineHeight=25.sp,letterSpacing=(-.53).sp,
                    maxLines=2,overflow=TextOverflow.Ellipsis)
            }
            RoundIcon(Icons.Rounded.Close,"Close flight",close,Modifier.align(Alignment.Top),39,fill=divider)
        }
    }
}

@Composable internal fun FlightStatePanel(f:Flight,updates:()->Unit,locate:()->Unit){
    val t=now
    val phase=f.phase(t)
    val arrived=phase==Phase.ARRIVED
    val waiting=f.pendingReport(t,phase)
    val warning=phase in setOf(Phase.CANCELLED,Phase.DIVERTED)
    val urgent=(phase==Phase.BOARDING || phase==Phase.SCHEDULED) && f.dep.boardingUrgent
    val late=when {
        arrived->f.arr.asOf(t).let{it.observedDelta ?: it.gateTime.delta}
        phase==Phase.EN_ROUTE || phase==Phase.TAXI_IN->f.arr.gateTime.asOf(t).liveDelta
        else->f.dep.gateTime.asOf(t).liveDelta
    }
    val color=when{
        warning || urgent && f.dep.boarding=="Gate closed" -> red
        waiting!=null || urgent || (late ?: 0)>0 -> amber
        phase==Phase.UNCONFIRMED || f.manual -> secondary
        else -> if(night)Color(0xff10d784) else jade
    }
    val inbound=f.incomingAtOrigin()
    val leg=inbound?.event(t)
    val beforeDeparture=phase==Phase.SCHEDULED || phase==Phase.BOARDING
    val stops=if(inbound!=null && beforeDeparture && waiting==null && f.dep.boarding.isBlank())
        f.inboundStopsAway(t,phase)?.stopsAwayLabel() else null
    val justOff=f.departureHeadline(t)
    val n=nav
    val arrivalDelay=if(justOff==null)f.arrivalDelayAt(t) else null
    val title=when {
        urgent -> f.dep.boarding
        justOff!=null -> justOff
        else -> f.countdown(t)
    }
    val latest=when{
        waiting!=null->waiting.note(f,t,prefs.clock24)
        f.dateOnly->"Times not recorded"
        f.manual && phase==Phase.UNCONFIRMED->"Manually entered"
        phase==Phase.DIVERTED -> "Scheduled for "+f.to.code
        phase==Phase.CANCELLED -> "Check with "+f.airlineName.ifBlank{"the airline"}
        beforeDeparture ->when{
            urgent -> f.dep.boardingTime(t,prefs.clock24)?.let{"Reported "+it} ?: "Check with the airline"
            f.dep.boarding.isNotBlank()->f.dep.boardingReport(t,prefs.clock24)
            f.inbound.firstOrNull()?.let{f.conflictsWith(it)}==true->"Aircraft assignment updated"
            f.inbound.firstOrNull()?.divertedTo!=null->"Inbound flight diverted"
            inbound?.cancelled==true->"Inbound flight cancelled"
            leg?.unconfirmed==true && !leg.landed->"Inbound status pending"
            f.dep.gateTime.prediction!=null && f.dep.gateTime.prediction!=f.dep.gateTime.official->
                "Predicted "+f.from.clock(f.dep.gateTime.prediction,prefs.clock24)+(stops?.let{" · $it"} ?: "")
            leg?.reached==true->"Inbound aircraft has arrived"
            leg?.landed==true->"Your plane has landed at "+f.from.code
            stops!=null && leg?.flying==true->"Flying from "+inbound.departure.airport.code+" · "+stops
            stops!=null->"Your plane is "+stops
            leg?.flying==true->"Inbound aircraft is flying"
            inbound!=null->"Track inbound aircraft"
            f.manual->"Manually entered"
            f.dep.gateTime.estimate!=null -> "Airline estimate"
            else ->"Scheduled"
        }
        phase==Phase.TAXI_OUT->"Taxiing to runway"
        phase==Phase.TAXI_IN->"Taxiing to gate"
        justOff!=null->f.countdown(t)
        phase==Phase.EN_ROUTE->f.inAirSummary(t,prefs.clock24,state.delaySource(f,t))
        phase==Phase.ARRIVED && f.belt.isNotBlank()->"Baggage claim "+f.belt
        arrived->f.arr.gateTime.actual?.takeIf{it<=t}?.let {
            "At "+f.destination.code+" · "+f.destination.clock(it,prefs.clock24)
        } ?: "At "+f.destination.code
        else->phase.label
    }
    val showAirport:()->Unit={n.go(Page.AirportPage(f.destination,n.page as? Page.Detail,compareArrival=true))}
    val action=when {
        arrivalDelay!=null -> showAirport
        beforeDeparture && f.inbound.isNotEmpty() -> locate
        f.updates.isNotEmpty() -> updates
        else -> null
    }
    val actionLabel=when {
        arrivalDelay!=null -> "See ${f.destination.code} arrival delays"
        action===locate -> "Track inbound aircraft"
        else -> "See flight updates"
    }
    val r=RoundedCornerShape(16.dp)
    Column(Modifier.fillMaxWidth().clip(r).background(if(night && color==Color(0xff10d784))Color(0xff04281d) else color.copy(.105f))
        .border(1.dp,color.copy(.16f),r)
        .then(if(action!=null)Modifier.clickable(role=Role.Button,onClickLabel=actionLabel,onClick=action) else Modifier)
        .padding(horizontal=13.dp,vertical=11.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
        val airborne=phase==Phase.EN_ROUTE
        // When an inbound is linked, the entire departure summary opens it.
        // Update history remains available in the flight menu and timeline.
        val history=!beforeDeparture && f.updates.isNotEmpty()
        val updatesBadge:@Composable ()->Unit={
            Text("Updates",
                Modifier.testTag("status-updates").clip(CircleShape).clickable(role=Role.Button,onClick=updates)
                    .background(color.copy(.125f)).padding(horizontal=9.dp,vertical=4.dp),
                color=color,fontWeight=FontWeight.SemiBold,fontSize=11.sp,lineHeight=13.sp,
                maxLines=1,overflow=TextOverflow.Ellipsis)
        }
        // Keep room for a full second line, e.g. "Gate arrival predicted
        // 59m early". On narrow screens stack the two actions vertically.
        val viewport=LocalWindowInfo.current.containerSize.width
        val expandedType=with(LocalDensity.current) {
            viewport.toDp() < 68.dp+214.dp*fontScale
        }
        val topBadge=airborne && history && !expandedType
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(8.dp)){
            Text(title,modifier=Modifier.weight(1f),color=color,fontWeight=FontWeight.SemiBold,
                fontSize=if(beforeDeparture)18.sp else 17.sp,lineHeight=22.sp,letterSpacing=(-.19).sp)
            if(topBadge)updatesBadge()
        }
        if(latest!=title || history && !topBadge && !expandedType || action===locate) {
            Row(verticalAlignment=Alignment.CenterVertically,modifier=Modifier.fillMaxWidth(),
                horizontalArrangement=Arrangement.spacedBy(if(action===locate)1.dp else 7.dp)){
                if(latest==title)Spacer(Modifier.weight(1f))
                else Text(latest,color=color.copy(.94f),fontSize=if(airborne || beforeDeparture)15.5.sp else 13.5.sp,
                    lineHeight=if(airborne || beforeDeparture)20.sp else 17.sp,letterSpacing=if(airborne || beforeDeparture)(-.17).sp else 0.sp,
                    maxLines=if(airborne || waiting!=null)Int.MAX_VALUE else if(expandedType)4 else 2,
                    overflow=TextOverflow.Ellipsis,modifier=Modifier.weight(1f,fill=action!==locate))
                if(history && !topBadge && !expandedType)updatesBadge()
                else if(action===locate || arrivalDelay!=null)Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight,null,Modifier.size(18.dp),tint=color)
            }
        }
        if(expandedType && history)updatesBadge()
        state.timingNote(f,t)?.let{Text(it,color=amber,fontSize=13.sp,lineHeight=17.sp,fontWeight=FontWeight.Medium)}
    }
}

@Composable internal fun GateRow(f:Flight,departure:Boolean,inboundOf:String?=null) {
    val n=nav
    val t=now
    val view=f.guidance(t)
    val stop=if(departure)view.departure else view.arrival
    if(stop==null) {
        Text("Diversion airport pending",fontWeight=FontWeight.SemiBold,color=red,fontSize=17.sp)
        Label("Check with "+f.airlineName.ifBlank{"the airline"}+" for the new destination.")
        return
    }
    val a=stop.airport
    val time=stop.gateTime.best ?: stop.runway.best
    val delta=stop.gateTime.liveDelta
    val phase=view.phase
    val actual=stop.gateTime.actual!=null
    val unknown=!f.manual && stop.gateTime.elapsedUnconfirmed(t)
    val cancelled=phase==Phase.CANCELLED
    val predicted=stop.gateTime.predictedOnly
    val tone=when{
        cancelled || phase==Phase.DIVERTED && !departure->red
        unknown || (delta ?:0)>0 ->amber
        predicted && delta==null->tint
        stop.gateTime.estimate==null && !actual && !predicted->ink
        night->Color(0xff0ac879)
        else->jade
    }
    val status=when {
        f.dateOnly->if(departure)"Departure date" else "Arrival time not recorded"
        cancelled->"Cancelled"
        phase==Phase.DIVERTED && !departure->when {
            actual->"Arrived after diversion"
            stop.runway.actual!=null->"Landed after diversion"
            else->"Arrival time pending"
        }
        unknown->stop.gateTime.timeKind(t)
        predicted && delta==null->"Predicted"
        predicted && delta==0->"Predicted on time"
        predicted && delta!=null->duration(abs(delta)*MINUTE)+(if(delta<0)" Early" else " Late")+" · Predicted"
        delta==null && !actual -> "Scheduled"
        delta==null->if(departure)"Departed" else "Arrived"
        delta==0->"On Time"
        delta<0->duration(-delta*MINUTE)+" Early"
        else->duration(delta*MINUTE)+" Late"
    }
    val desc=when {
        f.dateOnly || cancelled || time==null -> ""
        actual && t-time in 0 until MINUTE -> "Just now"
        actual && t-time in MINUTE until DAY -> duration(t-time)+" ago"
        actual -> a.format(time,"EEE, MMM d · z")
        unknown && t-time in MINUTE until DAY -> duration(t-time)+" overdue"
        time>t && time-t<DAY -> (if(departure)"Departs in " else "Arrives in ")+duration(time-t)
        else -> a.format(time,"MMM d · z")
    }
    val airportName=remember(a) {
        a.name.replace(" International Airport"," Intl.").removeSuffix(" Airport")
    }
    val terminal=stop.terminal
    val baggage=if(!departure)view.belt else ""
    val target=stop.copy(airport=a).airfield(departure,f.key,inboundOf)
    val openAirport:()->Unit={n.go(Page.AirportPage(a,Page.Detail(f,inboundOf),departure))}
    val predictedLabel=when{
        stop.gate.isNotBlank()->""
        stop.predictedGate.isNotBlank()->"Predicted gate "+stop.predictedGate
        stop.gateRange.isNotBlank()->"Likely gates "+stop.gateRange
        stop.concourse.isNotBlank()->"Likely concourse "+stop.concourse
        else->""
    }
    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(3.dp)){
        Row(Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick=openAirport).padding(vertical=4.dp),
            verticalAlignment=Alignment.CenterVertically){
            Icon(Icons.Rounded.ArrowCircleUp,null,
                Modifier.size(18.dp).rotate(if(departure)45f else 135f),tint=ink)
            Spacer(Modifier.width(5.dp))
            Text(a.code+" · "+airportName,Modifier.weight(1f,fill=false),
                fontWeight=FontWeight.SemiBold,fontSize=16.sp,maxLines=1,overflow=TextOverflow.Ellipsis,
                letterSpacing=(-.26).sp)
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight,"Open "+a.code, Modifier.size(20.dp),tint=ink)
        }
        val display=if(view.diverted && !departure && !actual)"—" else if(!f.dateOnly)a.clock(time,prefs.clock24)
            else if(departure) f.from.format(f.originalStart,"MMM d, yyyy") else a.city.ifBlank { a.code }
        val previous=stop.gateTime.scheduled?.takeIf{!cancelled && delta!=null && delta!=0}
            ?.let{a.clock(it,prefs.clock24)}
        ScheduleAndGates(display,previous,tone,cancelled,if(departure)"Departure" else "Arrival") {
            if(baggage.isNotBlank())GateBadge(Icons.Rounded.Luggage,baggage,"Baggage claim",openAirport)
            if(stop.gate.isNotBlank())GateBadge(if(departure) Icons.Rounded.NorthEast else Icons.Rounded.SouthEast,
                stop.gate,"Gate") {n.go(target)}
            else if(!view.disrupted && !actual && predictedLabel.isBlank() && !f.manual &&
                (if(departure)view.before else phase!=Phase.ARRIVED && phase!=Phase.UNCONFIRMED))
                Text("Gate pending",fontSize=12.sp,color=secondary)
        }
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.Top,horizontalArrangement=Arrangement.spacedBy(6.dp)){
            Text(buildAnnotatedString{
                withStyle(SpanStyle(color=if(tone==ink)secondary else tone,fontWeight=FontWeight.Medium)){append(status)}
                if(desc.isNotBlank()) append(" · "+desc)
            },Modifier.weight(1f),color=secondary,fontSize=13.sp,lineHeight=17.sp)
            if(terminal.isNotBlank())Text(a.terminalLabel(terminal),
                Modifier.widthIn(max=144.dp).clip(RoundedCornerShape(6.dp)).clickable{n.go(target)},fontSize=13.sp,color=secondary,lineHeight=17.sp)
        }
        if(predictedLabel.isNotBlank())Label(predictedLabel,color=tint)
        val airportDelay=stop.delayAt(t)
        if(airportDelay!=null && !actual && !cancelled) {
            val prefix=if(state.delaySource(f,t,stop)==DelaySource.SAVED)"Last report · " else ""
            Label(prefix+a.code+" delays average "+duration(airportDelay*MINUTE),color=amber)
        }
    }
}

/** Always measure gate and baggage codes before choosing a clock size. Longer
 * codes or a large system type size can put badges on a second line. */
@Composable private fun ScheduleAndGates(
    time:String, previous:String?, tone:Color, cancelled:Boolean, kind:String, badges:@Composable ()->Unit,
) {
    androidx.compose.ui.layout.Layout(content={
        androidx.compose.ui.layout.Layout(modifier=Modifier.semantics(mergeDescendants=true) {
            contentDescription=kind+" "+time+(previous?.let{", originally scheduled for "+it}?:"")
        },content={
            BasicText(time,maxLines=1,overflow=TextOverflow.Ellipsis,
                autoSize=TextAutoSize.StepBased(minFontSize=16.sp,maxFontSize=34.sp,stepSize=.5.sp),
                style=TextStyle(color=tone,fontWeight=FontWeight.SemiBold,letterSpacing=(-1.1).sp,
                    textDecoration=if(cancelled)TextDecoration.LineThrough else TextDecoration.None))
            if(previous!=null)Text(previous,color=secondary,fontSize=14.sp,
                letterSpacing=(-.2).sp,fontWeight=FontWeight.Normal,maxLines=1,
                textDecoration=TextDecoration.LineThrough)
        }){labels,limits->
            // On a narrow arrival row, keep the yellow signs beside the
            // current clock and the original time immediately below it.
            val old=labels.getOrNull(1)?.measure(limits)
            val spacing=5.dp.roundToPx()
            val stack=old!=null && limits.maxWidth<old.width+spacing+138.sp.roundToPx()
            val reservation=if(old==null || stack)0 else old.width+spacing
            val current=labels.first().measure(limits.copy(maxWidth=limits.maxWidth-reservation))
            val y=when{
                old==null->0
                stack->current.height
                else->(current[androidx.compose.ui.layout.FirstBaseline]-old[androidx.compose.ui.layout.FirstBaseline]).coerceAtLeast(0)
            }
            val w=if(stack)maxOf(current.width,old?.width?:0) else current.width+reservation
            layout(w,maxOf(current.height,y+(old?.height?:0))){
                current.placeRelative(0,0)
                old?.placeRelative(if(stack)0 else current.width+spacing,y)
            }
        }
        badges()
    },modifier=Modifier.fillMaxWidth()) { items,c ->
        val loose=c.copy(minWidth=0,minHeight=0)
        val gap=7.dp.roundToPx()
        val signs=items.drop(1).map { it.measure(loose) }
        val room=c.maxWidth-signs.sumOf{it.width+gap}
        val separate=signs.isNotEmpty() && room<138.sp.roundToPx()
        val clock=items.first().measure(loose.copy(maxWidth=if(separate)c.maxWidth else room))
        val rows=mutableListOf<MutableList<androidx.compose.ui.layout.Placeable>>()
        var width=0
        for (sign in signs) {
            if(rows.isEmpty() || width+sign.width>c.maxWidth) {
                rows.add(mutableListOf())
                width=0
            }
            rows.last().add(sign)
            width+=sign.width+gap
        }
        val rowSizes=rows.map{line->line.maxOf{it.height}}
        val h=if(separate)clock.height+rowSizes.sum()+gap*rows.size
            else maxOf(clock.height,rowSizes.firstOrNull()?:0)
        layout(c.maxWidth,h) {
            clock.placeRelative(0,if(separate)0 else (h-clock.height)/2)
            var y=if(separate)clock.height+gap else 0
            rows.forEachIndexed { index,line ->
                var x=if(separate)0 else c.maxWidth-line.sumOf{it.width+gap}+gap
                val rowHeight=if(separate)rowSizes[index] else h
                for(sign in line) {
                    sign.placeRelative(x,y+(rowHeight-sign.height)/2)
                    x+=sign.width+gap
                }
                y+=rowHeight+gap
            }
        }
    }
}

@Composable private fun GateBadge(icon:ImageVector,label:String,description:String,action:()->Unit) {
    val r=RoundedCornerShape(7.dp)
    Row(Modifier.semantics(mergeDescendants=true) { liveRegion=LiveRegionMode.Polite }
        .clip(r).background(Color(0xffffc71f))
        .clickable(onClickLabel="Open $description",onClick=action).padding(horizontal=6.dp,vertical=5.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(3.dp)){
        Icon(icon,description,Modifier.size(17.dp),tint=Color(0xff141210))
        Text(label,color=Color(0xff17130c),fontWeight=FontWeight.Bold,fontSize=15.sp,lineHeight=18.sp)
    }
}

@Composable internal fun FlightSpan(f:Flight,open:()->Unit){
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(9.dp)).clickable(enabled=!f.dateOnly,onClick=open).padding(vertical=4.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(7.dp)){
        Icon(Icons.Rounded.Schedule,null,Modifier.size(16.dp),tint=secondary)
        val view=f.guidance(now)
        Text(if(view.disrupted)"Flight times" else (if(f.dateOnly)"" else duration(f.end-f.start)+" · ")+milesText(f.miles),fontSize=13.sp,color=secondary)
        Box(Modifier.weight(1f).height(1.dp).background(divider))
        if(!view.disrupted && f.signedDays!=0)Text(when(f.signedDays){1->"+1 day";-1->"−1 day";else->"${f.signedDays} days"},fontSize=12.sp,color=secondary)
    }
}

internal enum class TicketPart { ALL, BOOKING, SEAT, NOTE, PASTE }

@Composable internal fun TicketSpots(f:Flight,onEdit:(TicketPart)->Unit) {
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min),horizontalArrangement=Arrangement.spacedBy(12.dp)){
        for(booking in listOf(true,false)){
            val value=if(booking)f.ticket.booking else f.ticket.seat
            val title=if(booking)"Booking Code" else "Seat"
            val part=if(booking)TicketPart.BOOKING else TicketPart.SEAT
            val valueText=when{
                !booking && value.isBlank() && f.ticket.cabin.isNotBlank()->f.ticket.cabin
                !booking && value.isNotBlank() && f.ticket.cabin.isNotBlank()->value+" · "+f.ticket.cabin
                else->value
            }
            FlightPanel(Modifier.weight(1f).fillMaxHeight(),onClick={onEdit(part)}){
                Row(verticalAlignment=Alignment.CenterVertically,modifier=Modifier.fillMaxWidth().heightIn(min=28.dp)) {
                    Icon(if(booking)Icons.Rounded.ConfirmationNumber else Icons.Rounded.AirlineSeatReclineNormal,
                        null,Modifier.size(22.dp),tint=ink)
                    Spacer(Modifier.weight(1f))
                    if(booking && value.isBlank()) Text("PASTE",Modifier.background(tint.copy(.14f),RoundedCornerShape(6.dp))
                        .clip(RoundedCornerShape(6.dp)).clickable{onEdit(TicketPart.PASTE)}
                        .padding(horizontal=7.dp,vertical=6.dp),fontWeight=FontWeight.SemiBold,
                        fontSize=12.sp,color=tint)
                }
                Text(title,fontWeight=FontWeight.SemiBold,fontSize=16.sp,lineHeight=20.sp,
                    letterSpacing=(-.22).sp)
                Spacer(Modifier.weight(1f))
                Text(valueText.ifBlank{"Tap to Edit"},color=if(valueText.isEmpty())secondary else tint,
                    fontSize=14.sp,lineHeight=18.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
            }
        }
    }
}
@Composable internal fun LeavePreview(f:Flight,edit:()->Unit){
    val leave=f.leaveAt
    val t=now
    val due=leave!=null && leave>t && leave-t<=HOUR
    val sub=when {
        leave==null->"Plan your trip to "+f.from.code
        leave>t -> "Leave in "+duration(leave-t)
        else->"Planned departure · "+f.from.format(leave,"MMM d")
    }
    val inkColor=if(due)amber else ink
    Box(Modifier.fillMaxWidth().heightIn(min=95.dp).clip(RoundedCornerShape(17.dp))
        .background(if(night)canvas else paper).border(1.dp,divider,RoundedCornerShape(17.dp))
        .clickable(onClick=edit)){
        val route=tint
        val streets=secondary.copy(.12f)
        Canvas(Modifier.align(Alignment.CenterEnd).size(108.dp,92.dp)){
            val w=size.width
            val h=size.height
            for (i in 0..5) drawLine(streets,Offset(w*(i*.22f+.12f),0f),
                Offset(w*(i*.22f-.25f),h),2.dp.toPx())
            for(i in 0..3)drawLine(streets,Offset(0f,h*(i*.31f-.11f)),
                Offset(w,h*(i*.31f+.22f)),1.6.dp.toPx())
            val line=Path().apply{
                moveTo(w*.32f,h*.31f)
                lineTo(w*.24f,h*.53f)
                lineTo(w*.675f,h*.67f)
                lineTo(w*.77f,h*.48f)
            }
            drawPath(line,route.copy(.7f),style=androidx.compose.ui.graphics.drawscope.Stroke(
                width=3.dp.toPx(),cap=StrokeCap.Round,join=StrokeJoin.Round))
            drawCircle(Color(0xff9b8bef),6.dp.toPx(),Offset(w*.32f,h*.31f))
            drawCircle(Color.White.copy(.85f),2.dp.toPx(),Offset(w*.32f,h*.31f))
        }
        Icon(Icons.Rounded.Flight, null, Modifier.align(Alignment.CenterEnd).padding(end=12.dp)
            .size(25.dp).background(tint,CircleShape).padding(4.dp).rotate(70f),tint=Color.White)
        Column(Modifier.padding(start=14.dp,top=12.dp,end=88.dp,bottom=12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
            Icon(Icons.AutoMirrored.Rounded.DirectionsWalk,null,Modifier.size(22.dp),tint=inkColor)
            Text(if(leave==null)"Time to Leave" else "Leave at "+f.from.clock(leave,prefs.clock24),
                color=inkColor,fontWeight=FontWeight.SemiBold,fontSize=17.sp,lineHeight=20.sp)
            Text(sub,color=secondary,fontSize=14.sp,lineHeight=18.sp)
        }
    }
}

@Composable private fun Fact(icon:ImageVector,title:String,detail:String,c:Color=ink,click:(()->Unit)?=null){
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
        .background(if(night)canvas else paper).border(1.dp,divider,RoundedCornerShape(14.dp))
        .then(if(click!=null)Modifier.clickable(onClick=click) else Modifier)
        .padding(horizontal=13.dp,vertical=11.dp),verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(11.dp)){
        Icon(icon,null,Modifier.size(23.dp),tint=c)
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)){
            Text(title,fontSize=15.sp,fontWeight=FontWeight.Medium,lineHeight=18.sp)
            if(detail.isNotBlank())Text(detail,fontSize=13.sp,color=secondary,lineHeight=17.sp)
        }
        if(click!=null) Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight,null,Modifier.size(17.dp),tint=secondary)
    }
}
@Composable internal fun GoodToKnow(f:Flight,checkIn:(()->Unit)?=null) {
    val n=nav
    val t=now
    if(!f.hasBriefing(t))return
    val zone=f.zoneChange()
    val slot=f.dep.atcSlot.takeIf{f.guidance(t).before}
    Text("Good to Know",fontSize=20.sp,fontWeight=FontWeight.SemiBold,letterSpacing=(-.4).sp)
    if(f.dep.boarding.isNotBlank() && f.guidance(t).before)Fact(Icons.Rounded.FlightTakeoff,"Boarding",
        f.dep.boardingReport(t,prefs.clock24),if(f.dep.boardingUrgent)f.color() else tint)
    val window=f.checkInWindow(t)
    if(window!=null && window.highlight!=null){
        val moment=window.highlight!!
        Fact(Icons.Rounded.CheckCircleOutline,window.state.label,
            f.from.format(moment,"MMM d · ")+f.from.clock(moment,prefs.clock24)+" "+f.from.format(moment,"z"),
            if(window.close==moment)amber else tint,checkIn)
    }
    if(slot!=null)Fact(Icons.Rounded.Timer,"Air traffic slot",f.from.clock(slot,prefs.clock24)+" "+f.from.format(slot,"z"),tint)
    for((index,stop) in listOf(f.dep,f.arr).withIndex()){
        val saved=stop.savedWeather(t) && !f.isPast(t)
        val weatherStamp=if(saved && stop.weatherUpdated!=null && stop.weatherUpdated<=t)
            stop.airport.format(stop.weatherUpdated,if(prefs.clock24)"MMM d, HH:mm z" else "MMM d, h:mm a z") else null
        if(stop.weather.isNotBlank() || stop.temperatureC!=null){
            val condition=stop.weather.lowercase(Locale.US)
            val (icon,c)=when{
                "thunder" in condition || "storm" in condition->Icons.Rounded.Thunderstorm to Color(0xffad91ff)
                "rain" in condition || "shower" in condition|| "drizzle" in condition->Icons.Rounded.WaterDrop to tint
                "snow" in condition || "ice" in condition->Icons.Rounded.AcUnit to Color(0xff89bbff)
                "mist" in condition || "fog" in condition->Icons.Rounded.BlurOn to secondary
                "cloud" in condition || "overcast" in condition ->Icons.Rounded.Cloud to Color(0xff88b2db)
                stop.weatherNight -> Icons.Rounded.DarkMode to Color(0xff9daff3)
                else->Icons.Rounded.WbSunny to Color(0xffffb119)
            }
            val detail=stop.weatherDescription(prefs.kilometers)+if(saved)" · Saved"+(weatherStamp?.let{" $it"} ?: "") else ""
            Fact(icon,if(index==0)"Departure Weather" else "Arrival Weather",detail,c){
                n.go(Page.AirportPage(stop.airport,n.page as? Page.Detail,departing=index==0,weatherFirst=true))
            }
        }
        stop.reasonAt(t)?.let { reason ->
            val direction=if(index==0)" departures" else " arrivals"
            val stamp=stop.delayUpdated?.let{stop.airport.format(it,if(prefs.clock24)"MMM d · HH:mm z" else "MMM d · h:mm a z")}
            val prefix="Last report".takeIf{state.delaySource(f,t,stop)==DelaySource.SAVED}
            Fact(Icons.Rounded.Schedule,stop.airport.code+direction,
                listOfNotNull(prefix,reason,stamp).joinToString(" · "),amber){n.port(stop.airport)}
        }
        for(warning in stop.warnings.filter{it.isNotBlank()}.distinct()) {
            val historical=saved || f.isPast(t)
            val title=stop.airport.code+if(historical)" · Saved weather alert" else " weather alert"
            Fact(Icons.Rounded.WarningAmber,title,listOfNotNull(weatherStamp,warning).joinToString("\n"),
                if(historical)secondary else amber){
                n.go(Page.AirportPage(stop.airport,n.page as? Page.Detail,departing=index==0,weatherFirst=true))
            }
        }
    }
    if(zone!=0)Fact(Icons.Rounded.History,zoneDuration(zone)+" Time Zone Change",
        f.destination.clock(f.end,prefs.clock24)+" arrival is "+f.from.clock(f.end,prefs.clock24)+
            dayShift(f.destination.date(f.end),f.from.date(f.end))+" "+f.from.city+" time")
    for(notice in f.currentNotices(t)){
        val port=notice.port(f)
        Fact(Icons.Rounded.Info,notice.heading(),notice.description(f,t,prefs.clock24),
            if(notice.starts!=null && t<notice.starts)tint else amber,
            if(port==null)null else ({ n.port(port) }))
    }
}
