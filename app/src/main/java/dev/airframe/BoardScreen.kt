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

import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.focus.focusRequester

@Composable internal fun BoardScreen(a:Airport,out:Boolean){
    val n=nav
    val s=state
    val time=now
    val canLoad=s.online && s.connected && !s.settings.sample && !s.library.cloud.airportIds[a.code].isNullOrBlank()
    var snapshot by remember(a.code,out,s.connected){mutableStateOf(n.repo.quickBoard(a,out))}
    var busy by remember{mutableStateOf(false)}
    var issue by remember{mutableStateOf("")}
    var request by remember{mutableIntStateOf(0)}
    val today=a.date(time)
    var day by rememberSaveable{mutableIntStateOf(1)}
    val date=today.plusDays(day-1L)
    val title=if(out)"Departures" else "Arrivals"
    val stamp=time/(3*MINUTE)
    LaunchedEffect(canLoad,s.connected,request,stamp){
        if(!s.connected || s.settings.sample)return@LaunchedEffect
        busy=true
        try{
            if(snapshot==null)snapshot=try{ n.repo.readBoard(a,out) }
                catch(e:CancellationException){throw e}catch(_:Exception){null}
            if(canLoad && (request!=0 || time-(snapshot?.fetched?:0L)>=3*MINUTE ||
                snapshot?.let{a.date(it.fetched)!=today || it.version==0}!=false)){
                issue=""
                snapshot=n.repo.board(a,out)
            }
        }catch(e:CancellationException){throw e}
        catch(e:Exception){issue=(e as? AccessProblem)?.reason?.text?:"The flight board is unavailable."}
        finally{busy=false}
    }
    val source=snapshot
    val valid=source?.covers(a,date)==true
    val lib=s.library
    val rawRows=remember(lib,source,out,date){boardRows(a,out,date,
        source?.flights?:lib.airports[a.code]?.board.orEmpty(),lib.visible)}
    val saved=remember(lib){lib.visible.filterNot{it.archived || it.random || !it.mine}.associateBy{it.id}}
    var query by rememberSaveable{mutableStateOf("")}
    var airlines by rememberSaveable{mutableStateOf(listOf<String>())}
    var codes by rememberSaveable{mutableStateOf(listOf<String>())}
    var terminal by rememberSaveable{mutableStateOf(listOf<String>())}
    var category by rememberSaveable{mutableStateOf(BoardFilter.ALL)}
    var panel by rememberSaveable{mutableStateOf("")}
    var codeshares by rememberSaveable{mutableStateOf(false)}
    val rows=remember(rawRows,codeshares) { if(codeshares)rawRows else rawRows.filterNot{it.partnerOnly} }
    var hour by rememberSaveable(day){mutableLongStateOf(-1L)}
    var all by rememberSaveable(day){mutableStateOf(false)}
    val scroll=rememberLazyListState(initialFirstVisibleItemIndex=1)
    val scope=rememberCoroutineScope()
    var first by rememberSaveable{mutableStateOf(true)}
    LaunchedEffect(rows.isNotEmpty() || valid) {
        if(first && (rows.isNotEmpty() || valid)){
            first=false
            scroll.scrollToItem(1)
        }
    }
    fun reset(){hour=-1L;scope.launch{scroll.scrollToItem(1)}}
    val filtered=remember(rows,out,airlines,codes,terminal,category,query,codeshares,time/MINUTE){
        rows.filterBoard(query,out,category,time).filter{
            (airlines.isEmpty() || it.carrier in airlines) && (codes.isEmpty() || it.boardOther(out).code in codes) &&
                (terminal.isEmpty() || it.boardOrigin(out).terminal in terminal)
        }
    }
    val active=airlines.isNotEmpty() || codes.isNotEmpty() || terminal.isNotEmpty() || category!=BoardFilter.ALL || query.isNotBlank()
    val hours=remember(a,filtered,active,codeshares,out,source,date,time/MINUTE){
        // Airport-wide totals cannot describe a filtered list or a list
        // expanded to include marketing flight numbers.
        val totals=if(active || codeshares)emptyList() else source?.hourly?.atAirport(a,date).orEmpty()
        when {
            totals.isNotEmpty()->totals
            filtered.isEmpty()->emptyList()
            else->boardHours(a,date,filtered,out,time)
        }
    }
    val shown=remember(filtered,all,day,hour,time/MINUTE,active){
        when{
            hour>=0 -> filtered.filter{it.boardTime(out) in hour until (hour+HOUR)}
            day==1 && !all && !active->filtered.filter{it.stillExpected(out,time)}
            else->filtered
        }
    }
    val (before,after)=remember(shown,time/MINUTE,day){
        if(day==1)shown.partition{it.boardTime(out)<time} else emptyList<Flight>() to shown
    }
    val showNow=day==1 && shown.isNotEmpty() && (hour<0 || time in hour until (hour+HOUR))
    val showEmpty=shown.isEmpty() && !busy
    val direction=if(out)"To" else "From"
    val share=remember(a,source,date,title,filtered){
        listOf(a.code+" · "+title+" · "+date.toString(),filtered.size.flightCountText(),
            source?.link.orEmpty()).filter{it.isNotBlank()}.joinToString("\n")
    }
    fun view(f:Flight){ n.detail(saved[f.id]?:f) }
    AirportFrame(a,scroll,"flight-board",n::back,filters={
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start=14.dp,end=14.dp,bottom=6.dp),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(5.dp)){
            BoardButton("Share",Icons.Rounded.IosShare,true,drop=false,click=airportShare("Share flight board",share))
            DayMenu(day,listOf("Yesterday","Today","Tomorrow")){day=it;all=false;reset()}
            BoardButton(codes.brief(direction),if(out)Icons.Rounded.FlightTakeoff else Icons.Rounded.FlightLand,
                codes.isNotEmpty()){panel=direction}
            BoardButton(airlines.brief("Airline"),Icons.Rounded.AirplanemodeActive,airlines.isNotEmpty()){panel="Airline"}
            BoardButton("Codeshares",if(codeshares)Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff,
                codeshares,drop=false){codeshares=!codeshares}
            if(terminal.isNotEmpty() || rows.any{it.boardOrigin(out).terminal.isNotBlank()})
                BoardButton(terminal.brief("Terminal"),Icons.Rounded.HomeWork,terminal.isNotEmpty()){panel="Terminal"}
            BoardButton(if(category==BoardFilter.ALL)"Status" else category.label,Icons.Rounded.Adjust,
                category!=BoardFilter.ALL){panel="Status"}
            BoardButton(query.ifEmpty{"Search"},Icons.Rounded.Search,query.isNotBlank(),false){panel="Search flights"}
            if(canLoad)BoardButton("Refresh",Icons.Rounded.Refresh,false,false){if(!busy)request++}
        }
    }) {
        item("state"){
            Column(Modifier.fillMaxWidth().padding(horizontal=15.dp)){
                if(busy && !valid)LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical=10.dp))
                if(!s.online || s.issue!=null)StatusBanner()
                if(issue.isNotEmpty())Text(issue,color=amber,fontSize=14.sp)
                if(!valid && !busy || valid && (!s.online || time-source!!.fetched>15*MINUTE)){
                    Label(when{
                        valid->"Saved "+a.format(source?.fetched,if(prefs.clock24)"MMM d · HH:mm z" else "MMM d · h:mm a z")
                        s.settings.sample->"Sample flights"
                        else->"Only saved flights are available"
                    },Modifier.padding(vertical=6.dp))
                }
                if(active)TextButton({codes=emptyList();airlines=emptyList();terminal=emptyList();category=BoardFilter.ALL;query="";reset()}){
                    Text("Clear filters · ${filtered.size.flightCountText()}")
                }
            }
        }
        if(hours.isNotEmpty())item("plot") {
            BoardPlot(a,out,hours,time.takeIf{day==1},hour){hour=if(hour==it)-1L else it}
        }
        item("title"){
            Row(Modifier.padding(horizontal=14.dp,vertical=9.dp),verticalAlignment=Alignment.CenterVertically) {
                Text(title,Modifier.weight(1f),fontSize=21.sp,fontWeight=FontWeight.SemiBold,letterSpacing=(-.52).sp)
                when{
                    hour>=0->TextButton({hour=-1L}){Text("All hours")}
                    day==1 && !active && (all || filtered.size>shown.size)->Text(if(all)"Hide Earlier Flights" else "Show Earlier Flights",
                        Modifier.clickable{all=!all}.padding(vertical=9.dp),fontSize=14.sp,color=tint)
                    else->Label(shown.size.flightCountText())
                }
            }
        }
        items(before,key={"before-"+it.id},contentType={"flight"}){row->BoardLine(row,out,row.id in saved,codeshares){view(row)}}
        if(showNow)item("now"){
            Row(Modifier.fillMaxWidth().background(divider.copy(.67f)).padding(horizontal=15.dp,vertical=4.dp),
                horizontalArrangement=Arrangement.SpaceBetween){
                Text(a.clock(time,prefs.clock24)+" LOCAL TIME",fontSize=12.sp,color=secondary)
                Text("NOW",fontSize=12.sp,color=secondary,fontWeight=FontWeight.Medium)
            }
        }
        items(after,key={"after-"+it.id},contentType={"flight"}){row->BoardLine(row,out,row.id in saved,codeshares){view(row)}}
        if(showEmpty)item("empty"){
            Label(when{
                hour>=0->"No flights in this hour."
                active->"No flights match your filters."
                filtered.isNotEmpty()->"No more flights today."
                valid->"No flights listed for this date."
                else->"No saved flights for this date."
            },Modifier.padding(16.dp))
        }
        if(valid)item("source"){Label("Updated "+a.format(source?.fetched,
            if(prefs.clock24)"MMM d · HH:mm z" else "MMM d · h:mm a z"),Modifier.padding(16.dp))}
    }
    if(panel!="")BoardChooser(panel,out,rows,when(panel){"Airline"->airlines;"Terminal"->terminal;"Status"-> listOf(category.label)
        else->codes},query,{panel=""}){choices,input->
        when(panel){
            "Airline"->airlines=choices
            "Terminal"->terminal=choices
            "Status"->category=BoardFilter.entries.find{it.label==choices.firstOrNull()}?:BoardFilter.ALL
            "Search flights"->query=input
            else->codes=choices
        }
        panel=""
        reset()
    }
}

private fun List<String>.brief(label:String)=when(size){0->label;1->first();else->"$label ($size)"}

@Composable internal fun BoardButton(text:String,icon:ImageVector,on:Boolean=false,drop:Boolean=true,click:()->Unit) {
    val fg=if(on)Color.White else ink
    Row(Modifier.clip(CircleShape).background(if(on)Color(0xff0879ee) else Color.Transparent)
        .border(.7.dp,divider,CircleShape).clickable(onClick=click)
        .padding(start=10.dp,end=if(drop)6.dp else 10.dp,top=7.dp,bottom=7.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(4.dp)){
        Icon(icon,null,Modifier.size(15.dp),tint=fg)
        Text(text.take(24),fontSize=13.sp,fontWeight=FontWeight.Medium,color=fg,maxLines=1)
        if(drop)Icon(Icons.Rounded.KeyboardArrowDown,null,Modifier.size(16.dp),tint=fg.copy(.8f))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun BoardChooser(title:String,out:Boolean,rows:List<Flight>,original:List<String>,query:String,
                                      close:()->Unit,apply:(List<String>,String)->Unit){
    val search=title=="Search flights"
    val airlines=title=="Airline"
    val single=title=="Status"
    val carriers=state.library.cloud.carriers
    val options=remember(title,out,rows){
        when(title){
            "Status"->BoardFilter.entries.map{it.label to it.label}
            "Airline"->rows.map{it.carrier to it.airline.ifBlank{it.carrier}}
            "Terminal"->rows.map{it.boardOrigin(out).let{stop->stop.terminal to stop.terminalLabel}}
            else->rows.map{it.boardOther(out).let{p->p.code to p.city+" · "+p.name}}
        }.filter{it.first.isNotBlank()}.distinctBy{it.first}.let {if(single)it else it.sortedBy{r->r.second}}
    }
    val groups=remember(carriers,options,airlines) {
        if(!airlines)emptyMap() else {
            val used=options.mapTo(hashSetOf()){it.first}
            carriers.filter{it.code in used && it.alliance.isNotBlank()}.groupBy{it.alliance}.mapValues{(_,r)->r.map{it.code}.distinct()}
        }
    }
    var selection by rememberSaveable(title){mutableStateOf(original)}
    var input by rememberSaveable(title){mutableStateOf(if(search)query else "")}
    val focus=remember{androidx.compose.ui.focus.FocusRequester()}
    val visible=remember(options,input){options.filter{input.isBlank() || it.first.contains(input,true)||it.second.contains(input,true)}}
    AppBottomSheet(onDismissRequest=close,containerColor=canvas,
        sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true)){
        Column(Modifier.fillMaxWidth().navigationBarsPadding().imePadding()
            .padding(start=15.dp,end=15.dp,bottom=15.dp),verticalArrangement=Arrangement.spacedBy(9.dp)){
            Row(verticalAlignment=Alignment.CenterVertically){
                Text(title,Modifier.weight(1f),fontSize=22.sp,fontWeight=FontWeight.SemiBold)
                TextButton({selection=emptyList();input=""}){Text("Clear")}
                FilledTonalButton({apply(selection,input.trim())}){Text("Done")}
            }
            if(!single && (search || options.size>6)){
                SearchField(input,{input=it.take(70)},if(search)"Flight, airline, city or gate" else "Search",
                    Modifier.focusRequester(focus),tag="board-search")
                if(search)LaunchedEffect(Unit){withFrameNanos{};focus.requestFocus()}
            }
            if(!search) LazyColumn(Modifier.fillMaxWidth().heightIn(max=480.dp)){
                if(!single)item {
                    TextButton({apply(emptyList(),"")}){Text("All "+when(title){
                        "Airline"->"airlines";"Terminal"->"terminals";else->"airports"})}
                }
                if(airlines && input.isEmpty()) {
                    groups.toSortedMap().forEach{(name,codes)->
                        item {
                            Row(Modifier.fillMaxWidth().clickable{selection=if(selection.containsAll(codes))selection-codes.toSet()
                                else (selection+codes).distinct()}.padding(horizontal=10.dp,vertical=13.dp),
                                verticalAlignment=Alignment.CenterVertically){
                                Icon(Icons.Rounded.Public,null,Modifier.size(19.dp),tint=tint)
                                Text(name,Modifier.weight(1f).padding(start=9.dp),fontSize=16.sp,fontWeight=FontWeight.Medium)
                                if(selection.containsAll(codes))Icon(Icons.Rounded.Check,null,tint=tint)
                            }
                        }
                    }
                    item{HorizontalDivider(color=divider)}
                }
                items(visible,key={it.first}){(code,label)->
                    Row(Modifier.fillMaxWidth().clickable {
                        if(single)apply(listOf(code),"")
                        else selection=if(code in selection)selection-code else selection+code
                    }.padding(horizontal=10.dp,vertical=13.dp),verticalAlignment=Alignment.CenterVertically,
                        horizontalArrangement=Arrangement.spacedBy(9.dp)){
                        if(airlines)CarrierBadge(code,23)
                        else if(code!=label && title!="Terminal")AirportPill(code)
                        Text(label,Modifier.weight(1f),fontSize=15.sp,fontWeight=FontWeight.Medium)
                        if(code in selection)Icon(Icons.Rounded.Check,"Selected",tint=tint)
                    }
                }
                if(visible.isEmpty())item{Label("No matches",Modifier.padding(14.dp))}
            }
        }
    }
}

@Composable private fun BoardPlot(a:Airport,out:Boolean,hours:List<BoardHour>,time:Long?,hour:Long,
                                  choose:(Long)->Unit) {
    val pager=rememberPagerState{2}
    val scope=rememberCoroutineScope()
    val colors=listOf(opGreen,opAmber,opRed,ink.copy(.86f),opClosed)
    val names=listOf("On Time","15m+","45m+","Canceled","Diverted")
    val muted=secondary
    val grid=divider
    val selected=tint
    val fmt=if(prefs.clock24)"H" else "h"
    val title=if(out)"Gate Departure" else "Gate Arrival"
    val max=hours.maxOfOrNull{it.total}?:0
    val step=listOf(1,2,5,10,15,20,25,50,75,100,150,200,500).firstOrNull{it*4>=max}?:((max+3)/4)
    val selectedHour=hours.firstOrNull{it.at==hour}
    val nowIndex=if(time==null)-1 else hours.indexOfFirst{time in it.at until it.at+HOUR}
    val focus=if(selectedHour==null)nowIndex else hours.indexOf(selectedHour)
    val legend=remember(a,hours,fmt){hours.map{a.format(it.at,fmt)}}
    val desc=remember(a,hours){hours.joinToString(". "){a.format(it.at,"HH:mm z")+
        " · ${it.total.flightCountText()}, ${it.on} on time, ${it.late15+it.late45} late, ${it.canceled} canceled, ${it.diverted} diverted"}}
    Column(Modifier.fillMaxWidth().padding(top=14.dp)){
        Text(title+(if(pager.currentPage==0)"s Per Hour" else " Performance"),
            Modifier.padding(horizontal=13.dp),fontSize=18.sp,letterSpacing=(-.4).sp,fontWeight=FontWeight.SemiBold)
        Row(Modifier.fillMaxWidth().padding(horizontal=12.dp,vertical=8.dp),horizontalArrangement=Arrangement.spacedBy(5.dp)){
            names.forEachIndexed{i,label->
                Row(Modifier.weight(if(i==1 || i==2).78f else 1.17f),verticalAlignment=Alignment.CenterVertically,
                    horizontalArrangement=Arrangement.spacedBy(3.dp)){
                    Box(Modifier.size(6.dp).background(colors[i],CircleShape))
                    FitLine(label,11,secondary,Modifier.weight(1f),FontWeight.Medium,8)
                }
            }
        }
        if(selectedHour!=null) {
            val text=a.clock(selectedHour.at,prefs.clock24)+" · "+selectedHour.total.flightCountText()+
                    if(selectedHour.total==0)"" else " · ${selectedHour.on.percent(selectedHour.total)} on time"
            Label(text,Modifier.padding(horizontal=12.dp))
        }
        HorizontalPager(pager,Modifier.fillMaxWidth().height(195.dp),key={it}) {page->
            val cap=if(page==0)step*4 else 100
            Canvas(Modifier.fillMaxSize().padding(horizontal=8.dp).semantics{contentDescription=desc}
                .pointerInput(hours,page){detectTapGestures{p->
                    val w=size.width-(if(page==0)31f else 38f)*density
                    if(p.x<w && w>0)choose(hours[(p.x*hours.size/w).toInt().coerceIn(hours.indices)].at)
                }}){
                val d=density
                val width=(size.width-(if(page==0)31f else 38f)*d).coerceAtLeast(1f)
                val top=22*d
                val plot=(size.height-top-22*d).coerceAtLeast(1f)
                val slot=width/hours.size
                val p=android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply{
                    color=muted.toArgb()
                    textSize=10.9f*d
                }
                val c=drawContext.canvas.nativeCanvas
                for(i in 0..4){
                    val y=top+plot*(4-i)/4
                    drawLine(grid.copy(.71f),Offset(0f,y),Offset(width,y),.8f*d)
                    val txt=(i*cap/4).toString()+if(page==0)"" else "%"
                    c.drawText(txt,width+4*d,y+3*d,p)
                }
                p.textAlign=android.graphics.Paint.Align.CENTER
                if(focus>=0) {
                    val x=(focus+.5f)*slot
                    drawLine((if(hour>=0)selected else muted).copy(.54f),Offset(x,top-6*d),Offset(x,top+plot),
                        d,pathEffect=PathEffect.dashPathEffect(floatArrayOf(2*d,2*d)))
                    val tag=if(selectedHour!=null)a.format(hour,if(fmt=="H")"HH:mm" else "h a") else "NOW"
                    val half=(p.measureText(tag)/2+6*d).coerceAtMost(width/2)
                    val cx=x.coerceIn(half,width-half)
                    drawRoundRect(grid,Offset(cx-half,0f),Size(2*half,16*d),CornerRadius(8*d))
                    c.drawText(tag,cx,12*d,p)
                }
                hours.forEachIndexed{i,v->
                    val x=(i+.5f)*slot
                    var y=top+plot
                    val lines=v.levels
                    for(k in lines.indices.reversed()){
                        if(lines[k]==0)continue
                        val height=plot*lines[k]/if(page==0)cap else v.total.coerceAtLeast(1)
                        y-=height
                        val opacity=if(hour<0 || v.at==hour)1f else .38f
                        drawRoundRect(colors[k].copy(alpha=opacity),Offset(x-slot*.295f,y),
                            Size(slot*.59f,height.coerceAtLeast(1f)),CornerRadius(d))
                    }
                    if(i%2==0)c.drawText(legend[i],x,size.height-6*d,p)
                }
            }
        }
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.Center){
            for(i in 0..1)Box(Modifier.size(21.dp).clickable{scope.launch{pager.animateScrollToPage(i)}}.semantics{
                contentDescription=if(i==0)"Hourly flights" else "Hourly performance"
            },contentAlignment=Alignment.Center){
                Box(Modifier.size(7.dp).background(if(i==pager.currentPage)ink else divider,CircleShape))
            }
        }
    }
}

@Composable private fun BoardLine(f:Flight,out:Boolean,tracked:Boolean,codeshares:Boolean,click:()->Unit){
    val stop=f.boardOrigin(out)
    val airport=stop.airport
    val other=f.boardOther(out)
    val scheduled=f.boardTime(out)
    val best=if(out)f.start else f.end
    val actual=stop.gateTime.actual!=null
    val phase=f.phase(now)
    val canceled=phase==Phase.CANCELLED
    val delta=stop.gateTime.delta?:0
    val disrupted=canceled || phase==Phase.DIVERTED
    val changed=best!=scheduled && !disrupted
    val predicted=!disrupted && !actual && stop.gateTime.prediction?.let{it-scheduled>=15*MINUTE}==true
    val waiting=f.pendingReport(now,phase)?.takeIf{it.departure==out}
    val stale=!actual && best<now && !canceled && phase==Phase.SCHEDULED
    val status=when{
        canceled -> "Canceled"
        phase==Phase.DIVERTED -> "Diverted"+(f.divertedTo?.let{" to "+it.code}?:"")
        out && (phase==Phase.SCHEDULED || phase==Phase.BOARDING) && stop.boarding.isNotBlank()->stop.boarding
        waiting!=null->waiting.brief
        predicted && delta<15->"Delay predicted"
        stale && !changed->if(out)"Departure overdue" else "Arrival overdue"
        delta>0->duration(delta*MINUTE)+" late"
        delta<0->duration(-delta*MINUTE)+" early"
        actual->if(out)"Departed" else "Arrived"
        phase==Phase.BOARDING && out->"Boarding"
        phase==Phase.EN_ROUTE && !out->"In the air"
        phase==Phase.UNCONFIRMED->"Awaiting update"
        else->"On time"
    }
    val accent=when{
        canceled || phase==Phase.DIVERTED || delta>=45->if(night)Color(0xffff6350) else red
        out && (phase==Phase.SCHEDULED || phase==Phase.BOARDING) && stop.boardingUrgent->amber
        waiting!=null->amber
        predicted->opPurple
        stale || phase==Phase.UNCONFIRMED->secondary
        delta>=15->amber
        else->if(night)opGreen else jade
    }
    val gate=listOf(stop.terminal.takeUnless{stop.gate.startsWith(it,true)}.orEmpty(),stop.gate)
        .filter{it.isNotBlank()}.joinToString(" · ")
    val name=if(canceled)accent else ink
    val clock24=prefs.clock24
    Column(Modifier.fillMaxWidth().clickable(onClick=click).padding(start=14.dp)){
        Row(Modifier.fillMaxWidth().padding(vertical=11.dp).padding(end=13.dp),
            horizontalArrangement=Arrangement.spacedBy(8.dp)){
            Column(Modifier.width(if(clock24)53.dp else 77.dp),verticalArrangement=Arrangement.spacedBy(3.dp)){
                Text(airport.clock(scheduled,clock24),color=if(changed)secondary else name,
                    textDecoration=if(changed || disrupted)TextDecoration.LineThrough else TextDecoration.None,
                    maxLines=1,fontSize=15.sp,fontWeight=FontWeight.Medium,letterSpacing=(-.44).sp)
                if(changed)FitLine(airport.clock(best,clock24),15,accent,Modifier.fillMaxWidth(),FontWeight.SemiBold,10)
            }
            Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)){
                Text(other.city.ifBlank{other.name},fontSize=16.sp,color=name,letterSpacing=(-.36).sp,
                    maxLines=1,overflow=TextOverflow.Ellipsis,fontWeight=FontWeight.Medium)
                Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(4.dp)){
                    if(canceled)Icon(Icons.Rounded.Cancel,null,Modifier.size(12.dp),tint=accent)
                    else Box(Modifier.size(9.dp).background(if(predicted)Brush.horizontalGradient(listOf(opRed,opPurple))
                        else Brush.horizontalGradient(listOf(accent,accent)),CircleShape))
                    FitLine(status,14,accent,Modifier.weight(1f),FontWeight.Medium,10)
                }
            }
            Column(horizontalAlignment=Alignment.End,verticalArrangement=Arrangement.spacedBy(3.dp)){
                Row(verticalAlignment=Alignment.CenterVertically){
                    if(tracked)Icon(Icons.Rounded.Person,"Tracked",Modifier.size(15.dp),tint=opPurple)
                    Text(f.code,fontSize=15.sp,maxLines=1,fontWeight=FontWeight.Medium,color=name)
                }
                if(!disrupted && gate.isNotBlank())Text(gate,color=secondary,fontSize=14.sp,maxLines=1,overflow=TextOverflow.Ellipsis,
                    modifier=Modifier.widthIn(max=85.dp))
                else if(!disrupted && (stop.predictedGate.isNotBlank() || stop.gateRange.isNotBlank()))Text("✦ "+stop.predictedGate.ifBlank{stop.gateRange},color=opPurple,fontSize=14.sp)
            }
        }
        if(codeshares && f.partnerOnly) {
            Text("Operated by "+f.operatingCode,Modifier.padding(bottom=8.dp),fontSize=12.sp,color=secondary)
        }
        HorizontalDivider(color=divider.copy(.60f))
    }
}
