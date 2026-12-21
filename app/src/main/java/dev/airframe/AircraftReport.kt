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


@Composable private fun AircraftCover(book:LogBook) {
    val newest=book.ages.firstOrNull()
    val oldest=book.ages.lastOrNull()
    val maker=remember(book){book.flights.ranked {it.equipment.manufacturer}.firstOrNull()}
    Column(Modifier.fillMaxWidth().background(Brush.verticalGradient(
        listOf(Color(0xffbfd4ff),Color(0xff9dcbfb),Color(0xff318ae1),Color(0xff0061b4))))) {
        Row(Modifier.fillMaxWidth().padding(horizontal=13.dp,vertical=18.dp),
            horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            val details=listOf(
                Triple("Total Aircraft",book.aircraft.size.toString(),
                    if(maker!=null)maker.flights.size.percentOf(book.count)+" "+maker.label else ""),
                Triple("Newest Aircraft",ageString(newest?.first),newest?.second?.typeName.orEmpty()),
                Triple("Oldest Aircraft",ageString(oldest?.first),oldest?.second?.typeName.orEmpty()),
            )
            val years = listOf(null,newest?.second?.born?.year,oldest?.second?.born?.year)
            for((index,detail) in details.withIndex()) Column(Modifier.weight(1f)) {
                val (title,value,info)=detail
                FitLine(title,13,ice,Modifier.fillMaxWidth(),FontWeight.SemiBold,9)
                FitLine(value,25,ice,Modifier.fillMaxWidth().padding(top=2.dp,end=4.dp),FontWeight.Medium,11)
                if(years.any {it!=null})Box(Modifier.heightIn(min=22.dp).padding(bottom=4.dp)){
                    years[index]?.let {year->
                        Text(year.toString(),Modifier.testTag("aircraft-year-$index").semantics {
                            contentDescription="First flight in $year"
                        },color=ice.copy(.72f),fontSize=13.sp,lineHeight=16.sp)
                    }
                } else Spacer(Modifier.height(5.dp))
                if(info.isNotBlank())FitLine(info,13,ice.copy(.84f),
                    Modifier.background(Color.White.copy(.47f),RoundedCornerShape(6.dp)).padding(horizontal=6.dp,vertical=3.dp),
                    FontWeight.Medium,9)
            }
        }
        Text("Most flown aircraft",Modifier.padding(horizontal=15.dp),color=ice,fontSize=18.sp,fontWeight=FontWeight.SemiBold)
        val leaders=remember(book){book.aircraft.take(3).map { record->
            record to (record.flights.ranked {it.carrier}.firstOrNull()?.head ?: record.head)
        }}
        val faceRight=leaders.any{it.second.letteredFin}
        for((i,pair) in leaders.withIndex()) {
            val (record,carrier)=pair
            val count=record.flights.size
            val unit=if(count==1)"flight" else "flights"
            val hours=(record.flights.sumOf {it.blockMinutes.toLong()}/60.0).roundToInt()
            val rank=Modifier.testTag("aircraft-rank-$i")
            if(i==0) {
                Column(rank.padding(horizontal=14.dp)) {
                    FitLine(carrier.typeName,33,ice,Modifier.fillMaxWidth(),FontWeight.Normal)
                    Text("$count $unit · $hours "+if(hours==1)"hour" else "hours",color=ice.copy(.84f),fontSize=15.sp)
                    AircraftProfile(carrier,Modifier.fillMaxWidth().padding(bottom=11.dp),faceRight)
                }
            } else {
                Row(rank.fillMaxWidth().padding(horizontal=14.dp,vertical=9.dp),verticalAlignment=Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        FitLine(carrier.typeName,19,ice,Modifier.fillMaxWidth())
                        Text("$count $unit",color=ice,fontSize=14.sp)
                    }
                    AircraftProfile(carrier,Modifier.weight(1.92f),faceRight)
                }
            }
        }
        val tail=book.tails.firstOrNull()
        if(tail!=null){
            Row(Modifier.fillMaxWidth().drawBehind {
                val spacing=9.dp.toPx()
                var x=0f
                while(x<size.width){
                    drawLine(Color.White.copy(.08f),Offset(x,0f),Offset(x,size.height),.8f);x+=spacing
                }
                var y=0f
                while(y<size.height){
                    drawLine(Color.White.copy(.08f),Offset(0f,y),Offset(size.width,y),.8f);y+=spacing
                }
            }.padding(end=12.dp,top=26.dp,bottom=27.dp),verticalAlignment=Alignment.CenterVertically) {
                AirframeDrawing(tail.head,Modifier.weight(1f).aspectRatio(1.35f).clipToBounds())
                Spacer(Modifier.width(9.dp))
                Column(Modifier.weight(1f)){
                    Text("Most frequent tail",color=Color.White,fontSize=14.sp,fontWeight=FontWeight.Medium)
                    val count=tail.flights.size
                    Text(if(count==1)"1 flight" else "$count flights",color=Color.White,fontSize=23.sp)
                    Row(Modifier.padding(top=10.dp),verticalAlignment=Alignment.CenterVertically,
                        horizontalArrangement=Arrangement.spacedBy(7.dp)) {
                        val country=tail.head.equipment.registrationCountry
                        if(country.length==2)Text(countryFlag(country),fontSize=19.sp)
                        CarrierBadge(tail.head.carrier,22)
                    }
                    FitLine(tail.label,20,Color.White,Modifier.testTag("frequent-reg").fillMaxWidth().padding(top=3.dp),FontWeight.Bold)
                    val model=tail.head.typeName
                    val age=tail.head.ageMonths?.let {ageString(it).replace(" ","\u00a0")}
                    val caption=listOfNotNull(model.takeIf{it.isNotBlank()},age).joinToString(" · ")
                    if(caption.isNotBlank())Text(caption,fontSize=13.sp,lineHeight=16.sp,color=Color.White.copy(.9f))
                }
            }
        }
        else Spacer(Modifier.height(22.dp))
    }
}

/** A cropped engineering elevation. The registration already has a text label
 * alongside it, so the drawing is decorative and excluded from accessibility. */
@Composable private fun AirframeDrawing(flight:Flight,modifier:Modifier){
    val aftEngine=flight.equipment.family().mount==Power.REAR
    Spacer(modifier.drawWithCache {
        val scale=size.width/260f
        val seam=Color.White.copy(.4f)
        val guide=Color.White.copy(.24f)
        val outline=Color.White.copy(.82f)
        val fuselage=Path().apply {
            moveTo(-2f,102f)
            cubicTo(91f,102f,166f,104f,228f,119f)
            cubicTo(245f,124f,247f,129f,228f,134f)
            lineTo(76f,172f)
            quadraticTo(39f,180f,-2f,180f)
        }
        val fin=Path().apply {
            moveTo(23f,102f)
            cubicTo(76f,99f,94f,93f,123f,69f)
            lineTo(198f,9f);lineTo(224f,9f)
            quadraticTo(227f,10f,225f,15f)
            lineTo(196f,112f)
        }
        val elevator=Path().apply{
            moveTo(151f,118f);lineTo(229f,87f);lineTo(250f,87f)
            lineTo(192f,122f);lineTo(151f,124f);close()
        }
        val pen=android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            textSize=11f
            color=android.graphics.Color.WHITE
            typeface=android.graphics.Typeface.create(android.graphics.Typeface.MONOSPACE,android.graphics.Typeface.BOLD)
        }
        onDrawBehind {
            with(drawContext.canvas) {
                save()
                scale(scale,scale)
            }
            val w=(.65.dp.toPx()/scale).coerceIn(.75f,2f)
            fun line(x:Float,y:Float,r:Float,b:Float,c:Color=seam,s:Float=w*.68f) =
                drawLine(c,Offset(x,y),Offset(r,b),s)
            for(y in intArrayOf(9,102,126,180))line(0f,y.toFloat(),260f,y.toFloat(),guide)
            for(x in intArrayOf(51,106,158,192,226,241))line(x.toFloat(),0f,x.toFloat(),193f,guide)
            for(x in 58..155 step 12)line(x.toFloat(),100f,x.toFloat(),164f-(x-58f)*.24f,guide)
            drawPath(fin,guide,style=androidx.compose.ui.graphics.drawscope.Stroke(w))
            line(110f,81f,198f,10f);line(198f,10f,162f,107f);line(218f,36f,187f,36f)
            line(172f,86f,203f,86f)
            drawPath(fuselage,outline,style=androidx.compose.ui.graphics.drawscope.Stroke(w))
            drawPath(elevator,Color(0xff1580d1))
            drawPath(elevator,seam,style=androidx.compose.ui.graphics.drawscope.Stroke(w*.85f))
            line(198f,108f,224f,94f);line(193f,111f,166f,121f)
            line(211f,116f,211f,138f);line(234f,122f,234f,131f)
            for(x in 1..48 step 10)drawRoundRect(outline,Offset(x.toFloat(),127f),Size(4.5f,7f),
                CornerRadius(2f),style=androidx.compose.ui.graphics.drawscope.Stroke(w*.65f))
            drawRoundRect(outline,Offset(53f,114f),Size(19f,38f),CornerRadius(5f),
                style=androidx.compose.ui.graphics.drawscope.Stroke(w*.8f))
            line(55f,143f,70f,143f);line(57f,124f,68f,124f);line(58f,133f,65f,133f)
            val label=flight.equipment.tail
            if(label.isNotEmpty()){
                pen.textSize=11f
                pen.textSize*=min(1f,65f/pen.measureText(label).coerceAtLeast(1f))
                drawContext.canvas.nativeCanvas.drawText(label,78f,134f,pen)
            }
            line(79f,139f,103f,139f,outline,w);line(79f,142f,92f,142f)
            if(aftEngine){
                drawRoundRect(Color(0xff1179ce),Offset(0f,111f),Size(44f,36f),CornerRadius(9f))
                drawRoundRect(outline,Offset(0f,111f),Size(44f,36f),CornerRadius(9f),
                    style=androidx.compose.ui.graphics.drawscope.Stroke(w))
                line(20f,111f,20f,147f)
            }
            drawContext.canvas.restore()
        }
    })
}

private val seatColors=listOf(Color(0xffaddcff),Color(0xff65bfff),Color(0xff009bea),ocean,
    Color(0xff9670e4),Color(0xff7759af))
private val travelColors=listOf(Color(0xff10b780),Color(0xffffa10e),ocean,Color(0xffaf7ed7),Color(0xff57bccc),iris)

@Composable private fun Ring(items:List<Pair<String,Int>>,colors:List<Color>,caption:String,modifier:Modifier=Modifier) {
    val total=items.sumOf{it.second}
    val top=items.maxByOrNull{it.second}?.first
    val track=divider
    Box(modifier.aspectRatio(1f),contentAlignment=Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val width=size.width*.127f
            val radius=(size.width-width)/2
            val stroke=androidx.compose.ui.graphics.drawscope.Stroke(width)
            drawCircle(track,radius,style=stroke)
            var angle=-90f
            for((i,entry) in items.withIndex()) {
                if(entry.second==0 || total==0)continue
                val amount=entry.second*360f/total
                drawArc(colors[i%colors.size],angle,amount,false,
                    topLeft=Offset(width/2,width/2),size=Size(radius*2,radius*2),style=stroke)
                angle+=amount
            }
        }
        Column(Modifier.fillMaxWidth(.68f),horizontalAlignment=Alignment.CenterHorizontally) {
            FitLine(caption,16,secondary,weight=FontWeight.Normal)
            FitLine(if(total==0)"—" else top.orEmpty(),25,ink)
        }
    }
}

@Composable private fun Legend(items:List<Pair<String,Int>>,colors:List<Color>,modifier:Modifier=Modifier) {
    val total=items.sumOf {it.second}
    Column(modifier) {
        for((index,entry) in items.withIndex()) Row(Modifier.fillMaxWidth().padding(vertical=6.dp),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(7.dp)) {
            Box(Modifier.size(13.dp).background(colors[index%colors.size],RoundedCornerShape(3.dp)))
            FitLine(entry.first,16,ink,Modifier.weight(1f),FontWeight.Medium,10)
            Text(entry.second.toString(),fontSize=15.sp,fontWeight=FontWeight.SemiBold)
            Text(entry.second.percentOf(total),Modifier.widthIn(min=45.dp),textAlign=TextAlign.End,color=secondary,fontSize=14.sp)
        }
    }
}
@Composable private fun SeatSummary(book:LogBook) {
    val tickets=remember(book){book.flights.map {it.ticket}}
    val classes=remember(book){cabins.map { c-> c to tickets.count {it.cabin==c} }
        .filterIndexed {i,e->i<=3 || e.second>0}}
    val positions=remember(book){positions.mapIndexed {i,l->l to tickets.count {it.seatPosition==i}}
        .filterIndexed {i,e->i<=2 || e.second>0}}
    val reasons=remember(book){listOf("Personal","Business","Crew").mapIndexed {i,label->
        label to tickets.count {it.reason==i}
    }.filterIndexed {i,e->i<=1 || e.second>0}}
    val top=remember(book){tickets.map {it.seat}.filter{it.isNotBlank()}.groupingBy {it}.eachCount().maxByOrNull{it.value}}
    if(classes.sumOf {it.second}>0) {
        Box(Modifier.fillMaxWidth(),contentAlignment=Alignment.Center){
            Ring(classes,seatColors,"Top Class",Modifier.fillMaxWidth(.81f).padding(vertical=22.dp))
        }
        Legend(classes,seatColors)
    } else Label("Add a cabin to a past flight to see your class breakdown.")
    top?.let { Facts(listOf("Top seat" to it.key,"Flights" to it.value.toString())) }
    Rule(0)
    Legend(positions,travelColors,Modifier.padding(vertical=14.dp))
    Rule(0)
    if(reasons.sumOf {it.second}>0) Row(Modifier.fillMaxWidth().padding(top=14.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(13.dp)) {
        Ring(reasons,travelColors,"Top Reason",Modifier.weight(.8f))
        Legend(reasons,travelColors,Modifier.weight(1.25f))
    }
}

internal fun LazyListScope.aircraftSections(book:LogBook) {
    item("cover") { AircraftCover(book) }
    item("types") {
        ReportBlock("Aircraft Types","${book.range} · ${book.aircraft.size} types\n"+
            book.aircraft.take(8).joinToString(" · "){it.label}) {
            Headline(book.aircraft.size.toString(),"total aircraft")
            Text("Including subtypes where ICAO codes are available.",fontSize=16.sp,color=secondary)
            RankedReport(book.flights,listOf(Measure.FLIGHTS,Measure.TIME,Measure.DISTANCE),ocean){it.typeCode}
        }
    }
    item("class") {ReportBlock("Class and Seat") {SeatSummary(book)}}
    item("tails") {
        ReportBlock("Most Frequent Tails","${book.range} · ${book.tails.size} different registrations") {
            var more by rememberSaveable {mutableStateOf(false)}
            var open by remember(book){mutableStateOf<RankedGroup?>(null)}
            if(book.tails.isEmpty())Label("No registrations recorded")
            for((i,group) in (if(more)book.tails else book.tails.take(4)).withIndex()) {
                Row(Modifier.fillMaxWidth().clickable {open=group}.padding(vertical=9.dp),
                    verticalAlignment=Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(group.label,fontSize=if(i==0)28.sp else 19.sp,fontWeight=FontWeight.SemiBold)
                        Text(group.head.carrier+" · "+group.head.typeCode,fontSize=15.sp,color=secondary)
                    }
                    Column(horizontalAlignment=Alignment.End) {
                        Row(verticalAlignment=Alignment.CenterVertically) {
                            CarrierBadge(group.head.carrier,22)
                            Text("  "+countryFlag(group.head.equipment.registrationCountry),fontSize=19.sp)
                        }
                        val count=group.flights.size
                        Label(if(count==1)"1 flight" else "$count flights")
                    }
                }
            }
            ShowAll(book.tails.size,4,more){more=!more}
            open?.let{ Members(it.label,it.flights){open=null} }
        }
    }
    item("ages") {
        ReportBlock("Aircraft Age","Median age · "+ageString(book.medianAge)){
            if(book.ages.isEmpty()) Label("No aircraft ages recorded") else {
                Headline(ageString(book.medianAge),"old")
                Text("Median age at the flight date",color=secondary)
                val data=remember(book){book.ages.mapNotNull {it.second.born?.year}.groupingBy {it/10*10}
                    .eachCount().toSortedMap().map{ "${it.key}s" to it.value }}
                var group by remember(book) { mutableStateOf<Pair<String,List<Flight>>?>(null) }
                VerticalBars(data,ocean) { i->
                    val decade=data[i].first
                    group=decade to book.flights.filter {f->
                        f.ageMonths!=null && f.born?.let { "${it.year/10*10}s"==decade }==true
                    }
                }
                group?.let {Members(it.first,it.second){group=null}}
                Row(Modifier.padding(top=17.dp),horizontalArrangement=Arrangement.spacedBy(12.dp)){
                    val n=nav
                    for((title,item) in listOf("Newest Aircraft" to book.ages.first(),"Oldest Aircraft" to book.ages.last())) {
                        val f=item.second
                        Column(Modifier.weight(1f).clip(RoundedCornerShape(14.dp)).border(1.dp,divider,RoundedCornerShape(14.dp))
                            .clickable {n.detail(f)}.padding(11.dp)){
                            FitLine(title,16,ink,Modifier.fillMaxWidth())
                            FitLine(ageString(item.first),24,ink,Modifier.fillMaxWidth(),FontWeight.Normal)
                            Label(f.born?.format(DateTimeFormatter.ofPattern("M/d/uuuu",Locale.US)) ?: "First flight unknown")
                            AircraftProfile(f,Modifier.fillMaxWidth().padding(vertical=9.dp))
                            FitLine(f.typeCode+" / "+f.equipment.tail,14,secondary,Modifier.fillMaxWidth(),FontWeight.Normal,9)
                        }
                    }
                }
            }
        }
    }
}
