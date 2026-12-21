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

import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

internal fun planDuration(seconds: Long, zeroHours:Boolean=false):String {
    val mins=(seconds.coerceAtLeast(0)+30)/60
    return (if(mins>=60 || zeroHours)"${mins/60}h " else "")+
        (mins%60).toString().padStart(if(mins>=60 || zeroHours)2 else 1,'0')+"m"
}
internal fun airportTaskIcon(kind:Int):ImageVector=when(kind){
    1->Icons.Rounded.Luggage
    3->Icons.Rounded.Security
    4->Icons.Rounded.Badge
    6->Icons.Rounded.FlightTakeoff
    8->Icons.Rounded.Weekend
    9->Icons.Rounded.LocalParking
    10->Icons.Rounded.CarRental
    11->Icons.Rounded.AirportShuttle
    else->Icons.Rounded.Schedule
}

@Composable internal fun PlanTimeRow(
    f:Flight, at:Long?, title:String, width:Dp, modifier:Modifier=Modifier,
    trailing:@Composable RowScope.()->Unit={},
) {
    val clock24=prefs.clock24
    Row(modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
        Column(Modifier.width(width).padding(end=10.dp)){
            val time=at?.let{f.from.clock(it,clock24)} ?: "—"
            BasicText(time,maxLines=1,style=TextStyle(fontWeight=FontWeight.Bold,
                color=if(at==null)secondary else ink,letterSpacing=(-.5).sp),
                autoSize=TextAutoSize.StepBased(minFontSize=10.sp,maxFontSize=19.sp,stepSize=.5.sp))
            if(at!=null && f.from.date(at)!=f.travelDate)
                Text(f.from.format(at,"EEE, MMM d"),color=secondary,fontSize=11.sp,lineHeight=13.sp)
        }
        Text(title,Modifier.weight(1f),fontSize=18.sp,lineHeight=20.sp,fontWeight=FontWeight.Medium)
        trailing()
    }
}

@Composable internal fun TravelModeControl(drive:Boolean,select:(Boolean)->Unit) {
    Row(Modifier.clip(CircleShape).background(divider.copy(.67f)).padding(3.dp),
        verticalAlignment=Alignment.CenterVertically) {
        for(car in listOf(true,false)){
            val active=car==drive
            val bg by animateColorAsState(if(active)ink.copy(.21f) else Color.Transparent,tween(140),label="Travel mode")
            Box(Modifier.size(width=37.dp,height=29.dp).clip(CircleShape).background(bg)
                .clickable{select(car)}.semantics{selected=active},contentAlignment=Alignment.Center){
                Icon(if(car)Icons.Rounded.DirectionsCar else Icons.Rounded.Schedule,
                    if(car)"Driving estimate" else "Manual travel time",Modifier.size(17.dp),
                    tint=if(active)ink else secondary)
            }
        }
    }
}

@Composable internal fun TimeBlock(
    title:String,icon:ImageVector,seconds:Long,change:(Long)->Unit,
    modifier:Modifier=Modifier,compact:Boolean=false,limit:Int=480,
    remove:(()->Unit)?=null, foot:@Composable ColumnScope.()->Unit={},
) {
    var dialog by remember{mutableStateOf(false)}
    var dragging by remember{mutableStateOf(false)}
    val haptic=LocalHapticFeedback.current
    val latest by rememberUpdatedState(seconds)
    val update by rememberUpdatedState(change)
    val floor=if(remove==null)0 else 5
    val step=5
    val size=if(compact) (seconds/60f*1.08f+31f).coerceIn(67f,181f).dp
        else (seconds/60f*.9f+113f).coerceIn(154f,275f).dp
    val card by animateColorAsState(if(dragging)tint.copy(.23f) else paper,tween(120),label="Adjust duration")
    Box(modifier.fillMaxWidth().heightIn(min=size).clip(RoundedCornerShape(15.dp))
        .background(card).border(.8.dp,divider.copy(.75f),RoundedCornerShape(15.dp))
        .clickable(onClickLabel="Adjust "+title){dialog=true}
        .semantics {
            stateDescription=planDuration(seconds)
            customActions=listOf(
                CustomAccessibilityAction("Add five minutes"){change((seconds+300).coerceAtMost(limit*60L));true},
                CustomAccessibilityAction("Subtract five minutes"){change((seconds-300).coerceAtLeast(floor*60L));true})
        }) {
        Column(Modifier.fillMaxWidth()
            .padding(horizontal=13.dp,vertical=14.dp).padding(bottom=12.dp),
            verticalArrangement=Arrangement.spacedBy(if(compact)4.dp else 10.dp)) {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Icon(icon,null,Modifier.size(21.dp))
                Spacer(Modifier.width(7.dp))
                Text(title,Modifier.weight(1f),fontSize=17.sp,fontWeight=FontWeight.SemiBold,
                    lineHeight=20.sp,letterSpacing=(-.27).sp)
                if(compact)Text(planDuration(seconds),color=secondary,fontSize=15.sp,fontWeight=FontWeight.Medium)
            }
            if(!compact) Text(planDuration(seconds,true),fontSize=27.sp,fontWeight=FontWeight.SemiBold,
                lineHeight=31.sp,letterSpacing=(-.65).sp)
            foot()
        }
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(25.dp)
            .pointerInput(title,limit){
                var start=0L
                var pixels=0f
                detectVerticalDragGestures(
                    onDragStart={dragging=true;start=latest;pixels=0f},
                    onDragCancel={dragging=false},onDragEnd={dragging=false}
                ){event,dy->
                    event.consume()
                    pixels+=dy
                    val delta=(pixels/8.dp.toPx()).roundToInt()*step
                    val next=((start/60+delta).coerceIn(floor.toLong(),limit.toLong())*60L)
                    if(next!=latest){haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove);update(next)}
                }
            },contentAlignment=Alignment.BottomCenter) {
            Box(Modifier.padding(bottom=6.dp).size(33.dp,4.dp)
                .background(if(dragging)tint else secondary.copy(.46f),CircleShape))
        }
    }
    if(dialog) DurationPicker(title,seconds,floor,limit,
        save={change(it);dialog=false},cancel={dialog=false},remove=remove?.let{ {it();dialog=false} })
}

@Composable internal fun DurationPicker(title:String,seconds:Long,floor:Int=0,limit:Int=480,
    save:(Long)->Unit,cancel:()->Unit,remove:(()->Unit)?=null) {
    var v by rememberSaveable { mutableIntStateOf((seconds/60).toInt().coerceIn(floor,limit)) }
    Dialog(onDismissRequest=cancel,properties=DialogProperties(usePlatformDefaultWidth=false)) {
        Column(Modifier.widthIn(max=430.dp).fillMaxWidth().padding(horizontal=18.dp).clip(RoundedCornerShape(28.dp))
            .background(canvas).verticalScroll(rememberScrollState()).padding(19.dp),
            horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(16.dp)){
            Text(title,fontSize=19.sp,fontWeight=FontWeight.Bold)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceEvenly,verticalAlignment=Alignment.CenterVertically){
                IconButton({v=(v-5).coerceAtLeast(floor)},Modifier.background(divider,CircleShape),enabled=v>floor){
                    Icon(Icons.Rounded.Remove,"Subtract five minutes")
                }
                Text(planDuration(v*60L,true),Modifier.weight(1f),fontSize=30.sp,fontWeight=FontWeight.Bold,
                    letterSpacing=(-1).sp,textAlign=TextAlign.Center)
                IconButton({v=(v+5).coerceAtMost(limit)},Modifier.background(divider,CircleShape),enabled=v<limit){
                    Icon(Icons.Rounded.Add,"Add five minutes")
                }
            }
            Slider(v.toFloat(),{v=(it/5).roundToInt().times(5).coerceIn(floor,limit)},valueRange=floor.toFloat()..limit.toFloat(),
                modifier=Modifier.semantics{contentDescription="Minutes"})
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(7.dp)){
                for(option in listOf(15,30,45,60,90,120,180,240).filter{it in floor..limit})
                    Pill(planDuration(option*60L),v==option){v=option}
            }
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.End) {
                if(remove!=null)TextButton(remove){Text("Remove",color=red)}
                Spacer(Modifier.weight(1f))
                TextButton(cancel){Text("Cancel")}
                Button({save(v*60L)}){Text("Done")}
            }
        }
    }
}
