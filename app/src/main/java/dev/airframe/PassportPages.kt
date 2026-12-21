package dev.airframe

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.LruCache
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class PrintedPassport(
    val book:LogBook,val map:Bitmap,val flags:Map<String,Bitmap>,val plot:PassportPlot
)

/** An in-memory working set for one library. The year, totals, flags and map
 * are presented as a single revision. A map from the previous year should
 * never sit above a new distance or route count. */
internal class PassportPages {
    // One low-resolution opening page is enough to draw the incoming
    // sheet. Do not show it for changed mileage, routes or home airport.
    private class Opening(val book:LogBook,val metric:Boolean,val sample:Boolean,val home:String?,val image:Bitmap)
    private var opening:Opening?=null
    fun opening(year:TravelYear)=opening?.takeIf{
        it.book.year==year.year && it.book.member==year.book.member && it.metric==year.metric &&
            it.sample==year.sample && it.home==year.home?.code &&
            it.book.rows==year.book.rows && it.book.flights==year.book.flights
    }?.image

    suspend fun prepareOpening(app:Context,earth:Earth,book:LogBook,history:List<Flight>,
                               cloud:Snapshot,metric:Boolean,sample:Boolean,now:Long){
        if(book.year<=0 || book.member!=null || book.flights.isEmpty())return
        val year=withContext(Dispatchers.Default){TravelYear(book,history,cloud,metric,null,sample,now)}
        if(opening(year)!=null)return
        val initial=withContext(Dispatchers.Default){
            try { YearArt(app,earth,year,false,0).render(478).apply{prepareToDraw()} }
            catch(_:OutOfMemoryError){null}
        }?:return
        opening=Opening(book,metric,sample,year.home?.code,initial)
    }

    private val lock=Mutex()
    private val pages=LruCache<Pair<String?,Int>,PrintedPassport>(3)
    fun peek(book:LogBook)=pages.get(book.member to book.year)?.takeIf {
        it.book.rows==book.rows && it.book.flights==book.flights
    }
    suspend fun prepare(app:Context,earth:Earth,book:LogBook):PrintedPassport = lock.withLock {
        peek(book) ?: withContext(Dispatchers.Default){
            val plot=PassportPlot(earth,book.flights)
            val chart=plot.picture()
            ensureActive()
            val map=Bitmap.createBitmap(chart.width,chart.height,Bitmap.Config.ARGB_8888)
            chart.draw(Canvas(map))
            map.prepareToDraw()
            val marks=withContext(Dispatchers.IO) {
                book.countries.mapNotNull { entry->
                    ensureActive()
                    PassportFlags.load(app,entry.label)?.let{entry.label to it}
                }.toMap()
            }
            PrintedPassport(book,map,marks,plot)
        }.also { pages.put(book.member to book.year,it) }
    }
}

internal val LocalPassportPages=compositionLocalOf<PassportPages>{error("Missing Passport pages")}

@Composable internal fun rememberPrintedPassport(request:LogBook,periods:List<Int>,rows:List<Flight>):PrintedPassport? {
    val app=LocalContext.current.applicationContext
    val earth=nav.repo.map
    val pages=LocalPassportPages.current
    val cached=remember(pages,request){ pages.peek(request) }
    var printed by remember(pages,request.member,rows){mutableStateOf(cached)}
    val at=now
    LaunchedEffect(pages,request){
        printed=cached ?: pages.prepare(app,earth,request)
        // Defer work for adjacent years until the opening motion has settled.
        delay(470)
        for(year in periods.take(3)) {
            if(year==request.year)continue
            val next=withContext(Dispatchers.Default){LogBook(rows,year,at,request.member)}
            pages.prepare(app,earth,next)
        }
    }
    return cached ?: printed
}
