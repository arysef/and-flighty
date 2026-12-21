package dev.airframe

import java.util.Locale

/** Only the type is reusable across registrations. Tail, nickname, age, first flight
 * and registration country describe the particular airframe in the source trip. */
internal fun Equipment.typeOnly()=Equipment(
    model=model,modelId=modelId,manufacturer=manufacturer,icao=icao,iata=iata,statsName=statsName,
)

internal class AircraftDirectory(s:Snapshot,selected:Equipment?=null) {
    private fun String.simple()=uppercase(Locale.ROOT).filter(Char::isLetterOrDigit)
    private class Row(val equipment:Equipment,val names:List<String>)
    private val rows=(sequenceOf(selected).filterNotNull()+s.aircraft.values.asSequence()+
        s.flights.asSequence().map{it.equipment}).filter{it.model.isNotBlank() && it.modelId.isNotBlank()}
        .distinctBy{it.modelId}.map{e->
            Row(e.typeOnly(),listOf(e.model,e.icao,e.iata,e.statsName,e.manufacturer+" "+e.model)
                .map{it.simple()}.filter{it.isNotBlank()}.distinct())
        }.toList()
    val empty get()=rows.isEmpty()

    fun search(value:String):List<Equipment> {
        val q=value.simple()
        val candidates=if(q.isEmpty())rows else rows.mapNotNull{row->
            when {
                q in row.names -> 0 to row
                row.names.any{it.startsWith(q)}->1 to row
                row.names.any{q in it}->2 to row
                else->null
            }
        }.sortedBy{it.first}.map{it.second}
        return candidates.take(12).map{it.equipment}
    }

    fun matching(value:String):Equipment? {
        val q=value.simple()
        if(q.isEmpty())return null
        return rows.singleOrNull{q in it.names}?.equipment
    }
}
