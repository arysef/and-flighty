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

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

@Composable internal fun UnitsScreen() {
    val n=nav
    val settings=prefs
    PageColumn("Units") {
        Text("Choose how aircraft measurements appear on this phone.",color=secondary,
            fontSize=18.sp,lineHeight=24.sp)
        Spacer(Modifier.height(7.dp))
        fun option(index:Int)=index.coerceAtLeast(0)
        val speeds=listOf("mph","km/h","kt")
        val height=listOf("ft","km","m","FL")
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
            Icon(Icons.Rounded.Speed,null,Modifier.size(22.dp))
            Text("Aircraft Speed",fontSize=18.sp,fontWeight=FontWeight.SemiBold)
        }
        Label("Speed relative to the ground.")
        Switcher(speeds,option(speeds.indexOf(settings.speedUnit))) { i->n.prefs{it.copy(speedUnit=speeds[i])} }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
            Icon(Icons.Rounded.Height,null,Modifier.size(22.dp))
            Text("Altitude",fontSize=18.sp,fontWeight=FontWeight.SemiBold)
        }
        Label("Flight levels use hundreds of feet of pressure altitude. A reading of 35,000 feet appears as FL350.")
        Switcher(height,option(height.indexOf(settings.flightAltitudeUnit))){i->n.prefs{it.copy(flightAltitudeUnit=height[i])}}
        val preview=PlaneFix(Point(0.0,0.0),0L,475.0,35000,0.0)
        SectionTitle("Map preview")
        Row(Modifier.align(Alignment.CenterHorizontally).clip(CircleShape).background(Color(0xff252931))
            .padding(horizontal=15.dp,vertical=11.dp),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(7.dp)) {
            Icon(Icons.Rounded.Flight,null,Modifier.size(19.dp).rotate(45f),tint=Color.White)
            Text(preview.direction(settings).uppercase(Locale.US),fontWeight=FontWeight.SemiBold,color=Color.White)
        }
        SectionTitle("Time and distance")
        SheetCard {
            SettingSwitch("24-hour time",settings.clock24){v->n.prefs{it.copy(clock24=v)}}
            Rule()
            SettingSwitch("Kilometers",settings.kilometers){v->n.prefs{it.copy(kilometers=v)}}
        }
    }
}

internal enum class LauncherStyle(val key:String,val label:String,val subtitle:String,val image:Int) {
    Classic("launcher","Airframe","Polished silver",R.mipmap.ic_launcher),
    Lamps("lamps","Night flight","Navigation lights",R.mipmap.ic_lamps),
    Atlas("atlas","Atlas","Around the world",R.mipmap.ic_atlas),
    Board("flip","Departures","Split-flap display",R.mipmap.ic_flip),
    Spectrum("spectrum","Pride","Rainbow contrails",R.mipmap.ic_spectrum),
    Swift("swift","Supersonic","Delta wing",R.mipmap.ic_swift),
    Landing("landing","Final approach","Runway lights",R.mipmap.ic_landing);
    internal fun id(context:Context)=ComponentName(context.packageName,
        if(this==Classic)"dev.airframe.MainActivity" else "dev.airframe.icon."+key)
    fun enabled(context:Context):Boolean {
        return when(context.packageManager.getComponentEnabledSetting(id(context))) {
            PackageManager.COMPONENT_ENABLED_STATE_DEFAULT ->this==Classic
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED ->true
            else->false
        }
    }
    fun applyTo(context:Context) {
        val pm=context.packageManager
        val others=entries.filter{it!=this && it.enabled(context)}
        val enable=PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        val disable=PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        val flags=PackageManager.DONT_KILL_APP
        if(Build.VERSION.SDK_INT>=33){
            pm.setComponentEnabledSettings(listOf(PackageManager.ComponentEnabledSetting(id(context),enable,flags))+
                others.map{PackageManager.ComponentEnabledSetting(it.id(context),disable,flags)})
        }else {
            // Enable first so that interruption on older systems cannot hide the app.
            pm.setComponentEnabledSetting(id(context),enable,flags)
            others.forEach{pm.setComponentEnabledSetting(it.id(context),disable,flags)}
        }
        FlightShortcut.publish(context)
    }
    companion object {
        fun current(context:Context)=entries.firstOrNull{it.enabled(context)}?:Classic
    }
}

@Composable internal fun IconPicker() {
    val n=nav
    val context=LocalContext.current
    var selected by remember{mutableStateOf(LauncherStyle.current(context))}
    var changing by remember{mutableStateOf(false)}
    PageColumn("App Icon") {
        SectionTitle("Choose your app icon")
        SheetCard {
            for(style in LauncherStyle.entries) {
                val on=style==selected
                val image=remember(style){
                    val art=checkNotNull(context.getDrawable(style.image))
                    val size=(context.resources.displayMetrics.density*62).roundToInt().coerceIn(96,340)
                    val bmp=android.graphics.Bitmap.createBitmap(size,size,android.graphics.Bitmap.Config.ARGB_8888)
                    art.setBounds(0,0,size,size)
                    art.draw(android.graphics.Canvas(bmp))
                    bmp.asImageBitmap()
                }
                if(style!=LauncherStyle.Classic)Rule(80)
                Row(Modifier.fillMaxWidth().clickable(enabled=!changing) {
                    if(!on) {
                        changing=true
                        n.run{
                            try{
                                selected=withContext(Dispatchers.IO){
                                    style.applyTo(context)
                                    LauncherStyle.current(context)
                                }
                            } finally {changing=false}
                        }
                    }
                }.semantics{this.selected=on}.padding(horizontal=13.dp,vertical=12.dp),
                    verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(13.dp)) {
                    Image(image,null,Modifier.size(54.dp))
                    Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)){
                        Text(style.label,fontSize=17.sp,fontWeight=FontWeight.SemiBold)
                        Text(style.subtitle,color=secondary,fontSize=14.sp,lineHeight=17.sp)
                    }
                    if(on)Icon(Icons.Rounded.CheckCircle,"Selected",Modifier.size(23.dp),tint=tint)
                }
            }
        }
        Label("Android may take a moment to refresh your Home screen. Some launchers move the icon when you change it.")
    }
}
