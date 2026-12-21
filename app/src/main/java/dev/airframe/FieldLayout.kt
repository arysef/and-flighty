package dev.airframe

import dev.airframe.wire.Wire.*
import java.io.InputStream
import java.util.Locale
import kotlin.math.*

/** Web Mercator metres, north up. Keep all distances relative to the field to avoid float jitter. */
internal const val WORLD_M = 40075016.68557849
internal data class WorldPoint(val x:Double, val y:Double) {
    fun relativeTo(center:WorldPoint) = WorldPoint(
        (x-center.x).let { it - round(it/WORLD_M)*WORLD_M },y-center.y)
    fun geographic():Point = Point(
        Math.toDegrees(atan(sinh(y*2*PI/WORLD_M))),
        ((x/WORLD_M*360 + 540) % 360)-180)
}
internal fun Point.mercator()=WorldPoint(lon/360*WORLD_M,
    asinh(tan(Math.toRadians(lat.coerceIn(-85.0511287798066,85.0511287798066))))*WORLD_M/(2*PI))
internal data class PierGate(val label:String,val position:WorldPoint)
internal data class Terminal(val name:String,val outline:List<WorldPoint>,val gates:List<PierGate>,
    val annexes:List<List<WorldPoint>> = emptyList()){
    val walls=if(annexes.isEmpty())outline else outline+annexes.flatten()
}
internal data class Airstrip(val name:String,val outline:List<WorldPoint>,val ends:List<PierGate>)
internal data class GateMatch(val terminal:Terminal,val gate:PierGate)
internal data class FieldLayout(
    val airport:Airport,val terminals:List<Terminal> = emptyList(),val strips:List<Airstrip> = emptyList(),
    val boundary:List<WorldPoint> = emptyList(),
    val diagram:AirportDiagram?=null,
    val communityEdition:String?=null,
    val alternate:FieldLayout?=null,
    val parking:List<ParkingStand> = emptyList()
) {
    val center=requireNotNull(airport.pos).mercator()
    val named=terminals.filter{it.name.isNotBlank()}
    val allPoints = (terminals.flatMap{it.walls+it.gates.map{g->g.position}} +
        strips.flatMap{it.outline} + boundary + diagram?.corners.orEmpty()).distinct()
    val radius = allPoints.maxOfOrNull {p->max(abs(p.x),abs(p.y))}?.coerceIn(400.0,20_000.0) ?: 1800.0
    private fun String.normalized()=uppercase(Locale.ROOT).trim().removePrefix("TERMINAL").trim()
        .removePrefix("GATE").trim().replace(" ","")

    private fun String.terminalKey():String {
        val key=normalized()
        // The two labels occur in airline and airport feeds for the same
        // terminal. This equivalence is specific to Los Angeles.
        if(airport.code=="LAX" && key in listOf("B","TB","TBIT","TOMBRADLEY",
                "TOMBRADLEYINTERNATIONAL","TOMBRADLEYINTERNATIONALTERMINAL",
                "TOMBRADLEYINTERNATIONALTERMINAL(TERMINALB)"))return "B"
        if(key.length>1 && key.first()=='T' && (key.length==2 || key.drop(1).all(Char::isDigit)))
            return key.drop(1).trimStart('0').ifBlank{"0"}
        return key.trimStart('0').ifBlank{key}
    }

    // Normalize only zero padding in a single gate number. Preserve suffixes,
    // punctuation and compound identifiers. Exact labels always win.
    private fun String.gateNumber():String {
        val start=indexOfFirst{it.isDigit()}
        if(start<0 || this[start]!='0' || !take(start).all{it in 'A'..'Z'})return this
        var next=start
        while(next<lastIndex && this[next]=='0' && this[next+1].isDigit())next++
        if(substring(next).dropWhile{it.isDigit()}.any{it !in 'A'..'Z'})return this
        return take(start)+substring(next)
    }

    private val byName by lazy { terminals.groupBy{it.name.normalized()} }
    private val byCode by lazy { terminals.groupBy{it.name.terminalKey()} }
    private val gatesByName by lazy { terminals.flatMap{t->t.gates.map{GateMatch(t,it)}}.groupBy{it.gate.label.normalized()} }
    private val byNumber by lazy { gatesByName.values.flatten().groupBy{it.gate.label.normalized().gateNumber()} }
    // Drawing, touch targets and gate searches must agree about ambiguity.
    val selectable by lazy {
        gatesByName.values.flatten().filter { findGate(it.terminal.name,it.gate.label)?.gate===it.gate }
    }
    val labeled by lazy { selectable.map{it.gate}.toHashSet() }

    fun terminal(name:String):Terminal? {
        val key=name.normalized()
        if(key.isEmpty())return null
        val code=name.terminalKey()
        byName[key]?.let{return it.singleOrNull()}
        byCode[code]?.let{return it.singleOrNull()}
        // Love Field has one passenger terminal. The live atlas calls it
        // "Terminal Gates 1-20", while the bundled building has no name.
        // Require an actual unique gate match below, never infer coordinates
        // from the range or ignore a conflicting terminal at another airport.
        if(airport.code=="DAL" && code=="1")return terminals.singleOrNull()?.takeIf {
            it.name.isBlank() || it.name.isLoveFieldGateRange()
        }
        return null
    }

    /** Resolve against a complete, separately credited community map only
     * when the primary has no candidate and both named buildings agree. */
    fun forAssignment(terminal:String,gate:String):FieldLayout {
        val other=alternate ?: return this
        val code=gate.normalized()
        if(code.isEmpty() || byNumber.containsKey(code.gateNumber()))return this
        val building=terminal(terminal) ?: return this
        val check=other.findGate(terminal,gate) ?: return this
        if(other.terminal(terminal)!==check.terminal)return this
        val p=check.gate.position
        return if(building.nearWall(p,center,55.0) && check.terminal.nearWall(p,center,55.0))other else this
    }

    /** A parking lead-in is never a selectable passenger gate. */
    fun stand(terminal:String,gate:String):ParkingStand? {
        if(parking.isEmpty() || gate.isBlank())return null
        val ref=gate.normalized()
        if(byNumber.containsKey(ref.gateNumber()))return null
        val building=terminal(terminal) ?: return null
        return parking.singleOrNull { it.ref==ref && it.building===building }
    }

    /** An ambiguous or unknown stand stays unmarked. A prediction is never used as an assignment. */
    fun findGate(terminal:String,gate:String):GateMatch? {
        val key=gate.normalized()
        if(key.isEmpty())return null
        val zone=terminal(terminal)
        if(terminal.isNotBlank() && zone==null && (communityEdition!=null || named.isNotEmpty()))return null
        val candidates=gatesByName[key] ?: byNumber[key.gateNumber()] ?:return null
        return if(zone==null)candidates.singleOrNull() else candidates.singleOrNull{it.terminal===zone}
    }
}

// The catalog can describe a terminal in several rows (e.g. one per pier).
// Keep each shape intact, present one chip, and check gate uniqueness across
// the entire named terminal. Never merge two unnamed buildings by accident.
private fun List<Terminal>.combineSections():List<Terminal> {
    val grouped=linkedMapOf<String,MutableList<Terminal>>()
    for((i,piece) in withIndex()) {
        val name=piece.name.trim().uppercase(Locale.ROOT).removePrefix("TERMINAL ").trim()
        val key=if(name.isBlank())"unnamed:$i" else "name:$name"
        grouped.getOrPut(key){mutableListOf()}.add(piece)
    }
    return grouped.values.map{pieces->
        val first=pieces.first()
        if(pieces.size==1)first else {
            val outlines=pieces.flatMap{listOf(it.outline)+it.annexes}.filter{it.isNotEmpty()}.distinct()
            first.copy(outline=outlines.firstOrNull().orEmpty(),annexes=outlines.drop(1),
                gates=pieces.flatMap{it.gates}.distinct())
        }
    }
}

internal fun fieldLayout(airport:Airport, bytes:ByteArray?,runways:List<Airstrip>):FieldLayout? {
    val origin=airport.pos?.mercator() ?:return null
    if(bytes==null || bytes.size !in 1..750_000) return FieldLayout(airport,strips=runways)
    val wire=runCatching{AtlasAirport.parseFrom(bytes)}.getOrNull() ?:return FieldLayout(airport,strips=runways)
    fun RemoteLocation.coord():WorldPoint? {
        if(!hasLatitude() || !hasLongitude() || latitude !in -85.052..85.052 || longitude !in -180.0..180.0)return null
        return Point(latitude,longitude).mercator().relativeTo(origin)
            .takeIf{ max(abs(it.x),abs(it.y))<35_000 }
    }
    fun AtlasShape.shape()=pointsList.mapNotNull {it.coord()}
    val terminals=wire.terminalsList.map { t->
        Terminal(t.name.take(60),t.shape.shape(),t.gatesList.mapNotNull{g->
            g.center.coord()?.takeIf{g.name.isNotBlank()}?.let{PierGate(g.name.take(20),it)}
        })
    }.filter{it.gates.isNotEmpty() || it.outline.size>=3}.combineSections()
    val strips=wire.runwaysList.map{r->
        Airstrip(r.name.take(24),r.shape.shape(),r.thresholdsList.mapNotNull{end->
            end.center.coord()?.let{PierGate(end.name.take(10),it)}
        })
    }.filter{it.outline.size>=3}
    return FieldLayout(airport,terminals,strips.ifEmpty{runways},wire.boundary.shape())
}

internal class RunwayIndex(open:(String)->InputStream){
    private val rows=AirportTable("runways",open)
    fun forAirport(a:Airport):List<Airstrip> {
        val origin=a.pos?.mercator() ?:return emptyList()
        val scale=cos(Math.toRadians(a.pos.lat)).coerceAtLeast(.09)
        val field=rows[a.code]?:return emptyList()
        return field.lines().mapNotNull{row->
            val fields=row.split('\t')
            if(fields.size!=9)return@mapNotNull null
            fun point(i:Int)=Point(fields[i].toDouble()/1e5,fields[i+1].toDouble()/1e5)
                .mercator().relativeTo(origin)
            val start=point(3)
            val end=point(5)
            val dx=end.x-start.x
            val dy=end.y-start.y
            val len=hypot(dx,dy)
            if(len<20 || max(hypot(start.x,start.y),hypot(end.x,end.y))>35_000)return@mapNotNull null
            val width=(fields[8].toDoubleOrNull() ?: 30.0).coerceIn(10.0,120.0)/scale/2
            fun WorldPoint.edge(side:Int)=WorldPoint(x+side*dy/len*width,y-side*dx/len*width)
            Airstrip(fields[1]+"/"+fields[2],listOf(start.edge(-1),start.edge(1),end.edge(1),end.edge(-1)),
                listOf(PierGate(fields[1],start),PierGate(fields[2],end)))
        }
    }
}
