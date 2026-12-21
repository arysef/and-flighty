package dev.airframe

import java.io.Writer
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale

internal fun Library.exportable()=visible.filter{it.mine && it.inLog &&
    (it.user==cloud.accountId || it.user=="local")}.sortedByDescending{it.start}

/** Use offset timestamps to preserve either occurrence of a clock time at the end of DST.
 * Quoting by itself doesn't prevent spreadsheet formula evaluation. */
internal fun writeHistory(stream:Writer,rows:List<Flight>,privateFields:Boolean) {
    fun cell(raw:String):String {
        val plain=raw.replace("\u0000","")
        val prefix=if(plain.trimStart().firstOrNull() in setOf('=','+','-','@','＝','＋','－','＠') ||
            plain.firstOrNull() in setOf('\t','\r','\n'))"'" else ""
        return "\""+prefix+plain.replace("\"","\"\"")+"\""
    }
    fun write(values:List<String>){stream.write(values.joinToString(",",transform=::cell)+"\r\n")}
    fun moment(t:Long?,port:Airport)=t?.let{Instant.ofEpochMilli(t).atZone(port.zone)
        .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)}.orEmpty()
    val extras=listOf("Seat","Cabin Class","Booking Reference","Notes")
    write(listOf("From","To","Gate Departure (Scheduled)","Gate Departure (Actual)","Take off (Scheduled)",
        "Take off (Actual)","Landing (Scheduled)","Landing (Actual)","Gate Arrival (Scheduled)",
        "Gate Arrival (Actual)","Airline","Flight","Airline Name","Departure Terminal","Departure Gate",
        "Arrival Terminal","Arrival Gate","Aircraft Type Name","Tail Number","Cancelled","Diverted To","Archived")+
        if(privateFields)extras else emptyList())
    for(f in rows) {
        if(!f.inLog || !f.mine || f.sharedTraveler)continue
        write(listOf(f.from.code,f.to.code,if(f.dateOnly)f.travelDate.toString() else moment(f.dep.gateTime.scheduled,f.from),moment(f.dep.gateTime.actual,f.from),
            moment(f.dep.runway.scheduled,f.from),moment(f.dep.runway.actual,f.from),
            moment(f.arr.runway.scheduled,f.to),moment(f.arr.runway.actual,f.to),
            moment(f.arr.gateTime.scheduled,f.to),moment(f.arr.gateTime.actual,f.to),f.carrier,f.number,f.airline,
            f.dep.terminal,f.dep.gate,f.arr.terminal,f.arr.gate,f.equipment.model,f.equipment.tail,f.cancelled.toString(),
            f.divertedTo?.code.orEmpty(),f.archived.toString())+
            if(privateFields)listOf(f.ticket.seat,f.ticket.cabin.replace(' ','_').uppercase(Locale.US),
                f.ticket.booking,f.ticket.note)else emptyList())
    }
}
