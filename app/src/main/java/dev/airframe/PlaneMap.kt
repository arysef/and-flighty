package dev.airframe

import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.gestures.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.semantics.*
import androidx.compose.ui.platform.LocalWindowInfo
import kotlin.math.*

internal fun regionalSquare(point:Point):AirfieldSquare? {
    if(point.lat !in 25.0..49.0 || point.lon !in -124.9..-66.9)return null
    val p=point.mercator()
    val side=REGIONAL_SIDE
    val stride=side/4
    fun snap(v:Double)=(v/stride).roundToInt()*stride
    return AirfieldSquare(snap(p.x),snap(p.y),side)
}

@Composable internal fun rememberRegionalPhoto(position:PositionDisplay?,enabled:Boolean):FieldPhoto? {
    val repo=nav.repo
    val point=position?.active?.point
    // The worldwide flight layer has its own zoom and network control. USGS
    // imagery is still used for airport maps and the legacy photo provider.
    if(repo.satelliteTiles!=null || !enabled || point==null || !prefs.airfieldImagery || prefs.radarProduct!=-1)return null
    val square=regionalSquare(point)?:return null
    val online=state.online && LocalPanelVisible.current
    // Use the earlier photo while the adjacent tile is arriving. No route cache on disk.
    var previous by remember(position.key?.flightId){mutableStateOf(repo.imagery.peek(square))}
    LaunchedEffect(square,online) {
        if(previous?.square!=square)repo.imagery.fetch(square,online,persist=false)?.let{previous=it}
    }
    return previous?.takeIf{photo->
        val loc=point.mercator()
        max(abs(loc.x-photo.square.x),abs(loc.y-photo.square.y)) < photo.square.side*.25
    }
}

/** The entire preview, including a missing part of a photograph, needs
 * one projection. A transparent section must never reveal the globe behind it. */
internal fun paintRegion(
    c:android.graphics.Canvas,chart:RegionalLayers?,x:Float,y:Float,unit:Float,dp:Float,
    image:android.graphics.Bitmap?,tile:RectF,p:Paint,photoAlpha:Float=1f,
) {
    if(chart==null)c.drawColor(0xff102843.toInt())
    else if(image==null || image.hasAlpha() || photoAlpha<1f ||
        !tile.contains(0f,0f,c.width.toFloat(),c.height.toFloat()))chart.paint(c,x,y,unit,dp)
    if(image!=null && photoAlpha>0f) {
        val prior=p.alpha
        p.alpha=(255*photoAlpha).roundToInt()
        c.drawBitmap(image,null,tile,p)
        p.alpha=prior
        c.drawColor(((22*photoAlpha).roundToInt() shl 24) or 0x071828)
        chart?.photoRoads(c,x,y,unit,dp,photoAlpha)
    }
}

internal fun previewObstacles(w:Float,h:Float,dp:Float,top:Float):MutableList<RectF> {
    val wide=w>=500*dp && w>h*1.75f
    // Status icons and telemetry, map controls, source and the sheet overlap.
    return mutableListOf(
        RectF(0f,0f,w,top+55*dp),
        RectF(w-(if(wide)152f else 62f)*dp,0f,w,top+(if(wide)66f else 151f)*dp),
        RectF(0f,h-96*dp,min(w,196*dp),h),
        RectF(0f,h-30*dp,w,h)
    )
}

// Leave a narrow corridor for the flight path. Splitting long segments
// preserves the empty space on either side of a diagonal. Clip to the
// screen first so a distant origin never adds thousands of obstacles.
internal fun MutableList<RectF>.reserveSegment(
    ax:Float,ay:Float,bx:Float,by:Float,w:Float,h:Float,dp:Float,
) {
    val r=5*dp
    if(max(ax,bx)<-r || max(ay,by)<-r || min(ax,bx)>w+r || min(ay,by)>h+r)return
    val dx=bx-ax
    val dy=by-ay
    var start=0f
    var end=1f
    if(dx!=0f) {
        val a=(-r-ax)/dx
        val b=(w+r-ax)/dx
        start=max(start,min(a,b))
        end=min(end,max(a,b))
    }
    if(dy!=0f) {
        val a=(-r-ay)/dy
        val b=(h+r-ay)/dy
        start=max(start,min(a,b))
        end=min(end,max(a,b))
    }
    if(end<=start)return
    val count=ceil(min(abs(dx),abs(dy))*(end-start)/(16f*dp)).toInt().coerceIn(1,96)
    var x=ax+start*dx
    var y=ay+start*dy
    for(i in 1..count) {
        val t=start+(end-start)*i/count
        val x2=ax+dx*t
        val y2=ay+dy*t
        add(RectF(min(x,x2)-r,min(y,y2)-r,max(x,x2)+r,max(y,y2)+r))
        x=x2
        y=y2
    }
}

@Composable internal fun PlaneMap(
    position:PositionDisplay,photo:FieldPhoto?,f:Flight,modifier:Modifier,expanded:Boolean=false,
    nearby:TrafficLayer?=null,footer:()->Int={0},previewHeight:(()->Float)?=null,
    expansion:(()->Float)?=null,flightCamera:AirborneApproach?=null,
    landingMemory:LandingMemory?=null,camera:AircraftCamera,open:()->Unit,
) {
    // During a reception gap the last fix defines the camera scale only.
    // The route renderer computes the estimate and handles expired data.
    val live=position.active!=null
    val fix=position.active?:position.readings.samples.lastOrNull()?:return
    val geo=fix.point.mercator()
    fun snap(value:Double)=(value/(REGIONAL_SIDE/4)).roundToInt()*(REGIONAL_SIDE/4)
    val square=photo?.square ?: AirfieldSquare(snap(geo.x),snap(geo.y),REGIONAL_SIDE)
    val traffic=nearby
    val active by rememberUpdatedState(traffic)
    val km=prefs.kilometers
    val painterTraffic=remember(f.key,square){TrafficPainter()}
    val range=remember{RangeCircles()}
    val names=remember{AerialLabels()}
    val captions=remember{AerialCaptions()}
    val station=remember(f.key){AirportBadgePainter()}
    val roads=remember{RoadLabels()}
    val center=remember(square){WorldPoint(square.x.toDouble(),square.y.toDouble())}
    val ends=remember(center,f.from,f.destination) {
        listOf(f.destination,f.from).distinctBy{it.code}.mapNotNull{port->
            port.pos?.mercator()?.relativeTo(center)?.let{port to it}
        }
    }
    val loc=geo.relativeTo(center)
    val index=nav.repo.index
    val earth=nav.repo.map
    val satellite=rememberSatelliteMap(true)
    val atlas=nav.repo.regions
    val labels=prefs.mapLabels
    val showPath=prefs.mapRoutes
    val screen=LocalWindowInfo.current.containerSize
    val narrow=min(screen.width,screen.height).coerceAtLeast(320)
    val lowMemory=nav.repo.imagery.lowMemory
    val edge=if(lowMemory)1152 else (narrow*2).coerceIn(1280,2176)
    val terrain=nav.repo.terrain
    val rasterDensity=(LocalDensity.current.density*edge/(narrow*2.94f)).coerceAtLeast(1f)
    val key=remember(square,photo,edge,rasterDensity,index){TerrainKey(square,photo,edge,rasterDensity,index)}
    var map by remember(f.key){mutableStateOf(terrain.peek(key))}
    var previous by remember(f.key){mutableStateOf<RegionalTerrain?>(null)}
    val opacity=remember(f.key){Animatable(1f)}
    LaunchedEffect(key,earth,atlas) {
        if(map?.key==key)return@LaunchedEffect
        val rendered=terrain.render(key,earth,atlas)
        // Only blend maps with the same projection. A new tile retains its
        // geographic origin throughout the transition. Disabling photos
        // immediately removes the previous photographic layer.
        val old=map?.takeUnless{it.key.photo!=null && photo==null}
        previous=old
        if(old!=null)opacity.snapTo(0f) else opacity.snapTo(1f)
        map=rendered
        if(old!=null)opacity.animateTo(1f,tween(460,easing=FastOutSlowInEasing))
        previous=null
    }
    if(flightCamera!=null && (map!=null || photo!=null)) {
        SideEffect { flightCamera.ready.complete(Unit) }
    }
    if(flightCamera!=null && landingMemory!=null) {
        val dp=LocalDensity.current.density
        SideEffect {
            // Retain only the geography and the camera during the opening.
            // A live taxi fix always replaces the previous aircraft.
            val viewport=LandingViewport.approach(flightCamera.focus,screen.width.toFloat(),
                previewHeight?.invoke()?:screen.height.toFloat(),dp,flightCamera.status)
            val tile=map?.takeIf{it.key==key}
            landingMemory.last=LandingMemory.Frame(viewport,tile,fix.time,flightCamera)
        }
    }
    val bearing=remember(fix,position.readings) { fix.flightDirection(position.readings) }
    val course=remember(f.key,bearing==null){ Animatable(bearing?:0f) }
    LaunchedEffect(course,bearing) {
        if(bearing!=null)course.animateTo(nearestCourse(course.value,bearing),tween(460))
    }
    val painter=remember{Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG).apply{
        typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)
        strokeJoin=Paint.Join.ROUND
        strokeCap=Paint.Cap.ROUND
    }}
    val plane=remember{planePath}
    val tile=remember{RectF()}
    val density=LocalDensity.current.density
    val statusTop=WindowInsets.statusBars.getTop(LocalDensity.current).toFloat()
    val dash=remember(density){DashPathEffect(floatArrayOf(5.6f*density,5.8f*density),0f)}
    val muted=remember(density){DashPathEffect(floatArrayOf(8.2f*density,4.2f*density),0f)}
    val line=remember(position.readings,f.from.pos,f.destination.pos,center) { RegionalTrack(position.readings,f.from.pos,center,f.destination.pos) }
    val path=remember { android.graphics.Path() }
    val inferred=remember { android.graphics.Path() }
    // Animate in a stable frame of reference. The imagery grid can change while
    // a fresh observation is arriving. Rebase without moving the geographic focus.
    val anchor=remember(f.key){geo}
    val delta=center.relativeTo(anchor)
    val relative=geo.relativeTo(anchor)
    val point by animateOffsetAsState(Offset(relative.x.toFloat(),relative.y.toFloat()),
        tween(970,easing=FastOutSlowInEasing),label="Observed location")
    var bounds by remember { mutableStateOf(screen) }
    val expand by rememberUpdatedState(open)
    val enter=remember{Animatable(0f)}
    LaunchedEffect(Unit){enter.animateTo(1f,tween(410,easing=LinearOutSlowInEasing))}
    // Frame both aircraft together so the source and selection cards do not
    // cover the original aircraft when the second one becomes the target.
    val other=traffic?.selected?.fix?.point?.mercator()?.relativeTo(center)
    val pt=if (other==null)loc else WorldPoint((loc.x+other.x)/2,(loc.y+other.y)/2)
    LaunchedEffect(traffic?.selected?.call){
        if(traffic?.selected!=null)camera.locate()
    }
    val follow by animateOffsetAsState(Offset((pt.x+delta.x).toFloat(),(pt.y+delta.y).toFloat()),
        tween(970,easing=FastOutSlowInEasing),label="Aircraft focus")
    val project by rememberUpdatedState<()->AircraftProjection> {
        val width=bounds.width.coerceAtLeast(1).toFloat()
        val fullHeight=bounds.height.coerceAtLeast(1).toFloat()
        // Continue the same terrain down both gutters of the flight card.
        // Controls and geographic focus follow the exposed area of the map.
        val compact=previewHeight?.invoke()?.coerceIn(1f,fullHeight) ?: fullHeight
        val reveal=expansion?.invoke() ?: if(expanded)1f else 0f
        fun between(small:Float,large:Float)=small+(large-small)*reveal
        val height=between(compact,fullHeight)
        val dp=density
        val craft=Offset(point.x-delta.x.toFloat(),point.y-delta.y.toFloat())
        val targetX=follow.x-delta.x.toFloat()
        val targetY=follow.y-delta.y.toFloat()
        val upper=between(min(compact*.31f,statusTop+46f*dp),min(fullHeight*.28f,87f*dp))
        val bottom=between(max(compact*.68f,compact-48f*dp),max(fullHeight*.53f,fullHeight-footer()))
        val base=max(width,height)/square.side
        val extentX=(2f*abs(targetX-craft.x)).coerceAtLeast(1f)
        val extentY=(2f*abs(targetY-craft.y)).coerceAtLeast(1f)
        // Keep the scale stable as the user lowers the pane. Zoom out to
        // frame an explicitly selected second aircraft.
        val normal=regionalScale(width,height)
        val fit=minOf(normal,width*.71f/extentX,(bottom-upper)*.68f/extentY)
        val opening=flightCamera?.let{AirborneApproach.regionalRatio(it.fraction)}?:1f
        val unit=max(base*1.02f,fit*(.82f+.18f*enter.value))*opening
        val projected=aircraftProjection(center,square.side.toFloat(),width,height,upper,bottom,targetX,targetY,unit,opening,camera.manual)
        if(live)projected else projected.copy(opacity=0f)
    }
    val frame by remember(camera){derivedStateOf{project()}}
    LaunchedEffect(satellite,camera){
        if(satellite!=null)snapshotFlow{frame}.collect { satellite.aim(it.pose,it.height) }
    }
    val world by remember(camera){derivedStateOf{frame.opacity<.5f}}
    val moving=camera.adjusted
    val away by remember(camera,delta,moving){derivedStateOf {
        val v=frame
        val x=v.x+(point.x-delta.x.toFloat())*v.unit
        val y=v.y-(point.y-delta.y.toFloat())*v.unit
        moving && (x !in 0f..v.pose.width || y !in v.upper..v.bottom)
    }}
    val offscreen=away
    SideEffect {
        camera.world=world
        camera.outside=offscreen
        // Read the latest fix and sheet geometry on each frame of Locate.
        camera.current={frame}
    }
    LaunchedEffect(world){if(world && active?.selected!=null)active?.select?.invoke(null)}
    // Keep gesture ownership here, including throughout the projection change.
    Box(modifier.clipToBounds().onSizeChanged{bounds=it}
        .semantics{
            contentDescription=when {
                world->"Route from ${f.from.code} to ${f.destination.code}"
                photo!=null->"Aircraft on overhead imagery"
                else->"Aircraft on regional map"
            }
            if(world && moving)testTag="aircraft-exploring"
            if(!world && landingMemory!=null && map!=null && flightCamera==null)testTag="regional-ready"
        }
        .mapGestures(f.key,expanded,onTap={
            if(!expanded)expand()
            else if(!world && active?.enabled==true)active?.select?.invoke(painterTraffic.hit(it.x,it.y,density,active))
        },onDoubleTap=if(expanded){{_,_->
            active?.select?.invoke(null)
            if(live)camera.locate() else camera.clear()
        }}else null){anchor,pan,factor,_->
            camera.move(frame,anchor,pan,factor)
        }) {
        if(moving)RouteMap(earth,listOf(f),now,Modifier.matchParentSize().clearAndSetSemantics{}
            .drawWithContent{if(frame.opacity<1f)drawContent()},
            night=night,interactive=expanded,previewGestures=!expanded,position=position,externalView={frame},externalTerrain=satellite)
        Canvas(Modifier.matchParentSize().graphicsLayer{alpha=(flightCamera?.opacity?:enter.value)*frame.opacity}) {
            val view=frame
            if(view.opacity<=0f)return@Canvas
            val canvas=drawContext.canvas.nativeCanvas
            val width=size.width
            val height=view.height
            val upper=view.upper
            val bottom=view.bottom
            val unit=view.unit
            val scale=unit/regionalScale(width,height)
            val side=square.side*unit
            val x=view.x
            val y=view.y
            val dp=density
            val craft=Offset(point.x-delta.x.toFloat(),point.y-delta.y.toFloat())
            val reveal=expansion?.invoke() ?: if(expanded)1f else 0f
            val opening=flightCamera?.let{AirborneApproach.regionalRatio(it.fraction)}?:1f
            val px=x+craft.x*unit;val py=y-craft.y*unit
            val angle=course.value
            tile.set(x-side/2,y-side/2,x+side/2,y+side/2)
            val p=painter
            p.style=Paint.Style.FILL
            p.color=0xffffffff.toInt()
            val current=map?.takeUnless{it.key.photo!=null && photo==null}
            fun raster(frame:RegionalTerrain?,alpha:Float):Boolean {
                if(frame==null || alpha<=0f || photo==null && frame.key.photo!=null)return false
                val d=frame.center.relativeTo(center)
                if(max(abs(d.x),abs(d.y))>=square.side*.46)return false
                val cx=x+d.x.toFloat()*unit
                val cy=y-d.y.toFloat()*unit
                tile.set(cx-side/2,cy-side/2,cx+side/2,cy+side/2)
                p.alpha=(alpha*255).roundToInt()
                canvas.drawBitmap(frame.image,null,tile,p)
                p.alpha=255
                return true
            }
            if(opening>=1f)canvas.drawColor(0xff102843.toInt())
            val prior=raster(previous,1f)
            if(!raster(current,if(prior)opacity.value else 1f) && !prior && photo!=null) {
                tile.set(x-side/2,y-side/2,x+side/2,y+side/2)
                canvas.drawBitmap(photo.image,null,tile,p)
            }
            satellite?.drawRegional(canvas,center,view)
            if(view.opacity==1f && landingMemory!=null && flightCamera==null && current!=null && opening>=1f && other==null && !expanded) {
                landingMemory.capture(current,center,x,y,unit,width,height,fix.time)
            }
            val full=expanded && reveal>.65f
            val busy=if(full)mutableListOf() else previewObstacles(width,height,dp,statusTop)
            busy.add(RectF(px-dp*23,py-dp*23,px+dp*23,py+dp*23))
            if(full) {
                busy.add(RectF(0f,bottom,width,height))
                if(satellite!=null)busy.add(RectF(0f,height-185*dp,130*dp,height-158*dp))
                busy.add(RectF(0f,0f,width,upper))
                busy.add(RectF(0f,upper,minOf(width*.56f,162f*dp),upper+39f*dp))
                busy.add(RectF(width-74f*dp,upper,width,upper+100f*dp))
            }
            val offLimits=busy.size
            if(other!=null) {
                val tx=x+other.x.toFloat()*unit
                val ty=y-other.y.toFloat()*unit
                busy.add(RectF(tx-22*dp,ty-22*dp,tx+22*dp,ty+22*dp))
            }
            if(full && traffic?.enabled==true)range.paint(canvas,dp,px,py,unit,fix.point.lat,km,photo!=null,width,height,busy)
            if(showPath){
                if(line.ahead.size<2)bearing?.let {
                    val direction=Math.toRadians(angle.toDouble())
                    val size=max(width,height)*1.5f
                    busy.reserveSegment(px,py,px+sin(direction).toFloat()*size,py-cos(direction).toFloat()*size,width,height,dp)
                }
                for(leg in line.legs) {
                    val a=leg.start
                    val b=leg.end
                    busy.reserveSegment(if(a==loc)px else x+a.x.toFloat()*unit,if(a==loc)py else y-a.y.toFloat()*unit,
                        x+b.x.toFloat()*unit,y-b.y.toFloat()*unit,width,height,dp)
                }
                fun reserve(points:List<WorldPoint>) {
                    for(i in 1 until points.size) {
                        val a=points[i-1]
                        val b=points[i]
                        busy.reserveSegment(x+a.x.toFloat()*unit,y-a.y.toFloat()*unit,
                            x+b.x.toFloat()*unit,y-b.y.toFloat()*unit,width,height,dp)
                    }
                }
                reserve(line.lead)
                reserve(line.ahead)
            }
            if(labels)for((port,at) in ends) {
                val sx=x+at.x.toFloat()*unit
                val sy=y-at.y.toFloat()*unit
                if(sx !in 0f..width || sy !in 0f..height)continue
                // The map may pan behind the controls. Hide a station covered by a
                // control, and keep the destination label when the plane is over it.
                val overlap=hypot(px-sx,py-sy)<27f*dp
                var obscured=false
                for(i in 0 until offLimits)if(busy[i].contains(sx,sy) && (!overlap || !busy[i].contains(px,py))) {
                    obscured=true
                    break
                }
                if(obscured)continue
                station.draw(canvas,port,sx,sy,dp,width,height,busy,full,true,regional=true,coveringPlane=overlap)
            }
            painterTraffic.draw(canvas,dp,width,height,traffic,center,x,y,unit,busy,compact=true)
            if(labels && current!=null) {
                val delta=current.center.relativeTo(center)
                val ox=x+delta.x.toFloat()*unit
                val oy=y-delta.y.toFloat()*unit
                names.draw(canvas,current.places,ox,oy,unit,width,height,dp,scale,busy){
                    captions.draw(canvas,current.titles,current.center,ox,oy,unit,width,height,dp,busy)
                }
                roads.draw(canvas,current.roads,ox,oy,unit,width,height,dp,busy)
            }
            if(showPath) {
                p.style=Paint.Style.STROKE
                val radians=Math.toRadians(angle.toDouble())
                val ux=sin(radians).toFloat()
                val uy=-cos(radians).toFloat()
                path.rewind()
                inferred.rewind()
                for(leg in line.legs) {
                    val stroke=if(leg.measured)path else inferred
                    if(leg.start==loc)stroke.moveTo(px,py)
                    else stroke.moveTo(x+leg.start.x.toFloat()*unit,y-leg.start.y.toFloat()*unit)
                    stroke.lineTo(x+leg.end.x.toFloat()*unit,y-leg.end.y.toFloat()*unit)
                }
                val amount=square.side*unit*2
                for((i,pt) in line.lead.withIndex()) {
                    val atX=x+pt.x.toFloat()*unit
                    val atY=y-pt.y.toFloat()*unit
                    if(i==0)inferred.moveTo(atX,atY) else inferred.lineTo(atX,atY)
                }
                p.pathEffect=muted
                p.color=0xf34caaff.toInt();p.strokeWidth=2.9f*dp
                canvas.drawPath(inferred,p)
                p.pathEffect=null
                p.color=0xe30a3b8c.toInt();p.strokeWidth=5.6f*dp
                canvas.drawPath(path,p)
                p.color=0xff298eff.toInt();p.strokeWidth=3.6f*dp
                canvas.drawPath(path,p)
                p.color=0xcbffffff.toInt()
                p.pathEffect=dash;p.strokeWidth=1.6f*dp
                if(line.ahead.size>1) {
                    path.rewind()
                    path.moveTo(px,py)
                    for(i in 1 until line.ahead.size) {
                        val at=line.ahead[i]
                        path.lineTo(x+at.x.toFloat()*unit,y-at.y.toFloat()*unit)
                    }
                    canvas.drawPath(path,p)
                } else if(bearing!=null)canvas.drawLine(px,py,px+ux*amount,py+uy*amount,p)
                p.pathEffect=null
            }
            canvas.save()
            canvas.translate(px,py)
            if(bearing==null) {
                p.style=Paint.Style.FILL
                p.color=0x452287fc
                canvas.drawCircle(0f,0f,17f*dp,p)
                p.color=0xfff6faff.toInt()
                canvas.drawCircle(0f,0f,8.3f*dp,p)
                p.color=0xff2287fc.toInt()
                canvas.drawCircle(0f,0f,6.2f*dp,p)
                canvas.restore()
                return@Canvas
            }
            // A small directional mark stays distinct from nearby traffic without
            // obscuring the transition between observed track and heading.
            canvas.rotate(angle);canvas.scale(dp*.81f,dp*.81f)
            p.style=Paint.Style.STROKE
            p.color=0xba052456.toInt()
            p.strokeWidth=4.8f
            canvas.drawPath(plane,p)
            p.color=0xfff7fcff.toInt()
            p.strokeWidth=2.4f
            canvas.drawPath(plane,p)
            p.style=Paint.Style.FILL
            p.color=0xff0668db.toInt()
            canvas.drawPath(plane,p)
            canvas.restore()
        }
        if(satellite!=null)Canvas(Modifier.matchParentSize().semantics {
            satellite.ready?.let { level->
                testTag="satellite-ready"
                this[SatelliteZoom]=level
            }
        }) {
            val v=frame
            if(satellite.opacity(v.pose,v.height)>.1f) {
                satellite.credit(drawContext.canvas.nativeCanvas,density,v.height,expanded)
            }
        }
    }
}
