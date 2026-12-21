package dev.airframe

import androidx.activity.compose.BackHandler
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

import androidx.compose.ui.graphics.drawscope.clipRect

@Composable private fun Transfer.tone()=when(status){
    TransferStatus.TIGHT -> amber
    TransferStatus.OVERLAP,TransferStatus.CANCELED,TransferStatus.DIVERTED,TransferStatus.RISK -> red
    TransferStatus.RELAXED,TransferStatus.NORMAL -> jade
    else -> tint
}
private val Transfer.title:String get()=when(status){
    TransferStatus.CANCELED->"Flight canceled"
    TransferStatus.DIVERTED->"Airport changed"
    TransferStatus.OVERLAP->"Flights overlap"
    TransferStatus.RISK->"Connection at risk"
    TransferStatus.UNKNOWN->if(kind==StopKind.CHANGE)"Connection at $label" else kind.label
    else->status.label+" "+kind.label.lowercase()
}

@Composable internal fun ConnectionLink(transfer:Transfer,showOther:String?=null){
    val n=nav
    val f=transfer
    val boarding=f.departure.urgentBoarding(now)?.takeIf{f.valid}
    val tone=if(boarding!=null)f.departure.color() else f.tone()
    val other=if(showOther==f.arrival.key)f.departure else f.arrival
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(15.dp)).background(tone.copy(.091f))
        .clickable(role=Role.Button,onClickLabel="Open Connection Assistant"){
            n.go(Page.TransferGuide(f.arrival.key,f.departure.key))
        }.testTag("transfer-link").heightIn(min=52.dp).padding(start=12.dp,end=6.dp,top=10.dp,bottom=10.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
        Icon(Icons.Rounded.SwapVert,null,Modifier.size(22.dp),tone)
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(2.dp)){
            val remaining=f.countdown(now)
            val summary=when{
                !f.valid->f.title
                boarding!=null->f.departure.code+" · "+boarding
                remaining!=null->remaining
                f.span<0->f.length+" at "+f.label
                f.kind==StopKind.AIRPORTS->f.length+" · "+f.label
                else->f.length+" "+f.kind.label.lowercase()+" at "+f.label
            }
            Text(summary,fontSize=15.sp,lineHeight=18.sp,fontWeight=FontWeight.SemiBold,color=tone)
            if(remaining!=null || boarding!=null) {
                val stop=f.departure.dep
                Label(listOfNotNull(f.label,stop.gate.takeIf{it.isNotBlank()}?.let{"Gate "+it},
                    if(boarding!=null)stop.boardingTime(now,prefs.clock24) else stop.boarding.takeIf{it.isNotBlank()}).joinToString(" · "))
            } else if(showOther!=null)Label(other.code+"  ·  "+other.from.code+" to "+other.destination.code)
            else if(f.guide!=null)Label("Connection Assistant")
        }
        if(boarding==null && f.valid && f.status!=TransferStatus.UNKNOWN && f.span>=0)Chip(f.status.label,tone)
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight,null,Modifier.size(19.dp),secondary)
    }
}

@Composable private fun TimingScale(trip:Transfer) {
    val minTime=trip.guide?.minimum?.takeIf{it>0}?:return
    val shade=trip.tone()
    val window=(trip.guide.rangeMax?:0).takeIf{it>=minTime}?:minTime
    val rangeEnd=maxOf(minTime*2f,window*1.25f,(trip.guide.relaxedMin?:0)*1.1f)
    val minPoint=minTime/rangeEnd
    val point=animateFloatAsState((trip.span.toFloat()/MINUTE/rangeEnd).coerceIn(0f,1f),
        spring(.85f,321f),label="Transfer margin")
    val outline=canvas
    val muted=secondary
    val text=if(night)Color(0xff121115)else Color.White
    val colors=remember{Brush.horizontalGradient(listOf(Color(0xffeb4342),Color(0xfffa9528),
        Color(0xffebc73b),Color(0xff47cc83)))}
    val rangeStart=((trip.guide.rangeMin?:minTime).coerceAtMost(minTime)/rangeEnd).coerceIn(0f,1f)
    BoxWithConstraints(Modifier.fillMaxWidth().padding(top=5.dp,bottom=1.dp)) {
        val width=maxWidth
        val tagWidth=minOf(width*.67f,155.dp)
        val px=with(LocalDensity.current){width.toPx()}
        val badge=with(LocalDensity.current){tagWidth.toPx()}
        Column{
            Box(Modifier.width(tagWidth).offset{IntOffset((point.value*px-badge/2)
                .coerceIn(0f,(px-badge).coerceAtLeast(0f)).roundToInt(),0)},
                contentAlignment=Alignment.Center){
                val message=if(trip.span<0)"Overlap" else trip.length+" at "+trip.label
                BasicText(message.uppercase(Locale.US),Modifier.clip(CircleShape).background(shade)
                    .padding(vertical=4.dp,horizontal=9.dp),
                    style=TextStyle(color=text,fontWeight=FontWeight.Bold),maxLines=1,
                    autoSize=TextAutoSize.StepBased(9.sp,12.sp,.5.sp))
            }
            Canvas(Modifier.fillMaxWidth().height(42.dp)){
                val y=size.height*.58f
                val x=point.value*size.width
                val r=6.dp.toPx()
                val left=rangeStart*size.width; val right=window/rangeEnd*size.width
                clipRect(left,5.dp.toPx(),right,size.height){
                    val dx=6.dp.toPx()
                    var pos=left-size.height
                    while(pos<right){
                        drawLine(muted.copy(.17f),Offset(pos,size.height),Offset(pos+size.height,0f),1.4.dp.toPx())
                        pos+=dx
                    }
                }
                drawRoundRect(colors,Offset(0f,y-r),Size(size.width,2*r),CornerRadius(r))
                val minAt=minPoint*size.width
                drawLine(outline,Offset(minAt,y-r-3),Offset(minAt,y+r+3),2.dp.toPx())
                drawLine(shade,Offset(x,0f),Offset(x,y),2.6.dp.toPx())
                drawCircle(outline,r*1.23f,Offset(x,y));drawCircle(shade,r,Offset(x,y))
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                Text("RISKY",fontSize=11.sp,color=secondary,fontWeight=FontWeight.SemiBold)
                Text("MIN. "+duration(minTime*MINUTE),fontSize=11.sp,color=secondary,fontWeight=FontWeight.Bold)
                Text("LONGER",fontSize=11.sp,color=secondary,fontWeight=FontWeight.SemiBold)
            }
        }
    }
}

@Composable private fun TransferHeader(trip:Transfer) {
    val boarding=trip.departure.urgentBoarding(now)?.takeIf{trip.valid}
    val shade=if(boarding!=null)trip.departure.color() else trip.tone()
    val left=trip.countdown(now)?.takeIf{boarding==null}
    val delta=trip.difference
    var about by rememberSaveable {mutableStateOf(false)}
    Column(Modifier.fillMaxWidth().padding(horizontal=16.dp),horizontalAlignment=Alignment.CenterHorizontally) {
        Text(if(boarding!=null)trip.departure.code+" · "+boarding else trip.title,
            color=if(boarding!=null)shade else ink,fontWeight=FontWeight.Bold,fontSize=27.sp,lineHeight=31.sp,
            letterSpacing=(-.7).sp,textAlign=TextAlign.Center)
        Spacer(Modifier.height(6.dp))
        val note=when{
            boarding!=null -> "Confirm boarding with "+trip.departure.airlineName.ifBlank{"the airline"}+". "+
                "Boarding can close before departure."
            trip.status==TransferStatus.CANCELED->"A flight has been canceled. Check your itinerary with the airline."
            trip.status==TransferStatus.DIVERTED->if(trip.arrival.guidance(now).diverted)
                trip.arrival.guidance(now).detail+". The onward flight departs from "+trip.departure.from.code+"."
                else "The onward flight was diverted. Confirm your itinerary with the airline."
            trip.span<0->"The next departure is "+duration(-trip.span)+" before the inbound gate arrival."
            delta==null && trip.kind==StopKind.AIRPORTS->"You’ll need to change airports."
            delta==null->"No minimum time was supplied for this stop."
            delta<0->duration(-delta)+" below the minimum."
            delta==0L->"This matches the minimum."
            else->duration(delta)+" above the minimum."
        }
        Text(buildAnnotatedString{
            if(boarding==null && trip.valid && trip.span>=0)withStyle(SpanStyle(color=shade,fontWeight=FontWeight.SemiBold)){
                append(trip.length+" between flights. ")
            }
            append(note)
        },textAlign=TextAlign.Center,fontSize=16.sp,lineHeight=21.sp)
        if(left!=null)Text(left,Modifier.padding(top=8.dp),
            fontWeight=FontWeight.SemiBold,color=shade,fontSize=17.sp)
        if(boarding==null && trip.valid && trip.guide?.minimum!=null){
            Column(Modifier.fillMaxWidth().clickable(onClickLabel="Explain the connection estimate"){about=!about}){
                TimingScale(trip)
                Row(Modifier.align(Alignment.CenterHorizontally).padding(top=9.dp),verticalAlignment=Alignment.CenterVertically){
                    Text("How this estimate works",fontSize=13.sp,color=tint)
                    Icon(if(about)Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,null,Modifier.size(18.dp),tint)
                }
            }
            AnimatedVisibility(about) {
                Column(Modifier.padding(top=9.dp).background(paper,RoundedCornerShape(13.dp)).padding(13.dp)) {
                    Label("Airframe compares the latest gate times with the minimum and timing ranges supplied by Flighty. The airline can close boarding earlier.")
                    val minimum=trip.guide.minimum
                    Label("Minimum connection time · "+duration(minimum*MINUTE))
                    if(trip.scheduled>=0)Label("Original connection · "+duration(trip.scheduled))
                }
            }
        }
    }
}

@Composable private fun TransferLeg(f:Flight,arriving:Boolean,active:Boolean) {
    val n=nav
    val view=f.guidance(now)
    if(view.disrupted) {
        Box(Modifier.padding(horizontal=13.dp)){
            SheetCard { Line(Icons.Rounded.Report,f.code+" · "+view.detail,
                if(view.diverted)view.original else f.from.code+" → "+f.to.code,color=red){n.detail(f)} }
        }
        return
    }
    val place=if(arriving)f.arr else f.dep
    val clock=if(arriving)f.end else f.start
    val past=place.gateTime.actual!=null
    val delta=place.gateTime.delta
    val predicted=place.gateTime.estimate==null && !past && place.gateTime.prediction!=null
    val tone=when {
        f.cancelled || !active -> red
        predicted->tint
        delta==null->ink
        delta>0->amber
        else->jade
    }
    val label=when {
        f.cancelled->"Canceled"
        predicted->"Predicted"
        delta==null->"Scheduled"
        delta==0->"On time"
        delta>0->duration(delta*MINUTE)+" late"
        else->duration(-delta*MINUTE)+" early"
    }
    val gate=place.gate.ifBlank { place.predictedGate }
    val unknown=place.gate.isBlank()
    val role=if(arriving)"Arrival" else "Departure"
    Column(Modifier.fillMaxWidth().padding(horizontal=13.dp).clip(RoundedCornerShape(17.dp))
        .background(paper).clickable(role=Role.Button,onClickLabel="Open "+f.code){n.detail(f)}
        .padding(horizontal=14.dp,vertical=14.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(7.dp)){
            CarrierBadge(f.carrier,17)
            Text(f.code+"  ·  "+role+" at "+place.airport.code,Modifier.weight(1f),
                fontSize=14.sp,fontWeight=FontWeight.SemiBold)
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight,null,Modifier.size(19.dp),secondary)
        }
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
            Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)){
                if(gate.isNotBlank()) {
                    val fill=if(unknown)Color(0xffe7dfff) else Color(0xffffda43)
                    Row(Modifier.clip(RoundedCornerShape(8.dp)).background(fill)
                        .clickable(role=Role.Button,onClickLabel="Open gate map"){n.go(place.airfield(!arriving,f.key))}
                        .padding(horizontal=8.dp,vertical=5.dp),verticalAlignment=Alignment.CenterVertically){
                        Icon(if(unknown)Icons.Rounded.AutoAwesome else if(arriving)Icons.Rounded.SouthEast else Icons.Rounded.NorthEast,
                            null,Modifier.size(19.dp),Color(0xff191722))
                        FitLine(gate,20,Color(0xff191722),Modifier.padding(start=2.dp),FontWeight.Bold)
                    }
                    if(unknown)Label("Predicted gate")
                }else Label(place.gateRange.ifBlank{place.concourse}.ifBlank{"Gate pending"})
                if(place.terminal.isNotBlank())Label(place.terminalLabel)
                if(arriving && f.belt.isNotBlank())Label("Belt "+f.belt)
            }
            Column(Modifier.weight(1.08f),horizontalAlignment=Alignment.End,verticalArrangement=Arrangement.spacedBy(2.dp)){
                FitLine(place.airport.clock(clock,prefs.clock24),29,tone,weight=FontWeight.SemiBold)
                Text(label,fontSize=13.sp,fontWeight=FontWeight.Medium,color=tone)
            }
        }
        Label(place.airport.format(clock,"EEE, MMM d · z")+"  ·  "+f.from.code+" → "+f.destination.code)
    }
}

@Composable private fun TransferInstruction(step:TransferStage,last:Boolean) {
    val (symbol,bg,fg)=when(step.purpose){
        StepPurpose.TRAIN ->Triple(Icons.Rounded.Train,Color(0xffccd9ff),Color(0xff3947c5))
        StepPurpose.BUS ->Triple(Icons.Rounded.DirectionsBus,Color(0xffc1ebff),Color(0xff236398))
        StepPurpose.CAR ->Triple(Icons.Rounded.DirectionsCar,Color(0xffdaebff),Color(0xff26568b))
        StepPurpose.CLAIM,StepPurpose.RECHECK->Triple(Icons.Rounded.Luggage,Color(0xffffe79b),Color(0xffbb5904))
        StepPurpose.PASSPORT->Triple(Icons.Rounded.Book,Color(0xffffcbbe),Color(0xffb01d24))
        StepPurpose.CUSTOMS->Triple(Icons.Rounded.AssignmentTurnedIn,Color(0xfff6cce5),Color(0xff971f52))
        StepPurpose.SECURITY->Triple(Icons.Rounded.Security,Color(0xffffc4ba),Color(0xffb11c1d))
        StepPurpose.WALK->Triple(Icons.AutoMirrored.Rounded.DirectionsWalk,Color(0xffe7e9ec),Color(0xff282a30))
        StepPurpose.LOUNGE->Triple(Icons.Rounded.Weekend,Color(0xffddc6ff),Color(0xff55279d))
        else->Triple(Icons.Rounded.NearMe,Color(0xffdce1fa),Color(0xff283450))
    }
    val line=divider
    Row(Modifier.fillMaxWidth().padding(horizontal=19.dp).height(IntrinsicSize.Min),
        horizontalArrangement=Arrangement.spacedBy(13.dp)){
        Box(Modifier.width(44.dp).fillMaxHeight().drawBehind{
            if(!last) drawLine(line,Offset(center.x,17.dp.toPx()),Offset(center.x,size.height),2.3.dp.toPx())
        }){
            Box(Modifier.size(44.dp).shadow(2.dp,CircleShape)
                .background(Brush.linearGradient(listOf(bg,bg.copy(.93f))),CircleShape),contentAlignment=Alignment.Center){
                Icon(symbol,null,Modifier.size(25.dp),fg)
            }
        }
        Column(Modifier.weight(1f).padding(top=3.dp,bottom=if(last)8.dp else 20.dp),
            verticalArrangement=Arrangement.spacedBy(4.dp)){
            val fallback=when(step.purpose){
                StepPurpose.RECHECK->"Recheck bags"
                StepPurpose.CLAIM->"Baggage claim"
                StepPurpose.PASSPORT->"Passport control"
                else->step.purpose.name.lowercase(Locale.US).replaceFirstChar {it.uppercase()}
            }
            Text(step.title.ifBlank{fallback},fontWeight=FontWeight.SemiBold,fontSize=17.sp,lineHeight=21.sp)
            val lo=step.low
            if(lo!=null && step.minutes)Label(if(step.high!=null && step.high>lo)"$lo–${step.high} min" else "$lo min")
            if(step.description.isNotEmpty())Text(step.description,fontSize=14.sp,lineHeight=19.sp,color=secondary)
        }
    }
}

@Composable internal fun TransferPage(page:Page.TransferGuide){
    val n=nav
    val screen=state
    val transfer=screen.library.transfers.firstOrNull{
        it.arrival.key==page.arriving && it.departure.key==page.departing
    }
    if(transfer==null) {
        PageColumn("Connection Assistant"){ Label("This connection is no longer on your itinerary.") }
        return
    }
    val a=transfer.arrival
    val b=transfer.departure
    val guide=transfer.guide
    val stages=remember(guide){
        guide?.stages?.ifEmpty{guide.steps.map{TransferStage(it,"",StepPurpose.GENERAL)}}.orEmpty()
    }
    val track=remember(transfer){listOf(a,b)}
    val scroll=rememberLazyListState()
    val bar=WindowInsets.statusBars.asPaddingValues().calculateTopPadding()+4.dp
    val age=screen.library.cloud.refreshedAt
    val current=now
    LaunchedEffect(page,screen.connected,screen.online){
        if(screen.connected && screen.online && !screen.settings.sample)n.repo.refresh(manual=false,minAge=25_000L)
    }
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
        val top=(maxHeight*.184f).coerceIn(bar+17.dp,192.dp)
        val sheet=rememberMapSheet(scroll,top,bar,maxHeight,minimum=206.dp)
        // Connection Assistant borrows the tab's route styling, but its
        // two-leg camera and return position belong to this guide alone.
        var expanded by rememberSaveable(page){mutableStateOf(false)}
        val framing=rememberMapFraming(page.arriving,page.departing,a.from.pos,a.destination.pos,b.destination.pos,prefs.mapStyle)
        val entry=remember(page,expanded){if(expanded)Entry(Page.MapView(track)) else null}
        val full=rememberExpandedMap(entry)
        if(expanded && n.page==page && prefs.globeEnabled)DarkNavigationEdge()
        val show={expanded=true}
        BackHandler(expanded && LocalPanelVisible.current){expanded=false}
        RouteMap(n.repo.map,track,current,Modifier.fillMaxSize().previewUnderMap(full),night=night,
            topSpace=bar.value+6,bottomSpace=10f,viewport=(top.value+26)/maxHeight.value,previewGestures=true,
            uncovered={sheet.extra},onExpand=show,homeStyle=true,flightFraming=framing)
        FullTabMap(full,sheet,bar,connection=framing.view,close={expanded=false})
        Box(Modifier.fillMaxWidth().dismissForMap(full,true).mapPreview(top,sheet).mapSemantics("Connection map",show).safeMapSides()){
            RoundIcon(Icons.Rounded.Map,"Open connection map",show,Modifier.align(Alignment.TopEnd)
                .padding(top=bar+6.dp,end=13.dp),40,Color(0xcc262634),Color.White)
        }
        LazyColumn(Modifier.fillMaxSize().dismissForMap(full,panel=sheet)
            .padding(top=bar,start=7.dp,end=7.dp).flightSheet(sheet,canvas)
            .testTag("transfer-list"),state=scroll,overscrollEffect=null){
            item("header"){Spacer(Modifier.height(top-bar))}
            stickyHeader("route"){
                Row(Modifier.fillMaxWidth().background(canvas).mapHandle(sheet)
                    .padding(start=15.dp,end=10.dp,top=9.dp,bottom=8.dp),
                    verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(7.dp)){
                    val port=if(transfer.valid)transfer.label else "Connection changed"
                    Text(buildAnnotatedString {
                        append(a.from.code+"  ·  ")
                        withStyle(SpanStyle(color=ink,fontWeight=FontWeight.Bold)){append(port)}
                        append("  ·  "+b.destination.code)
                    },Modifier.background(paper,CircleShape).clickable(enabled=transfer.valid,onClickLabel="Open "+a.to.code){n.port(a.to)}
                        .padding(horizontal=11.dp,vertical=6.dp),color=secondary,fontSize=14.sp,
                        fontWeight=FontWeight.Medium,maxLines=1)
                    Spacer(Modifier.weight(1f))
                    RoundIcon(Icons.Rounded.Close,"Close connection",n::back,size=40,fill=divider)
                }
            }
            if(screen.settings.sample)item{Box(Modifier.fillMaxWidth(),contentAlignment=Alignment.Center){Label("Sample connection")}}
            if(screen.connected && (!screen.online || age>0 && current-age>15*MINUTE))item{
                Label((if(!screen.online)"Offline" else "Last known times")+
                    if(age>0)" · Updated "+eventTime(age,"MMM d · h:mm a")else "",
                    Modifier.padding(horizontal=19.dp,vertical=5.dp),amber)
            }
            item{TransferHeader(transfer);Spacer(Modifier.height(18.dp))}
            item{TransferLeg(a,true,transfer.valid);Spacer(Modifier.height(16.dp))}
            if(transfer.valid && stages.isNotEmpty()){
                itemsIndexed(stages){i,s->TransferInstruction(s,i==stages.lastIndex)}
            } else item{
                val label=when{
                    !transfer.valid->"The original transfer no longer applies."
                    guide?.preparing==true->"Flighty is preparing your transfer steps."
                    transfer.kind==StopKind.AIRPORTS->"Arrive at "+a.to.name+". The next flight leaves from "+b.from.name+"."
                    else->"No step-by-step guide is available for this stop."
                }
                Label(label,Modifier.padding(horizontal=23.dp,vertical=9.dp))
            }
            item{Spacer(Modifier.height(10.dp));TransferLeg(b,false,transfer.valid)}
            item{
                Column(Modifier.padding(horizontal=14.dp,vertical=16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
                    SheetCard {
                        val port=a.guidance(current).arrival?.airport ?: b.from
                        Line(Icons.Rounded.LocalAirport,port.code+" · "+port.city,"Terminal maps, conditions and boards"){n.port(port)}
                        if(port.code!=b.from.code){
                            Rule(52)
                            Line(Icons.Rounded.LocalAirport,b.from.code+" · "+b.from.city){n.port(b.from)}
                        }
                        if(transfer.status==TransferStatus.RISK || transfer.status==TransferStatus.OVERLAP ||
                            transfer.status==TransferStatus.CANCELED || transfer.status==TransferStatus.TIGHT ||
                            transfer.status==TransferStatus.DIVERTED){
                            Rule(52)
                            Line(Icons.AutoMirrored.Rounded.AltRoute,"Find alternatives",b.from.code+" to "+b.destination.code){n.alternatives(b)}
                        }
                        if(a.mine && screen.connected && !screen.settings.sample) {
                            Rule(52)
                            Line(Icons.Rounded.Person,"Travel profile","Passport and border information"){n.go(Page.Profile)}
                        }
                    }
                    Label("Use the gates and boarding times confirmed by your airline. A minimum connection time is an estimate.")
                    Spacer(Modifier.navigationBarsPadding().height(25.dp))
                }
            }
        }
    }
}
