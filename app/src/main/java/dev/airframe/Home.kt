package dev.airframe

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.ui.layout.layout
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.*
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.*

@Composable
fun Home(section: Section) {
    val n = nav
    val latest=state.library
    // A move changes the projected library before the outgoing tab is finished.
    // Hold its last frame so a transient empty state can't erase the route.
    var presented by remember(section,latest.cloud.accountId,prefs.sample) {mutableStateOf(latest)}
    // Do not re-sort or replace rows in the covered list while a streaming
    // change is updating the flight above it. Use current data on return.
    val hold=n.page is Page.Detail || n.movingFrom==section || (section!=Section.PASSPORT && n.tab!=section)
    val lib=if(hold)presented else latest
    if(!hold) SideEffect {presented=latest}
    val current = now
    val all = remember(lib) { lib.visible.filterNot { it.archived } }
    Box(Modifier.fillMaxSize()) {
        if (section == Section.PASSPORT) Passport(lib.visible)
        else {
            val own = section == Section.TRIPS
            val people=remember(lib){lib.travelFriends()}
            val include=prefs.showMeInFriends
            val everywhere=prefs.showMeEverywhere
            val todayFriends=remember(own,lib,include,everywhere,current/MINUTE) {
                if(own)emptyList() else lib.friendsFlights("",include,everywhere).filter {
                    it.phase(current).flying || it.from.date(current)==it.travelDate ||
                        (it.start<=current && it.to.date(it.end)==it.to.date(current))
                }
            }
            val initial=if(todayFriends.any{it.phase(current).flying})"today" else ""
            var person by rememberSaveable(lib.cloud.accountId) { mutableStateOf(initial) }
            val active=person.takeIf{!own && (it=="today" && todayFriends.isNotEmpty() ||
                it=="following" || it=="mine" && include || people.any{p->p.id==it && p.accessible})}.orEmpty()
            val shown=remember(own,lib,active,include,everywhere,todayFriends) {
                when {
                    own->all.filter{it.mine}
                    active=="today"->todayFriends
                    else->lib.friendsFlights(active,include,everywhere)
                }
            }
            // A map visit changes the navigation stack, not the order of
            // the trips. Re-evaluate on both live updates and the clock tick
            // so an expired arrival still leaves the list at the right time.
            val (sorted,recent)=remember(shown,current) {
                val (past,upcoming)=shown.partition{!it.onTripList(current)}
                upcoming.sortedBy{it.start} to past.sortedByDescending{it.start}
            }
            val routes=remember(own,sorted,recent,active) {
                when {
                    own && sorted.isEmpty()->emptyList()
                    sorted.isEmpty()->recent.take(2)
                    own->sorted.take(4)
                    else->friendsMapRoutes(sorted,active)
                }
            }
            val reference=if(own || routes.isNotEmpty())null else all.firstOrNull{it.mine && it.onTripList(current)}
            if (own) PrepareTripMap(routes.firstOrNull())
            val map = Page.MapView(routes,friendsOwner=if(own)null else lib.cloud.accountId)
            val travellers=if(own)null else rememberTravellerDots(routes,current)
            val rendered=rememberHomeRoutes(routes,reference,current)
            val currentMap=rememberUpdatedState(map)
            val expand=remember(n){{n.go(currentMap.value)}}
            val position=rememberPosition(routes.firstOrNull(),n.page==Page.Home && n.tab==section)
            val plotted=remember(position){position}
            val scroll = rememberLazyListState()
            val addedKey=n.justAdded
            LaunchedEffect(addedKey,all) {
                if(addedKey!=null && n.page==Page.Home && n.tab==section &&
                    all.any{it.key==addedKey && it.mine==own}) {
                    person=if(!own && all.any{it.key==addedKey && !it.onTripList(current)})"following" else ""
                    scroll.scrollToItem(0)
                    n.revealed(addedKey)
                }
            }
            val statusBar = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val top = homeMapHeight(maxWidth, maxHeight, statusBar)
                val globeMode = prefs.globeEnabled
                val sheet = rememberMapSheet(scroll,top,statusBar,maxHeight,home=true)
                val panelHeight=maxHeight-statusBar
                if(!own) {
                    val target=n.traveller
                    LaunchedEffect(target,sheet) {
                        if(target!=null && n.page==Page.Home && n.tab==section) {
                            val currentUi=n.repo.ui.value
                            val hit=currentUi.library.resolveTraveller(target,currentUi.settings.showMeInFriends,System.currentTimeMillis())
                            if(hit!=null) {
                                person=hit.filter
                                sheet.settle(false)
                                scroll.scrollToItem(0)
                            }
                            n.travellerShown(target)
                        }
                    }
                }
                val full=LocalHomeMap.current
                val gutter=if (globeMode) 8.dp else 0.dp
                RouteMap(n.repo.map, rendered.rows, rendered.time, Modifier.fillMaxSize().previewUnderMap(full),
                    night = night, topSpace = statusBar.value + 38, bottomSpace = 38f,
                    viewport = (top.value + if (globeMode) 25f else 42f) / maxHeight.value,
                    previewGestures = true, onExpand = expand, uncovered = {sheet.extra},
                    homeStyle=true,reference=rendered.reference,section=section,position=plotted,travellers=travellers,portraitRoom={sheet.stopExtension})
                FullTabMap(full,sheet,statusBar)
                Box(Modifier.fillMaxWidth().dismissForMap(full,true).mapPreview(top,sheet).mapSemantics("Flight map"){ n.go(map) }.safeMapSides().padding(horizontal=gutter)) {
                    TopControls()
                    PositionMark(position,Modifier.align(Alignment.BottomStart).padding(start=11.dp,bottom=13.dp))
                    if(!state.online) OfflineBadge(Modifier.align(Alignment.TopCenter).statusBarsPadding()
                        .padding(top=if(prefs.radarProduct==-1)10.dp else 67.dp))
                    else if(prefs.radarProduct==-1)PositionNumbers(position,Modifier.align(Alignment.TopCenter)
                        .statusBarsPadding().padding(top=11.dp,start=53.dp,end=53.dp))
                }
                LazyColumn(Modifier.fillMaxSize().dismissForMap(full,panel=sheet).padding(top = statusBar,start = gutter,end = gutter)
                    .flightSheet(sheet,canvas).testTag("trips-list"), state = scroll, overscrollEffect = null) {
                    stickyHeader(key="title") {
                        Column(
                            Modifier.fillMaxWidth().mapHandle(sheet)
                                .background(
                                    canvas,
                                    RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp),
                                )
                        ) {
                            Box(
                                Modifier.align(Alignment.CenterHorizontally)
                                    .padding(top = 8.dp)
                                    .size(38.dp, 4.dp)
                                    .background(divider.copy(.42f), CircleShape)
                            )
                            Row(
                                Modifier.fillMaxWidth()
                                    .padding(horizontal = 20.dp)
                                    .padding(top = 4.dp, bottom = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    if(own || !include)section.title else "All Flights",
                                    Modifier.weight(1f),
                                    fontSize = 30.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    letterSpacing = (-1.1).sp,
                                )
                                if(!own) {
                                    FriendsCustomize()
                                    Spacer(Modifier.width(9.dp))
                                }
                                ShareTrips(sorted,own)
                                Spacer(Modifier.width(9.dp))
                                ProfileButton()
                            }
                            StatusBanner(mapBadge=true)
                            if(!own) FriendStrip(people,active,todayFriends.isNotEmpty(),lib){person=it}
                        }
                    }
                    if(sorted.isEmpty())item("empty"){
                        Box(Modifier.animateItem(fadeInSpec=tween(145,delayMillis=110),placementSpec=null,fadeOutSpec=null)) {
                            if(own)EmptyTripPrompt(panelHeight,sheet){n.go(Page.Search)}
                            else EmptyFriends(active,people)
                        }
                    }
                    itemsIndexed(sorted, key = { _, f -> "up-" + f.key }) { i, f ->
                        Column(
                            Modifier.animateItem(fadeInSpec=tween(175),
                                placementSpec=spring(dampingRatio=.92f,stiffness=505f),fadeOutSpec=tween(106))
                                .fillMaxWidth().background(canvas).padding(horizontal = 15.dp)
                        ) {
                            val transfer=lib.transfers.leadingTo(sorted.getOrNull(i - 1), f,current)
                            if (transfer!=null) Box(Modifier.padding(bottom=9.dp)){ConnectionLink(transfer)}
                            else if(i==1 && sorted.first().phase(current).flying)SectionTitle("Upcoming")
                            TripRow(f, i == 0, !own)
                            Spacer(Modifier.height(12.dp))
                        }
                    }
                    if(!own && sorted.isNotEmpty() && people.any{it.accessible} && active!="mine" && active!="following") {
                        item("friend-passports") {
                            val member=people.firstOrNull{it.id==active}
                            Line(Icons.Rounded.Book,member?.let{it.first+"’s Passport"}?:"Friends’ Passports",color=secondary) {
                                n.go(Page.FriendPassports(member?.id.orEmpty()))
                            }
                        }
                    }
                    if (recent.isNotEmpty() && (own && sorted.isEmpty() || !own && active.isNotEmpty())) {
                        item("past") {
                            Box(
                                Modifier.background(canvas)
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 6.dp)
                            ) {
                                if (own)
                                    SectionTitle("Past flights", "View all") {
                                        n.home(Section.PASSPORT)
                                    }
                                else SectionTitle("Past flights")
                            }
                        }
                        items(recent.take(3), key = { "old-" + it.key }) { f ->
                            Box(
                                Modifier.background(canvas)
                                    .fillMaxWidth()
                                    .padding(horizontal = 15.dp)
                                    .padding(bottom = 10.dp)
                            ) {
                                CompactFlight(f) { n.detail(f) }
                            }
                        }
                    }
                    item("foot") {
                        Column(
                            Modifier.fillMaxWidth()
                                .background(canvas)
                                .padding(16.dp)
                                .navigationBarsPadding()
                        ) {
                            if (state.connected && lib.cloud.refreshedAt > 0 && (!state.online || current-lib.cloud.refreshedAt>15*MINUTE)) {
                                Label(
                                    "Last synced " +
                                        java.time.Instant.ofEpochMilli(lib.cloud.refreshedAt)
                                            .atZone(ZoneId.systemDefault())
                                            .format(
                                                DateTimeFormatter.ofPattern(
                                                    "MMM d, h:mm a",
                                                    Locale.US,
                                                )
                                            ),
                                    Modifier.align(Alignment.CenterHorizontally),
                                )
                            } else if (prefs.sample) {
                                TextButton(
                                    { n.go(Page.Settings) },
                                    Modifier.align(Alignment.CenterHorizontally),
                                ) {
                                    Text("Use my own flights")
                                }
                            }
                            Spacer(Modifier.height(98.dp))
                        }
                    }
                }
                if (sheet.raised)
                    Box(
                        Modifier.fillMaxWidth()
                            .height(statusBar)
                            .background(if(night) canvas else Color.Black)
                    )
            }
        }
    }
}

@Composable
private fun EmptyTripPrompt(height:Dp,sheet:MapSheet,search:()->Unit) {
    val navBar=WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val fg=secondary
    val bg=canvas
    val icon=remember(fg,bg) { mapOf("glass" to InlineTextContent(
        Placeholder(1.01.em,1.01.em,PlaceholderVerticalAlign.TextCenter)
    ) {
        Box(Modifier.fillMaxSize().background(fg,CircleShape),contentAlignment=Alignment.Center) {
            Icon(Icons.Rounded.Search,null,Modifier.fillMaxSize(.82f),tint=bg)
        }
    }) }
    val prompt=remember { buildAnnotatedString {
        append("Tap ")
        appendInlineContent("glass","search icon")
        append(" Search to add your next\u00a0flight")
    } }
    // Leave the past flights immediately below the resting panel. Use
    // placement for the card travel so the prompt clears the floating tabs
    // even when the sheet is at its lowest stop.
    Box(Modifier.fillMaxWidth().layout { child,bounds->
        val message=child.measure(bounds)
        val bottom=(navBar+72.dp).roundToPx()
        val space=(height-61.dp).roundToPx()-maxOf(sheet.header,sheet.distance)
        val h=maxOf(space,message.height+bottom)
        layout(message.width,h){message.placeRelative(0,(h-bottom-message.height)/2)}
    },contentAlignment=Alignment.Center) {
        Column(Modifier.padding(horizontal=12.dp).clip(RoundedCornerShape(18.dp))
            .clickable(onClickLabel="Add flight",role=Role.Button,onClick=search)
            .padding(horizontal=7.dp,vertical=9.dp),
            horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(5.dp)) {
            Text("Let’s Fly Somewhere",fontSize=20.sp,lineHeight=24.sp,fontWeight=FontWeight.Medium,
                letterSpacing=(-.28).sp,color=fg,textAlign=TextAlign.Center)
            Text(prompt,inlineContent=icon,fontSize=18.sp,lineHeight=23.sp,letterSpacing=(-.24).sp,
                color=fg,textAlign=TextAlign.Center)
        }
    }
}

/** On a short landscape screen a stack of three 42 dp actions sits
 * under the flight list. Keep the controls together along the top. */
@Composable internal fun MapButtons(modifier:Modifier,gap:Int=0,content:@Composable ()->Unit) {
    if(horizontalMapTools())Row(modifier,verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(gap.dp)){content()}
    else Column(modifier,horizontalAlignment=Alignment.CenterHorizontally,
        verticalArrangement=Arrangement.spacedBy(gap.dp)){content()}
}

@Composable
internal fun BoxScope.TopControls(airports:Boolean=true) {
    val n = nav
    val style = prefs.mapStyle
    var layers by remember { mutableStateOf(false) }
    if(prefs.sample || !state.connected)
        Text(if (prefs.sample) "Sample trips" else "On device",
            Modifier.statusBarsPadding().padding(horizontal=8.dp,vertical=12.dp)
                .background(Color.Black.copy(.57f),CircleShape)
                .clickable { n.go(Page.Settings) }.padding(horizontal=12.dp,vertical=9.dp),
            color=Color.White,fontSize=12.sp,lineHeight=14.sp,fontWeight=FontWeight.SemiBold)
    RadarLegend()
    val fill=Color(0xe539393f)
    MapButtons(Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(top=7.dp,end=5.dp),gap=7) {
        var weather by remember { mutableStateOf(false) }
        MapButtons(Modifier.background(fill,CircleShape)) {
            Box(Modifier.size(42.dp).clip(CircleShape).combinedClickable(
                onLongClickLabel="Map layers",onLongClick={layers=true},
                onClick={
                    if (android.os.Build.VERSION.SDK_INT<33) layers=true else
                        n.prefs { it.toggleProjection() }
                }),contentAlignment=Alignment.Center) {
                Icon(if(style=="Flat") Icons.Rounded.Public else Icons.Rounded.Map,
                    if(android.os.Build.VERSION.SDK_INT<33)"Map options" else if(style=="Flat") "Show globe" else "Flat map",Modifier.size(20.dp),tint=Color.White)
            }
            if(state.connected) IconButton({weather=true},Modifier.size(42.dp)) {
                Icon(Icons.Rounded.Cloud,"Weather layers",Modifier.size(21.dp),
                    tint=if(prefs.radarProduct>=0)Color(0xff59bbff) else Color.White)
            } else IconButton({layers=true},Modifier.size(42.dp)){
                Icon(Icons.Rounded.Layers,"Map layers",Modifier.size(21.dp),tint=Color.White)
            }
        }
        if(airports) RoundIcon(airportTower,"Airports",{n.go(Page.Airports)},size=42,fill=fill,fg=Color.White)
        if(weather) WeatherOptions {weather=false}
    }
    if(layers) MapOptions {layers=false}
}

@Composable
fun ProfileButton() = PersonalMenu()

@Composable
fun StatusBanner(mapBadge:Boolean=false) {
    val n = nav
    val problem =
        when {
            state.library.airportEdits.any{it.problem!=null}->"Check airport favorites · View details"
            state.library.pendingChanges.any { it.problem != null } -> "Flight changes need a check · View details"
            !state.online -> if(mapBadge)null else "Offline · Showing saved flights"
            state.issue != null -> state.issue
            state.connected && state.library.cloud.skipped > 0 ->
                "Some account records are unavailable"
            else -> null
        }
    if (problem != null) {
        Row(
            Modifier.fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 10.dp)
                .background(amber.copy(alpha = .10f), RoundedCornerShape(14.dp))
                .clickable { n.go(Page.Settings) }
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            Icon(Icons.Rounded.CloudOff, null, tint = amber, modifier = Modifier.size(18.dp))
            Text(
                problem,
                Modifier.weight(1f),
                color = amber,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

@Composable
fun Pill(text: String, active: Boolean, click: () -> Unit) {
    Box(
        Modifier.clip(CircleShape)
            .background(if (active) tint else paper, CircleShape)
            .clickable(onClick = click)
            .padding(horizontal = 17.dp, vertical = 11.dp)
    ) {
        Text(
            text,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (active) MaterialTheme.colorScheme.onPrimary else ink,
        )
    }
}

@Composable
fun CarrierBadge(carrier: String, size: Int = 30) {
    val artwork = tailResource(carrier)
    if (artwork != null) {
        Image(androidx.compose.ui.res.painterResource(artwork), null, Modifier.size(size.dp))
        return
    }
    val colors =
        when (carrier) {
            "AA" -> listOf(Color(0xff2695d7), Color(0xff005288))
            "AC",
            "AF" -> listOf(Color(0xfffb4b54), Color(0xffc3122f))
            "UA",
            "BA" -> listOf(Color(0xff2462df), Color(0xff062d89))
            "AS",
            "DL" -> listOf(Color(0xff1c4782), Color(0xff122143))
            "KE" -> listOf(Color(0xff53b7e9), Color(0xff1d69d9))
            else -> listOf(Color(0xff558deb), Color(0xff304ac6))
        }
    Box(
        Modifier.size(size.dp)
            .clip(RoundedCornerShape((size * .30f).dp))
            .background(Brush.linearGradient(colors)),
        contentAlignment = Alignment.Center,
    ) {
        if (carrier == "AA" || carrier == "BA")
            Box(
                Modifier.align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(3.dp)
                    .background(Color(0xffef3b49))
            )
        if (carrier.isNotBlank())
            Text(
                carrier.take(2),
                color = Color.White,
                fontWeight = FontWeight.ExtraBold,
                // This is the small logo, the full code immediately next to it still scales.
                fontSize = with(LocalDensity.current){(size * .45f).dp.toSp()},
                lineHeight = with(LocalDensity.current){(size * .53f).dp.toSp()},
                maxLines = 1,
                letterSpacing = 0.sp,
            )
        else Icon(Icons.Rounded.Flight, null, Modifier.size(17.dp), tint = Color.White)
    }
}

@Composable
fun FlightCard(f: Flight, large: Boolean = false, action: (() -> Unit)? = null) {
    val n = nav
    val today = f.from.date(now)
    val view = f.guidance(now)
    val phase = view.phase
    val status = f.status(now)
    val color = f.color()
    SheetCard(click = action ?: { n.detail(f) }) {
        Column(Modifier.padding(horizontal = 17.dp, vertical = 15.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                CarrierBadge(f.carrier)
                Column(Modifier.weight(1f)) {
                    Text(
                        f.code,
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp,
                        letterSpacing = (-.3).sp,
                        maxLines = 1,
                    )
                    Label(
                        (if (f.owner.isNotBlank()) f.owner + " · " else "") +
                            relativeDate(f.travelDate, today)
                    )
                }
                Chip(
                    status,
                    color,
                    icon = if (phase == Phase.EN_ROUTE) Icons.Rounded.FlightTakeoff else null,
                )
            }
            Spacer(Modifier.height(if (large) 15.dp else 10.dp))
            Row(verticalAlignment = Alignment.Top) {
                Column(Modifier.weight(1f)) {
                    Code(f.from.code, large)
                    City(f.from.city)
                }
                Column(
                    Modifier.weight(if (large) 1.13f else 0.95f),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    FlightLine(f.progress(now), phase.flying)
                    Label(if(view.disrupted)view.phase.label else duration(f.end - f.start), Modifier.padding(top = 4.dp))
                }
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.End) {
                    Code(view.code, large)
                    City(view.city)
                }
            }
            if (large) {
                Spacer(Modifier.height(15.dp))
                Rule(0)
                Spacer(Modifier.height(12.dp))
            } else Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                StopTime(view.departure, view.start, false, large, Modifier.weight(1f))
                if(view.disrupted)
                    Text(view.clock(prefs.clock24),color=red,fontWeight=FontWeight.Bold)
                else StopTime(f.arr, f.end, true, large, Modifier.weight(1f), f.signedDays)
            }
            if (
                large && !view.disrupted &&
                    (f.dep.gate.isNotBlank() ||
                        f.arr.gate.isNotBlank() ||
                        f.ticket.seat.isNotBlank() ||
                        f.belt.isNotBlank())
            ) {
                Spacer(Modifier.height(12.dp))
                Row(
                    Modifier.fillMaxWidth()
                        .background(canvas, RoundedCornerShape(12.dp))
                        .padding(vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SmallFact("Gate", f.dep.gate)
                    if (f.ticket.seat.isNotBlank()) {
                        VRule()
                        SmallFact("Seat", f.ticket.seat)
                    }
                    VRule()
                    SmallFact(
                        if (f.belt.isNotBlank()) "Belt" else "Arrival gate",
                        f.belt.ifBlank { f.arr.gate },
                    )
                }
            }
        }
    }
}

@Composable
private fun Code(value: String, large: Boolean) =
    Text(
        value,
        fontWeight = FontWeight.Bold,
        fontSize = if (large) 34.sp else 26.sp,
        lineHeight = if (large) 38.sp else 31.sp,
        letterSpacing = (-1.2).sp,
        maxLines = 1,
    )

@Composable
private fun City(city: String) =
    Text(
        city,
        fontSize = 13.sp,
        color = secondary,
        lineHeight = 18.sp,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )

@Composable private fun VRule() = Box(Modifier.width(1.dp).height(22.dp).background(divider))

@Composable
private fun RowScope.SmallFact(name: String, value: String) {
    Column(
        Modifier.weight(1f).padding(horizontal = 3.dp).semantics(mergeDescendants = true) {},
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            name,
            color = secondary,
            fontWeight = FontWeight.Medium,
            fontSize = 12.sp,
            lineHeight = 16.sp,
            textAlign = TextAlign.Center,
        )
        Text(
            value.ifBlank { "—" },
            fontWeight = FontWeight.Bold,
            fontSize = 15.sp,
            lineHeight = 20.sp,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun StopTime(
    stop: Stop,
    t: Long,
    right: Boolean,
    large: Boolean,
    modifier: Modifier,
    days: Int = 0,
) {
    val original = stop.gateTime.scheduled
    val delta = diffMinutes(original, t) ?: 0
    Column(modifier, horizontalAlignment = if (right) Alignment.End else Alignment.Start) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (right && days != 0)
                Text(
                    (if (days > 0) "+" else "") + days + " ",
                    fontWeight = FontWeight.SemiBold,
                    color = tint,
                    fontSize = 12.sp,
                )
            Text(
                stop.airport.clock(t, prefs.clock24),
                fontSize = if (large) 19.sp else 16.sp,
                fontWeight = FontWeight.Bold,
                color =
                    when {
                        delta >= 15 -> amber
                        delta < 0 -> jade
                        else -> ink
                    },
                letterSpacing = (-.45).sp,
            )
        }
        if (delta != 0 && original != null)
            Text(
                stop.airport.clock(original, prefs.clock24),
                color = secondary,
                fontSize = 12.sp,
                textDecoration = TextDecoration.LineThrough,
            )
    }
}

@Composable
fun FlightLine(progress: Float, active: Boolean) {
    val fill = if (active) tint else secondary
    val base = divider
    val bg = paper
    BoxWithConstraints(Modifier.fillMaxWidth().height(25.dp)) {
        Canvas(Modifier.fillMaxSize()) {
            val end = size.width
            val y = size.height / 2
            drawLine(base, Offset(0f, y), Offset(end, y), 2.dp.toPx())
            if (active) drawLine(fill, Offset(0f, y), Offset(end * progress, y), 2.dp.toPx())
            drawCircle(if (active) fill else base, 3.dp.toPx(), Offset(0f, y))
            drawCircle(base, 3.dp.toPx(), Offset(end, y))
        }
        val pos = if (active) progress.coerceIn(0.12f, .88f) else .5f
        Icon(
            Icons.Rounded.Flight,
            null,
            Modifier.offset(x = maxWidth * pos - 12.dp)
                .size(24.dp)
                .background(bg, CircleShape)
                .rotate(90f),
            tint = fill,
        )
    }
}

@Composable
fun CompactFlight(f: Flight, metric:String="", click: () -> Unit) {
    SheetCard(click = click) {
        Row(
            Modifier.padding(horizontal = 14.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(11.dp),
        ) {
            CarrierBadge(f.carrier, 34)
            Column(Modifier.weight(1f)) {
                Text(
                    "${f.from.code} → ${f.to.code}",
                    fontWeight = FontWeight.Bold,
                    fontSize = 17.sp,
                )
                Label(f.code + " · " + f.from.format(f.originalStart, "MMM d, yyyy"))
            }
            Text(
                metric.ifBlank {if(f.dateOnly)f.from.format(f.originalStart,"yyyy") else f.from.clock(f.start, prefs.clock24)},
                modifier=Modifier.widthIn(max=99.dp),textAlign=TextAlign.End,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
            )
            Icon(
                Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                null,
                tint = secondary,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

/** Apply every drag delta in the placement pass. A new gesture can interrupt
 * the settle spring without jumping to the previous target. Distance in dp. */
@Stable private class FlightSwipe(private val scope:CoroutineScope,actions:Int) {
    private val width=actions*72f+2f
    private var springJob:Job?=null
    var amount by mutableFloatStateOf(0f)
        private set
    val open by derivedStateOf { amount<-.1f }
    fun drag(delta:Float) {
        springJob?.cancel()
        amount=(amount+delta).coerceIn(-width-12f,0f)
    }
    fun close()=settle(0f,0f)
    fun release(v:Float) {
        settle(if(v < -360 || v<360 && amount < -32f)-width else 0f,v)
    }
    private fun settle(stop:Float,speed:Float) {
        springJob?.cancel()
        springJob=scope.launch{
            animate(amount,stop,speed.coerceIn(-900f,900f),
                spring(.85f,560f,visibilityThreshold=.05f)) {x,_->amount=x.coerceIn(-width-12f,0f)}
            amount=stop
        }
    }
}
/** On a low frame rate device one event may cross both touch slop thresholds.
 * Yield to the scrolling parent unless the initial movement is chiefly horizontal. */
private fun Modifier.swipeActions(swipe:FlightSwipe) = pointerInput(swipe) {
    val dp=density
    val slop=viewConfiguration.touchSlop
    awaitEachGesture {
        val first=awaitFirstDown(requireUnconsumed=false)
        var tracking=false
        val velocity=VelocityTracker()
        velocity.addPosition(first.uptimeMillis,first.position)
        var speed=0f
        try {
            while(true) {
                val event=awaitPointerEvent()
                val change=event.changes.singleOrNull()?.takeIf{it.id==first.id} ?: break
                velocity.addPosition(change.uptimeMillis,change.position)
                if(!change.pressed) {
                    if(tracking) {
                        speed=velocity.calculateVelocity().x/dp
                        change.consume()
                    }
                    break
                }
                if(change.isConsumed)break
                if(!tracking) {
                    val (x,y)=change.position-first.position
                    if(kotlin.math.abs(x)<slop && kotlin.math.abs(y)<slop)continue
                    if(kotlin.math.abs(x)<kotlin.math.abs(y)*1.15f || x>0 && !swipe.open)break
                    tracking=true
                    swipe.drag((x-kotlin.math.sign(x)*slop)/dp)
                } else swipe.drag((change.position.x-change.previousPosition.x)/dp)
                change.consume()
            }
        } finally {
            if(tracking)swipe.release(speed)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TripRow(f: Flight, first:Boolean,showTraveller:Boolean) {
    val n=nav
    val ui=state
    val t=now
    val view=f.guidance(t)
    val phase=view.phase
    val value=if(phase.flying) f.end-t else f.start-t
    val (large,small) = when {
        f.cancelled -> "×" to "CANCELED"
        value<=0L -> if(phase.flying) "Due" to "NOW" else "Now" to ""
        value< HOUR -> ((value+MINUTE-1)/MINUTE).toString() to "MIN"
        value< 24*HOUR -> ((value+HOUR/2)/HOUR).coerceIn(1,24).toString() to
            if(value<90*MINUTE) "HOUR" else "HOURS"
        else -> {
            val days=java.time.temporal.ChronoUnit.DAYS.between(f.from.date(t),f.travelDate)
            if(days in 1..14) days.toString() to if(days==1L) "DAY" else "DAYS"
            else f.travelDate.dayOfMonth.toString() to f.from.format(f.originalStart,"MMM").uppercase(Locale.US)
        }
    }
    val color=f.color()
    val gate=f.dep.gate
    val waiting=f.pendingReport(t,phase)
    val condition=if(phase==Phase.SCHEDULED && waiting==null && f.dep.boarding.isBlank() && (view.departure.gateTime.liveDelta ?: 0)==0) "On Time" else f.status(t)
    val own=f.user==ui.library.cloud.accountId && ui.connected
    var menu by remember { mutableStateOf(false) }
    var remove by remember { mutableStateOf(false) }
    val touch=LocalHapticFeedback.current
    val unit=LocalDensity.current.density
    val canDelete = own || ui.library.local.any {it.key==f.key}
    val scope=rememberCoroutineScope()
    val arrived=f.atGateRecently(t)
    val urgent=f.urgentBoarding(t)!=null
    val canArchive=canDelete && arrived
    val swipe=remember(f.key,canDelete,canArchive) { FlightSwipe(scope,if(canArchive)2 else 1) }
    val archive:(()->Unit)?=if(!canArchive)null else ({
        menu=false
        swipe.close()
        n.run {
            if(own) n.repo.enqueue(FlightEdit(ui.library.cloud.accountId,f,ChangeKind.ARCHIVE))
            else n.repo.modify { it.archiveLocally(f,t) }
            if(n.repo.ui.value.monitoring==f.key)n.repo.stop()
        }
    })
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
        .then(if(canDelete) Modifier.swipeActions(swipe) else Modifier)) {
        if (swipe.open)
            Row(Modifier.matchParentSize().background(if(canArchive)tint else Color(0xffe73940)),
                horizontalArrangement=Arrangement.End,verticalAlignment=Alignment.CenterVertically) {
                if(archive!=null)Box(Modifier.fillMaxHeight().width(72.dp).clickable(onClick=archive),
                    contentAlignment=Alignment.Center) {
                    Icon(Icons.Rounded.Archive,"Archive flight",tint=Color.White)
                }
                Box(Modifier.fillMaxHeight().width(72.dp).background(Color(0xffe73940))
                    .clickable{remove=true},contentAlignment=Alignment.Center) {
                    Icon(Icons.Rounded.Delete,"Remove flight",tint=Color.White)
                }
            }
        Column(
            Modifier.fillMaxWidth().offset { IntOffset((swipe.amount*unit).toInt(),0) }
                .background(canvas)
                .combinedClickable(interactionSource=null,indication=RowPress,
                    onClick={ if(swipe.open) swipe.close() else n.detail(f) },
                    onLongClick={
                        touch.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                        menu=true
                    }
                )
                .semantics {
                    if(archive!=null)customActions=listOf(CustomAccessibilityAction("Archive flight"){
                        archive(); true
                    })
                }
                .padding(start=2.dp,end=5.dp,top=if(first)20.dp else 11.dp,bottom=3.dp)
        ) {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                if(showTraveller) FlightStage(phase,Modifier.width(59.dp),f,
                    listOf(large,small).filter{it.isNotBlank()}.joinToString(" ").uppercase(Locale.US),waiting!=null)
                else if(urgent)Column(Modifier.width(59.dp),horizontalAlignment=Alignment.CenterHorizontally,
                    verticalArrangement=Arrangement.spacedBy(3.dp)){
                    if(gate.isNotBlank()){
                        FitLine(gate,29,color,weight=FontWeight.Bold)
                        Text("GATE",fontWeight=FontWeight.SemiBold,fontSize=12.sp,color=secondary)
                    } else Icon(Icons.Rounded.WarningAmber,null,Modifier.size(30.dp),color)
                }
                else if(waiting!=null || arrived || phase.flying || view.disrupted || phase==Phase.UNCONFIRMED) FlightStage(phase,Modifier.width(59.dp),waiting=waiting!=null)
                else Column(Modifier.widthIn(59.dp,69.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                    Text(large,fontSize=if(first) 35.sp else 29.sp,
                        fontWeight=FontWeight.SemiBold,letterSpacing=(-1.25).sp,maxLines=1,
                        color=if(f.cancelled) red else ink)
                    if(small.isNotEmpty())
                        Text(small,fontSize=if(small.length>6) 10.sp else 13.sp,fontWeight=FontWeight.Medium,
                            color=secondary,maxLines=1)
                }
                Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(9.dp)) {
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                        CarrierBadge(f.carrier,17)
                        Spacer(Modifier.width(5.dp))
                        Text(f.code,fontSize=14.sp,color=secondary,maxLines=1)
                        Spacer(Modifier.weight(1f))
                        if (phase==Phase.SCHEDULED && f.dep.boarding.isBlank() && condition.length<=8 && first && LocalDensity.current.fontScale<1.22f)
                            Text("Departs ",fontSize=13.sp,color=secondary,maxLines=1)
                        if(waiting!=null)FitLine(waiting.brief,14,amber,minimum=10)
                        else if(phase.flying) AirborneLabel(f,t,phase)
                        else Text(condition,fontSize=14.sp,color=if(condition=="On Time") jade else color,
                            fontWeight=FontWeight.Medium,maxLines=1,overflow=TextOverflow.Ellipsis)
                    }
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Text(f.from.code,fontWeight=FontWeight.SemiBold,fontSize=19.sp)
                        Text(" to ",fontSize=17.sp)
                        Text(view.code,fontWeight=FontWeight.SemiBold,fontSize=19.sp)
                        Spacer(Modifier.weight(1f))
                        if(!phase.flying && f.from.date(t)!=f.travelDate)Text(f.from.format(f.originalStart,"MMM d"),color=secondary,fontSize=13.sp,maxLines=1)
                    }
                    FlightTimes(f,if(first)Modifier.testTag("first-flight-times") else Modifier)
                    val data=buildList {
                        if(f.owner.isNotBlank() && f.owner!="Following") add(f.owner)
                        if(phase==Phase.ARRIVED) {
                            if(view.belt.isNotBlank())add("Belt "+view.belt)
                            if(f.arr.gate.isNotBlank())add("Gate "+f.arr.gate)
                            if(f.arr.terminal.isNotBlank())add(f.arr.terminalLabel)
                        } else if(phase==Phase.TAXI_IN || phase==Phase.EN_ROUTE && f.end-t<60*MINUTE) {
                            if(f.arr.gate.isNotBlank()) add("Gate "+f.arr.gate)
                            if(f.belt.isNotBlank()) add("Belt "+f.belt)
                        } else if (value<4*HOUR && view.before) {
                            if(f.dep.terminal.isNotBlank()) add(f.dep.terminalLabel)
                        }
                        if(view.diverted)add(view.original)
                        if(f.ticket.seat.isNotBlank() && value<4*HOUR && (view.before || phase.flying)) add("Seat "+f.ticket.seat)
                    }
                    if(view.before && gate.isNotBlank() && value<4*HOUR && (!urgent || showTraveller)) {
                        Row(verticalAlignment=Alignment.CenterVertically) {
                            Label("Gate ")
                            Text(gate,fontWeight=FontWeight.SemiBold,color=ink,fontSize=14.sp)
                            if(data.isNotEmpty()) Label("   ·   "+data.joinToString("  ·  "))
                        }
                    } else if(data.isNotEmpty()) Label(data.joinToString("  ·  "))
                    Spacer(Modifier.height(2.dp))
                    Rule(0)
                }
            }
        }
        FlightActions(f,menu,{menu=false},own,canDelete,{remove=true},archive=archive)
    }
    if(remove) RemoveConfirmation(f,own){remove=false;swipe.close()}
}
