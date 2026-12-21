package dev.airframe

import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import kotlin.math.*

/** The local raster and the Earth share one geographic camera. Never clamp
 * a user gesture to the bounds of the aircraft's current imagery tile. */
internal data class AircraftProjection(
    override val pose:GlobePose, val home:GlobePose, override val height:Float, val upper:Float, val bottom:Float,
    val unit:Float, val x:Float, val y:Float, val opacity:Float,
):RouteViewport

internal fun aircraftProjection(
    center:WorldPoint, side:Float, width:Float, height:Float, upper:Float, bottom:Float,
    targetX:Float, targetY:Float, initial:Float, opening:Float, manual:GlobePose?,
):AircraftProjection {
    val mid=width*.5f
    val pivot=(upper+bottom)*.5f
    val radius=side*initial*.5f
    val hx=mid-targetX*initial
    val hy=pivot+targetY*initial
    val startX=if(opening<1f)hx else hx.coerceIn(width-radius,radius)
    val startY=if(opening<1f)hy else hy.coerceIn(height-radius,radius)
    val focus=WorldPoint(center.x+(mid-startX)/initial,center.y+(startY-pivot)/initial).geographic()
    val home=GlobePose(width,focus,mid,pivot,AirborneApproach.globeRadius(1f,1f,initial,focus.lat))
    if(manual==null)return AircraftProjection(home,home,height,upper,bottom,initial,startX,startY,1f)
    val pose=manual.copy(width=width,x=mid,y=pivot,r=manual.r*width/manual.width)
    val unit=(pose.r*2*PI*cos(Math.toRadians(pose.center.lat)).coerceAtLeast(.075)/WORLD_M).toFloat()
    val offset=pose.center.mercator().relativeTo(center)
    val x=mid-offset.x.toFloat()*unit
    val y=pivot+offset.y.toFloat()*unit
    // Finish the blend before any edge of the image enters the visible area.
    val margin=side*unit*.5f-maxOf(x,width-x,y,height-y)
    val t=(margin/(min(width,height)*.22f)).coerceIn(0f,1f)
    return AircraftProjection(pose,home,height,upper,bottom,unit,x,y,t*t*(3f-2f*t))
}

internal class AircraftCamera(private val reset:MapReset) {
    var manual by mutableStateOf<GlobePose?>(null)
        private set
    val adjusted by derivedStateOf { manual!=null }
    var world by mutableStateOf(false)
    var outside by mutableStateOf(false)
    var current:(()->AircraftProjection)?=null
    fun move(frame:AircraftProjection,anchor:Offset,pan:Offset,scale:Float) {
        reset.stop()
        manual=frame.pose.transform(anchor,pan,scale,frame.home.r,frame.height,aircraft=true)
    }
    fun clear() {
        reset.stop()
        current=null
        world=false
        outside=false
        manual=null
    }
    fun locate() {
        if(manual==null)return
        val frame=current?.invoke()?:return
        val start=frame.pose
        val target=frame.home
        val duration=if(start.r<target.r*.2f)640 else 340
        reset.start(duration){ t->
            manual=if(t>=1f)null else start.reframe(current?.invoke()?.home?:target,t)
        }
    }
}

/** A missed observation changes the source label, never a manually chosen
 * view. Forget it when the flight changes, consent ends or the leg lands. */
@Composable internal fun rememberAircraftCamera(key:Any?,position:PositionDisplay?):AircraftCamera {
    val track=position?.takeIf { it.permitted && !it.landed && it.readings.samples.isNotEmpty() }?.key?.identity
    val reset=rememberMapReset(key to track)
    return remember(reset){AircraftCamera(reset)}
}
