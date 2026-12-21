package dev.airframe

import kotlin.math.*

// The preview can place a city where an airport tag will be in full
// screen. Clear that space first. Cities common to both maps use the
// continuous fraction and never disappear.
internal fun cityProgress(travel:Float) = mapFade(travel*2.45f)
internal fun previewOnlyCity(progress:Float) = 1f-mapFade(progress/.35f)
internal fun expandedOnlyCity(progress:Float) = mapFade((progress-.35f)/.65f)

internal fun mapFade(fraction:Float):Float {
    val t=fraction.coerceIn(0f,1f)
    return t*t*(3f-2f*t)
}

// A constant percentage change in scale takes the same thumb travel at
// every zoom level. Keep the fade at a comparable distance on each tier.
internal fun placeVisibility(scale:Float,minimum:Float,population:Int,endpoint:Boolean):Float {
    val start=max(minimum,when {
        endpoint || population>=5_000_000 -> .57f
        population>=1_900_000 -> .73f
        population>=780_000 -> 1.25f
        population>=220_000 -> 1.85f
        else -> 3f
    })
    if(scale<=start)return 0f
    if(scale>=1.091f*start)return 1f
    return mapFade((scale-start)/(.091f*start))
}

/** A compact count of projected route samples and airport dots. Prepare it
 * for the final pose once, so changing line lengths never make text flutter.
 * The prefix sums keep placement independent of the number of flights. */
internal class GlobeTitles(
    val pose:GlobePose, val dp:Float, val rest:Float, val bottom:Float, ink:TransitNetwork,
) {
    private val basis=Basis(pose.center)
    private val cell=4f*dp
    private val nx=ceil(pose.width/cell).toInt()
    private val ny=ceil(bottom/cell).toInt().coerceAtLeast(1)
    private val stride=nx+1
    private val cells=IntArray(stride*(ny+1))
    private fun x(p:Vector3)=pose.x+pose.r*p.dot(basis.right)
    private fun y(p:Vector3)=pose.y-pose.r*p.dot(basis.up)
    private fun mark(v:Vector3,importance:Int) {
        if(v.dot(basis.forward)<0f)return
        val x=floor(x(v)/cell).toInt()
        val y=floor(y(v)/cell).toInt()
        if(x in 0 until nx && y in 0 until ny) {
            val index=(y+1)*stride+x+1
            cells[index]=max(cells[index],importance)
        }
    }
    init {
        for(s in ink.strokes)for(v in s.points)mark(v,1+s.tier.ordinal)
        for(a in ink.airports)mark(a.normal,12)
        for(y in 1..ny){
            var sum=0
            for(x in 1..nx) {
                val i=y*stride+x
                sum+=cells[i]
                cells[i]=sum+cells[i-stride]
            }
        }
    }

    fun shift(v:Vector3,span:Float,height:Float,water:Boolean,atX:Float=x(v),atY:Float=y(v)):Float {
        val margin=span+(if(water)12f else 6f)*dp
        if(margin*2>=pose.width || v.dot(basis.forward)<.155f)return 0f
        // Fade out the adjustment as a pan or zoom takes the label far
        // from its reference position. Starting a pan must not snap it back.
        val proximity=(1f-hypot(atX-x(v),atY-y(v))/(116f*dp)).coerceIn(0f,1f)
        if(proximity==0f)return 0f
        val cx=x(v).coerceIn(margin,pose.width-margin)
        val base=y(v)-(if(water)0f else titleLift(pose.r/pose.width)*dp)
        val a=floor((cx-span-2*dp)/cell).toInt().coerceIn(0,nx)
        val b=ceil((cx+span+2*dp)/cell).toInt().coerceIn(0,nx)
        var best=Float.MAX_VALUE
        var offset=0f
        // Prefer a little more open ocean below a track and raise a
        // continent slightly above a busy corridor. Never cross the sheet.
        for(i in 0..(if(water)11 else 7)) {
            val by=(if(water)i else -i)*3*dp
            val start=base+by-height/2-2*dp
            val end=base+by+height/2+2*dp
            if(start<32*dp || end>bottom || if(base<rest)end>rest-3*dp else start<rest+5*dp)continue
            val top=floor(start/cell).toInt()*stride
            val low=ceil(end/cell).toInt()*stride
            val count=cells[low+b]-cells[low+a]-cells[top+b]+cells[top+a]
            val cost=count+.25f*i
            if(cost<best){offset=by;best=cost}
            if(count==0)break
        }
        return offset*proximity
    }
}

internal fun titleLift(ratio:Float)=2f+14f*((1f-ratio)/.35f).coerceIn(0f,1f)

/** The last visible frame of the network follows the tab, including a
 * partially drawn pass interrupted by a fast second selection. */
internal class TransitLayer(val ink:TransitNetwork) {
    var drawn=0f
    var titles:GlobeTitles?=null
    fun plan(pose:GlobePose,dp:Float,rest:Float,bottom:Float):GlobeTitles {
        val old=titles
        if(old!=null && old.pose==pose && old.dp==dp && old.rest==rest && old.bottom==bottom)return old
        return GlobeTitles(pose,dp,rest,bottom,ink).also{titles=it}
    }
}
