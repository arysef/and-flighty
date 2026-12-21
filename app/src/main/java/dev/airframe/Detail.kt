package dev.airframe

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import androidx.core.content.ContextCompat
import java.time.*
import java.util.Locale
import kotlinx.coroutines.*

@Composable
fun DetailScreen(f:Flight,inboundOf:String?,closing:Boolean,prepareRemoval:(Flight?)->Unit) {
    val n = nav
    val ui = state
    val context = LocalContext.current
    val sample = prefs.sample
    val t = now
    val clock24 = prefs.clock24
    val stored = closing || ui.library.visible.any { it.key == f.key }
    val onDevice = ui.library.local.any { it.key == f.key }
    val mineOnFlighty = ui.connected && f.user.isNotEmpty() && f.user == ui.library.cloud.accountId && stored
    val editable = onDevice || mineOnFlighty || sample
    val canAdd = !stored && f.user.isBlank() && !f.manual && ui.connected
    val pending = ui.library.pendingChanges.any { it.edit.id == f.id && it.problem != null }
    val allowEdit = !pending && !closing
    var waiting by remember { mutableStateOf(false) }
    var mode by rememberSaveable(f.key) { mutableIntStateOf(0) }
    var editor by remember { mutableStateOf<TicketPart?>(null) }
    var checkIn by remember(f.key){mutableStateOf(false)}
    if(checkIn && stored)CheckInSheet(f){checkIn=false}
    var planner by rememberSaveable(f.id) { mutableStateOf(false) }
    var reporting by rememberSaveable(f.id) { mutableStateOf(false) }
    var mapPicker by rememberSaveable(f.id) {mutableStateOf(false)}
    fun copyNumber() {
        val clip=context.getSystemService(android.content.ClipboardManager::class.java)
        clip.setPrimaryClip(android.content.ClipData.newPlainText("Flight",f.code))
        if(Build.VERSION.SDK_INT<33)n.message("Flight number copied")
    }
    var confirmDelete by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val tracking = ui.monitoring == f.key
    val scroll = rememberLazyListState()
    val permission =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
            if (ok) n.repo.monitor(f)
            else n.message("Allow notifications to show progress on the lock screen.")
        }
    fun toggleTracking() {
        if (tracking) {
            n.repo.stop()
            return
        }
        if (
            Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS,
                ) != PackageManager.PERMISSION_GRANTED
        ) {
            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else n.repo.monitor(f)
    }
    fun change(kind: ChangeKind) {
        if (!allowEdit || waiting) return
        val page = n.page
        if(kind==ChangeKind.REMOVE)prepareRemoval(f)
        waiting = true
        n.run {
            try {
                n.repo.enqueue(FlightEdit(ui.library.cloud.accountId, f, kind))
                if (n.page == page) {
                    val updated = n.repo.ui.value.library.visible.firstOrNull {
                        it.id == f.id && it.user == ui.library.cloud.accountId
                    }
                    when (kind) {
                        ChangeKind.ADD, ChangeKind.FOLLOW -> if (updated != null) {
                            n.adopt(updated)
                        }
                        ChangeKind.MINE, ChangeKind.FOLLOWING ->
                            n.home(if (updated?.mine == true) Section.TRIPS else Section.FRIENDS)
                        ChangeKind.REMOVE, ChangeKind.ARCHIVE -> n.back()
                        else -> Unit
                    }
                }
            } finally {
                if(kind==ChangeKind.REMOVE && n.page==page)prepareRemoval(null)
                waiting = false
            }
        }
    }
    fun keep(mine: Boolean) {
        if(waiting || stored || closing)return
        if (canAdd) {
            change(if (mine) ChangeKind.ADD else ChangeKind.FOLLOW)
            return
        }
        if (ui.connected) return
        waiting = true
        val page=n.page
        n.run {
            try {
                val saved = f.copy(user = "saved", mine = mine, owner = if (mine) "" else "Following")
                n.repo.modify { it.add(saved) }
                if(n.page==page)n.adopt(saved)
            } finally { waiting=false }
        }
    }
    val live=mineOnFlighty && f.liveUrl()!=null
    fun share(includeLink:Boolean=live) {
        val body=f.shareText(t,clock24,sample,includeLink && live)
        val intent=Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,body)
        runCatching {context.startActivity(Intent.createChooser(intent,"Share flight"))}
            .onFailure {n.message("No sharing app available.")}
    }
    val scope=rememberCoroutineScope()
    val offset=WindowInsets.statusBars.asPaddingValues().calculateTopPadding()+6.dp
    // In a window with inset system bars the measured content can be much
    // smaller than the reported window. Use the actual sheet host for both
    // snap positions and the transition off the bottom edge.
    val window=LocalWindowInfo.current.containerSize
    var size by remember(window){mutableStateOf(window)}
    val density=LocalDensity.current
    val screenWidth=with(density){size.width.toDp()}
    val screenHeight=with(density){size.height.toDp().coerceAtLeast(1.dp)}
    val offerSave=!stored && (canAdd || !ui.connected)
    // Keep the map and the list in the same positions when a preview is
    // adopted. Only the two inline actions collapse after a durable save.
    val previewHeight=rememberSaveable(f.id){offerSave}
    // The connected account adds the weather button. Leave that button
    // its own tap target above the segmented airport/route control. In a
    // landscape window the same controls sit side by side.
    val horizontalTools=screenWidth>=500.dp && screenWidth>screenHeight
    val toolsHeight=if(horizontalTools)43.dp else if(ui.connected)129.dp else 86.dp
    val controlsFloor=offset+toolsHeight+69.dp+(density.fontScale-1f).coerceAtLeast(0f)*18.dp
    val mapHeight=if(screenHeight<screenWidth)
        (screenHeight*.35f).coerceAtLeast(controlsFloor)
            .coerceAtMost((screenHeight-145.dp).coerceAtLeast(offset+66.dp))
        else {
            val available=screenWidth-46.dp
            val badgeSpace=remember(f.key,screenWidth,density,f.dep.gate,f.arr.gate,f.belt,
                f.dep.gateTime.liveDelta,f.arr.gateTime.liveDelta) {
                fun extra(stop:Stop,claim:String):Dp {
                    val signs=listOf(stop.gate,claim).filter{it.isNotBlank()}
                    if(signs.isEmpty())return 0.dp
                    val codes=39.dp*signs.size + 9.dp*signs.sumOf{it.length}*density.fontScale
                    val changed=(stop.gateTime.liveDelta?:0)!=0
                    return when{
                        codes>available -> 76.dp
                        codes+138.dp*density.fontScale>available -> 40.dp
                        changed && codes+204.dp*density.fontScale>available -> 20.dp*density.fontScale
                        else -> 0.dp
                    }
                }
                extra(f.dep,"")+extra(f.arr,f.belt)
            }
            // A search or inbound preview has two additional save controls.
            // Keep the arrival gate above sharing on a regular portrait phone.
            val saveSpace=if(previewHeight)84.dp else 0.dp
            val summarySpace=496.dp+175.dp*(density.fontScale-1f).coerceIn(-.05f,.4f)+badgeSpace+saveSpace
            (screenHeight-summarySpace).coerceAtMost(screenHeight*.422f)
                .coerceIn(maxOf(if(previewHeight)178.dp else 205.dp,controlsFloor).coerceAtMost(468.dp),468.dp)
        }
    val hub=Modifier.fillMaxWidth().background(canvas)
    val gutter=if(screenWidth<352.dp)5.dp else 9.dp
    val related=remember(ui.library,f.key){ui.library.transfers.filter{
        it.arrival.key==f.key || it.departure.key==f.key
    }}
    val view=f.guidance(t)
    val carriers=ui.library.cloud.carriers
    val airlineInfo=remember(f,carriers){f.airlineInfo(carriers)}
    val sections=buildList {
        add("summary")
        if(related.isNotEmpty())add("connections")
        if(stored && editable)add("ticket")
        if(stored && editable && f.mine && view.before && !f.isPast(t))add("leave")
        if(f.hasBriefing(t))add("knowledge")
        if(f.history!=null)add("forecast")
        if(f.inbound.isNotEmpty() || f.typeName.isNotBlank() || f.equipment.tail.isNotBlank())add("inbound")
        if(!f.dateOnly)add("times")
        if(airlineInfo!=null)add("carrier")
        add("history")
        if(f.updates.isNotEmpty())add("changes")
        if(stored && editable)add("notes")
        add("footer")
    }
    var savedIndex by rememberSaveable(f.id){mutableIntStateOf(0)}
    var savedOffset by rememberSaveable(f.id){mutableIntStateOf(0)}
    fun updates(){
        if(mode==1)return
        savedIndex=scroll.firstVisibleItemIndex
        savedOffset=scroll.firstVisibleItemScrollOffset
        mode=1
        scroll.requestScrollToItem(1)
    }
    fun goBackToFlight(){
        mode=0
        scroll.requestScrollToItem(savedIndex,savedOffset)
    }
    fun jump(id:String){
        val row=sections.indexOf(id)
        if(row>=0)scope.launch{
            val header=scroll.layoutInfo.visibleItemsInfo.firstOrNull{it.key=="flight-title"}?.size ?: 0
            scroll.animateScrollToItem(2+row,-header)
        }
    }
    val toggleable=stored && !f.archived && (!view.canceled && f.onTripList(t) || tracking)
    val lift=LocalTripLift.current
    Box(Modifier.fillMaxSize().onSizeChanged{size=it}) {
        val phase=view.phase
        val mapPage=Page.MapView(listOf(f),inboundOf=inboundOf)
        val stops=remember(view.departure,view.arrival,f.key,inboundOf) {
            listOf(view.departure.airfield(true,f.key,inboundOf),view.arrival?.airfield(false,f.key,inboundOf))
        }
        var choice by rememberSaveable(f.id) { mutableIntStateOf(-1) }
        var refocus by remember(f.id){mutableIntStateOf(0)}
        val auto=when{
            phase in listOf(Phase.CANCELLED,Phase.DIVERTED,Phase.EN_ROUTE,Phase.UNCONFIRMED) -> 2
            phase==Phase.TAXI_IN || phase==Phase.ARRIVED && t-f.end<3*HOUR -> 1
            phase==Phase.ARRIVED || f.start-t>24*HOUR -> 2
            else ->0
        }
        val selectedMap=if(choice<0)auto else choice
        val position=rememberPosition(f,(n.page as? Page.Detail)?.original?.key==f.key)
        // A nearby-aircraft preference must not decide if the main flight
        // gets a map. Its geographic layer is always available locally.
        val canLocate=position?.active!=null && prefs.radarProduct==-1
        val aircraftCamera=rememberAircraftCamera(f.key,position)
        val keepView=aircraftCamera.adjusted && prefs.radarProduct==-1
        val showPhoto=choice!=2 && selectedMap>=2 && (canLocate || keepView)
        val fieldPage=stops.getOrNull(selectedMap)
        val field=fieldPage?.let{rememberField(it.port)?.forAssignment(it.terminal,it.gate)}
        val showDetail=fieldPage!=null && field!=null && field.allPoints.isNotEmpty() &&
            (choice>=0 || !ui.settings.sample && (field.terminals.isNotEmpty() ||
                field.diagram!=null && fieldPage.gate.isNotBlank()))
        val fieldTraffic=if(showDetail && prefs.publicTraffic)
            rememberTraffic(TrafficArea.airport(fieldPage!!.port),f,fieldPage.port) else null
        val taxi=fieldTraffic?.taxi
        // Keep one live surface underneath the flight card. Store the
        // preview's view separately so a reset in full screen is temporary.
        // Saving from Search gives the same flight an owner. Keep the
        // camera through that change, but reset for a new route or gate.
        val framing=if(!showPhoto && !showDetail)
            rememberMapFraming(f.id,f.from.pos,f.destination.pos,prefs.mapStyle) else null
        val airportPreview=remember(f.id,fieldPage?.copy(tripKey=null),refocus,choice<0){FieldPreview()}
        var wide by rememberSaveable(f.key){mutableStateOf(false)}
        var overview by rememberSaveable(f.key){mutableStateOf(false)}
        val transition=updateTransition(wide,label="Flight map")
        val extra=remember(wide,framing){if(wide)0 else framing?.timing?.extraMs?:0}
        val expansion=transition.animateFloat(
            transitionSpec={if(targetState)tween(337,easing=CubicBezierEasing(.23f,.73f,.25f,1f))
                else tween(292+extra,easing=CubicBezierEasing(.25f,.66f,.28f,1f))},
            label="Flight viewport"){if(it)1f else 0f}
        val extending=wide || transition.currentState || transition.isRunning
        val hidden=wide && transition.currentState && !transition.isRunning
        val canPick=!extending && !closing && (n.page as? Page.Detail)?.original?.key==f.key
        val pickMap=rememberMapPick(stops,canPick){choice=it}
        val owner=if(stored && !closing && inboundOf==null)n.planOwner(f) else null
        val leg=if(owner!=null)rememberPlanLeg(f) else null
        val preview=owner?.filedPreview
        var lookup by remember(owner,leg){mutableStateOf(false)}
        val activePlan=preview?.takeIf{it.appliesTo(leg,t)}
        if(preview!=null && activePlan==null)SideEffect {
            if(owner.filedPreview===preview)owner.filedPreview=null
        }
        val filed=activePlan?.takeUnless{showDetail || showPhoto || position!=null}
        if(lookup && leg!=null && owner!=null && canPick)key(owner,leg){
            FiledRouteDialog(leg,{lookup=false}){path->
                owner.filedPreview=PlanPreview(leg,path,t)
                lookup=false
                pickMap(2)
            }
        }
        PrepareAirportViews(stops,canPick)
        PrepareAirport(if(showDetail && !extending)fieldPage else null)
        val overhead=if(extending)(canLocate || keepView) && !overview else showPhoto
        if(!overhead)SideEffect { aircraftCamera.clear() }
        val exploring=overhead && (aircraftCamera.world || !canLocate)
        val locate=canLocate && overhead && (exploring || aircraftCamera.outside)
        if(wide && !closing && (n.page as? Page.Detail)?.original?.key==f.key &&
            (overhead || prefs.globeEnabled))
            DarkNavigationEdge()
        val photo=rememberRegionalPhoto(position,overhead)
        val permission=rememberTrafficPermission(f.key)
        val air=if(overhead && canLocate && (permission.value || extending))
            rememberTraffic(TrafficArea.around(position?.active,t),flight=f,exclude=position?.key?.call,
                permission=permission) else null
        var foot by remember(density){mutableIntStateOf(with(density){144.dp.roundToPx()})}
        val reservedFoot=animateIntAsState(foot,tween(180),label="Map footer")
        val estimate=if(framing!=null && selectedMap>=2 && prefs.radarProduct==-1)
            remember(position,f,t){position?.estimateForMap(f,t)} else null
        val enlarge:()->Unit={
            if(showDetail)n.openField(fieldPage!!,airportPreview.camera)
            else {overview=!showPhoto;wide=true}
        }
        val shrink:()->Unit={air?.select?.invoke(null);overview=!showPhoto;wide=false}
        // Keep the list measured, but out of input and accessibility while
        // the full map is visible. Its scroll offset survives both directions.
        val panel=if(!extending)Modifier else Modifier.clearAndSetSemantics{}.layout{child,constraints->
            val body=child.measure(constraints)
            layout(body.width,body.height){if(!hidden)body.place(0,0)}
        }
        // A large font, a second city line and the offline warning must not
        // slide under the action bar when the map is pulled down.
        var titleHeight by remember(f.key){mutableIntStateOf(0)}
        var summaryHeight by remember(f.key){mutableIntStateOf(0)}
        var actions by remember{mutableIntStateOf(with(density){48.dp.roundToPx()})}
        val buttonHeight=with(density){actions.toDp()}.coerceAtLeast(48.dp)
        // Measure the entire lead-in, including variable-height offline and
        // pending banners. Reserve enough space even during elastic overpull.
        val reserved=with(density){(titleHeight+summaryHeight).toDp()} + buttonHeight+38.dp
        val minimum=if(titleHeight>0 && summaryHeight>0)
            minOf(reserved,screenHeight*.56f) else 246.dp
        val sheet=rememberMapSheet(scroll,mapHeight,offset,screenHeight,minimum=minimum,lowerLimit=.73f,stretch=15.dp)
        fun aimAt(point:Point?) {
            val area=mapWindow(size.width.toFloat(),size.height.toFloat(),
                (mapHeight.value+28f)/screenHeight.value,false){sheet.extra}
            framing?.aim(point,area)
        }
        val handoff=if(extending && framing!=null)remember(framing) {
            framing.view.travel(expansion,expansion,
                with(density){offset.toPx()}+sheet.visible+sheet.distance,framing.timing)
        }else null
        // System Back should follow the same path as the visible Flight
        // control, including its saved position in the original section.
        BackHandler(mode==1 && !wide && !closing && LocalPanelVisible.current){goBackToFlight()}
        BackHandler(wide && LocalPanelVisible.current){shrink()}
        val atTop by remember(scroll,sheet){derivedStateOf{scroll.firstVisibleItemIndex==0 && !sheet.lowered}}
        val entrance=rememberApproach(f.key,field,fieldPage,choice<0 && auto<2 && !ui.settings.sample && atTop && taxi==null)
        // Only a visible flight actually transitioning from air to ground
        // should approach the arrival field. Opening a landed flight, changing
        // maps, returning from another page or receiving a prediction cannot.
        val automatic=choice<0 && !extending && !closing && LocalPanelVisible.current &&
            (n.page as? Page.Detail)?.original?.key==f.key && prefs.radarProduct==-1
        val memory=remember(f.key,f.user,f.destination.code,prefs.airfieldImagery,prefs.publicPositions,
            automatic,ui.library.cloud.accountId){LandingMemory()}
        val capture=automatic && overhead && canLocate && phase==Phase.EN_ROUTE
        val touchdown=automatic && selectedMap==1 && (phase==Phase.TAXI_IN || phase==Phase.ARRIVED)
        val landing=rememberLanding(memory,touchdown,f.destination.pos,t,showDetail)
        val continuing=landing?.intro
        val flightCamera=rememberAirborneApproach(f.key,continuing?.focus?:position?.active?.point,
            continuing!=null || phase==Phase.EN_ROUTE && choice<0 && atTop && !extending && prefs.radarProduct==-1,
            with(density){offset.toPx()})
        SideEffect{
            if(!capture || flightCamera==null && memory.last?.intro!=null)memory.last=null
        }
        // The sheet rises independently. The Earth stays anchored to the
        // presenting camera and the controls move with their own surface.
        Box(Modifier.fillMaxSize().graphicsLayer{alpha=lift?.map?.value?:1f}
            .background(Color(0xff0a1322)).interruptApproach(entrance).interruptFlightCamera(flightCamera).interruptLanding(landing)) {
            if(overhead || continuing!=null && flightCamera!=null) {
                if(flightCamera!=null)RouteMap(n.repo.map,listOf(f),t,Modifier.fillMaxSize(),
                    night=night,topSpace=62f,bottomSpace=53f,viewport=(mapHeight.value+28f)/screenHeight.value,
                    uncovered={sheet.extra},flightCamera=flightCamera,position=position.takeIf{overhead},lift=lift)
                val cover=with(density){(mapHeight+28.dp).toPx()}
                if(overhead)PlaneMap(position!!,photo,f,Modifier.fillMaxSize(),expanded=extending,nearby=air,
                    footer={reservedFoot.value},previewHeight={cover+sheet.extra},
                    expansion={expansion.value},flightCamera=flightCamera,
                    landingMemory=if(capture)memory else null,camera=aircraftCamera,open=enlarge)
            } else if (extending || !showDetail || entrance!=null) {
                CompositionLocalProvider(LocalMapTravel provides handoff) {
                    RouteMap(n.repo.map,listOf(f),t,Modifier.fillMaxSize(),night=night,
                        topSpace=if(extending)75f else 62f,bottomSpace=if(extending)86f else 53f,
                        viewport=if(extending)1f else (mapHeight.value+28f)/screenHeight.value,
                        interactive=extending,previewGestures=!extending,onExpand=if(extending)null else enlarge,
                        uncovered={if(extending)0 else sheet.extra},approach=if(extending)null else entrance,
                        position=position,lift=if(extending)null else lift,flightFraming=framing,filed=filed)
                }
            }
            if(landing!=null && !showDetail && flightCamera==null) {
                Canvas(Modifier.fillMaxWidth().mapPreview(mapHeight+28.dp,sheet)){
                    landing.blend(drawContext.canvas.nativeCanvas,this.size.width,this.size.height)
                }
            }
            if (showDetail && !extending) {
                FieldSurface(field!!,fieldPage!!,Modifier.fillMaxWidth().mapPreview(mapHeight+28.dp,sheet)
                    .graphicsLayer { alpha=flightCamera?.opacity ?: entrance?.fieldOpacity ?: 1f },open=enlarge,preview=airportPreview,approach=entrance,landing=landing,traffic=fieldTraffic,followTaxi=choice<0,refocus=refocus,
                    trip=f,filed=activePlan,towards=if(fieldPage.departing==true) view.arrival?.airport?.pos else f.from.pos)
                Box(Modifier.fillMaxWidth().height(93.dp).background(
                    androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color.Black.copy(.42f),Color.Transparent))))
            }
        }
        Box(panel.fillMaxWidth().graphicsLayer{
            alpha=(lift?.map?.value?:1f)*(1f-expansion.value*2.4f).coerceIn(0f,1f)
        }.mapPreview(mapHeight,sheet).mapSemantics("Flight map",enlarge).safeMapSides()
            .padding(top=offset,start=gutter,end=gutter)) {
            if(!showDetail) {
                if(filed!=null)Box(Modifier.align(Alignment.BottomStart).padding(start=5.dp,bottom=15.dp)
                    .widthIn(max=(screenWidth-193.dp).coerceAtLeast(90.dp))
                    .background(Color(0xd9262b36),CircleShape).padding(horizontal=10.dp,vertical=7.dp)){
                    FitLine(PLAN_LABEL,12,Color.White,weight=FontWeight.SemiBold)
                }
                PositionMark(position,Modifier.align(Alignment.BottomStart).padding(start=4.dp,bottom=15.dp)
                    .widthIn(max=if(showPhoto)206.dp else (screenWidth-193.dp).coerceAtLeast(100.dp)),showPhoto && photo!=null && !exploring)
                if(ui.online && prefs.radarProduct==-1)PositionNumbers(position,Modifier.align(Alignment.TopCenter)
                    .padding(top=7.dp,start=41.dp,end=48.dp))
            }
            val tools=Modifier.align(Alignment.TopEnd).padding(top=6.dp,end=1.dp)
                .clip(CircleShape).background(Color(0xe72d2e35))
            val controls:@Composable ()->Unit={
                Box(Modifier.size(43.dp).mapPress(enlarge),contentAlignment=Alignment.Center){
                    Icon(Icons.Rounded.Map,"Open full screen map",Modifier.size(20.dp),tint=Color.White)
                }
                val fieldWide=showDetail && airportPreview.onRoute
                val fittedEstimate=framing?.aimed==true
                val toRoute=showDetail || showPhoto && !locate || fittedEstimate
                val airport=if(auto==1)1 else 0
                Box(Modifier.size(43.dp).mapPress {
                    if(fieldWide)refocus++
                    else if(locate)aircraftCamera.locate()
                    else if(fittedEstimate)aimAt(null)
                    else if(!toRoute && estimate!=null)aimAt(estimate)
                    else pickMap(when {toRoute->2;canLocate->3;else->airport})
                },contentAlignment=Alignment.Center){
                    Icon(when{
                        fieldWide->Icons.Rounded.CenterFocusStrong
                        toRoute->Icons.Rounded.Route
                        canLocate || estimate!=null->Icons.Rounded.Flight
                        airport==1->Icons.Rounded.FlightLand
                        else->Icons.Rounded.FlightTakeoff
                    },when {
                        fieldWide->"Recenter airport"
                        toRoute->"Show route"
                        canLocate->"Locate aircraft"
                        estimate!=null->"Locate estimated position"
                        airport==1->"Show arrival airport"
                        else->"Show departure airport"
                    },
                        Modifier.size(21.dp),tint=Color.White)
                }
                if(ui.connected)RadarButton{pickMap(2)}
            }
            if(horizontalTools)Row(tools,verticalAlignment=Alignment.CenterVertically){controls()}
            else Column(tools,horizontalAlignment=Alignment.CenterHorizontally){controls()}
            if(!showDetail)RadarLegend(inFlight=true)
            if(showDetail && taxi!=null && ui.online && !horizontalTools) {
                val speed=taxi.fix.direction(prefs)
                Row(Modifier.align(Alignment.TopCenter).padding(top=8.dp,start=49.dp,end=54.dp)
                    .clip(CircleShape).background(Color(0xc322292d)).mapPress{pickMap(-1);refocus++}
                    .semantics{contentDescription="Follow taxiing aircraft"}.padding(horizontal=11.dp,vertical=7.dp),
                    verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    Icon(Icons.Rounded.Speed,null,Modifier.size(17.dp),tint=Color.White)
                    FitLine(if(speed.isBlank())"ON GROUND" else speed.uppercase(Locale.US)+"  ·  GROUND",
                        14,Color.White,weight=FontWeight.SemiBold)
                }
            }
            val missing=if(showDetail && landing==null && (taxi==null || horizontalTools))fieldPage?.gate?.takeIf {
                it.isNotBlank() && field?.findGate(fieldPage.terminal,it)==null
            } else null
            if(missing!=null)Row(Modifier.align(Alignment.TopStart).padding(top=9.dp,start=4.dp,end=if(horizontalTools)136.dp else 53.dp),
                verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(7.dp)) {
                if(!ui.online)OfflineBadge(flight=f)
                Box(Modifier.background(Color(0xe5272e38),CircleShape).padding(horizontal=11.dp,vertical=7.dp)) {
                    val stand=field?.stand(fieldPage?.terminal.orEmpty(),missing)
                    FitLine(if(stand!=null)"Gate $missing · Stand shown" else "No pin for gate $missing",
                        13,Color.White,weight=FontWeight.Medium)
                }
            } else if(!ui.online) OfflineBadge(Modifier.align(if(horizontalTools)Alignment.TopStart else Alignment.TopCenter)
                .padding(top=if(!horizontalTools && !showDetail && prefs.radarProduct!=-1)65.dp else 9.dp),f)
            if(showDetail){
                RoundIcon(Icons.Rounded.NearMe,"Find me at "+fieldPage.port.code,
                    {n.go(fieldPage.copy(locate=true))},
                    Modifier.align(Alignment.BottomStart).padding(start=9.dp,bottom=10.dp),
                    size=41,fill=Color(0xe72d2e35),fg=Color.White)
            }
            if(!showPhoto)Row(Modifier.align(Alignment.BottomEnd).padding(end=9.dp,bottom=11.dp)
                .background(Color(0xd9262b36),CircleShape).padding(3.dp)){
                listOf(f.from.code,view.arrival?.airport?.code,"Route").forEachIndexed {i,label->
                    if(label==null)return@forEachIndexed
                    val active=if(showDetail)selectedMap==i else i==2
                    Text(label,Modifier.clip(CircleShape).background(if(active)Color.White.copy(.24f) else Color.Transparent)
                        .mapPress {
                            if(i==2 && framing?.aimed==true)aimAt(null)
                            else if(active && showDetail && airportPreview.onRoute)refocus++
                            else pickMap(if(taxi!=null && choice==i && i==auto)-1 else i)
                        }.semantics {selected=active}.padding(horizontal=10.dp,vertical=8.dp),
                        fontSize=12.sp,fontWeight=FontWeight.SemiBold,color=Color.White)
                }
            }
        }
        LazyColumn(panel.fillMaxSize().graphicsLayer{
            translationY=(1f-(lift?.reveal?.value?:1f))*size.height
            if(expansion.value>0f)translationY+=expansion.value*
                (size.height-offset.toPx()-sheet.visible-sheet.distance+4.dp.toPx())
        }.padding(top=offset,start=gutter,end=gutter)
            // Keep the button row outside the scroll viewport. Bringing a gate
            // into view via accessibility or focus must never put Share on top
            // of the gate's touch target. The sheet background continues beneath.
            .flightSheet(sheet,canvas).navigationBarsPadding().padding(bottom=buttonHeight+17.dp)
            .drawWithContent {
                // The map drag offsets the list below its normal viewport.
                // Keep text out of the gap between the floating actions.
                if (sheet.distance<=0) drawContent()
                else {
                    // At the low stop there can be a narrow sliver of the
                    // next airport name between the status and floating bar.
                    val end=(this.size.height-sheet.distance).coerceAtLeast(0f)
                    val edge=sheet.visible+titleHeight+summaryHeight+7.dp.toPx()
                    val cut=if(mode==0 && summaryHeight>0 && scroll.firstVisibleItemIndex==0 &&
                        end>edge && end-edge<17.dp.toPx())edge else end
                    clipRect(bottom=cut){this@drawWithContent.drawContent()}
                }
            }.testTag("detail-scroll"), state=scroll, overscrollEffect=null){
            item("map"){ Spacer(Modifier.fillMaxWidth().height(mapHeight-offset)) }
            stickyHeader("flight-title"){
                Box(Modifier.mapHandle(sheet).onSizeChanged{titleHeight=it.height}) { DetailTitle(f,::copyNumber){n.back()} }
                if(mode==1)Box(hub.padding(horizontal=10.dp,vertical=3.dp)){
                    if(screenWidth<318.dp*density.fontScale) {
                        IconButton({goBackToFlight()},Modifier.align(Alignment.CenterStart)){
                            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft,"Back to flight")
                        }
                    }else TextButton({goBackToFlight()},Modifier.align(Alignment.CenterStart)) {
                        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft,null,Modifier.size(21.dp))
                        Text("Flight")
                    }
                    Text("Updates",Modifier.align(Alignment.Center).padding(horizontal=48.dp),
                        fontSize=18.sp,fontWeight=FontWeight.SemiBold)
                }
            }
            if(mode==1){
                if(f.updates.isEmpty())item{Box(hub){Blank(Icons.Rounded.History,"No updates yet","This flight has no recorded changes.")}}
                itemsIndexed(f.updates,contentType={_,_->"change"}){i,u->
                    Box(hub.padding(horizontal=13.dp)){
                        TimelineEntry(f,u,i==0,i==f.updates.lastIndex)
                    }
                }
            }else items(sections,key={it},contentType={it}){row->
                Column(hub.padding(horizontal=14.dp,vertical=when(row){"summary"->4.dp;"history"->0.dp;else->7.dp}),
                    verticalArrangement=Arrangement.spacedBy(if(row=="summary")6.dp else 11.dp)){
                    when(row){
                        "summary" -> {
                            Column(Modifier.fillMaxWidth().onSizeChanged{summaryHeight=it.height},
                                verticalArrangement=Arrangement.spacedBy(6.dp)){
                                if(!ui.online || ui.issue!=null || pending)StatusBanner(mapBadge=true)
                                if(previewHeight || offerSave) {
                                    AnimatedVisibility(visible=offerSave,enter=EnterTransition.None,
                                        exit=shrinkVertically(tween(228,easing=FastOutSlowInEasing),shrinkTowards=Alignment.Top) +
                                            fadeOut(tween(104))) {
                                        Column(verticalArrangement=Arrangement.spacedBy(6.dp)) {
                                            PreviewActions(allowEdit,::keep)
                                            Label(if(ui.connected)"My flight adds to your Passport. Follow keeps it in Friends."
                                                else "Saved on this phone only.")
                                        }
                                    }
                                }
                                if(pending)Line(Icons.Rounded.CloudSync,"Review pending change","Check or send from Settings"){
                                    n.go(Page.Settings)
                                }
                                if(editable && f.archived && (!mineOnFlighty || !f.isPast(t)))
                                    Line(Icons.Rounded.Unarchive,"Restore from archive","Show this flight in your library"){
                                        if(mineOnFlighty) change(ChangeKind.RESTORE) else n.run{
                                            n.repo.modify{it.edit(f){e->e.copy(archived=false)}}
                                        }
                                    }
                                Box(Modifier.testTag("detail-status")){
                                    FlightStatePanel(f,{updates()},{jump("inbound")})
                                }
                            }
                            GateRow(f,true,inboundOf)
                            FlightSpan(f){jump("times")}
                            GateRow(f,false,inboundOf)
                        }
                        "connections"->related.forEach{ConnectionLink(it,f.key)}
                        "ticket" -> TicketSpots(f){if(allowEdit)editor=it else n.go(Page.Settings)}
                        "leave" -> LeavePreview(f){planner=true}
                        "knowledge" -> GoodToKnow(f,if(stored && editable)({checkIn=true})else null)
                        "forecast" -> ArrivalForecast(f)
                        "inbound" -> InboundPanel(f)
                        "times" -> Timetable(f)
                        "carrier" -> airlineInfo?.let { AirlinePanel(f,it) }
                        "history" -> RouteHistory(f)
                        "changes" -> UpdatesPanel(f){updates()}
                        "notes" -> FlightPanel(onClick={
                            if(allowEdit)editor=TicketPart.NOTE else n.go(Page.Settings)
                        }){
                            PanelTitle("Notes")
                            Text(f.ticket.note.ifBlank{"Tap to Edit"},color=if(f.ticket.note.isBlank())secondary else ink,
                                fontSize=15.sp,lineHeight=20.sp)
                        }
                        "footer" -> {
                            when{
                                sample ->Label("Sample trip. Times and updates are simulated.")
                                f.manual->Label("Manually entered. This record has no live flight data.")
                                f.user=="saved"->Label("Saved on this device.")
                                else->TextButton({reporting=true},Modifier.align(Alignment.CenterHorizontally)){
                                    Icon(Icons.Rounded.Feedback,null,Modifier.size(19.dp),tint=secondary)
                                    Spacer(Modifier.width(7.dp))
                                    Text("Report Data Issue",color=secondary)
                                }
                            }
                        }
                    }
                }
            }
            item("detail-spacer"){Spacer(hub.height(104.dp))}
        }
        val bar=if(night)Color(0xf32c2c30) else Color(0xf8fbfbfd)
        val border=if(night)Color.White.copy(.097f) else Color.Black.copy(.073f)
        Row(panel.align(Alignment.BottomCenter).fillMaxWidth()
            .graphicsLayer {
                val reveal=(lift?.reveal?.value?:1f)*(1f-expansion.value*1.7f).coerceIn(0f,1f)
                translationY=(1f-reveal)*size.height
                alpha=reveal
            }
            .background(androidx.compose.ui.graphics.Brush.verticalGradient(
                0f to Color.Transparent,.30f to canvas.copy(.82f),1f to canvas.copy(.98f)))
            .navigationBarsPadding().padding(horizontal=23.dp,vertical=13.dp)
            .onSizeChanged{actions=it.height}.testTag("detail-actions"),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(9.dp)){
            Row(Modifier.shadow(5.dp,CircleShape).background(bar,CircleShape).border(1.dp,border,CircleShape),
                verticalAlignment=Alignment.CenterVertically){
                IconButton({n.alternatives(f)},Modifier.size(48.dp)){
                    Icon(Icons.Rounded.ConnectingAirports,"Alternate flights",tint=ink,modifier=Modifier.size(26.dp))
                }
                Box{
                    IconButton({menu=true},Modifier.size(48.dp)){
                        Icon(Icons.Rounded.MoreHoriz,"Flight menu",tint=ink)
                    }
                    DropdownMenu(menu, { menu = false },shape=RoundedCornerShape(20.dp)) {
                        if(live)DropdownMenuItem({Text("Share flight times only")},{menu=false;share(false)},
                            leadingIcon={Icon(Icons.Rounded.Schedule,null)})
                        if(f.number.isNotBlank())DropdownMenuItem({Text("Copy flight number")},{
                            menu=false
                            copyNumber()
                        },leadingIcon={Icon(Icons.Rounded.ContentCopy,null)})
                        if(stored && !f.dateOnly)DropdownMenuItem({Text("Gate and status")},{menu=false;n.go(Page.GateStatus(f.key))},
                            leadingIcon={Icon(Icons.Rounded.RecordVoiceOver,null)})
                        if(leg!=null && owner!=null)DropdownMenuItem({Text(if(activePlan==null)"Load filed route" else "Remove route preview")},{
                            menu=false
                            if(activePlan==null)lookup=true else owner.filedPreview=null
                        },leadingIcon={Icon(Icons.Rounded.Route,null)})
                        if(stored && editable && f.checkInWindow(t)!=null)
                            DropdownMenuItem({Text("Airline check-in")},{menu=false;checkIn=true},
                                leadingIcon={Icon(Icons.AutoMirrored.Rounded.AirplaneTicket,null)})
                        if(airlineInfo!=null){
                            val contact=airlineInfo.actions.isNotEmpty()
                            DropdownMenuItem({Text(if(contact)"Contact airline" else "Airline details")},
                                {menu=false;mode=0;jump("carrier")},
                                leadingIcon={Icon(if(contact) Icons.Rounded.Call else Icons.Rounded.Info,null)})
                        }
                        DropdownMenuItem({Text("Open in Maps")},{menu=false;mapPicker=true},leadingIcon={Icon(Icons.Rounded.Map,null)})
                        if(!view.canceled && (!view.diverted || view.end!=null))DropdownMenuItem({Text("Add to Calendar")},{menu=false;addEvent(context,n,f)},leadingIcon={Icon(Icons.Rounded.CalendarMonth,null)})
                        if(toggleable)DropdownMenuItem({Text(if(tracking)"Stop tracking" else "Track on lock screen")},{
                            menu=false;toggleTracking()
                        },leadingIcon={Icon(if(tracking)Icons.Rounded.StopCircle else Icons.Rounded.NotificationsActive,null)})
                        if(f.updates.isNotEmpty() && mode==0)DropdownMenuItem({Text("All updates")},{menu=false;updates()},
                            leadingIcon={Icon(Icons.Rounded.History,null)})
                        if(stored && editable){
                        HorizontalDivider()
                        if (ui.connected && !f.manual)
                            DropdownMenuItem(
                                { Text("Refresh details") },
                                {
                                    menu = false
                                    n.run {
                                        n.repo.refreshDetail(f)
                                        n.message("Flight refreshed")
                                    }
                                },
                                leadingIcon={Icon(Icons.Rounded.Refresh,null)},
                            )
                        DropdownMenuItem(
                            { Text("Edit ticket") },
                            {
                                menu = false
                                editor=TicketPart.ALL
                            },
                            leadingIcon={Icon(Icons.Rounded.Edit,null)},
                        )
                        if ((onDevice || mineOnFlighty) && !f.manual)
                            DropdownMenuItem(
                                { Text(if (f.mine) "Move to Friends" else "Move to My Flights") },
                                {
                                    menu = false
                                    if (mineOnFlighty) change(if (f.mine) ChangeKind.FOLLOWING else ChangeKind.MINE) else n.run {
                                        n.repo.modify { it.edit(f) { v -> v.copy(mine = !f.mine) } }
                                        n.home(if (f.mine) Section.FRIENDS else Section.TRIPS)
                                    }
                                },
                                leadingIcon={Icon(if(f.mine)Icons.Rounded.People else Icons.Rounded.Flight,null)},
                            )
                        DropdownMenuItem(
                            { Text(if (f.archived) "Unarchive" else if (mineOnFlighty) "Archive" else "Archive on device") },
                            {
                                menu = false
                                if (mineOnFlighty) change(if (f.archived) ChangeKind.RESTORE else ChangeKind.ARCHIVE) else n.run {
                                    n.repo.modify {
                                        it.archiveLocally(f,t)
                                    }
                                    if (tracking) n.repo.stop()
                                    n.back()
                                }
                            },
                            leadingIcon={Icon(if(f.archived)Icons.Rounded.Unarchive else Icons.Rounded.Archive,null)},
                        )
                        if (onDevice || mineOnFlighty)
                            DropdownMenuItem(
                                { Text(if (mineOnFlighty) "Remove from Flighty" else "Remove from device", color = red) },
                                {
                                    menu = false
                                    confirmDelete = true
                                },
                                leadingIcon={Icon(Icons.Rounded.DeleteOutline,null,tint=red)},
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            Button({share()},Modifier.heightIn(min=48.dp),shape=CircleShape,
                colors=ButtonDefaults.buttonColors(containerColor=Color(0xff078aff),contentColor=Color.White),
                contentPadding=PaddingValues(horizontal=16.dp,vertical=10.dp)){
                Icon(Icons.Rounded.IosShare,null,Modifier.size(21.dp))
                Spacer(Modifier.width(7.dp))
                Text(if(live)"Live Share" else "Share flight",fontWeight=FontWeight.SemiBold,fontSize=16.sp)
            }
        }
        if(extending)Box(Modifier.fillMaxSize().graphicsLayer{
            alpha=((expansion.value-.38f)*1.84f).coerceIn(0f,1f)
        }.then(if(wide)Modifier else Modifier.clearAndSetSemantics{}).safeMapSides()){
            ExpandedMapControls(mapPage,f,position,overhead && !locate,overhead && photo!=null && !exploring,air.takeUnless{exploring},
                onFooter={foot=it},close=shrink,locate={if(locate)aircraftCamera.locate() else overview=!overview},expansion={expansion.value},
                filed=filed!=null)
        }
    }
    editor?.let{part->TicketEditor(f,part){editor=null}}
    if(planner && view.before)LeaveEditor(f){planner=false}
    if(reporting)ReportProblem(f){reporting=false}
    if(mapPicker)MapPicker(f){mapPicker=false}
    if (confirmDelete)
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Remove ${f.code}?") },
            text = {
                Text(
                    if (mineOnFlighty) "${f.from.code} → ${f.to.code} · ${f.travelDate}\n\nRemove this record and its ticket from your Flighty account on all devices? Your airline booking stays intact."
                    else "This deletes the local flight and its notes. Your Flighty account will stay unchanged."
                )
            },
            confirmButton = {
                TextButton({
                    confirmDelete = false
                    if (mineOnFlighty) change(ChangeKind.REMOVE) else {
                        val page=n.page
                        prepareRemoval(f)
                        n.run {
                            try {
                                n.repo.modify { it.drop(f.key) }
                                if (tracking) n.repo.stop()
                                if (n.page==page)n.back()
                            } finally { if(n.page==page)prepareRemoval(null) }
                        }
                    }
                }) {
                    Text("Remove", color = red)
                }
            },
            dismissButton = { TextButton({ confirmDelete = false }) { Text("Cancel") } },
        )
}

@Composable
fun TimelineEntry(f: Flight, u: Update, first: Boolean, last: Boolean) {
    val accent =
        when (u.kind) {
            "gate",
            "baggage" -> amber
            "prediction" -> Color(0xff8750e0)
            "status" -> jade
            else -> tint
        }
    val icon =
        when (u.kind) {
            "gate" -> Icons.Rounded.MeetingRoom
            "baggage" -> Icons.Rounded.Luggage
            "prediction" -> Icons.Rounded.AutoAwesome
            "aircraft",
            "equipment",
            "tail" -> Icons.Rounded.AirplanemodeActive
            "inbound" -> Icons.Rounded.FlightLand
            "schedule" -> Icons.Rounded.Schedule
            "plan" -> Icons.Rounded.Route
            else -> Icons.Rounded.FlightTakeoff
        }
    val a = if (u.atDestination) f.to else f.from
    val r =
        RoundedCornerShape(
            if (first) 21.dp else 0.dp,
            if (first) 21.dp else 0.dp,
            if (last) 21.dp else 0.dp,
            if (last) 21.dp else 0.dp,
        )
    Row(
        Modifier.fillMaxWidth()
            .background(paper, r)
            .padding(horizontal = 16.dp)
            .height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(13.dp),
    ) {
        Box(Modifier.width(33.dp).fillMaxHeight(), contentAlignment = Alignment.Center) {
            if (!first)
                Box(
                    Modifier.align(Alignment.TopCenter)
                        .fillMaxHeight(.5f)
                        .width(1.dp)
                        .background(divider)
                )
            if (!last)
                Box(
                    Modifier.align(Alignment.BottomCenter)
                        .fillMaxHeight(.5f)
                        .width(1.dp)
                        .background(divider)
                )
            Box(
                Modifier.size(33.dp)
                    .background(paper, CircleShape)
                    .background(accent.copy(.1f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, null, Modifier.size(18.dp), tint = accent)
            }
        }
        Column(Modifier.weight(1f).padding(vertical = 14.dp)) {
            Text(u.title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            val desc =
                listOfNotNull(
                        u.body.takeIf { it.isNotBlank() },
                        u.valueTime?.let { a.clock(it, prefs.clock24) + " " + a.format(it, "z") },
                    )
                    .joinToString(" · ")
            if (desc.isNotBlank())
                Text(desc, Modifier.padding(top = 3.dp), fontSize = 14.sp, color = secondary)
            if (u.source.isNotBlank() && !u.source.equals(u.body,ignoreCase=true) &&
                !(u.kind=="prediction" && u.body.equals("Predicted",ignoreCase=true) &&
                    u.source.equals("Prediction",ignoreCase=true))) Label(u.source, color = accent)
        }
        Column(Modifier.padding(top = 14.dp), horizontalAlignment = Alignment.End) {
            Label(eventTime(u.at,if(prefs.clock24)"HH:mm" else "h:mm a"))
            Label(eventTime(u.at,"MMM d · z"))
        }
    }
}

@Composable
private fun TicketChoice(title: String, labels: List<String>, code: Int?, update: (Int?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier.fillMaxWidth().clickable { open = true }.padding(vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(title, Modifier.weight(1f), fontSize = 14.sp)
            Text(code?.let { labels.getOrNull(it) ?: "Other" } ?: "Not set", color = tint, fontSize = 14.sp)
            Icon(Icons.Rounded.ExpandMore, null, tint = tint)
        }
        DropdownMenu(open, { open = false }) {
            (listOf("Not set") + labels).forEachIndexed { i, name ->
                DropdownMenuItem({ Text(name) }, { open = false; update((i - 1).takeIf { it >= 0 }) })
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun TicketEditor(f:Flight,part:TicketPart,close:()->Unit) {
    val n=nav
    val ui=state
    val context=LocalContext.current
    val original=remember(f.key){f}
    val account=ui.library.cloud.accountId
    val cloud=ui.connected && original.user==account && account.isNotBlank()
    var draft by remember(original.key){mutableStateOf(original.ticket)}
    var busy by remember { mutableStateOf(false) }
    var warning by remember { mutableStateOf<String?>(null) }
    val booking=part==TicketPart.ALL || part==TicketPart.PASTE || part==TicketPart.BOOKING
    val seat=part==TicketPart.ALL || part==TicketPart.SEAT
    val note=part==TicketPart.ALL || part==TicketPart.NOTE
    fun paste(){
        val clip=context.getSystemService(android.content.ClipboardManager::class.java)
        val text=runCatching{clip.primaryClip?.takeIf{it.itemCount>0}?.getItemAt(0)?.text?.toString()?.trim()}
            .getOrNull().orEmpty()
        if(text.matches(Regex("[A-Za-z0-9-]{2,32}"))){
            draft=draft.copy(booking=text.uppercase(Locale.US));warning=null
        }else warning="Copy just the booking code, then try again."
    }
    LaunchedEffect(part){if(part==TicketPart.PASTE)paste()}
    fun save(){
        if(busy || draft==original.ticket)return
        val target=draft.copy(seat=draft.seat.trim(),booking=draft.booking.trim())
        if(target==original.ticket){close();return}
        busy=true
        warning=null
        n.run {
            try{
                if(cloud) n.repo.enqueue(FlightEdit(account,original,ChangeKind.TICKET,target))
                else n.repo.modify {current->
                    if(current.visible.firstOrNull{it.key==f.key}?.ticket!=original.ticket)
                        throw AccessProblem(AccessProblem.Reason.CONFLICT)
                    current.edit(original){it.copy(personalTicket=target)}
                }
                close()
            }catch(e:AccessProblem){warning=e.reason.text}finally {busy=false}
        }
    }
    AppBottomSheet(onDismissRequest={if(!busy)close()},containerColor=canvas,
        sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true)) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().imePadding()
            .verticalScroll(rememberScrollState()).padding(horizontal=18.dp).padding(bottom=14.dp),
            verticalArrangement=Arrangement.spacedBy(11.dp)){
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                TextButton(close,enabled=!busy){Text("Cancel")}
                Text(when(part){
                    TicketPart.PASTE,TicketPart.BOOKING->"Booking Code"
                    TicketPart.SEAT ->"Seat"
                    TicketPart.NOTE ->"Notes"
                    else -> "My ticket"
                },Modifier.weight(1f),fontSize=17.sp,fontWeight=FontWeight.SemiBold,textAlign=TextAlign.Center)
                TextButton({save()},enabled=!busy && draft!=original.ticket){Text("Save",fontWeight=FontWeight.Bold)}
            }
            Label("${f.code} · ${f.from.code} → ${f.to.code} · ${f.travelDate}")
            if(booking){
                EditField(draft.booking,{draft=draft.copy(booking=it.uppercase(Locale.US).take(32));warning=null},
                    "Booking reference",caps=KeyboardCapitalization.Characters)
                TextButton({paste()},Modifier.align(Alignment.End)){
                    Icon(Icons.Rounded.ContentPaste,null,Modifier.size(16.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("Paste code")
                }
            }
            if(seat){
                EditField(draft.seat,{draft=draft.copy(seat=it.uppercase(Locale.US).take(12))},"Seat",caps=KeyboardCapitalization.Characters)
                TicketChoice("Position",positions,draft.seatPosition){draft=draft.copy(seatPosition=it)}
                TicketChoice("Cabin",cabins,cabins.indexOf(draft.cabin).takeIf{it>=0} ?:draft.unknownCabin){
                    draft=draft.copy(cabin=it?.let{ix->cabins[ix]}.orEmpty(),unknownCabin=null)
                }
                TicketChoice("Travel Reason",purposes,draft.reason){draft=draft.copy(reason=it)}
                if(draft.reason==CREW_REASON)Label("Crew Mode keeps operational alerts and silences flight plan and baggage claim updates.")
            }
            if(note) EditField(draft.note,{draft=draft.copy(note=it.take(4000))},"Notes",multiLine=true)
            Label(when{
                !cloud -> "Edits stay on this phone."
                !ui.online -> "Changes will sync when you’re back online."
                else -> "These details are for your Flighty record. Your airline reservation stays intact."
            })
            warning?.let{Text(it,color=red,fontSize=14.sp)}
        }
    }
}

@Composable private fun PreviewActions(enabled:Boolean,save:(Boolean)->Unit) {
    val large=LocalDensity.current.fontScale>=1.38f
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(9.dp)){
        for(mine in listOf(true,false)){
            Button({save(mine)},Modifier.weight(1f).heightIn(min=52.dp),enabled,
                shape=RoundedCornerShape(17.dp),contentPadding=PaddingValues(horizontal=9.dp,vertical=10.dp)){
                if(!large) {
                    Icon(if(mine)Icons.Rounded.Add else Icons.Rounded.PeopleAlt,null,Modifier.size(20.dp))
                    Spacer(Modifier.width(6.dp))
                }
                BasicText(if(mine)"My flight" else "Follow",maxLines=2,
                    style=LocalTextStyle.current.copy(fontSize=16.sp,lineHeight=19.sp,
                        color=LocalContentColor.current,fontWeight=FontWeight.SemiBold,textAlign=TextAlign.Center),
                    autoSize=TextAutoSize.StepBased(14.sp,16.sp,.5.sp))
            }
        }
    }
}
