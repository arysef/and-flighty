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


@Composable internal fun ReportBlock(title:String,share:String="",content:@Composable ColumnScope.()->Unit) {
    val context=LocalContext.current
    Column(Modifier.fillMaxWidth().padding(horizontal=16.dp)) {
        Rule(0)
        Spacer(Modifier.height(21.dp))
        Row(Modifier.fillMaxWidth().padding(bottom=7.dp),verticalAlignment=Alignment.CenterVertically) {
            Text(title,Modifier.weight(1f).semantics{ heading() },fontSize=22.sp,lineHeight=25.sp,
                letterSpacing=(-.46).sp,fontWeight=FontWeight.SemiBold)
            if(share.isNotBlank() && (nav.page as? Page.Report)?.member==null) {
                val n=nav
                val prefix=if(prefs.sample)"Sample trips · " else ""
                Row(Modifier.clip(CircleShape).border(.8.dp,divider,CircleShape).clickable {
                    val send=android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                        type="text/plain"
                        putExtra(android.content.Intent.EXTRA_TEXT,prefix+title+"\n"+share)
                    }
                    try {context.startActivity(android.content.Intent.createChooser(send,title))}
                    catch(_:Exception) {n.message("Couldn’t open sharing. Try again.")}
                }.padding(horizontal=9.dp,vertical=6.dp),verticalAlignment=Alignment.CenterVertically) {
                    Icon(Icons.Rounded.IosShare,null,Modifier.size(16.dp))
                    Text(" Share",fontSize=13.sp,fontWeight=FontWeight.Medium)
                }
            }
        }
        content()
        Spacer(Modifier.height(20.dp))
    }
}

@Composable internal fun Headline(value:String,description:String="") {
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
        FitLine(value,40,ink,Modifier.widthIn(max=if(description.isBlank())335.dp else 177.dp),FontWeight.Bold,18)
        if(description.isNotEmpty()) Text(" "+description,Modifier.weight(1f),fontSize=23.sp,
            color=secondary,lineHeight=26.sp,letterSpacing=(-.5).sp)
    }
}
@Composable internal fun Facts(items:List<Pair<String,String>>,columns:Int=2) {
    for(row in items.chunked(columns)) {
        Row(Modifier.fillMaxWidth().padding(top=13.dp),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
            for((key,value) in row) Column(Modifier.weight(1f)) {
                FitLine(key,15,secondary,Modifier.fillMaxWidth(),FontWeight.Normal)
                FitLine(value,25,ink,Modifier.fillMaxWidth(),FontWeight.SemiBold)
            }
            if(row.size<columns)Spacer(Modifier.weight((columns-row.size).toFloat()))
        }
    }
}

@Composable internal fun TinyChoices(items:List<String>,value:Int,modifier:Modifier=Modifier,select:(Int)->Unit) {
    Row(modifier.horizontalScroll(rememberScrollState()),verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(3.dp)) {
        items.forEachIndexed {i,label->
            val active=value==i
            Text(label,Modifier.clip(RoundedCornerShape(10.dp)).background(if(active)paper else Color.Transparent)
                .clickable(role=Role.Tab){select(i)}.semantics{selected=active}
                .padding(horizontal=11.dp,vertical=8.dp),color=if(active)ink else secondary,
                fontWeight=FontWeight.Medium,fontSize=15.sp)
        }
    }
}

@Composable internal fun ShowAll(size:Int,limit:Int,open:Boolean,toggle:()->Unit) {
    if(size>limit) Text(if(open)"Show Less" else "Show More",Modifier.fillMaxWidth().clickable(onClick=toggle)
        .padding(top=13.dp,bottom=5.dp),fontSize=17.sp,fontWeight=FontWeight.Medium,color=tint)
}

@Composable internal fun VerticalBars(data:List<Pair<String,Int>>,accent:Color=iris,
    describe:(Int)->String={data[it].first},select:((Int)->Unit)?=null,
) {
    val maxValue=data.maxOfOrNull{it.second} ?: return
    if(maxValue<=0)return
    val top=when {
        maxValue<=4 -> 4
        maxValue<=12 -> ((maxValue+2)/3)*3
        maxValue<=40 -> ((maxValue+9)/10)*10
        else -> ((maxValue+19)/20)*20
    }
    val divisions=if(top%4==0)4 else 3
    val track=divider
    val list=data.takeLast(80)
    BoxWithConstraints(Modifier.fillMaxWidth().padding(top=22.dp,bottom=5.dp)) {
        val scale=LocalDensity.current.fontScale
        val labels=(8.dp+7.5.dp*top.toString().length*scale).coerceAtLeast(30.dp)
        val available=(maxWidth-labels-1.dp).coerceAtLeast(1.dp)
        val compact=list.all{it.first.length==1}
        val minBar=when{
            compact->maxOf(18.dp,13.dp*scale)
            list.any{it.first.length>=4}->maxOf(42.dp,32.dp*scale)
            else->maxOf(29.dp,25.dp*scale)
        }
        val barWidth=maxOf(available/list.size,minBar)
        val height=139.dp+maxOf(27.dp,19.dp*scale+7.dp)
        Row(Modifier.fillMaxWidth().height(height)) {
            Box(Modifier.width(labels).height(139.dp)){
                for(i in 0..divisions)Text("${top-i*top/divisions}",Modifier.align(Alignment.TopEnd)
                    .offset(y=(139*i/divisions.toFloat()-8).dp).padding(end=5.dp),
                    fontSize=11.sp,lineHeight=14.sp,color=secondary)
            }
            Row(Modifier.weight(1f).fillMaxHeight().drawBehind {
                for(index in 0..divisions) {
                    val y=139.dp.toPx()*index/divisions
                    drawLine(track,Offset(0f,y),Offset(size.width,y),.64.dp.toPx())
                }
            }.horizontalScroll(rememberScrollState())) {
                for((index,column) in list.withIndex()) {
                    val (k,v)=column
                    val label=describe(index)
                    val ratio=v.toFloat()/top
                    val animated by animateFloatAsState(ratio,tween(250),label="Distribution")
                    Column(Modifier.width(barWidth).height(height)
                        .then(if(select!=null && v>0) Modifier.clickable {select(index)} else Modifier)
                        .semantics(mergeDescendants=true) {contentDescription="$label, $v "+if(v==1)"flight" else "flights"},
                        horizontalAlignment=Alignment.CenterHorizontally) {
                        Box(Modifier.fillMaxWidth().height(139.dp),contentAlignment=Alignment.BottomCenter) {
                            if(v>0) Box(Modifier.width(minOf(barWidth*.59f,27.dp)).fillMaxHeight(animated.coerceIn(0f,1f))
                                .background(accent,RoundedCornerShape(topStart=4.dp,topEnd=4.dp)))
                        }
                        FitLine(k,13,ink,Modifier.padding(top=6.dp),FontWeight.Normal,9)
                    }
                }
            }
        }
    }
}

/** Every bar opens the exact set of flights used to calculate it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun Members(title:String,rows:List<Flight>,close:()->Unit) {
    AppBottomSheet(onDismissRequest=close,containerColor=canvas,
        sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true)) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(.79f).padding(horizontal=18.dp)) {
            Row(verticalAlignment=Alignment.CenterVertically) {
                Text(title,Modifier.weight(1f),fontWeight=FontWeight.Bold,fontSize=23.sp,maxLines=2)
                RoundIcon(Icons.Rounded.Close,"Close group",close, size=39)
            }
            Label("${rows.size} "+if(rows.size==1)"flight" else "flights")
            LazyColumn(Modifier.fillMaxWidth().weight(1f).padding(top=13.dp)) {
                items(rows,key={it.key}) {PastFlight(it)}
            }
        }
    }
}

@Composable internal fun Ranking(
    rows:List<RankedGroup>,measure:Measure=Measure.FLIGHTS,accent:Color=iris,
    limit:Int=8,airline:Boolean=false,expandedLabel:Boolean=false,
) {
    var more by rememberSaveable {mutableStateOf(false)}
    var details by remember(rows){mutableStateOf<RankedGroup?>(null)}
    val max=rows.firstOrNull()?.value ?: 1.0
    if(rows.isEmpty()) Label("No recorded data")
    for(group in if(more)rows else rows.take(limit)) {
        val width=if(max==0.0)0f else (group.value/max).toFloat().coerceIn(0f,1f)
        val text=when(measure){
            Measure.FLIGHTS -> group.value.toInt().usNumber()
            Measure.TIME,Measure.DELAY -> duration(group.value.toLong()*MINUTE)
            Measure.DISTANCE -> distanceText(group.value,prefs.kilometers)
        }
        Column(Modifier.fillMaxWidth().clickable {details=group}.padding(vertical=3.dp)) {
            if(expandedLabel) Row(Modifier.padding(top=5.dp,bottom=3.dp),
                verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                if(airline) CarrierBadge(group.head.carrier,19)
                Text(group.label,fontSize=16.sp,fontWeight=FontWeight.Medium,modifier=Modifier.weight(1f))
            }
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.spacedBy(7.dp)) {
                if(!expandedLabel) {
                    if(airline) Box(Modifier.width(25.dp).semantics { contentDescription=group.label }) {CarrierBadge(group.head.carrier,21)}
                    else FitLine(group.label,16,ink,Modifier.width(if(rows.first().label.length>5)80.dp else 50.dp))
                }
                Box(Modifier.weight(1f)) {
                    val bar by animateFloatAsState(width,tween(255),label="Share")
                    Box(Modifier.fillMaxWidth(bar).height(if(expandedLabel)10.dp else 15.dp)
                        .background(accent,RoundedCornerShape(5.dp)))
                }
                Text(text,fontSize=15.sp,color=secondary,fontWeight=FontWeight.Medium)
            }
        }
    }
    ShowAll(rows.size,limit,more){more=!more}
    details?.let {group->Members(group.label,group.flights) {details=null}}
}

@Composable internal fun RankedReport(
    data:List<Flight>,options:List<Measure>,accent:Color=iris,airline:Boolean=false,
    group:(Flight)->String,
) {
    var current by rememberSaveable {mutableIntStateOf(0)}
    val metric=options.getOrElse(current){options.first()}
    val values=remember(data,metric){data.ranked(metric,group)}
    TinyChoices(options.map{it.text},current,Modifier.padding(top=11.dp,bottom=12.dp)){current=it}
    Ranking(values,metric,accent,airline=airline)
}

@Composable internal fun PerformanceBars(rows:List<DelayRow>,airline:Boolean) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    var detail by remember(rows) {mutableStateOf<DelayRow?>(null)}
    for (row in if(expanded)rows else rows.take(5)) {
        Column(Modifier.fillMaxWidth().clickable{detail=row}.padding(vertical=8.dp)) {
            Row(verticalAlignment=Alignment.CenterVertically) {
                if(airline) { CarrierBadge(row.flights.first().carrier,18);Spacer(Modifier.width(6.dp)) }
                Text(row.name,Modifier.weight(1f),fontWeight=FontWeight.Medium,maxLines=1,overflow=TextOverflow.Ellipsis)
                Text(row.percent,fontWeight=FontWeight.SemiBold)
                Text(" (${row.late}/${row.flights.size})",color=secondary,fontSize=14.sp)
            }
            Box(Modifier.fillMaxWidth().padding(top=6.dp).height(10.dp).background(paper,CircleShape)) {
                Box(Modifier.fillMaxWidth(row.ratio.toFloat()).fillMaxHeight().background(delayColor,CircleShape))
            }
        }
    }
    ShowAll(rows.size,5,expanded){expanded=!expanded}
    detail?.let { group-> Members(group.name,group.flights){detail=null} }
}
