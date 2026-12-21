package dev.airframe

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import kotlin.math.hypot

/** Pre-project once per observation, and use the map's own transform during a drag. */
internal class TrafficPainter {
    // Record the symbols that survived clipping and collision detection. A
    // hidden aircraft or an expired batch must not continue to receive taps.
    private val targets=ArrayList<Pair<RectF,TrafficPoint>>()
    fun clearTargets()=targets.clear()
    fun hit(x:Float,y:Float,dp:Float,layer:TrafficLayer?):TrafficPoint? {
        if(layer==null || !layer.enabled)return null
        fun distance(box:RectF)=hypot(x-box.centerX(),y-box.centerY())
        val (box,point)=targets.firstOrNull{it.first.contains(x,y)}
            ?: targets.minByOrNull{distance(it.first)} ?: return null
        if(!box.contains(x,y) && distance(box)>20f*dp)return null
        return TrafficSelection(point.call,point.tail).identify(layer.points)
    }

    private val aircraft=planePath
    private val medium=Typeface.create("sans-serif-medium",Typeface.NORMAL)
    private val bold=Typeface.create("sans-serif",Typeface.BOLD)
    private val pen=Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface=bold
        strokeJoin=Paint.Join.ROUND
        textAlign=Paint.Align.CENTER
    }
    private val shown=ArrayList<String>(5)
    internal val drawnCount get()=shown.size
    internal var labelCount=0
        private set
    private var previous:List<TrafficPoint>?=null
    private var lastFocus:String?=null
    private var origin:WorldPoint?=null
    private var fixes:List<Pair<TrafficPoint,WorldPoint>> = emptyList()

    fun draw(c:Canvas,dp:Float,w:Float,h:Float,layer:TrafficLayer?,center:WorldPoint,x:Float,y:Float,scale:Float,
        occupied:MutableList<RectF>,showName:Boolean=true,compact:Boolean=false,taxiPosition:WorldPoint?=null) {
        clearTargets()
        labelCount=0
        if(layer==null || !layer.enabled || layer.points.isEmpty()) {
            shown.clear()
            previous=null
            fixes=emptyList()
            return
        }
        if(previous!=layer.points || origin!=center || lastFocus!=layer.focus){
            lastFocus=layer.focus
            previous=layer.points
            origin=center
            val ordered=if(!compact)layer.points else layer.points
                .filter{(!it.ground || layer.area.milesNM==9) && it.fix.track!=null || it.call==layer.focus}
                .sortedWith(compareBy({it.journey==null},{it.call !in shown}))
            fixes=ordered.map{it to it.fix.point.mercator().relativeTo(center)}
        }
        shown.clear()
        val focus=layer.focus
        val p=pen
        val tall=h>w*1.18f
        val limit=if(tall)4 else if(h<285f*dp)2 else 3
        val names=if(!compact)5 else if(tall)3 else if(h<275f*dp)1 else 2
        for(i in -1 until fixes.size) {
            val entry=if(i<0)focus?.let{call->fixes.firstOrNull{it.first.call==call}}?:continue else fixes[i]
            val a=entry.first
            val active=i<0
            if(!active && a.call==focus)continue
            val taxi=layer.taxi?.takeIf{active && it.last.call==a.call}
            val at=if(taxi!=null && taxiPosition!=null)taxiPosition else entry.second
            val track=taxi?.heading ?: a.fix.track
            val tx=x+at.x.toFloat()*scale
            val ty=y-at.y.toFloat()*scale
            if(tx !in 0f..w || ty !in 0f..h)continue
            val r=dp*(if(active)16f else if(a.fix.track==null)6f else 9f)
            val box=RectF(tx-r,ty-r,tx+r,ty+r)
            if(!active && compact) {
                if(shown.size>=limit)break
                box.inset(-3*dp,-3*dp)
                if(box.left<2*dp || box.right>w-2*dp || box.top<0 || box.bottom>h)continue
                if(targets.any{hypot(it.first.centerX()-tx,it.first.centerY()-ty)<61f*dp})continue
            }
            if(!active && occupied.any{RectF.intersects(it,box)})continue
            shown.add(a.call)
            occupied.add(box)
            targets.add(box to a)
            val color=if(taxi!=null)0xfff4faff.toInt() else if(active)0xff75dfff.toInt() else if(compact)0xe1edf3f5.toInt() else if(a.ground)0xff9cfbd5.toInt() else 0xfff3f9ff.toInt()
            if(active){
                p.style=Paint.Style.FILL
                p.color=if(taxi!=null)0xc51163b4.toInt() else 0xb50e436b.toInt()
                c.drawCircle(tx,ty,17f*dp,p)
                p.style=Paint.Style.STROKE
                p.strokeWidth=1.35f*dp
                p.color=color;c.drawCircle(tx,ty,17f*dp,p)
            }
            if(track==null) {
                p.style=Paint.Style.FILL
                p.color=0xed0a1a29.toInt()
                c.drawCircle(tx,ty,r*.8f,p)
                p.color=color
                c.drawCircle(tx,ty,r*.54f,p)
            } else {
                c.save()
                c.translate(tx,ty);c.rotate(track.toFloat())
                val size=if(active).83f else if(compact).48f else if(a.ground).53f else .6f
                c.scale(dp*size,dp*size)
                p.style=Paint.Style.STROKE
                p.strokeWidth=if(active)2.6f else if(compact)3.1f else 3.5f
                p.color=0xeb0c1d32.toInt()
                c.drawPath(aircraft,p)
                p.style=Paint.Style.FILL
                p.color=color;c.drawPath(aircraft,p)
                c.restore()
            }
            val route=a.journey
            if(showName && taxi==null && (active || route!=null && labelCount<names)){
                p.style=Paint.Style.FILL
                p.textAlign=Paint.Align.CENTER
                p.typeface=if(compact && !active)medium else bold
                p.textSize=(if(active)12.5f else if(compact)12f else 11.5f)*dp
                val title=route?.label?:a.call
                val mark=route?.carrier?.let{layer.marks[it]}
                val reserve=if(mark==null)0f else 16f*dp
                val half=(p.measureText(title)+reserve)/2+6*dp
                if(w<half*2+4*dp)continue
                val align=tx.coerceIn(half+4*dp,w-half-4*dp)
                val height=(if(compact)10.75f else 10f)*dp
                val distance=(if(active)31f else 25f)*dp
                for(side in (if(compact && !active)0 else 2)..3) {
                    val mid=when(side){0->tx+half+14*dp;1->tx-half-14*dp;else->align}
                    val cy=when(side){2->ty+distance;3->ty-distance;else->ty}
                    val label=RectF(mid-half,cy-height,mid+half,cy+height)
                    if(label.left<3*dp || label.right>w-3*dp || label.top<3*dp || label.bottom>h-3*dp ||
                        occupied.any{RectF.intersects(it,label)})continue
                    p.color=if(active)0xf210527d.toInt() else if(compact)0xdb23272a.toInt() else 0xed212935.toInt()
                    c.drawRoundRect(label,6*dp,6*dp,p)
                    p.color=0xfff6f8fa.toInt()
                    if(mark!=null){
                        val x=label.left+5*dp
                        p.isFilterBitmap=true
                        c.drawBitmap(mark,null,RectF(x,cy-6.5f*dp,x+13*dp,cy+6.5f*dp),p)
                    }
                    c.drawText(title,mid+reserve*.5f,cy-(p.ascent()+p.descent())*.5f,p)
                    labelCount++
                    occupied.add(label)
                    targets.add(label to a)
                    break
                }
            }
        }
    }
}
