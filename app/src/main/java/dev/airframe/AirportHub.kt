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

import android.content.Intent
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.collectLatest

internal val opGreen=Color(0xff11bd78)
internal val opAmber=Color(0xffffaa22)
internal val opRed=Color(0xffff4938)
internal val opClosed=Color(0xffb42768)
internal val opPurple=Color(0xff9c86f6)
internal fun opColor(category:Int)=when(category) {
    0->opGreen
    1->opAmber
    2->opRed
    3,4->opClosed
    else->Color(0xff858899)
}
internal fun opName(category:Int)=when(category) {
    0->"Normal Operations"
    1->"Minor Issues"
    2->"Major Issues"
    3->"Closed"
    4->"Permanently Closed"
    else->"Status unavailable"
}

@Composable internal fun StatusDot(status:Int,size:Int=28) {
    val color=opColor(status)
    Box(Modifier.size(size.dp).background(color.copy(.14f),CircleShape)
        .semantics {contentDescription=opName(status)},contentAlignment=Alignment.Center) {
        Box(Modifier.fillMaxSize(.68f).background(color.copy(.27f),CircleShape),contentAlignment=Alignment.Center){
            Box(Modifier.fillMaxSize(.55f).background(color,CircleShape))
        }
    }
}

@Composable internal fun airportShare(title:String,text:String):()->Unit {
    val context=LocalContext.current
    val n=nav
    return {
        val intent=Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,text)
        runCatching{context.startActivity(Intent.createChooser(intent,title))}
            .onFailure{n.message("No sharing app available.")}
    }
}

internal fun Library.relevantPorts(time:Long,index:AirportIndex):List<Airport> {
    val active=visible.filter{!it.archived && it.end>=time-6*60*MINUTE && it.start<=time+48*60*MINUTE}
        .sortedBy{it.start}.flatMap {listOf(it.from,it.divertedTo ?: it.to)}
    return (starred.mapNotNull{index[it]}+active).distinctBy{it.code}.take(45)
}
internal fun AirportFeed.groups(ports:List<Airport>,region:AirportRegion?):List<Pair<String,List<AirportSignal>>> {
    val all=rows.filter{region==null || if(region.countries.isEmpty())
        it.port.code in region.codes else it.port.country in region.countries}
    val byCode=all.associateBy{it.port.code}
    val priority=ports.mapNotNull{byCode[it.code]}
    return buildList {
        if(priority.isNotEmpty())add("For You" to priority)
        if(region==null) {
            listOf(3,4,2,1).forEach {level->
                val impacted=all.filter{it.status==level}.sortedByDescending{it.cumulative}
                if(impacted.isNotEmpty())add(opName(level) to impacted)
            }
        }
        val display=region?.let{listOf(it)}?:regions.filterNot { it.name.equals("All",true) }
        val used=hashSetOf<String>()
        display.forEach{r->
            val list=r.codes.mapNotNull{byCode[it]}
            if(list.isNotEmpty()) {
                add(r.name to list)
                used.addAll(list.map{it.port.code})
            }
        }
        val rest=all.filter{it.port.code !in used && it !in priority}
        if(rest.isNotEmpty())add((if(display.isEmpty())"Airports" else "Other airports") to rest)
    }
}

@Composable
fun AirportsScreen() {
    val n=nav
    val s=state
    val time=now
    val lib=s.library
    val priority=remember(lib,time/(10*MINUTE)){lib.relevantPorts(time,n.repo.index)}
    val codes=remember(priority){priority.map{it.code}}
    // Local-only airports have no ID in the remote feed. Changing a star
    // there must not tear down the panel underneath the search sheet.
    val remoteCodes=remember(codes,lib.cloud.airportIds){
        codes.filterNot{lib.cloud.airportIds[it].isNullOrBlank()}
    }
    val live=s.connected && !prefs.sample
    var feed by remember(live){mutableStateOf(if(live)n.repo.quickAirports() else null)}
    var issue by remember{mutableStateOf("")}
    var request by remember{mutableIntStateOf(0)}
    var loading by remember{mutableStateOf(false)}
    LaunchedEffect(live,s.online,remoteCodes,request) {
        if(!live)return@LaunchedEffect
        loading=true
        issue=""
        try{
            if(feed==null)feed=n.repo.cachedAirports()
            if(s.online) feed=n.repo.airportHome(remoteCodes,request!=0)
        }catch(e:CancellationException){throw e}
        catch(e:Exception){issue=(e as? AccessProblem)?.reason?.text?:"Airport status is temporarily unavailable."}
        finally{loading=false}
    }
    var mode by rememberSaveable{mutableStateOf(false)}
    var selected by rememberSaveable{mutableStateOf("")}
    val current=feed
    val region=current?.regions?.firstOrNull{it.name==selected}
    val groups=remember(current,priority,region){current?.groups(priority,region).orEmpty()}
    val withoutStatus=remember(priority,groups,region){
        if(groups.isEmpty() || region!=null)emptyList() else {
            val listed=groups.flatMap{it.second}.mapTo(hashSetOf()){it.port.code}
            priority.filterNot{it.code in listed}
        }
    }
    val fallback=remember(lib,priority){
        (priority+lib.visible.sortedByDescending{it.start}.flatMap{listOf(it.from,it.to)}+
            listOfNotNull(n.repo.index["SFO"],n.repo.index["LHR"],n.repo.index["HND"]))
            .distinctBy{it.code}.take(15)
    }
    val events=remember{MutableSharedFlow<List<Point>>(extraBufferCapacity=1,
        onBufferOverflow=kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST)}
    var extra by remember(region,live){mutableStateOf(emptyList<AirportSignal>())}
    LaunchedEffect(live,s.online,region,events) {
        if(live && s.online)events.collectLatest{box->
            delay(760L)
            if(box.isEmpty()){ extra=emptyList();return@collectLatest }
            try {extra=n.repo.airportMarkers(box)}
            catch(e:CancellationException){throw e}
            catch(_:Exception){extra=emptyList()}
        }
    }
    val pins=remember(current,priority,region,extra){
        val primary=priority.mapNotNull{it.pos}
        val regionPorts=current?.rows?.filter{it.port.code in region?.codes.orEmpty()}?.mapNotNull{it.port.pos}.orEmpty()
        val focus=focusOnAirports(region?.polygon?.ifEmpty{regionPorts}?:primary)
            ?:focusOnAirports(regionPorts)?:Point(38.5,-94.0)
        val zoom=if(region==null)1f else {
            val axis=Basis(focus)
            val span=regionPorts.maxOfOrNull{max(abs(it.vector().dot(axis.right)),1.22f*abs(it.vector().dot(axis.up)))}?:.6f
            (.67f/span.coerceAtLeast(.1f)).coerceIn(1.08f,3.9f)
        }
        val rows=(extra+current?.rows.orEmpty()).distinctBy{it.port.code}
        AirportDots(focus,rows,codes.toSet(),zoom,n::port){events.tryEmit(it)}
    }
    val scroll=rememberLazyListState()
    val scope=rememberCoroutineScope()
    val bar=WindowInsets.statusBars.asPaddingValues().calculateTopPadding()+4.dp
    val shared=remember(current,groups,mode){
        buildString{
            appendLine("Airports · "+if(mode)"All Day" else "Now")
            val seen=hashSetOf<String>()
            groups.forEach{(_,ports)->ports.take(8).forEach{
                if(seen.size<16 && seen.add(it.port.code)){
                    appendLine(it.port.code+" · "+it.port.name+" · "+opName(it.status))
                    appendLine("Departures "+it.departures.asText(mode)+"   Arrivals "+it.arrivals.asText(mode))
                }
            }}
            if(current!=null)append("Updated "+Instant.ofEpochMilli(current.fetched))
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val top=if(maxWidth>maxHeight)(maxHeight*.30f).coerceAtLeast(bar) else (maxHeight*.425f).coerceAtMost(485.dp)
        val gap=8.dp
        val sheet=rememberMapSheet(scroll,top,bar,maxHeight,minimum=205.dp)
        RouteMap(n.repo.map,emptyList(),time,Modifier.fillMaxSize(),night=night,topSpace=bar.value+18,
            viewport=(top.value+23)/maxHeight.value,previewGestures=true,airports=pins,
            uncovered={sheet.extra},onExpand={sheet.settle(!sheet.lowered)})
        Box(Modifier.fillMaxWidth().mapPreview(top,sheet).safeMapSides().padding(horizontal=gap)){
            TopControls(airports=false)
        }
        LazyColumn(Modifier.fillMaxSize().padding(top=bar,start=gap,end=gap)
            .flightSheet(sheet,canvas).testTag("airports-list"),state=scroll,overscrollEffect=null){
            item("airport-map"){Spacer(Modifier.fillMaxWidth().height(top-bar))}
            stickyHeader("airport-title"){
                Column(Modifier.fillMaxWidth().background(canvas).mapHandle(sheet)
                    .padding(start=16.dp,end=11.dp,top=10.dp,bottom=6.dp)){
                    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(9.dp)){
                        Text("Airports",Modifier.weight(1f),fontSize=30.sp,fontWeight=FontWeight.Bold,letterSpacing=(-1).sp)
                        if(groups.isNotEmpty()) RoundIcon(Icons.Rounded.IosShare,"Share airports",
                            airportShare("Share airports",shared),size=38,fill=divider)
                        RoundIcon(Icons.Rounded.Close,"Close airports",n::back,size=38,fill=divider)
                    }
                    if(live)AirportFilter(current?.regions.orEmpty(),selected,mode,{mode=it}){value->
                        selected=value
                        if(scroll.firstVisibleItemIndex>1)scope.launch {scroll.scrollToItem(1)}
                    }
                }
            }
            if(!s.online || s.issue!=null)item {StatusBanner()}
            // Keep the interval list stable during a live request. Error,
            // progress and fallback rows used to replace one another during
            // measure when a result arrived on the same frame as navigation.
            item("feed-state") {
                Column(Modifier.fillMaxWidth()){
                    if(issue.isNotEmpty())Row(Modifier.padding(horizontal=14.dp),
                        verticalAlignment=Alignment.CenterVertically){
                        Text(issue,Modifier.weight(1f),color=amber,fontSize=13.sp)
                        TextButton({request++}){Text("Retry")}
                    }
                    if(loading && current==null)
                        LinearProgressIndicator(Modifier.fillMaxWidth().padding(17.dp))
                }
            }
            if(groups.isEmpty()){
                item {Text(if(priority.isNotEmpty())"For You" else "Explore",
                    Modifier.padding(horizontal=18.dp,vertical=7.dp),fontSize=17.sp,fontWeight=FontWeight.SemiBold)}
                items(fallback,key={"airport-"+it.code}){port->Box(Modifier.padding(horizontal=12.dp,vertical=5.dp)){ AirportTile(port) }}
            }
            if(withoutStatus.isNotEmpty()){
                item("saved-local"){Text("Saved airports",Modifier.padding(horizontal=16.dp,vertical=6.dp),
                    fontSize=16.sp,fontWeight=FontWeight.SemiBold)}
                items(withoutStatus,key={"local-"+it.code}){p->Box(Modifier.padding(horizontal=12.dp,vertical=5.dp)){ AirportTile(p) }}
            }
            groups.forEachIndexed{idx,(title,rows)->
                item("region-$idx"){
                    Column(Modifier.padding(start=16.dp,end=15.dp,top=if(idx==0)0.dp else 19.dp,bottom=7.dp)){
                        Text(title,fontWeight=FontWeight.SemiBold,fontSize=16.sp)
                        if(title=="For You") Label("Favorites and airports from your active flights")
                    }
                }
                items(rows,key={"$idx-${it.port.code}"},contentType={"airport-status"}){r->
                    AirportSignalRow(r,mode,r.port.code in codes,r.port.code in lib.starred,lib.cloud.initial){n.port(r.port)}
                }
            }
            item("air-footer"){
                Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp).padding(bottom=74.dp)){
                    if(current!=null)Label((if(!s.online)"Saved " else "Updated ")+
                        Instant.ofEpochMilli(current.fetched).atZone(ZoneId.systemDefault())
                            .format(DateTimeFormatter.ofPattern(if(prefs.clock24)"MMM d · HH:mm z" else "MMM d · h:mm a z",Locale.US)))
                    if(s.online && live)TextButton({request++},enabled=!loading){Text("Refresh airports")}
                }
            }
        }
        RoundIcon(Icons.Rounded.Search,"Search airports",{n.go(Page.AirportLookup)},
            Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(end=22.dp,bottom=18.dp),
            53,if(night)Color(0xf037373b) else paper,ink)
    }
}

@Composable private fun AirportFilter(regions:List<AirportRegion>,selected:String,day:Boolean,
                                      chooseMode:(Boolean)->Unit,choose:(String)->Unit) {
    var menu by remember{mutableStateOf(false)}
    Row(Modifier.fillMaxWidth().padding(top=5.dp),verticalAlignment=Alignment.CenterVertically) {
        Box {
            Row(Modifier.clip(CircleShape).clickable{menu=true}.padding(vertical=10.dp),
                verticalAlignment=Alignment.CenterVertically) {
                Text(if(day)"All Day" else "Now",fontSize=16.sp,fontWeight=FontWeight.Medium)
                Icon(Icons.Rounded.KeyboardArrowDown,null,Modifier.size(23.dp))
            }
            DropdownMenu(menu,{menu=false},shape=RoundedCornerShape(20.dp)) {
                listOf("Now" to "Live status and advisories","All Day" to "Overview totals for today").forEachIndexed{i,(label,hint)->
                    DropdownMenuItem({
                        Column{ Text(label,fontSize=16.sp);Label(hint) }
                    },{menu=false;chooseMode(i==1)},leadingIcon={
                        if(day==(i==1))Icon(Icons.Rounded.Check,null) else Spacer(Modifier.width(23.dp))})
                }
            }
        }
        Box(Modifier.padding(horizontal=9.dp).size(1.dp,18.dp).background(divider))
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(2.dp)){
            (listOf("")+regions.map{it.name}.distinct().filter{it.isNotBlank() && !it.equals("All",true)}).forEach{region->
                val on=region==selected
                Text(region.ifEmpty{"All"},Modifier.clip(CircleShape).background(if(on)divider else Color.Transparent)
                    .clickable{choose(region)}.semantics{this.selected=on}.padding(horizontal=10.dp,vertical=8.dp),
                    fontSize=16.sp,fontWeight=if(on)FontWeight.SemiBold else FontWeight.Normal,color=if(on)ink else secondary)
            }
        }
    }
}

internal fun Int.percent(total:Int)=if(total<=0)"—" else "${(100.0*this/total).roundToInt()}%"
internal fun Double.airportPercent()=if(!isFinite() || this !in 0.0..1.0)"—" else "${(this*100).roundToInt()}%"
internal fun AirportDirection.cells(day:Boolean):List<Pair<String,String>> {
    if(!day)return listOf(onTime.airportPercent() to "",if(delay<0)"—" to "" else duration(delay*MINUTE) to "",canceled.airportPercent() to "")
    val o=today?:return List(3){"—" to ""}
    return listOf(o.on,o.delayed,o.cancelled).map{it.percent(o.total) to it.usNumber()}
}
private fun AirportDirection.asText(day:Boolean)=cells(day).zip(if(day)listOf("on time","delayed","canceled")
    else listOf("on time","avg. delay","canceled")).joinToString(" · "){it.first.first+" "+it.second}

@Composable private fun AirportSignalRow(row:AirportSignal,day:Boolean,active:Boolean,favorite:Boolean,initial:String,open:()->Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick=open).padding(start=12.dp,end=10.dp,top=8.dp,bottom=9.dp),
        verticalAlignment=Alignment.CenterVertically) {
        Column(Modifier.width(48.dp),horizontalAlignment=Alignment.CenterHorizontally) {
            Box(Modifier.size(42.dp,40.dp)) {
                StatusDot(row.status,31)
                if(active)Box(Modifier.align(Alignment.BottomEnd).size(22.dp).background(canvas,CircleShape)
                    .padding(2.dp).background(if(favorite)opAmber else opPurple,CircleShape),contentAlignment=Alignment.Center){
                    if(favorite)Icon(Icons.Rounded.Star,null,Modifier.size(13.dp),tint=Color.White)
                    else Text(initial.take(1).ifBlank{"•"},color=Color.White,fontSize=10.sp,fontWeight=FontWeight.SemiBold,lineHeight=12.sp)
                }
            }
            Text(row.port.code,color=secondary,fontSize=12.sp,fontWeight=FontWeight.Medium)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(2.dp)){
            Text(row.port.name,fontSize=17.sp,fontWeight=FontWeight.SemiBold,letterSpacing=(-.42).sp,
                maxLines=1,overflow=TextOverflow.Ellipsis)
            if(!day && row.warnings.isNotEmpty())Text(row.warnings.joinToString(" · ").airportText(now),fontSize=13.sp,
                color=if(row.status==1)amber else red,lineHeight=16.sp)
            Spacer(Modifier.height(3.dp))
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp)){
                listOf("ON TIME",if(day)"DELAYED" else "AVG. DELAY","CANCELED").forEach{
                    FitLine(it,12,secondary,Modifier.weight(1f),FontWeight.Medium,9)
                }
            }
            listOf(row.departures,row.arrivals).forEachIndexed{i,line->
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp),
                    verticalAlignment=Alignment.CenterVertically){
                    line.cells(day).forEachIndexed{j,(value,count)->
                        Row(Modifier.weight(1f),verticalAlignment=Alignment.CenterVertically) {
                            if(j==0) {
                                Icon(Icons.AutoMirrored.Rounded.Outbound,
                                    if(i==0)"Departures" else "Arrivals",Modifier.size(13.dp).rotate(if(i==0)0f else 90f),tint=ink)
                                Spacer(Modifier.width(3.dp))
                            }
                            if(count.isEmpty())Text(value,fontSize=14.sp,maxLines=1,fontWeight=FontWeight.Medium)
                            else {
                                FitLine(value,14,ink,Modifier.weight(1.15f),FontWeight.Medium,9)
                                FitLine(count,13,secondary,Modifier.weight(1f),FontWeight.Normal,9)
                            }
                        }
                    }
                }
            }
        }
    }
}
