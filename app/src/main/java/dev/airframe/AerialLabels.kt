package dev.airframe

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import kotlin.math.*

/** Offset in projected metres from the terrain square. Airports sort last. */
internal class AerialPlace(val x:Float,val y:Float,val name:String,val population:Int)

/** Keep the geographic anchor exact. Text can move to another side of the dot
 * to avoid the course, reported aircraft, controls or a more prominent town. */
internal class AerialLabels {
    private val ink=Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeJoin=Paint.Join.ROUND }
    private val medium=Typeface.create("sans-serif-medium",Typeface.NORMAL)
    private val bold=Typeface.create("sans-serif",Typeface.BOLD)
    private val rect=RectF()
    private var anchors=HashMap<AerialPlace,Int>()
    private var next=HashMap<AerialPlace,Int>()
    private val widths=HashMap<AerialPlace,Float>()
    private var old:List<AerialPlace>?=null
    private var lastDensity=0f
    private val centers=FloatArray(34)

    fun draw(c:Canvas,places:List<AerialPlace>,x:Float,y:Float,scale:Float,
        w:Float,h:Float,dp:Float,zoom:Float,busy:MutableList<RectF>,captions:(()->Unit)?=null) {
        if(old!==places || lastDensity!=dp) {
            old=places
            lastDensity=dp
            widths.clear()
            anchors.clear()
        }
        next.clear()
        val p=ink
        val limit=(w*h/(dp*dp*20200f)).roundToInt().coerceIn(4,17)
        var titled=false
        for(place in places) {
            if(!titled && place.population<65_000) {
                captions?.invoke()
                titled=true
            }
            if(next.size>=limit)break
            val port=place.population<0
            if(port && next.size>=3 && zoom<1.28f)break
            val cx=x+place.x*scale
            val cy=y+place.y*scale
            if(cx<6*dp || cx>w-6*dp || cy<6*dp || cy>h-6*dp)continue
            val major=place.population>=65_000
            // Leave room for settlements outside a dense conurbation.
            if(!major && next.isNotEmpty() && (0 until next.size).any { i->
                val dx=abs(centers[2*i]-cx)
                val dy=abs(centers[2*i+1]-cy)
                dx<80f*dp && dy<55f*dp
            })continue
            val size=when{
                port->11.5f
                place.population>=300_000->18f
                major->16.3f
                place.population>=12_000->14.7f
                else->13.4f
            }
            p.typeface=if(major)bold else medium
            p.textSize=size*dp
            val length=widths.getOrPut(place){p.measureText(place.name)}
            val space=(size*.55f+3f)*dp
            val spacing=6f*dp
            val preferred=anchors[place] ?: 0
            for(k in 0..3) {
                val side=when(k){0->preferred;preferred->0;else->k}
                val left=when(side) {
                    0->cx+spacing
                    1->cx-spacing-length
                    else->cx-length*.5f
                }
                val mid=when(side){
                    2->cy-space-3f*dp
                    3->cy+space+3f*dp
                    else->cy
                }
                rect.set(min(cx-4f*dp,left-6f*dp),min(cy-4f*dp,mid-space),
                    max(cx+4f*dp,left+length+6f*dp),max(cy+4f*dp,mid+space))
                if(rect.left<0 || rect.right>w || rect.top<0 || rect.bottom>h ||
                    busy.any{RectF.intersects(it,rect)})continue
                centers[2*next.size]=cx
                centers[2*next.size+1]=cy
                next[place]=side
                busy.add(RectF(rect))
                val baseline=mid-(p.ascent()+p.descent())*.5f
                p.style=Paint.Style.STROKE
                p.color=0xca0c1823.toInt()
                p.strokeWidth=(if(major)3.7f else 3.2f)*dp
                c.drawText(place.name,left,baseline,p)
                c.drawCircle(cx,cy,1.7f*dp,p)
                p.style=Paint.Style.FILL
                p.color=if(port)0xffb7e1ff.toInt() else 0xfffcffff.toInt()
                c.drawText(place.name,left,baseline,p)
                c.drawCircle(cx,cy,1.7f*dp,p)
                break
            }
        }
        if(!titled)captions?.invoke()
        val swap=anchors
        anchors=next
        next=swap
    }
}
