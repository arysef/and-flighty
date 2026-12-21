package dev.airframe

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.BasicText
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
import android.net.Uri
import androidx.compose.foundation.text.selection.SelectionContainer

@Composable internal fun AirportPill(text:String) {
    Text(text,Modifier.border(.65.dp,divider,RoundedCornerShape(4.dp))
        .background(paper.copy(.34f),RoundedCornerShape(4.dp)).padding(horizontal=5.dp,vertical=1.dp),
        fontSize=10.sp,lineHeight=12.sp,fontWeight=FontWeight.Medium,fontFamily=FontFamily.Monospace,color=secondary)
}

@Composable internal fun AirportTitle(airport:Airport) {
    val full=airport.name.ifBlank{airport.city.ifBlank{airport.code}}
    val measure=rememberTextMeasurer()
    val style=LocalTextStyle.current.copy(fontSize=13.sp,fontWeight=FontWeight.SemiBold,
        color=ink,lineHeight=TextUnit.Unspecified,letterSpacing=(-.025).em)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // Use the same minimum size as FitLine. Width and font scale can
        // change independently, including while a flight board is open.
        fun fits(name:String)=measure.measure(name,style,maxLines=1).size.width<=constraints.maxWidth
        val fullFits=fits(full)
        val title=if(fullFits)full else airport.searchName().ifBlank{full}
        val label=Modifier.fillMaxWidth().semantics{heading();contentDescription=full}
        if(fullFits || fits(title))FitLine(title,21,ink,label,FontWeight.SemiBold,13)
        else BasicText(title,label,style=style)
    }
}

@Composable internal fun AirportFrame(
    airport:Airport,scroll:LazyListState,tag:String,close:()->Unit,
    filters:@Composable (() -> Unit)?=null,
    compareArrival:Boolean=false,
    stop:Page.Field?=null,trip:Flight?=null,
    actions:@Composable BoxScope.()->Unit={},
    rows:LazyListScope.()->Unit,
) {
    val n=nav
    val weather=state.connected
    val bar=WindowInsets.statusBars.asPaddingValues().calculateTopPadding()+5.dp
    BoxWithConstraints(Modifier.fillMaxSize()){
        val usual=if(maxWidth>maxHeight)(maxHeight*.30f).coerceAtLeast(bar) else (maxHeight*.425f).coerceAtMost(485.dp)
        // On entry from a delay alert, reserve both the airport-wide
        // observation and the flight estimate above the fixed actions.
        val navigation=WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        val needed=347.dp+174.dp*(LocalDensity.current.fontScale-1f).coerceIn(0f,.6f)
        val controls=bar+if(weather)137.dp else 95.dp
        val top=if(compareArrival)minOf(usual,maxOf(controls,maxHeight-navigation-needed)) else usual
        val sheet=rememberMapSheet(scroll,top,bar,maxHeight,minimum=221.dp)
        val gap=7.dp
        val target=stop?:Page.Field(airport)
        val source=rememberField(target.port)?.forAssignment(target.terminal,target.gate)
        val preview=remember(target){FieldPreview()}
        val open={n.openField(target,preview.camera)}
        var photo by rememberSaveable(airport.code){mutableStateOf(true)}
        var radar by remember{mutableStateOf(false)}
        var showWeather by rememberSaveable{mutableStateOf(false)}
        Box(Modifier.fillMaxWidth().mapPreview(top+28.dp,sheet)
            .background(Color(0xff102842))){
            if(source!=null && source.allPoints.isNotEmpty() && !showWeather)
                FieldSurface(source,target,Modifier.fillMaxSize().mapSemantics(airport.code+" map",open),
                    photoEnabled=photo,open=open,preview=preview,trip=trip)
            else RouteMap(n.repo.map,emptyList(),now,Modifier.fillMaxSize(),airport,night=night,
                topSpace=bar.value,bottomSpace=28f,previewGestures=true,onExpand=open)
            if(showWeather) RadarLegend()
            Box(Modifier.fillMaxWidth().height(bar+32.dp).background(Brush.verticalGradient(
                listOf(Color.Black.copy(.36f),Color.Transparent))))
            MapButtons(Modifier.align(Alignment.TopEnd).safeMapSides().padding(end=16.dp,top=bar+4.dp)
                .clip(CircleShape).background(Color(0xe533373b))){
                if(source!=null)IconButton({if(showWeather)showWeather=false else photo=!photo}, Modifier.size(42.dp)) {
                    Icon(if(!photo || showWeather) Icons.Rounded.SatelliteAlt else Icons.Rounded.Map,
                        if(!photo || showWeather)"Satellite imagery" else "Airport diagram",Modifier.size(21.dp),tint=Color.White)
                }
                if(weather)IconButton({radar=true},Modifier.size(42.dp)){
                    Icon(Icons.Rounded.Cloud,"Weather layers",Modifier.size(21.dp),
                        tint=if(showWeather)Color(0xff59bbff) else Color.White)
                }
                IconButton(open,Modifier.size(42.dp)){
                    Icon(Icons.Rounded.OpenInFull,"Expand airport map",Modifier.size(20.dp),tint=Color.White)
                }
            }
            if(radar) WeatherOptions(showRadar={showWeather=true}) {radar=false}
            val layer=prefs.radarProduct
            LaunchedEffect(layer){if(layer<0)showWeather=false}
        }
        LazyColumn(Modifier.fillMaxSize().padding(top=bar,start=gap,end=gap)
            .flightSheet(sheet,canvas).testTag(tag),state=scroll,overscrollEffect=null){
            item("airport-map"){Spacer(Modifier.fillMaxWidth().height(top-bar))}
            stickyHeader("sticky-airport"){
                Column(Modifier.fillMaxWidth().background(canvas)) {
                    Row(Modifier.fillMaxWidth().mapHandle(sheet).padding(start=17.dp,top=13.dp,end=12.dp,bottom=11.dp)
                        .testTag("airport-handle").semantics{contentDescription=airport.code+" · "+airport.city},
                        verticalAlignment=Alignment.Top){
                        Column(Modifier.weight(1f).padding(end=7.dp),verticalArrangement=Arrangement.spacedBy(2.dp)){
                            Row(horizontalArrangement=Arrangement.spacedBy(3.dp)) {
                                AirportPill(airport.code)
                                if(airport.icao.isNotBlank() && airport.icao!=airport.code)AirportPill(airport.icao)
                                AirportPill(airport.format(now,if(prefs.clock24)"HH:mm z" else "h:mm a z"))
                            }
                            AirportTitle(airport)
                            val country=airport.country.countryName()
                            val locale=listOf(airport.city,country).filter{it.isNotBlank()}.distinct().joinToString(", ")
                            FitLine(countryFlag(airport.country)+" "+locale.uppercase(Locale.US),14,secondary,
                                Modifier.fillMaxWidth(),FontWeight.Medium,10)
                        }
                        RoundIcon(Icons.Rounded.Close,"Close "+if(filters==null)"airport" else "flight board",close,size=39,fill=divider)
                    }
                    if(filters!=null) filters()
                }
            }
            rows()
            item("airport-end"){ Spacer(Modifier.navigationBarsPadding().height(if(filters==null)108.dp else 42.dp)) }
        }
        if(filters==null) {
            // Fade the list before it passes behind the floating airport
            // controls. Keep the map visible along both edges of the card.
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal=gap)
                .height(84.dp+navigation)
                .background(Brush.verticalGradient(0f to canvas.copy(alpha=0f),
                    .3f to canvas.copy(alpha=.93f),.5f to canvas,1f to canvas)))
        }
        actions()
    }
}

/** Resolve the flight again on every update. The time for the flight and
 * the average for the airport have different sources and must not be added. */
@Composable private fun ArrivalContext(f:Flight,delay:Int,at:Long) {
    val status=state.delaySource(f,at)
    val a=f.destination
    val clock24=prefs.clock24
    val stamp=f.arr.delayUpdated?.let {
        a.format(it,if(clock24)"MMM d · HH:mm z" else "MMM d · h:mm a z")
    }
    Column(Modifier.fillMaxWidth().padding(vertical=7.dp)
        .background(paper,RoundedCornerShape(21.dp)).testTag("arrival-context").padding(15.dp),
        verticalArrangement=Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(7.dp)) {
            Icon(Icons.Rounded.FlightLand,null,Modifier.size(20.dp),tint=amber)
            Text(a.code+" arrivals",fontSize=17.sp,fontWeight=FontWeight.SemiBold)
        }
        Text(duration(delay*MINUTE)+" late on average",color=amber,
            fontSize=22.sp,fontWeight=FontWeight.SemiBold,letterSpacing=(-.43).sp,lineHeight=26.sp)
        val delta=f.arr.gateTime.asOf(at).delta
        Text(f.code+" · "+f.gateOutlook(at,clock24),fontWeight=FontWeight.SemiBold,
            color=if(status==DelaySource.SAVED || delta==null || delta>0)ink else jade,
            fontSize=16.sp,lineHeight=20.sp)
        val reason=f.arr.reasonAt(at)
        if(reason!=null || stamp!=null || status!=DelaySource.REPORT)
            HorizontalDivider(Modifier.padding(vertical=4.dp),color=divider)
        if(reason!=null)Text(reason,fontSize=16.sp,lineHeight=20.sp)
        if(stamp!=null)Label((if(status==DelaySource.SAVED)"Last report" else "Reported")+" · $stamp")
        when(status) {
            DelaySource.MONITORING -> Label("Watching for updates to this flight.")
            DelaySource.SAVED -> Label("Saved times. Check the airline for changes.")
            DelaySource.REPORT -> Unit
        }
    }
}

@Composable fun AirportScreen(page:Page.AirportPage) {
    val a=page.airport
    val n=nav
    val s=state
    val report=s.library.airports[a.code]
    val port=report?.airport?:a
    val details=report?.details
    val scroll=rememberLazyListState()
    val remote=s.connected && !s.settings.sample && !s.library.cloud.airportIds[a.code].isNullOrBlank()
    val canLoad=s.online && remote
    var request by remember{mutableIntStateOf(0)}
    var waiting by remember{mutableStateOf(false)}
    var issue by remember{mutableStateOf("")}
    var full by rememberSaveable{mutableStateOf(false)}
    val current=now
    // Preserve the exact leg when the airport was opened from a flight.
    // Re-read it so a gate change, diversion or withdrawn share clears the old pin.
    val flight=page.trip?.resolveIn(s.library.visible,s.library.cloud.refreshedAt)
        ?.takeIf{(if(page.departing)it.from else it.destination).code==a.code}
    val stop=flight?.let { f ->
        val view=f.guidance(current)
        (if(page.departing)view.departure else view.arrival)?.takeIf{it.airport.code==a.code}
            ?.airfield(page.departing,f.key,page.trip?.inboundOf)
    }
    val delay=if(page.compareArrival)flight?.arrivalDelayAt(current) else null
    LaunchedEffect(a.code,canLoad,request,current/(5*MINUTE)){
        if(!canLoad || request==0 && current-(report?.updated?:0L) in 0L until 4*MINUTE)return@LaunchedEffect
        waiting=true
        issue=""
        try{n.repo.refreshAirport(a)}
        catch(e:CancellationException){throw e}
        catch(e:Exception){issue=(e as? AccessProblem)?.reason?.text?:"Airport information is temporarily unavailable."}
        finally{waiting=false}
    }
    val framed=Modifier.fillMaxWidth().padding(horizontal=16.dp)
    AirportFrame(port,scroll,"airport-detail",n::back,compareArrival=page.compareArrival,stop=stop,trip=flight,actions={
        AirportTools(port,report,canLoad,{request++})
    }) {
        if(!s.online || s.issue!=null)item{StatusBanner()}
        if(flight!=null && delay!=null)item("arrival-context"){
            Box(framed){ArrivalContext(flight,delay,current)}
        }
        val conditions=report?.takeIf{details?.weather!=null || it.metar.isNotBlank() || it.weather.isNotBlank()}
        if(page.weatherFirst) {
            if(conditions!=null)item("weather") {
                Column(framed.padding(bottom=18.dp)){WeatherCard(port,conditions,first=true)}
            } else {
                // Keep the flight's last weather information visible even
                // if the airport report is still loading or unavailable.
                val saved=if(page.departing)flight?.dep else flight?.arr
                if(saved!=null && (saved.temperatureC!=null || saved.weather.isNotBlank() || saved.warnings.isNotEmpty()))
                    item("trip-weather"){
                        Column(framed.padding(vertical=12.dp)){
                            AirportHeading(if(page.departing)"Departure Weather" else "Arrival Weather",
                                saved.weatherUpdated?.let{port.format(it,if(s.settings.clock24)"MMM d · HH:mm z" else "MMM d · h:mm a z")}.orEmpty())
                            val text=saved.weatherDescription(s.settings.kilometers)
                            if(text.isNotBlank())Text(text,fontWeight=FontWeight.SemiBold,fontSize=18.sp)
                            saved.warnings.filter{it.isNotBlank()}.distinct().forEach{Label(it)}
                        }
                    }
            }
        }
        item("status") {
            if(issue.isNotEmpty())Row(framed,verticalAlignment=Alignment.CenterVertically) {
                Text(issue,Modifier.weight(1f),color=amber,fontSize=13.sp)
                TextButton({request++}){Text("Retry")}
            }
            Column(framed.semantics{contentDescription="Airport status"}) {
                if(waiting && report==null)LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical=14.dp))
                if(report!=null) BriefCard(report){full=true}
                else if(!canLoad) Label(when {
                    s.connected && !remote -> "On this phone · Favorites stay here. Live flight boards are unavailable for this airport."
                    s.connected -> "No saved airport status."
                    else -> "Add a flight account to see live performance."
                })
            }
        }
        if(report!=null) {
            if(report.departures.total>0 || details?.departureTrend!=null)item("departures"){
                Column(framed){CurrentPerformance(port,true,report.departures,details?.departureTrend)}
            }
            if(report.arrivals.total>0 || details?.arrivalTrend!=null)item("arrivals"){
                Column(framed){CurrentPerformance(port,false,report.arrivals,details?.arrivalTrend)}
            }
            if(!page.weatherFirst && conditions!=null)item("weather"){
                Column(framed){WeatherCard(port,conditions)}
            }
        }
        if(details!=null && details.days.isNotEmpty())item("daily"){
            Column(framed){DailyStats(port,details.days)}
        }
        item("regulars"){Column(framed){AirportRegulars(port)}}
        if(details!=null && (details.today!=null || details.week!=null))item("service"){
            Column(framed){ServiceStats(details)}
        }
        val directory=n.repo.index[a.code]
        if(!s.settings.sample && directory!=null && (directory.canCheckWeather() || directory.faaArea()))item("public"){
            Column(framed){AirportDivider();PublicConditions(directory)}
        }
        item("checked") {
            Column(framed.padding(top=17.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                if(report!=null)Label((if(s.settings.sample)"Sample · " else if(s.online)"Updated " else "Saved ")+
                    port.format(report.updated,if(prefs.clock24)"MMM d · HH:mm z" else "MMM d · h:mm a z"))
                if(canLoad)TextButton({request++},enabled=!waiting){Text(if(waiting)"Updating…" else "Refresh airport")}
            }
        }
    }
    if(full && details?.briefing!=null)ReportSheet(port,details.briefing){full=false}
}

@Composable private fun BoxScope.AirportTools(a:Airport,r:AirportReport?,canLoad:Boolean,reload:()->Unit) {
    val n=nav
    val context=LocalContext.current
    var more by remember{mutableStateOf(false)}
    val fav=a.code in state.library.starred
    val original=state.library.cloud.stars[a.code]
    val editing=state.library.airportEdits.any{it.code==a.code}
    val viewed=now
    val body=remember(a,r,viewed/MINUTE){
        listOf(a.code+" · "+a.name,r?.title.orEmpty(),r?.body.orEmpty(),
            r?.observations.orEmpty().joinToString("\n"),r?.details?.link.orEmpty()).filter{it.isNotBlank()}.joinToString("\n").airportText(viewed)
    }
    Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding()
        .padding(start=21.dp,end=21.dp,bottom=11.dp),verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(20.dp)){
        Row(Modifier.weight(1f).shadow(10.dp,CircleShape).background(if(night)Color(0xf336363a)else paper.copy(.97f),CircleShape)
            .border(.7.dp,ink.copy(.10f),CircleShape).padding(horizontal=4.dp),
            horizontalArrangement=Arrangement.SpaceEvenly){
            IconButton({n.go(Page.AirportBoard(a,true))},Modifier.weight(1f)){
                Icon(Icons.Rounded.FlightTakeoff,"Departures board",Modifier.size(27.dp))}
            IconButton({n.go(Page.AirportBoard(a,false))},Modifier.weight(1f)){
                Icon(Icons.Rounded.FlightLand,"Arrivals board",Modifier.size(27.dp))}
            IconButton({n.run{n.repo.toggleAirport(a.code)}},Modifier.weight(1f)){
                Icon(if(fav) Icons.Rounded.Star else Icons.Rounded.StarOutline,
                    if(fav)"Remove ${a.code} from favorites" else "Favorite ${a.code}",Modifier.size(27.dp),tint=if(fav)opAmber else ink)}
            Box(Modifier.weight(1f),contentAlignment=Alignment.Center) {
                IconButton({more=true}){ Icon(Icons.Rounded.MoreHoriz,"More airport actions",Modifier.size(28.dp)) }
                DropdownMenu(more,{more=false},shape=RoundedCornerShape(19.dp)){
                    DropdownMenuItem({Text("Directions")},{more=false;openMaps(context,n,Stop(a,Times()))},
                        leadingIcon={Icon(Icons.Rounded.Directions,null)})
                    if(fav && original!=null && !editing && !original.ambiguous)DropdownMenuItem({
                        Text(if(original.notifications==0)"Turn off airport alerts" else "Turn on airport alerts")
                    },{more=false;n.run{n.repo.toggleAirport(a.code,original.notifications!=0)}},
                        leadingIcon={Icon(Icons.Rounded.Notifications,null)})
                    val uri=Uri.parse(a.website)
                    if(uri.scheme in setOf("https","http") && !uri.host.isNullOrBlank() && uri.userInfo==null)
                        DropdownMenuItem({Text("Airport Website")},{more=false
                            runCatching{context.startActivity(Intent(Intent.ACTION_VIEW,uri))}.onFailure{n.message("Cannot open airport website.")}
                        },leadingIcon={Icon(Icons.Rounded.Public,null)})
                    if(canLoad)DropdownMenuItem({Text("Refresh airport")},{more=false;reload()},
                        leadingIcon={Icon(Icons.Rounded.Refresh,null)})
                }
            }
        }
        RoundIcon(Icons.Rounded.IosShare,"Share "+a.code,airportShare("Share airport",body),
            size=48,fill=Color(0xff087fff),fg=Color.White)
    }
}

@Composable internal fun AirportDivider() {
    HorizontalDivider(Modifier.padding(vertical=23.dp),color=divider)
}
@Composable internal fun AirportHeading(title:String,note:String="") {
    Text(title,fontSize=20.sp,fontWeight=FontWeight.SemiBold,letterSpacing=(-.5).sp)
    if(note.isNotBlank())Label(note,Modifier.padding(top=2.dp))
    Spacer(Modifier.height(12.dp))
}

@Composable private fun noticeIcon(id:Int)=when(id){
    0->Icons.Rounded.FlightTakeoff
    1->Icons.Rounded.FlightLand
    2->Icons.Rounded.Cloud
    4->Icons.Rounded.AirplanemodeActive
    else->Icons.Rounded.Info
}

@Composable private fun BriefCard(report:AirportReport,full:()->Unit){
    val details=report.details
    val category=details?.category?:-1
    val accent=opColor(category)
    val shape=RoundedCornerShape(19.dp)
    val bg=if(night) when(category) {
        0->Color(0xff0d322c)
        1->Color(0xff392b17)
        2,3,4->Color(0xff421520)
        else->paper
    } else androidx.compose.ui.graphics.lerp(paper,accent,.105f)
    val rows=details?.overview?.filter{it.title.isNotBlank() || it.text.isNotBlank()}.orEmpty()
    val enabled=details?.briefing?.any==true
    Column(Modifier.fillMaxWidth().clip(shape).background(bg,shape)
        .border(.7.dp,accent.copy(.34f),shape).then(if(enabled)Modifier.clickable(onClick=full)else Modifier)
        .padding(start=13.dp,end=13.dp,top=14.dp,bottom=12.dp)){
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(7.dp)) {
            StatusDot(category,22)
            Text(report.title.ifBlank{opName(category)},Modifier.weight(1f),fontWeight=FontWeight.SemiBold,
                fontSize=20.sp,letterSpacing=(-.44).sp)
            if(enabled)Icon(Icons.Rounded.AutoAwesome,null,Modifier.size(16.dp))
        }
        if(rows.isEmpty()) {
            if(report.body.isNotBlank())Text(report.body.airportText(now),Modifier.padding(top=10.dp),color=ink.copy(.8f),
                fontSize=15.sp,lineHeight=21.sp)
            report.observations.filter{it.isNotBlank()}.forEach{
                Text(it,Modifier.padding(top=8.dp),color=ink.copy(.8f),fontSize=14.sp,lineHeight=20.sp)
            }
        }else{
            Spacer(Modifier.height(10.dp))
            rows.forEachIndexed{i,info->
                if(i>0)HorizontalDivider(Modifier.padding(start=31.dp),color=ink.copy(.085f))
                Row(Modifier.padding(vertical=9.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    Icon(noticeIcon(info.icon),null,Modifier.size(23.dp))
                    Column(verticalArrangement=Arrangement.spacedBy(3.dp)){
                        if(info.title.isNotBlank())Text(info.title,fontWeight=FontWeight.SemiBold,fontSize=16.sp)
                        if(info.text.isNotBlank())Text(info.text.airportText(now),fontWeight=FontWeight.Normal,color=ink.copy(.75f),
                            fontSize=15.sp,lineHeight=21.sp)
                    }
                }
            }
        }
        if(enabled) {
            HorizontalDivider(Modifier.padding(start=31.dp),color=ink.copy(.085f))
            Row(Modifier.padding(top=10.dp,start=5.dp),verticalAlignment=Alignment.CenterVertically){
                Text("View Full Operational Report",fontSize=15.sp,fontWeight=FontWeight.Medium,color=ink.copy(.72f))
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight,null,Modifier.size(18.dp),tint=ink.copy(.72f))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun ReportSheet(a:Airport,b:AirportBriefing,close:()->Unit) {
    AppBottomSheet(onDismissRequest=close,containerColor=canvas,
        sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true),dragHandle=null) {
        Box(Modifier.fillMaxWidth().fillMaxHeight(.94f)){
            LazyColumn(Modifier.fillMaxSize().testTag("airport-operations"),contentPadding=PaddingValues(
                start=17.dp,end=17.dp,top=50.dp,bottom=50.dp)){
                item {
                    Row(horizontalArrangement=Arrangement.spacedBy(4.dp)){
                        AirportPill(a.code)
                        if(a.icao.isNotEmpty() && a.icao!=a.code)AirportPill(a.icao)
                    }
                    AirportHeading("Airport Operations Report","Current airport advisories, runway delays and aviation weather.")
                }
                val sections=listOf(
                    Triple("Today",3,b.today),Triple("Tomorrow",3,b.tomorrow),
                    Triple("Departures",0,b.departures),Triple("Arrivals",1,b.arrivals),
                    Triple("Weather",2,b.current),Triple("Future Conditions",2,b.outlook))
                sections.forEach{(label,icon,rows)->
                    if(rows.isNotEmpty()){
                        item{
                            Row(Modifier.fillMaxWidth().padding(top=23.dp,bottom=8.dp),verticalAlignment=Alignment.CenterVertically,
                                horizontalArrangement=Arrangement.spacedBy(6.dp)){
                                Icon(noticeIcon(icon),null,Modifier.size(21.dp))
                                Text(label.uppercase(Locale.US),fontSize=14.sp,fontWeight=FontWeight.SemiBold)
                                HorizontalDivider(Modifier.weight(1f),color=secondary.copy(.45f))
                            }
                        }
                        items(rows){row->NoticeDetail(row)}
                    }
                }
            }
            RoundIcon(Icons.Rounded.Close,"Close operations report",close,
                Modifier.align(Alignment.TopEnd).padding(13.dp),size=40,fill=divider)
        }
    }
}

@Composable internal fun NoticeDetail(row:AirportNotice){
    var open by rememberSaveable(row.raw){mutableStateOf(false)}
    val enable=row.raw.isNotBlank()
    Column(Modifier.fillMaxWidth().padding(vertical=7.dp),verticalArrangement=Arrangement.spacedBy(5.dp)){
        if(row.title.isNotBlank())Text(row.title,fontSize=18.sp,fontWeight=FontWeight.SemiBold)
        if(row.text.isNotBlank())SelectionContainer{
            Text(row.text.airportText(now),fontSize=16.sp,lineHeight=22.sp,color=secondary)
        }
        if(row.note.isNotBlank() || enable)Row(Modifier.fillMaxWidth().then(if(enable)Modifier.clickable {open=!open}
            else Modifier).padding(vertical=5.dp),verticalAlignment=Alignment.CenterVertically) {
            Text(row.note.ifBlank{"Source report"}.airportText(now).uppercase(Locale.US),Modifier.weight(1f),color=secondary,
                fontSize=12.sp,fontFamily=FontFamily.Monospace,letterSpacing=.1.sp,lineHeight=16.sp)
            if(enable)Icon(if(open) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                if(open)"Hide source" else "Show source",Modifier.size(21.dp),tint=secondary)
        }
        AnimatedVisibility(open && enable) {
            SelectionContainer{
                Text(row.raw,Modifier.fillMaxWidth().background(paper,RoundedCornerShape(11.dp)).padding(12.dp),
                    fontFamily=FontFamily.Monospace,fontSize=13.sp,lineHeight=18.sp)
            }
        }
    }
}
