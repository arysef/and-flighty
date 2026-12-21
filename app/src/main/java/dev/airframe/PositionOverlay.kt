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

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle

internal const val onlineMapDisclosure="Loads satellite imagery over Wi-Fi and cellular data. EOX sees the map area and your IP address. Requests omit flight IDs, account details and your phone’s GPS location."
internal const val positionDisclosure="While the flight map is open, Airframe sends the aircraft’s public callsign to adsb.lol for live positions. Coverage varies. No Flighty account details are sent."

internal data class PositionDisplay(
    val key:CommercialTrack?,val permitted:Boolean,val readings:Observations,val active:PlaneFix?,
    val estimatedAt:Long?=null,val landed:Boolean=false,val pastEstimate:Boolean=false,
)

// Follow the same interpolation as the aircraft glyph, including the
// portion after the last real observation. Never manufacture a live fix.
internal fun PositionDisplay.estimateForMap(f:Flight,at:Long):Point? {
    if(active!=null || landed || pastEstimate || !f.showAircraft(at,null))return null
    val arc=observedArc(f,84)
    if(arc!=null) {
        val i=arc.index.toInt().coerceIn(0,arc.points.lastIndex-1)
        return greatCircle(arc.points[i],arc.points[i+1],(arc.index-i).toDouble())
    }
    return greatCircle(f.from.pos?:return null,f.destination.pos?:return null,f.progress(at).toDouble())
}

/** No polling off screen. Permission for one flight expires with this app session. */
@Composable
internal fun rememberPosition(flight:Flight?,visible:Boolean=true):PositionDisplay? {
    val n=nav
    val ui=state
    val t=now
    if(flight==null)return null
    val lines=ui.library.cloud.carriers
    if(flight.phase(t)!=Phase.EN_ROUTE || flight.isPast(t)){
        // This branch only reads an account-owned file. It never starts a poll,
        // queries an old callsign or reports a position as live after landing.
        if(!ui.settings.recordTracks || !ui.connected || flight.user!=ui.library.cloud.accountId)return null
        val leg=remember(flight,lines,t/MINUTE){
            CommercialTrack.landed(flight,lines,t)
        }?:return null
        return key(leg,flight.user,n.repo){
            val saved by produceState<Observations?>(null){
                value=n.repo.savedTrack(leg)
            }
            saved?.let{PositionDisplay(leg,true,it,null,landed=true)}
        }
    }
    val key=remember(flight,lines,ui.connected,t/MINUTE){
        if(ui.connected && !ui.settings.sample)CommercialTrack.forFlight(flight,lines,t) else null
    }
    val consent=key!=null && (ui.settings.publicPositions || n.livePreview==key.flightId)
    val owner=LocalLifecycleOwner.current
    val retained=ui.settings.publicPositions && ui.connected && !flight.sharedTraveler &&
        flight.user==ui.library.cloud.accountId
    val currentTrack by rememberUpdatedState(key)
    var history by remember(key?.identity,consent,retained,ui.library.cloud.accountId){
        mutableStateOf(if(consent)n.repo.positionsFor(key,retained,t) else Observations())
    }
    val hasData=ui.online && consent && visible
    LaunchedEffect(key?.identity,hasData,owner,retained,ui.library.cloud.accountId){
        if(hasData)owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while(isActive) {
                val leg=currentTrack?:break
                if(leg.identity!=key?.identity)break
                history=n.repo.updatePositions(leg,retained)
                delay(n.repo.positions.positionDelay(leg))
            }
        }
    }
    val recent=history.fresh(t)
    return PositionDisplay(key,consent,history,recent,t.takeIf{recent==null && history.samples.isNotEmpty()},
        pastEstimate=recent==null && !flight.mayEstimatePosition(t))
}

@Composable
internal fun PositionMark(data:PositionDisplay?,modifier:Modifier=Modifier,photo:Boolean=false) {
    if(data==null)return
    val n=nav
    val t=now
    val fix=data.active
    val key=data.key
    val age=fix?.let{((t-it.time)/1000).coerceAtLeast(0)}
    val isOnline=state.online
    val live=data.permitted && fix!=null && isOnline
    val label=when {
        data.landed -> "Saved track · "+if(data.readings.observedMillis<MINUTE)"<1m" else duration(data.readings.observedMillis)
        live -> (if(photo)"USGS · " else "")+"adsb.lol · "+(if(age!!<5)"now" else "${age}s")
        !isOnline && data.permitted && fix!=null -> "Last position · ${age}s"
        data.pastEstimate -> "No recent position"
        !isOnline -> "Estimated position"
        key==null || data.permitted -> "Estimated position"
        else -> "Estimated · Live map"
    }
    var info by remember { mutableStateOf(false) }
    Row(modifier.clip(CircleShape).background(Color.Black.copy(.66f))
        .clickable(onClickLabel="Aircraft position source") { info=true }.padding(horizontal=10.dp,vertical=6.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(5.dp)){
        if(live)Box(Modifier.size(6.dp).background(Color(0xff26e893),CircleShape))
        BasicText(label,style=LocalTextStyle.current.copy(color=Color.White,fontSize=11.sp,lineHeight=14.sp,
            fontWeight=FontWeight.Medium,letterSpacing=(-.08).sp),
            maxLines=1,autoSize=TextAutoSize.StepBased(9.sp,11.sp,.5.sp))
    }
    if(info) {
        val last=data.readings.samples.lastOrNull()
        AlertDialog(onDismissRequest={info=false},title={Text(if(data.landed)"Saved flight track" else if(live)"Aircraft position" else if(fix!=null)"Last position" else if(data.pastEstimate)"No recent position" else "Estimated position")},
            text={
                Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                    if (last!=null) {
                        val zone=if(data.landed)java.time.ZoneOffset.UTC else ZoneId.systemDefault()
                        val pattern=if(data.landed)"MMM d, yyyy · HH:mm:ss 'UTC'" else if(prefs.clock24)"HH:mm:ss" else "h:mm:ss a"
                        val local=Instant.ofEpochMilli(last.time).atZone(zone)
                            .format(DateTimeFormatter.ofPattern(pattern,Locale.US))
                        Text("Last observation · "+local+"\n"+last.direction(prefs),
                            fontWeight=FontWeight.Medium)
                        Text(String.format(Locale.US,"%.4f°, %.4f°",last.point.lat,last.point.lon)+
                            (last.track?.let{"   ·   "+it.roundToInt()+"°"}?:""))
                    }
                    Text(if(data.landed)
                        "The solid line joins positions observed by this phone. The dashed line estimates the rest, including gaps in reception. The duration counts only intervals between nearby observations."
                        else if(live)
                        "The plane marks the last received position. The solid trail connects observations. Dashed lines estimate the rest of the route. Speed is over the ground. Altitude is reported by the aircraft."
                        else if(fix!=null)"The map shows the last position received before this phone went offline. It will switch to an estimate after 90 seconds."
                        else if(data.pastEstimate)"The estimated arrival time has passed. The map shows the route until a new estimate or aircraft position is available."
                        else if(last!=null)"No recent position is available. The marker estimates progress from the last observation toward the destination. Dashed lines are estimates."
                        else if(data.permitted)"No recent position is available. The map estimates progress using departure and arrival times."
                        else "The map estimates progress from takeoff and arrival times.")
                    if(key!=null) {
                        Text("Callsign  "+key.call,fontWeight=FontWeight.SemiBold)
                        if(data.landed)Text(data.readings.samples.size.toString()+" observations · Saved on this phone")
                        else Text(positionDisclosure)
                        Label("Aircraft data © adsb.lol contributors · ODbL 1.0")
                    }
                    if(!prefs.sample && prefs.onlineImagery){
                        Label(onlineMapDisclosure)
                        SatelliteCredits()
                    }
                }
            },
            confirmButton={
                if(key==null)TextButton({info=false}){Text("Done")}
                else if(!data.permitted)TextButton({n.livePreview=key.flightId;info=false}){
                    Text("Use for this flight")
                } else if(prefs.publicPositions)TextButton({info=false;n.go(Page.Settings)}){Text("Settings")}
                else TextButton({n.livePreview=null;n.repo.positions.clear();info=false}){Text("Use estimates")}
            },dismissButton={if(key!=null)TextButton({info=false}){Text(if(data.permitted)"Done" else "Cancel")}}
        )
    }
}

@Composable
internal fun PositionNumbers(data:PositionDisplay?,modifier:Modifier=Modifier) {
    val reading=data?.active?:return
    val text=reading.direction(prefs)
    if(text.isEmpty())return
    Row(modifier.clip(CircleShape).background(Color(0xB0202626)).padding(horizontal=10.dp,vertical=5.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(5.dp)) {
        Icon(Icons.Rounded.Speed,"Ground speed and altitude",Modifier.size(15.dp),tint=Color.White.copy(.91f))
        val readingText=text.replace("   ·   ","  ·  ").uppercase(Locale.US)
        BasicText(readingText,style=LocalTextStyle.current.copy(color=Color.White,fontWeight=FontWeight.Medium,
            fontSize=14.sp,lineHeight=18.sp,letterSpacing=(-.18).sp),maxLines=1,
            autoSize=TextAutoSize.StepBased(10.sp,14.sp,.5.sp))
    }
}

@Composable internal fun OfflineBadge(modifier:Modifier=Modifier,flight:Flight?=null) {
    var detail by remember {mutableStateOf(false)}
    val library=state.library
    val connected=state.connected
    val stamp=if(connected)flight?.let{state.checked(it)} ?: library.cloud.refreshedAt else 0L
    val stampText=if(stamp>0) "Last updated "+Instant.ofEpochMilli(stamp).atZone(ZoneId.systemDefault())
        .format(DateTimeFormatter.ofPattern(if(prefs.clock24)"MMM d, HH:mm" else "MMM d, h:mm a",Locale.US)) else ""
    Row(modifier.clip(CircleShape).background(Color(0xb72c3234)).clickable{detail=true}
        .padding(horizontal=9.dp,vertical=6.dp),verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        Icon(Icons.Rounded.CloudOff,null,Modifier.size(14.dp),tint=Color.White)
        Text("Offline",color=Color.White,fontSize=14.sp,lineHeight=17.sp,fontWeight=FontWeight.Medium)
        Icon(Icons.Rounded.Info,"About offline mode",Modifier.size(15.dp),tint=Color.White.copy(.65f))
    }
    if(detail)AlertDialog(onDismissRequest={detail=false},title={Text("Offline Mode")},
        text={Column(verticalArrangement=Arrangement.spacedBy(10.dp)) {
            Text("Times and positions are estimated from the latest saved flight information. Gates and baggage claims can change.")
            if(stampText.isNotEmpty())Text(stampText,fontWeight=FontWeight.Medium)
            if(library.hasWrites())Text("This phone has changes waiting to sync.")
            if(connected)Text("Airframe will check for updates automatically when you reconnect.")
            else if(prefs.sample)Text("You’re viewing sample flights.")
        }},confirmButton={TextButton({detail=false}){Text("Done")}})
}
