package dev.airframe

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon

/** Never hand a flight number, date, route or account identifier to the launcher. */
internal enum class FlightShortcut(val id:String,val title:String,val icon:Int) {
    Gate("gate","My gate",R.drawable.quick_gate),
    Next("next","Next flight",R.drawable.quick_flight),
    Search("find","Add flight",R.drawable.quick_search),
    Passport("passport","Passport",R.drawable.quick_passport);

    val action get()="dev.airframe.action."+id
    fun intent(context:Context)=Intent(action).setComponent(ComponentName(context.packageName,ENTRY))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    companion object {
        const val ENTRY="dev.airframe.FlightShortcutEntry"
        private val monitor=Any()

        fun allowed(type:String?,action:String?)=if(type==ENTRY)entries.firstOrNull{it.action==action} else null

        /** A disabled launcher alias must not strand shortcuts pinned before an icon change. */
        fun publish(context:Context):Boolean=synchronized(monitor) {
            try {
                val manager=context.getSystemService(ShortcutManager::class.java)
                val alias=LauncherStyle.current(context).id(context)
                val wanted=entries.take(manager.maxShortcutCountPerActivity.coerceIn(0,entries.size))
                val active=manager.dynamicShortcuts
                if(active.size==wanted.size && wanted.withIndex().all{(i,d)->
                        active.any{it.id==d.id && it.activity==alias && it.rank==i &&
                            it.shortLabel==d.title && it.intent?.action==d.action &&
                            it.intent?.component==d.intent(context).component && it.intent?.flags==d.intent(context).flags}
                    })return@synchronized true
                if(manager.isRateLimitingActive)return@synchronized false
                manager.setDynamicShortcuts(wanted.mapIndexed{i,d->
                    ShortcutInfo.Builder(context,d.id).setActivity(alias).setShortLabel(d.title)
                        .setIcon(Icon.createWithResource(context,d.icon))
                        .setRank(i).setIntent(d.intent(context)).build()
                })
            }catch(_:RuntimeException){
                // A locked profile or an unsupported launcher cannot block normal app startup.
                false
            }
        }
    }
}

internal fun nextPersonalTrip(rows:List<Flight>,now:Long)=nextForWidget(
    rows.filter{it.mine && !it.dateOnly},now,false)
