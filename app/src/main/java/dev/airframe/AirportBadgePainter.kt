package dev.airframe

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import kotlin.math.min
import kotlin.math.roundToInt

/** One station badge for the globe and the regional map. Reserve its actual
 * bounds before drawing secondary names. Keep the side on a moving map until
 * a control, the route or the primary aircraft needs that space. */
internal class AirportBadgePainter {
    private val p=Paint(Paint.ANTI_ALIAS_FLAG).apply{
        textAlign=Paint.Align.CENTER
        strokeCap=Paint.Cap.ROUND
    }
    private val medium=Typeface.create("sans-serif-medium",Typeface.NORMAL)
    private val bold=Typeface.create("sans-serif",Typeface.BOLD)
    private val placements=HashMap<String,Int>()

    fun draw(
        c:Canvas,port:Airport,x:Float,y:Float,d:Float,widthPx:Float,visibleHeight:Float,
        busy:MutableList<RectF>,full:Boolean,detailed:Boolean,regional:Boolean=false,coveringPlane:Boolean=false,opacity:Float=1f,
    ):Boolean {
        fun tint(color:Int) {
            p.color=color
            if(opacity<1f)p.alpha=(p.alpha*opacity).roundToInt()
        }
        if(regional && (x<6*d || x>widthPx-6*d || y<6*d || y>visibleHeight-6*d))return false
        val pad=8f*d
        val limit=widthPx-2*pad
        val h=25f*d
        val top=if(regional)pad else if(full)83f*d else 39f*d
        val city=if(detailed)port.city.takeIf{it.length in 1..20 && !it.equals(port.code,true)} else null
        p.textSize=12.5f*d
        p.letterSpacing=0f
        p.typeface=bold
        val codeSpan=p.measureText(port.code)
        p.typeface=medium
        val nameSpan=city?.let{p.measureText(it)+5f*d}?:0f
        val box=RectF()
        val last=if(regional)placements[port.code] else null
        for(k in (if(city==null)0 else 1) downTo 0){
            val name=k*nameSpan
            val width=name+codeSpan+14f*d
            if(width>min(limit,156f*d))continue
            val attempts=if(regional)6 else 4
            for(step in 0 until attempts) {
                val i=when{last==null->step;step==0->last;step==last->0;else->step}
                val edgeGap=when(i/2){0->9f;1->19f;else->29f}*d
                val by=if(i%2==0)y-h-edgeGap else y+edgeGap
                if(by<top || by+h>visibleHeight-(if(regional)6f else if(full)70f else 38f)*d)continue
                val right=when {
                    regional->widthPx-pad
                    !full && by+h>visibleHeight-94f*d ->widthPx-212f*d
                    !full && by<194f*d ->widthPx-59f*d
                    else ->widthPx-pad
                }
                if(right<width+pad || x>right+9*d)continue
                val left=(x-width*.5f).coerceIn(pad,right-width)
                box.set(left,by,left+width,by+h)
                if(busy.any{RectF.intersects(it,box)})continue
                if(regional)placements[port.code]=i
                val r=7.2f*d
                val anchor=x.coerceIn(left+r,left+width-r)
                val edge=if(by<y)by+h else by
                tint(0xff308bff.toInt())
                p.strokeWidth=1.75f*d
                if(!regional || !coveringPlane)c.drawLine(x,y,anchor,edge,p)
                tint(0x43020d20)
                c.drawRoundRect(left-d,by,left+width+d,by+h+2*d,r,r,p)
                tint(0xff116fdd.toInt())
                c.drawRoundRect(box,r,r,p)
                val start=left+7f*d
                val baseline=by+h*.5f-(p.descent()+p.ascent())*.5f
                if(k==1) {
                    tint(0xffe8f5ff.toInt())
                    c.drawText(city!!,start+(name-5f*d)*.5f,baseline,p)
                }
                tint(Color.WHITE)
                p.typeface=bold
                c.drawText(port.code,start+name+codeSpan*.5f,baseline,p)
                if(regional && !coveringPlane){
                    tint(0xfff5fbff.toInt())
                    c.drawCircle(x,y,5.1f*d,p)
                    tint(0xff087fff.toInt())
                    c.drawCircle(x,y,3.5f*d,p)
                }
                box.inset(-2f*d,-2f*d)
                busy.add(box)
                busy.add(RectF(x-6*d,y-6*d,x+6*d,y+6*d))
                return true
            }
        }
        return false
    }
}
