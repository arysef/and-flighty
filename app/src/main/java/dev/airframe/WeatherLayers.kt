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

@Composable internal fun activeRadar():WeatherLayer? {
    val repo=nav.repo
    val product=prefs.radarProduct
    if(product !in 0..1 || prefs.sample || !state.connected)return null
    val online=state.online
    val active=LocalPanelVisible.current
    val host=LocalLifecycleOwner.current
    LaunchedEffect(host,repo,product,online,active) {
        if(active)host.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED){repo.weather.maintain(repo,product,online)}
    }
    val weather by repo.weather.status.collectAsState()
    return weather.layer?.takeIf{it.product==product}
}

private val rain=listOf(0xff4ad058,0xffe1f30d,0xffffa608,0xffff301b,0xffff46ca)
private val snow=listOf(0xffdfedff,0xff92b6ff,0xff4389ff,0xff2855fa,0xff162587)
@Composable internal fun BoxScope.RadarLegend(large:Boolean=false,inFlight:Boolean=false) {
    if(!state.connected || prefs.radarProduct !in 0..1)return
    val weather by nav.repo.weather.status.collectAsState()
    val product=prefs.radarProduct
    val layer=weather.layer?.takeIf{it.product==product}
    val saved=!state.online || weather.failed || (layer!=null && now-layer.refreshAt >5*MINUTE)
    var options by remember{mutableStateOf(false)}
    val stamp=when {
        layer==null && !state.online->"Offline · No saved weather"
        layer==null && weather.failed->"Weather unavailable"
        layer==null->"Updating weather…"
        else -> {
            val name=when{
                layer.incomplete->"Partial"
                product==1->"Estimate"
                else->"US radar"
            }
            val pattern=when{
                now-layer.fetched>=12*HOUR->"MMM d HH:mm"
                prefs.clock24->"HH:mm"
                else->"h:mm a"
            }
            val date=Instant.ofEpochMilli(layer.fetched).atZone(ZoneId.systemDefault())
                .format(DateTimeFormatter.ofPattern(pattern,Locale.US))
            (if(saved)"Saved · " else "")+name+" · "+date
        }
    }
    Column(Modifier.align(Alignment.TopCenter).then(if(inFlight)Modifier else Modifier.statusBarsPadding())
        .padding(top=if(large)16.dp else 9.dp,start=60.dp,end=60.dp)
        .clip(RoundedCornerShape(16.dp))
        .background(Color(0xdf21252f)).clickable{options=true}
        .padding(vertical=5.dp,horizontal=11.dp),horizontalAlignment=Alignment.CenterHorizontally){
        if(layer!=null)Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)){
            for((name,colors) in listOf("Rain" to rain,"Snow" to snow)){
                Text(name,color=Color.White,fontSize=11.sp,fontWeight=FontWeight.Medium)
                Row(horizontalArrangement=Arrangement.spacedBy(1.8.dp)){
                    for(color in colors)Box(Modifier.size(5.5.dp).background(Color(color),CircleShape))
                }
            }
        }
        Text(stamp,fontSize=10.sp,lineHeight=13.sp,fontWeight=FontWeight.Medium,
            color=if(saved)Color(0xffffd38f) else Color(0xffd8e0ee),textAlign=TextAlign.Center)
    }
    if(options)WeatherOptions{options=false}
}

@Composable internal fun RadarButton(modifier:Modifier=Modifier, showRadar:()->Unit={}){
    val active=prefs.radarProduct in 0..1
    var expanded by remember{mutableStateOf(false)}
    RoundIcon(Icons.Rounded.Cloud,"Weather layers",{expanded=true},modifier,43,
        fill=if(active)Color(0xff1687ee) else Color(0xe539393f),fg=Color.White)
    if(expanded)WeatherOptions(showRadar){expanded=false}
}

@Composable private fun LayerThumbnail(kind:Int){
    val palette=if(kind==0)rain else listOf(0xff2862a8,0xff39bc86,0xffb7eb43,0xffffc752)
    Box(Modifier.size(53.dp).clip(RoundedCornerShape(12.dp)).background(
        Brush.linearGradient(listOf(Color(0xff263d68),Color(0xff0a2136)))),contentAlignment=Alignment.Center){
        Icon(if(kind==0)Icons.Rounded.Radar else Icons.Rounded.Public,null,
            Modifier.size(46.dp),tint=Color(0xff4d80a4))
        Canvas(Modifier.fillMaxSize()){
            val rng=kotlin.random.Random(71+kind)
            repeat(if(kind==0)165 else 76){
                val f=rng.nextFloat()
                val g=(rng.nextFloat()+rng.nextFloat()-1f)*.32f
                val y=if(kind==0).86f-f*.66f+sin(f*10f)*.083f+g else .38f+sin(f*5.3f)*.21f+g
                val k=((.24f-abs(g))*palette.size*3.1f).toInt().coerceIn(0,palette.lastIndex)
                drawCircle(Color(palette[k]).copy(alpha=if(kind==0).78f else .45f),
                    size.width*(if(kind==0).035f else .05f),Offset(f*size.width,y*size.height))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun WeatherOptions(showRadar:()->Unit={},close:()->Unit){
    val n=nav
    val current=prefs.radarProduct
    AppBottomSheet(onDismissRequest=close,containerColor=canvas,
        sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true)){
        Column(Modifier.fillMaxWidth().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal=19.dp)
            .padding(bottom=21.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
            Row(verticalAlignment=Alignment.CenterVertically){
                Text("Weather Layers",Modifier.weight(1f),fontWeight=FontWeight.Bold,fontSize=24.sp,
                    letterSpacing=(-.5).sp)
                IconButton(close,Modifier.size(36.dp).background(paper,CircleShape)) {
                    Icon(Icons.Rounded.Close,"Close weather layers",Modifier.size(19.dp))
                }
            }
            Text("Rain and snow update automatically while you view the map. Saved layers show the time they were downloaded.",
                fontSize=15.sp,color=secondary,lineHeight=20.sp)
            for(product in listOf(0,1,-1)) {
                val title=when(product){0->"US Radar";1->"Global Estimate";else->"Off"}
                val body=when(product){0->"Current precipitation in radar coverage areas"
                    1->"Hourly estimate from a worldwide weather model"
                    else->""}
                SheetCard(click={
                    if(product>=0)showRadar()
                    n.prefs{it.copy(radarProduct=product)}
                    close()
                }){
                    Row(Modifier.fillMaxWidth().padding(14.dp),
                        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(13.dp)){
                        if(product>=0)LayerThumbnail(product)
                        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)){
                            Text(title,fontSize=16.sp,fontWeight=FontWeight.SemiBold)
                            if(body.isNotBlank())Text(body,color=secondary,fontSize=14.sp,lineHeight=18.sp)
                        }
                        Icon(if(product==current)Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                            if(product==current)"Selected" else null,
                            tint=if(product==current)tint else secondary.copy(.44f))
                    }
                }
            }
        }
    }
}
