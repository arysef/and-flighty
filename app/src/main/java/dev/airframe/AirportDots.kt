package dev.airframe

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.compose.ui.geometry.Offset
import kotlin.math.*

internal fun focusOnAirports(codes:List<Point>):Point? {
    if(codes.isEmpty())return null
    val vector=codes.fold(Vector3(0f,0f,0f)){v,p->v+p.vector()}
    if(vector.length<.01f)return codes.first()
    return vector.position().copy(lat=codes.map{it.lat}.average().coerceIn(-76.0,76.0))
}

internal fun viewportBounds(center:Point,width:Double,height:Double):List<Point> {
    val dx=width / (cos(Math.toRadians(center.lat)).coerceAtLeast(.28))
    if(dx>73 || width<=0 || height<=0 || !dx.isFinite())return emptyList()
    val top=(center.lat+height).coerceAtMost(89.999)
    val bottom=(center.lat-height).coerceAtLeast(-89.999)
    val left=wrapped(center.lon-dx)
    val right=wrapped(center.lon+dx)
    if(left>=right)return emptyList() // never request a near-global box across the dateline
    return listOf(Point(top,left),Point(top,right),Point(bottom,right),Point(bottom,left))
}

/** Mark hit targets while projecting the pins. The hit test uses exactly the last
 * painted frame on both the spherical and equirectangular renderers. */
internal class AirportDots(
    val focus:Point,rows:List<AirportSignal>,personal:Set<String>,
    val factor:Float,private val open:(Airport)->Unit,
    private val changed:(List<Point>)->Unit,
) {
    private class Pin(val port:Airport,val status:Int,val size:Int,val home:Boolean) {
        val pos=port.pos!!
        val vector=pos.vector()
        var x=0f
        var y=0f
    }
    private val all=rows.asSequence().filter{it.port.pos!=null}.map{
        Pin(it.port,it.status,it.size,it.port.code in personal)
    }.sortedWith(compareBy<Pin>{it.home}.thenByDescending{it.size}.thenBy{it.status}).toList()
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
    private val drawn=ArrayList<Pin>(all.size)
    private var tolerance=0f
    private var moved=false
    fun touchMove(){moved=true}
    private fun notify(center:Point,width:Double,height:Double){
        if(moved){
            moved=false
            changed(viewportBounds(center,width,height))
        }
    }
    fun tap(p:Offset):Boolean {
        var nearest=tolerance*tolerance
        var best:Pin?=null
        for(v in drawn) {
            val r=(v.x-p.x)*(v.x-p.x)+(v.y-p.y)*(v.y-p.y)
            if(r<=nearest){nearest=r;best=v}
        }
        if (best==null)return false
        open(best.port)
        return true
    }
    fun globe(c:Canvas,d:Float,basis:Basis,x:Float,y:Float,r:Float,w:Float,h:Float) {
        drawn.clear()
        tolerance=17f*d
        for(v in all) {
            if(v.vector.dot(basis.forward)<.05f)continue
            v.x=x+v.vector.dot(basis.right)*r
            v.y=y-v.vector.dot(basis.up)*r
            if(v.x in -d..(w+d) && v.y in -d..(h+d)) paintPin(c,v,d)
        }
        if(moved) {
            val center=basis.fromScreen((w*.5f-x)/r,(h*.5f-y)/r)?.position()?:basis.center
            notify(center,w*32.0/r,h*32.0/r)
        }
    }
    fun flat(c:Canvas,d:Float,x:Float,y:Float,fx:Float,fy:Float,w:Float,h:Float) {
        drawn.clear()
        tolerance=17f*d
        for(v in all) {
            v.x=x+wrapped(v.pos.lon-focus.lon).toFloat()*fx
            v.y=y-(v.pos.lat-focus.lat).toFloat()*fy
            if(v.x in -d..(w+d) && v.y in -d..(h+d)) paintPin(c,v,d)
        }
        if(moved)notify(Point((focus.lat+(y-h*.5f)/fy).coerceIn(-89.0,89.0),
            wrapped(focus.lon+(w*.5f-x)/fx)),w*.56/fy,h*.56/fy)
    }
    private fun paintPin(c:Canvas,v:Pin,d:Float) {
        drawn.add(v)
        val radius=d*when { v.home -> 5.4f;v.size==1->3.6f;v.size==2->2.7f;else->4.25f }
        paint.color=0x57071021
        c.drawCircle(v.x,v.y+.64f*d,radius+2.2f*d,paint)
        paint.color=if(v.home)0xffb5a4ff.toInt() else Color.WHITE
        c.drawCircle(v.x,v.y,radius+(if(v.home)2.1f else 1.04f)*d,paint)
        paint.color=when(v.status) {
            0->0xff23c680.toInt()
            1->0xffffae21.toInt()
            2->0xffff4d3b.toInt()
            3,4->0xffb82863.toInt()
            else->0xff9195a0.toInt()
        }
        c.drawCircle(v.x,v.y,radius,paint)
    }
}
