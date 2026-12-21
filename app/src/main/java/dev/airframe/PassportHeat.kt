package dev.airframe

/** Flighty's published tiers are one, two through nine, and ten or more.
 * A route counts both directions. A connecting airport is counted exactly
 * as it is in the report. The caller supplies the selected person's year. */
internal enum class TravelTier(
    val width:Float,val dot:Float,val alpha:Int,val label:String,
) {
    Once(1.0f,2.12f,154,"1"),
    Several(1.72f,3.03f,198,"2–9"),
    Frequent(2.63f,4.02f,239,"10+");

    companion object {
        fun of(count:Int)=when{
            count<2->Once
            count<10->Several
            else->Frequent
        }
    }
}
internal class TripPath(val row:Flight,val count:Int) {
    val tier=TravelTier.of(count)
}
internal class PortStop(val airport:Airport,val count:Int) {
    val position=requireNotNull(airport.pos)
    val normal=position.vector()
    val tier=TravelTier.of(count)
}
internal class PassportHeat(rows:List<Flight>) {
    val routes:List<TripPath>
    val airports:List<PortStop>
    init {
        val records=rows.filterNot{it.cancelled || it.random || !it.hasRoute}
        val counts=airportVisits(records).associate{it.label to it.flights.size}
        val ports=linkedMapOf<String,Airport>()
        val unique=linkedMapOf<String,Flight>()
        val frequencies=mutableMapOf<String,Int>()
        for(f in records){
            val a=f.from;val b=f.destination
            if(a.pos!=null)ports[a.code]=a
            if(b.pos!=null)ports[b.code]=b
            if(a.code.isBlank() || b.code.isBlank() || a.code==b.code)continue
            val id=if(a.code<b.code)a.code+"-"+b.code else b.code+"-"+a.code
            if(a.pos!=null && b.pos!=null)unique.putIfAbsent(id,f)
            frequencies[id]=(frequencies[id]?:0)+1
        }
        routes=unique.map{(key,f)->TripPath(f,frequencies.getValue(key))}.sortedBy{it.count}
        airports=ports.mapNotNull{(code,a)->counts[code]?.let{PortStop(a,it)}}.sortedBy{it.count}
    }
}
