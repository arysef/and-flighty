package dev.airframe

import android.graphics.*
import androidx.compose.foundation.Canvas
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.currentCoroutineContext
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import kotlin.math.*

internal class Land(earth: Earth) {
    val layers = List(4) { Path().apply { fillType = Path.FillType.WINDING } }

    init {
        for (shape in earth.paths) {
            val p = layers[shape.layer]
            val q = shape.xy
            p.moveTo(q[0], q[1])
            for (i in 2 until q.size step 2) p.lineTo(q[i], q[i + 1])
            if (shape.layer <= 1) p.close()
        }
    }
}

internal val cities =
    listOf(
        Triple("Seattle", 47.6, -122.3),
        Triple("Vancouver", 49.3, -123.1),
        Triple("Portland", 45.5, -122.7),
        Triple("San Francisco", 37.78, -122.4),
        Triple("Los Angeles", 34.05, -118.2),
        Triple("Phoenix", 33.4, -112.0),
        Triple("Denver", 39.73, -104.99),
        Triple("Salt Lake City", 40.76, -111.9),
        Triple("Dallas", 32.8, -96.8),
        Triple("Houston", 29.76, -95.36),
        Triple("Chicago", 41.9, -87.6),
        Triple("Atlanta", 33.75, -84.38),
        Triple("Minneapolis", 44.98, -93.27),
        Triple("Kansas City", 39.1, -94.58),
        Triple("Miami", 25.76, -80.19),
        Triple("New York", 40.7, -74.0),
        Triple("Boston", 42.36, -71.06),
        Triple("Washington", 38.9, -77.04),
        Triple("Toronto", 43.65, -79.38),
        Triple("Montreal", 45.5, -73.56),
        Triple("Calgary", 51.04, -114.07),
        Triple("Mexico City", 19.43, -99.13),
        Triple("San Juan", 18.47, -66.11),
        Triple("London", 51.5, -0.13),
        Triple("Dublin", 53.35, -6.26),
        Triple("Paris", 48.86, 2.35),
        Triple("Reykjavík", 64.15, -21.94),
        Triple("Madrid", 40.42, -3.7),
        Triple("Lisbon", 38.72, -9.14),
        Triple("Berlin", 52.52, 13.4),
        Triple("Rome", 41.9, 12.5),
        Triple("Cairo", 30.04, 31.24),
        Triple("Istanbul", 41.0, 28.98),
        Triple("Dubai", 25.2, 55.27),
        Triple("Delhi", 28.61, 77.21),
        Triple("Tokyo", 35.68, 139.7),
        Triple("Seoul", 37.57, 126.98),
        Triple("Beijing", 39.9, 116.4),
        Triple("Hong Kong", 22.3, 114.17),
        Triple("Singapore", 1.35, 103.8),
        Triple("Sydney", -33.87, 151.2),
        Triple("Auckland", -36.85, 174.8),
        Triple("Honolulu", 21.3, -157.8),
        Triple("Anchorage", 61.2, -149.9),
        Triple("São Paulo", -23.5, -46.6),
        Triple("Lima", -12.05, -77.04),
        Triple("Bangkok", 13.75, 100.5),
        Triple("Cape Town", -33.9, 18.4),
    )
internal val planePath
    get() =
        Path().apply {
            moveTo(0f, -16f)
            cubicTo(1.7f, -16f, 2.25f, -13.5f, 2.25f, -10f)
            lineTo(2.25f, -4.5f)
            lineTo(13.7f, 3.5f)
            lineTo(13.7f, 6f)
            lineTo(2.25f, 2.8f)
            lineTo(1.7f, 10.3f)
            lineTo(5.7f, 13.7f)
            lineTo(5.7f, 15.3f)
            lineTo(0f, 14f)
            lineTo(-5.7f, 15.3f)
            lineTo(-5.7f, 13.7f)
            lineTo(-1.7f, 10.3f)
            lineTo(-2.25f, 2.8f)
            lineTo(-13.7f, 6f)
            lineTo(-13.7f, 3.5f)
            lineTo(-2.25f, -4.5f)
            lineTo(-2.25f, -10f)
            cubicTo(-2.25f, -13.5f, -1.7f, -16f, 0f, -16f)
            close()
        }

private data class Track(val f: Flight, val a: Point, val b: Point, val arc: List<Point>)

@Composable
internal fun FlatMap(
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
    layer:WeatherLayer?=null,
    previewGestures:Boolean=false,
    viewport:Float=1f,
    airports:AirportDots?=null,
    position:PositionDisplay?=null,
    uncovered:()->Int={0},
    homeStyle:Boolean=false,
    travellers:TravellerDots?=null,
    flightFraming:FlightFraming?=null,
    section:Section?=null,
    externalView:(()->RouteViewport)?=null,
    externalTerrain:SatelliteMap?=null,
    filed:PlanPreview?=null,
) {
    val density=LocalDensity.current
    val sides=mapSides()
    val topBar=WindowInsets.statusBars.getTop(density)
    val navbar=WindowInsets.navigationBars.getBottom(density)
    val config=prefs
    val sample=config.sample || !state.connected
    val info=!state.online || position?.active!=null || layer!=null
    val shape = remember(earth) { Land(earth) }
    // Edge-to-edge flight and map pages use light status icons, also when
    // switching from dark satellite imagery to the daylight flat chart.
    val bar=if(!night && (interactive || previewGestures) && (passport || nav.page!=Page.Home))
        topBar else 0
    val scrim=remember(bar){
        if(bar<=0)null else LinearGradient(0f,0f,0f,bar*2.1f,
            intArrayOf(0xb3091c34.toInt(),0x8b091c34.toInt(),0x00091c34),
            floatArrayOf(0f,.4f,1f),Shader.TileMode.CLAMP)
    }
    val heat=remember(flights,passport){if(passport)PassportHeat(flights) else null}
    val curves=remember(heat){heat?.let{HeatArcs(it)}}
    val tracks =
        remember(flights, passport, filed) {
            if(passport) emptyList() else flights.filter{it.hasRoute}
                .distinctBy { it.from.code + it.destination.code }
                .take(6)
                .mapNotNull { f ->
                    val a = f.from.pos ?: return@mapNotNull null
                    val b = (f.divertedTo ?: f.to).pos ?: return@mapNotNull null
                    Track(f, a, b, filed?.points ?: List(65) { i -> greatCircle(a, b, i / 64.0) })
                }
        }
    val focus = tracks.firstOrNull()
    val measured=remember(focus,passport,position){if(focus==null || passport)null else position?.observedArc(focus.f,64)}
    val transfer=if(interactive && externalView==null)LocalMapTravel.current else null
    val printFocus=if(interactive && passport)LocalPassportFocus.current else null
    val center =
        airports?.focus ?: port?.pos
            ?: if (focus != null && !passport)
                Point(
                    (focus.a.lat + focus.b.lat) / 2,
                    wrapped(focus.a.lon + wrapped(focus.b.lon - focus.a.lon) / 2),
                )
            else if(!passport && flights.isEmpty() && (homeStyle || transfer!=null))quietGlobe
            else Point(21.0, -7.0)
    val navigation=nav
    val owner=if(previewGestures && flightFraming==null && (homeStyle || passport))section else null
    val camera=when {
        interactive->rememberMapFraming("chart",center).flat
        previewGestures && flightFraming!=null->flightFraming.flat
        owner!=null->{
            val account=state.library.cloud.accountId
            remember(navigation,account,owner,center){navigation.charts.at(account,owner,center)}
        }
        else->remember(center){ChartCamera()}
    }
    var zoom by camera.zoom
    var shift by camera.shift
    // Current fit, displayed pose and the base before the gesture. A new
    // canvas can have a different aspect ratio after a window change.
    val latest=remember(camera,center){arrayOfNulls<ChartPose>(3)}
    val resetMotion=remember(center){arrayOfNulls<Job>(1)}
    if(owner!=null && LocalPanelVisible.current) {
        val reset=nav.backToMap
        LaunchedEffect(reset,center){
            reset.collectLatest {
                if(zoom==1f && shift==Offset.Zero)return@collectLatest
                val home=latest[0]?:return@collectLatest
                val start=latest[1]?:return@collectLatest
                if(home.pixels<=0f)return@collectLatest
                val startZoom=start.pixels/home.pixels
                val startShift=Offset(start.x-home.x,start.y-home.y)
                camera.locked=null
                camera.factor=1f
                resetMotion[0]=currentCoroutineContext()[Job]
                try {
                    animate(1f,0f,animationSpec=tween(338)){left,_->
                        zoom=1f+(startZoom-1f)*left
                        shift=startShift*left
                    }
                } finally {resetMotion[0]=null}
            }
        }
    }
    val tap by rememberUpdatedState(onExpand)
    val pins by rememberUpdatedState(airports)
    val resetChart=rememberMapReset(camera)
    if(previewGestures && flightFraming!=null)flightFraming.BindPreviewFocus { point,area->
        val home=latest[0]?:return@BindPreviewFocus
        val start=latest[1]?:return@BindPreviewFocus
        if(home.pixels<=0f)return@BindPreviewFocus
        val end=point?.let{home.estimateView(it,area)}?:home
        camera.locked=null
        camera.factor=1f
        resetChart.start(398){t->
            val pose=start.mix(end,t)
            zoom=pose.pixels/home.pixels
            shift=Offset(pose.x-home.x,pose.y-home.y)
        }
    }
    val targetCenter=remember(center){android.graphics.PointF()}
    val gestures =
        if (externalView==null && (interactive || previewGestures))
            Modifier.mapGestures(center,interactive,
                onTap={if(pins?.tap(it)!=true)tap?.invoke()},
                onDoubleTap=if(interactive){{_,_->
                    val home=latest[0]
                    val start=latest[1]
                    if(home!=null && start!=null && home.pixels>0f) {
                        val ratio=start.pixels/home.pixels
                        val offset=Offset(start.x-home.x,start.y-home.y)
                        camera.refitted=true
                        camera.locked=null
                        camera.factor=1f
                        resetChart.start { t->
                            zoom=1f+(ratio-1f)*(1f-t)
                            shift=offset*(1f-t)
                        }
                    }
                }}else null
            ){centroid,pan,scale,size->
                resetChart.stop()
                resetMotion[0]?.cancel()
                pins?.touchMove()
                val singleFlight=tracks.size==1 && !homeStyle && !passport && airports==null && port==null
                val floor=if(singleFlight)latest[2]?.let{
                    min(.75f,size.width/(366f*it.pixels.coerceAtLeast(.01f)))
                }?:.75f else .75f
                val newZoom=(zoom*scale).coerceIn(min(zoom,floor),12f)
                val mid=Offset(targetCenter.x,targetCenter.y)
                val offset=(shift*camera.factor+mid-centroid)*(newZoom/zoom)+centroid-mid+pan
                val next=Offset(offset.x.coerceIn(-size.width*newZoom,size.width*newZoom),
                    offset.y.coerceIn(-size.height*newZoom,size.height*newZoom))
                if(camera.locked==null)latest[2]?.let { start->
                    val area=mapWindow(size.width.toFloat(),size.height.toFloat(),viewport,interactive,uncovered)
                    camera.locked=area to start
                }
                // Keep offsets in the original pixel space, even through a
                // burst of motion events before the next draw after rotation.
                shift=next/camera.factor
                zoom=newZoom
            }
        else if (onExpand != null)
            Modifier.pointerInput(onExpand) { detectTapGestures { onExpand() } }
        else Modifier
    val description =
        when {
            passport && config.mapRoutes -> "Map of ${heat?.routes?.size ?: 0} routes"
            port != null -> "Map of " + port.code
            focus != null && config.mapRoutes ->
                "Route from ${focus.f.from.code} to ${focus.f.destination.code}"+when{
                    position?.landed==true && measured!=null->", saved flight track"
                    focus.f.phase(now)!=Phase.EN_ROUTE->""
                    measured!=null && !measured.estimated->", observed position"
                    !focus.f.mayEstimatePosition(now)->", no recent position"
                    else->", estimated progress"
                }
            else -> "World map"
        }
    Canvas(modifier.clipToBounds().then(gestures).travellerTaps(travellers).semantics {
        contentDescription = description
        if(travellers!=null)customActions=travellers.actions
    }) {
        val c = drawContext.canvas.nativeCanvas
        val w = size.width
        val h = size.height
        val dp = this.density
        val pad = topSpace * dp
        val room = (h * viewport - pad - bottomSpace * dp).coerceAtLeast(52 * dp)
        val trip=focus!=null && !passport && port==null && airports==null
        val detail=trip && previewGestures && !homeStyle
        val shown=(h*viewport/dp - when { homeStyle->42f;detail->28f;else->0f }).coerceAtLeast(0f)
        fun region(height:Float)=FlatViewport(w/dp,height,topBar/dp,homeStyle,detail,interactive,position!=null,sample,
            fontScale,info,navbar/dp,travellers!=null,sides)
        val fit=region(shown)
        val extra=if(previewGestures && (shift!=Offset.Zero || zoom!=1f))uncovered()/dp else 0f
        val layout=if(extra==0f)fit else region(shown+extra)
        targetCenter.set(if(trip)fit.centerX*dp else w/2,
            if(trip)fit.centerY*dp else pad+room*.5f)
        val aircraftFrame=externalView?.invoke()
        val aircraft=aircraftFrame?.pose
        val center=aircraft?.center?:center
        val factor = cos(Math.toRadians(center.lat)).coerceIn(if(aircraft==null)0.48 else .075, 1.0).toFloat()
        val scale =
            if (airports!=null) w * airports.factor / 148f
            else if (port?.pos != null) w / 9f
            else if (passport || focus == null) max(w / 366f, room / 195f)
            else {
                val x =
                    abs(wrapped(focus.b.lon - focus.a.lon)).toFloat().coerceAtLeast(1.5f) * factor
                val y = focus.arc.maxOf { abs(it.lat - center.lat) }.toFloat().coerceAtLeast(1f) * 2
                min(fit.routeWidth*dp/x,fit.routeHeight*dp/y)
                    .coerceAtLeast(w / 370f)
            }
        val home=ChartPose(w,center,targetCenter.x,targetCenter.y,scale)
        val proposed=when {
            camera.refitted->home
            transfer!=null->transfer.chartTarget(home,h)
            printFocus!=null->printFocus.chart(home,factor)
            else->home
        }
        fun window()=mapWindow(w,h,viewport,interactive,uncovered)
        if(interactive && camera.locked==null && proposed!==home)camera.locked=window() to proposed
        val base=camera.base(proposed,h){window()}
        latest[2]=base
        targetCenter.set(base.x,base.y)
        val target=base.copy(x=base.x+shift.x*camera.factor,y=base.y+shift.y*camera.factor,pixels=base.pixels*zoom)
        if(transfer?.chart!=null && transfer.at>=1f)transfer.timing.record(transfer.chart.pixels,target.pixels)
        val pose=if(aircraft!=null)ChartPose(w,center,aircraft.x,aircraft.y,aircraft.r*PI.toFloat()/180f)
            else transfer?.chart?.mix(target,transfer.at)?:target
        // In a flight, the station tags are already on the preview.
        val stationOpacity=if(flightFraming!=null)1f else transfer?.stationOpacity?:1f
        val moved=shift.getDistance()>=1f || abs(1f-zoom)*w>=1f
        if(previewGestures)flightFraming?.view?.record(pose,moved)
        if(owner!=null && navigation.page==Page.Home && navigation.tab==owner &&
            (owner==Section.PASSPORT)==passport) {
            navigation.globeHistory.record(pose,moved)
            navigation.globeHistory.tab=owner
        }
        latest[0]=home
        latest[1]=pose
        val centerX=pose.x
        val centerY=pose.y
        val fy=pose.pixels
        val fx = fy * factor
        fun point(p: Point) =
            Offset(
                centerX + wrapped(p.lon - center.lon).toFloat() * fx,
                centerY - (p.lat - center.lat).toFloat() * fy,
            )
        val p =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                strokeJoin = Paint.Join.ROUND
                strokeCap = Paint.Cap.ROUND
            }
        fun projectArc(arc:List<Point>,main:Boolean):List<Offset> {
            return arc.mapIndexed { i, a ->
                    val pt = point(a)
                    val arch =
                        if (main && measured==null && filed==null)
                            minOf(
                                18 * dp,
                                fit.routeHeight*dp*.16f,
                                abs(wrapped(arc.first().lon - arc.last().lon)).toFloat() * fx * 0.11f,
                            )
                        else 0f
                    Offset(pt.x, pt.y - arch * sin(Math.PI * i / 64).toFloat())
                }
        }
        val primaryPath=if(travellers!=null && focus!=null)projectArc(measured?.points?:focus.arc,true) else null
        var originLabel:FlatViewport.Box?=null
        var arrivalLabel:FlatViewport.Box?=null
        if(travellers!=null) {
            if(primaryPath!=null) {
                for(pt in primaryPath)layout.occupy(pt.x/dp-4,pt.y/dp-3,pt.x/dp+4,pt.y/dp+3)
                if(focus!=null && focus.f.showAircraft(now,measured)) {
                    val t=measured?.index?:(focus.f.progress(now)*primaryPath.lastIndex)
                    val i=t.toInt().coerceIn(0,primaryPath.lastIndex-1)
                    val plane=(primaryPath[i]+(primaryPath[i+1]-primaryPath[i])*(t-i))/dp
                    layout.occupy(plane.x-13f,plane.y-13f,plane.x+13f,plane.y+13f)
                }
            }
            // Airport codes take priority over heads on short screens. Plan
            // them before both the portrait leaders and geographical names.
            if(primaryPath!=null && focus!=null) {
                fun reserveCode(at:Offset,code:String):FlatViewport.Box? {
                    p.textSize=13f*dp
                    p.typeface=Typeface.create("sans-serif",Typeface.BOLD)
                    val extent=max(22f,p.measureText(code)/(2*dp)+6f)
                    return layout.station(at.x/dp,at.y/dp,extent)
                }
                originLabel=reserveCode(primaryPath.first(),focus.f.from.code)
                arrivalLabel=reserveCode(primaryPath.last(),focus.f.destination.code)
            }
            travellers.plan(layout,dp,emptyList()){pos,_->point(pos)}
        }
        val ocean =
            when {
                passport -> 0xff5650bf.toInt()
                night -> 0xff101e36.toInt()
                else -> 0xffb1d7f8.toInt()
            }
        val land =
            when {
                passport -> 0xff8882e6.toInt()
                night -> 0xff243a51.toInt()
                else -> 0xffebece4.toInt()
            }
        val borders =
            when {
                passport -> 0x40574fad
                night -> 0xff3c5268.toInt()
                else -> 0xffc4c7ba.toInt()
            }
        val blue =
            when {
                passport -> Color.WHITE
                night -> 0xff68acff.toInt()
                else -> 0xff0869ee.toInt()
            }
        c.save()
        c.clipRect(0f, 0f, w, h)
        c.drawColor(ocean)
        val period = fx * 360
        val offset = centerX - center.lon.toFloat() * fx
        val repeats = ceil(w / period).toInt().coerceIn(1, 5)
        val origin = offset % period
        for (i in -1..repeats + 1) {
            val x = origin + i * period
            if (x - period / 2 > w || x + period / 2 < 0) continue
            c.save()
            c.translate(x, centerY + center.lat.toFloat() * fy)
            c.scale(fx, -fy)
            p.style = Paint.Style.FILL
            p.color = land
            c.drawPath(shape.layers[0], p)
            p.color = ocean
            c.drawPath(shape.layers[1], p)
            p.style = Paint.Style.STROKE
            p.color = borders
            p.strokeWidth = dp * 0.72f / fy
            c.drawPath(shape.layers[2], p)
            if (!passport) {
                p.alpha = 156
                p.strokeWidth = dp * 0.49f / fy
                c.drawPath(shape.layers[3], p)
            }
            if(curves!=null && config.mapRoutes) {
                for(tier in TravelTier.entries) {
                    p.strokeWidth=dp*tier.width/fy
                    p.color=Color.argb(tier.alpha,245,250,255)
                    c.drawPath(curves[tier],p)
                }
            }
            c.restore()
            if(heat!=null && config.mapRoutes){
                p.style=Paint.Style.FILL
                val y=centerY+center.lat.toFloat()*fy
                for(visit in heat.airports) {
                    val tx=x+visit.position.lon.toFloat()*fx
                    val ty=y-visit.position.lat.toFloat()*fy
                    val radius=visit.tier.dot*dp
                    if(tx< -radius || tx>w+radius || ty< -radius || ty>h+radius)continue
                    p.color=0xfffcf9ff.toInt()
                    c.drawCircle(tx,ty,radius+dp*.52f,p)
                    p.color=0xffffb526.toInt()
                    c.drawCircle(tx,ty,radius*.7f,p)
                }
            }
            if(layer!=null){
                p.style=Paint.Style.FILL
                p.color=Color.WHITE
                p.isFilterBitmap=true
                val y=centerY+center.lat.toFloat()*fy
                for(t in layer.tiles){
                    val g=t.grid
                    c.drawBitmap(t.pixels,null,RectF(
                        x+g.west.toFloat()*fx,y-g.north.toFloat()*fy,
                        x+g.east.toFloat()*fx,y-g.south.toFloat()*fy),p)
                }
            }
        }
        if(aircraft!=null && externalTerrain!=null) {
            val weight=externalTerrain.opacity(aircraft,aircraftFrame.height)
            if(weight>0f)externalTerrain.image?.chart(c,aircraft,fx,fy,weight)
        }
        p.style = Paint.Style.FILL
        if (!passport) {
            p.color = Color.BLACK
            p.shader =
                LinearGradient(
                    0f,
                    0f,
                    w,
                    h,
                    if (night) 0x10000000 else 0x20ffffff,
                    if (night) 0x200d2442 else 0x11017bb6,
                    Shader.TileMode.CLAMP,
                )
            c.drawRect(0f, 0f, w, h, p)
            p.shader = null
            p.textAlign = Paint.Align.CENTER
            p.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            val occupied = mutableListOf<RectF>()
            travellers?.reserve(occupied)
            fun block(pt: Offset) {
                occupied.add(RectF(pt.x - 37 * dp, pt.y - 24 * dp, pt.x + 37 * dp, pt.y + 47 * dp))
            }
            focus?.let {
                block(point(it.a))
                block(point(it.b))
                block(point(it.arc[it.arc.lastIndex/2]))
            }
            port?.pos?.let { block(point(it)) }
            if (config.mapLabels && fy > dp * 3.1f)
                for ((name, lat, lon) in cities) {
                    val xy = point(Point(lat, lon))
                    if (
                        xy.x < 12 * dp ||
                            xy.y < pad * 0.62f ||
                            xy.x > w - 12 * dp ||
                            xy.y > h - 18 * dp
                    )
                        continue
                    p.textSize = 10.5f * dp
                    val span = p.measureText(name) / 2
                    val zone =
                        RectF(
                            xy.x - span - 5 * dp,
                            xy.y - 11 * dp,
                            xy.x + span + 5 * dp,
                            xy.y + 13 * dp,
                        )
                    if (occupied.any { RectF.intersects(it, zone) }) continue
                    if (zone.left<4*dp || zone.right>w-4*dp ||
                        (xy.y<layout.height*dp && layout.blocked(xy.x/dp,xy.y/dp,span/dp+5f,13f)))continue
                    occupied.add(zone)
                    p.color = if (night) 0xff91a2b5.toInt() else 0xff8c928d.toInt()
                    p.alpha=255
                    c.drawCircle(xy.x, xy.y - 9 * dp, 1.7f * dp, p)
                    p.setShadowLayer(2 * dp, 0f, 0f, if (night) 0x55253645 else 0x99ffffff.toInt())
                    c.drawText(name, xy.x, xy.y + 4 * dp, p)
                    p.clearShadowLayer()
                }
        }
        fun marker(xy: Offset, code: String,reserved:FlatViewport.Box?=null) {
            if (!xy.isSpecifiedCompat() || xy.x !in -6*dp..w+6*dp || xy.y !in -6*dp..h+6*dp) return
            p.style = Paint.Style.FILL
            p.color = Color.WHITE
            c.drawCircle(xy.x, xy.y, 6 * dp, p)
            p.color = blue
            c.drawCircle(xy.x, xy.y, 4.5f * dp, p)
            if(stationOpacity==0f)return
            p.textSize=13f*dp
            p.typeface=Typeface.create("sans-serif",Typeface.BOLD)
            val extent=max(22f,p.measureText(code)/(2*dp)+6f)
            val box=reserved?:layout.station(xy.x/dp,xy.y/dp,extent) ?:return
            val x=box.x*dp
            val y=box.y*dp
            p.color = if (night) 0xff152037.toInt() else Color.WHITE
            p.alpha=(stationOpacity*255f).roundToInt()
            p.setShadowLayer(5 * dp, 0f, 1.8f * dp, 0x330e2943)
            c.drawRoundRect(box.left*dp, box.top*dp, box.right*dp, box.bottom*dp, 9*dp, 9*dp, p)
            p.clearShadowLayer()
            p.color = if (night) Color.WHITE else 0xff182130.toInt()
            p.alpha=(stationOpacity*255f).roundToInt()
            p.textAlign = Paint.Align.CENTER
            c.drawText(code, x, y - (p.descent() + p.ascent()) / 2, p)
        }
        if(config.mapRoutes || aircraft!=null) for (track in tracks.reversed()) {
            val main = track === focus && !passport
            val arc=if(main) measured?.points?:track.arc else track.arc
            val coords=if(main && primaryPath!=null)primaryPath else projectArc(arc,main)
            val path = Path()
            coords.forEachIndexed { i, v ->
                if (i == 0 || abs(v.x - coords[i - 1].x) > period / 2) path.moveTo(v.x, v.y)
                else path.lineTo(v.x, v.y)
            }
            val enroute = main && track.f.showAircraft(now,measured)
            p.style = Paint.Style.STROKE
            p.color = blue
            p.strokeWidth =
                when {
                    main -> 3.2f
                    passport -> 1.1f
                    else -> 1.6f
                } * dp
            p.alpha =
                when {
                    main -> 255
                    passport -> 180
                    else -> 65
                }
            if (enroute || main && measured!=null) {
                p.pathEffect = DashPathEffect(floatArrayOf(dp * 3, dp * 6), 0f)
                p.alpha = 185
            }
            if(config.mapRoutes)c.drawPath(path, p)
            p.pathEffect = null
            p.alpha = 255
            if(config.mapRoutes && main && measured!=null) {
                val traveled=Path()
                for(j in measured.first..measured.last) {
                    val v=coords[j]
                    if(j==measured.first || j in measured.breaks || abs(v.x-coords[j-1].x)>period/2)
                        traveled.moveTo(v.x,v.y) else traveled.lineTo(v.x,v.y)
                }
                c.drawPath(traveled,p)
            }
            if (enroute) {
                val t = measured?.index ?: (track.f.progress(now) * arc.lastIndex)
                val i = t.toInt().coerceIn(0, coords.lastIndex-1)
                val a = coords[i]
                val b = coords[i + 1]
                val xy = a + (b - a) * (t - i)
                layout.occupy(xy.x/dp-13,xy.y/dp-13,xy.x/dp+13,xy.y/dp+13)
                c.save()
                c.translate(xy.x, xy.y)
                val forward=measured?.ahead?.let{point(it)}?:b
                c.rotate(
                    Math.toDegrees(atan2((forward.y-a.y).toDouble(), (forward.x-a.x).toDouble()))
                        .toFloat() + 90
                )
                c.scale(dp, dp)
                val outline = planePath
                p.color = Color.WHITE
                p.strokeWidth = 3.2f
                p.setShadowLayer(4f, 0f, 1f, 0x47165394)
                c.drawPath(outline, p)
                p.clearShadowLayer()
                p.style = Paint.Style.FILL
                p.color = blue
                c.drawPath(outline, p)
                c.restore()
            }
            if (main && config.mapRoutes) {
                if(primaryPath==null)coords.forEach { layout.occupy(it.x/dp-4,it.y/dp-3,it.x/dp+4,it.y/dp+3) }
                marker(coords.first(), track.f.from.code,originLabel)
                marker(coords.last(), track.f.destination.code,arrivalLabel)
            }
        }
        travellers?.paint(c,1f)
        airports?.flat(c,dp,centerX,centerY,fx,fy,w,h*viewport+uncovered())
        if (port?.pos != null) marker(point(port.pos), port.code)
        c.restore()
        if(scrim!=null) {
            p.style=Paint.Style.FILL
            p.color=Color.WHITE
            p.shader=scrim
            c.drawRect(0f,0f,w,bar*2.1f,p)
            p.shader=null
        }
    }
}

private fun Offset.isSpecifiedCompat() = x.isFinite() && y.isFinite()
