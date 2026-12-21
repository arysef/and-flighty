package dev.airframe

import kotlinx.serialization.Serializable

/** Keep the service window in the offline copy. A planned airport closure
 * supplied today does not mean the airport is closed today. */
@Serializable
data class FlightNotice(
    val title:String,
    val body:String="",
    val airport:String="",
    val starts:Long?=null,
    val ends:Long?=null,
) {
    internal fun relevant(at:Long) = title.isNotBlank() &&
        (ends==null || at<ends && (starts==null || starts<ends))

    internal fun port(f:Flight):Airport? = when(airport) {
        "" -> null
        f.from.code -> f.from
        f.to.code -> f.to
        else -> null
    }

    internal fun heading()=if(airport.isBlank() || title.startsWith(airport+" ",true))title
        else "$airport · $title"

    internal fun description(f:Flight,at:Long,clock24:Boolean):String {
        // Route-level restrictions have no airport field. Use the origin
        // timezone and spell it out, even on a same-day trip.
        val zone=port(f) ?: f.from
        val full=if(clock24)"MMM d, HH:mm z" else "MMM d, h:mm a z"
        fun stamp(t:Long)=zone.format(t,full)
        val caption=when{
            starts!=null && starts>at -> {
                if(ends!=null && zone.date(starts)==zone.date(ends) &&
                    zone.format(starts,"z")==zone.format(ends,"z")) {
                    val first=zone.format(starts,if(clock24)"MMM d, HH:mm" else "MMM d, h:mm a")
                    val finalTime=zone.format(ends,if(clock24)"HH:mm z" else "h:mm a z")
                    "Starts "+first+" – "+finalTime.replace(' ','\u00a0')
                } else "Starts "+stamp(starts)+(ends?.let{" – "+stamp(it)} ?: "")
            }
            ends!=null -> "Until "+stamp(ends)
            starts!=null -> "Since "+stamp(starts)
            else -> (f.checkedAt.takeIf{it in 1..at} ?: f.updatedAt?.takeIf{it in 1..at})
                ?.let{"Saved report · "+stamp(it)} ?: "Saved report"
        }
        return if(body.isBlank() || body==title)caption else caption+"\n"+body
    }
}

internal fun Flight.currentNotices(at:Long):List<FlightNotice> {
    if(operations.isEmpty() && notices.isEmpty() || dateOnly || isPast(at) || guidance(at).disrupted)
        return emptyList()
    val reports=operations.filter{it.relevant(at)}
    if(notices.isEmpty())return reports.distinct()
    // Older installs stored free text. Preserve the copy, marked as saved,
    // without fabricating an end time. A fresh response replaces it.
    val archived=notices.map{FlightNotice(it.substringBefore('\n'),it.substringAfter('\n',""))}
    return (reports+archived.filter{it.relevant(at)}).distinct()
}

internal fun Flight.hasBriefing(at:Long):Boolean {
    if(dateOnly)return false
    val view=guidance(at)
    if(view.disrupted)return false
    return dep.boarding.isNotBlank() && view.before || checkInWindow(at)?.highlight!=null ||
        view.before && dep.atcSlot!=null || zoneChange()!=0 || currentNotices(at).isNotEmpty() ||
        listOf(dep,arr).any{
            it.temperatureC!=null || it.weather.isNotBlank() || it.warnings.isNotEmpty() || it.reasonAt(at)!=null
        }
}
