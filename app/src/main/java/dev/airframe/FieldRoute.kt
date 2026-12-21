package dev.airframe

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.unit.IntSize
import kotlin.math.*

/** A single owner handles input on both sides of a projection change. */
internal interface RouteViewport {
    val pose:GlobePose
    val height:Float
}
internal val FieldRoutePose=SemanticsPropertyKey<GlobePose>("FieldRoutePose")
internal data class FieldProjection(override val pose:GlobePose,override val height:Float):RouteViewport

/** FieldCamera stores projected metres relative to the airport. It stays
 * portable across preview, expanded map, rotation, and a moving flight sheet.
 * The globe uses the same center and the local derivative of Web Mercator. */
internal class FieldRoute(private val origin:WorldPoint,radius:Double) {
    private val localSpan=max(12_000.0,radius*2.65)
    private val localRadius=max(3300.0,radius+650.0)

    fun blend(c:FieldCamera):Float {
        val span=(c.span/localSpan-1)/1.1
        val distance=(max(abs(c.x),abs(c.y))-localRadius)/c.span.coerceIn(1400.0,14_000.0)
        return mapFade(max(span,distance).toFloat())
    }

    fun frame(c:FieldCamera,size:IntSize):FieldProjection {
        val width=size.width.coerceAtLeast(1).toFloat()
        val height=size.height.coerceAtLeast(1).toFloat()
        val center=WorldPoint(origin.x+c.x,origin.y+c.y).geographic()
        val radius=AirborneApproach.globeRadius(1f,1f,(width/c.span).toFloat(),center.lat)
        return FieldProjection(GlobePose(width,center,width*.5f,height*.5f,radius),height)
    }

    private fun local(p:GlobePose):FieldCamera {
        val lat=Math.toRadians(p.center.lat.coerceIn(-89.85,89.85))
        // Let the globe cross the Mercator tile limit. Only the imagery
        // layer needs to clamp to its last available row.
        val d=WorldPoint(p.center.lon/360*WORLD_M,asinh(tan(lat))*WORLD_M/(2*PI)).relativeTo(origin)
        val span=p.width*WORLD_M/(2*PI*p.r*cos(lat).coerceAtLeast(.075))
        return FieldCamera(d.x,d.y,span.coerceAtLeast(125.0))
    }

    fun transform(c:FieldCamera,anchor:Offset,pan:Offset,scale:Float,size:IntSize):FieldCamera {
        val width=size.width.coerceAtLeast(1).toDouble()
        // Keep sub-metre precision at gates. The Float globe basis would
        // otherwise introduce visible drift during a slow, detailed pan.
        if(c.span<70_000.0 && c.span/scale<120_000.0 && abs(c.y+origin.y)<WORLD_M*.49) {
            val span=(c.span/scale).coerceAtLeast(125.0)
            val x=c.x+((anchor.x-width*.5)*(c.span-span)-pan.x*span)/width
            val y=c.y-((anchor.y-size.height*.5)*(c.span-span)-pan.y*span)/width
            val d=WorldPoint(origin.x+x,origin.y+y).relativeTo(origin)
            return FieldCamera(d.x,d.y,span)
        }
        val frame=frame(c,size)
        val pose=frame.pose
        val maxRadius=AirborneApproach.globeRadius(1f,1f,pose.width/125f,pose.center.lat)
        return local(pose.transform(anchor,pan,scale,maxRadius/8f,frame.height,aircraft=true))
    }

    /** Interpolate the scale and the position together. Taking a linear
     * path in metres would cross the antimeridian the long way and race
     * over the last few kilometres as a gate comes into view. */
    fun animate(start:FieldCamera,end:FieldCamera,size:IntSize,t:Float):FieldCamera {
        if(t<=0f)return start
        if(t>=1f)return end
        return local(frame(start,size).pose.reframe(frame(end,size).pose,t))
    }
}
