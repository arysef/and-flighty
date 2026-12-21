package dev.airframe

import kotlin.math.*

/** Direction at the current fix, in degrees clockwise from true north.
 * A missing track can use two recent observations. A line to a destination
 * is a course estimate and cannot establish the aircraft's heading. */
internal fun PlaneFix.flightDirection(history:Observations):Float? {
    track?.takeIf { it in 0.0..360.0 }?.let { return it.toFloat() % 360f }
    val previous=history.samples.asReversed().firstOrNull {
        time-it.time in 1..OBSERVATION_GAP && it.point!=point
    } ?: return null
    val relative=previous.point.mercator().relativeTo(point.mercator())
    if(hypot(relative.x,relative.y)<25.0) return null
    return ((Math.toDegrees(atan2(-relative.x,-relative.y))+360.0)%360.0).toFloat()
}

/** Pick the representation nearest to the currently drawn angle so that a
 * north crossing is a two-degree change, not a spin around the compass. */
internal fun nearestCourse(last:Float,next:Float):Float {
    val turns=round((last-next)/360f)
    return next+360f*turns
}

internal data class RegionalSegment(val start:WorldPoint,val end:WorldPoint,val measured:Boolean)

/** Geometry is relative to the displayed tile. Distant segments that span
 * the back of the world must never cut through the centre of a local map. */
internal class RegionalTrack(history:Observations, origin:Point?, center:WorldPoint, destination:Point?=null) {
    val legs:List<RegionalSegment>
    val lead:List<WorldPoint>
    val ahead:List<WorldPoint>
    init {
        val fixes=history.samples
        legs=buildList {
            // Keep newest first so the renderer can anchor the first leg
            // to the moving aircraft. An older loop can re-enter this tile.
            for(i in fixes.lastIndex downTo 1) {
                val a=fixes[i]
                val b=fixes[i-1]
                if(a.time-b.time in 1..OBSERVATION_GAP) {
                    val start=a.point.mercator().relativeTo(center)
                    val end=b.point.mercator().relativeTo(center)
                    regionalSegment(start,end,true)?.let { add(it) }
                } else {
                    regionalArc(a.point,b.point,center) { add(it) }
                }
            }
        }
        lead=regionalPath(fixes.firstOrNull()?.point,origin,center)
        ahead=regionalPath(fixes.lastOrNull()?.point,destination,center)
    }
}

private fun regionalPath(start:Point?,end:Point?,center:WorldPoint):List<WorldPoint> {
    if(start==null || end==null || start==end)return emptyList()
    return buildList {
        regionalArc(start,end,center) { segment->
            if(isEmpty())add(segment.start)
            if(last()==segment.start)add(segment.end)
        }
    }
}

// Sample before clipping. Even a gap with both ends off the map can
// cross the tile, and a projected straight line would miss the curve.
private inline fun regionalArc(start:Point,end:Point,center:WorldPoint,emit:(RegionalSegment)->Unit) {
    val steps=ceil(distanceMiles(start,end)/20.0).toInt().coerceAtLeast(1)
    var a=start.mercator().relativeTo(center)
    for(i in 1..steps) {
        val b=greatCircle(start,end,i.toDouble()/steps).mercator().relativeTo(center)
        regionalSegment(a,b,false)?.let(emit)
        a=b
    }
}

private fun regionalSegment(a:WorldPoint,b:WorldPoint,measured:Boolean):RegionalSegment? {
    val edge=REGIONAL_SIDE*.5
    val dx=b.x-a.x
    val dy=b.y-a.y
    if(abs(dx)>WORLD_M/2)return null
    var first=0.0
    var last=1.0
    fun clip(start:Double,delta:Double):Boolean {
        if(delta==0.0)return abs(start)<=edge
        val low=(-edge-start)/delta
        val high=(edge-start)/delta
        first=max(first,min(low,high))
        last=min(last,max(low,high))
        return first<last
    }
    if(!clip(a.x,dx) || !clip(a.y,dy))return null
    fun at(t:Double)=WorldPoint(a.x+t*dx,a.y+t*dy)
    return RegionalSegment(if(first==0.0)a else at(first),if(last==1.0)b else at(last),measured)
}
