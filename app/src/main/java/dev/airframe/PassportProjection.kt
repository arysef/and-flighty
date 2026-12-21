package dev.airframe

import kotlin.math.*

/** A compact printed map. A Miller projection gives high-latitude routes
 * room while keeping New Zealand and the Aleutians inside the paper.
 * Interactive geographic maps have their own projection. */
internal class PassportProjection(private val antarctic:Boolean=false) {
    companion object {
        const val WIDTH=1080f
        const val HEIGHT=584f
        const val SCALE=2.704f
        private const val ORIGIN=506f
    }

    fun x(longitude:Double)=ORIGIN+longitude.toFloat()*SCALE

    fun y(latitude:Double):Float {
        val lat=latitude.coerceIn(-90.0,90.0)
        // Leave a print margin for markers at either pole.
        val limited=if(!antarctic && lat>84.0)84.0+(lat-84.0)*.5 else lat
        val miller=Math.toDegrees(asinh(tan(Math.toRadians(.8*limited))))/.8
        return if(antarctic) HEIGHT/2-2.08f*miller.toFloat() else 377f-2.95f*miller.toFloat()
    }

    /** Inverse of the printed Miller projection, including the small
     * polar cap compression. The bare margins end at the date line. */
    fun location(x:Float,y:Float):Point {
        val miller=if(antarctic)(HEIGHT/2-y)/2.08 else (377-y)/2.95
        val reduced=Math.toDegrees(atan(sinh(Math.toRadians(.8*miller))))/.8
        val lat=if(!antarctic && reduced>84)84+(reduced-84)*2 else reduced
        val lon=((x-ORIGIN)/SCALE).toDouble()
        return Point(lat.coerceIn(-90.0,90.0),lon.coerceIn(-180.0,180.0))
    }

    /** A Pacific trip is two short strokes that continue out to the paper
     * edges. Never join its endpoints across Eurasia. */
    fun stroke(from:Point,to:Point,draw:(start:Boolean,x:Float,y:Float)->Unit) {
        val miles=distanceMiles(from,to)
        val steps=(miles/63+7).coerceIn(12,144)
        val lift=(miles*.00175f).coerceIn(.9f,10f)
        var lon=from.lon
        var last=y(from.lat)
        draw(true,x(lon),last)
        for(i in 1..steps) {
            val part=i.toDouble()/steps
            val at=greatCircle(from,to,part)
            val next=at.lon
            val top=y(at.lat)
            val py=(top-lift*sin(part*PI).toFloat()).coerceIn(5f,HEIGHT-5)
            if(abs(next-lon)>180) {
                val edge=if(lon>next)180.0 else -180.0
                val span=next+2*edge-lon
                val fraction=if(abs(span)<1e-7).5f else ((edge-lon)/span).toFloat().coerceIn(0f,1f)
                val split=last+(py-last)*fraction
                val out=if(edge>0)WIDTH else 0f
                val slope=if(abs(span)<1e-7)0f else ((py-last)/(span.toFloat()*SCALE)).coerceIn(-1.1f,1.1f)
                // Extrapolate the incoming tangent through the side margin.
                // A hard change in slope here reads like an extra way point.
                fun margin(anchor:Float,destination:Float,enter:Boolean) {
                    for(i in 0..7) {
                        val t=(if(enter)7-i else i)/7f
                        val d=(destination-anchor)*t
                        val v=(split+slope*d*(1f-.15f*t)).coerceIn(5f,HEIGHT-5)
                        draw(enter && i==0,anchor+d,v)
                    }
                }
                margin(x(edge),out,false)
                margin(x(-edge),WIDTH-out,true)
            }
            draw(false,x(next),py)
            lon=next
            last=py
        }
    }
}
