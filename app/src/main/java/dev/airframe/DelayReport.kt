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


@Composable private fun DelayCover(book:LogBook) {
    val n=nav
    val amberGold=Color(0xffffc947)
    Column(Modifier.fillMaxWidth().background(Brush.verticalGradient(
        listOf(Color(0xff37120a),Color(0xff950902),Color(0xff4b1206),Color(0xff241008))))
        .padding(horizontal=16.dp).padding(bottom=25.dp)) {
        Row(Modifier.fillMaxWidth().padding(vertical=10.dp),verticalAlignment=Alignment.CenterVertically) {
            Icon(Icons.Rounded.FlightLand,null,tint=amberGold,modifier=Modifier.size(22.dp))
            Text(" Airframe",Modifier.weight(1f),fontWeight=FontWeight.Bold,color=Color.White,fontSize=16.sp)
            Text(book.range+" Delay Report",color=amberGold,fontSize=16.sp,fontWeight=FontWeight.SemiBold)
        }
        HorizontalDivider(thickness=2.dp,color=amberGold)
        Spacer(Modifier.height(19.dp))
        Text(book.delayed.size.percentOf(book.arrivals.size),fontSize=48.sp,color=Color.White,
            fontWeight=FontWeight.Bold,letterSpacing=(-1.5).sp)
        Text("My flights delayed",fontSize=22.sp,color=Color.White,fontWeight=FontWeight.SemiBold)
        Text(if(book.arrivals.isEmpty())"No recorded gate arrivals" else
            "${book.delayed.size} of ${book.arrivals.size} recorded arrivals were later than scheduled",
            color=Color(0xffffbdb1),fontSize=17.sp,lineHeight=20.sp,modifier=Modifier.padding(top=4.dp))
        Spacer(Modifier.height(26.dp))
        val hours=book.stats.delayMinutes>=60
        val value=(if(hours)book.lostHours else book.stats.delayMinutes).toString().padStart(2,'0')
        val label=value+(if(hours)"HRS" else "MIN")
        Row(Modifier.fillMaxWidth().clearAndSetSemantics {
            contentDescription=duration(book.stats.delayMinutes*MINUTE)+" lost to delays"
        },horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            label.forEachIndexed {i,char->
                Box(Modifier.weight(1f).aspectRatio(.73f).background(Color(0xff450410),RoundedCornerShape(6.dp))
                    .border(1.5.dp,Color.Black,RoundedCornerShape(6.dp)),contentAlignment=Alignment.Center) {
                    FitLine(char.toString(),49,Color.White.copy(if(i<value.length)1f else .35f),Modifier,
                        FontWeight.Bold,16)
                    Box(Modifier.fillMaxWidth().height(1.6.dp).background(Color.Black.copy(.68f)))
                }
            }
        }
        Text("Lost to Delays",color=Color.White,fontSize=22.sp,fontWeight=FontWeight.SemiBold,modifier=Modifier.padding(top=6.dp))
        Text(if(book.delayed.isEmpty()) "No delays recorded" else
            "Delayed flights averaged ${duration(book.averageDelay*MINUTE)} late",
            color=Color(0xffffbdb1),fontSize=17.sp,modifier=Modifier.padding(top=5.dp))
        book.worst?.let {f->
            Text("Worst Delay",Modifier.padding(top=25.dp,bottom=7.dp),fontSize=21.sp,fontWeight=FontWeight.SemiBold,color=Color.White)
            Row(Modifier.fillMaxWidth().background(Color(0xff2d0502),RoundedCornerShape(5.dp))
                .clickable{n.detail(f)}.padding(horizontal=9.dp,vertical=10.dp),verticalAlignment=Alignment.CenterVertically) {
                Text(duration((f.arrivalDelta ?: 0)*MINUTE).uppercase(),Modifier.weight(1f),color=Color.White,
                    fontFamily=FontFamily.Monospace,fontSize=18.sp)
                Text(f.carrier+f.number+"  "+f.routeName,color=amberGold,fontFamily=FontFamily.Monospace,fontSize=17.sp)
            }
        }
        book.delayTotals.firstOrNull()?.let{worst->
            Text("Worst Airline",Modifier.padding(top=25.dp),fontSize=21.sp,fontWeight=FontWeight.SemiBold,color=Color.White)
            Text(worst.label+" · "+duration(worst.value.toLong()*MINUTE)+" late in total",
                color=Color.White.copy(.73f),fontSize=16.sp)
            Spacer(Modifier.height(14.dp))
            val bars=book.delayTotals.take(3)
            val total=bars.sumOf{it.value}
            var more by rememberSaveable {mutableStateOf(false)}
            Row(Modifier.fillMaxWidth().height(66.dp).clip(RoundedCornerShape(9.dp)).clickable{more=!more},
                horizontalArrangement=Arrangement.spacedBy(2.dp)) {
                for((i,bar) in bars.withIndex()) {
                    Column(Modifier.weight((bar.value/total).toFloat().coerceAtLeast(.195f))
                        .fillMaxHeight().background(listOf(Color(0xffe04230),Color(0xffb71d12),Color(0xff9d2416))[i])
                        .padding(6.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                        FitLine(duration(bar.value.toLong()*MINUTE),14,Color.White,minimum=9)
                        Row(Modifier.weight(1f),verticalAlignment=Alignment.CenterVertically) {
                            if(bar.value/total>.23) CarrierBadge(bar.head.carrier,26)
                            FitLine(" "+bar.head.carrier,18,Color.White)
                        }
                    }
                }
            }
            if(book.delayTotals.size>3) {
                Text(if(more)"Show less" else "All airlines",Modifier.clickable {more=!more}.padding(vertical=9.dp),
                    color=amberGold,fontWeight=FontWeight.Medium)
                if(more) for(group in book.delayTotals.drop(3)) Row(Modifier.fillMaxWidth().padding(vertical=6.dp)) {
                    Text(group.label,Modifier.weight(1f),color=Color.White)
                    Text(duration(group.value.toLong()*MINUTE),color=Color.White)
                }
            }
        }
    }
}

internal fun LazyListScope.delaySections(book:LogBook) {
    item("delays"){ DelayCover(book) }
    item("overall"){
        val net=book.netDelay
        val netText=duration(abs(net)*MINUTE)
        val direction=when {net>0->"late";net<0->"early";else->"on time"}
        ReportBlock("My Performance","${book.range} · $netText $direction in total") {
            if(book.arrivals.isNotEmpty()){
                Headline(netText,direction)
                Text("Cumulative arrival performance",color=secondary,fontSize=16.sp)
            }
            Spacer(Modifier.height(15.dp))
            val all=book.performance.sumOf{it.second}.coerceAtLeast(1)
            val colors=listOf(Color(0xff05ae6f),Color(0xff42d57d),Color(0xffefc31c),Color(0xffff8921),
                delayColor,Color(0xffbf4b65),Color(0xffb688cb))
            for((i,bin) in book.performance.withIndex()) {
                Row(Modifier.padding(vertical=4.dp),verticalAlignment=Alignment.CenterVertically) {
                    FitLine(bin.first,15,ink,Modifier.width(96.dp),FontWeight.Medium)
                    Box(Modifier.weight(1f).height(14.dp).background(paper,RoundedCornerShape(4.dp))) {
                        Box(Modifier.fillMaxWidth(bin.second.toFloat()/all).fillMaxHeight()
                            .background(colors[i],RoundedCornerShape(4.dp)))
                    }
                    Text(bin.second.toString(),Modifier.width(37.dp),textAlign=TextAlign.End,color=secondary,fontSize=14.sp)
                }
            }
            if(book.arrivals.any{it.arr.observedDelta==null})
                Label("Includes the last airline estimate where actual times are missing.",Modifier.padding(top=10.dp))
            if(book.arrivals.size<book.count)Label("${book.count-book.arrivals.size} flights lack a recorded arrival.",
                Modifier.padding(top=10.dp))
        }
    }
    item("airline"){
        val rate=book.delayed.size.percentOf(book.arrivals.size)
        ReportBlock("Airline Performance","${book.range} · $rate late arrivals"){
            Headline(rate,"late arrivals")
            val values=remember(book){book.arrivals.performance {it.airlineName}}
            PerformanceBars(values,true)
        }
    }
    item("airport"){
        val late=book.departures.count{(it.departureDelta ?:0)>0}
        val rate=late.percentOf(book.departures.size)
        ReportBlock("Airport Performance","${book.range} · $rate late departures"){
            Headline(rate,"late departures")
            val values=remember(book){book.departures.performance(true){it.from.code+" · "+it.from.city}}
            PerformanceBars(values,false)
        }
    }
    if(book.delayed.isNotEmpty()) {
        item("late-title"){ Box(Modifier.padding(horizontal=14.dp)){SectionTitle("Most delayed flights")} }
        items(book.delayed.sortedByDescending{it.arrivalDelta}.take(12),key={"late-"+it.key}) {f->
            Box(Modifier.padding(horizontal=14.dp)){ PastFlight(f,"+"+duration((f.arrivalDelta?:0)*MINUTE)) }
        }
    }
}
