package dev.airframe

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Rank journey endpoints, independently of the most-visited-airport chart.
 * Skip plausible same-airport transfers. Without two known times, preserve
 * both visits rather than manufacture a connection. A tie favors returns to
 * an airport the traveler also left, then frequency of departures. */
internal fun passportBase(flights:List<Flight>):String? {
    data class Endpoint(var out:Int=0,var back:Int=0)
    val points=linkedMapOf<String,Endpoint>()
    val rows=flights.sortedBy{it.originalStart}
    val connecting=BooleanArray(rows.size){rows.shortTransfer(it)}
    for((i,f) in rows.withIndex()){
        if(f.from.code.isNotBlank() && (i==0 || !connecting[i-1])) {
            val origin=points.getOrPut(f.from.code){Endpoint()}
            origin.out++
        }
        if(f.destination.code.isNotBlank() && !connecting[i])
            points.getOrPut(f.destination.code){Endpoint()}.back++
    }
    return points.maxWithOrNull(compareBy<Map.Entry<String,Endpoint>>{it.value.out+it.value.back}
        .thenBy{minOf(it.value.out,it.value.back)}.thenBy{it.value.out}
        )?.key
}

internal data class PassportIdentity(val stamp:String,val issue:String,val spoken:String)

private val printedDay=DateTimeFormatter.ofPattern("ddMMMyy",Locale.US)
private val spokenDay=DateTimeFormatter.ofPattern("MMMM d, yyyy",Locale.US)
private fun LocalDate.printed()=format(printedDay).uppercase(Locale.US)

/** Printed only on the private Passport screen. The social image renderer
 * does not include profile names or membership dates. A shared Passport
 * must never show the viewing account's name or registration date. */
internal fun LogBook.identity(cloud:Snapshot,day:LocalDate,zone:ZoneId):PassportIdentity {
    val owner=member==null
    val name=if(owner)cloud.displayName else cloud.friends.firstOrNull{it.id==member && it.accessible}?.first.orEmpty()
    val label=name.trim().uppercase(Locale.ROOT).filter{it.isLetterOrDigit()}.take(11)
    val joined=cloud.memberSince?.takeIf{owner && it>0}?.let{Instant.ofEpochMilli(it).atZone(zone).toLocalDate()}
        ?.takeUnless{it>day}
    val left=listOfNotNull(range.uppercase(Locale.US).replace("-",""),label.takeIf{it.isNotEmpty()},
        joined?.let{"MEMBER"+it.printed()}).joinToString("<<")
    val code=homeCode.orEmpty()
    val text=listOfNotNull(code.takeIf{it.isNotEmpty()}?.let{"Estimated home airport $it"},
        joined?.let{"Member since "+it.format(spokenDay)},"Issued "+day.format(spokenDay)).joinToString(". ")
    return PassportIdentity(left.padEnd(39,'<')+"AIRFRAME",
        ("ISSUED"+day.printed()+code).padEnd(39,'<')+"PASSPORT",text)
}
