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


import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

/** Do not initialize a TTS service until the user taps Listen. The selected
 * voice must be installed and capable of synthesis without a connection. */
private class GateReader(private val app:Context) {
    var playing by mutableStateOf(false)
        private set
    var unavailable by mutableStateOf(false)
        private set
    private var generation=0
    private val main=Handler(Looper.getMainLooper())
    private var speech:TextToSpeech?=null
    private val timeout=Runnable{if(playing)fail()}
    fun stop() {
        generation++
        main.removeCallbacks(timeout)
        playing=false
        speech?.let{engine->runCatching{engine.stop()};runCatching{engine.shutdown()}}
        speech=null
    }
    private fun fail() { stop();unavailable=true }
    fun play(words:String) {
        stop()
        unavailable=false
        playing=true
        val version=generation
        main.postDelayed(timeout,7_000)
        try {
            speech=TextToSpeech(app) {status->main.post {
                if(generation!=version)return@post
                val engine=speech
                if(status!=TextToSpeech.SUCCESS || engine==null){fail();return@post}
                try {
                    val voice=engine.voices.orEmpty().asSequence()
                        .filter{it.locale.language=="en" && !it.isNetworkConnectionRequired &&
                            TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty()}
                        .sortedWith(compareByDescending<android.speech.tts.Voice>{it.locale==Locale.US}
                            .thenByDescending{it.quality}).firstOrNull()
                    if(voice==null || engine.setVoice(voice)!=TextToSpeech.SUCCESS){fail();return@post}
                    engine.setOnUtteranceProgressListener(object:UtteranceProgressListener(){
                        override fun onStart(id:String?) {main.post{
                            if(version==generation){
                                main.removeCallbacks(timeout)
                                main.postDelayed(timeout,60_000)
                            }
                        }}
                        override fun onDone(id:String?) {main.post{if(version==generation)stop()}}
                        @Deprecated("Called on older engines")
                        override fun onError(id:String?) {main.post{if(version==generation)fail()}}
                    })
                    if(engine.speak(words,TextToSpeech.QUEUE_FLUSH,null,"airframe.status")!=TextToSpeech.SUCCESS)fail()
                }catch(_:RuntimeException){fail()}
            }}
        }catch(_:RuntimeException){fail()}
    }
}

@Composable private fun ReadBrief(words:String,flight:Flight,phase:Phase) {
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    val app=LocalContext.current.applicationContext
    val reader=remember(app){GateReader(app)}
    DisposableEffect(words,flight.key,phase,lifecycle){
        val observer=LifecycleEventObserver{_,e->if(e==Lifecycle.Event.ON_PAUSE)reader.stop()}
        lifecycle.addObserver(observer)
        onDispose{lifecycle.removeObserver(observer);reader.stop()}
    }
    Line(if(reader.playing)Icons.Rounded.StopCircle else Icons.AutoMirrored.Rounded.VolumeUp,
        if(reader.playing)"Stop reading" else "Read flight status aloud",
        if(reader.unavailable)"No installed English voice available. Check Text-to-speech settings."
        else "Uses an installed Android voice.") {
        if(reader.playing)reader.stop() else reader.play(words)
    }
}

@Composable internal fun GateStatusScreen(key:String?) {
    val n=nav
    val ui=state
    val t=now
    val flight=if(key==null)nextPersonalTrip(ui.library.visible,t)
        else ui.library.visible.firstOrNull{it.key==key}
    val checked=flight?.let{ui.checked(it)} ?:0L
    val cloud=ui.connected && !ui.settings.sample
    LaunchedEffect(cloud,ui.online){
        if(cloud && ui.online)n.repo.refresh(manual=false,minAge=20_000L)
    }
    PageColumn("Gate and status",action={
        if(cloud && ui.online)IconButton({n.run{n.repo.refresh()}},enabled=!ui.syncing){
            Icon(Icons.Rounded.Refresh,"Refresh flight status")
        }
    }) {
        if(flight==null) {
            Blank(Icons.Rounded.FlightTakeoff,if(key==null)"No upcoming flights" else "Flight unavailable",
                if(key==null)"Add your next flight to check its gate here." else "This trip is no longer saved.",
                "Add flight"){n.go(Page.Search)}
            return@PageColumn
        }
        val info=flight.brief(t)
        val today=flight.dayOf(t,prefs.kilometers,prefs.clock24)
        val next=ui.library.transfers.firstOrNull{it.arrival.key==flight.key}
        val editable=ui.library.local.any{it.key==flight.key} || flight.user==ui.library.cloud.accountId || prefs.sample
        var leave by remember(flight.key){mutableStateOf(false)}
        if(leave && editable && today?.leave!=null) LeaveEditor(flight){leave=false}
        var checkIn by remember(flight.key){mutableStateOf(false)}
        if(checkIn)CheckInSheet(flight){checkIn=false}
        val port=info.stop.airport
        val warning=when{
            prefs.sample->"Sample flight"
            flight.manual->"Manual entry"
            !ui.online->"Offline. Check airport displays"
            ui.stale(flight,t)->"Last saved status. Check airport displays"
            !cloud->"Saved flight"
            else->""
        }
        val whenChecked=if(!cloud || checked==0L || flight.manual)"" else "Updated "+eventTime(checked,
            if(prefs.clock24)"MMM d, HH:mm" else "MMM d, h:mm a")
        val color=when{
            info.phase==Phase.CANCELLED || info.phase==Phase.DIVERTED->Color(0xffffc8c4)
            info.possible->Color(0xffdcd2ff)
            info.assigned->Color(0xffffd43c)
            else->Color(0xffe0e8f2)
        }
        if(warning.isNotEmpty())Row(verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(8.dp)){
            Icon(if(!ui.online)Icons.Rounded.CloudOff else Icons.Rounded.Info,null,Modifier.size(20.dp),tint=amber)
            Text(warning,color=amber,fontWeight=FontWeight.SemiBold)
        }
        SheetCard {
            Row(Modifier.fillMaxWidth().padding(horizontal=17.dp,vertical=15.dp),
                verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
                CarrierBadge(flight.carrier,23)
                Column(Modifier.weight(1f)) {
                    Text(flight.code+"  ·  "+flight.from.format(flight.originalStart,"EEE, MMM d"),
                        fontWeight=FontWeight.SemiBold,fontSize=16.sp)
                    Text(flight.from.city+" → "+flight.guidance(now).city,color=secondary,fontSize=14.sp)
                }
            }
            Column(Modifier.fillMaxWidth().background(Color(0xff171d26)).padding(horizontal=17.dp,vertical=19.dp),
                verticalArrangement=Arrangement.spacedBy(11.dp)){
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,
                    horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    Icon(if(info.departure)Icons.Rounded.FlightTakeoff else Icons.Rounded.FlightLand,
                        null,Modifier.size(25.dp),tint=Color.White)
                    FitLine(if(info.phase==Phase.DIVERTED)flight.guidance(now).original else port.code+"   "+info.direction,18,Color.White,Modifier.weight(1f))
                    if(info.terminal.isNotBlank())Text(info.terminal,color=Color.White,fontSize=15.sp,
                        fontWeight=FontWeight.Medium,modifier=Modifier.widthIn(max=132.dp))
                }
                Column(Modifier.fillMaxWidth().background(color,RoundedCornerShape(14.dp))
                    .padding(horizontal=13.dp,vertical=12.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                    Text(info.name,color=Color(0xff111821),fontWeight=FontWeight.SemiBold,fontSize=18.sp)
                    FitLine(info.value.ifBlank{"Unassigned"},
                        if(info.assigned || info.possible)74 else 34,Color(0xff111821),
                        Modifier.heightIn(min=53.dp),FontWeight.Bold,minimum=16)
                    if(info.possible)Text("Not confirmed",fontSize=14.sp,fontWeight=FontWeight.SemiBold,color=Color(0xff29243b))
                }
                if(info.time!=null)Row(verticalAlignment=Alignment.CenterVertically,
                    horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f)){
                        Text(info.timeKind,color=Color.White.copy(.76f),fontSize=13.sp)
                        Text(port.format(info.time,"EEE, MMM d · z"),color=Color.White,fontSize=16.sp,fontWeight=FontWeight.Medium)
                    }
                    FitLine(port.clock(info.time,prefs.clock24),27,Color.White,Modifier.widthIn(max=145.dp))
                }
                if(info.belt.isNotBlank())Row(verticalAlignment=Alignment.CenterVertically,
                    horizontalArrangement=Arrangement.spacedBy(9.dp)){
                    Icon(Icons.Rounded.Luggage,null,Modifier.size(21.dp),tint=Color.White)
                    Text("Baggage claim "+info.belt,color=Color.White,fontWeight=FontWeight.SemiBold)
                }
            }
            Column(Modifier.fillMaxWidth().padding(horizontal=17.dp,vertical=15.dp),
                verticalArrangement=Arrangement.spacedBy(4.dp)){
                val status=if(info.departure && info.stop.boarding.isNotBlank())info.stop.boardingReport(t,prefs.clock24) else info.summary
                Text(status,color=flight.color(),fontWeight=FontWeight.Bold,fontSize=19.sp)
                if(whenChecked.isNotBlank())Label(whenChecked)
            }
        }
        if(info.assigned)Action("Open gate map",icon=Icons.Rounded.Map){
            n.go(info.stop.airfield(info.departure,flight.key))
        }
        if(next!=null)ConnectionLink(next,flight.key)
        if(today!=null)TravelBriefRows(flight,today,editable){leave=true}
        SheetCard {
            if(editable && !flight.crewMode)flight.checkInWindow(t)?.let{window->
                CheckInEntry(flight,window){checkIn=true}
                Rule(53)
            }
            ReadBrief(info.speech(flight,warning,today),flight,info.phase)
            Rule(53)
            Line(Icons.Rounded.Flight,"Flight details") {
                if(n.stack.dropLast(1).lastOrNull()?.let{(it.page as? Page.Detail)?.original?.key}==flight.key)
                    n.back() else n.detail(flight)
            }
        }
    }
}

@Composable private fun TravelBriefRows(flight:Flight,brief:DayOfBrief,editable:Boolean,onLeave:()->Unit) {
    val n=nav
    SheetCard {
        if(brief.leave!=null){
            Line(Icons.Rounded.DirectionsCar,"Leave for the airport",brief.leave,
                click=onLeave.takeIf{editable})
        }
        if(brief.summary!=null && brief.incoming!=null) {
            if(brief.leave!=null)Rule(53)
            val summary=brief.summary
            Line(Icons.Rounded.FlightLand,summary.title,summary.detail,
                color=if(summary.attention)amber else tint) {
                n.previousFlight(flight,brief.incoming)
            }
        }
        brief.airports.forEachIndexed{i,port->
            if(i>0 || brief.leave!=null || brief.summary!=null)Rule(53)
            val stop=port.stop
            val warning=port.warnings.isNotEmpty() || port.delay!=null
            val extra=if(port.saved && stop.weatherUpdated!=null && (port.forecast!=null || port.warnings.isNotEmpty()))
                stop.airport.format(stop.weatherUpdated,if(prefs.clock24)"MMM d · HH:mm z" else "MMM d · h:mm a z") else null
            val desc=listOfNotNull(port.forecast,extra,port.delay).plus(port.warnings).joinToString("\n")
            Line(when{
                warning->Icons.Rounded.WarningAmber
                port.forecast!=null->Icons.Rounded.Cloud
                else->Icons.Rounded.Schedule
            },port.title,desc,color=if(warning)amber else tint) {n.port(stop.airport)}
        }
        brief.notices.forEachIndexed{i,notice->
            if(i>0 || brief.airports.isNotEmpty() || brief.leave!=null || brief.summary!=null)Rule(53)
            val port=notice.port(flight)
            Line(Icons.Rounded.Info,notice.heading(),notice.description(flight,brief.at,prefs.clock24),
                color=if(notice.starts!=null && brief.at<notice.starts)tint else amber,
                click=if(port==null)null else ({n.port(port)}))
        }
    }
}
