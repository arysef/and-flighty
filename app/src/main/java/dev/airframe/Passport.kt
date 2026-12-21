package dev.airframe

import androidx.activity.compose.BackHandler
import androidx.compose.ui.focus.FocusRequester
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


private enum class LogOrder(val title:String) {
    DATE("Date"), FROM("From"), TO("To"), AIRLINE("Airline"), AIRCRAFT("Aircraft"),
    DISTANCE("Distance"), TIME("Time"), DELAY("Delay")
}

private fun orderedTrips(rows:List<Flight>,sort:LogOrder,reverse:Boolean):List<Flight> {
    val selector=when(sort) {
        LogOrder.DATE -> compareBy<Flight> { it.originalStart }
        LogOrder.FROM -> compareBy {it.from.code}
        LogOrder.TO -> compareBy {it.destination.code}
        LogOrder.AIRLINE -> compareBy { it.airlineName }
        LogOrder.AIRCRAFT -> compareBy { it.typeName }
        LogOrder.TIME -> compareBy { it.blockMinutes }
        LogOrder.DISTANCE -> compareBy { it.kilometers }
        LogOrder.DELAY -> compareBy { it.arrivalDelta ?: Int.MIN_VALUE }
    }
    return rows.sortedWith(if(reverse)selector.reversed() else selector)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable fun Passport(flights:List<Flight>) {
    val n=nav
    val time=now
    val edition=remember(flights,time){n.passports.lookup(flights,time)?:PassportEdition(flights,time)}
    val past=edition.all.rows
    val years=edition.years
    var year by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(years) { if(year !in years) year=0 }
    val book=remember(edition,year) { edition.year(year) }
    val sorted=rememberLazyListState()
    val scope=rememberCoroutineScope()
    var expanded by rememberSaveable {mutableStateOf(false)}
    var searching by rememberSaveable {mutableStateOf(false)}
    val matches=rememberLazyListState()
    var askForKeyboard by remember {mutableStateOf(false)}
    var options by rememberSaveable {mutableStateOf(false)}
    var query by rememberSaveable {mutableStateOf("")}
    var sort by rememberSaveable {mutableStateOf(LogOrder.DATE)}
    var reverse by rememberSaveable {mutableStateOf(true)}
    var customOrder by rememberSaveable(query){mutableStateOf(false)}
    val library=state.library
    val active=n.tab==Section.PASSPORT
    val pages=LocalPassportPages.current
    val app=LocalContext.current.applicationContext
    LaunchedEffect(active,pages,book){
        if(active) {
            delay(430)
            pages.prepare(app,n.repo.map,book)
        }
    }
    val opening = remember { Animatable(0f) }
    LaunchedEffect(active) {
        if(active)opening.animateTo(1f,tween(274,easing=LinearEasing))
    }
    val addedKey=if(active)n.justAdded else null
    LaunchedEffect(addedKey,past){
        if(addedKey!=null && n.page==Page.Home && n.tab==Section.PASSPORT) {
            val added=past.firstOrNull{it.key==addedKey}?:return@LaunchedEffect
            if(year!=0) year=added.travelDate.year
            searching=false
            query=""
            expanded=false
            sorted.scrollToItem(0)
            n.revealed(addedKey)
        }
    }
    if(searching)LaunchedEffect(book.rows){prepareFlightTerms(book.rows)}
    val unfiltered=remember(book,sort,reverse){
        val ordered=orderedTrips(book.rows,sort,reverse)
        if(ordered.isEmpty())emptyMap()
        else if(sort==LogOrder.DATE)ordered.groupBy{it.travelDate.year.toString()}
        else mapOf(sort.title to ordered)
    }
    val filter=remember(book,query,library,time/MINUTE){
        historyMatches(query,book.rows,time,library.cloud.metros) { library.transfers }
    }
    val rank=filter.rank?.takeUnless{customOrder}
    val groups=remember(filter,rank,sort,reverse,unfiltered,query){
        when {
            filter.rows.isEmpty()->emptyMap()
            rank!=null->mapOf(rank.title to filter.rows)
            query.isBlank()->unfiltered
            sort==LogOrder.DATE->orderedTrips(filter.rows,sort,reverse).groupBy{it.travelDate.year.toString()}
            else->mapOf(sort.title to orderedTrips(filter.rows,sort,reverse))
        }
    }
    val map=remember(book){Page.MapView(book.flights,passport=true)}
    val gap=8.dp
    val bar=WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val flat=!prefs.globeEnabled
    val latestYear=years.getOrNull(1)
    val currentYear=LocalDate.now().year
    val annual=if(year>0)year else latestYear
    val showYear=annual!=null && (year!=0 || annual>=currentYear-1)
    val setting=prefs
    LaunchedEffect(active,showYear,annual,edition,setting.kilometers,setting.sample,library.cloud.airportIds){
        if(active && showYear){
            delay(491)
            pages.prepareOpening(app,n.repo.map,edition.year(annual),past,library.cloud,
                setting.kilometers,setting.sample,time)
        }
    }
    val topCorners=RoundedCornerShape(topStart=29.dp,topEnd=29.dp)
    val slice=Modifier.fillMaxWidth().background(canvas)
    val card=Modifier.padding(horizontal=13.dp).padding(top=9.dp)
    fun changeQuery(value:String) {
        query=value.take(160)
        matches.requestScrollToItem(0)
    }
    val focus=LocalFocusManager.current
    val keyboard=LocalSoftwareKeyboardController.current
    fun doneTyping() {
        focus.clearFocus()
        keyboard?.hide()
    }
    fun finish(){
        doneTyping()
        askForKeyboard=false
        searching=false
    }

    @Composable fun orderControls(filter:Boolean){
        Column(slice.padding(horizontal=13.dp).padding(top=17.dp,bottom=9.dp)) {
            Row(verticalAlignment=Alignment.CenterVertically) {
                Text("Past Flights",Modifier.weight(1f),fontSize=23.sp,fontWeight=FontWeight.Bold,letterSpacing=(-.48).sp)
                Row(Modifier.background(paper,CircleShape).padding(2.dp)) {
                    listOf(Icons.Rounded.DragHandle,Icons.Rounded.ViewAgenda).forEachIndexed {i,icon ->
                        val chosen=(i==1)==expanded
                        IconButton({expanded=i==1},Modifier.size(35.dp)
                            .background(if(chosen)divider else Color.Transparent,CircleShape)
                            .semantics { selected=chosen }) {
                            Icon(icon,if(i==1)"Full flight cards" else "Compact list",
                                modifier=Modifier.size(18.dp),tint=if(chosen)ink else secondary)
                        }
                    }
                }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(top=10.dp),
                horizontalArrangement=Arrangement.spacedBy(6.dp),verticalAlignment=Alignment.CenterVertically) {
                if(!filter)RoundIcon(Icons.Rounded.Search,"Search saved flights",{
                    query=""
                    options=false
                    matches.requestScrollToItem(0)
                    askForKeyboard=true
                    searching=true
                },size=36,fill=divider,fg=ink)
                for(order in LogOrder.entries) {
                    val active=(!filter || rank==null) && order==sort
                    Row(Modifier.clip(CircleShape).background(if(active)divider else Color.Transparent).clickable {
                        reverse=if(active)!reverse else order>=LogOrder.DISTANCE || order==LogOrder.DATE
                        sort=order
                        if(filter){
                            customOrder=true
                            options=false
                            matches.requestScrollToItem(0)
                        }
                    }.semantics{selected=active}.padding(horizontal=10.dp,vertical=8.dp),
                        verticalAlignment=Alignment.CenterVertically) {
                        Text(order.title,color=if(active)ink else secondary,fontSize=16.sp,fontWeight=FontWeight.Medium)
                        if(active) Icon(if(reverse)Icons.Rounded.ArrowDownward else Icons.Rounded.ArrowUpward,
                            if(reverse)"Descending" else "Ascending",Modifier.size(18.dp),tint=secondary)
                    }
                }
            }
        }
    }
    fun LazyListScope.rows(groups:Map<String,List<Flight>>,rank:HistoryRank?){
        if(groups.isEmpty()) item("empty-history") {
            Box(slice.padding(15.dp)) {
                Blank(Icons.Rounded.Book,if(book.rows.isEmpty()) "No past flights" else "No matching flights",
                    if(book.rows.isEmpty())"Add a past trip or import your flight history." else "Try a city or a flight number.",
                    if(book.rows.isEmpty())"Add flight" else "Clear filter") {
                        if(book.rows.isEmpty())n.go(Page.Search) else changeQuery("")
                    }
            }
        }
        else for((title,rows) in groups){
            item("divider-$title") {
                Row(slice.padding(horizontal=14.dp,vertical=11.dp),verticalAlignment=Alignment.CenterVertically) {
                    Text(title,Modifier.weight(1f),fontWeight=FontWeight.SemiBold,fontSize=16.sp)
                    Label(if(rows.size==1)"1 FLIGHT" else "${rows.size} FLIGHTS")
                }
            }
            items(rows,key={"trip-"+it.key},contentType={"history"}) { f ->
                Box(slice.padding(horizontal=14.dp)) {
                    val metric=rank?.metric(f,prefs.kilometers).orEmpty()
                    if(expanded) Box(Modifier.padding(bottom=10.dp)){CompactFlight(f,metric){n.detail(f)}}
                    else PastFlight(f,if(rank!=null)metric else when(sort) {
                        LogOrder.AIRCRAFT -> f.typeName
                        LogOrder.TIME -> if(f.dateOnly)"—" else duration(f.blockMinutes*MINUTE)
                        LogOrder.DISTANCE -> distanceText(f.kilometers,prefs.kilometers)
                        LogOrder.DELAY -> f.arrivalDelta?.let { if(it>0) "+${it}m" else "${it}m" } ?: "—"
                        else -> ""
                    })
                }
            }
        }
        item("passport-end") { Spacer(slice.navigationBarsPadding().height(145.dp)) }
    }
    // A premeasured page is still present in Compose's semantics tree.
    // Keep its controls and custom actions out until this tab is selected.
    val access=if(active)Modifier else Modifier.clearAndSetSemantics { hideFromAccessibility() }
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black).then(access)) {
        val top=homeMapHeight(maxWidth,maxHeight,bar)
        val sheet=rememberMapSheet(sorted,top,bar,maxHeight,home=true,active=active)
        val full=LocalHomeMap.current?.takeIf{active}
        val dialog=remember{MutableTransitionState(searching)}
        dialog.targetState=searching
        val covered=searching || dialog.currentState || !dialog.isIdle
        Box(if(covered)Modifier.clearAndSetSemantics{hideFromAccessibility()} else Modifier){
            if(active) RouteMap(n.repo.map,book.flights,time,Modifier.fillMaxSize().previewUnderMap(full),passport=true,night=night,
                topSpace=bar.value+31f,bottomSpace=25f,
                viewport=(top.value+if(flat)38f else 21f)/this@BoxWithConstraints.maxHeight.value,
                previewGestures=true,onExpand={n.go(map)},uncovered={sheet.extra},section=Section.PASSPORT,
                network=book.network)
            FullTabMap(full,sheet,bar)
            Box(Modifier.fillMaxWidth().dismissForMap(full,true).mapPreview(top,sheet).mapSemantics("Passport map"){n.go(map)}.safeMapSides().padding(top=bar,start=gap,end=gap)) {
                if(prefs.sample) Text("Sample trips",Modifier.padding(top=10.dp,start=7.dp)
                    .background(Color.Black.copy(.59f),CircleShape).padding(horizontal=11.dp,vertical=8.dp),
                    color=Color.White,fontWeight=FontWeight.Medium,fontSize=12.sp)
                RoundIcon(if(flat)Icons.Rounded.Public else Icons.Rounded.Map,
                    if(android.os.Build.VERSION.SDK_INT<33)"View full map" else if(flat)"Show globe" else "Flat map",{
                        if(android.os.Build.VERSION.SDK_INT>=33)
                            n.prefs{it.toggleProjection()}
                        else n.go(map)
                    },Modifier.align(Alignment.TopEnd).padding(top=9.dp,end=7.dp),42,Color(0xdc303038),Color.White)
            }
            LazyColumn(Modifier.fillMaxSize().dismissForMap(full,panel=sheet).padding(top=bar,start=gap,end=gap)
                .imePadding().flightSheet(sheet,canvas).testTag("passport-list"),state=sorted,overscrollEffect=null) {
                stickyHeader(key="passport-head") {
                    Column(Modifier.fillMaxWidth().mapHandle(sheet).background(canvas,topCorners).padding(top=12.dp)) {
                        Row(Modifier.fillMaxWidth().padding(horizontal=15.dp),verticalAlignment=Alignment.CenterVertically) {
                            Text("Passport",Modifier.weight(1f),
                                fontSize=30.sp,fontWeight=FontWeight.Bold,letterSpacing=(-.8).sp)
                            ReportShareIcon(book,ReportType.PASSPORT,ink,background=divider)
                            Spacer(Modifier.width(10.dp))
                            ProfileButton()
                        }
                        ReportYears(years,year,large=true) { selected ->
                            if(year!=selected) {
                                year=selected
                                query=""
                                if(sorted.canScrollBackward) scope.launch {sorted.scrollToItem(0)}
                            }
                        }
                    }
                }
                if(showYear) item("review") {
                    val route=remember(past,annual){past.firstOrNull{it.travelDate.year==annual && !it.cancelled}}
                    Box(slice) { ReviewPreview(annual!!,route,card){opening.value} }
                }
                item("stats") {Box(slice){PassportSummaryCard(book,card.testTag("flight-stats-card"))}}
                if(book.rows.isNotEmpty()) {
                    item("delays") {Box(slice){DelaySummaryCard(book,card)}}
                    if(book.favorite!=null) item("planes") {Box(slice){ AircraftSummaryCard(book,card) }}
                }
                book.longest?.let { f ->
                    item("longest") {
                        Row(slice.clickable { n.detail(f) }.padding(start=15.dp,end=13.dp,top=18.dp,bottom=8.dp),
                            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(11.dp)) {
                            CarrierBadge(f.carrier,24)
                            Column(Modifier.weight(1f)) {
                                Text("Longest flight",fontSize=16.sp,fontWeight=FontWeight.SemiBold)
                                Label(f.routeName+"  ·  "+distanceText(f.kilometers,prefs.kilometers))
                            }
                            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight,null,tint=secondary)
                        }
                    }
                }
                item("history-sort") { orderControls(false) }
                rows(unfiltered,null)
            }
            if(sheet.raised) Box(Modifier.fillMaxWidth().height(bar).background(if(night)canvas else Color.Black))
        }
        val foreground=active && LocalPanelVisible.current
        BackHandler(searching && foreground){
            if(options){options=false;matches.requestScrollToItem(0)}else finish()
        }
        if(foreground && searching)LaunchedEffect(n){
            n.backToMap.collect{finish()}
        }
        AnimatedVisibility(visibleState=dialog,
            enter=slideInVertically(tween(285,easing=CubicBezierEasing(.22f,.82f,.23f,1f))){it},
            exit=slideOutVertically(tween(235,easing=FastOutSlowInEasing)){it}) {
            val history=LocalHistorySheet.current
            if(active && history!=null)DisposableEffect(history){
                history.value=true
                onDispose{history.value=false}
            }
            PullToDismiss("history-sheet",close=::finish){
                val input=remember{FocusRequester()}
                LaunchedEffect(foreground,askForKeyboard) {
                    if(foreground && askForKeyboard){
                        input.requestFocus()
                        keyboard?.show()
                        askForKeyboard=false
                    }
                }
                Column(Modifier.fillMaxSize().safeMapSides().imePadding()){
                    Column(Modifier.fillMaxWidth().pullTitle().testTag("history-handle")){
                        Box(Modifier.padding(top=7.dp).size(37.dp,4.dp).align(Alignment.CenterHorizontally)
                            .background(secondary.copy(alpha=.5f),CircleShape))
                        Row(Modifier.fillMaxWidth().padding(horizontal=12.dp,vertical=10.dp),
                            verticalAlignment=Alignment.CenterVertically,
                            horizontalArrangement=Arrangement.spacedBy(9.dp)) {
                            RoundIcon(Icons.AutoMirrored.Rounded.ArrowBack,"Close flight search",::finish,size=39)
                            Box(Modifier.weight(1f)){
                                FlightQuery(query,if(year==0)"Search past flights" else "Search $year flights",
                                    input,::doneTyping,tag="history-query") {
                                    if(options)options=false
                                    changeQuery(it)
                                }
                            }
                            RoundIcon(Icons.Rounded.Tune,"Flight search filters",{
                                doneTyping()
                                options=!options
                                matches.requestScrollToItem(0)
                            },Modifier.semantics{selected=options},size=39,
                                fill=if(options)tint else paper,fg=if(options)Color.White else ink)
                        }
                    }
                    LazyColumn(Modifier.fillMaxSize().testTag("history-results"),state=matches) {
                        if(options) {
                            item("search-years"){ReportYears(years,year,large=true){selected->
                                if(year!=selected){
                                    year=selected
                                    matches.requestScrollToItem(0)
                                }
                            }}
                            item("search-sort"){orderControls(true)}
                        }
                        rows(groups,rank)
                    }
                }
            }
        }
    }
}

@Composable internal fun PastFlight(f:Flight,metric:String="") {
    val n=nav
    val time=now
    val date=remember {DateTimeFormatter.ofPattern("MMM d,\nuuuu",Locale.US)}
    Column(Modifier.fillMaxWidth().clickable {n.detail(f)}) {
        Rule(0)
        Row(Modifier.padding(vertical=12.dp),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
            CarrierBadge(f.carrier,25)
            Column(Modifier.weight(1f)) {
                Text(f.code+"  "+f.from.code+" → "+f.destination.code,
                    fontSize=14.sp,color=secondary,fontWeight=FontWeight.Medium,maxLines=1,overflow=TextOverflow.Ellipsis)
                Text("${f.from.city} to ${f.destination.city}",Modifier.padding(top=4.dp),
                    fontSize=17.sp,fontWeight=FontWeight.SemiBold,letterSpacing=(-.3).sp,
                    maxLines=2,overflow=TextOverflow.Ellipsis)
                if(f.cancelled || f.phase(time)==Phase.CANCELLED) Label("Canceled",color=red)
                else if(f.divertedTo!=null) Label("Diverted",color=amber)
            }
            Text(metric.ifBlank{f.travelDate.format(date)},Modifier.widthIn(max=100.dp),
                color=secondary,fontSize=14.sp,textAlign=TextAlign.End,lineHeight=18.sp,maxLines=2,
                overflow=TextOverflow.Ellipsis)
        }
    }
}

@Composable
fun ArchiveScreen() {
    val n = nav
    val archive = state.library.visible.filter { it.archived && !it.random }.sortedByDescending { it.start }
    Column(Modifier.fillMaxSize().navigationBarsPadding()) {
        PageBar("Archived flights")
        LazyColumn(
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (archive.isEmpty())
                item {
                    Blank(
                        Icons.Rounded.Archive,
                        "No archived flights",
                        "Archived account flights leave the active map. Past trips still count toward Passport.",
                    )
                }
            items(archive, key = { it.key }) { f -> CompactFlight(f) { n.detail(f) } }
        }
    }
}
