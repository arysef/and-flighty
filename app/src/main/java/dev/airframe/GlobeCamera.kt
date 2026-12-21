package dev.airframe

import androidx.compose.animation.core.*
import androidx.compose.runtime.*
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.geometry.Offset
import kotlin.math.*
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** Coordinates of the visible part of the map at a deliberate adjustment.
 * Keep the point in the middle of that area when the actual window changes.
 * Pulling just the sheet must not move the ground underneath it. */
internal data class MapWindow(val width:Float,val height:Float,val middle:Float) {
    fun sameSize(w:Float,h:Float)=w==width && h==height
    private fun scale(to:MapWindow)=min(to.width,to.height)/min(width,height).coerceAtLeast(1f)

    fun place(p:GlobePose,to:MapWindow):GlobePose {
        if(sameSize(to.width,to.height))return p
        val s=scale(to)
        val r=p.r*s
        // At a high horizon we can be looking at stars. Always leave
        // enough Earth visible to drag back into the middle.
        val reach=min(r*.4f,to.middle*.7f)
        val y=(to.middle+(p.y-middle)*s).coerceIn(reach-r,to.middle*2f-reach+r)
        return p.copy(width=to.width,x=to.width/2+(p.x-width/2)*s,y=y,r=r)
    }

    fun place(p:ChartPose,to:MapWindow):ChartPose {
        if(sameSize(to.width,to.height))return p
        val s=scale(to)
        return p.copy(width=to.width,x=to.width/2+(p.x-width/2)*s,
            y=to.middle+(p.y-middle)*s,pixels=p.pixels*s)
    }
}

internal fun mapWindow(w:Float,h:Float,viewport:Float,expanded:Boolean,uncovered:()->Int):MapWindow {
    val y=if(expanded)h*.464f else {
        val extra=androidx.compose.runtime.snapshots.Snapshot.withoutReadObservation{uncovered()}
        (h*viewport+extra).coerceIn(0f,h)/2
    }
    return MapWindow(w,h,y)
}

// The camera's radius follows the short edge on a resize. Its lighting,
// terrain resolution and label scale need to use that same reference.
internal fun globeZoom(r:Float,w:Float,h:Float)=r/min(w,h).coerceAtLeast(1f)

/** A camera contains no flight records. */
internal data class GlobePose(val width:Float,val center:Point,val x:Float,val y:Float,val r:Float) {
    // Reversing a zoom can leave a subpixel round-off difference.
    fun framedLike(other:GlobePose):Boolean = width==other.width &&
        abs(x-other.x)<1f && abs(y-other.y)<1f && abs(r-other.r)<1f &&
        abs(other.center.lat-center.lat)*r<57 && abs(wrapped(other.center.lon-center.lon))*r<57

    fun mix(other:GlobePose,k:Float):GlobePose {
        if(k>=1f || width!=other.width)return other
        if(k<=0f)return this
        return GlobePose(width,greatCircle(center,other.center,k.toDouble()),
            x+(other.x-x)*k,y+(other.y-y)*k,r+(other.r-r)*k)
    }

    /** Move the center more when the globe is small. Near the ground, a
     * linear change of latitude can fling several screens of terrain past
     * the user before the first hills have even started to shrink. */
    fun reframe(other:GlobePose,progress:Float):GlobePose {
        if(progress<=0f || progress>=1f || width!=other.width || min(r,other.r)<=0f)
            return mix(other,progress)
        if(max(r,other.r)<min(r,other.r)*1.6f)return mix(other,progress)
        val ratio=other.r/r
        val scale=ratio.pow(progress)
        val radial=(scale-1f)/(ratio-1f)
        val angular=(1f/scale-1f)/(1f/ratio-1f)
        return GlobePose(width,greatCircle(center,other.center,angular.toDouble()),
            x+(other.x-x)*radial,y+(other.y-y)*radial,r*scale)
    }

    /** Preserve the geographic position under the fingers when zooming or panning. */
    fun transform(centroid:Offset,movement:Offset,scale:Float,referenceRadius:Float,
                  viewportHeight:Float=Float.POSITIVE_INFINITY,windowHeight:Float=width,
                  aircraft:Boolean=false,wholeEarth:Boolean=false):GlobePose {
        // Long routes start much farther out than short hops. Give both
        // the same regional detail at the close end of the gesture.
        val side=min(width,windowHeight).coerceAtLeast(1f)
        val limit=(referenceRadius*7f).coerceIn(side*18f,side*23f)
        // After a resize the newly fitted route may have different limits.
        // Let a pan keep the restored radius and a zoom move back in range.
        val floor=if(aircraft || wholeEarth)min(width,viewportHeight)*.39f else referenceRadius*.54f
        val ceiling=if(aircraft)referenceRadius*8f else max(limit,referenceRadius)
        val nr=(r*scale).coerceIn(min(r,floor),max(r,ceiling))
        // A press in the sky must not magnify the empty gap above Passport.
        // Retain the nearest horizon in this case. Repeated zooms around
        // different points must leave enough of the Earth to grab again.
        val pivot=centroid.y.coerceIn(y-r,y+r)
        val oldAnchor=Basis(center).fromScreen((centroid.x-x)/r,(y-centroid.y)/r)
        // At regional scale approach a straight-down view. Keep the ground
        // pinned to the fingertip as the horizon leaves the screen. The ratio
        // makes this independent of the frame count and reversible.
        fun lever(radius:Float):Float {
            if(oldAnchor==null || radius<2*side)return radius
            val over=radius-2*side
            return 2*side+over/(1f+over/(2*side))
        }
        val raw=pivot+(y-pivot)*lever(nr)/lever(r)
        val reach=min(nr*.4f,viewportHeight*.35f)
        val cy=if(aircraft)y else if(viewportHeight.isFinite() && viewportHeight>0f)
            raw.coerceIn(reach-nr,viewportHeight-reach+nr) else raw
        val rx=(centroid.x+movement.x-x)/nr
        val ry=(cy-centroid.y-movement.y)/nr
        val z2=1f-rx*rx-ry*ry
        val latitude:Double
        val longitude:Double
        if(oldAnchor!=null && z2>.025f && oldAnchor.y*oldAnchor.y<1-rx*rx){
            val depth=sqrt(z2.toDouble())
            val polar=asin(oldAnchor.y.toDouble()/sqrt((1-rx*rx).toDouble()))-atan2(ry.toDouble(),depth)
            latitude=Math.toDegrees(polar)
            longitude=oldAnchor.position().lon-Math.toDegrees(atan2(rx.toDouble(),depth*cos(polar)-ry*sin(polar)))
        }else{
            val perPixel=57.2957795/r
            latitude=center.lat+movement.y*perPixel
            longitude=center.lon-movement.x*perPixel
        }
        return GlobePose(width,Point(latitude.coerceIn(-89.85,89.85),wrapped(longitude)),x,cy,nr)
    }
}

/** Use recent animation frame intervals, not wall time spent at rest, to adjust
 * the ground texture. Vector routes, labels and the final frame stay native. */
internal class GlobeQuality {
    private var last = 0L
    private var slow = 0
    private var good = 0
    private var divisor = 1

    fun scale(transition:Boolean, stamp:Long):Int {
        if(!transition) {
            last=0L
            return 1
        }
        val elapsed=stamp-last
        if(last!=0L && elapsed in 1..350_000_000L) {
            if(elapsed>=33_000_000L) {
                good=0
                if(++slow>=2){
                    divisor=if(elapsed>=68_000_000L) 3 else (divisor+1).coerceAtMost(3)
                    slow=0
                }
            } else {
                slow=0
                if(elapsed<22_000_000L && ++good>=18){
                    divisor=(divisor-1).coerceAtLeast(1)
                    good=0
                }
            }
        }
        last=stamp
        return divisor
    }
}

internal class ChartCamera {
    var refitted by mutableStateOf(false)
    val zoom=mutableFloatStateOf(1f)
    val shift=mutableStateOf(Offset.Zero)
    var locked:Pair<MapWindow,ChartPose>?=null
    var factor=1f
    inline fun base(home:ChartPose,height:Float,window:()->MapWindow):ChartPose {
        val source=locked
        factor=1f
        if(source==null || source.second.pixels<=0f)return home
        if(source.first.sameSize(home.width,height))return source.second
        val moved=source.first.place(source.second,window())
        factor=moved.pixels/source.second.pixels
        return moved
    }
}

/** A guide can replace Home in the composition. Keep only the most
 * recent chart for each tab and discard it when its reference changes. */
internal class TabCharts {
    private class View(val center:Point,val camera:ChartCamera=ChartCamera())
    private var account:String?=null
    private val views=mutableMapOf<Section,View>()
    fun at(profile:String,tab:Section,center:Point):ChartCamera {
        if(profile!=account){views.clear();account=profile}
        val view=views[tab]
        if(view?.center==center)return view.camera
        return View(center).also{views[tab]=it}.camera
    }
}

/** Keep user positioning in the activity's ScreenStack, like the home globe.
 * Only an opaque visit ID goes in Android's saved state. On a real dismissal
 * there is nothing to restore, even if the same trip opens again. */
internal class MapRestoration {
    private class Visit(val profile:String,val reference:List<Any?>,val map:FlightFraming)
    private val pending=linkedMapOf<String,Visit>()

    fun restore(id:String,profile:String,reference:List<Any?>):FlightFraming {
        val previous=pending.remove(id)
        return previous?.takeIf{it.profile==profile && it.reference==reference}?.map ?: FlightFraming()
    }

    fun retain(id:String,profile:String,reference:List<Any?>,map:FlightFraming) {
        // A new window can omit previously mounted panes, such as a detail
        // behind an airport. Don't accumulate them across configuration changes.
        if(pending.size>=8)pending.remove(pending.keys.first())
        pending[id]=Visit(profile,reference,map)
    }
}

@Composable internal fun rememberMapFraming(vararg reference:Any?):FlightFraming {
    val activity=LocalActivity.current
    val store=nav.mapRestoration
    val profile=state.library.cloud.accountId
    val id=rememberSaveable(profile,*reference){java.util.UUID.randomUUID().toString()}
    val view=remember(store,id){store.restore(id,profile,reference.toList())}
    DisposableEffect(activity,view) {
        onDispose {
            if(activity?.isChangingConfigurations==true)store.retain(id,profile,reference.toList(),view)
        }
    }
    return view
}

/** A flight's own preview survives its full-screen map and the aircraft
 * switch. Neither the tab camera nor another leg participates. */
internal class FlightFraming {
    val sphere=SavedGlobe()
    val flat=ChartCamera()
    val view=GlobeHistory()
    val timing=MapReturnTiming()
    var aimed by mutableStateOf(false)
        private set
    private var focus:((Point?,MapWindow)->Unit)?=null

    // Bind only the visible preview. The expanded map owns a separate camera
    // and inherits this view through the ordinary expansion transition.
    @Composable fun BindPreviewFocus(move:(Point?,MapWindow)->Unit) {
        val latest by rememberUpdatedState(move)
        DisposableEffect(this) {
            focus={point,area->latest(point,area)}
            onDispose { focus=null }
        }
    }
    fun aim(point:Point?,area:MapWindow) {
        val move=focus?:return
        aimed=point!=null
        move(point,area)
    }
}

// An estimate is useful at regional scale. Avoid implying that we know
// which street the aircraft is over. Keep the return to the route exact.
internal fun GlobePose.estimateView(point:Point,area:MapWindow):GlobePose =
    copy(center=point,x=width*.5f,y=area.middle,r=(r*3.6f).coerceIn(width*2.9f,width*5.4f))

internal fun ChartPose.estimateView(point:Point,area:MapWindow):ChartPose {
    val factor=cos(Math.toRadians(center.lat)).coerceIn(.48,1.0).toFloat()
    val scale=(pixels*3.6f).coerceIn(width/24f,width/9f).coerceIn(pixels,pixels*12f)
    return copy(x=width*.5f-wrapped(point.lon-center.lon).toFloat()*scale*factor,
        y=area.middle+(point.lat-center.lat).toFloat()*scale,pixels=scale)
}

internal class GlobeHistory {
    val quality=GlobeQuality()
    var last:GlobePose?=null
    var chart:ChartPose?=null
    var detail:java.lang.ref.WeakReference<GlobeDetailState>?=null
    var tab:Section?=null
    var adjusted=false

    fun record(pose:GlobePose,manual:Boolean,terrain:GlobeDetailState?) {
        if(!manual || terrain==null)detail=null
        else if(detail?.get()!==terrain)detail=java.lang.ref.WeakReference(terrain)
        last=pose
        chart=null
        adjusted=manual
    }

    fun record(pose:ChartPose,manual:Boolean) {
        chart=pose
        last=null
        detail=null
        adjusted=manual
    }
}

internal class SavedGlobe {
    var refitted by mutableStateOf(false)
    private var current:Point?=null
    var manual by mutableStateOf<GlobePose?>(null)
        private set
    private var window:MapWindow?=null
    var arrival:Pair<MapWindow,GlobePose>?=null
    fun hold(value:GlobePose?,area:MapWindow) {
        window=area
        manual=value
    }
    fun view(width:Float,height:Float,area:()->MapWindow):GlobePose? {
        val start=window?:return manual
        val pose=manual?:return null
        if(start.sameSize(width,height))return pose
        return start.place(pose,area())
    }
    var recenter by mutableIntStateOf(0)
        private set
    fun returnToRoute() {
        if(manual!=null){manual=null;recenter++}
    }
    fun at(focus:Point):SavedGlobe {
        if(focus!=current){
            current=focus
            arrival=null
            refitted=false
            manual=null
        }
        return this
    }
}

internal class GlobeMotion(private val start:GlobePose?,private val source:Section?,
                           private val destination:Section?,private val adjusted:Boolean){
    val last= arrayOfNulls<GlobePose>(1)
    var reference=0f
    private val crossing=source!=destination && (source==Section.PASSPORT || destination==Section.PASSPORT)
    private val progress=Animatable(if(start==null || destination==null)1f else 0f)
    private val entering = crossing && destination==Section.PASSPORT && source!=null && start!=null
    private val leaving = crossing && source==Section.PASSPORT && destination!=null && start!=null
    private val reveal = Animatable(if(entering || leaving)0f else 1f)
    private var touched=false
    private var identical=false
    val traced get()=if(touched || !entering)1f else reveal.value
    val retreat get()=if(touched || !leaving)0f else 1f-reveal.value
    val atlas get()=when {
        leaving && !touched -> 1f-progress.value
        entering && !touched -> progress.value
        destination==Section.PASSPORT -> 1f
        else -> 0f
    }
    // A changing primary leg can move city labels across oceans. Hold the
    // current placements while departing, then introduce the settled set once.
    private val routing get()= !identical && !touched && start!=null && source!=null &&
        destination!=null && destination!=Section.PASSPORT && !adjusted
    val carryNames get()=routing && source==Section.TRIPS && destination==Section.TRIPS
    val labelOpacity get()=when {
        carryNames -> (1f-progress.value/.38f).coerceIn(0f,1f)
        touched || !entering || adjusted -> null
        // Fade departing cities while route lines are being drawn, before
        // the camera pullback moves their anchors close together.
        else -> (1f-reveal.value*.95f-progress.value*.8f).coerceIn(0f,1f)
    }
    // On the way out, fading to zero must not make a *new* set of city
    // names eligible while we still have the old camera's zoom.
    val incoming get()=when {
        entering && !touched && !adjusted -> ((progress.value-.84f)/.16f).coerceIn(0f,1f)
        routing -> ((progress.value-.74f)/.26f).coerceIn(0f,1f)
        else -> 1f
    }
    // A passenger selected from the current globe should stay visible for
    // the whole journey back to their route, even as the camera refits.
    val portraits get()=if(source==Section.FRIENDS && destination==Section.FRIENDS)1f else incoming
    val geographic get()=when {
        crossing -> 1f
        carryNames -> max(labelOpacity?:0f,incoming)
        else -> incoming
    }
    suspend fun play() = coroutineScope {
        // Change the title and keep the old leg briefly, then draw in the
        // travel history before pulling back. Both animations respect system scale.
        if(entering || leaving)launch {
            // On return the individual arc comes in over the last few
            // visible routes. No blank earth during the camera's lead-in.
            reveal.animateTo(1f,if(entering)tween(189,44,CubicBezierEasing(.21f,.12f,.24f,1f))
                else tween(201,0,CubicBezierEasing(.36f,.08f,.23f,.99f)))
        }
        if(progress.value<1f)progress.animateTo(1f,tween(if(crossing)815 else 460,
            if(entering)305 else if(crossing)182 else 30,CubicBezierEasing(.25f,.15f,.28f,1f)))
        Unit
    }
    val animating get() = !touched && !identical && progress.value>0f && progress.value<1f
    fun interrupt(){touched=true}
    fun evaluate(target:GlobePose,manual:GlobePose?):GlobePose{
        reference=target.r
        val end=when{
            manual!=null && manual.width==target.width->manual
            adjusted && destination==Section.PASSPORT && start!=null && start.width==target.width->
                start.copy(y=start.y+target.width*.034f)
            else->target
        }
        // Returning before the delayed pullback starts leaves both cameras
        // at exactly the same pose. Avoid a redundant animation of the surface.
        identical=start==end || start!=null && start.width!=end.width
        val shown=if(touched || start==null || identical)end else start.mix(end,progress.value)
        last[0]=shown
        return shown
    }
}
