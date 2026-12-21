package dev.airframe

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.*

private enum class Step { QUERY, NUMBER, ORIGIN, DESTINATION, DATE, WHEEL, FOUND }

@Composable private fun FindLine(
    title:String, note:String="", symbol:ImageVector?=null, brand:String="",
    chevron:Boolean=true, compact:Boolean=false, click:()->Unit,
) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(13.dp)).clickable(onClick=click)
        .padding(horizontal=3.dp,vertical=if(compact)5.dp else 9.dp),verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(12.dp)) {
        if(brand.isNotBlank()) CarrierBadge(brand,if(compact)23 else 27)
        else if(symbol!=null) Icon(symbol,null,Modifier.size(23.dp),tint=ink)
        Column(Modifier.weight(1f)) {
            Text(title,fontWeight=FontWeight.Medium,fontSize=18.sp,letterSpacing=(-.3).sp,
                maxLines=2,overflow=TextOverflow.Ellipsis,lineHeight=22.sp)
            if(note.isNotBlank()) Text(note,Modifier.padding(top=3.dp),fontSize=14.sp,
                color=secondary,maxLines=2,overflow=TextOverflow.Ellipsis)
        }
        if(chevron) Icon(Icons.AutoMirrored.Rounded.ArrowForward,null,Modifier.size(21.dp),tint=secondary)
    }
}

@Composable private fun SearchGroup(title:String) {
    Text(title.uppercase(Locale.US),modifier=Modifier.padding(start=2.dp,top=12.dp,bottom=4.dp),
        letterSpacing=.22.sp,fontWeight=FontWeight.Medium,fontSize=12.sp,lineHeight=15.sp,color=secondary)
}

/** Keep the first three rows within a short phone's keyboard viewport.
 * Opening the IME must not slide a frequent airline out from under a tap. */
@Composable private fun TripSuggestion(title:String,note:String,symbol:ImageVector,short:Boolean,
                                      alternate:Boolean=false,tap:()->Unit) {
    if(!short){FindLine(title,note,symbol,chevron=false,compact=true,click=tap);return}
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(role=Role.Button,onClick=tap)
        .heightIn(min=if(alternate)52.dp else 48.dp).padding(horizontal=3.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
        Icon(symbol,null,Modifier.size(21.dp),tint=ink)
        if(alternate)Column(Modifier.weight(1f)){
            FitLine(title,16,ink,weight=FontWeight.Medium,minimum=12)
            FitLine(note,13,secondary,weight=FontWeight.Normal)
        }else{
            FitLine(title,16,ink,Modifier.weight(1f),FontWeight.Medium,12)
            Text(note,color=secondary,fontSize=13.sp,maxLines=1)
        }
    }
}

@Composable private fun RowScope.AirlineShortcut(code:String,title:String,tap:()->Unit) {
    Row(Modifier.weight(1f).clip(RoundedCornerShape(13.dp)).background(paper)
        .clickable(role=Role.Button,onClick=tap).heightIn(min=48.dp).padding(horizontal=9.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(7.dp)){
        CarrierBadge(code,22)
        BasicText(title,style=LocalTextStyle.current.copy(fontWeight=FontWeight.Medium,color=ink,
            lineHeight=1.08.em,letterSpacing=(-.02).em),maxLines=2,overflow=TextOverflow.Ellipsis,
            autoSize=TextAutoSize.StepBased(11.sp,15.sp,.5.sp))
    }
}

@Composable
private fun DateOption(title:String,note:String,symbol:ImageVector,short:Boolean,tap:()->Unit) {
    if(!short) {
        FindLine(title,note,symbol,chevron=note.isNotBlank(),click=tap)
        return
    }
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick=tap)
        .heightIn(min=48.dp).padding(horizontal=3.dp),verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(9.dp)) {
        Icon(symbol,null,Modifier.size(21.dp),tint=ink)
        Text(title,Modifier.weight(1f),fontWeight=FontWeight.Medium,fontSize=16.sp,
            letterSpacing=(-.25).sp,lineHeight=19.sp)
        if(note.isNotBlank()) Text(note,color=secondary,fontSize=13.sp,lineHeight=17.sp)
    }
}

@Composable
private fun SearchChip(label:String,tap:()->Unit) {
    Text(label,Modifier.clip(RoundedCornerShape(13.dp)).background(divider.copy(alpha=.74f))
        .clickable(onClick=tap).padding(horizontal=10.dp,vertical=10.dp),fontSize=19.sp,
        fontWeight=FontWeight.Medium,maxLines=1,overflow=TextOverflow.Ellipsis)
}

@Composable
private fun DepartureChip(day:LocalDate,today:LocalDate,tap:()->Unit) {
    val label=remember(day,today.year){
        val pattern=if(day.year==today.year)"EEE, MMM d" else "MMM d, uuuu"
        day.format(DateTimeFormatter.ofPattern(pattern,Locale.US))
    }
    val spoken=remember(day){"Departure date, "+day.format(DateTimeFormatter.ofPattern("EEEE, MMMM d, uuuu",Locale.US))}
    FitLine(label,19,ink,Modifier.testTag("selected-departure")
        .clip(RoundedCornerShape(13.dp)).background(divider.copy(alpha=.74f))
        .clickable(role=Role.Button,onClickLabel="Change departure date",onClick=tap)
        .semantics{contentDescription=spoken}.padding(horizontal=12.dp,vertical=10.dp),
        FontWeight.Medium,10)
}

@Composable
internal fun FlightQuery(value:String,hint:String,request:FocusRequester,enter:()->Unit,
                         numeric:Boolean=false,tag:String="search-input",change:(String)->Unit) {
    BasicTextField(value,change,Modifier.fillMaxWidth().focusRequester(request).testTag(tag),
        maxLines=1,singleLine=true,keyboardOptions=KeyboardOptions(autoCorrectEnabled=false,imeAction=ImeAction.Search,
            keyboardType=if(numeric)KeyboardType.Number else KeyboardType.Text),
        keyboardActions=KeyboardActions(onSearch={enter()}),textStyle=LocalTextStyle.current.copy(
            color=ink,fontSize=19.sp,fontWeight=FontWeight.Medium),cursorBrush=SolidColor(tint),
        decorationBox={field ->
            Row(Modifier.fillMaxWidth().heightIn(min=46.dp)
                .background(divider.copy(.70f),RoundedCornerShape(14.dp)).padding(start=13.dp,end=5.dp),
                verticalAlignment=Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    if(value.isEmpty()) Text(hint,color=secondary.copy(.8f),maxLines=1,overflow=TextOverflow.Ellipsis,fontSize=18.sp)
                    field()
                }
                if(value.isNotEmpty()) IconButton({change("")},Modifier.size(36.dp)) {
                    Icon(Icons.Rounded.Cancel,"Clear",Modifier.size(19.dp),tint=secondary)
                }
            }
        })
}

@Composable
fun SearchScreen(alternate:Flight?=null,suggested:Page.CalendarSearch?=null) {
    val n=nav
    val ui=state
    val clock=now
    // Keep the outgoing rows stable while the home list adopts a local change.
    // Otherwise the just-selected row briefly changes to “In My Flights” before it slides away.
    var leaving by remember { mutableStateOf<Library?>(null) }
    val library=leaving?:ui.library
    val scope=rememberCoroutineScope()
    val focus=LocalFocusManager.current
    val keyboard=LocalSoftwareKeyboardController.current
    val request=remember{FocusRequester()}
    var restartInput by remember{mutableIntStateOf(0)}
    var feedback by remember{mutableStateOf<RequestForm?>(null)}
    feedback?.let{FeedbackSheet(it){feedback=null}}
    fun report(form:RequestForm) {focus.clearFocus();keyboard?.hide();feedback=form}
    var q by rememberSaveable {mutableStateOf("")}
    var step by rememberSaveable {mutableStateOf(when{
        suggested?.confirmDate==true->Step.WHEEL
        suggested!=null && suggested.date.isBlank()->Step.DATE
        alternate!=null || suggested!=null->Step.FOUND
        else->Step.QUERY
    })}
    var addToMine by rememberSaveable { mutableStateOf(if(suggested!=null)!suggested.asFriend else n.tab!=Section.FRIENDS) }
    var submitting by remember { mutableStateOf(false) }
    val catalog=remember(library.cloud.carriers,library.cloud.metros,library.cloud.airportIds,n.repo.index) { SearchCatalog(library.cloud,n.repo.index) }
    var origin by rememberSaveable {mutableStateOf("")}
    var originCity by rememberSaveable {mutableStateOf(suggested?.fromCity==true)}
    var destinationCity by rememberSaveable {mutableStateOf(suggested?.toCity==true)}
    var carrier by rememberSaveable {mutableStateOf("")}
    var showCodeshares by rememberSaveable {mutableStateOf(false)}
    var airlineFilter by rememberSaveable {mutableStateOf("")}
    var search by rememberSaveable {mutableStateOf(suggested?.number?:alternate?.let{it.from.code+" "+it.to.code}.orEmpty())}
    var dateText by rememberSaveable {mutableStateOf("")}
    var epoch by rememberSaveable {mutableLongStateOf((alternate?.travelDate ?: suggested?.takeIf{it.date.isNotBlank()}?.let{LocalDate.parse(it.date)} ?: LocalDate.now()).toEpochDay())}
    var response by remember {mutableStateOf<List<Flight>?>(null)}
    var issue by remember {mutableStateOf<String?>(null)}
    var refreshing by remember {mutableStateOf(false)}
    var task by remember {mutableStateOf<Job?>(null)}
    fun prepared(text:String):Lookup? = when(val key=Lookup.parse(text)){
        is Lookup.Route->key.copy(fromCity=originCity,toCity=destinationCity)
        else->key
    }
    val target=if(step==Step.DATE || step==Step.WHEEL || step==Step.FOUND)prepared(search) else null
    val detected=remember(catalog,q,step,carrier){
        when(step){
            Step.QUERY->catalog.detect(q)
            Step.NUMBER->if(q.isBlank())null else Lookup.parse(carrier+q)
            else->null
        }
    }
    val selected=LocalDate.ofEpochDay(epoch)
    val originZone=(target as? Lookup.Route)?.let { catalog.zone(it.from,it.fromCity) } ?: ZoneId.systemDefault()
    val today=Instant.ofEpochMilli(clock).atZone(originZone).toLocalDate()
    val formatter=remember {DateTimeFormatter.ofPattern("EEE, MMM d",Locale.US)}
    val parsed=remember(dateText,today){departureDay(dateText,today)}
    val input = step!=Step.FOUND && step!=Step.WHEEL
    var calendarReady by remember(search) { mutableStateOf(false) }
    var tabReady by remember { mutableStateOf(false) }
    LaunchedEffect(step) {
        when(step) {
            Step.DATE -> {
                if(!tabReady) {delay(150);tabReady=true}
                if(!calendarReady){delay(145);calendarReady=true}
            }
            Step.WHEEL -> {tabReady=true;calendarReady=true}
            else -> calendarReady=false
        }
    }
    val saved=remember(library){ library.visible.filter { it.inLog } }
    if(step==Step.QUERY)LaunchedEffect(saved){prepareFlightTerms(saved)}
    val cities=remember(q,step,catalog) {
        if(detected!=null || !input || step==Step.NUMBER || step==Step.DATE)emptyList()
        else catalog.cities(q)
    }
    val ports=remember(q,step,catalog,cities) {
        if(q.isBlank() || detected!=null || !input || step==Step.NUMBER || step==Step.DATE) emptyList()
        else {
            val matches=n.repo.index.search(q,if(step==Step.QUERY) 7 else 15)
            val nearby=cities.filter{it.code.equals(q,true) || it.name.equals(q,true)}
                .flatMap{it.airports}.mapNotNull{n.repo.index[it]}
            (nearby+matches).distinctBy{it.code}
        }
    }
    val lines=remember(q,catalog,step){
        if(step!=Step.QUERY || detected!=null)emptyList() else catalog.airlines(q)
    }
    val matched=remember(q,library,step,clock/MINUTE) {
        if(step!=Step.QUERY || q.isBlank())HistoryMatches(emptyList())
        else historyMatches(q,saved,clock,library.cloud.metros) { library.transfers }
    }
    val local=matched.rows
    val frequentAirlines=remember(saved,library.cloud.suggestedAirlines) {
        val counts=saved.filter{it.mine && it.carrier.isNotBlank()}.groupingBy{it.carrier}.eachCount()
        (counts.entries.sortedByDescending{it.value}.map{it.key}+library.cloud.suggestedAirlines).distinct().take(5)
    }
    val preferred=remember(saved,library.starred,library.cloud.suggestedAirports,n.repo.index) {
        val counts=saved.filter{it.mine && !it.cancelled}.flatMap{listOf(it.from,it.to)}.groupingBy{it.code}.eachCount()
        (counts.entries.sortedByDescending{it.value}.map{it.key}+library.starred+library.cloud.suggestedAirports).distinct()
            .mapNotNull{n.repo.index[it]}.take(12)
    }
    val shortcuts=remember(saved,clock){saved.shortcutsAt(clock)}
    var excludedKey by rememberSaveable{mutableStateOf(alternate?.key)}
    val excluded=excludedKey?.let{key->saved.firstOrNull{it.key==key}?:alternate?.takeIf{it.key==key}}
    fun cancel() {task?.cancel();task=null;refreshing=false;issue=null;response=null}
    fun choose(value:String,fromCity:Boolean=false,toCity:Boolean=false) {
        cancel()
        excludedKey=null
        originCity=fromCity;destinationCity=toCity
        showCodeshares=false;airlineFilter=""
        val zone=(prepared(value) as? Lookup.Route)?.let { catalog.zone(it.from,it.fromCity) } ?: ZoneId.systemDefault()
        search=value;epoch=Instant.ofEpochMilli(clock).atZone(zone).toLocalDate().toEpochDay();dateText=""
        step=Step.DATE
    }
    fun display(day:LocalDate) {
        val query=prepared(search) ?: return
        cancel()
        focus.clearFocus()
        keyboard?.hide()
        if(parsed!=day)dateText=""
        epoch=day.toEpochDay();step=Step.FOUND
        if(ui.connected && !catalog.supportsRoute(query)) {
            issue="Live schedules are unavailable for this route. You can add it on this phone."
            response=catalog.saved(query,day,saved)
            return
        }
        if(!ui.connected || !ui.online) {
            issue=if(ui.connected) "Offline · Showing saved flights" else "Connect Flighty to see live schedules."
            response=catalog.saved(query,day,saved)
            return
        }
        refreshing=true
        task=scope.launch {
            try {
                response=n.repo.search(query,day)
            } catch(e: CancellationException) {throw e}
              catch(e: AccessProblem){ issue=e.reason.text }
              catch(_:Exception){issue="Couldn’t load flights. Try again."}
            finally {if (isActive) refreshing=false}
        }
    }
    fun chooseFlight(f:Flight,direct:Boolean) {
        if(submitting) return
        val entry=n.stack.last()
        if(entry.page!=Page.Search && entry.page !is Page.Alternatives && entry.page !is Page.CalendarSearch)return
        val existing=n.repo.ui.value.library.existingTrip(f)
        if(!direct || existing!=null) { n.detail(existing?:f); return }
        val mine=addToMine
        val account=ui.library.cloud.accountId
        submitting=true
        leaving=library
        n.run {
            try {
                n.repo.enqueue(FlightEdit(account,f,if(mine) ChangeKind.ADD else ChangeKind.FOLLOW))
                val added=n.repo.ui.value.library.existingTrip(f)
                if (n.stack.last()!=entry || added?.user!=account || added.mine!=mine) return@run
                n.revealAdded(added)
            } finally {
                if(entry in n.stack) leaving=null
                submitting=false
            }
        }
    }
    fun number(code:String) {
        cancel()
        carrier=code;q="";origin="";step=Step.NUMBER
    }
    fun reset() {
        cancel(); q=""; dateText=""; carrier="";origin="";originCity=false;destinationCity=false
        search="";airlineFilter=""; showCodeshares=false;excludedKey=null
        step=Step.QUERY
    }
    fun up() {
        cancel()
        when(step) {
            Step.FOUND,Step.WHEEL -> step=Step.DATE
            Step.DESTINATION -> {q="";origin="";originCity=false;step=Step.ORIGIN}
            Step.DATE -> {
                when(target){
                    is Lookup.Number->if(carrier.isNotBlank())number(target.carrier) else {
                        q=search;origin="";step=Step.QUERY
                    }
                    is Lookup.Route->{q="";origin=target.from;step=Step.DESTINATION}
                    else->reset()
                }
            }
            Step.ORIGIN,Step.NUMBER -> reset()
            Step.QUERY -> n.back()
        }
    }
    fun port(code:String,city:Boolean=false) {
        when(step) {
            Step.DESTINATION -> if(code!=origin || originCity!=city) {choose("$origin $code",originCity,city);q=""}
            else -> {origin=code; originCity=city;q="";step=Step.DESTINATION}
        }
    }
    fun select(found:Lookup) {
        when(found){
            is Lookup.Number->choose(found.asText())
            is Lookup.Route->choose(found.asText(),found.fromCity,found.toCity)
        }
    }
    fun enter() {
        val first=cities.firstOrNull()
        val line=lines.firstOrNull()
        when {
            step==Step.DATE -> if(dateText.isBlank() || parsed!=null)display(parsed?:today)
            matched.filtered && step==Step.QUERY -> { focus.clearFocus();keyboard?.hide() }
            detected!=null -> select(detected)
            first!=null && (first.code.equals(q,true) || first.name.equals(q,true))->port(first.code,true)
            line!=null && (line.code.equals(q,true) || line.icao.equals(q,true) || line.name.equals(q,true))->number(line.code)
            ports.isNotEmpty()->port(ports.first().code)
            first!=null->port(first.code,true)
            line!=null->number(line.code)
        }
    }
    fun manual() {
        val key=if(step==Step.QUERY) detected else target ?: detected
        n.go(Page.Manual(if(key is Lookup.Number) key.carrier+key.digits else "",
            (key as? Lookup.Route)?.from ?: origin,(key as? Lookup.Route)?.to.orEmpty(),
            if(step==Step.QUERY)"" else selected.toString()))
    }
    val opened=remember{n.stack.last().id}
    val active=n.stack.last().id==opened
    BackHandler(active && step!=Step.QUERY) {up()}
    LaunchedEffect(step,active,restartInput) {
        if(!active)return@LaunchedEffect
        if(input) {
            delay(70)
            request.requestFocus()
            keyboard?.show()
        } else {focus.clearFocus();keyboard?.hide()}
    }
    LaunchedEffect(step,selected,search) {
        if(step==Step.FOUND && response==null && issue==null && !refreshing) display(selected)
    }
    val schedules=remember(response,excluded){response.orEmpty().otherDepartures(excluded)}
    val rows=remember(schedules,target,showCodeshares,airlineFilter){
        schedules.forSchedule(target,showCodeshares,airlineFilter)
    }
    val caption = when(step) {
        Step.QUERY -> "Enter airline, airport, or flight"
        Step.NUMBER -> "Enter flight number"
        Step.ORIGIN -> "Enter departure city or airport"
        Step.DESTINATION -> "Enter arrival city or airport"
        Step.DATE,Step.WHEEL -> "Enter departure date"
        Step.FOUND -> "Flights on ${selected.format(formatter)}"
    }
    val density=LocalDensity.current
    val window=LocalWindowInfo.current.containerSize
    val short=with(density){window.height.toDp()<702.dp || fontScale>1.2f && window.height.toDp()<815.dp}
    val pull=remember(density,window.height,opened) {
        SearchPull(scope,density.density,window.height.coerceAtLeast(1).toFloat()){
            if(n.stack.last().id==opened){
                focus.clearFocus()
                keyboard?.hide()
                n.back()
            }
        }
    }
    val ime=WindowInsets.ime
    val typing by remember(ime,density){derivedStateOf{ime.getBottom(density)>0}}
    // The iPhone's search tabs sit behind its keyboard. Show them after
    // dismissal and on hardware keyboards, without a flash during autofocus.
    LaunchedEffect(active) {
        if(active && !tabReady){delay(350);tabReady=true}
    }
    val tabs=!input || tabReady && !typing
    val bottomGap=if(tabs)112.dp else 65.dp
    val tabArrival=animateFloatAsState(if(tabs)1f else 0f,tween(201,easing=LinearOutSlowInEasing),
        label="Search controls")
    val glass=if(android.os.Build.VERSION.SDK_INT>=31 && LocalView.current.isHardwareAccelerated &&
        (tabReady || tabs)) rememberGraphicsLayer() else null
    val calendar=if(calendarReady && step==Step.DATE || step==Step.WHEEL)
        rememberCalendarPanel(selected,today) else null
    // Bind placement to the composed month's identity. During IME dismissal
    // Android may remeasure the old controls before the next recomposition.
    // Reading step from that measure pass can expose the preloaded month.
    val showCalendar=step==Step.WHEEL
    CalendarHost(calendar,active,Modifier.fillMaxSize().drawBehind {drawRect(Color.Black,alpha=(1f-pull.fraction*2.15f).coerceIn(.22f,1f))}
        .pointerInput(Unit){awaitPointerEventScope{while(true)awaitPointerEvent()}}) {
        Column(Modifier.fillMaxSize().graphicsLayer{translationY=pull.distance}.testTag("search-sheet")
            .navigationBackdrop(glass).statusBarsPadding().padding(top=if(short)5.dp else 9.dp)
            .clip(RoundedCornerShape(topStart=28.dp,topEnd=28.dp)).background(canvas)
            .padding(horizontal=17.dp).navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth().testTag("search-title").searchHandle(pull)
                .padding(top=if(short)9.dp else 16.dp),verticalAlignment=Alignment.CenterVertically) {
                val heading=if(step==Step.FOUND && excludedKey!=null)"Alternate flights" else "Add Flight"
                FitLine(heading,if(short)29 else 40,ink,Modifier.weight(1f).padding(end=10.dp),FontWeight.Bold,minimum=17)
                if(step==Step.QUERY && short){
                    FitLine("Add manually",14,tint,Modifier.widthIn(max=120.dp).clip(CircleShape)
                        .clickable(role=Role.Button){manual()}.padding(horizontal=5.dp,vertical=9.dp),FontWeight.Medium)
                    Spacer(Modifier.width(6.dp))
                }
                if(step!=Step.QUERY) {
                    IconButton({up()},Modifier.size(45.dp)) {
                        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft,"Previous step",Modifier.size(25.dp),tint=secondary)
                    }
                    Spacer(Modifier.width(5.dp))
                }
                RoundIcon(Icons.Rounded.Close,"Close search",{n.back()},size=44,fill=divider.copy(.76f),fg=ink)
            }
            if(step==Step.FOUND && ui.connected && !ui.settings.sample) {
                SearchDestination(addToMine) { addToMine=it }
                Spacer(Modifier.height(6.dp))
            } else Text(caption,Modifier.fillMaxWidth().searchHandle(pull).padding(top=3.dp,bottom=if(short)8.dp else 15.dp),fontSize=if(short)16.sp else 20.sp,color=secondary)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(7.dp),
                verticalAlignment=Alignment.CenterVertically) {
                if (step==Step.DESTINATION) SearchChip(origin) { up() }
                if (step==Step.NUMBER) SearchChip(carrier) {reset()}
                if (step in listOf(Step.DATE,Step.WHEEL,Step.FOUND)) {
                    val chips=when(target) {
                        is Lookup.Number -> listOf(target.carrier,target.digits)
                        is Lookup.Route -> listOf(target.from,target.to)
                        null -> emptyList()
                    }
                    for((i,label) in chips.withIndex()) SearchChip(label) {
                        if(i==0)reset()
                        else if(target is Lookup.Number)number(target.carrier)
                        else if(target is Lookup.Route){cancel();q="";origin=target.from;step=Step.DESTINATION}
                    }
                }
                Box(Modifier.weight(1f)) {
                    if (input) FlightQuery(if(step==Step.DATE) dateText else q,
                        when(step) {
                            Step.DATE -> "10/5 or Friday"
                            Step.QUERY -> "Delta, SEA, or DL31"
                            Step.NUMBER -> "123"
                            Step.DESTINATION->"Los Angeles or LAX"
                            else -> "City or airport"
                        },request,{enter()},step==Step.NUMBER) {
                            if(step==Step.DATE) dateText=it.take(32)
                            else if(step==Step.NUMBER){
                                val typed=numberOnly(it,carrier)
                                if(typed.isNotBlank() || it.isBlank())q=typed
                            }else if(step==Step.QUERY && "https://" in it){
                                val incoming=SharedInput.parse(it)
                                if(incoming.live!=null || incoming.invitation!=null || incoming.codes.isNotEmpty()){
                                    q=""
                                    focus.clearFocus();keyboard?.hide()
                                    n.go(Page.Incoming(incoming))
                                }else {q="";n.message("Use a Flighty link, flight number or route")}
                            }else q=it.take(100)
                        }
                    else if(step==Step.WHEEL) Box(Modifier.fillMaxWidth().heightIn(min=46.dp)
                        .background(divider.copy(.70f),RoundedCornerShape(14.dp)).clickable { step=Step.DATE }
                        .padding(horizontal=13.dp),contentAlignment=Alignment.CenterStart) {
                        Text(dateText.ifBlank { "10/5 or Friday" },color=if(dateText.isBlank()) secondary.copy(.86f) else ink,
                            fontSize=18.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                    }
                    else DepartureChip(selected,today) { cancel();dateText="";step=Step.DATE }
                }
            }
            Spacer(Modifier.height(if(short)6.dp else 12.dp))
            Box(Modifier.fillMaxSize()) {
            val calendarAlpha=animateFloatAsState(if(step==Step.WHEEL)1f else 0f,
                tween(if(step==Step.WHEEL)196 else 98,easing=LinearOutSlowInEasing),label="Departure calendar")
            // Measure the available viewport once the date chip has settled. An unplaced calendar
            // is absent from focus, TalkBack and hit testing, including behind the keyboard.
            if(calendar!=null) {
                val dates=remember(saved) { saved.filter{ it.mine }.mapTo(hashSetOf()){it.travelDate} }
                androidx.compose.ui.layout.Layout(
                    content={ FlightCalendar(selected,today,Modifier.fillMaxSize(),dates,calendar,::display) },
                    modifier=Modifier.fillMaxSize(),
                ) { children,constraints ->
                    // Warm one month during text input. No need to compose the
                    // next two months if the user simply chooses today.
                    val viewport=if(showCalendar)constraints else constraints.copy(minHeight=0,
                        maxHeight=minOf(constraints.maxHeight,276.dp.roundToPx()))
                    val grid=children.single().measure(viewport)
                    layout(constraints.maxWidth,constraints.maxHeight) {
                        if(showCalendar)grid.placeWithLayer(0,0) {
                            // The previous controls have already relinquished their
                            // hit targets. Keep the first visible grid frame legible.
                            alpha=.44f+.56f*calendarAlpha.value
                            translationY=(1f-calendarAlpha.value)*12.dp.toPx()
                        }
                    }
                }
            }
            // The outgoing page must not recompose using a cleared query while the
            // new rows fade in. Keep only the current set of hit targets and labels.
            key(step) {
                val page=step
                // Read network state in the same snapshot as schedules. A
                // LazyListScope must not observe a new item count halfway
                // through measuring the old set of results.
                val fetching=refreshing
                val problem=issue
                val appear=remember{Animatable(.4f)}
                LaunchedEffect(Unit){appear.animateTo(1f,tween(127,easing=LinearOutSlowInEasing))}
                val list=Modifier.fillMaxSize().nestedScroll(pull)
                    .graphicsLayer{alpha=appear.value;translationY=(1f-appear.value)*11.dp.toPx()}
                    .imePadding().testTag("search-results")
                if(page==Step.DATE) {
                    Column(list.verticalScroll(rememberScrollState(),overscrollEffect=null).padding(bottom=bottomGap)) {
                        val written=dateText.isNotBlank()
                        val raisePicker=short && written
                        val pick:@Composable ()->Unit={
                            DateOption("Pick from Calendar","",Icons.Rounded.DateRange,short) {
                                parsed?.let{epoch=it.toEpochDay()}
                                focus.clearFocus()
                                keyboard?.hide()
                                step=Step.WHEEL
                            }
                        }
                        if(written) {
                            if(parsed==null)Label("Try Friday, 12/8, or a full date like ${today.plusDays(7)}.")
                            else {
                                val label=parsed.format(formatter)+if(parsed.year==today.year)"" else ", ${parsed.year}"
                                if(short)DateOption("Detected date",label,Icons.Rounded.AutoAwesome,true){display(parsed)}
                                else FindLine(label,"Detected date",Icons.Rounded.AutoAwesome){display(parsed)}
                            }
                        }
                        // In a short IME viewport the new suggestion otherwise
                        // pushes the calendar behind the keyboard mid-entry.
                        if(raisePicker)pick()
                        DateOption("Today",today.format(formatter),Icons.Rounded.Today,short){display(today)}
                        DateOption("Tomorrow",today.plusDays(1).format(formatter),Icons.Rounded.Event,short){display(today.plusDays(1))}
                        if(!raisePicker)pick()
                        Label("Use the local departure date at the origin airport.",Modifier.padding(top=10.dp))
                    }
                } else if(page!=Step.WHEEL) LazyColumn(list,overscrollEffect=null,
                    contentPadding=PaddingValues(bottom=bottomGap)) {
                    when(page) {
                        Step.DATE -> Unit
                        Step.FOUND -> {
                            val raw=schedules
                            if(raw.isNotEmpty() && target is Lookup.Route)item("filters"){
                                RouteOptions(raw,showCodeshares,airlineFilter,{showCodeshares=!showCodeshares}){airlineFilter=it}
                            }
                            if(fetching) item {
                                var show by remember { mutableStateOf(false) }
                                LaunchedEffect(Unit) { delay(180); show = true }
                                if (show) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
                            }
                            if(problem!=null && ui.connected && target!=null && !catalog.supportsRoute(target)) item {
                                Label(problem,Modifier.padding(vertical=12.dp))
                            }
                            else if(problem!=null) item {
                                SheetCard { Line(Icons.Rounded.CloudOff,problem,
                                    if(ui.connected) "Try again" else null) {
                                    if(ui.connected)display(selected) else n.go(Page.Connect)
                                }}
                            }
                            if(rows.isEmpty() && !fetching && problem==null) item {
                                if(excluded!=null && airlineFilter.isBlank())
                                    Blank(Icons.Rounded.ConnectingAirports,"No other direct flights",
                                        "Try the next day or search nearby airports.")
                                else Blank(Icons.Rounded.SearchOff,"No scheduled flights",
                                    "Check the number or date. Some routes use a partner airline’s flight number.")
                            }
                            items(rows.distinctBy{it.id},key={"schedule-"+it.id}) { result ->
                                val existing=library.existingTrip(result)
                                val f=existing?.takeIf{it.id==result.id}?:result
                                val direct=existing==null && f.user.isBlank() && !f.manual && ui.connected && !ui.settings.sample
                                ScheduleResult(f,existing,direct,addToMine) { chooseFlight(f,direct) }
                            }
                            // The actions belong below the results. Avoid showing them at the top
                            // for one frame and then pushing them down as the rows arrive.
                            if(fetching && rows.isEmpty())return@LazyColumn
                            item { FindLine("Add manually","Flight missing?",Icons.Rounded.EditCalendar){manual()} }
                            if(ui.connected && !fetching && rows.isEmpty())item {
                                FindLine("Report a missing flight",symbol=Icons.Rounded.Feedback){report(RequestForm.missing(target,selected))}
                            }
                            item {
                                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                                    IconButton({display(selected.minusDays(1))}) {
                                        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft,"Previous day")
                                    }
                                    Text(selected.format(DateTimeFormatter.ofPattern("MMMM d, uuuu",Locale.US)),
                                        Modifier.weight(1f),textAlign=TextAlign.Center,fontWeight=FontWeight.Medium)
                                    IconButton({display(selected.plusDays(1))}) {
                                        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight,"Next day")
                                    }
                                }
                            }
                        }
                        Step.NUMBER -> {
                            if(detected is Lookup.Number)item{
                                FindLine(catalog.carrierName(detected.carrier,saved)+" "+detected.digits,
                                    "Detected flight number",brand=carrier){select(detected)}
                            }
                            else item{FindLine("Just the numbers","Leave out the airline code",Icons.Rounded.Numbers,
                                chevron=false){request.requestFocus();keyboard?.show()}}
                        }
                        Step.ORIGIN,Step.DESTINATION -> {
                            val popular=if(q.isBlank())preferred else ports
                            val suggestions=popular.filterNot{it.code==origin && !originCity}
                            if(q.isBlank() && suggestions.isNotEmpty())item{SectionTitle("Suggestions")}
                            items(cities.filterNot{it.code==origin && originCity}){m->CityChoice(m,q){port(m.code,true)}}
                            items(suggestions){a->AirportChoice(a,q){port(a.code)}}
                            if(q.isNotBlank() && suggestions.isEmpty() && cities.isEmpty())item {
                                FindLine("Request an airport","No matching airports",Icons.Rounded.AddLocationAlt) {
                                    report(RequestForm(RequestKind.AIRPORT,name=q.trim()))
                                }
                            }
                            if(origin.isNotBlank()) item {
                                FindLine("Change departure","Select a different city or airport",Icons.Rounded.SwapHoriz) {
                                    origin="";originCity=false;q="";step=Step.ORIGIN
                                }
                            }
                        }
                        Step.QUERY -> {
                            if(q.isBlank()) {
                                val frequent=frequentAirlines.take(2)
                                // Keep the few leading choices together. On compact screens the
                                // keyboard can resize this list after a choice has gained focus.
                                item("quick-options") {
                                  Column(Modifier.fillMaxWidth()) {
                                    shortcuts.returning?.let { trip ->
                                        TripSuggestion("Return Flight","${trip.destination.code} → ${trip.from.code}",
                                            Icons.Rounded.FlightLand,short){
                                            choose(trip.destination.code+" "+trip.from.code)
                                        }
                                    }
                                    shortcuts.alternate?.let { upcoming ->
                                        val relative=when(upcoming.travelDate){
                                            upcoming.from.date(clock)->"Today"
                                            upcoming.from.date(clock).plusDays(1)->"Tomorrow"
                                            else -> upcoming.travelDate.format(formatter)
                                        }
                                        TripSuggestion("Alternatives for My Next Flight",
                                            "${upcoming.from.code} → ${upcoming.to.code} · $relative",
                                            Icons.Rounded.ConnectingAirports,short,alternate=true) {
                                            excludedKey=upcoming.key
                                            search=upcoming.from.code+" "+upcoming.to.code
                                            originCity=false;destinationCity=false
                                            showCodeshares=false;airlineFilter=""
                                            display(upcoming.travelDate)
                                        }
                                    }
                                    if(short){
                                        if(frequent.isNotEmpty())Row(Modifier.fillMaxWidth().padding(top=3.dp),
                                            horizontalArrangement=Arrangement.spacedBy(8.dp)){
                                            for(code in frequent)AirlineShortcut(code,catalog.carrierName(code,saved)){number(code)}
                                        }
                                    }else{
                                        if(!ui.connected) FindLine("Add manually","Enter your dates and times",Icons.Rounded.EditCalendar){manual()}
                                        if(frequent.isNotEmpty() || preferred.isNotEmpty())SearchGroup("Frequently used")
                                        for(code in frequent)FindLine(catalog.carrierName(code,saved),catalog.airlineCodes(code),
                                            brand=code,chevron=false,compact=true){number(code)}
                                    }
                                  }
                                }
                                if(short && preferred.isNotEmpty())item {SearchGroup("Airports")}
                                items(preferred.take(4),key={"port-"+it.code}){a->AirportChoice(a,q){port(a.code)}}
                                item {SearchGroup("More options")}
                                item { FindLine("Find by route","Enter the two airports",Icons.Rounded.Route){ step=Step.ORIGIN } }
                                if(!short && ui.connected)item { FindLine("Add manually","Enter your own dates and times",Icons.Rounded.EditCalendar){manual()} }
                                item { FindLine("Browse airports","Weather, status and boards",Icons.Rounded.LocalAirport) {
                                    n.go(Page.Airports)
                                }}
                                item { SearchGroup("Search history") }
                                item {
                                    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(7.dp)) {
                                        for(term in listOf("Longest flight","Most delayed","Farthest flight")) Pill(term,false) {q=term;focus.clearFocus()}
                                    }
                                }
                            } else {
                                if(detected!=null) item {
                                    when(detected) {
                                        is Lookup.Number -> {
                                            val name=catalog.carrierName(detected.carrier,saved)
                                            FindLine(name+" "+detected.digits,"Detected flight number",
                                                brand=detected.carrier) {select(detected)}
                                        }
                                        is Lookup.Route -> FindLine(detected.from+" → "+detected.to,"Search by route",
                                            Icons.Rounded.Route){select(detected)}
                                    }
                                }
                                if(ui.connected && detected!=null)item("schedule-request"){
                                    Row(Modifier.fillMaxWidth().padding(start=3.dp),verticalAlignment=Alignment.CenterVertically){
                                        Label("Something missing?")
                                        TextButton({report(RequestForm.missing(detected,today).copy(departure=""))}){
                                            Icon(Icons.Rounded.Feedback,null,Modifier.size(16.dp))
                                            Spacer(Modifier.width(5.dp))
                                            Text("Send Report")
                                        }
                                    }
                                }
                                items(cities){m->CityChoice(m,q){port(m.code,true)}}
                                val exact=ports.firstOrNull()?.takeIf{a->a.code.equals(q,true) || a.icao.equals(q,true)}
                                if(exact!=null)item{AirportChoice(exact,q){port(exact.code)}}
                                if(lines.isNotEmpty()) items(lines.take(if(ports.isEmpty())8 else 3)) { line ->
                                    FindLine(line.name,catalog.airlineCodes(line.code),brand=line.code,compact=true){
                                        number(line.code)
                                    }
                                }
                                items(ports.filterNot{it==exact}){a->AirportChoice(a,q){port(a.code)}}
                                if(local.isNotEmpty()) {
                                    item { SectionTitle(matched.rank?.title ?: if(matched.filtered)"Past flights" else "In your library") }
                                    items(local,key={it.key}) { f ->
                                        Box(Modifier.padding(bottom=8.dp)){ CompactFlight(f,matched.rank?.metric(f,prefs.kilometers).orEmpty()){ n.detail(f) } }
                                    }
                                }
                                if(detected==null && local.isEmpty() && ports.isEmpty() && lines.isEmpty() && cities.isEmpty()) item{
                                    Label(if(matched.filtered)"No past flights match. Try a different city, cabin or year."
                                        else "Enter a flight number like AA100 or a route like SFO JFK.")
                                }
                                if(!short)item { FindLine("Add manually",symbol=Icons.Rounded.EditCalendar){manual()} }
                                if(q.isNotBlank() && !matched.filtered && detected==null) {
                                    if(lines.isEmpty())item { FindLine("Request an airline",symbol=Icons.Rounded.ConnectingAirports){
                                        report(RequestForm(RequestKind.AIRLINE,name=q.trim()))
                                    }}
                                    if(ports.isEmpty())item { FindLine("Request an airport",symbol=Icons.Rounded.AddLocationAlt){
                                        report(RequestForm(RequestKind.AIRPORT,name=q.trim()))
                                    }}
                                }
                            }
                        }
                        Step.WHEEL -> Unit
                    }
                }
            }
            }
        }
        if(tabReady || tabs) androidx.compose.ui.layout.Layout(
            content={ BottomBar(searching=true,backdrop=glass){
                reset()
                restartInput++
            } },
            modifier=Modifier.align(Alignment.BottomCenter)
        ) { bar,limits ->
            val control=bar.single().measure(limits)
            layout(control.width,control.height) {
                if(tabs)control.placeRelativeWithLayer(0,0) {
                    alpha=tabArrival.value
                    translationY=(1f-tabArrival.value)*32.dp.toPx()
                }
            }
        }
    }
}
