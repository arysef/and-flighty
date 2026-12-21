package dev.airframe

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import java.time.*
import kotlinx.coroutines.*

@Composable
internal fun AirportSearch(close:()->Unit) {
    PullToDismiss("airport-search-sheet",close=close){AirportSearchContents(close)}
}

@Composable private fun AirportSearchContents(close:()->Unit) {
    val n = nav
    val lib = state.library
    var query by rememberSaveable { mutableStateOf("") }
    val saved = remember(lib) { lib.starred.mapNotNull { n.repo.index[it] } }
    val time=now
    val suggested=remember(lib){
        val logged=historicalFlights(lib.visible,time).filterNot{it.cancelled}
        val frequent=airportVisits(logged).mapNotNull{n.repo.index[it.label]}
        (frequent+lib.cloud.suggestedAirports.mapNotNull{n.repo.index[it]}+lib.visible.filter{it.mine}.flatMap{listOf(it.from,it.to)}+listOfNotNull(
            n.repo.index["SFO"],n.repo.index["JFK"],n.repo.index["LHR"],n.repo.index["DXB"],n.repo.index["HND"]))
            .distinctBy{it.code}.filterNot{it.code in lib.starred}.take(15)
    }
    var requesting by remember{mutableStateOf(false)}
    if(requesting)FeedbackSheet(RequestForm(RequestKind.AIRPORT,name=query.trim())){requesting=false}
    // Keep the order stable while starring or unstarring a match.
    val familiar=remember{(saved+suggested).mapTo(mutableSetOf()){it.code}}
    val results=remember(query,n.repo.index){
        val term=query.searchTerm()
        n.repo.index.search(query).sortedBy{port->when{
            port.code==term || port.icao.equals(term,true)->0
            port.code in familiar && port.city.searchTerm()==term->1
            else->2
        }}
    }
    val keyboard=LocalSoftwareKeyboardController.current
    val focus=remember{androidx.compose.ui.focus.FocusRequester()}
    LaunchedEffect(Unit){withFrameNanos{};focus.requestFocus();keyboard?.show()}
    val stateOnline=state.online
    val matching=query.isNotBlank()
    val container=LocalWindowInfo.current.containerSize
    val squat=with(LocalDensity.current){container.height.toDp()<540.dp}
    Column(Modifier.fillMaxSize().navigationBarsPadding().imePadding()){
        Row(Modifier.testTag("airport-search-title").pullTitle().padding(start=17.dp,end=12.dp,top=if(squat)4.dp else 13.dp,bottom=3.dp),
            verticalAlignment=Alignment.CenterVertically) {
            Text("Search Airport",Modifier.weight(1f),fontSize=if(squat)20.sp else 28.sp,fontWeight=FontWeight.Bold,letterSpacing=(-.9).sp)
            RoundIcon(Icons.Rounded.Close,"Close airport search",close,size=38,fill=divider)
        }
        if(!squat)Text("Enter city, airport name or code",Modifier.padding(horizontal=17.dp).padding(bottom=13.dp),
            color=secondary,fontSize=18.sp,lineHeight=23.sp)
        Row(Modifier.fillMaxWidth().padding(horizontal=15.dp).background(if(night)divider.copy(.64f)else paper,
            RoundedCornerShape(12.dp)).padding(start=11.dp,end=4.dp).heightIn(min=45.dp),
            verticalAlignment=Alignment.CenterVertically){
            BasicTextField(query,{query=it.take(80)},Modifier.weight(1f).testTag("search-input").focusRequester(focus),
                textStyle=LocalTextStyle.current.copy(fontSize=17.sp,color=ink),singleLine=true,
                cursorBrush=SolidColor(tint),keyboardOptions=KeyboardOptions(autoCorrectEnabled=false,imeAction=ImeAction.Go),
                keyboardActions=KeyboardActions(onGo={results.firstOrNull()?.let{keyboard?.hide();n.port(it)}}),
                decorationBox={field->Box(Modifier.fillMaxWidth().padding(vertical=8.dp)){
                    if(query.isEmpty())Text("New York or JFK",fontSize=17.sp,color=secondary.copy(.72f))
                    field()
                }})
            if(query.isNotEmpty())IconButton({query=""},Modifier.size(36.dp)){
                Icon(Icons.Rounded.Cancel,"Clear search",Modifier.size(20.dp),tint=secondary)
            }
        }
        val list=rememberLazyListState()
        LaunchedEffect(query){if(list.firstVisibleItemIndex>0)list.scrollToItem(0)}
        LazyColumn(Modifier.fillMaxSize(),state=list,contentPadding=PaddingValues(15.dp)){
            if(!stateOnline) item{StatusBanner()}
            if(matching){
                if(results.isEmpty())item{Blank(Icons.Rounded.SearchOff,"No airport found","Try an IATA or ICAO code or a city.")}
                items(results,key={it.code}){port->AirportMatch(port)}
                item{TextButton({keyboard?.hide();requesting=true}){Text("Request an airport")}}
            }else{
                if(saved.isNotEmpty()){
                    item{Label("FAVORITES",Modifier.padding(vertical=4.dp))}
                    items(saved,key={"fav-"+it.code}){port->AirportMatch(port)}
                }
                if(suggested.isNotEmpty()){
                    item{Label("SUGGESTIONS",Modifier.padding(vertical=5.dp))}
                    items(suggested,key={"port-"+it.code}){port->AirportMatch(port)}
                }
            }
        }
    }
}

@Composable private fun AirportMatch(a:Airport) {
    val n=nav
    val fav=a.code in state.library.starred
    val keyboard=LocalSoftwareKeyboardController.current
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable{keyboard?.hide();n.port(a)}
        .padding(vertical=7.dp),verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(10.dp)){
        val flag=countryFlag(a.country)
        Box(Modifier.size(25.dp).clip(CircleShape).background(divider),contentAlignment=Alignment.Center){
            if(flag.isNotBlank())Text(flag,fontSize=20.sp,lineHeight=23.sp)
            else Icon(Icons.Rounded.LocalAirport,null,Modifier.size(17.dp))
        }
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(2.dp)){
            Text(a.name,fontSize=17.sp,lineHeight=21.sp,letterSpacing=(-.38).sp,maxLines=2,
                overflow=TextOverflow.Ellipsis,fontWeight=FontWeight.Medium)
            Row(verticalAlignment=Alignment.CenterVertically){
                Text(a.code,fontSize=14.sp,color=secondary,fontWeight=FontWeight.Medium)
                val local=state.connected && state.library.deviceAirport(a.code)
                val details=listOfNotNull(if(local)"On this phone" else null,a.icao.takeUnless{it==a.code},a.city)
                    .filter{it.isNotBlank()}.distinct()
                if(details.isNotEmpty())Text(details.joinToString(" · ",prefix=" · "),
                    fontSize=14.sp,color=secondary,maxLines=1,overflow=TextOverflow.Ellipsis)
            }
        }
        IconButton({n.run{n.repo.toggleAirport(a.code)}},Modifier.size(39.dp)) {
            Icon(if(fav)Icons.Rounded.Star else Icons.Rounded.StarOutline,
                if(fav)"Remove ${a.code} from favorites" else "Favorite ${a.code}",tint=if(fav)opAmber else secondary,
                modifier=Modifier.size(21.dp))
        }
    }
}

@Composable
internal fun AirportTile(p: Airport) {
    val n = nav
    val lib = state.library
    val favorite = p.code in lib.starred
    val r = lib.airports[p.code]
    SheetCard(click = { n.port(p) }) {
        Row(
            Modifier.fillMaxWidth().padding(start = 17.dp, top = 14.dp, bottom = 14.dp, end = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        p.code,
                        fontSize = 23.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-.8).sp,
                    )
                    Text(
                        "  " + p.city,
                        fontSize = 15.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Label(p.name)
                if(state.connected && lib.deviceAirport(p.code))Label("On this phone")
                if (r != null && r.title.isNotBlank()) {
                    Spacer(Modifier.height(9.dp))
                    Chip(r.title, if (r.title.contains("normal", true)) jade else amber)
                }
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(p.clock(now, prefs.clock24), fontWeight = FontWeight.Medium, fontSize = 14.sp)
                Label(p.format(now, "z"))
            }
            IconButton({ n.run { n.repo.toggleAirport(p.code) } }) {
                Icon(
                    if (favorite) Icons.Rounded.Star else Icons.Rounded.StarOutline,
                    if (favorite) "Remove ${p.code} from favorites" else "Favorite ${p.code}",
                    tint = if (favorite) Color(0xffffaf22) else secondary,
                )
            }
        }
    }
}

@Composable
internal fun PublicConditions(a: Airport) {
    val n = nav
    val isOnline = state.online
    val summary = state.library.conditions[a.code]
    val scope = rememberCoroutineScope()
    val clock = now
    val metric = prefs.kilometers
    val stamp = if (prefs.clock24) "MMM d · HH:mm z" else "MMM d · h:mm a z"
    var details by rememberSaveable(a.code) { mutableStateOf(false) }
    var loading by remember(a.code) { mutableStateOf(false) }
    var issue by remember(a.code) { mutableStateOf("") }
    fun update() {
        if (!isOnline || loading) return
        loading = true
        issue = ""
        scope.launch {
            try {
                issue = n.repo.loadConditions(a.code).joinToString(" ")
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                issue = "Unable to update. Your saved reports are unchanged."
            } finally {
                loading = false
            }
        }
    }
    val weather = summary?.weather
    val nas = summary?.traffic
    val dueWeather =
        a.canCheckWeather() && (weather == null || clock - weather.checked >= 5 * MINUTE)
    val dueTraffic = a.faaArea() && (nas == null || clock - nas.checked >= 3 * MINUTE)
    val available = isOnline && !loading && (dueWeather || dueTraffic)
    Column(verticalArrangement = Arrangement.spacedBy(11.dp)) {
        SectionTitle("Conditions", if (summary != null && available) "Refresh" else null) {
            update()
        }
        if (summary == null) {
            SheetCard {
                val providers =
                    listOfNotNull(
                            if (a.canCheckWeather()) "NOAA weather for " + a.icao else null,
                            if (a.faaArea()) "FAA airport notices" else null,
                        )
                        .joinToString(" and ")
                Line(
                    Icons.Rounded.CloudQueue,
                    if (loading) "Checking conditions…"
                    else if (!isOnline) "No saved report" else "Load current conditions",
                    providers,
                    click = if (available) ({ update() }) else null,
                )
            }
        }
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (issue.isNotBlank())
            Text(issue, Modifier.padding(horizontal = 7.dp), color = amber, fontSize = 13.sp)
        if (weather != null) {
            SheetCard {
                Column(
                    Modifier.fillMaxWidth().padding(17.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Label("NOAA · " + weather.station + " · " + a.format(weather.observed, stamp))
                    val description =
                        listOf(weather.temperature(metric), weather.condition)
                            .filter { it.isNotBlank() }
                            .joinToString(" · ")
                    Text(
                        description.ifBlank { "Weather observation" },
                        fontWeight = FontWeight.Bold,
                        fontSize = 22.sp,
                        lineHeight = 28.sp,
                    )
                    val wind = weather.wind()
                    val detail =
                        listOfNotNull(
                                wind.takeIf { it.isNotBlank() }?.let { "Wind $it" },
                                weather.visibility
                                    .takeIf { it.isNotBlank() }
                                    ?.let { "Visibility $it mi" },
                            )
                            .joinToString("  ·  ")
                    if (detail.isNotBlank())
                        Text(detail, fontSize = 14.sp, color = secondary, lineHeight = 20.sp)
                    if (clock - weather.observed > 2 * HOUR)
                        Label("Observation is over two hours old", color = amber)
                    if (weather.raw.isNotBlank() || weather.forecast.isNotBlank()) {
                        Rule(0)
                        Row(
                            Modifier.fillMaxWidth()
                                .clickable { details = !details }
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                if (weather.forecast.isNotBlank()) "METAR and forecast"
                                else "METAR",
                                Modifier.weight(1f),
                                fontSize = 14.sp,
                                color = tint,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Icon(
                                if (details) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                if (details) "Hide weather reports" else "Show weather reports",
                                tint = tint,
                            )
                        }
                        if (details) {
                            listOf(weather.raw, weather.forecast)
                                .filter { it.isNotBlank() }
                                .forEach {
                                    Text(
                                        it,
                                        color = secondary,
                                        fontSize = 12.sp,
                                        fontFamily = FontFamily.Monospace,
                                        lineHeight = 18.sp,
                                    )
                                }
                        }
                    }
                }
            }
        }
        if (nas != null) {
            SheetCard {
                Column(
                    Modifier.fillMaxWidth().padding(17.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Label("FAA · " + a.format(nas.published, stamp))
                    if (clock - nas.published > 15 * MINUTE)
                        Label("Report is over 15 minutes old", color = amber)
                    if (nas.notices.isEmpty()) {
                        Text(
                            "No FAA notices listed",
                            fontSize = 17.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Label("Individual flights may still be delayed.")
                    } else {
                        nas.notices.forEachIndexed { i, notice ->
                            if (i > 0) Rule(0)
                            Text(
                                notice.title,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = amber,
                            )
                            if (notice.reason.isNotBlank())
                                Text(notice.reason, fontSize = 14.sp, lineHeight = 20.sp)
                            if (notice.details.isNotBlank()) Label(notice.details)
                        }
                        Label("Some restrictions apply only to certain operations.")
                    }
                }
            }
        }
    }
}
