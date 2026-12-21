package dev.airframe

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.*
import kotlinx.coroutines.*

import android.content.Intent
import android.net.Uri
import android.content.Context
import android.provider.CalendarContract
import kotlinx.serialization.Serializable

internal fun addEvent(context:Context,n:Navigation,f:Flight) {
    val view=f.guidance(System.currentTimeMillis())
    if(view.canceled || view.diverted && view.end==null) {
        n.message(if(view.canceled)"This flight was cancelled." else "Wait for a confirmed arrival before adding this diverted flight.")
        return
    }
    val start=if(f.dateOnly)f.travelDate.toEpochDay()*DAY else view.start
    val event=Intent(Intent.ACTION_INSERT).setData(CalendarContract.Events.CONTENT_URI)
        .putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY,f.dateOnly)
        .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME,start)
        .putExtra(CalendarContract.EXTRA_EVENT_END_TIME,if(f.dateOnly)start+DAY else view.end?:f.end)
        .putExtra(CalendarContract.Events.TITLE,"${f.code} · ${f.from.code} to ${f.destination.code}")
        .putExtra(CalendarContract.Events.EVENT_LOCATION,f.from.name)
        .putExtra(CalendarContract.Events.EVENT_TIMEZONE,if(f.dateOnly)"UTC" else f.from.zoneName)
        .putExtra(CalendarContract.Events.EVENT_END_TIMEZONE,if(f.dateOnly)"UTC" else f.destination.zoneName)
        .putExtra(CalendarContract.Events.DESCRIPTION,listOfNotNull(
            f.airlineName,view.detail.takeIf{view.diverted}, view.departure.terminalLabel.takeIf{it.isNotEmpty()},
            view.departure.gate.takeIf{it.isNotEmpty()}?.let{"Gate $it"}).joinToString(" · "))
    runCatching{context.startActivity(event)}.onFailure{n.message("No calendar app is available.")}
}

internal fun openMaps(context:Context,n:Navigation,stop:Stop) {
    val a=stop.airport
    val location=a.pos?.let{"${it.lat},${it.lon}"} ?: "0,0"
    val label=a.name+stop.terminal.takeIf{it.isNotBlank()}?.let{" Terminal $it"}.orEmpty()
    val q=Uri.encode(label)
    val intent=Intent(Intent.ACTION_VIEW,Uri.parse("geo:$location?q=$q"))
    runCatching{context.startActivity(intent)}.recoverCatching{
        context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse("https://www.google.com/maps/search/?api=1&query=$q")))
    }.onFailure{n.message("No maps app is available.")}
}

@Composable internal fun MapPicker(f:Flight,close:()->Unit){
    val c=LocalContext.current
    val n=nav
    AlertDialog(onDismissRequest=close,title={Text("Open in Maps")},text={
        Column {
            val view=f.guidance(now)
            for(stop in listOfNotNull(view.departure,view.arrival)){
                Line(Icons.Rounded.Place,stop.airport.code+" · "+stop.airport.city,
                    stop.terminalLabel.takeIf{it.isNotBlank()} ?: stop.airport.name){
                    close();openMaps(c,n,stop)
                }
            }
        }
    },confirmButton={TextButton(close){Text("Cancel")}})
}

@Serializable
data class LocalLeavePlan(val travel:Int,val airport:Int,val margin:Int,val activities:List<AirportActivity> = emptyList()){
    fun at(f:Flight):Long {
        // Follow schedule changes without advising a later departure based only on an estimated delay.
        val anchor=min(f.originalStart,f.start)
        return anchor-(travel+airport+margin)*MINUTE
    }
}
