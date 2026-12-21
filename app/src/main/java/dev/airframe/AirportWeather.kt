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


internal fun AirportClimate.degrees(metric:Boolean) = temperature?.let{if(metric)
    "${it.roundToInt()}°C" else "${(it*1.8+32).roundToInt()}°F"}?:"—"
internal fun windLabel(knots:Int?,metric:Boolean)= if(knots==null)"—" else
    if(metric)"${(knots*1.852).roundToInt()} km/h" else "${(knots*1.15077945).roundToInt()} mph"
internal fun AirportClimate.sight(metric:Boolean):String {
    val v=visibility?.takeIf{it.isFinite() && it>=0} ?:return "—"
    val amount=if(metric)v*1.609344 else v
    return String.format(Locale.US,"%.1f",amount).removeSuffix(".0")+(if(unlimited)"+" else "")+
        if(metric)" km" else " mi"
}

// Operational categories published by NOAA's Aviation Weather Center.
// https://aviationweather.gov/gfa/help/  "Flight Category"
internal fun visibilityCategory(mi:Double?)=when{
    mi==null || !mi.isFinite() || mi<0 -> null
    mi<1->3
    mi<3->2
    mi<=5->1
    else->0
}
internal fun ceilingCategory(ft:Int?)=when{
    ft==null->null
    ft<500->3
    ft<1000->2
    ft<=3000->1
    else->0
}
private val ruleCodes=listOf("VFR","MVFR","IFR","LIFR")
private val ruleLabels=listOf("Visual Flight Rules","Marginal VFR","Instrument Flight Rules","Low IFR")
private val ruleTints=listOf(opGreen,Color(0xff3998fb),opRed,Color(0xffe22785))

@Composable private fun SkyIcon(code:Int?) {
    val moon=code in listOf(2,4,9,11,27,48,49)
    val cloudy=code !in listOf(3,4)
    val sun=code in listOf(1,3,8,10,26,50,51)
    val snowy=code in listOf(0,5,12,18,30,32,37,38,45,49,51)
    val rain=code in listOf(6,14,17,19,24,28,34,35,36,47,48,50)
    Box(Modifier.size(83.dp)) {
        if(moon || sun) Icon(if(moon)Icons.Rounded.Nightlight else Icons.Rounded.WbSunny,null,
            Modifier.size(if(cloudy)65.dp else 77.dp).align(Alignment.TopEnd).rotate(if(moon)(-23f) else 0f),
            tint=Color(0xffffc72f))
        if(cloudy)Icon(when{
            snowy->Icons.Rounded.AcUnit
            code in listOf(20,28,34,35,36)->Icons.Rounded.Thunderstorm
            rain->Icons.Rounded.WaterDrop
            code in listOf(29,43,44,52)->Icons.Rounded.Air
            else->Icons.Rounded.Cloud
        },null,Modifier.size(if(moon || sun)56.dp else 70.dp).align(if(moon || sun)Alignment.BottomStart else Alignment.Center),
            tint=if(rain || snowy)Color(0xff67baff) else if(night)Color(0xffcacbd5) else Color(0xff97acca))
    }
}
@Composable private fun CategoryGauge(code:Int?,label:String,value:String,modifier:Modifier) {
    Column(modifier,verticalArrangement=Arrangement.spacedBy(4.dp)) {
        Text(label,fontSize=14.sp,color=secondary)
        FitLine(value,18,ink,Modifier.fillMaxWidth())
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(3.dp)){
            for(i in 3 downTo 0)Box(Modifier.weight(1f).height(4.dp).background(
                ruleTints[i].copy(if(code==null || i==code)1f else .48f),CircleShape))
        }
        if(code!=null)Text(ruleCodes[code],Modifier.fillMaxWidth(),textAlign=TextAlign.End,
            color=if(night)ruleTints[code] else ink,fontWeight=FontWeight.SemiBold,fontSize=12.sp)
    }
}
@Composable private fun WindGauge(label:String,value:Int?,metric:Boolean,modifier:Modifier) {
    val line=divider
    Column(modifier) {
        Text(label,color=secondary,fontSize=14.sp)
        FitLine(windLabel(value,metric),18,ink,Modifier.fillMaxWidth())
        Canvas(Modifier.fillMaxWidth().padding(top=8.dp).height(6.dp)){
            val space=size.width/41f
            for(i in 0..40){
                drawLine(if(i<(value?:0))Color(0xff48b7eb) else line,Offset(i*space,0f),Offset(i*space,size.height),1.25f*density)
            }
        }
    }
}
@Composable internal fun WeatherCard(a:Airport,r:AirportReport,first:Boolean=false) {
    if(first)Spacer(Modifier.height(12.dp)) else AirportDivider()
    AirportHeading("Current Weather",if(prefs.sample)"Sample report · "+a.code else "Official report from "+a.code)
    val w=r.details?.weather
    val metric=prefs.kilometers
    Row(verticalAlignment=Alignment.CenterVertically) {
        Column(Modifier.weight(1f)){
            if(w!=null && w.temperature!=null)Text(w.degrees(metric),fontSize=51.sp,fontWeight=FontWeight.Normal,
                letterSpacing=(-1.95).sp,lineHeight=56.sp)
            if(r.weather.isNotBlank())Text(r.weather,fontWeight=FontWeight.SemiBold,fontSize=18.sp)
        }
        w?.icon?.let{SkyIcon(it)}
    }
    if(w!=null) {
        val rule=w.rules?.takeIf{it in ruleLabels.indices}
        if(rule!=null || w.visibility!=null || w.ceiling!=null){
            Spacer(Modifier.height(18.dp))
            Column(Modifier.fillMaxWidth().background(paper,RoundedCornerShape(13.dp)).padding(12.dp),
                verticalArrangement=Arrangement.spacedBy(10.dp)){
                if(rule!=null)Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(7.dp)){
                    Text(ruleCodes[rule],Modifier.background(ruleTints[rule],RoundedCornerShape(4.dp))
                        .padding(horizontal=6.dp,vertical=2.dp),fontSize=14.sp,fontWeight=FontWeight.SemiBold,
                        color=if(rule<2)Color(0xff061c25) else Color.White)
                    FitLine(ruleLabels[rule],16,if(night)ruleTints[rule] else ink,Modifier.weight(1f))
                }
                Row(horizontalArrangement=Arrangement.spacedBy(13.dp)){
                    CategoryGauge(ceilingCategory(w.ceiling)?:if(rule!=null && w.ceiling==null)0 else null,
                        "Cloud ceiling",w.ceiling?.let{if(metric)"${(it*.3048).roundToInt().usNumber()} m" else "${it.usNumber()} ft"}
                        ?:if(w.updated!=null)"None" else "—",Modifier.weight(1f))
                    CategoryGauge(visibilityCategory(w.visibility),"Visibility",w.sight(metric),Modifier.weight(1f))
                }
            }
        }
        if(w.wind!=null || w.gust!=null){
            Row(Modifier.fillMaxWidth().padding(top=17.dp),verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.spacedBy(12.dp)){
                WindGauge("Wind",w.wind,metric,Modifier.weight(1f))
                Column(horizontalAlignment=Alignment.CenterHorizontally){
                    if(w.direction!=null && !w.variable) Icon(Icons.Rounded.Navigation,null,Modifier
                        .size(31.dp).border(1.dp,divider,CircleShape).padding(4.dp).rotate(w.direction.toFloat()),tint=tint)
                    Label(when{w.variable->"VRB";w.direction!=null->"${w.direction}°";else->"—"})
                }
                WindGauge("Gusts",w.gust,metric,Modifier.weight(1f))
            }
        }
        w.warnings.forEach{NoticeDetail(it)}
    }
    val stamp=w?.updated
    val source=if(stamp!=null) "METAR · "+a.format(stamp,if(prefs.clock24)"HH:mm z" else "h:mm a z")+
        " · "+duration((now-stamp).coerceAtLeast(0L))+" ago" else "METAR"
    if(r.metar.isNotBlank() || !w?.parsed.isNullOrBlank()) {
        Spacer(Modifier.height(8.dp))
        NoticeDetail(AirportNotice("","",2,source,
            listOf(w?.parsed.orEmpty(),r.metar).filter{it.isNotBlank()}.distinct().joinToString("\n\n")))
    }
}
