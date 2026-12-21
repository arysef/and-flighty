package dev.airframe

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Padded controls and geographic labels use the same display edges.
 * The reserved rectangles are in dp, including a horizontal camera cutout. */
internal data class MapSides(val left:Float=0f,val right:Float=0f,val across:Boolean=false,val rtl:Boolean=false) {
    inline fun control(end:Boolean,width:Float,span:Float,bottom:Float,block:(Float,Float,Float,Float)->Unit) {
        if(end!=rtl)block(width-right-span,0f,width,bottom)
        else block(0f,0f,left+span,bottom)
    }
    val groupWidth get()=if(across)152f else 57f
    val groupHeight get()=if(across)58f else 153f
}

/** All distances here are in dp. Keep the fit independent of the card's
 * animated edge, so the view does not jump beneath a finger during a pull. */
internal class FlatViewport(
    val width:Float, val height:Float, val bar:Float,
    val home:Boolean=false, val detail:Boolean=false, val full:Boolean=false,
    val position:Boolean=false, val sample:Boolean=false, val font:Float=1f,
    val topInfo:Boolean=false, val navbar:Float=0f, val portraits:Boolean=false,val sides:MapSides=MapSides(),
) {
    data class Box(val left:Float,val top:Float,val right:Float,val bottom:Float) {
        fun overlaps(other:Box) = right>other.left && left<other.right && top<other.bottom && bottom>other.top
        val x get()=(left+right)*.5f
        val y get()=(top+bottom)*.5f
    }
    private val occupied=ArrayList<Box>()
    private val extra=(font.coerceIn(1f,1.6f)-1f)
    val lowerSpace=when {
        full -> navbar+if(position)132f else 84f
        detail -> 64f+16f*extra
        home && position -> 48f+14f*extra
        else -> 6f
    }
    init {
        if(home)sides.control(true,width,sides.groupWidth,bar+sides.groupHeight,::occupy)
        else if(detail)sides.control(true,width,57f,bar+153f,::occupy)
        if(home && sample)sides.control(false,width,116f+62f*extra,bar+49f+14f*extra,::occupy)
        if(topInfo)occupy(41f,bar,width-47f,bar+55f)
        if(detail)occupy(width-188f-80f*extra,height-lowerSpace,width,height)
        if((home||detail) && position)occupy(0f,height-48f-14f*extra,163f+68f*extra,height)
        if(full) {
            sides.control(false,width,68f,bar+64f,::occupy)
            sides.control(true,width,68f,bar+162f,::occupy)
            occupy(0f,height-lowerSpace,width,height)
        }
    }

    fun occupy(left:Float, top:Float, right:Float, bottom:Float) {
        occupied.add(Box(left,top,right,bottom))
    }
    fun blocked(x:Float,y:Float,halfWidth:Float,halfHeight:Float):Boolean {
        val region=Box(x-halfWidth,y-halfHeight,x+halfWidth,y+halfHeight)
        return region.left<sides.left+4f || region.right>width-sides.right-4f || region.top<bar+2f ||
            region.bottom>height-4f || occupied.any{it.overlaps(region)}
    }
    fun station(x:Float,y:Float,span:Float=22f):Box? {
        if(x !in 0f..width || y !in bar..height || width<2*span+10f)return null
        // The side opposite the route is tried after the shorter vertical leaders.
        // Never clamp an offscreen marker into view or paint over another label.
        val side=if(x<width/2)-1f else 1f
        for(i in 0..11) {
            val dx=when(i){
                0,1,10,11->0f
                2,3 -> (span+11f)*side
                4,5 -> (span+11f)*-side
                6,7 -> (span+11f)*side
                else -> (span+11f)*-side
            }
            val dy=when(i){
                0,6,8->25f
                1,7,9->-25f
                10->20f
                11->-20f
                2,4->0f
                else->if(y>height/2)-8f else 8f
            }
            val px=(x+dx).coerceIn(span+5f,width-span-5f)
            val py=y+dy
            if(abs(px-x)<span+8f && abs(py-y)<19.9f)continue
            if(blocked(px,py,span+1.5f,13.5f))continue
            occupy(px-span-2f,py-14f,px+span+2f,py+14f)
            return Box(px-span,py-12f,px+span,py+12f)
        }
        return null
    }

    // A marker can sit in the gap between the sample or offline badge and
    // the position source. Prioritize a visible endpoint over a large arc.
    private val leading=if(home && (sample && position && height<214f || portraits && width>=316f))72f else 47f
    private val trailing=if(home||detail)84f else 50f
    val leftMargin=sides.left+if(sides.rtl)trailing else leading
    val rightMargin=sides.right+if(sides.rtl)leading else trailing
    val centerX get()=(width+leftMargin-rightMargin)*.5f
    val routeWidth get()=max(55f,width-leftMargin-rightMargin)
    val firstY=when {
        topInfo -> bar+67f
        home && sample -> bar+if(height<214f && position)54f+14f*extra else 66f+14f*extra
        full -> bar+74f
        else -> bar+31f
    }
    val lastY=max(firstY+10f,height-lowerSpace-14f)
    val centerY=min((firstY+lastY)*.5f,(height-14f).coerceAtLeast(0f))
    val routeHeight get()=max(10f,lastY-firstY)
}
