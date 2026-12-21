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

import androidx.compose.ui.layout.onSizeChanged

internal fun Stop.airfield(departing:Boolean,tripKey:String?=null,inboundOf:String?=null) =
    Page.Field(airport,terminal,gate,departing,tripKey,inboundOf=inboundOf)

@Composable internal fun rememberField(a:Airport):FieldLayout? {
    val n=nav
    val ui=state
    val id=if(ui.connected)ui.library.cloud.airportIds[a.code] else null
    var field by remember(a,id){mutableStateOf(n.repo.atlas.peek(a,id))}
    val online=id!=null && ui.connected && ui.online && !ui.settings.sample && LocalPanelVisible.current
    LaunchedEffect(a,id,online) {
        if(a.pos!=null) {
            field=n.repo.atlas.load(a,id)
            if(online)try {
                if(n.repo.updateAtlas())field=n.repo.atlas.load(a,id)
            }catch(e:CancellationException){throw e}catch(_:Exception){
                // Preserve the bundled runway layer and previous good map during service outages.
            }
        }
    }
    return field
}

private fun FieldCamera.zoom(amount:Double,xFraction:Double=0.0,yFraction:Double=0.0):FieldCamera {
    val target=(span/amount).coerceIn(125.0,48000.0)
    return FieldCamera(x+xFraction*(span-target),y-yFraction*(span-target),target)
}

/** Each press advances the destination, even if several arrive before a draw.
 * A drag, pinch or automatic camera move takes over at the visible frame. */
internal class FieldZoomButtons {
    private var target:FieldCamera?=null
    private var velocity=0f
    fun clear(){target=null;velocity=0f}

    fun press(visible:FieldCamera,amount:Float,size:IntSize,route:FieldRoute?):FieldCamera? {
        val base=target?:visible
        val center=Offset(size.width*.5f,size.height*.5f)
        // Take only the new span. A round trip through the Float globe
        // would nudge the user's chosen center on every press.
        val span=route?.transform(base,center,Offset.Zero,amount,size)?.span ?: base.zoom(amount.toDouble()).span
        if(target!=null && abs(span/base.span-1)<1e-6)return null // Already headed to the limit.
        return base.copy(span=span).also{target=it}
    }

    suspend fun glide(start:FieldCamera,end:FieldCamera,draw:(FieldCamera)->Unit) {
        val distance=ln(end.span/start.span).toFloat()
        if(abs(distance)>1e-6f) {
            // Carry the speed through repeated presses. A critically damped
            // spring stays monotonic up to sqrt(stiffness) times the distance.
            val stiffness=400f
            val speed=(velocity/distance).coerceIn(0f,sqrt(stiffness))*distance
            animate(0f,distance,initialVelocity=speed,animationSpec=spring(stiffness=stiffness,visibilityThreshold=.001f)){p,v->
                velocity=v
                draw(start.copy(span=start.span*exp(p.toDouble())))
            }
        }
        draw(end)
        clear()
    }
}

/** Read the live preview once on expansion. The full map has its own
 * selection, taxi tracking and optional on-device position. */
internal class FieldPreview {
    var read:(()->FieldCamera?)?=null
    val camera get()=read?.invoke()
    var onRoute by mutableStateOf(false)
}

@Composable internal fun FieldSurface(
    field:FieldLayout,selection:Page.Field,modifier:Modifier,expanded:Boolean=false,photoEnabled:Boolean=true,
    open:(()->Unit)?=null, approach:GateApproach?=null, towards:Point?=null,traffic:TrafficLayer?=null,
    locator:Locator?=null,hasNotice:Boolean=false,webLink:Boolean=false,followTaxi:Boolean=false,refocus:Int=0,
    landing:LandingMap?=null,preview:FieldPreview?=null,
    opening:FieldCamera?=null,trip:Flight?=null,filed:PlanPreview?=null,select:((Page.Field)->Unit)?=null
){
    val dp=LocalDensity.current.density
    val repo=nav.repo
    val city=field.airport
    val route=trip?.takeIf{it.from.pos!=null && it.destination.pos!=null &&
        (it.from.code==city.code || it.destination.code==city.code)}
    val travel=remember(field,route!=null){if(route!=null)FieldRoute(field.center,field.radius) else null}
    val data=if(traffic!=null || !prefs.publicTraffic)traffic else rememberTraffic(TrafficArea.airport(city),
        selection.tripKey?.let{key->state.library.visible.find{it.key==key}},city)
    val match=remember(field,selection){field.findGate(selection.terminal,selection.gate)}
    val stand=remember(field,selection){field.stand(selection.terminal,selection.gate)}
    val target=remember(field,selection){field.camera(selection.terminal,selection.gate)}
    val taxi=data?.taxi?.takeIf{data.focus==it.last.call}
    val autoTaxi=taxi?.takeIf{followTaxi && !expanded}
    val taxiPoint=taxi?.fix?.point?.mercator()?.relativeTo(field.center)
    // Animate only consecutive observations on this same stop. A long gap or
    // reassigned aircraft has no continuous movement to display.
    val taxiMarker=if(taxiPoint==null)null else key(taxi.target,taxi.first){
        animateOffsetAsState(Offset(taxiPoint.x.toFloat(),taxiPoint.y.toFloat()),
            tween(760,easing=FastOutSlowInEasing),label="Taxi position")
    }
    val direction=towards ?: route?.let{if(city.code==it.from.code)it.destination.pos else it.from.pos}
    val painter=remember(field,dp,direction){FieldPainter(field,dp,direction)}
    var viewSize by remember {mutableStateOf(IntSize.Zero)}
    var bounds by remember {mutableStateOf(IntSize.Zero)}
    val aspect=(viewSize.width.toDouble()/max(1,viewSize.height)).coerceAtLeast(1.0)
    val fit=if(autoTaxi!=null)field.taxiCamera(autoTaxi) else if(match==null)target.copy(span=(target.span*aspect).coerceAtMost(48000.0)) else target
    var camera by remember(city,opening){mutableStateOf(opening?:fit)}
    // Automatic framing of a taxiing or nearby aircraft belongs to the
    // airport. Only an explicit map gesture may leave that surface.
    var manual by remember(city,opening){mutableStateOf(opening!=null)}
    val blend by remember(city,opening,travel){derivedStateOf{if(manual)travel?.blend(camera)?:0f else 0f}}
    val wide by remember(city,opening,travel){derivedStateOf{blend>=.5f}}
    val projection by remember(city,opening,travel){derivedStateOf{travel?.frame(camera,bounds)}}
    if(preview!=null)SideEffect {preview.onRoute=wide}
    val scope=rememberCoroutineScope()
    var flight by remember{mutableStateOf<Job?>(null)}
    val buttons=remember(city,opening){FieldZoomButtons()}
    var privateCamera by remember(city){mutableStateOf(false)}
    fun interrupt() {
        flight?.cancel()
        buttons.clear()
    }
    fun move(next:FieldCamera,local:Boolean=privateCamera,taxiMove:Boolean=false,automatic:Boolean=false) {
        interrupt()
        if(!automatic)manual=true
        if(local)privateCamera=true
        val start=camera
        val crossing=travel?.takeIf{blend>0f || !automatic && it.blend(next)>0f}
        if(start==next || !expanded && !taxiMove && crossing==null){
            camera=next
            privateCamera=local
            manual=!automatic
            return
        }
        flight=scope.launch {
            val duration=when {
                taxiMove->760
                crossing!=null && max(start.span/next.span,next.span/start.span)>6->740
                else->370
            }
            animate(0f,1f,animationSpec=tween(duration,easing=FastOutSlowInEasing)) {p,_->
                camera=crossing?.animate(start,next,bounds,p)?:FieldCamera(start.x+(next.x-start.x)*p,start.y+(next.y-start.y)*p,
                    start.span*(next.span/start.span).pow(p.toDouble()))
            }
            camera=next
            privateCamera=local
            manual=!automatic
        }
    }
    val chosen=data?.selected
    val spot=locator?.spot
    fun fitLocation(point:FieldSpot) {
        val ratio=(viewSize.width.toDouble()/max(1,viewSize.height)).coerceIn(.45,2.2)
        move(field.locationCamera(point,selection,ratio),local=true,automatic=true)
    }
    // Terminal geometry and aerial photos can finish loading during a
    // gesture. Only a new selection or Recenter resumes automatic framing.
    // The flight preview already tracks the assignment independently
    // of who saved the flight. Full-screen selections use the whole stop.
    val focus=remember(city.code,preview?:selection,chosen?.call,spot!=null,followTaxi,refocus,opening){Any()}
    // A prepared airport can receive the preview after it was measured.
    // Only its first selection inherits the manual camera. New gate
    // assignments and location requests always regain automatic framing.
    val first=remember(city,opening){focus}
    val following=remember(focus){mutableStateOf(opening==null || focus!==first)}
    if(preview!=null && !expanded && locator==null)DisposableEffect(preview,following) {
        preview.read={if(following.value || privateCamera)null else camera}
        onDispose{preview.read=null}
    }
    val followState by rememberUpdatedState(following)
    val latestField by rememberUpdatedState(field)
    val lastTaxi=remember(city.code){booleanArrayOf(false)}
    LaunchedEffect(fit,following,chosen?.call,chosen?.fix?.point,spot!=null,autoTaxi!=null){
        val leavingTaxi=lastTaxi[0]
        lastTaxi[0]=autoTaxi!=null
        if(!following.value)return@LaunchedEffect
        if(expanded && chosen!=null){
            val p=chosen.fix.point.mercator().relativeTo(field.center)
            move(FieldCamera(p.x,p.y,if(chosen.ground)1480.0 else 18700.0),local=false,taxiMove=taxi!=null,automatic=true)
        }else if(spot!=null)fitLocation(spot) else move(fit,local=false,taxiMove=autoTaxi!=null || leavingTaxi,automatic=true)
    }
    val currentData by rememberUpdatedState(data)
    val online=state.online && LocalPanelVisible.current
    val photos=photoEnabled && prefs.airfieldImagery && !prefs.sample
    // Pin all image requests to the airport when the camera has followed the
    // user's position, including the animation back and any interrupted pan.
    val imageryCamera=if(!photos || wide)target else if(privateCamera || spot!=null)field.camera("","")
        else if(!expanded && following.value)fit else camera
    val landingLayers=if(landing!=null && photos && !repo.imagery.lowMemory)
        remember(landing,field,target) {
            (listOfNotNull(landing.base())+field.approachFrames(target).mapNotNull{repo.imagery.peek(it)})
                .sortedByDescending{it.square.side}
        }else emptyList()
    val square=if(photos && !wide)AirfieldSquare.forField(field,imageryCamera.center,imageryCamera.span*
        (if(expanded) (viewSize.height.toDouble()/max(1,viewSize.width)).coerceIn(1.0,2.8) else 1.0)) else null
    // A lowered sheet can expose a taller area than the high resolution
    // square. Keep one coarser view below it across rotation and panning.
    val parent=remember(square,field){
        square?.let{s->AirfieldSquare.forField(field,imageryCamera.center,s.side.toDouble())}
    }
    var underlay by remember(parent){mutableStateOf(parent?.let{repo.imagery.peek(it)})}
    LaunchedEffect(parent,online){
        val spec=parent?:return@LaunchedEffect
        if(underlay==null) {
            if(expanded)delay(640L)
            underlay=repo.imagery.fetch(spec,online)
        }
    }
    var image by remember(city,photos){mutableStateOf(square?.let{repo.imagery.peek(it)})}
    var previous by remember(city,photos){mutableStateOf<FieldPhoto?>(null)}
    val opacity=remember(city,photos){Animatable(if(image!=null)1f else 0f)}
    // A user pan, nearby aircraft, or location fix must never choose the
    // extra request. The only eligible center is the published stand.
    val refine=online && photos && !privateCamera && spot==null && chosen==null &&
        selection.tripKey!=null && match!=null && imageryCamera==target
    LaunchedEffect(square,online,refine) {
        val spec=square ?:return@LaunchedEffect
        suspend fun display(next:FieldPhoto){
            if(next.image===image?.image)return
            previous=image
            image=next
            opacity.snapTo(0f)
        }
        if(image?.square!=spec) {
            val next=repo.imagery.peek(spec) ?: run {
                delay(if(expanded)440L else 130L)
                repo.imagery.fetch(spec,online)
            } ?:return@LaunchedEffect
            display(next)
        }
        if(refine && image?.detailed==false) {
            delay(490L)
            repo.imagery.refine(spec)?.let{display(it)}
        }
    }
    LaunchedEffect(image){if(image!=null)opacity.animateTo(1f,tween(235))}
    // The expanded camera needs a tall export. Keep the finer assigned gate
    // image on top of it. Never request a refinement centered on a pan or GPS fix.
    val assigned=photos && selection.tripKey!=null && match!=null && !wide && !privateCamera &&
        spot==null && chosen==null && autoTaxi==null && landing==null && approach==null
    val small=if(assigned && expanded && !repo.imagery.lowMemory && square!=null &&
        square.side<=3584 && camera.span<=900)
        remember(field,target){AirfieldSquare.forField(field,target.center,target.span)} else null
    var apron by remember(small){mutableStateOf<FieldPhoto?>(null)}
    LaunchedEffect(small,online,refine) {
        if(small==null || apron!=null || small.side!=896)return@LaunchedEffect
        val detail=when {
            refine -> repo.imagery.refine(small) ?: repo.imagery.fetch(small,false)
            !online -> repo.imagery.fetch(small,false)
            else -> repo.imagery.peek(small)
        }
        apron=detail?.apronDetail()
    }
    val apronAlpha=animateFloatAsState(if(apron==null)0f else 1f,tween(200),label="Gate detail")

    // Local-only surveys are a close zoom layer. They leave the ordinary
    // gate camera, traffic, location controls and wider satellite map alone.
    val window=if(assigned && camera.span<900 && !repo.imagery.lowMemory)
        remember(field,target){SurveyWindow.at(city.code,field.center,target.center)} else null
    // Retain a loaded window across Recenter, without preparing it for
    // every preview or rebuilding a texture on each crossing of the scale.
    val prepare=manual && camera.span<530
    var survey by remember(window){mutableStateOf<GateSurvey?>(null)}
    LaunchedEffect(window,prepare) {
        if(window!=null && prepare && survey==null)survey=repo.gateSurveys.read(window)
    }
    // A sheet drag changes the preview height without changing the stable
    // image request size. The visibility test must use the live canvas.
    val margin=if(window!=null && bounds.width>0 && bounds.height>0)
        window.margin(field.center,camera,bounds.height.toDouble()/bounds.width) else 0.0
    // Finish on one photograph even if a pinch stops during the transition.
    val surveyAlpha=remember(window){Animatable(0f)}
    val showSurvey=survey?.window?.visibleAtRest(margin)==true
    LaunchedEffect(window,showSurvey){
        if(showSurvey)surveyAlpha.animateTo(1f,tween(155))
        else if(surveyAlpha.value>0f)surveyAlpha.animateTo(0f,tween(100))
    }
    val fading by remember(surveyAlpha){derivedStateOf{surveyAlpha.value>0f}}
    val local=if(margin>1.0 && (showSurvey || fading))survey else null
    val diagram=field.diagram
    var ink by remember(diagram){mutableStateOf(repo.atlas.ink.peek(diagram))}
    LaunchedEffect(diagram,image!=null || underlay!=null) {
        if(diagram!=null && image==null && underlay==null && ink==null)ink=repo.atlas.ink.load(diagram)
    }
    val pick by rememberUpdatedState(select)
    val latestFit by rememberUpdatedState(fit)
    val openMap by rememberUpdatedState(open)
    fun zoomButton(amount:Float) {
        following.value=false
        manual=true
        val start=camera
        val next=buttons.press(start,amount,bounds,travel)?:return
        flight?.cancel()
        flight=scope.launch { buttons.glide(start,next){camera=it} }
    }
    fun scaleBy(amount:Float,size:IntSize,anchor:Offset):FieldCamera {
        val w=size.width.coerceAtLeast(1).toDouble()
        return travel?.transform(camera,anchor,Offset.Zero,amount,size) ?:
            camera.zoom(amount.toDouble(),(anchor.x-size.width*.5)/w,(anchor.y-size.height*.5)/w)
    }
    val input=if(!expanded && open==null)Modifier else Modifier
        .mapGestures(city.code,expanded,onDoubleTap=if(expanded){{point,size->
            followState.value=camera.span<260
            if(camera.span<260)move(latestFit,automatic=true) else move(scaleBy(2f,size,point))
        }} else null,onTap={p->
            if(!expanded)openMap?.invoke()
            else if(!wide) {
                val layer=currentData
                val station=painter.hitStation(p.x,p.y)
                val aircraft=if(station==null)painter.hitAircraft(p.x,p.y,layer) else null
                if(layer!=null && aircraft!=null)layer.select(aircraft)
                else pick?.let { choose ->
                    (station?:painter.hitStation(p.x,p.y,near=true))?.let{
                        layer?.select?.invoke(null)
                        choose(it)
                    }
                }
            }
        }){center,pan,zoom,size->
            followState.value=false
            interrupt()
            manual=true
            if(travel!=null)camera=travel.transform(camera,center,pan,zoom,size)
            else {
                val w=size.width.toDouble().coerceAtLeast(1.0)
                val v=scaleBy(zoom,size,center)
                val max=if(currentData?.enabled==true)max(latestField.radius*1.22,40000.0) else latestField.radius*1.22
                camera=v.copy(x=(v.x-pan.x*v.span/w).coerceIn(-max,max),
                    y=(v.y+pan.y*v.span/w).coerceIn(-max,max))
            }
        }
    val description=buildString{
        append(city.code+" airport map")
        if(match!=null){
            if(match.terminal.name.isNotBlank())append(", "+match.terminal.name)
            append(", gate "+match.gate.label)
            if(field.communityEdition!=null)append(", approximate location")
        }
        if(stand!=null)append(", aircraft stand "+stand.ref+", boarding gate location unavailable")
        if(field.strips.isNotEmpty())append(", "+field.strips.size+" runways")
        if(spot!=null)append(", showing your location")
        if(taxi!=null)append(", taxi position available")
        if(field.diagram!=null && image==null)append(", FAA airport diagram")
    }
    val status=WindowInsets.statusBars.getTop(LocalDensity.current).toFloat()
    val community=field.communityEdition!=null || stand!=null
    val compact=!expanded && selection.tripKey!=null
    val topBadge=compact && (!state.online || taxi!=null || match==null && selection.gate.isNotBlank())
    val showTrack=prefs.mapRoutes
    // A short landscape preview puts Offline in the upper left. Use the
    // strip next to Locate for the attribution so neither label is obscured.
    val below=compact && community && viewSize.width>=500*dp && viewSize.width>viewSize.height*1.75f
    val bottom=if(expanded)12.dp else if(compact && community && !below)87.dp else 35.dp
    val inset=if(compact && (!community || below))70.dp else 9.dp
    var legendSize by remember(field){mutableStateOf(IntSize.Zero)}
    val drawRoute by remember(city,opening,travel){derivedStateOf{blend>0f}}
    Box(modifier.clipToBounds().onSizeChanged{
        bounds=it
        if (viewSize.width!=it.width || expanded)viewSize=it
    }.then(input).semantics {
        if(wide && route!=null) {
            testTag="field-route"
            contentDescription="Route from "+route.from.code+" to "+route.destination.code
            stateDescription="Exploring airport"
            projection?.let{this[FieldRoutePose]=it.pose}
        }
    }){
        if(drawRoute && route!=null) {
            // Keeping the pointer detector above both surfaces allows one
            // continuous pinch to go from the gate to the whole route.
            // A private location must never influence a tile request.
            val satellite=rememberSatelliteMap(!privateCamera && spot==null && photoEnabled)
            LaunchedEffect(satellite,travel,opening) {
                if(satellite!=null)snapshotFlow{projection}.collect { frame->
                    if(frame!=null)satellite.aim(frame.pose,frame.height)
                }
            }
            RouteMap(repo.map,listOf(route),now,Modifier.matchParentSize().clearAndSetSemantics{},
                night=night,interactive=expanded,previewGestures=!expanded,
                topSpace=62f,bottomSpace=53f,externalView={requireNotNull(projection)},externalTerrain=satellite,filed=filed)
            if(satellite!=null) Canvas(Modifier.matchParentSize().semantics {
                satellite.ready?.let{this[SatelliteZoom]=it}
            }) {
                val frame=projection?:return@Canvas
                if(satellite.opacity(frame.pose,frame.height)>.1f)
                    satellite.credit(drawContext.canvas.nativeCanvas,density,size.height,false)
            }
        }
        // Keep an unchanged airfield in a single layer during panel and map transitions.
        val scene=Modifier.graphicsLayer{
            alpha=1f-blend
            if(!expanded)compositingStrategy=CompositingStrategy.Offscreen
        }
        Canvas(Modifier.fillMaxSize().then(scene).semantics{
            if(wide)return@semantics
            contentDescription=description
            if(expanded || autoTaxi!=null || landing!=null) stateDescription=when {
                landing!=null -> "Zooming to arrival airport"
                !following.value -> "Exploring airport"
                autoTaxi!=null || taxi!=null && chosen!=null -> "Following taxiing aircraft"
                match!=null && spot==null && chosen==null -> "Following gate"
                else -> "Centered"
            }
        }){
            if(blend>=1f)return@Canvas
            val cameraNow=landing?.camera(field.center,camera) ?: approach?.camera(camera) ?: camera
            val legend=legendSize.takeIf{it!=IntSize.Zero}?.let{
                val x=inset.toPx()
                val y=size.height-bottom.toPx()
                android.graphics.RectF(x-2*dp,y-it.height-2*dp,x+it.width+2*dp,y+2*dp)
            }
            painter.paint(drawContext.canvas.nativeCanvas,size.width,size.height,cameraNow,selection.terminal,
                selection.gate,selection.departing,image,opacity.value,previous,approach?.levels?:landingLayers,underlay,data,spot,ink,
                FieldOverlays(status,expanded,compact,hasNotice,legend,topBadge,webLink),
                taxiMarker?.value?.let{WorldPoint(it.x.toDouble(),it.y.toDouble())},showTrack,landing!=null,
                apron=apron,apronAlpha=apronAlpha.value,survey=local,
                surveyAlpha=local?.let{min(surveyAlpha.value,it.window.opacity(margin))}?:0f)
            landing?.blend(drawContext.canvas.nativeCanvas,size.width,size.height,field.center,cameraNow)
        }
        val baseCredit=when{
            local!=null -> local.window.credit
            image!=null || underlay!=null -> "USGS · USDA"
            field.diagram!=null -> "FAA · "+field.diagram.edition.substringBefore(" – ").substringAfter(' ')
            else -> null
        }
        if(data!=null && !wide)ObservationCaption(data,Modifier.align(Alignment.BottomStart)
            .padding(start=9.dp,bottom=bottom+with(LocalDensity.current){legendSize.height.toDp()}+5.dp))
        if(wide && filed!=null)Text(PLAN_LABEL,Modifier.align(Alignment.BottomStart)
            .padding(start=if(expanded)12.dp else 61.dp,bottom=if(expanded)33.dp else 79.dp)
            .background(Color(0xd9262b36),CircleShape).padding(horizontal=9.dp,vertical=6.dp),
            color=Color.White,fontWeight=FontWeight.Medium,fontSize=11.sp)
        if(!wide && (baseCredit!=null || community)){
            val credit=remember(baseCredit,community,compact){buildAnnotatedString {
                when(baseCredit) {
                    "MassGIS 2025" -> withLink(LinkAnnotation.Url(MASS_SURVEY_URL)){append(baseCredit)}
                    "© NYC OTI 2024" -> {
                        withLink(LinkAnnotation.Url(NYC_SURVEY_URL)){append(baseCredit)}
                        withLink(LinkAnnotation.Url(SURVEY_LICENSE_URL)){append(" CC BY")}
                    }
                    null -> Unit
                    else -> append(baseCredit)
                }
                if(community){
                    if(baseCredit!=null)append(if(compact)"\n" else "  ·  ")
                    withLink(LinkAnnotation.Url("https://www.openstreetmap.org/copyright")){
                        append("© OpenStreetMap")
                    }
                }
            }}
            Text(credit,Modifier.align(Alignment.BottomStart)
                .testTag(if(image!=null)"airfield-photo-credit" else "airfield-map-credit")
                .padding(start=inset,bottom=bottom,end=if(expanded)62.dp else 9.dp)
                .onSizeChanged{legendSize=it}
                .background(Color(0xc5080f19),RoundedCornerShape(5.dp)).padding(horizontal=5.dp,vertical=3.dp),
                color=Color.White,fontWeight=FontWeight.Medium,fontSize=10.sp,lineHeight=12.sp)
        }
        if(expanded) {
            val shade=Color(0xe02a303a)
            // The runway labels of a wide field sit at center right on a phone.
            // Keep controls in the lower margin unless the map is too short.
            val tall=viewSize.height>viewSize.width*1.15f
            Column(Modifier.align(if(tall)Alignment.BottomEnd else Alignment.CenterEnd)
                .padding(end=10.dp,bottom=if(tall)15.dp else 0.dp),verticalArrangement=Arrangement.spacedBy(9.dp)) {
                RoundIcon(Icons.Rounded.Add,"Zoom in",{zoomButton(1.9f)},fill=shade,fg=Color.White)
                RoundIcon(Icons.Rounded.Remove,"Zoom out",{zoomButton(.55f)},fill=shade,fg=Color.White)
                RoundIcon(Icons.Rounded.CenterFocusStrong,"Recenter airport",{
                    following.value=true
                    data?.select?.invoke(null)
                    if(spot!=null)fitLocation(spot) else move(fit,local=false,automatic=true)
                },fill=shade,fg=Color.White)
            }
        }
    }
}

@Composable private fun FieldNotice(notice:String,color:Color,interrupted:Boolean,modifier:Modifier=Modifier){
    val slide=remember(notice){Animatable(0f)}
    LaunchedEffect(slide){slide.animateTo(1f,tween(245,easing=FastOutSlowInEasing))}
    val shape=RoundedCornerShape(14.dp)
    Row(modifier.padding(horizontal=16.dp).widthIn(max=460.dp).graphicsLayer {
        translationY=-9.dp.toPx()*(1f-slide.value)
        alpha=.87f+.13f*slide.value
    }.shadow(6.dp,shape).background(canvas).background(color.copy(.13f))
        .semantics{liveRegion=LiveRegionMode.Polite}
        .testTag("field-update").padding(horizontal=14.dp,vertical=11.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
        Icon(if(interrupted)Icons.Rounded.Warning else Icons.Rounded.Info,null,
            Modifier.size(18.dp),tint=color)
        Text(notice,Modifier.weight(1f,fill=false),fontWeight=FontWeight.SemiBold,fontSize=14.sp,lineHeight=18.sp,color=color)
    }
}

@Composable internal fun FieldScreen(origin:Page.Field,opening:FieldCamera?=null){
    val n=nav
    val ui=state
    val t=now
    val entry=origin.resolveIn(ui.library.visible,ui.library.cloud.refreshedAt)
        ?:if(origin.inboundOf==null && origin.tripKey?.startsWith("|")==true)
            n.stack.asReversed().firstNotNullOfOrNull{row->
                (row.page as? Page.Detail)?.takeIf{it.inboundOf==null && it.original.key==origin.tripKey}?.original
            } else null
    var prior by remember(origin){mutableStateOf<FieldAssignment?>(null)}
    val assignment=origin.assignment(entry,t,prior)
    SideEffect { if(prior!=assignment)prior=assignment }
    if(assignment==null){
        FlightUnavailable(origin.inboundOf!=null)
        return
    }
    val target=assignment.target
    val a=target.port
    val field=rememberField(a)?.forAssignment(target.terminal,target.gate)
    val traffic=rememberTraffic(TrafficArea.airport(a),entry,a)
    // Only the standalone airport browser has a manual selection. A flight
    // keeps its direction and live assignment even before a gate is known.
    val browsing=origin.departing==null && origin.tripKey==null
    var selected by remember(origin,a.code){mutableStateOf<Page.Field?>(null)}
    val chosen=if(browsing)selected ?: target else target
    val initial=remember(origin,opening,a.code) {
        opening?.takeIf{!origin.locate && !assignment.interrupted && chosen==origin}
    }
    val warning=when{
        origin.tripKey==null || assignment.interrupted -> null
        !ui.online -> "Offline · Last known details"
        entry!=null && ui.stale(entry,t) -> "Saved details · Check airport displays"
        else -> null
    }
    val notice=listOfNotNull(assignment.note,warning).joinToString(" · ")
    val tone=if(assignment.interrupted)red else if(warning!=null)amber else tint
    val floating=LocalWindowInfo.current.containerSize.height>=with(LocalDensity.current){510.dp.roundToPx()}
    var pictures by rememberSaveable{mutableStateOf(true)}
    val match=field?.findGate(chosen.terminal,chosen.gate)
    val webMap=if(chosen.gate.isNotBlank() && match==null && field!=null &&
        traffic?.selected==null) a.terminalMap(chosen.terminal) else null
    val context=LocalContext.current
    val usable=field!=null && (field.allPoints.isNotEmpty() || traffic?.enabled==true)
    val filed=entry?.let{n.planOwner(it)?.filedPreview}?.takeIf{it.appliesTo(rememberPlanLeg(entry),t)}
    val locator=if(usable)rememberLocator(field!!,origin.locate && a.code==origin.port.code,n.page==origin) else null
    TrafficHost(traffic,a.code+"  ·  "+a.city){openTraffic->
        Column(Modifier.fillMaxSize().safeMapSides().navigationBarsPadding()) {
            Box(Modifier.weight(1f).fillMaxWidth().background(Color(0xff122333))){
                if(usable)FieldSurface(field!!,chosen,Modifier.fillMaxSize(),
                    expanded=true,photoEnabled=pictures,traffic=traffic,locator=locator,opening=initial,trip=entry,filed=filed,
                    hasNotice=floating && notice.isNotBlank(),webLink=webMap!=null,
                    select=if(browsing)({selected=it}) else null)
                else RouteMap(n.repo.map,listOfNotNull(entry),now,Modifier.fillMaxSize(),a.takeIf{entry==null},night=night,
                    interactive=true,topSpace=52f,bottomSpace=0f)
                val fill=Color(0xe4272e38)
                RoundIcon(Icons.Rounded.Close,"Close airport map",{if(n.page==origin)n.back()},Modifier.pullTitle().statusBarsPadding().padding(12.dp),
                    fill=fill,fg=Color.White)
                if(traffic!=null && field!=null)TrafficButton(traffic,openTraffic,
                    Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top=13.dp,start=70.dp,end=70.dp))
                if(a.country=="US" && !prefs.sample && prefs.airfieldImagery)RoundIcon(Icons.Rounded.Layers,
                    if(pictures)"Hide aerial photo" else "Show aerial photo",{pictures=!pictures},
                    Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(12.dp),fill=fill,fg=Color.White)
                // This optional action can appear on a gate reassignment. Keep it
                // above attribution and outside the measured caption so neither
                // recenter nor zoom moves just as someone reaches to use it.
                if(webMap!=null) {
                    Row(Modifier.align(Alignment.BottomStart).padding(start=12.dp,bottom=if(traffic?.points?.isNotEmpty()==true)71.dp else 48.dp,end=73.dp)
                        .clip(CircleShape)
                        .background(fill).clickable(role=Role.Button){
                            val link=android.content.Intent(android.content.Intent.ACTION_VIEW,android.net.Uri.parse(webMap))
                                .addCategory(android.content.Intent.CATEGORY_BROWSABLE)
                            runCatching{context.startActivity(link)}.onFailure{n.message("Couldn’t open the airport map.")}
                        }.heightIn(min=44.dp).padding(horizontal=14.dp,vertical=6.dp),
                        horizontalArrangement=Arrangement.spacedBy(10.dp),verticalAlignment=Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Map,null,Modifier.size(20.dp),tint=Color.White)
                        Text("Official "+a.code+" map",Modifier.weight(1f,fill=false),maxLines=1,overflow=TextOverflow.Ellipsis,fontWeight=FontWeight.SemiBold,
                            color=Color.White,fontSize=15.sp)
                        Icon(Icons.AutoMirrored.Rounded.OpenInNew,null,Modifier.size(16.dp),tint=Color.White)
                    }
                }
                // Keep the map, its gesture transform and controls stationary when
                // a live assignment arrives. Compact landscape uses the footer.
                if(floating && notice.isNotBlank())FieldNotice(notice,tone,assignment.interrupted,
                    Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top=68.dp))
            }
            Column(Modifier.fillMaxWidth().pullTitle().testTag("field-caption").padding(top=15.dp,bottom=12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                if(!floating && notice.isNotBlank())FieldNotice(notice,tone,assignment.interrupted)
                if(traffic?.selected!=null)ChosenAircraft(traffic)
                else Row(Modifier.padding(horizontal=18.dp),verticalAlignment=Alignment.CenterVertically){
                    Column(Modifier.weight(1f)){
                        val terminal=chosen.terminal
                        val name=a.terminalLabel(terminal).ifBlank{a.city}
                        Text(a.code+" · "+name,maxLines=1,overflow=TextOverflow.Ellipsis,fontWeight=FontWeight.Bold,fontSize=19.sp)
                        val gate=chosen.gate
                        Label(when{
                            field?.stand(terminal,gate)!=null -> "Gate $gate · Aircraft stand shown"
                            gate.isNotBlank() && match==null -> "Gate $gate · Exact position unavailable"
                            match!=null && field?.communityEdition!=null -> "Gate $gate · Approximate location"
                            match!=null-> "Gate $gate · "+when(chosen.departing){true->"Departure";false->"Arrival";null->"Selected stand"}
                            !browsing -> "No gate reported"
                            field?.allPoints?.isEmpty()==true -> "Terminal map unavailable"
                            field?.named?.isEmpty()==true && field.terminals.none{it.gates.isNotEmpty()} -> "Pinch to zoom"
                            field?.terminals?.none{it.gates.isNotEmpty()}==true -> "Pinch to zoom · Tap a terminal"
                            else -> "Pinch to zoom · Tap a gate or terminal"
                        })
                    }
                    if(selected!=null) TextButton({selected=null}){Text("Reset")}
                    traffic?.taxi?.let {ground->
                        RoundIcon(Icons.Rounded.Flight,"Find taxiing aircraft",{
                            traffic.select(ground.last)
                        },fill=paper,fg=tint)
                    }
                    if(locator!=null)RoundIcon(Icons.Rounded.NearMe,
                        if(locator.active)"Hide my location" else "Find me at "+a.code,
                        {traffic?.select?.invoke(null);locator.toggle()},
                        fill=if(locator.active)tint else paper,fg=if(locator.active)Color.White else tint)
                }
                if(locator!=null && traffic?.selected==null && (locator.active || locator.message.isNotBlank())){
                    val fix=locator.spot
                    val report=when{
                        locator.message.isNotBlank()->locator.message
                        fix==null->"Finding your location…"
                        else->"Your location · Accuracy about "+if(prefs.kilometers)fix.meters.toString()+" m"
                            else (fix.meters*3.28084).roundToInt().toString()+" ft"
                    }
                    Label(report,Modifier.padding(horizontal=18.dp),color=if(fix==null)secondary else tint)
                }
                if(browsing && field!=null && field.named.isNotEmpty()){
                    val terminal=field.terminal(chosen.terminal)?:match?.terminal
                    val active=field.named.indexOfFirst{it===terminal}+1
                    val chips=rememberLazyListState(initialFirstVisibleItemIndex=active)
                    val indent=with(LocalDensity.current){(-22).dp.roundToPx()}
                    LaunchedEffect(active,field.named.size){
                        val layout=chips.layoutInfo
                        val cell=layout.visibleItemsInfo.firstOrNull{it.index==active}
                        if(cell==null || cell.offset<0 ||
                            cell.offset+cell.size>layout.viewportEndOffset-layout.afterContentPadding)
                            chips.animateScrollToItem(active,indent)
                    }
                    LazyRow(Modifier.testTag("terminal-options"),state=chips,
                        contentPadding=PaddingValues(horizontal=16.dp),horizontalArrangement=Arrangement.spacedBy(7.dp)){
                        item{FilterChip(chosen.terminal.isEmpty() && chosen.gate.isEmpty(),
                            {traffic?.select?.invoke(null);selected=Page.Field(a)},{Text("Airport")})}
                        items(field.named){t->
                            FilterChip(t===terminal,{traffic?.select?.invoke(null);selected=Page.Field(a,t.name)},
                                {Text(a.terminalLabel(t.name))})
                        }
                    }
                }
            }
        }
    }
}
