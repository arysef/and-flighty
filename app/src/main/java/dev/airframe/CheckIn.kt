package dev.airframe

import java.io.InputStream
import java.util.Locale
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal enum class CheckInPage(val label:String) {
    START("Check in"),TRIP("Find trip"),GUIDE("Check-in guide"),SITE("Airline website")
}

internal data class CheckInTarget(val airline:String,val name:String,val page:CheckInPage,val address:String) {
    val host=address.toHttpUrlOrNull()?.host.orEmpty()
}

/** These are public airline destinations. A passenger's data must never become
 * part of a web address. Code shares put the operating carrier first. */
internal class CheckInDirectory(source:InputStream) {
    private val pages=source.bufferedReader().useLines{rows->rows.mapNotNull{row->
        val cells=row.trim().split('\t')
        if(cells.size!=4)return@mapNotNull null
        val (code,name,action,host)=cells
        val kind=CheckInPage.entries.firstOrNull{it.name.equals(action,true)}?:return@mapNotNull null
        val url=("https://"+host).toHttpUrlOrNull()?:return@mapNotNull null
        if(!code.matches(Regex("[A-Z0-9]{2,3}")) || name.isBlank() || !valid(url))return@mapNotNull null
        CheckInTarget(code,name,kind,url.toString())
    }.toList().groupBy{it.airline}.mapNotNull{(code,group)->group.singleOrNull()?.let{code to it}}.toMap()}
    fun targets(flight:Flight,airlines:List<Carrier>):List<CheckInTarget> {
        val operating=flight.operatingCarrier
        return listOf(operating,flight.carrier).distinct().filter{it.isNotBlank()}.mapNotNull{code->
            val carrier=airlines.firstOrNull{it.id==flight.carrierId && it.id.isNotBlank() && it.code==code}
                ?:airlines.filter{it.code==code}.singleOrNull()
            pages[code]?.let{return@mapNotNull it}
            val raw=carrier?.website?.trim().orEmpty()
            if(raw.isBlank() || raw.any{it.isWhitespace()} || raw.contains('@') || raw.contains('\\'))return@mapNotNull null
            val link=("https://"+raw.removePrefix("http://").removePrefix("https://")).toHttpUrlOrNull()
                ?:return@mapNotNull null
            if(!valid(link))return@mapNotNull null
            CheckInTarget(code,carrier?.name?.ifBlank{code}?:code,CheckInPage.SITE,"https://"+link.host+"/")
        }.distinctBy{it.host}
    }
    private fun valid(u:okhttp3.HttpUrl):Boolean =
        u.isHttps && u.port==443 && u.username.isEmpty() && u.password.isEmpty() && u.fragment==null &&
        u.host.matches(Regex("""(?:[a-z0-9-]+\.)+[a-z]{2,24}""")) &&
        !u.host.endsWith(".local") && !u.host.endsWith(".localhost")
}

internal val Flight.operatingCarrier get()=(Lookup.parse(operatingCode) as? Lookup.Number)?.carrier ?: carrier

internal enum class CheckInState(val label:String) {
    UNKNOWN("Airline check-in"),EARLY("Check-in opens"),OPEN("Check-in closes"),
    OPENED("Check-in opened"),DEADLINE("Check-in deadline"),ENDED("Check-in deadline passed")
}

internal data class CheckInWindow(
    val state:CheckInState,val open:Long?,val close:Long?,
) {
    val highlight get()=when(state) {
        CheckInState.EARLY,CheckInState.OPENED->open
        else->close
    }
}

/** Only interpret explicit timestamps. Neither a new estimate nor a delay
 * prediction is authority to extend an airline's check-in deadline. */
internal fun Flight.checkInWindow(at:Long):CheckInWindow? {
    if(!inLog || !mine || sharedTraveler || dateOnly || phase(at) !in setOf(Phase.SCHEDULED,Phase.BOARDING))return null
    val last=maxOf(dep.gateTime.scheduled?:0L,dep.gateTime.official?:0L)
    if(last<=at || !carrier.any{it.isLetter()})return null
    val open=dep.checkInOpen?.takeIf{it in 1..last}
    val close=dep.checkInClose?.takeIf{it in 1..last}
    if(open!=null && close!=null && open>=close)return CheckInWindow(CheckInState.UNKNOWN,null,null)
    val phase=when{
        close!=null && at>=close->CheckInState.ENDED
        open!=null && at<open->CheckInState.EARLY
        close!=null && open!=null->CheckInState.OPEN
        open!=null->CheckInState.OPENED
        close!=null->CheckInState.DEADLINE
        else->CheckInState.UNKNOWN
    }
    return CheckInWindow(phase,open,close)
}
