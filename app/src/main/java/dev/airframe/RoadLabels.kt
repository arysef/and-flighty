package dev.airframe

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import kotlin.math.*

internal class RoadNumber(val x:Float,val y:Float,val name:String)

/** Evenly spaced positions on named major roads. Project and filter once
 * when preparing a square. Never infer a highway system from its number. */
internal fun roadNumbers(cells:List<RegionCell>,center:WorldPoint,side:Int):List<RoadNumber> {
    val out=ArrayList<RoadNumber>()
    val seen=hashSetOf<Triple<String,Int,Int>>()
    val radius=side*.51
    for(cell in cells)for(line in cell.lines) {
        if(line.kind!=REGION_HIGHWAY || line.route.isBlank())continue
        val points=line.points
        var next=3600.0
        var start=WorldPoint(points[0],points[1]).relativeTo(center)
        for(i in 2 until points.size step 2){
            val end=WorldPoint(points[i],points[i+1]).relativeTo(center)
            val length=hypot(end.x-start.x,end.y-start.y)
            if(length>WORLD_M/2){start=end;next=3600.0;continue}
            while(next<=length && length>0.0){
                val fraction=next/length
                val x=start.x+(end.x-start.x)*fraction
                val y=start.y+(end.y-start.y)*fraction
                if(abs(x)<=radius && abs(y)<=radius &&
                    seen.add(Triple(line.route,(x/6800).roundToInt(),(y/6800).roundToInt())))
                    out.add(RoadNumber(x.toFloat(),-y.toFloat(),line.route))
                next+=12_000
            }
            next-=length
            start=end
        }
    }
    return out.sortedBy{abs(it.x)+abs(it.y)}
}

/** Small unclassified route markers get the final choice of free space.
 * Retain their anchors during a pan while higher-priority labels allow it. */
internal class RoadLabels {
    private val ink=Paint(Paint.ANTI_ALIAS_FLAG).apply{
        typeface=Typeface.create("sans-serif-medium",Typeface.BOLD)
        textAlign=Paint.Align.CENTER
    }
    private var last=ArrayList<RoadNumber>(4)
    private var shown=ArrayList<RoadNumber>(4)
    private var source:List<RoadNumber>?=null
    private val bounds=RectF()

    fun draw(c:Canvas,roads:List<RoadNumber>,x:Float,y:Float,scale:Float,
             w:Float,h:Float,dp:Float,busy:MutableList<RectF>){
        if(roads!==source){last.clear();source=roads}
        val count=(w*h/(dp*dp*60000)).roundToInt().coerceIn(1,4)
        shown.clear()
        val p=ink
        p.textSize=9.4f*dp
        val baseline=-(p.ascent()+p.descent())*.5f
        val half=7.2f*dp
        val inset=5f*dp
        fun place(item:RoadNumber){
            val cx=x+item.x*scale
            val cy=y+item.y*scale
            if(cx<inset || cy<inset || cx>w-inset || cy>h-inset)return
            for(prior in shown) {
                if(prior.name==item.name || hypot(prior.x-item.x,prior.y-item.y)*scale<93f*dp)return
            }
            val radius=max(half,p.measureText(item.name)*.5f+3.2f*dp)
            bounds.set(cx-radius-inset,cy-half-inset,cx+radius+inset,cy+half+inset)
            if(bounds.left<0 || bounds.right>w || bounds.top<0 || bounds.bottom>h ||
                busy.any{RectF.intersects(it,bounds)})return
            busy.add(RectF(bounds))
            shown.add(item)
            bounds.inset(inset,inset)
            p.color=0xc4213344.toInt()
            p.style=Paint.Style.STROKE
            p.strokeWidth=1.8f*dp
            c.drawRoundRect(bounds,half,half,p)
            p.style=Paint.Style.FILL
            p.color=0xf3f7fbff.toInt()
            c.drawRoundRect(bounds,half,half,p)
            p.color=0xff1f3243.toInt()
            c.drawText(item.name,cx,cy+baseline,p)
        }
        for(item in last)if(shown.size<count)place(item)
        for(item in roads){if(shown.size==count)break;place(item)}
        val tmp=last;last=shown;shown=tmp
    }
}
