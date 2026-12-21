package dev.airframe

import java.io.InputStream
import kotlin.math.*

/** The outline can have more than one pier. Never bridge the gaps between them. */
internal fun Terminal.nearWall(p:WorldPoint,center:WorldPoint,meters:Double):Boolean {
    val scale=cos(Math.toRadians(center.geographic().lat)).coerceAtLeast(.08)
    val radius=meters/scale
    fun near(ring:List<WorldPoint>):Boolean {
        if(ring.size<3)return false
        var a=ring.last()
        for(b in ring){
            val dx=b.x-a.x
            val dy=b.y-a.y
            val len=dx*dx+dy*dy
            val t=if(len<.0001)0.0 else (((p.x-a.x)*dx+(p.y-a.y)*dy)/len).coerceIn(0.0,1.0)
            if(hypot(p.x-a.x-t*dx,p.y-a.y-t*dy)<=radius)return true
            a=b
        }
        return false
    }
    return near(outline) || annexes.any { near(it) }
}

internal data class ParkingStand(
    val building:Terminal,val ref:String,val nose:WorldPoint,val apron:WorldPoint,
) {
    val center=WorldPoint((nose.x+apron.x)/2,(nose.y+apron.y)/2)
}

/** Independently reviewed aircraft parking geometry. Membership, location and
 * label have to agree. A caller can never insert a stand in the gate index. */
internal class StandAtlas(open:(String)->InputStream) {
    private val rows=open("stands.tsv").bufferedReader().useLines { lines ->
        lines.drop(1).map{it.split('\t')}.filter{it.size==8}.groupBy{it.first()}
    }
    fun applyTo(map:FieldLayout):FieldLayout {
        val rows=rows[map.airport.code] ?: return map
        val scale=cos(Math.toRadians(map.airport.pos!!.lat))
        val layer=rows.mapNotNull{row->
            val terminal=map.terminal(row[1]) ?:return@mapNotNull null
            fun at(i:Int):WorldPoint? {
                val lat=row[i].toIntOrNull() ?: return null
                val lon=row[i+1].toIntOrNull() ?: return null
                if(lat !in -84000000..84000000 || lon !in -180000000..180000000)return null
                return Point(lat/1e6,lon/1e6).mercator().relativeTo(map.center)
            }
            val nose=at(4) ?: return@mapNotNull null
            val apron=at(6) ?: return@mapNotNull null
            if(row[2].isBlank() || hypot(nose.x,nose.y)*scale>4000.0 ||
                hypot(nose.x-apron.x,nose.y-apron.y)*scale !in 20.0..145.0 ||
                !terminal.nearWall(nose,map.center,38.0))return@mapNotNull null
            ParkingStand(terminal,row[2],nose,apron)
        }
        return if(layer.isEmpty())map else map.copy(parking=layer)
    }
}
