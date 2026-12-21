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

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.drawscope.clipRect

internal fun Ops.parts()=listOf(on,delayed,cancelled,diverted)
internal val partNames=listOf("On Time","Delayed 15m+","Canceled","Diverted")

@Composable internal fun OpsBar(ops:Ops) {
    val line=divider
    val canceled=ink.copy(.82f)
    val pattern=paper.copy(.74f)
    val levels=ops.parts()
    val total=max(ops.total,1)
    Canvas(Modifier.fillMaxWidth().height(6.dp).clip(CircleShape)){
        drawRect(line)
        var x=0f
        for(i in levels.indices){
            val width=size.width*(levels[i].toFloat()/total)
            if(levels[i]>0) {
                val right=min(size.width,x+width)
                val color=when(i){0->opGreen;1->opRed;2->canceled;else->opClosed}
                drawRoundRect(color,Offset(x,0f),Size(max(.5f,width-density),size.height),CornerRadius(2*density))
                if(i==2)clipRect(x,0f,right,size.height) {
                    var a=x
                    while(a<right+size.height) {
                        drawLine(pattern,Offset(a-size.height,size.height),Offset(a,0f),density)
                        a+=3*density
                    }
                }
            }
            x+=width
        }
    }
}

@Composable internal fun MetricName(index:Int,modifier:Modifier=Modifier,short:Boolean=false) {
    val color=when(index){0->opGreen;1->opRed;2->opRed;else->opClosed}
    Row(modifier,verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(4.dp)){
        Box(Modifier.size(2.dp,12.dp).background(color,CircleShape))
        FitLine(if(short && index==1)"Delayed 15+" else partNames[index],15,ink,Modifier.weight(1f),FontWeight.Medium,10)
    }
}

@Composable internal fun CurrentPerformance(a:Airport,out:Boolean,ops:Ops,trend:AirTrend?) {
    if(out)Spacer(Modifier.height(23.dp)) else AirportDivider()
    AirportHeading((if(out)"Departure" else "Arrival")+" Performance",
        if(trend!=null)"Current performance and future trend" else "Current performance")
    if(ops.total>0){
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(5.dp)){
            ops.parts().take(if(ops.diverted>0)4 else 3).forEachIndexed{i,value->
                Column(Modifier.weight(if(i==1)1.23f else 1f),verticalArrangement=Arrangement.spacedBy(2.dp)){
                    MetricName(i,Modifier.fillMaxWidth(),short=true)
                    Text(value.percent(ops.total),fontSize=23.sp,fontWeight=FontWeight.SemiBold,letterSpacing=(-.5).sp)
                    Text(value.usNumber(),fontSize=18.sp,color=secondary,fontWeight=FontWeight.Medium)
                }
            }
        }
        Spacer(Modifier.height(15.dp))
        OpsBar(ops)
    }
    if(trend!=null && trend.values.isNotEmpty()){
        var info by rememberSaveable{ mutableStateOf(false) }
        val title=(if(out)"Takeoff" else "Landing")+" Delay Trend"
        Column(Modifier.fillMaxWidth().padding(top=14.dp).clickable {info=!info}) {
            Text(title,fontSize=17.sp,fontWeight=FontWeight.SemiBold)
            Row(verticalAlignment=Alignment.CenterVertically){
                Label("Actual and estimated runway delays")
                Icon(Icons.Rounded.Info,"About "+title,Modifier.padding(start=5.dp).size(15.dp),tint=secondary)
            }
            AnimatedVisibility(info) {
                Text("Brighter bars show recorded delays. Faded bars are estimates. Touch a bar to read the time and delay.",
                    Modifier.padding(top=6.dp),fontSize=13.sp,color=secondary,lineHeight=18.sp)
            }
        }
        DelayGraph(a,trend,title)
    }
}

@Composable private fun DelayGraph(a:Airport,series:AirTrend,title:String) {
    val samples=series.values
    val high=remember(samples){samples.maxOf{it.delay}.coerceAtLeast(5)}
    val step=when{
        high<=35->5
        high<=70->10
        high<=140->20
        high<=210->30
        else-> ((high+419)/420)*60
    }
    val count=((high+step-1)/step).coerceIn(3,7)
    val cap=step*count
    val current=samples.indexOfLast{it.phase==1}.takeIf{it>=0}?:samples.indexOfLast{it.phase==0}.coerceAtLeast(0)
    var pick by remember(samples){mutableIntStateOf(current)}
    val fmt=if(prefs.clock24)"HH:mm" else "ha"
    val ticks=remember(a,samples,fmt){samples.map{it.at}.map{Instant.ofEpochMilli(it).atZone(a.zone)}
        .map{v->if(v.minute<5)v.format(DateTimeFormatter.ofPattern(fmt,Locale.US)) else ""}}
    val grid=divider
    val muted=secondary
    val focus=ink
    fun hue(mins:Int)=when{mins>=45->opRed;mins>=15->opAmber;else->opGreen}
    val value=samples[pick]
    val label=(if(pick==current && value.phase==1)"Now" else a.clock(value.at,prefs.clock24))+" · "+duration(value.delay*MINUTE)
    val row=if(prefs.clock24) "HH:mm" else "h:mm a"
    val desc=remember(samples,a,row){title+". "+samples.joinToString(". "){
        a.format(it.at,row)+" "+(if(it.phase==2)"estimated " else "")+duration(it.delay*MINUTE)
    }}
    Row(Modifier.fillMaxWidth().padding(top=5.dp),horizontalArrangement=Arrangement.spacedBy(6.dp)){
        Column(Modifier.weight(1f)) {
            Text(label,Modifier.align(Alignment.CenterHorizontally),fontSize=14.sp,color=if(value.delay>=45)red
                else if(value.delay>=15)amber else jade,fontWeight=FontWeight.SemiBold)
            Canvas(Modifier.fillMaxWidth().height(154.dp).semantics{contentDescription=desc}
                .pointerInput(samples){detectTapGestures{p->
                    pick=((p.x/size.width)*samples.size).toInt().coerceIn(samples.indices)
                }}.pointerInput(samples){ detectHorizontalDragGestures {change,_->
                    change.consume()
                    pick=((change.position.x/size.width)*samples.size).toInt().coerceIn(samples.indices)
                }}){
                val plot=size.height-22*density
                val w=size.width/samples.size
                val textPaint=android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                    textSize=10.5f*density
                    textAlign=android.graphics.Paint.Align.CENTER
                }
                for(i in 0..count){
                    val y=i*plot/count
                    drawLine(grid.copy(.64f),Offset(0f,y),Offset(size.width,y),.7f*density)
                }
                val px=(pick+.5f)*w
                drawLine(muted.copy(.50f),Offset(px,0f),Offset(px,plot),density)
                var last=Float.NEGATIVE_INFINITY
                samples.forEachIndexed{i,v->
                    val height=(plot*v.delay.toFloat()/cap).coerceIn(1.7f*density,plot)
                    val color=hue(v.delay)
                    val alpha=when {
                        i==pick->1f
                        series.uncertain!=null && v.at>=series.uncertain->.18f
                        v.phase==2->.34f
                        else->.97f
                    }
                    val left=(i+.15f)*w
                    drawRoundRect(color.copy(alpha),Offset(left,plot-height),Size(w*.70f,height),
                        CornerRadius(min(1.4f*density,height*.3f)))
                    val label=if(i==current && v.phase==1)"Now" else ticks[i]
                    if(label.isNotEmpty()){
                        val half=textPaint.measureText(label)*.5f
                        val x=((i+.5f)*w).coerceIn(half,size.width.coerceAtLeast(2*half)-half)
                        if(i==current || (x-half>last+3*density && abs(x-(current+.5f)*w)>half+14*density)){
                            textPaint.color=(if(i==current)focus else muted).toArgb()
                            drawContext.canvas.nativeCanvas.drawText(label,x,plot+15*density,textPaint)
                            last=x+half
                        }
                    }
                }
            }
        }
        Column(Modifier.padding(top=12.dp).height(139.dp),verticalArrangement=Arrangement.SpaceBetween){
            for(i in count downTo 1)Text(duration(i*step*MINUTE),fontSize=11.sp,lineHeight=12.sp,color=secondary)
            Spacer(Modifier.height(2.dp))
        }
    }
}
