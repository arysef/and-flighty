package dev.airframe

import kotlin.math.*

/**
 * Only a reported gate departure or landing can enable ground follow.
 * A commercial callsign is reusable. Keep this trace scoped to one stop
 * on one leg and require the assigned registration when it is available.
 */
internal data class TaxiTarget(
    val flight:String,val stop:String,val time:Long,val departure:Boolean,val aircraft:TrafficSelection,
) {
    fun match(rows:List<TrafficPoint>,at:Long):TrafficPoint? {
        val row=aircraft.identify(rows) ?: return null
        if(!row.ground || !row.recent(at) || row.fix.time<time-90_000)return null
        if(aircraft.tail.isNotEmpty() && aircraft.tail!=row.tail)return null
        return row
    }
}

internal fun Flight.taxiTarget(field:Airport,carriers:List<Carrier>,at:Long):TaxiTarget? {
    val tracked=airfieldTarget(field,carriers,at) ?: return null
    val departure=when(phase(at)) {
        Phase.TAXI_OUT -> true
        Phase.TAXI_IN -> false
        else -> return null
    }
    val start=(if(departure)dep.gateTime.actual else arr.runway.actual) ?: return null
    if(at-start !in 0..(if(departure)90 else 45)*MINUTE)return null
    return TaxiTarget(key,field.code,start,departure,tracked)
}

/** The trace is in RAM only. Gaps, implausible jumps and a change of
 * registration start a new line. No projection along a runway or to a gate. */
internal data class TaxiTrace(val target:TaxiTarget,val last:TrafficPoint,val samples:List<PlaneFix>,val first:Long=last.fix.time) {
    val fix get()=last.fix
    val heading:Double? get() {
        fix.track?.let{return it}
        val p=fix.point.mercator()
        for(i in samples.size-2 downTo 0) {
            val q=samples[i]
            if(fix.time-q.time>55_000L)break
            val delta=q.point.mercator().relativeTo(p)
            if(hypot(delta.x,delta.y)>14.0)
                return (Math.toDegrees(atan2(-delta.x,-delta.y))+360.0)%360.0
        }
        return null
    }

    companion object {
        fun next(previous:TaxiTrace?,target:TaxiTarget,row:TrafficPoint):TaxiTrace {
            fun initial()=TaxiTrace(target,row,listOf(row.fix))
            if(previous==null || previous.target!=target || row.tail!=previous.last.tail)return initial()
            val fix=row.fix
            val dt=fix.time-previous.fix.time
            if(dt==0L && fix==previous.fix)return previous
            if(dt !in 1000L..45_000L)return initial()
            val diff=fix.point.mercator().relativeTo(previous.fix.point.mercator())
            val meters=hypot(diff.x,diff.y)*cos(Math.toRadians(fix.point.lat))
            val knots=max(fix.knots ?: 0.0,previous.fix.knots ?: 0.0)
            val speed=(knots*.514444*1.6).coerceIn(15.0,120.0)
            if(meters>speed*dt/1000.0+55)return initial()
            val edges=previous.samples.filter{fix.time-it.time<=10*MINUTE}.takeLast(39)
            return TaxiTrace(target,row,edges+fix,previous.first)
        }
    }
}

internal fun FieldLayout.taxiCamera(taxi:TaxiTrace):FieldCamera {
    val p=taxi.fix.point.mercator().relativeTo(center)
    // Preserve context during slow movement. At runway speed the wider
    // framing leaves room for more distance between two observations.
    val speed=taxi.fix.knots ?: 0.0
    val span=(1180.0+max(0.0,speed-24.0)*15).coerceIn(1180.0,3150.0)
    return FieldCamera(p.x,p.y,span)
}
