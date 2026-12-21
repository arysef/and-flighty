package dev.airframe

import android.graphics.Path
import kotlin.math.*

/** Three batched paths keep the number of Canvas operations small as history grows.
 * Each crossing of the date line terminates at one edge and resumes at the other. */
internal class HeatArcs(heat:PassportHeat,printed:Boolean=false) {
    private val paths=Array(TravelTier.entries.size){Path()}
    operator fun get(tier:TravelTier)=paths[tier.ordinal]
    init {
        for(route in heat.routes) {
            val f=route.row
            val a=f.from.pos?:continue
            val b=f.destination.pos?:continue
            val arc=paths[route.tier.ordinal]
            val length=distanceMiles(a,b)
            val steps=(length/78+6).coerceIn(10,104)
            val bow=if(printed)(length/595f).coerceIn(.9f,9f) else 0f
            var lastX=a.lon.toFloat()
            var lastY=a.lat.toFloat()
            arc.moveTo(lastX,lastY)
            for(i in 1..steps) {
                val part=i.toDouble()/steps
                val at=greatCircle(a,b,part)
                val x=at.lon.toFloat()
                val y=at.lat.toFloat()+bow*sin(part*PI).toFloat()
                if(abs(x-lastX)>180f) {
                    val side=if(x>lastX)-180f else 180f
                    val delta=x+side*2-lastX
                    val midway=if(abs(delta)<.000001f).5f else ((side-lastX)/delta).coerceIn(0f,1f)
                    val edgeY=lastY+(y-lastY)*midway
                    arc.lineTo(side,edgeY)
                    arc.moveTo(-side,edgeY)
                }
                arc.lineTo(x,y)
                lastX=x;lastY=y
            }
        }
    }
}
