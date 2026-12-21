package dev.airframe

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.collectIsPressedAsState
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


internal val ice=Color(0xff082e59)
internal val lavender=Color(0xffdecfff)
internal val iris=Color(0xff8660f4)
internal val ocean=Color(0xff1a7aea)
internal val delayColor=Color(0xffff4e40)
internal val indigo=Color(0xff1d084f)
internal val nightPass=Brush.linearGradient(listOf(Color(0xff191246),Color(0xff190443),Color(0xff09418f),Color(0xff45698c)))
internal val crimson=Brush.linearGradient(listOf(Color(0xffab1415),Color(0xff510209),Color(0xff802d23)))
internal val airplaneBlue=Brush.linearGradient(listOf(Color(0xffd4d2fc),Color(0xffd1ebf6),Color(0xff96cef5)))

@Composable internal fun FitLine(
    value:String, size:Int, color:Color, modifier:Modifier=Modifier,
    weight:FontWeight=FontWeight.SemiBold,minimum:Int=11,
) {
    BasicText(value,modifier,style=LocalTextStyle.current.copy(fontWeight=weight,
        color=color,lineHeight=TextUnit.Unspecified,letterSpacing=(-.025).em),
        maxLines=1,softWrap=false,overflow=TextOverflow.Ellipsis,
        autoSize=TextAutoSize.StepBased(minimum.sp,size.sp,.75.sp))
}

@Composable internal fun ReportYears(
    years:List<Int>,current:Int,content:Color=ink,active:Color=divider,large:Boolean=false,
    select:(Int)->Unit,
) {
    val strip=rememberLazyListState((years.indexOf(current)-2).coerceAtLeast(0))
    val scope=rememberCoroutineScope()
    LazyRow(Modifier.fillMaxWidth().testTag("report-years"),state=strip,
        contentPadding=PaddingValues(horizontal=9.dp,vertical=6.dp),
        horizontalArrangement=Arrangement.spacedBy(4.dp)) {
        itemsIndexed(years,key={_,y->y}) { i,y ->
            val value=when { y!=0->y.toString();large->"All-Time";else->"ALL-TIME" }
            val chosen=current==y
            val bg by animateColorAsState(if(chosen)active else Color.Transparent,tween(155),label="Year choice")
            val fg by animateColorAsState(if(chosen)content else content.copy(.63f),tween(155),label="Year tint")
            Box(Modifier.clip(if(large) CircleShape else RoundedCornerShape(10.dp))
                .background(bg).clickable(role=Role.Tab) {
                    select(y)
                    scope.launch {
                        val item=strip.layoutInfo.visibleItemsInfo.firstOrNull { it.index==i } ?: return@launch
                        val center=(strip.layoutInfo.viewportEndOffset-strip.layoutInfo.viewportStartOffset-item.size)/2
                        strip.animateScrollToItem(i,-center.coerceAtLeast(0))
                    }
                }.semantics { selected=chosen }.heightIn(min=if(large) 40.dp else 36.dp)
                .padding(horizontal=if(large)12.dp else 13.dp),contentAlignment=Alignment.Center) {
                Text(value,fontSize=if(large)17.sp else 16.sp,
                    fontWeight=if(large)FontWeight.Medium else FontWeight.Normal,color=fg)
            }
        }
    }
}

@Composable internal fun ReportShareIcon(
    book:LogBook,type:ReportType,fg:Color,modifier:Modifier=Modifier,background:Color=Color.Transparent,
) {
    val action=rememberReportShare(book,type)
    IconButton(action,modifier.size(39.dp).background(background,CircleShape)) {
        Icon(Icons.Rounded.IosShare,"Share "+type.title,tint=fg,modifier=Modifier.size(21.dp))
    }
}

@Composable internal fun StatValue(
    label:String,value:String,color:Color=Color.White,large:Boolean=false,detail:String="",
    size:Int=if(large)34 else 26,
) {
    Column(Modifier.fillMaxWidth()) {
        FitLine(label.uppercase(Locale.US),13,color.copy(.73f),Modifier.fillMaxWidth(),FontWeight.Medium,10)
        val styled=remember(value) { buildAnnotatedString{
            for(c in value)if(c.isLetter())withStyle(SpanStyle(fontWeight=FontWeight.Light)){append(c)}
                else append(c)
        }}
        BasicText(styled,Modifier.fillMaxWidth(),maxLines=1,softWrap=false,style=LocalTextStyle.current.copy(
            fontWeight=FontWeight.Bold,color=color,lineHeight=TextUnit.Unspecified,letterSpacing=(-.036).em),
            autoSize=TextAutoSize.StepBased(13.sp,size.sp,.75.sp))
        if(detail.isNotBlank()) FitLine(detail,14,color.copy(.75f),Modifier.fillMaxWidth(),FontWeight.Normal,10)
    }
}

@Composable internal fun PassportNumbers(book:LogBook,fg:Color=Color.White,big:Boolean=false,compact:Boolean=false) {
    val metric=prefs.kilometers
    val count=book.count
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        Box(Modifier.weight(if(big).91f else .73f)){
            StatValue("Flights",count.usNumber(),fg,true,if(big || compact) "" else "${book.longHaul} Long Haul",
                size=if(big)41 else 34)
        }
        Box(Modifier.weight(if(big)1.09f else 1.31f)) {
            StatValue(if(big)"Flight distance" else "Distance",distanceText(book.totalKm,metric),fg,true,
                if(big || compact) "" else "${(book.totalKm/40075).decimal()}× around the world")
        }
    }
    Spacer(Modifier.height(if(big)18.dp else 10.dp))
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        Box(Modifier.weight(if(big)1.73f else 1.26f)){StatValue("Flight time",gateTimeText(book.stats.minutes),fg,big)}
        Box(Modifier.weight(1f)){StatValue("Airports",book.stats.airports.size.usNumber(),fg,big)}
        Box(Modifier.weight(1f)){StatValue("Airlines",book.stats.airlines.size.usNumber(),fg,big)}
    }
}

@Composable private fun MoreBar(label:String,fg:Color,shade:Color) {
    Row(Modifier.fillMaxWidth().padding(top=15.dp)
        .background(shade,RoundedCornerShape(9.dp)).border(.7.dp,fg.copy(.105f),RoundedCornerShape(9.dp))
        .padding(start=11.dp,end=6.dp,top=9.dp,bottom=9.dp),verticalAlignment=Alignment.CenterVertically) {
        Text(label,Modifier.weight(1f),color=fg,fontWeight=FontWeight.Medium,fontSize=17.sp,letterSpacing=(-.35).sp)
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight,null,Modifier.size(23.dp),tint=fg.copy(.73f))
    }
}

@Composable private fun ReportPanel(
    book:LogBook, type:ReportType, background:Brush, modifier:Modifier,fg:Color,
    content:@Composable ColumnScope.()->Unit,
) {
    val n=nav
    val target=remember(book.year,type) {Page.Report(book.year,type)}
    Box(modifier.fillMaxWidth().clip(RoundedCornerShape(17.dp)).background(background)
        .clickable(onClickLabel="View "+type.title) {n.go(target)}) {
        Column(Modifier.fillMaxWidth().padding(horizontal=15.dp,vertical=15.dp),content=content)
        ReportShareIcon(book,type,fg,Modifier.align(Alignment.TopEnd).padding(5.dp))
    }
}

@Composable internal fun PassportSummaryCard(book:LogBook, modifier:Modifier=Modifier) {
    val gradient=Brush.verticalGradient(listOf(Color(0xff210654),Color(0xff1c084c),Color(0xff113a80)))
    ReportPanel(book,ReportType.PASSPORT,gradient,modifier,Color.White) {
        FitLine("${book.range.uppercase()} FLIGHT PASSPORT",19,Color.White,Modifier.fillMaxWidth().padding(end=28.dp),
            FontWeight.Medium)
        Text("▣  PASSPORT  •  PASS  •  PASAPORTE",fontSize=11.sp,color=lavender,fontWeight=FontWeight.Medium)
        Spacer(Modifier.height(16.dp))
        PassportNumbers(book)
        MoreBar("All Flight Stats",Color.White,Color(0x26ccdaff))
    }
}

@Composable internal fun DelaySummaryCard(book:LogBook, modifier:Modifier=Modifier) {
    ReportPanel(book,ReportType.DELAYS,crimson,modifier,Color.White) {
        val lost=book.stats.delayMinutes
        val hours=lost>=60
        val value=if(hours)book.lostHours else lost
        if(book.arrivals.isNotEmpty()) {
            Text(value.usNumber(),color=Color.White,fontSize=56.sp,lineHeight=57.sp,
                fontWeight=FontWeight.Bold,letterSpacing=(-2).sp)
            val unit=(if(hours) "hour" else "minute")+(if(value!=1)"s" else "")
            Text("$unit lost from delays",fontSize=20.sp,fontWeight=FontWeight.SemiBold,
                color=Color.White,letterSpacing=(-.6).sp)
            Spacer(Modifier.height(5.dp))
            FitLine(if(book.delayed.isEmpty()) "No late arrivals" else
                "Delayed flights averaged ${duration(book.averageDelay*MINUTE)} late",
                17,Color(0xffffbab7),Modifier.fillMaxWidth(),FontWeight.Normal)
        } else Text("No arrival times recorded",color=Color.White,modifier=Modifier.padding(end=26.dp),fontSize=19.sp)
        MoreBar("All Delay Stats",Color.White,Color.White.copy(.105f))
    }
}

@Composable internal fun AircraftSummaryCard(book:LogBook, modifier:Modifier=Modifier) {
    val favorite=book.favorite ?: return
    ReportPanel(book,ReportType.AIRCRAFT,airplaneBlue,modifier,ice) {
        Text("Most flown aircraft",fontWeight=FontWeight.SemiBold,color=ice,fontSize=17.sp)
        FitLine(favorite.typeName,30,ice,Modifier.fillMaxWidth().padding(end=22.dp),FontWeight.Normal)
        val n=book.aircraft.first().flights.size
        Text(if(n==1) "1 flight" else "$n flights",color=ice.copy(.78f),fontSize=15.sp)
        AircraftProfile(favorite,Modifier.fillMaxWidth())
        MoreBar("All Aircraft Stats",ice,ice.copy(.13f))
    }
}

@Composable internal fun ReviewPreview(year:Int,route:Flight?,modifier:Modifier=Modifier,opening:()->Float) {
    val n=nav
    val label=if(year==LocalDate.now().year)"NEW" else "IN REVIEW"
    val place=if(prefs.kilometers)"kilometers" else "miles"
    val touch=remember{androidx.compose.foundation.interaction.MutableInteractionSource()}
    val pressed by touch.collectIsPressedAsState()
    val scale=animateFloatAsState(if(pressed).971f else 1f,spring(.81f,596f),label="Open review")
    BoxWithConstraints(modifier.fillMaxWidth().testTag("annual-cover-link").graphicsLayer { scaleX=scale.value; scaleY=scale.value }
        .clip(RoundedCornerShape(17.dp)).background(if(night)Color(0xff25252b) else paper)
        .clickable(touch,indication=null,onClickLabel="Open $year in review",role=Role.Button) {
            n.go(Page.Report(year,ReportType.YEAR))
        }) {
        val wide=maxWidth>=260.dp && LocalDensity.current.fontScale<=1.5f
        val cover=(maxWidth*.359f).coerceIn(82.dp,138.dp)
        Column(Modifier.padding(start=15.dp,top=15.dp,bottom=if(wide)15.dp else cover+9.dp,
            end=if(wide)cover+10.dp else 15.dp)) {
            Text(label,Modifier.border(1.dp,divider,CircleShape).padding(horizontal=7.dp,vertical=3.dp),
                color=secondary,fontSize=15.sp,lineHeight=19.sp,fontWeight=FontWeight.Medium)
            Spacer(Modifier.height(6.dp))
            Text("Your $year Passport",fontSize=21.sp,lineHeight=26.sp,modifier=Modifier.widthIn(max=160.dp),
                fontWeight=FontWeight.Medium,letterSpacing=(-.34).sp)
            Text("Your $year $place, your map and a few surprises from the year in the air.",
                fontSize=17.sp,lineHeight=23.sp,color=secondary,modifier=Modifier.padding(top=3.dp))
        }
        AnnualCover(year,route?.from?.code.orEmpty(),route?.destination?.code.orEmpty(),
            Modifier.align(Alignment.BottomEnd).padding(end=6.dp).offset(y=23.dp)
                .size(cover,cover*450f/420f),opening)
    }
}
