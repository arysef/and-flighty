package dev.airframe

import android.graphics.*
import android.os.Build
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.*

private class StarField {
    private val tints = intArrayOf(0x46badbff,0x59c5ddef,0x70dbeeff,0x95e9f4ff.toInt())
    private val dots = arrayOf(FloatArray(480), FloatArray(210), FloatArray(78), FloatArray(24))
    private var width = -1f
    private var height = -1f

    fun draw(c: android.graphics.Canvas, w: Float, h: Float, dp: Float, p: Paint) {
        c.drawColor(0xff010104.toInt())
        p.style = Paint.Style.FILL
        for ((i, layer) in dots.withIndex()) {
            if (w != width || h != height) {
                val r = kotlin.random.Random(883 + i)
                for (j in layer.indices step 2) {
                    layer[j] = r.nextFloat() * w
                    layer[j+1] = r.nextFloat() * h
                }
            }
            p.color = tints[i]
            p.strokeWidth = 2f * dp * (.21f + i * .095f)
            c.drawPoints(layer, p)
        }
        width = w
        height = h
    }
}

private data class CityDot(val name:String,val v:Vector3) { val lines=name.split('\n') }
private val oceans = listOf(
    CityDot("North\nPacific\nOcean",Point(27.0,-158.0).vector()),
    CityDot("North\nAtlantic\nOcean",Point(28.0,-43.0).vector()),
    CityDot("Greenland\nSea",Point(75.0,-4.0).vector()),
    CityDot("Arctic\nOcean",Point(83.0,-144.0).vector()),
    CityDot("South\nPacific\nOcean",Point(-17.0,-132.0).vector()),
    CityDot("South\nAtlantic\nOcean",Point(-28.0,-20.0).vector()),
    CityDot("Indian\nOcean",Point(-17.0,80.0).vector()),
    CityDot("Arabian\nSea",Point(14.0,64.0).vector()),
    CityDot("Baffin\nBay",Point(72.0,-63.0).vector()),
    CityDot("Gulf of\nAlaska",Point(54.0,-146.0).vector()),
    CityDot("Caribbean\nSea",Point(15.1,-72.0).vector()),
    CityDot("Mediterranean\nSea",Point(34.0,19.0).vector())
)
private val continents = listOf(
    CityDot("NORTH\nAMERICA",Point(53.5,-102.0).vector()),
    CityDot("SOUTH\nAMERICA",Point(-14.0,-58.0).vector()),
    CityDot("EUROPE",Point(53.0,18.0).vector()),
    CityDot("AFRICA",Point(7.0,18.0).vector()),
    CityDot("ASIA",Point(47.0,87.0).vector()),
    CityDot("AUSTRALIA",Point(-25.0,134.0).vector()),
)

internal class PassportNetwork(flights:List<Flight>){
    val focus=routeFocus(flights,true)
    val heat=PassportHeat(flights)
    val lines=routes(flights,true,heat=heat)
    val ink=TransitNetwork(lines,heat)
}

/** Project the same immutable polylines in either direction during a tab
 * change. The outgoing globe keeps only geometry and line weights. */
internal class TransitNetwork(val strokes:List<Stroke>,val airports:List<Dot>) {
    class Stroke(val points:List<Vector3>,val tier:TravelTier)
    class Dot(val normal:Vector3,val tier:TravelTier)
    constructor(lines:List<SkyRoute>,heat:PassportHeat):this(
        lines.map { Stroke(it.points,TravelTier.of(it.visits)) },
        heat.airports.map { Dot(it.normal,it.tier) })
}

internal data class SkyRoute(
    val f:Flight,
    val a:Point,
    val b:Point,
    val points:List<Vector3>,
    val visits:Int,
    val measured:ObservedArc?,
)

private fun routes(flights:List<Flight>, passport:Boolean,position:PositionDisplay?=null,heat:PassportHeat?=null,home:Boolean=false,
                   filed:PlanPreview?=null): List<SkyRoute> {
    val networks=heat?.routes?:flights.asSequence().filter{it.from.pos!=null && it.destination.pos!=null && it.hasRoute}
        .distinctBy{it.from.code+"-"+it.destination.code}.take(10).map{TripPath(it,1)}.toList()
    return networks.mapNotNull { route ->
        val f=route.row
        val dest = f.destination
        val a=f.from.pos ?: return@mapNotNull null
        val b=dest.pos ?: return@mapNotNull null
        // The all-time map is a surface network. High arcs belong to the
        // individual flight, where the plane needs to stand clear of labels.
        val rise=when {
            passport -> (f.miles/1800000f).coerceIn(.00025f,.0027f)
            home -> (f.miles/143000f).coerceIn(.003f,.048f)
            else -> (f.miles/49000f).coerceIn(.006f,.095f)
        }
        val count = if(passport) (f.miles/96).coerceIn(14,92) else 84
        val measured=if(passport)null else position?.observedArc(f,count)
        val arc = (measured?.points ?: filed?.points)?.map{it.vector()} ?: List(count+1) { i ->
            val t=i.toDouble()/count
            greatCircle(a,b,t).vector() * (1f + rise*sin(PI*t).toFloat())
        }
        SkyRoute(f,a,b,arc,route.count,measured)
    }
}

private class GlobePaint {
    val airportBadge=AirportBadgePainter()
    val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeJoin=Paint.Join.ROUND
        strokeCap=Paint.Cap.ROUND
        textAlign=Paint.Align.CENTER
    }
    val stars = StarField()
    val path = Path()
    val symbol = planePath
    val italic=Typeface.create("sans-serif-medium",Typeface.ITALIC)
    val font = Typeface.create("sans-serif-medium",Typeface.NORMAL)
    val bold = Typeface.create("sans-serif",Typeface.BOLD)
    val display=Typeface.create(Typeface.SANS_SERIF,610,false)
    val occupied = ArrayList<RectF>()
    val centers = FloatArray(25*2)
}

/** Choose one frame for the projected texture, labels, route curves and aircraft. */
private class GlobeFrame(val w:Float,val h:Float,val d:Float,val basis:Basis,val x:Float,val y:Float,val r:Float) {
    fun px(v:Vector3) = x + v.dot(basis.right)*r
    fun py(v:Vector3) = y - v.dot(basis.up)*r
    fun inView(v:Vector3) = v.dot(basis.forward) > .015f && px(v) in 0f..w && py(v) in 0f..h
}

private fun frame(
    w:Float,h:Float,d:Float,focus:Point, tracks:List<SkyRoute>, passport:Boolean,
    expanded:Boolean, pan:Offset, zoom:Float, rise:Float, uncovered:Int=0, airportMode:Boolean=false, home:Boolean=false,
):GlobeFrame {
    val base = Basis(focus)
    val primary = tracks.firstOrNull()
    val spanX = primary?.points?.maxOf { abs(it.dot(base.right)) } ?: .43f
    val spanY = primary?.points?.maxOf { abs(it.dot(base.up)) } ?: .32f
    val margin=if(!expanded && !passport && primary!=null) min(w*if(home).014f else .046f,20*d) else 0f
    val radius = when {
        home && !expanded && !passport && primary==null -> min(w*.694f,h*.91f)
        passport || primary==null -> if(expanded) min(w*.47f,h*.41f) else if(passport)min(w*.60f,h*.83f) else min(w*.65f,h*.87f)
        else -> min(((w*if(home).330f else .36f)-margin*.68f)/spanX.coerceAtLeast(.01f),
            h*(if(expanded) .29f else .215f)/spanY.coerceAtLeast(.01f))
            .coerceIn(min(w*.385f,h*.47f),w*(if(expanded) 3.2f else 1.42f))
    }
    val r = radius*zoom*rise
    val cy = if(expanded) h*.475f else if (airportMode) min(h*.42f+r,h*.61f+.46f*w) else if(home && primary!=null)min(h*.199f+r,h*.57f+r*.774f) else if (passport) h*.464f+r else if (primary==null) h*(if(home).39f else .232f)+r else
        (h*.125f+r).coerceAtMost(h*.55f + r*.79f)
    val lift = if(expanded) 0.0 else
        Math.toDegrees(asin(((cy-h*(if(passport) .638f else .563f))/r).coerceIn(-.88f,.88f).toDouble()))
    val center = Point((focus.lat - lift + pan.y).coerceIn(-89.95,89.95),wrapped(focus.lon + pan.x))
    val basis=Basis(center)
    if(!expanded && !home && !passport && primary!=null && !airportMode) {
        // The placards and the map switcher also need room. Fit the *projected*
        // endpoints, including the effect of the globe tilt on long north-south legs.
        val minY=min(73*d,h*.235f)
        val maxY=h-min(102*d,h*.34f)
        val minX=min(34*d,w*.112f)
        val maxX=w-min(80*d,w*.235f)
        var left=1f;var right=-1f;var high=-1f;var low=1f
        for(pt in primary.points) {
            val x=pt.dot(basis.right)
            val y=pt.dot(basis.up)
            left=min(left,x);right=max(right,x)
            high=max(high,y);low=min(low,y)
        }
        val radius=min(r,min((maxX-minX)/max(.0001f,right-left),(maxY-minY)/max(.0001f,high-low)))
        val cx=(minX+maxX-(left+right)*radius)/2
        val py=(minY+maxY+(high+low)*radius)/2
        return GlobeFrame(w,h+uncovered,d,basis,cx,py,radius)
    }
    return GlobeFrame(w,h+uncovered,d,basis,w/2-margin,cy,r)
}

private fun GlobeFrame.approach(transition:GateApproach): GlobeFrame {
    val p=transition.globeFraction
    val zoom=(transition.path.radius(w)/r).coerceAtLeast(1f).pow(p)
    val weight=(1f-p)/zoom
    val target=transition.path.focus.vector()
    val normal=(basis.forward*weight+target*(1f-weight)).unit()
    return GlobeFrame(w,h,d,Basis(normal.position()),x+(w*.5f-x)*p,y+(h*.5f-y)*p,r*zoom)
}

private fun GlobeFrame.follow(approach:AirborneApproach):GlobeFrame {
    val p=approach.fraction
    if(p<=0f)return this
    val fraction=AirborneApproach.centering(p)
    val radius=AirborneApproach.globeRadius(p,r,regionalScale(w,h),approach.focus.lat)
    val retain=(1f-fraction)*min(1f,r/radius)
    val plane=approach.focus.vector()
    val forward=(basis.forward*retain+plane*(1f-retain)).unit()
    return GlobeFrame(w,h,d,Basis(forward.position()),x+(w*.5f-x)*fraction,
        y+(regionalPivot(h,d,approach.status)-y)*fraction,radius)
}

@Composable
internal fun RouteMap(
    earth: Earth,
    flights: List<Flight>,
    now: Long,
    modifier: Modifier,
    port: Airport? = null,
    passport: Boolean = false,
    night: Boolean = false,
    interactive: Boolean = false,
    topSpace: Float = 64f,
    bottomSpace: Float = 34f,
    onExpand: (() -> Unit)? = null,
    flat: Boolean = false,
    viewport: Float = 1f,
    previewGestures: Boolean = false,
    uncovered: ()->Int = {0},
    approach: GateApproach?=null,
    flightCamera:AirborneApproach?=null,
    airports:AirportDots?=null,
    homeStyle:Boolean=false,
    reference:Flight?=null,
    section:Section?=null,
    position:PositionDisplay?=null,
    network:PassportNetwork?=null,
    lift:TripLift?=null,
    travellers:TravellerDots?=null,
    portraitRoom:()->Int={0},
    flightFraming:FlightFraming?=null,
    externalView:(()->RouteViewport)?=null,
    externalTerrain:SatelliteMap?=null,
    filed:PlanPreview?=null,
) {
    val settings = prefs
    val tex by nav.repo.textures.collectAsState()
    val layer=if(!passport)activeRadar() else null
    val globe = !flat && port==null && settings.globeEnabled
    val ball = if (globe)
        rememberPlanet(tex,layer,if(section!=null)nav.homePlanets else null)
        else null
    if (!globe || ball?.unavailable==true) {
        FlatMap(earth,flights,now,modifier,port,passport,night,interactive,topSpace,bottomSpace,onExpand,layer,previewGestures,viewport,airports,position,uncovered,homeStyle,travellers,flightFraming,section,externalView,externalTerrain,filed)
        return
    }
    val relief=rememberApproachRelief(if(layer==null)flightCamera else null)
    val style=settings.mapStyle
    val transfer=if(interactive && externalView==null)LocalMapTravel.current else null
    val printFocus=if(interactive && passport)LocalPassportFocus.current else null
    val canDetail=(previewGestures || interactive) && flightCamera==null && approach==null && ball?.shader!=null
    val surface=rememberGlobeDetail(canDetail)
    val onlineTerrain=externalTerrain?:rememberSatelliteMap(canDetail && externalView==null &&
        !passport && airports==null && (section==null || nav.tab==section))
    // The flight uses a single shader through expansion. Let the original
    // detail patch survive even if the user fits the full route and returns.
    val terrain=if(flightFraming!=null && interactive)rememberGlobeDetail(canDetail) else surface
    val homeArc=homeStyle || transfer!=null && flightFraming==null
    val focus=airports?.focus ?: network?.focus ?: remember(flights,passport,reference,homeArc) {
        if(homeArc && flights.isEmpty() && reference==null && !passport)quietGlobe
        else routeFocus(reference?.let{listOf(it)}?:flights,passport)
    }
    val sun=remember(now/MINUTE) { sunlight(now) }
    val heat=network?.heat?:remember(flights,passport){if(passport)PassportHeat(flights) else null}
    val tracks=network?.lines?:remember(flights,passport,position,homeArc,filed) {
        routes(flights,passport,position,heat,home=homeArc,filed=filed)
    }
    val cameraTracks=if(reference==null)tracks else remember(reference,homeStyle){routes(listOf(reference),false,home=homeStyle)}
    val primary=tracks.firstOrNull()?.f?.takeIf{homeStyle && !passport && settings.mapRoutes}
    val names=remember(earth,primary?.from,primary?.destination) {
        if(primary==null)earth.places else {
            val endpoints=listOf(primary.from,primary.destination).distinctBy{it.city}.mapNotNull{port->
                port.pos?.let{MapLabel(port.city.takeIf{name->name.length in 1..18}?:port.code,it.vector(),0,true)}
            }
            endpoints+earth.places.filterNot{place->endpoints.any{it.name.equals(place.name,true) && it.v.dot(place.v)>.998f}}
        }
    }
    val brushes=remember { GlobePaint() }
    val navigation=nav
    val history=if(section!=null)navigation.globeHistory else null
    val saved=when {
        interactive->rememberMapFraming("globe",focus).sphere
        flightFraming!=null && previewGestures->flightFraming.sphere
        homeStyle && section!=null -> nav.homeGlobe
        passport && previewGestures->nav.passportGlobe
        else->remember{SavedGlobe()}
    }
    val camera=remember(saved,focus){saved.at(focus)}
    val motion=remember(camera,focus,section,camera.recenter){GlobeMotion(history?.last,history?.tab,section,
        // A manual Friends pan returns to its route on portrait selection.
        // Keep the labels alive while the same geography slides into place.
        (history?.adjusted==true && (history.tab!=section || section==Section.FRIENDS)) ||
            (section==Section.PASSPORT && navigation.homeStop.value==HomeStop.LOWERED))}
    val tabMap=if(section!=null)LocalTabMap.current else null
    // During the short crossfade the incoming map occupies the preview's
    // exact pose. Reuse its lettering too, then resize it as the camera moves.
    val expanding=if(!passport && transfer?.globe!=null && flightFraming==null && settings.mapRoutes) {
        val home=LocalTabMap.current
        remember(transfer){home?.line?.labels?.takeIf{it.isNotEmpty()}?.toList()}
    }else null
    val lastLine=remember(motion) {
        tabMap?.line?.takeIf { passport && motion.traced<1f || homeStyle && motion.carryNames }
    }
    val ink=network?.ink?:remember(heat,tracks){heat?.let{TransitNetwork(tracks,it)}}
    val overlay=remember(ink,section) {
        if(section==Section.PASSPORT && ink!=null)TransitLayer(ink) else null
    }
    val previous=remember(motion) { if(motion.retreat>0f)tabMap?.network else null }
    val nextLine=remember(tracks,names,primary) {
        if(primary!=null) TransitLine(tracks.first().points) else null
    }
    // Keep the exact original label choices through the return zoom. A
    // smaller interim radius can otherwise flash neighboring cities before
    // the final layout is reached. New routes always select their own labels.
    val backNames=remember(motion,nextLine){
        if(motion.retreat>0f && nextLine!=null)tabMap?.line?.takeIf{
            it.points==nextLine.points && it.labels.isNotEmpty()
        }else null
    }
    LaunchedEffect(motion){motion.play()}
    val reset=rememberMapReset(motion)
    val standardPose=remember(motion){arrayOfNulls<GlobePose>(1)}
    if(previewGestures && flightFraming!=null)flightFraming.BindPreviewFocus { point,area->
        val home=standardPose[0]?:return@BindPreviewFocus
        val start=motion.last[0]?:return@BindPreviewFocus
        val end=point?.let{home.estimateView(it,area)}?:home
        motion.interrupt()
        reset.start(398){t->
            val pose=start.reframe(end,t)
            motion.last[0]=pose
            camera.hold(pose.takeIf{point!=null || t<1f},area)
        }
    }
    val tap by rememberUpdatedState(onExpand)
    val pins by rememberUpdatedState(airports)
    val gestures = if(externalView==null && (interactive || previewGestures))
        Modifier.mapGestures(motion,interactive,
            onTap={if(pins?.tap(it)!=true)tap?.invoke()},
            onDoubleTap=if(interactive){{_,bounds->
                val home=standardPose[0]
                val start=motion.last[0]
                if(start!=null && home!=null){
                    motion.interrupt()
                    camera.refitted=true
                    val levels=abs(log2(start.r/home.r))
                    val duration=318+((levels-1f).coerceIn(0f,4f)*49).roundToInt()
                    val window=mapWindow(bounds.width.toFloat(),bounds.height.toFloat(),viewport,true,uncovered)
                    reset.start(duration) { part->
                        val current=start.reframe(home,part)
                        motion.last[0]=current
                        camera.hold(current.takeIf{part<1f},window)
                    }
                }
            }} else null
        ){center,pan,scale,bounds->
            reset.stop()
            pins?.touchMove()
            val last=motion.last[0] ?:return@mapGestures
            motion.interrupt()
            // Multiple input packets can arrive before the next draw.
            val window=mapWindow(bounds.width.toFloat(),bounds.height.toFloat(),viewport,interactive,uncovered)
            val visible=if(interactive)bounds.height.toFloat() else window.middle*2f
            // A short flight can be fitted at several Earth radii. Its
            // initial fit should not become the outer zoom limit.
            val singleFlight=tracks.size==1 && !homeStyle && !passport && airports==null
            val next=last.transform(center,pan,scale,motion.reference,visible,window.height,
                wholeEarth=singleFlight)
            motion.last[0]=next
            camera.hold(next,window)
        }
    else if(onExpand!=null) Modifier.pointerInput(onExpand) {detectTapGestures{onExpand()}}
    else Modifier
    val desc = when {
        airports!=null -> "Airport status map"
        passport -> "Globe with ${tracks.size} routes"
        tracks.isEmpty() -> "World map"
        else -> "Route from ${tracks[0].f.from.code} to ${tracks[0].f.destination.code}"
    }
    // Keep the globe in one hardware layer under the home sheet. Its camera is
    // fixed during vertical pulls, so only panning, time and data invalidate the scene.
    // Paint labels for the whole exposed area up front to prevent them popping in.
    val detailedRoute=previewGestures && section==null && airports==null && !homeStyle && !passport && tracks.isNotEmpty()
    val fixedPreview = previewGestures && section!=null && (homeStyle || passport) || detailedRoute && approach==null && flightCamera==null && externalView==null
    val scene = if (fixedPreview) modifier.graphicsLayer {
        compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen
    } else modifier
    val metric=LocalDensity.current
    val bar=WindowInsets.statusBars.getTop(metric)
    val navBar=WindowInsets.navigationBars.getBottom(metric)
    val sides=mapSides()
    val sample=settings.sample || !state.connected
    val info=!state.online || position?.active!=null || layer!=null
    val margins=if(travellers!=null) {
        val visible:(Float,Float,Float)->FlatViewport={width,height,d->
            FlatViewport(width/d,height/d,bar/d,home=homeStyle,full=interactive,
                position=position!=null,sample=sample,font=metric.fontScale,topInfo=info,navbar=navBar/d,sides=sides)
        }
        visible
    }else null
    Canvas(scene.clipToBounds().then(gestures).travellerTaps(travellers).semantics {
        contentDescription = desc
        if(travellers!=null)customActions=travellers.actions
    }) {
        val c=drawContext.canvas.nativeCanvas
        val coverage = if (fixedPreview) (size.height*(.78f - viewport)).roundToInt().coerceAtLeast(0) else uncovered()
        val standard=frame(size.width,size.height*viewport,density,focus,cameraTracks,passport,interactive,
            Offset.Zero,airports?.factor?:1f,1f,coverage,airports!=null,homeStyle)
        val goal=GlobePose(standard.w,standard.basis.center,standard.x,standard.y,standard.r)
        standardPose[0]=goal
        fun window()=mapWindow(size.width,size.height,viewport,interactive,uncovered)
        val arrival=camera.arrival
        val aimed=when {
            !camera.refitted && arrival!=null->if(arrival.first.sameSize(size.width,size.height))arrival.second
                else arrival.first.place(arrival.second,window())
            camera.refitted->goal
            transfer!=null->transfer.globeTarget(goal,size.height)
            printFocus!=null->printFocus.globe(goal)
            else->goal
        }
        if(interactive && !camera.refitted && arrival==null && aimed!==goal)
            camera.arrival=window() to aimed
        val target=motion.evaluate(aimed,camera.view(size.width,size.height){window()})
        if(aimed!==goal)motion.reference=goal.r.coerceIn(aimed.r/6f,aimed.r*1.7f)
        val origin=lift?.origin
        val aircraft=externalView?.invoke()
        val pose=aircraft?.pose?:when {
            transfer?.globe!=null -> {
                if(transfer.at>=1f)transfer.timing.record(transfer.globe.r,target.r)
                transfer.globe.reframe(target,transfer.at)
            }
            origin!=null && camera.manual==null -> origin.mix(target,lift.travel.value)
            else -> target
        }
        motion.last[0]=pose
        val adjusting=aircraft!=null || camera.manual!=null || !camera.refitted && (transfer?.adjusted==true || printFocus!=null)
        if(terrain!=null){
            // A moving list is independent of the cached map layer. Sample
            // its position only while the camera itself needs a frame.
            val extra=if(adjusting && fixedPreview)
                androidx.compose.runtime.snapshots.Snapshot.withoutReadObservation{uncovered()} else 0
            terrain.target(pose.takeIf{adjusting},aircraft?.height?:min(standard.h,size.height*viewport+extra),size.height)
        }
        // After fitting the full map, the original patch still belongs to
        // the mounted preview. Reuse it through the return zoom.
        val shownDetail=if(transfer?.detail!=null && terrain?.image==null && transfer.at<1f)
            transfer.detail else terrain
        val moved=camera.manual!=null && !pose.framedLike(goal)
        if(previewGestures)flightFraming?.view?.record(pose,moved,terrain)
        if(history!=null && navigation.tab==section && navigation.page==Page.Home) {
            history.record(pose,moved,terrain)
            history.tab=section
            if(!passport)tabMap?.line=nextLine
            overlay?.drawn=motion.traced
            tabMap?.network=overlay?.takeIf{settings.mapRoutes}
        }
        val base=GlobeFrame(standard.w,aircraft?.height?:standard.h,density,
            if(pose.center==standard.basis.center) standard.basis else Basis(pose.center),pose.x,pose.y,pose.r)
        val f=when {
            flightCamera!=null -> base.follow(flightCamera)
            approach!=null -> base.approach(approach)
            else -> base
        }
        c.save()
        c.clipRect(0f,0f,f.w,size.height)
        val exposed=aircraft?.height?:if(previewGestures && adjusting)
            min(size.height,size.height*viewport+uncovered()) else f.h
        if(externalView==null)onlineTerrain?.aim(pose.takeIf{adjusting},exposed)
        val satelliteAlpha=onlineTerrain?.opacity(pose,exposed)?:0f
        brushes.stars.draw(c,f.w,size.height,f.d,brushes.p)
        if(Build.VERSION.SDK_INT>=33 && ball?.shader!=null && c.isHardwareAccelerated)
            ball.shader.render(c,f.x,f.y,f.r,f.basis,sun,style,
                if(fixedPreview && history!=null && navigation.tab==section && navigation.page==Page.Home)
                    history.quality.scale(motion.animating,System.nanoTime()) else 1,size.width,size.height,
                // A newly inserted route layer already owns its cached image.
                // Nesting a second compositing RenderNode here can capture the
                // empty first frame until the camera changes again.
                fixedPreview && history!=null && !motion.animating && camera.manual==null,shownDetail,
                onlineTerrain?.image,satelliteAlpha)
        else {
            brushes.p.color=0xff112946.toInt()
            c.drawCircle(f.x,f.y,f.r,brushes.p)
        }
        if(relief!=null && flightCamera!=null)
            relief.draw(c,f.x,f.y,f.r,f.basis,sun,style,flightCamera.fraction)
        brushes.occupied.clear()
        // The expanded route label and source badge sit above the system
        // bar. Reserve the whole strip before placing stations or city names.
        if(interactive && topSpace>40f && aircraft==null) {
            val bottom=navBar+density*((if(position==null)70f else 117f)+
                35f*(metric.fontScale.coerceIn(1f,1.6f)-1f))
            brushes.occupied.add(RectF(0f,f.h-bottom,f.w,f.h))
        }
        if(satelliteAlpha>.1f) {
            val baseline=exposed-(if(interactive)169f else 78f)*density
            brushes.occupied.add(RectF(0f,baseline-13*density,137*density,baseline+4*density))
        }
        // In a flight, the station tags are already on the preview.
        val cityFraction=if(expanding!=null)cityProgress(transfer?.at?:1f) else 1f
        val stationOpacity=when {
            expanding!=null -> expandedOnlyCity(cityFraction)
            flightFraming!=null -> 1f
            else -> transfer?.stationOpacity?:1f
        }
        val traced=motion.traced
        if(settings.mapRoutes || aircraft!=null) {
            if(traced<1f && lastLine!=null) paintDeparture(c,f,brushes,lastLine,1f-traced)
            if(previous!=null && motion.retreat>0f) {
                paintNetwork(c,f,brushes,previous.ink,previous.drawn*motion.retreat)
                brushes.occupied.clear()
            }
            if(ink!=null) {
                if(traced>0f)paintNetwork(c,f,brushes,ink,traced)
            } else {
                if(interactive && topSpace>40f && !passport) {
                    // Place the station tabs against the same controls that
                    // block city labels, including a tall camera cutout.
                    sides.control(false,f.w/density,68f,bar/density+64f){l,t,r,b->
                        brushes.occupied.add(RectF(l*density,t*density,r*density,b*density))
                    }
                    sides.control(true,f.w/density,68f,bar/density+168f){l,t,r,b->
                        brushes.occupied.add(RectF(l*density,t*density,r*density,b*density))
                    }
                    if(info)brushes.occupied.add(RectF(f.w*.5f-109*density,0f,f.w*.5f+109*density,bar+55*density))
                }
                paintRoutes(c,f,brushes,tracks,now,homeStyle,interactive,settings.mapLabels,
                    aircraft?.height?:if(detailedRoute)size.height*viewport else f.h,stationOpacity,settings.mapRoutes)
            }
        }
        if(travellers!=null && margins!=null) {
            // Locate the source badge at the actual sheet stop. During a
            // pan the resting badge would force a portrait to jump sideways
            // even though the badge is now much farther down the screen.
            val exposed=if(homeStyle)size.height*viewport-25*density+portraitRoom() else size.height
            if(motion.portraits==0f)travellers.clear()
            else {
                val bounds=margins(f.w,exposed,density)
                travellers.plan(bounds,density,brushes.occupied){_,v->
                    if(f.inView(v))Offset(f.px(v),f.py(v)) else null
                }
                travellers.reserve(brushes.occupied)
            }
        }
        if(settings.mapLabels) {
            if(previewGestures && !homeStyle && !passport && airports==null) {
                // Reserve both resting positions of the airport selector. The
                // geography underneath the moving card can stay in one layer.
                val low=aircraft?.height?:if(detailedRoute)size.height*viewport else f.h
                brushes.occupied.add(RectF(0f,low-36*density,f.w,low))
                brushes.occupied.add(RectF(f.w-213*density,low-93*density,f.w,low))
                if(position!=null)brushes.occupied.add(RectF(0f,low-90*density,158*density,low))
                if(f.h>low)brushes.occupied.add(RectF(f.w-213*density,size.height*.665f-77*density,f.w,size.height*.665f))
            }
            val resting = if(fixedPreview) size.height*viewport-(if(passport)21f else 25f)*density else null
            val opacity=motion.labelOpacity
            val resume=backNames?.takeIf{motion.incoming<1f && settings.mapRoutes}
            val hold=resume?:lastLine?.takeIf{it.labels.isNotEmpty() && settings.mapRoutes &&
                opacity!=null && opacity>0f}
            nextLine?.labels?.clear()
            val titles=when {
                !settings.mapRoutes || resting==null -> null
                overlay!=null && motion.atlas>.05f -> overlay.plan(goal,density,resting,standard.h-24*density)
                previous!=null && motion.atlas>0f -> previous.titles
                else -> null
            }
            paintNames(c,f,brushes,passport,interactive,homeStyle,names,airports!=null,resting,position!=null,
                nextLine,hold,if(resume!=null)motion.incoming else opacity?:0f,
                detailedRoute,motion.incoming,motion.geographic,motion.atlas,titles,
                bar.toFloat(),if(sample && section!=null)116f+62f*(metric.fontScale.coerceIn(1f,1.6f)-1f) else 0f,info,
                section==Section.TRIPS && tracks.isEmpty(),shownDetail,
                expanding,cityFraction,sides,globeZoom(f.r,size.width,size.height))
        }
        if(externalView==null && satelliteAlpha>.1f)onlineTerrain?.credit(c,density,exposed,interactive)
        travellers?.paint(c,motion.portraits)
        airports?.globe(c,f.d,f.basis,f.x,f.y,f.r,f.w,f.h)
        c.restore()
    }
}

private fun paintDeparture(c:android.graphics.Canvas,g:GlobeFrame,b:GlobePaint,line:TransitLine,alpha:Float) {
    val path=b.path
    path.rewind()
    var pen=false
    for ((index,v) in line.points.withIndex()) {
        if (v.dot(g.basis.forward)<0f) { pen=false;continue }
        val x=g.px(v)
        val y=g.py(v)
        if (!pen) path.moveTo(x,y) else path.lineTo(x,y)
        if(index%3==0 && x in 0f..g.w && y in 0f..g.h)
            b.occupied.add(RectF(x-4*g.d,y-3*g.d,x+4*g.d,y+3*g.d))
        pen=true
    }
    val p=b.p
    p.style=Paint.Style.STROKE
    p.strokeWidth=3.9f*g.d
    p.color=Color.argb((alpha*255f).roundToInt(),133,186,255)
    c.drawPath(path,p)
    p.style=Paint.Style.FILL
    for (v in listOf(line.points.first(),line.points.last())) if (g.inView(v)) {
        p.color=Color.argb((alpha*255f).roundToInt(),251,253,255)
        c.drawCircle(g.px(v),g.py(v),3.52f*g.d,p)
        p.color=Color.argb((alpha*255f).roundToInt(),85,168,236)
        c.drawCircle(g.px(v),g.py(v),2.5f*g.d,p)
    }
}

/** Passport routes arrive in order of visit count. Batch each width into a
 * single stroke without joining unrelated trips or crossing the horizon. */
private fun paintNetwork(
    c:android.graphics.Canvas, g:GlobeFrame, b:GlobePaint, ink:TransitNetwork, traced:Float,
) {
    val p=b.p
    val dp=g.d
    val path=b.path
    path.rewind()
    p.style=Paint.Style.STROKE
    fun finish(tier:TravelTier) {
        if (path.isEmpty) return
        if (tier != TravelTier.Once) {
            p.color=0x1728509f
            p.strokeWidth=dp*(tier.width+1.8f)
            c.drawPath(path,p)
        }
        p.color=if(tier==TravelTier.Frequent) Color.argb(tier.alpha,231,244,255)
            else Color.argb(tier.alpha,196,219,250)
        p.strokeWidth=dp*tier.width
        c.drawPath(path,p)
        path.rewind()
    }
    var tier=TravelTier.Once
    for(line in ink.strokes) {
        val next=line.tier
        if (tier!=next) {
            finish(tier)
            tier=next
        }
        val fraction = if(traced==1f)1f else (traced*1.2f-(2-tier.ordinal)*.1f).coerceIn(0f,1f)
        val last = fraction * line.points.lastIndex
        var pen=false
        for ((i,v) in line.points.withIndex()) {
            if (i>last) {
                val part=last-(i-1)
                if(pen && part>0f && v.dot(g.basis.forward)>=0f) {
                    val tip=line.points[i-1]*(1f-part)+v*part
                    path.lineTo(g.px(tip),g.py(tip))
                }
                break
            }
            if(v.dot(g.basis.forward)<0f) { pen=false; continue }
            if(!pen) path.moveTo(g.px(v),g.py(v)) else path.lineTo(g.px(v),g.py(v))
            pen=true
        }
    }
    finish(tier)
    p.style=Paint.Style.FILL
    for(port in ink.airports) {
        val v=port.normal
        if(!g.inView(v))continue
        val x=g.px(v);val y=g.py(v)
        val radius=port.tier.dot*dp*min(1f,traced*1.4f)
        p.color=0x9f112b4c.toInt();c.drawCircle(x,y,radius+1.1f*dp,p)
        p.color=0xffecf6ff.toInt();c.drawCircle(x,y,radius,p)
        p.color=if(port.tier==TravelTier.Frequent)0xffe1f6ff.toInt() else 0xffa2ccfc.toInt()
        c.drawCircle(x,y,radius*.74f,p)
        b.occupied.add(RectF(x-radius-dp,y-radius-dp,x+radius+dp,y+radius+dp))
    }
}

private fun paintRoutes(c:android.graphics.Canvas,g:GlobeFrame,b:GlobePaint,tracks:List<SkyRoute>,now:Long,
                        home:Boolean,full:Boolean,detailed:Boolean,visibleHeight:Float,stationOpacity:Float,paths:Boolean) {
    val p=b.p
    val dp=g.d
    p.style=Paint.Style.STROKE
    val nodes=linkedMapOf<String,Vector3>()
    val seen = b.occupied
    for ((k,line) in tracks.withIndex()) {
        val main=k==0
        val active=main && line.f.showAircraft(now,line.measured)
        if(paths) {
            val end = line.f.divertedTo ?: line.f.to
            val a=line.points.first()
            val z=line.points.last()
            nodes[line.f.from.code]=a
            nodes[end.code]=z
            val path=b.path
            var pen=false
            path.rewind()
            for ((step,v) in line.points.withIndex()) {
                if(v.dot(g.basis.forward)<0f) { pen=false; continue }
                val x=g.px(v)
                val y=g.py(v)
                if(!pen) path.moveTo(x,y) else path.lineTo(x,y)
                if(main && step%3==0 && x in 0f..g.w && y in 0f..g.h)
                    seen.add(RectF(x-4*dp,y-3*dp,x+4*dp,y+3*dp))
                pen=true
            }
            p.color = if(main && home)0x870a459c.toInt() else if(main)0x480740a8 else 0x202780ff
            p.strokeWidth=dp*(if(main && home)6.25f else if(main)5.8f else 2.7f)
            c.drawPath(path,p)
            p.strokeWidth=dp*(if (main && home) 4.45f else if(main) 2.15f else 1.48f)
            p.color=when {
                main && home->0xff81baff.toInt()
                main -> 0xff489aff.toInt()
                else -> 0x91a7d3ff.toInt()
            }
            if(active || line.measured!=null) p.pathEffect=DashPathEffect(floatArrayOf(4f*dp,4f*dp),0f)
            c.drawPath(path,p)
            p.pathEffect=null
            if(line.measured!=null) {
                path.rewind()
                var first=true
                for (i in line.measured.first..line.measured.last) {
                    val pt=line.points[i]
                    if (pt.dot(g.basis.forward)<=0){first=true;continue}
                    if(first || i in line.measured.breaks) path.moveTo(g.px(pt),g.py(pt))
                    else path.lineTo(g.px(pt),g.py(pt))
                    first=false
                }
                p.color=0xff45bbff.toInt()
                c.drawPath(path,p)
            }
        }
        if (active) {
            val sample=line.measured?.index?: (line.f.progress(now)*line.points.lastIndex)
            val index=sample.toInt().coerceIn(0,line.points.lastIndex-1)
            val delta=sample-index
            val v=line.points[index]*(1f-delta)+line.points[index+1]*delta
            val heading=line.measured?.ahead?.vector()
            val before=if(heading!=null)v else line.points[index]
            val after=heading?:line.points[index+1]
            if (g.inView(v)) {
                val x = g.px(v)
                val y = g.py(v)
                c.save()
                c.translate(x,y)
                c.rotate(90+Math.toDegrees(atan2((g.py(after)-g.py(before)).toDouble(),
                    (g.px(after)-g.px(before)).toDouble())).toFloat())
                c.scale(dp*.82f,dp*.82f)
                p.color=0xff172843.toInt()
                p.strokeWidth=2.6f
                c.drawPath(b.symbol,p)
                p.style=Paint.Style.FILL
                p.color=Color.WHITE
                c.drawPath(b.symbol,p)
                c.restore()
                p.style=Paint.Style.STROKE
                seen.add(RectF(x-15*dp,y-15*dp,x+15*dp,y+15*dp))
            }
        }
    }
    p.style=Paint.Style.FILL
    val major = tracks.firstOrNull()
    for ((code,v) in nodes) {
        if (!g.inView(v)) continue
        val x=g.px(v)
        val y=g.py(v)
        val focus=code==major?.f?.from?.code || code==major?.f?.destination?.code
        p.color=0x462378ff
        c.drawCircle(x,y,(if(focus && !home) 8f else 5f)*dp,p)
        p.color=0xfffbfdff.toInt()
        c.drawCircle(x,y,(if(focus && !home) 4.85f else 3.52f)*dp,p)
        p.color=if(focus && home)0xff55a8ec.toInt()
            else if(focus) 0xff087fff.toInt() else 0xff9dc9fb.toInt()
        c.drawCircle(x,y,(if(focus && !home) 3.38f else if(home)2.5f else 2.1f)*dp,p)
        // Reserve the badge even before its first visible frame so a
        // neighboring name does not briefly occupy the same rectangle.
        if(focus && !home) {
            val port=major?.f?.let{if(it.from.code==code)it.from else it.destination}
            if(port!=null && b.airportBadge.draw(c,port,x,y,g.d,g.w,visibleHeight,seen,full,detailed,opacity=stationOpacity))continue
            p.typeface=b.bold
            p.textSize=12f*dp
            p.color=Color.WHITE
            p.alpha=(stationOpacity*255f).roundToInt()
            val half=p.measureText(code)*.5f+3*dp
            if(2*half>=g.w)continue
            val cx=x.coerceIn(half,g.w-half)
            for(side in 0..1) {
                val above=(y>visibleHeight-117*dp)==(side==0)
                val base=if(above)y-10*dp else y+21*dp
                val box=RectF(cx-half,base-13*dp,cx+half,base+4*dp)
                if(box.top<35*dp || box.bottom>visibleHeight-(if(full)68 else 32)*dp ||
                    seen.any{RectF.intersects(it,box)})continue
                p.setShadowLayer(3f*dp,0f,dp,Color.BLACK)
                c.drawText(code,cx,base,p)
                p.clearShadowLayer()
                seen.add(box)
                break
            }
            seen.add(RectF(x-6*dp,y-6*dp,x+6*dp,y+6*dp))
        } else seen.add(RectF(x-4*dp,y-4*dp,x+4*dp,y+4*dp))
    }
}

private fun paintNames(c:android.graphics.Canvas,g:GlobeFrame,b:GlobePaint,passport:Boolean,
                       full:Boolean,home:Boolean,places:List<MapLabel>,airports:Boolean,resting:Float?,positionMark:Boolean,
                       capture:TransitLine?,previous:TransitLine?,opacity:Float,detailed:Boolean,
                       arriving:Float,geographic:Float,atlas:Float,titles:GlobeTitles?,
                       bar:Float,badge:Float,info:Boolean,emptyDay:Boolean,terrain:GlobeDetailState?,
                       preview:List<LabelPosition>?,progress:Float,sides:MapSides,ratio:Float) {
    val p=b.p
    val dp=g.d
    val labels=b.occupied
    val hero=!full && (home || passport)
    val bottom=g.h-(if(full)64 else if(home || passport)24 else 14)*dp
    val networkStyle=hero && (passport || atlas>.41f)
    val keepRoute=if(networkStyle)labels.size else 0
    if(resting!=null) {
        // The whole globe stays still under the moving sheet. Choose labels
        // which read cleanly where the sheet normally stops.
        labels.add(RectF(0f,resting-3*dp,g.w,resting+5*dp))
        if(positionMark) labels.add(RectF(0f,resting-47*dp,151*dp,resting-6*dp))
    }
    fun overlaps(zone:RectF):Boolean {
        for(i in keepRoute until labels.size)if(RectF.intersects(labels[i],zone))return true
        return false
    }
    if(sides.left>0f)labels.add(RectF(0f,0f,sides.left*dp,g.h))
    if(sides.right>0f)labels.add(RectF(g.w-sides.right*dp,0f,g.w,g.h))
    fun control(end:Boolean,width:Float,extent:Float) {
        sides.control(end,g.w/dp,width,bar/dp+extent){l,t,r,h->
            labels.add(RectF(l*dp,t*dp,r*dp,h*dp))
        }
    }
    if(badge>0f)control(false,badge,54f)
    if(full)control(false,68f,64f)
    when{
        full && passport->Unit
        full->control(true,68f,168f)
        home && !passport && sides.across->control(true,sides.groupWidth,sides.groupHeight)
        !passport || hero->control(true,58f,if(passport)56f else 153f)
    }
    if((!full && positionMark || info) && !passport)labels.add(RectF(g.w*.5f-109*dp,0f,g.w*.5f+109*dp,bar+55*dp))
    fun caption(row:CityDot,water:Boolean,alpha:Float) {
        val v=row.v
        val quiet=emptyDay && ratio<.93f
        if(v.dot(g.basis.forward)<(if(quiet).105f else .155f) || !quiet && !g.inView(v))return
        val projected=g.px(v)
        if(quiet && (projected !in -.09f*g.w..1.09f*g.w || g.py(v) !in 0f..g.h))return
        val lift=if(!hero || water)0f else (2f+(titleLift(ratio)-2f)*atlas)*dp
        p.textSize=dp*(if(hero) (if(water)18.3f-atlas*.87f else 24.75f) else if(water)12f else if(detailed)19.5f else 14.2f)
        p.letterSpacing=if(water).057f else .165f
        p.typeface=if(water)b.italic else b.bold
        val span=row.lines.maxOf{p.measureText(it)}/2
        val margin=span+(if(water && hero)6f+6f*atlas else 6f)*dp
        if(2*margin>g.w)return
        val x=projected.coerceIn(margin,g.w-margin)
        if(!quiet && abs(x-projected)>(if(networkStyle)38f else 19f)*dp)return
        val h=row.lines.size*p.textSize*1.15f
        val center=g.py(v)-lift+(titles?.shift(v,span,h,water,projected,g.py(v))?:0f)*atlas
        val y=if(quiet && resting!=null && center<resting+h*.6f)
            min(center,resting-h*.5f-10f*dp) else center
        val zone=RectF(x-span-2*dp,y-h/2-2*dp,x+span+2*dp,y+h/2+2*dp)
        if(zone.top<32*dp || zone.bottom>bottom || overlaps(zone) ||
            water && (0 until keepRoute).any{RectF.intersects(labels[it],zone)})return
        labels.add(zone)
        for((j,text) in row.lines.withIndex()){
            val base=y-h/2+p.textSize*(.92f+1.15f*j)
            p.style=Paint.Style.STROKE
            p.strokeWidth=(if(water)2.1f else 3.6f)*dp
            p.color=if(water)0x92072230.toInt() else 0xca110c19.toInt()
            if(alpha!=1f)p.alpha=(alpha*p.alpha).roundToInt()
            c.drawText(text,x,base,p)
            p.style=Paint.Style.FILL
            p.color=if(water)0xe09ce7ff.toInt() else 0xfff0e5e6.toInt()
            if(alpha!=1f)p.alpha=(alpha*p.alpha).roundToInt()
            c.drawText(text,x,base,p)
        }
    }
    val landAlpha=geographic*mapFade((1.58f-ratio)/.18f)
    if(landAlpha>0f)for(continent in continents)caption(continent,false,landAlpha)
    val oceanLimit=if(home || hero && atlas<.5f).99f else 1.35f
    val oceanAlpha=geographic*mapFade((oceanLimit-ratio)/.14f)
    // At world scale only one ocean fits beside the continent title.
    // A second caption hugs the opposite edge and crowds the controls.
    val oneOcean=emptyDay && ratio<.93f
    val reserved=labels.size
    if(oceanAlpha>0f && !airports)for(sea in oceans) {
        if(!sea.name.endsWith("Ocean") && ((networkStyle || emptyDay) && ratio<.9f || hero && atlas>0f && atlas<1f))continue
        caption(sea,true,oceanAlpha)
        if(oneOcean && labels.size>reserved)break
    }
    p.letterSpacing=0f
    p.typeface=if(hero)b.display else b.font
    val close=mapFade((ratio-3f)/3.2f)
    val large=(g.w/dp*.051f).coerceIn(17.8f,21.4f)
    p.textSize=dp*(if(hero)large+(15.6f-large)*close
        else if(detailed)14.45f else if(full)12.5f else 11.6f)
    val minimum=when { airports->1.16f;passport || emptyDay->.81f;else->.57f }
    val border=if(hero)2.45f else 1.4f
    val half=p.textSize*.66f
    val zone=RectF()
    // The visit dots change the collision layout considerably. Keep the prior
    // city's label on its original side until zoom makes it fade from view.
    if(previous!=null) {
        for (tag in previous.labels) {
            val city=tag.label
            if(!g.inView(city.v))continue
            val x=g.px(city.v)
            val y=g.py(city.v)
            paintCity(c,p,city,x,y,x+tag.dx,y+tag.dy,dp,border,opacity*tag.visibility)
        }
        labels.clear()
        return
    }
    val leaving=preview.takeIf{progress<1f}
    var kept=0
    val normalSize=p.textSize
    val homeSize=dp*(large+(15.6f-large)*close)
    // The same city can switch sides to clear a control or a station badge.
    // Draw every name just once. Other labels enter as their space opens.
    fun lettering(city:MapLabel,x:Float,y:Float,cx:Float,cy:Float,visibility:Float){
        if(leaving==null){
            paintCity(c,p,city,x,y,cx,cy,dp,border,visibility)
            return
        }
        val i=leaving.indexOfFirst{it.label===city ||
            (it.label.name==city.name && it.label.v.dot(city.v)>.998f)}
        if(i<0 || kept and (1 shl i)!=0){
            val next=expandedOnlyCity(progress)
            if(next>0f)paintCity(c,p,city,x,y,cx,cy,dp,border,visibility*next)
            return
        }
        kept=kept or (1 shl i)
        val old=leaving[i]
        val a=1f-progress
        val ox=g.px(old.label.v)
        val oy=g.py(old.label.v)
        p.textSize=a*homeSize+progress*normalSize
        if(progress<.56f)p.typeface=b.display
        paintCity(c,p,city,a*ox+progress*x,a*oy+progress*y,a*(ox+old.dx)+progress*cx,
            a*(oy+old.dy)+progress*cy,dp,border+a*(2.45f-border),a*old.visibility+progress*visibility)
        p.textSize=normalSize
        p.typeface=b.font
    }
    var count=0
    val local=if(ratio>4.8f)terrain?.image?.towns.orEmpty() else emptyList()
    val localAlpha=if(local.isEmpty())0f else terrain?.opacity(ratio)?:0f
    if(arriving>0f && ratio>minimum)for(index in 0 until places.size+local.size){
        if(count>=if(hero)(if(g.h>g.w*1.1f)11 else 8) else 25)break
        val city=if(index<places.size)places[index] else local[index-places.size]
        var visibility=placeVisibility(ratio,minimum,city.population,city.endpoint)
        if(index>=places.size){
            if(places.firstOrNull()?.let{it.endpoint && it.name.equals(city.name,true)}==true ||
                places.getOrNull(1)?.let{it.endpoint && it.name.equals(city.name,true)}==true)continue
            val start=when {
                city.population>=200_000 -> 4.8f
                city.population>=60_000 -> 7f
                city.population>=32_000 -> 9.5f
                else -> 12f
            }
            visibility*=localAlpha*mapFade((ratio-start)/(.15f*start))
        }
        if(visibility<=0f)continue
        val v=city.v
        val depth=v.dot(g.basis.forward)
        if(depth<.24f || !g.inView(v))continue
        if(!city.endpoint && hero && city.population<3_200_000)
            visibility*=max(mapFade((ratio-1.37f)/.13f),mapFade((depth-.78f)/.047f))
        if(visibility<=0f)continue
        val x=g.px(v)
        val y=g.py(v)
        if(y<40*dp || y>bottom)continue
        val span=p.measureText(city.name)*.5f
        if(!city.endpoint){
            if((home || ratio>1.5f) && labels.any{it.contains(x,y)})continue
            // Place the metro area first. A suburb can have room for its
            // spelling while its dot practically touches the primary city.
            val separation=dp*((if(hero)34f else 27f)+if(index>=places.size)13f else 0f)
            var closest=Float.POSITIVE_INFINITY
            for(i in 0 until count){
                val dx=x-b.centers[2*i]
                val dy=y-b.centers[2*i+1]
                closest=min(closest,dx*dx+dy*dy)
            }
            if(closest<=separation*separation)continue
            if(closest<1.56f*separation*separation)
                visibility*=mapFade((sqrt(closest)/separation-1f)*4f)
        }
        val side=when {
            x<2*span+9*dp -> 1
            x>g.w-2*span-9*dp -> -1
            !home && x in g.w*.52f..g.w*.65f -> -1
            else -> 1
        }
        var found=false
        var cx=0f
        var cy=0f
        for(i in 0..3) {
            val offset=span+(if(city.endpoint)7.0f else 5.9f)*dp
            cx=when(i){0->x+side*offset;1->x-side*offset;else->if(city.endpoint && 2*span<g.w-12*dp)x.coerceIn(span+6*dp,g.w-span-6*dp) else x}
            cy=when(i){0,1->y+1.7f*dp;2->y+half+5.1f*dp;else->y-half-5.1f*dp}
            zone.set(cx-span-1.8f*dp,cy-half,cx+span+1.8f*dp,cy+half)
            if(zone.top<35*dp || zone.bottom>bottom || overlaps(zone))continue
            // On a close Passport view, a dot can occupy the spot a label
            // used on My Flights. Try the other side before omitting it.
            if(passport && (0 until keepRoute).any{RectF.intersects(labels[it],zone)})continue
            if(zone.left<2*dp || zone.right>g.w-2*dp)continue
            found=true
            break
        }
        if(!found)continue
        labels.add(RectF(zone).apply{if(hero)inset(-5.2f*dp,-.65f*dp)})
        b.centers[2*count]=x
        b.centers[2*count+1]=y
        count++
        capture?.labels?.add(LabelPosition(city,cx-x,cy-y,visibility))
        lettering(city,x,y,cx,cy,arriving*visibility)
    }
    if(leaving!=null && previewOnlyCity(progress)>0f){
        p.textSize=homeSize
        p.typeface=b.display
        for(i in leaving.indices)if(kept and (1 shl i)==0){
            val old=leaving[i]
            if(!g.inView(old.label.v))continue
            val x=g.px(old.label.v)
            val y=g.py(old.label.v)
            paintCity(c,p,old.label,x,y,x+old.dx,y+old.dy,dp,2.45f,previewOnlyCity(progress)*old.visibility)
        }
    }
    p.style=Paint.Style.FILL
    p.letterSpacing=0f
    labels.clear()
}

private fun paintCity(
    c:android.graphics.Canvas,p:Paint,city:MapLabel,x:Float,y:Float,cx:Float,cy:Float,
    dp:Float,border:Float,opacity:Float,
) {
    val alpha=(opacity*255f).roundToInt()
    p.style=Paint.Style.FILL
    if(!city.endpoint){
        p.color=0xff172030.toInt()
        p.alpha=alpha
        c.drawCircle(x,y,2.85f*dp,p)
        p.style=Paint.Style.STROKE
        p.strokeWidth=1.08f*dp
        p.color=0xfffbfcff.toInt()
        p.alpha=alpha
        c.drawCircle(x,y,2.09f*dp,p)
    }
    p.style=Paint.Style.STROKE
    p.strokeWidth=border*dp
    p.color=0xf40b111e.toInt()
    p.alpha=(opacity*244f).roundToInt()
    val base=cy+.34f*p.textSize
    c.drawText(city.name,cx,base,p)
    p.style=Paint.Style.FILL
    p.color=0xffeff4ff.toInt()
    p.alpha=alpha
    c.drawText(city.name,cx,base,p)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MapOptions(close: () -> Unit) {
    val n=nav
    val config=prefs
    AppBottomSheet(onDismissRequest=close,containerColor=canvas,
        sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal=18.dp).navigationBarsPadding().padding(bottom=12.dp)) {
            Text("Map layers",fontSize=26.sp,fontWeight=androidx.compose.ui.text.font.FontWeight.Bold)
            Spacer(Modifier.height(14.dp))
            SheetCard {
                val modes=if(Build.VERSION.SDK_INT>=33) listOf("Globe","Day","Night","Flat") else listOf("Flat")
                Column(Modifier.selectableGroup()) {
                    modes.forEachIndexed { i,mode ->
                        val symbol=when(mode) {
                            "Globe" -> Icons.Rounded.Public
                            "Day" -> Icons.Rounded.WbSunny
                            "Night" -> Icons.Rounded.DarkMode
                            else -> Icons.Rounded.Map
                        }
                        if (i>0) Rule(54)
                        val selected=mode==config.mapStyle || modes.size==1
                        Row(Modifier.fillMaxWidth().selectable(selected,role=Role.RadioButton) {
                            n.prefs { it.selectMapStyle(mode) }
                            close()
                        },verticalAlignment=Alignment.CenterVertically) {
                            Box(Modifier.weight(1f)) {
                                Line(symbol,mode,if(mode=="Globe") "Daylight and city lights in real time" else null)
                            }
                            if(selected) Icon(Icons.Rounded.Check,null,Modifier.padding(end=17.dp).size(21.dp),tint=tint)
                        }
                    }
                }
            }
            if(!config.sample) {
                OnlineMapSetting()
                SettingSwitch("US airport aerial photos",config.airfieldImagery) { on ->
                    n.prefs {it.copy(airfieldImagery=on)}
                }
            }
            if(!config.sample && state.connected) {
                SettingSwitch("Nearby air traffic",config.publicTraffic){ on -> n.prefs {it.copy(publicTraffic=on)} }
                Label(trafficDisclosure,Modifier.padding(start=10.dp,end=12.dp,bottom=8.dp))
            }
            SettingSwitch("Place names",config.mapLabels) { on -> n.prefs {it.copy(mapLabels=on)} }
            SettingSwitch("Flight paths",config.mapRoutes) { on -> n.prefs {it.copy(mapRoutes=on)} }
            SettingSwitch("Reverse one-handed zoom",!config.dragUpToZoomIn) { on ->
                n.prefs { it.copy(dragUpToZoomIn=!on) }
            }
            val toward=if(config.dragUpToZoomIn)"up" else "down"
            val away=if(config.dragUpToZoomIn)"down" else "up"
            Label("Double-tap the map and hold the second tap. Drag $toward to zoom in and $away to zoom out.",
                Modifier.padding(start=10.dp,end=12.dp,bottom=10.dp))
            if(!config.sample)SatelliteCredits(Modifier.padding(horizontal=10.dp,vertical=8.dp))
        }
    }
}
