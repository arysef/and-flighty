package dev.airframe

import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.*

/** Derived data for the next Passport visit. The source list belongs to one
 * immutable library. Never reuse its history for a changed or disconnected account. */
internal class PassportEdition(source:List<Flight>,val time:Long) {
    // A scheduled trip can cross into the history between two clock ticks.
    // Keep a prepared book only until the first event that can change membership.
    private val until=run {
        var cutoff=(time/MINUTE+1)*MINUTE
        fun consider(t:Long?) {
            if(t!=null && t>time && t<cutoff) cutoff=t
        }
        for(f in source) if(f.mine && f.inLog) {
            consider(f.arr.gateTime.actual)
            f.arr.gateTime.actual?.let{consider(it+ARRIVAL_WINDOW)}
            consider(f.arr.runway.actual)
            consider(f.dep.gateTime.actual)
            consider(f.dep.runway.actual)
            consider(f.end+1)
            consider(f.end+ARRIVAL_WINDOW)
            consider(f.end+6*HOUR+1)
            for(event in f.updates) if(event.phase!=null) consider(event.at)
        }
        cutoff
    }
    fun valid(at:Long)=at>=time && at<until
    val all=LogBook(source,0,time)
    val years=historyYears(all.rows)
    val latest=years.getOrNull(1)
    val current=latest?.takeIf{ it>=Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).year-1 }?.let{LogBook(all.rows,it,time)}
    fun year(year:Int):LogBook=when(year) {
        0->all
        current?.year->requireNotNull(current)
        else->LogBook(all.rows,year,time)
    }
}

internal class PassportPreparation {
    private var source:List<Flight>?=null
    private var saved:PassportEdition?=null
    fun lookup(rows:List<Flight>,at:Long)=saved?.takeIf{rows===source && it.valid(at)}

    // Called from a LaunchedEffect on the main dispatcher. Publish a complete edition
    // only if this account and this revision are still on screen after the computation.
    suspend fun warm(library:Library,at:Long):PassportEdition {
        val rows=library.visible
        lookup(rows,at)?.let{return it}
        source=null
        saved=null
        val built=withContext(Dispatchers.Default) {
            val edition=PassportEdition(rows,at)
            for(book in listOfNotNull(edition.all,edition.current)) {
                ensureActive()
                book.longest
                book.favorite
                book.network
            }
            edition
        }
        source=rows
        saved=built
        return built
    }
}
