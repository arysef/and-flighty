package dev.airframe

import java.io.InputStream
import kotlin.math.*

/** Standalone ODbL layer. Resolve positions from the source coordinates,
 * even when an online airport reference point is slightly different.
 * Keep this layer independent from the account's terminal database. */
internal class PassengerMap(open:(String)->InputStream) {
    private val rows=AirportTable("terminals",open)
    val edition:String
    init {
        val header=rows.header.split('\t')
        require(header.size==4 && header[0]=="# OpenStreetMap contributors" && header[1]=="ODbL 1.0")
        edition=minOf(header[2],header[3]).take(10)
    }

    fun supplement(field:FieldLayout):FieldLayout {
        if(field.terminals.isNotEmpty())return field
        val line=rows[field.airport.code]?:return field
        val values=line.split('\t')
        if(values.size<4)return field
        val lon=values[1].toIntOrNull()?:return field
        val lat=values[2].toIntOrNull()?:return field
        val source=Point(lat/1e6,lon/1e6)
        val anchor=source.mercator().relativeTo(field.center)
        val correction=cos(Math.toRadians(source.lat))
        // Do not transplant gates to another airfield after an IATA reassignment.
        if(abs(source.lat)>84 || abs(source.lon)>180 || hypot(anchor.x,anchor.y)*correction>3000)return field

        fun point(pair:String):WorldPoint? {
            val x=pair.substringBefore(',').toIntOrNull()?:return null
            val y=pair.substringAfter(',',"").toIntOrNull()?:return null
            if(x !in -700000..700000 || y !in -80000..80000)return null
            val p=Point((lat+y)/1e6,wrapped((lon+x)/1e6)).mercator().relativeTo(field.center)
            return p.takeIf{hypot(it.x-anchor.x,it.y-anchor.y)*correction<=8400}
        }
        val terminals=ArrayList<Terminal>()
        for(group in values.drop(3)){
            val parts=group.split('|')
            if(parts.size!=3 || parts[0].length>60)continue
            val polygons=parts[1].split('/').mapNotNull{path->
                if(path.isBlank())return@mapNotNull null
                val shape=ArrayList<WorldPoint>()
                for(pt in path.split(' '))shape.add(point(pt)?:return@mapNotNull null)
                shape.takeIf{it.size>=3}
            }
            val gates=parts[2].split(' ').mapNotNull{token->
                val tag=token.substringBefore(':')
                val place=point(token.substringAfter(':',""))?:return@mapNotNull null
                if(tag.length !in 1..9 || !tag.all{it in 'A'..'Z' || it in '0'..'9'})return@mapNotNull null
                PierGate(tag,place)
            }
            if(gates.isNotEmpty() || polygons.isNotEmpty())
                terminals+=Terminal(parts[0],polygons.firstOrNull().orEmpty(),gates,polygons.drop(1))
        }
        return if(terminals.isEmpty())field else field.copy(terminals=terminals,communityEdition=edition)
    }
}
