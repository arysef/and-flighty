package dev.airframe

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class NextFlightWidget:TripWidgetProvider()
class TravelMemoryWidget:TripWidgetProvider()
class ProgressWidget:TripWidgetProvider()

abstract class TripWidgetProvider:AppWidgetProvider(){
    final override fun onReceive(context:Context,intent:Intent){
        super.onReceive(context,intent)
        val pending=goAsync()
        val app=context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            try {
                withTimeoutOrNull(7200){
                    val repo=app.repository()
                    repo.waitReady()
                    TripWidgets.publish(app,repo,true)
                }
            }catch(_:Exception) {
                // A widget host or user may have been removed while the broadcast was in flight.
            }finally{pending?.finish()}
        }
    }
}

internal fun WidgetKind.component(context:Context):ComponentName=ComponentName(context,when(this){
    WidgetKind.NEXT->NextFlightWidget::class.java
    WidgetKind.MEMORY->TravelMemoryWidget::class.java
    WidgetKind.PASS->ProgressWidget::class.java
})

@Suppress("DEPRECATION")
private fun sizes(opts:Bundle):List<SizeF> {
    if(Build.VERSION.SDK_INT>=31){
        val array=opts.getParcelableArrayList<SizeF>(AppWidgetManager.OPTION_APPWIDGET_SIZES)
        val available=array.orEmpty().filter{it.width in 70f..1600f && it.height in 42f..1300f}.distinct()
        if(available.isNotEmpty())return available.sortedBy{it.width*it.height}.take(5)
    }
    val minW=opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH).takeIf{it>0}?:270
    val minH=opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT).takeIf{it>0}?:122
    val maxW=opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH).coerceAtLeast(minW)
    val maxH=opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT).coerceAtLeast(minH)
    return listOf(SizeF(minW.toFloat(),maxH.toFloat()),SizeF(maxW.toFloat(),minH.toFloat())).distinct()
}

private fun widgetAction(context: Context, kind: WidgetKind, id: Int, key: String?):PendingIntent {
    val intent=Intent(context,FlightsActivity::class.java)
        .setData(Uri.parse("airframe://widget/${kind.route}/$id"))
        .setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        .putExtra(OPEN_FLIGHT,key)
    return PendingIntent.getActivity(context,id,intent,PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
}

internal fun renderWidget(
    context:Context,earth:Earth?,kind:WidgetKind,s:DisplayState,options:Bundle,
    id:Int,t:Long,
):RemoteViews {
    val locked=options.getInt(AppWidgetManager.OPTION_APPWIDGET_HOST_CATEGORY)==AppWidgetProviderInfo.WIDGET_CATEGORY_KEYGUARD
    val data=widgetData(s,kind,locked,t)
    val tap=widgetAction(context,kind,id,data.key)
    val dims=sizes(options)
    val dark=when(s.settings.appearance){
        "Dark"->true
        "Light"->false
        else->context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    }
    // Keep the entire layout set small enough to cross binder even on a compact phone.
    val metrics=context.resources.displayMetrics
    val maxPixels=minOf(530_000,metrics.widthPixels*metrics.heightPixels/2)/dims.size
    fun make(size:SizeF):RemoteViews{
        val art=drawTripTile(context,earth,kind,data,size.width,size.height,maxPixels.coerceAtLeast(32_000),dark)
        return RemoteViews(context.packageName,R.layout.trip_tile).apply{
            setViewVisibility(R.id.tile_hint,View.GONE)
            setImageViewBitmap(R.id.tile_art,art)
            setContentDescription(R.id.tile_tap,data.description)
            setOnClickPendingIntent(R.id.tile_tap,tap)
        }
    }
    return when{
        dims.size==1->make(dims.first())
        Build.VERSION.SDK_INT>=31->RemoteViews(dims.associateWith(::make))
        else->RemoteViews(make(dims.last()),make(dims.first()))
    }
}

private data class WidgetChange(val trips:List<Flight>,val prefs:Settings,val online:Boolean,
    val connected:Boolean,val updated:Long,val ready:Boolean,val issue:String?)

/** Redraw immediately on edits and account changes. WorkManager covers process restarts.
 * There are no exact alarms or per-minute wakeups, and no session data in widget extras. */
internal object TripWidgets{
    private val lock=Mutex()
    private const val WORK="airframe_widget_refresh"
    private fun current(context:Context):Map<WidgetKind,IntArray> {
        val host=AppWidgetManager.getInstance(context)?:return emptyMap()
        return WidgetKind.entries.associateWith{host.getAppWidgetIds(it.component(context))}.filterValues{it.isNotEmpty()}
    }
    suspend fun observe(context:Context,repo:Repository){
        repo.ui.map{s->WidgetChange(s.library.visible,s.settings,s.online,s.connected,s.library.cloud.refreshedAt,s.ready,s.issue)}
            .distinctUntilChanged().conflate().collect{change->
                if(change.ready){
                    try{publish(context,repo)}catch(c:CancellationException){throw c}catch(_:Exception){}
                }
            }
    }
    suspend fun publish(context:Context,repo:Repository,reconcile:Boolean=false)=lock.withLock{
        val widgets=current(context)
        if(reconcile){
            val work=WorkManager.getInstance(context)
            if(widgets.isEmpty())work.cancelUniqueWork(WORK)
            else work.enqueueUniquePeriodicWork(WORK,ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<WidgetWorker>(15,TimeUnit.MINUTES)
                    .setInitialDelay(15,TimeUnit.MINUTES).build())
        }
        if(widgets.isEmpty())return@withLock
        val host=AppWidgetManager.getInstance(context)
        val s=repo.ui.value
        val t=System.currentTimeMillis()
        for((kind,ids)in widgets)for(id in ids) {
            currentCoroutineContext().ensureActive()
            try{
                val views=renderWidget(context,if(kind==WidgetKind.MEMORY)repo.map else null,kind,
                    s,host.getAppWidgetOptions(id),id,t)
                host.updateAppWidget(id,views)
            }catch(e:CancellationException){throw e}
            catch(error:Exception){
                // An update can reapply the same RemoteViews layout to the host's
                // existing view. Explicitly clear both the art and accessibility label.
                android.util.Log.w("AirframeWidget","Could not draw widget ("+error.javaClass.simpleName+")")
                runCatching{
                    host.updateAppWidget(id,RemoteViews(context.packageName,R.layout.trip_tile).apply {
                        setImageViewResource(R.id.tile_art,0)
                        setContentDescription(R.id.tile_tap,context.getString(R.string.widget_open))
                        setViewVisibility(R.id.tile_hint,View.VISIBLE)
                        setOnClickPendingIntent(R.id.tile_tap,widgetAction(context,kind,id,null))
                    })
                }
            }
        }
    }
    fun active(context:Context)=current(context).isNotEmpty()
}

class WidgetWorker(ctx:Context,params:WorkerParameters):CoroutineWorker(ctx,params){
    override suspend fun doWork():Result=withContext(Dispatchers.IO){
        val app=applicationContext
        if(!TripWidgets.active(app))return@withContext Result.success()
        val repo=app.repository()
        try {
            repo.waitReady()
            val s=repo.ui.value
            if(s.connected && s.online)repo.refresh(false,8*MINUTE)
            TripWidgets.publish(app,repo)
            Result.success()
        }catch(e:CancellationException){throw e}catch(_:Exception){Result.retry()}
    }
}
