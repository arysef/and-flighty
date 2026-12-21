package dev.airframe

import androidx.activity.compose.BackHandler
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.layout
import androidx.compose.ui.input.pointer.pointerInput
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


import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle

internal const val trafficDisclosure="While this map is visible, adsb.lol receives the rounded area around an airport or aircraft. Labels use airport boards or, in the air, likely routes from an offline callsign list. Your device location and account details never go to adsb.lol. Coverage varies, especially on the ground."

internal data class TrafficLayer(
    val area:TrafficArea,
    val points:List<TrafficPoint>,
    val highlight:String?,
    val selected:TrafficPoint?,
    val enabled:Boolean,
    val online:Boolean,
    val loading:Boolean,
    val received:Long?,
    val setEnabled:(Boolean)->Unit,
    val select:(TrafficPoint?)->Unit,
    val marks:Map<String,android.graphics.Bitmap> = emptyMap(),
    val taxi:TaxiTrace?=null,
) {
    val focus get()=selected?.call ?: highlight
    val shortLabel get()=when{
        !enabled -> "Traffic"
        !online -> "Offline"
        points.isNotEmpty() -> "${points.size} nearby"
        loading -> "Checking"
        received==null -> "No signal"
        else -> "No traffic"
    }
}

/** Only valid for this map and account. A temporary route overview must not
 * turn a hidden overlay back on when the user returns to the aircraft. */
@Composable internal fun rememberTrafficPermission(scope:Any?):MutableState<Boolean> {
    val ui=state
    val default=ui.settings.publicTraffic && !ui.settings.sample && ui.connected
    return remember(scope,default,ui.connected,ui.library.cloud.accountId){mutableStateOf(default)}
}

@Composable internal fun rememberTraffic(
    area:TrafficArea?,flight:Flight?=null,field:Airport?=null,exclude:String?=null,
    permission:MutableState<Boolean>?=null,
):TrafficLayer? {
    if(area==null)return null
    val n=nav
    val source=n.repo.positions
    val ui=state
    val config=ui.settings
    val active=ui.online && LocalPanelVisible.current
    val clock=now
    val owner=LocalLifecycleOwner.current
    val scope=field?.code ?: flight?.key ?: area
    var grant by (permission ?: rememberTrafficPermission(scope))
    val carriers=ui.library.cloud.carriers
    val prefixes=remember(carriers){carriers.airlinePrefixes()}
    var choice by remember(scope,grant){mutableStateOf<TrafficSelection?>(null)}
    var read by remember(area,grant){mutableStateOf(if(grant)source.cachedArea(area) else null)}
    var loading by remember(area,grant){mutableStateOf(grant && read==null && active)}
    val target=if(grant && config.publicPositions && !config.sample && ui.connected &&
        field!=null && flight!=null) flight.taxiTarget(field,carriers,clock) else null
    val fast=target!=null && active
    LaunchedEffect(owner,active,grant,area,fast) {
        if(grant && active)owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while(isActive) {
                if(read==null)loading=true
                read=source.traffic(area,fast)
                loading=false
                delay(source.areaDelay(area,fast))
            }
        }
    }
    val tracked=if(flight!=null && field!=null)flight.airfieldTarget(field,carriers,clock)else null
    val batch=read?.takeIf{clock-it.at in -15_000..90_000}
    val visible=remember(batch,clock,exclude,prefixes,area,tracked) {
        val permitted=batch?.fresh(clock).orEmpty().filter{it.call.take(3) in prefixes && it.call!=exclude}
        val main=tracked?.identify(permitted)?.call
        permitted.sortedWith(compareBy<TrafficPoint>({it.call!=main},{if(field!=null)!it.ground else it.ground},
            {distanceMiles(it.fix.point,area.center)},{it.call}))
    }
    // Only enrich fresh observations, after the map has settled. No schedule
    // requests on sample flights, in the background or before traffic consent.
    val account=ui.library.cloud.accountId
    val eligible=grant && ui.connected && !config.sample && field!=null
    var schedule by remember(eligible,account,field?.code) {
        mutableStateOf(if(eligible)n.repo.trafficLabelCache(field!!,clock) else null)
    }
    val usable=eligible && active && visible.isNotEmpty()
    LaunchedEffect(usable,owner,field?.code,account) {
        if(usable) owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            delay(1150L)
            while(isActive) {
                schedule=n.repo.trafficLabels(field!!)
                delay(if(schedule==null)125_000L else 605_000L)
            }
        }
    }
    val index = n.repo.index
    val air = grant && field == null && flight != null && batch != null
    // This index is local. A new batch may reuse an old callsign, so a hint
    // cannot survive a batch change without checking the observation again.
    var likely by remember(air,batch,carriers,index) {
        mutableStateOf(emptyMap<String,TrafficJourney>())
    }
    LaunchedEffect(air,batch,carriers,index) {
        if (air) likely = withContext(Dispatchers.IO) {
            n.repo.trafficRoutes?.candidates(batch!!.points,carriers,index).orEmpty()
        }
    }
    val points=remember(schedule,visible,clock,eligible,likely){
        val book=schedule?.takeIf{eligible && it.recent(clock)}
        if(book==null && likely.isEmpty())visible else visible.map{row->
            val route=book?.resolve(row,clock) ?: likely[row.call]
            if(route==null)row else row.copy(journey=route)
        }
    }
    val resources=LocalContext.current.resources
    val lines=remember(points){points.mapNotNull{it.journey?.carrier}.distinct().take(32)}
    var marks by remember(eligible,account){mutableStateOf(emptyMap<String,android.graphics.Bitmap>())}
    LaunchedEffect(lines) {
        val existing=marks
        marks=withContext(Dispatchers.Default) {
            lines.mapNotNull{line->
                val icon=existing[line] ?: tailResource(line)?.let{android.graphics.BitmapFactory.decodeResource(resources,it)}
                icon?.let{line to it}
            }.toMap()
        }
    }
    val selected=choice?.identify(points)
    val ground=if(ui.online)target?.match(visible,clock) else null
    var measured by remember(target){mutableStateOf<TaxiTrace?>(null)}
    LaunchedEffect(target,ground) {
        if(target!=null && ground!=null)measured=source.observeTaxi(target,ground)
    }
    val trace=measured?.takeIf{ground!=null && it.fix==ground.fix}
    LaunchedEffect(choice,selected,batch){
        if(choice!=null && selected==null && !loading)choice=null
    }
    val highlighted=if(target!=null)ground?.call else tracked?.identify(points)?.call
    return TrafficLayer(area,points,highlighted,selected,grant,active,loading,batch?.at,
        setEnabled={grant=it},select={choice=it?.let{p->TrafficSelection(p.call,p.tail)}},marks=marks,taxi=trace)
}

internal fun TrafficPoint.status()=when {
    !ground -> "Airborne"
    (fix.knots ?:0.0)>1 -> "Taxiing"
    else -> "On the ground"
}

@Composable private fun TrafficRow(
    observation:TrafficPoint,match:Boolean,chosen:Boolean,mark:android.graphics.Bitmap?,click:()->Unit,
) {
    val speed=observation.fix.direction(prefs)
    val elapsed=((now-observation.fix.time)/1000).coerceAtLeast(0L)
    val tone=if(chosen || match)tint else if(observation.ground)jade else secondary
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(15.dp))
        .background(if(chosen)tint.copy(.09f) else paper)
        .clickable(interactionSource=null,indication=RowPress,role=Role.Button,
            onClickLabel="Locate "+observation.call,onClick=click).padding(horizontal=12.dp,vertical=11.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(9.dp)) {
        Box(Modifier.size(38.dp).clip(CircleShape).background(tone.copy(.11f)),contentAlignment=Alignment.Center) {
            val angle=observation.fix.track?.toFloat()
            if(mark!=null)Image(remember(mark){mark.asImageBitmap()},null,Modifier.size(25.dp))
            else Icon(if(angle==null)Icons.Rounded.MyLocation else Icons.Rounded.Flight,null,
                Modifier.size(23.dp).rotate(angle?:0f),tint=tone)
        }
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(2.dp)) {
            Text(observation.call+(if(match)" · Tracked" else if(observation.model.isNotBlank())"  "+observation.model else ""),
                fontWeight=FontWeight.SemiBold,fontSize=16.sp)
            observation.journey?.let{
                Text((if(it.likely)"Likely · " else "")+it.from+" → "+it.to,
                    color=tint,fontWeight=FontWeight.SemiBold,fontSize=15.sp,
                    lineHeight=19.sp,letterSpacing=(-.3).sp)
            }
            Label(listOf(observation.status(),speed).filter{it.isNotBlank()}.joinToString("  ·  "))
        }
        Column(horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(4.dp)) {
            Icon(Icons.Rounded.NearMe,null,Modifier.size(17.dp),tint=if(chosen)tint else secondary)
            Text(if(elapsed<5)"Now" else "${elapsed}s",fontWeight=FontWeight.Medium,color=secondary,fontSize=12.sp)
        }
    }
}

/** A single screen surface keeps the airport visible throughout selection.
 * Back, the dimmed edge and a pull all follow the same animated exit. */
@Composable internal fun TrafficHost(
    data:TrafficLayer?,location:String,body:@Composable BoxScope.(open:()->Unit)->Unit,
) {
    var show by remember(location){mutableStateOf(false)}
    val current=show && data!=null
    LaunchedEffect(data==null){if(data==null)show=false}
    val present=updateTransition(current,label="Nearby aircraft")
    val slide=present.animateFloat(transitionSpec={
        if(targetState)tween(314,easing=CubicBezierEasing(.18f,.84f,.23f,1f))
        else tween(249,easing=FastOutSlowInEasing)
    },label="Nearby list"){if(it)1f else 0f}
    val covering=current || present.currentState || present.isRunning
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().then(if(covering)Modifier.clearAndSetSemantics{} else Modifier)){
            body { if(data!=null)show=true }
        }
        if(!covering || data==null)return@Box
        val scope=rememberCoroutineScope()
        val density=LocalDensity.current
        val window=LocalWindowInfo.current.containerSize
        val close:()->Unit={show=false}
        BackHandler(current,onBack=close)
        val pull=remember(window.height,density,location){
            SearchPull(scope,density.density,window.height.coerceAtLeast(1).toFloat(),close)
        }
        // The selected row or opt-in state can change the list height. Slide
        // the old contents out at their established height before replacing it.
        var last by remember{mutableStateOf(data)}
        if(current)SideEffect{last=data}
        val shown=if(current)data else last
        val access=if(current)Modifier else Modifier.clearAndSetSemantics{}
        Box(Modifier.matchParentSize().drawBehind {
            drawRect(Color.Black,alpha=.4f*slide.value*(1f-pull.fraction))
        }.clickable(interactionSource=null,indication=null,onClick=close).clearAndSetSemantics{})
        val shape=RoundedCornerShape(topStart=29.dp,topEnd=29.dp)
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().statusBarsPadding().padding(top=12.dp)
            .then(access).graphicsLayer {
                translationY=(size.height+(2.dp.toPx()))*(1f-slide.value)+pull.distance
            }.clip(shape).background(canvas).nestedScroll(pull)
            .pointerInput(Unit){awaitPointerEventScope{while(true)awaitPointerEvent()}}
            .semantics{paneTitle="Nearby aircraft";dismiss{close();true}}
            .testTag("traffic-sheet")) {
            Box(Modifier.fillMaxWidth().height(30.dp).searchHandle(pull),contentAlignment=Alignment.Center) {
                Box(Modifier.size(38.dp,4.5.dp).clip(CircleShape).background(secondary.copy(.49f)))
            }
            TrafficPanel(shown,location,close,slide)
        }
    }
}

@Composable private fun TrafficPanel(
    data:TrafficLayer,location:String,close:()->Unit,slide:State<Float>,
) {
    val live=data.points.isNotEmpty()
    val count=data.points.count{it.ground}
    val rows=remember(data.points,data.highlight){
        data.points.sortedWith(compareBy({it.call!=data.highlight},{it.journey==null}))
    }
    val description=when {
        !data.enabled -> trafficDisclosure
        !data.online -> "Offline. Recent observations will expire. Traffic resumes when the connection returns."
        live -> listOfNotNull(
            if(count>0)"$count on the ground" else null,
            if(data.points.size>count)"${data.points.size-count} airborne" else null).joinToString("  ·  ")
        data.loading -> "Looking for nearby aircraft…"
        data.received==null -> "No recent coverage. The map checks again automatically."
        else -> "No commercial aircraft reported here in the last minute."
    }
    Column(Modifier.fillMaxWidth().padding(horizontal=17.dp).navigationBarsPadding().padding(bottom=6.dp)) {
            // As a long list rises, measure the rows just ahead of the
            // visible edge. Keep its total height fixed, including on exit.
            val reveal=remember(slide){derivedStateOf{
                when {
                    slide.value<.18f -> .36f
                    slide.value<.49f -> .69f
                    else -> 1f
                }
            }}
            LazyColumn(Modifier.weight(1f,fill=false).testTag("traffic-list").layout{child,constraints->
                val max=constraints.maxHeight
                val stage=if(rows.size*60.dp.toPx()>=max)reveal.value else 1f
                val view=child.measure(if(stage==1f)constraints else constraints.copy(
                    maxHeight=(max*stage).roundToInt().coerceAtLeast(constraints.minHeight)))
                layout(view.width,if(stage==1f)view.height else max){view.place(0,0)}
            },verticalArrangement=Arrangement.spacedBy(7.dp),
                contentPadding=PaddingValues(bottom=12.dp)){
                item {
                    Column(verticalArrangement=Arrangement.spacedBy(6.dp),modifier=Modifier.padding(bottom=6.dp)) {
                        Text("Nearby aircraft",fontWeight=FontWeight.Bold,fontSize=25.sp,letterSpacing=(-.6).sp)
                        if(live && data.online)Text(location+"  ·  "+description,fontSize=15.sp,
                            lineHeight=20.sp,fontWeight=FontWeight.SemiBold,color=tint)
                        else {
                            Text(location,fontSize=16.sp,fontWeight=FontWeight.SemiBold,color=tint)
                            Text(description,color=secondary,fontSize=15.sp,lineHeight=20.sp)
                        }
                        if(data.enabled && live)Label(if(data.taxi!=null)
                            "Tap a callsign to locate it. Taxi positions can update every 20 seconds. The trail connects reported positions."
                            else "Tap an aircraft to find it on the map. Positions update about once a minute.")
                        if(data.points.any{it.journey?.likely==true}) {
                            Label("A likely route is inferred from the callsign and heading.")
                        } else if(data.points.any{it.journey!=null}) {
                            Label("Route labels are matches to recent airport boards. Some flights cannot be identified.")
                        }
                    }
                }
                items(rows,key={it.call}){point->
                    TrafficRow(point,data.highlight==point.call,point.call==data.selected?.call,
                        point.journey?.let{data.marks[it.carrier]}) {
                        data.select(point);close()
                    }
                }
                item { Label("Aircraft data © adsb.lol contributors · ODbL 1.0",Modifier.padding(vertical=5.dp)) }
            }
            if(!data.enabled)Action("Show on this map",icon=Icons.Rounded.Radar){data.setEnabled(true);close()}
            else Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                TextButton({data.setEnabled(false);close()}){Text("Hide on this map")}
                TextButton(close){Text("Done",fontWeight=FontWeight.SemiBold)}
            }
    }
}

@Composable internal fun TrafficButton(data:TrafficLayer,open:()->Unit,modifier:Modifier=Modifier) {
    Row(modifier.heightIn(min=42.dp).clip(CircleShape).background(Color(0xe4272e38))
        .clickable(interactionSource=null,indication=MapPress,role=Role.Button,onClickLabel="Nearby aircraft",onClick=open)
        .padding(horizontal=13.dp,vertical=8.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(7.dp)){
        val tone=if(data.points.isNotEmpty() && data.online)Color(0xff71f5c6) else Color.White
        Icon(Icons.Rounded.Radar,null,Modifier.size(21.dp),tint=tone)
        BasicText(data.shortLabel,maxLines=1,autoSize=TextAutoSize.StepBased(10.sp,14.sp,.5.sp),
            style=LocalTextStyle.current.copy(fontWeight=FontWeight.SemiBold,color=Color.White))
    }
}

@Composable internal fun ObservationCaption(data:TrafficLayer,modifier:Modifier=Modifier) {
    if(!data.enabled || data.points.isEmpty())return
    val age=((now-(data.received?:return))/1000).coerceAtLeast(0L)
    Text("adsb.lol  ·  "+if(!data.online)"Offline" else if(age<5)"now" else "${age}s",
        modifier.background(Color(0xb2091826),RoundedCornerShape(4.dp)).padding(horizontal=5.dp,vertical=2.dp),
        color=Color.White,fontSize=10.sp,lineHeight=12.sp,fontWeight=FontWeight.Medium)
}

@Composable internal fun ChosenAircraft(data:TrafficLayer) {
    val selected=data.selected?:return
    val age=((now-selected.fix.time)/1000).coerceAtLeast(0L)
    val telemetry=selected.fix.direction(prefs).replace("   ·   ","  ·  ")
    val reading=if(age<5)"now" else "${age}s ago"
    val parts=listOfNotNull(if(selected.journey?.likely==true)"Likely route" else null,selected.status(),reading)
    Row(Modifier.fillMaxWidth().padding(horizontal=14.dp,vertical=3.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
        Icon(Icons.Rounded.Flight,null,Modifier.size(24.dp).rotate(selected.fix.track?.toFloat()?:0f),tint=tint)
        Column(Modifier.weight(1f)) {
            FitLine(listOfNotNull(selected.call,selected.journey?.label ?: selected.model.takeIf{it.isNotBlank()}).joinToString(" · "),
                18,ink,weight=FontWeight.Bold)
            if(telemetry.isNotBlank())FitLine(telemetry,14,ink,weight=FontWeight.Medium)
            Label(parts.joinToString("  ·  "))
        }
        Box(Modifier.size(48.dp).clip(CircleShape).mapPress{data.select(null)},contentAlignment=Alignment.Center){
            Icon(Icons.Rounded.Close,"Clear aircraft selection")
        }
    }
}
