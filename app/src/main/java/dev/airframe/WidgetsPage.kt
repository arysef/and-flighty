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

import android.appwidget.AppWidgetManager
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.asImageBitmap

@Composable internal fun WidgetPreview(kind:WidgetKind,small:Boolean=false) {
    val n=nav
    val ui=state
    val t=now
    val context=LocalContext.current
    val data=remember(kind,ui.library,ui.settings,ui.online,ui.issue,t/MINUTE){
        widgetData(ui,kind,kind==WidgetKind.PASS,t)
    }
    val dark=night
    BoxWithConstraints(Modifier.fillMaxWidth(),contentAlignment=Alignment.Center){
        val width=if(small)minOf(maxWidth,165.dp) else minOf(maxWidth,369.dp)
        val height=if(small)158.dp else if(width>=265.dp)159.dp else 143.dp
        val preview by produceState<ImageBitmap?>(null,kind,data,width,height,dark) {
            // Never leave an old image containing a booking code on screen after opting out.
            value=null
            value=withContext(Dispatchers.Default){
                drawTripTile(context,if(kind==WidgetKind.MEMORY)n.repo.map else null,kind,
                    data,width.value,height.value,night=dark).asImageBitmap()
            }
        }
        Box(Modifier.size(width,height).shadow(5.dp,RoundedCornerShape(25.dp)).clip(RoundedCornerShape(25.dp))
            .background(paper)){
            preview?.let{Image(it,data.description,Modifier.fillMaxSize().testTag("widget-preview-"+kind.route),
                contentScale=ContentScale.FillBounds)}
        }
    }
}

@Composable internal fun WidgetsPage(lock:Boolean){
    val n=nav
    val ui=state
    val context=LocalContext.current
    val manager=remember{AppWidgetManager.getInstance(context)}
    val pins=remember{runCatching{manager?.isRequestPinAppWidgetSupported==true}.getOrDefault(false)}
    fun request(kind:WidgetKind){
        if(!runCatching{manager?.requestPinAppWidget(kind.component(context),null,null)==true}.getOrDefault(false))
            n.message("Long-press the home screen, choose Widgets and find Airframe.")
    }
    PageColumn(if(lock)"Lock Screen Widgets" else "Home Screen Widgets"){
        if(lock) {
            WidgetPreview(WidgetKind.PASS)
            Text("Flight Progress",fontSize=22.sp,fontWeight=FontWeight.SemiBold,letterSpacing=(-.5).sp)
            Text("See the next gate, local times and progress. If your lock screen supports Android widgets, choose Airframe in its widget picker.",
                fontSize=16.sp,lineHeight=22.sp,color=secondary)
            if(pins)Action("Add to Home Screen",icon=Icons.Rounded.Add){request(WidgetKind.PASS)}
            SheetCard {
                SettingSwitch("Show Friends’ Flights",ui.settings.widgetLockFriends){enabled->
                    n.prefs{it.copy(widgetLockFriends=enabled)}
                }
                Rule()
                SettingSwitch("Show seat and booking code",ui.settings.widgetTicket){enabled->
                    n.prefs{it.copy(widgetTicket=enabled)}
                }
            }
            Label("Anyone who can see Flight Progress may be able to read these details. This applies to every copy, including on the home screen.")
            SectionTitle("Live progress")
            SheetCard {
                Line(Icons.Rounded.TrackChanges,"Track on lock screen",
                    "Open a flight to start its ongoing progress notification."){n.go(Page.LiveProgress)}
            }
        }else{
            WidgetPreview(WidgetKind.NEXT)
            Text("Next Flight",fontSize=22.sp,fontWeight=FontWeight.SemiBold,letterSpacing=(-.5).sp)
            Text("Tap for your itinerary, live status and gate details. Resizing changes the amount of information shown.",
                fontSize=16.sp,lineHeight=22.sp,color=secondary)
            if(pins)Action("Add Next Flight",icon=Icons.Rounded.Add){request(WidgetKind.NEXT)}
            SheetCard {
                SettingSwitch("Show Friends’ Flights",ui.settings.widgetHomeFriends){enabled->
                    n.prefs{it.copy(widgetHomeFriends=enabled)}
                }
            }
            WidgetPreview(WidgetKind.MEMORY)
            Text("Travel Memories",fontSize=22.sp,fontWeight=FontWeight.SemiBold,letterSpacing=(-.5).sp)
            Text("Revisit a past trip each day. Tap the widget to open your Passport.",
                fontSize=16.sp,lineHeight=22.sp,color=secondary)
            if(pins)Action("Add Travel Memories",icon=Icons.Rounded.Add){request(WidgetKind.MEMORY)}
            if(!pins)Label("Long-press an empty home screen area, choose Widgets and find Airframe.")
        }
        Label("Widgets work with saved data while offline. Android may delay background updates. Open a flight for its latest status.")
    }
}
