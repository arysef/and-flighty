package dev.airframe

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.work.*

/** A provider change may be the last notification for a booking. Only
 * the first two empty searches close to departure or a brief network
 * outage can request extra time. One inexact wake covers the batch.
 *
 * No personal data goes in the alarm or the work request. The current
 * selection, consent, departure and account are read again by the worker. */
internal class TimetableRetry(private val context:Context,private val work:WorkManager) {
    private val alarms=context.getSystemService(AlarmManager::class.java)
    private var target:Long?=null

    private fun token(flags:Int)=PendingIntent.getBroadcast(context,0,
        Intent(context,TimetableAlarm::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT or flags)

    @Synchronized fun request(at:Long?) {
        try {
            if(at==null) {
                target=null
                token(PendingIntent.FLAG_NO_CREATE)?.let{alarms.cancel(it);it.cancel()}
                return
            }
            val wait=at-System.currentTimeMillis()
            if(wait<=0L){
                // A local offline scan may arrive before Android delivers
                // the inexact wake. Keep the check until a network exists.
                enqueue()
                return
            }
            if(target==at && token(PendingIntent.FLAG_NO_CREATE)!=null)return
            alarms.setWindow(AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime()+wait,10*MINUTE,checkNotNull(token(0)))
            target=at
        }catch(_:RuntimeException) {
            // An OS restriction must not undo the calendar transaction.
            // The provider observer and periodic job remain independent.
        }
    }

    fun disable(){
        request(null)
        work.cancelUniqueWork(NAME)
    }

    fun enqueue():Operation {
        val retry=OneTimeWorkRequestBuilder<CalendarWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInputData(workDataOf("timetable" to true)).build()
        return work.enqueueUniqueWork(NAME,ExistingWorkPolicy.KEEP,retry)
    }

    private companion object {const val NAME="calendar_timetable"}
}

/** Do not run network requests on the receiver. Complete the handoff to
 * persistent work even if Android is about to reclaim this process. */
class TimetableAlarm:BroadcastReceiver() {
    override fun onReceive(context:Context,intent:Intent) {
        val retry=context.repository().timetableRetry?:return
        val pending=goAsync()
        try {
            retry.enqueue().result.addListener({pending.finish()},context.mainExecutor)
        } catch(_:RuntimeException) {
            pending.finish()
        }
    }
}
