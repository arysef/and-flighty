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
import android.provider.Settings as SystemSettings
import android.os.Build
import androidx.compose.ui.semantics.Role

@Composable internal fun PreferenceGroup(title:String,content:@Composable ColumnScope.()->Unit) {
    Column(Modifier.fillMaxWidth().padding(top=17.dp)) {
        Text(title.uppercase(Locale.US),Modifier.semantics{heading()}.padding(bottom=7.dp),
            fontSize=15.sp,fontWeight=FontWeight.Medium,letterSpacing=.04.sp,color=ink)
        Rule(0)
        content()
    }
}

@Composable internal fun PreferenceRow(icon:ImageVector,title:String,value:String?=null,last:Boolean=false,open:()->Unit) {
    val density=LocalDensity.current
    Row(Modifier.fillMaxWidth().heightIn(min=55.dp).clickable(role=Role.Button,onClick=open)
        .padding(vertical=12.dp),horizontalArrangement=Arrangement.spacedBy(12.dp),
        verticalAlignment=Alignment.CenterVertically){
        Icon(icon,null,tint=ink,modifier=Modifier.size(23.dp))
        Column(Modifier.weight(1f)) {
            Text(title,color=ink,fontSize=18.sp,lineHeight=22.sp,letterSpacing=(-.22).sp)
            if(!value.isNullOrBlank() && density.fontScale>1.15f)
                Text(value,color=secondary,fontSize=14.sp)
        }
        if(!value.isNullOrBlank() && density.fontScale<=1.15f)
            Text(value,color=secondary,fontSize=15.sp,maxLines=1,overflow=TextOverflow.Ellipsis,
                modifier=Modifier.widthIn(max=104.dp))
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight,null,tint=secondary.copy(.62f),modifier=Modifier.size(22.dp))
    }
    Rule(if(last)0 else 35)
}

@Composable internal fun LiveProgressScreen(){
    val n=nav
    val ui=state
    val context=LocalContext.current
    val current=ui.monitoring?.let{key->ui.library.visible.firstOrNull{it.key==key}}
    val t=now
    val trip=current ?: nextForWidget(ui.library.visible,t,ui.settings.liveFriends)?.takeIf{
        it.phase(t)!=Phase.CANCELLED && !it.isPast(t)
    }
    PageColumn("Live Updates") {
        LivePreview(trip)
        SectionTitle("Track a flight")
        Text("Open a flight, tap the three dots and choose Track on lock screen. Airframe shows the next gate, local time and progress until you stop tracking or the flight ends.")
        if(trip!=null) {
            Action("Open "+trip.code,icon=Icons.Rounded.Flight) {n.detail(trip)}
        }else Action("Find a flight",icon=Icons.Rounded.Search){n.go(Page.Search)}
        if(current!=null)Action("Stop tracking"){n.repo.stop()}
        SheetCard {
            SettingSwitch("Show Friends’ Flights",ui.settings.liveFriends){enabled->n.prefs{it.copy(liveFriends=enabled)}}
        }
        Label("Include flights you follow when suggesting the next flight to track.")
        Label("Tracking runs for up to 5 hours 45 minutes at a time. Android can shorten that window. A network connection is needed for new gate assignments.")
        PreferenceGroup("Display") {
            PreferenceRow(Icons.Rounded.NotificationsActive,"Notification settings") {
                val intent=Intent(SystemSettings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(SystemSettings.EXTRA_APP_PACKAGE,context.packageName)
                runCatching{context.startActivity(intent)}.onFailure{n.message("Open Notifications in Android Settings.")}
            }
            PreferenceRow(Icons.Rounded.LockClock,"Lock Screen Widgets",last=true) {n.go(Page.Widgets(true))}
        }
        Label(if(Build.VERSION.SDK_INT>=36)
            "Your phone controls which updates it can show in the status bar. The full notification is available in the notification shade."
            else "Ongoing updates appear in the notification shade. What you see on the lock screen depends on your privacy settings.")
    }
}

@Composable private fun LivePreview(f:Flight?){
    val t=now
    val view=f?.guidance(t)
    val phase=view?.phase
    val progress=when{
        f==null -> .59f
        phase?.flying==true -> f.progress(t)
        else -> 0f
    }
    Column(Modifier.fillMaxWidth().background(Color(0xff101117),RoundedCornerShape(29.dp))
        .padding(horizontal=20.dp,vertical=19.dp),verticalArrangement=Arrangement.spacedBy(13.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(7.dp)){
            CarrierBadge(f?.carrier?:"AA",17)
            Text(if(f!=null && !f.mine)f.code+" · "+f.owner.ifBlank{"Friend"} else f?.code?:"AA 3",
                modifier=Modifier.weight(1f,fill=false),color=Color.White,fontSize=15.sp,fontWeight=FontWeight.SemiBold,
                maxLines=1,overflow=TextOverflow.Ellipsis)
            Spacer(Modifier.weight(1f))
            Text(if(f==null || prefs.sample)"Sample preview" else "Preview",color=Color(0xffabaeb8),fontSize=13.sp)
        }
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(11.dp)){
            Text(f?.from?.code?:"JFK",color=Color.White,fontWeight=FontWeight.Bold,fontSize=21.sp)
            BoxWithConstraints(Modifier.weight(1f).height(24.dp),contentAlignment=Alignment.CenterStart) {
                val blue=Color(0xff70b6ff)
                val w=(maxWidth-24.dp).coerceAtLeast(0.dp)
                Box(Modifier.fillMaxWidth().height(2.dp).background(Color(0xff384454)))
                Box(Modifier.width(w*progress).height(2.dp).background(blue))
                Icon(Icons.Rounded.Flight,null,Modifier.offset(x=w*progress).rotate(90f).size(24.dp)
                    .background(Color(0xff101117)),tint=blue)
            }
            Text(view?.code?:"LAX",color=Color.White,fontWeight=FontWeight.Bold,fontSize=21.sp)
        }
        Text(if(f==null)"In the air · Arriving in 2h 12m" else
            (if(!state.online)"Offline · " else if(state.stale(f,t))"Saved · " else "")+
                f.trackingSummary(t,prefs.clock24),color=Color(0xffe1e9ff),fontSize=15.sp)
    }
}

@Composable internal fun AppearanceScreen(){
    val n=nav
    val config=prefs
    val options=listOf("System","Light","Dark")
    PageColumn("Appearance") {
        SectionTitle("Color scheme")
        Switcher(options,options.indexOf(config.appearance).coerceAtLeast(0)){i->n.prefs{it.copy(appearance=options[i])}}
        Label("System follows your phone’s appearance throughout the day.")
        val preview=nextPersonalTrip(state.library.visible,now)
        if(preview!=null){
            SectionTitle("Flight preview")
            FlightCard(preview)
        }
        PreferenceGroup("Customize"){
            PreferenceRow(Icons.Rounded.Apps,"App Icon"){n.go(Page.IconsPage)}
            PreferenceRow(Icons.Rounded.Map,"Flight map",last=true){n.go(Page.MapPreferences)}
        }
    }
}

@Composable internal fun OnlineMapSetting() {
    val n=nav
    SettingSwitch("Detailed online maps",prefs.onlineImagery){on->
        n.prefs{it.copy(onlineImagery=on)}
    }
    Label(onlineMapDisclosure,Modifier.padding(start=17.dp,end=17.dp,bottom=12.dp))
}

@Composable internal fun SatelliteCredits(modifier:Modifier=Modifier) {
    val credit=remember {
        val style=TextLinkStyles(SpanStyle(textDecoration=TextDecoration.Underline))
        buildAnnotatedString {
            append("EOxCloudless – ")
            withLink(LinkAnnotation.Url("https://cloudless.eox.at/",style)){append("https://cloudless.eox.at")}
            append(" by ")
            withLink(LinkAnnotation.Url("https://eox.at/",style)){append("EOX IT Services GmbH")}
            append(" (Contains modified Copernicus Sentinel data 2025)\n")
            withLink(LinkAnnotation.Url("https://maps.eox.at/",style)){append("EOX Maps")}
            append("  ·  ")
            withLink(LinkAnnotation.Url("https://creativecommons.org/licenses/by-nc-sa/4.0/",style)){
                append("CC BY-NC-SA 4.0")
            }
        }
    }
    Text(credit,modifier,color=secondary,fontSize=12.sp,lineHeight=17.sp)
}

@Composable internal fun MapPreferences(){
    val n=nav
    val config=prefs
    var options by rememberSaveable{mutableStateOf(false)}
    val t=now
    val library=state.library
    val rows=remember(library,t/MINUTE){
        val all=library.visible.filterNot{it.archived || it.random}
        listOfNotNull(nextPersonalTrip(all,t) ?: all.maxByOrNull{it.start})
    }
    PageColumn("Flight map") {
        RouteMap(n.repo.map,rows,t,Modifier.fillMaxWidth().height(214.dp).clip(RoundedCornerShape(25.dp)),
            night=night,interactive=true,topSpace=4f,bottomSpace=4f)
        SheetCard {
            Line(Icons.Rounded.Layers,"Map layers",value=if(Build.VERSION.SDK_INT<33)"Flat" else config.mapStyle){options=true}
            Rule()
            SettingSwitch("City labels",config.mapLabels){on->n.prefs{it.copy(mapLabels=on)}}
            Rule()
            SettingSwitch("Flight routes",config.mapRoutes){on->n.prefs{it.copy(mapRoutes=on)}}
            if(!config.sample) {
                Rule()
                OnlineMapSetting()
                Rule()
                SettingSwitch("US airport aerial photos",config.airfieldImagery){on->n.prefs{it.copy(airfieldImagery=on)}}
            }
        }
        if(state.connected && !config.sample){
            SectionTitle("Aircraft positions")
            SheetCard {
                SettingSwitch("Live aircraft positions",config.publicPositions) { enabled ->
                    n.livePreview=null
                    n.prefs { it.copy(publicPositions=enabled,keepFlightTracks=enabled && it.keepFlightTracks) }
                }
                Label(positionDisclosure+" Airframe stores an encrypted trail for up to four active flights for 24 hours. Turning this setting off clears those trails.",
                    Modifier.padding(start=17.dp,end=17.dp,bottom=16.dp))
                if(config.publicPositions){
                    Rule()
                    SettingSwitch("Keep tracks after landing",config.keepFlightTracks){on->
                        n.prefs{it.copy(keepFlightTracks=on)}
                    }
                    Label("Save the positions observed while your flight maps are open. Only your own flights are kept, encrypted on this phone. Turning either position setting off, switching to sample trips or disconnecting erases the saved tracks.",
                        Modifier.padding(start=17.dp,end=17.dp,bottom=16.dp))
                }
                Rule()
                SettingSwitch("Nearby air traffic",config.publicTraffic) { enabled ->
                    n.prefs { it.copy(publicTraffic=enabled) }
                }
                Label(trafficDisclosure,Modifier.padding(start=17.dp,end=17.dp,bottom=16.dp))
            }
        }
    }
    if(options)MapOptions{options=false}
}

@Composable internal fun WhatsNewScreen(){
    val n=nav
    PageColumn("What’s New") {
        Text("Airframe ${BuildConfig.VERSION_NAME}",fontSize=31.sp,fontWeight=FontWeight.Bold,letterSpacing=(-1).sp)
        Label("Personal Android build")
        PreferenceGroup("Around the airport"){
            Line(Icons.Rounded.RecordVoiceOver,"Gate and status",
                "See a large gate number, hear the day’s briefing and check your inbound aircraft."){n.go(Page.GateStatus())}
            Rule(52)
            Line(Icons.Rounded.TrackChanges,"Live Updates","Keep a flight visible while your screen is locked."){n.go(Page.LiveProgress)}
            Rule(52)
            Line(airportTower,"Airports","Look up departure boards, weather and offline airport maps."){n.go(Page.Airports)}
        }
        PreferenceGroup("Your travels"){
            Line(Icons.Rounded.Public,"Explore the globe","Pull the flight list down, pinch the map or drag to rotate it."){n.home(Section.TRIPS)}
            Rule(52)
            Line(Icons.Rounded.Book,"Passport","Pick a year to see your flight map, delays and airline history."){n.home(Section.PASSPORT)}
            Rule(52)
            Line(Icons.Rounded.Search,"Smarter search","Try a flight number, airport or city pair."){n.go(Page.Search)}
        }
        Label("Saved trips are available offline. If an edit needs your attention, a notice appears in Settings.")
    }
}

@Composable internal fun PreferenceTitle(title:String,action:(@Composable ()->Unit)?) {
    val n=nav
    Box(Modifier.fillMaxWidth().pullTitle().testTag("preference-title")
        .heightIn(min=60.dp).padding(horizontal=13.dp,vertical=6.dp),
        contentAlignment=Alignment.Center){
        IconButton(n::back,Modifier.size(41.dp).clip(CircleShape).background(divider).align(Alignment.CenterStart)) {
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft,"Back",Modifier.size(31.dp),tint=ink)
        }
        BasicText(title,Modifier.padding(horizontal=51.dp),
            style=LocalTextStyle.current.copy(fontSize=18.sp,lineHeight=22.sp,letterSpacing=(-.3).sp,
                fontWeight=FontWeight.SemiBold,textAlign=TextAlign.Center,color=ink),
            autoSize=TextAutoSize.StepBased(14.sp,18.sp,.5.sp),maxLines=2,overflow=TextOverflow.Ellipsis)
        if(action!=null)Box(Modifier.align(Alignment.CenterEnd)){action()}
    }
}

@Composable internal fun PreferenceSwitch(value:Boolean,enabled:Boolean) {
    val offset=animateFloatAsState(if(value)1f else 0f,
        spring(dampingRatio=.83f,stiffness=620f),label="Switch thumb")
    val color=animateColorAsState(if(value)if(night)Color(0xff2ccb69) else Color(0xff18a54c)
        else if(night)Color(0xff48484e) else Color(0xffc5c6cc),tween(142),label="Switch color")
    val scale=LocalDensity.current.density
    Box(Modifier.size(50.dp,30.dp).graphicsLayer{alpha=if(enabled)1f else .48f}
        .drawBehind{drawRoundRect(color.value,cornerRadius=CornerRadius(size.height*.5f))},
        contentAlignment=Alignment.CenterStart) {
        Box(Modifier.padding(horizontal=2.dp).offset{IntOffset((20*scale*offset.value).roundToInt(),0)}
            .size(26.dp).shadow(2.dp,CircleShape).background(Color.White,CircleShape))
    }
}
