package dev.airframe

import java.time.*
import java.util.Locale

/** A local clock reading can be missing, unique, or occur twice. An offset
 * in an export is definitive. A repeated wall clock needs a deliberate choice. */
internal data class AirportMoment(val at:Long,val label:String)

internal fun Airport.clockChoices(date:String,time:String):List<AirportMoment> {
    val local=runCatching{LocalDateTime.parse(date+"T"+time)}.getOrNull()?:return emptyList()
    val zone=runCatching{ZoneId.of(zoneName)}.getOrNull()?:return emptyList()
    return zone.rules.getValidOffsets(local).map { offset ->
        val at=local.toInstant(offset).toEpochMilli()
        val name=format(at,"z")
        val hours=kotlin.math.abs(offset.totalSeconds)/3600
        val minutes=kotlin.math.abs(offset.totalSeconds)/60%60
        val utc=if(offset.totalSeconds==0)"UTC" else "UTC"+(if(offset.totalSeconds<0)"−" else "+")+hours+
            (if(minutes==0)"" else String.format(Locale.US,":%02d",minutes))
        val label=if(name=="UTC" || name.startsWith("GMT") || name==zoneName || name.firstOrNull() in listOf('+','-'))
            utc else "$name · $utc"
        AirportMoment(at,label)
    }.sortedBy{it.at}
}

internal fun List<AirportMoment>.moment(chosen:Long?) =
    singleOrNull() ?: firstOrNull{ it.at==chosen }

internal fun localInstant(raw:String,airport:Airport,repeated:()->Unit={}):Long? {
    val text=raw.trim().replace(' ','T')
    if(text.isEmpty())return null
    try {
        return OffsetDateTime.parse(text).toInstant().toEpochMilli()
    } catch (_: DateTimeException) {
        val local=runCatching{LocalDateTime.parse(text)}.getOrNull() ?:return null
        val offsets=runCatching{ZoneId.of(airport.zoneName)}.getOrNull()?.rules?.getValidOffsets(local) ?:return null
        if(offsets.size>1)repeated()
        return local.toInstant(offsets.singleOrNull()?:return null).toEpochMilli()
    }
}
