package dev.airframe

import android.app.TimePickerDialog
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.draw.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.*

@Composable
fun SearchField(
    query: String,
    change: (String) -> Unit,
    hint: String,
    modifier: Modifier = Modifier,
    tag: String = "search-input",
) {
    OutlinedTextField(
        query,
        change,
        modifier.fillMaxWidth().testTag(tag),
        singleLine = true,
        leadingIcon = { Icon(Icons.Rounded.Search, null) },
        placeholder = {
            Text(hint, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        },
        trailingIcon =
            if (query.isNotEmpty()) {
                { IconButton({ change("") }) { Icon(Icons.Rounded.Cancel, "Clear") } }
            } else null,
        shape = RoundedCornerShape(18.dp),
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
        colors =
            OutlinedTextFieldDefaults.colors(
                unfocusedContainerColor = paper,
                focusedContainerColor = paper,
                unfocusedBorderColor = divider,
            ),
    )
}

@Composable
fun EditField(
    value: String,
    onChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    tag: String = label,
    caps: KeyboardCapitalization = KeyboardCapitalization.None,
    multiLine: Boolean = false,
) {
    OutlinedTextField(
        value,
        onChange,
        modifier.fillMaxWidth().testTag(tag),
        label = { Text(label, fontSize = 14.sp) },
        singleLine = !multiLine,
        minLines = if (multiLine) 3 else 1,
        maxLines = if (multiLine) 8 else 1,
        shape = RoundedCornerShape(15.dp),
        keyboardOptions = KeyboardOptions(capitalization = caps, autoCorrectEnabled = false),
        colors =
            OutlinedTextFieldDefaults.colors(
                unfocusedContainerColor = paper,
                focusedContainerColor = paper,
                unfocusedBorderColor = divider,
            ),
    )
}

private fun pickTime(
    context: android.content.Context,
    time: LocalTime,
    clock24: Boolean,
    select: (LocalTime) -> Unit,
) {
    TimePickerDialog(
            context,
            { _, hour, minute -> select(LocalTime.of(hour, minute)) },
            time.hour,
            time.minute,
            clock24,
        )
        .show()
}

/** Keep the first choice with its field. Nested horizontal scrolling can hide
 * every choice behind the keyboard on smaller phones. */
@Composable private fun <T> SuggestedEntries(value:String,rows:List<T>,icon:ImageVector,
        title:(T)->String,subtitle:(T)->String,choose:(T)->Unit) {
    val first=remember{BringIntoViewRequester()}
    val inset=WindowInsets.ime.getBottom(LocalDensity.current)
    val focus=LocalFocusManager.current
    val keyboard=LocalSoftwareKeyboardController.current
    var more by remember(value){mutableStateOf(false)}
    LaunchedEffect(value,inset){
        withFrameNanos{}
        first.bringIntoView()
    }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(15.dp)).background(paper)){
        rows.take(if(more)rows.size else 4).forEachIndexed {i,entry->
            if(i>0)Rule(48)
            Row(Modifier.fillMaxWidth().then(if(i==0)Modifier.bringIntoViewRequester(first) else Modifier)
                .clickable{
                    focus.clearFocus()
                    keyboard?.hide()
                    choose(entry)
                }.heightIn(min=48.dp).padding(horizontal=13.dp,vertical=8.dp),
                verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                Icon(icon,null,Modifier.size(21.dp),tint=tint)
                Column(Modifier.weight(1f)){
                    Text(title(entry),fontSize=16.sp,fontWeight=FontWeight.Medium,lineHeight=20.sp)
                    val detail=subtitle(entry)
                    if(detail.isNotBlank())Text(detail,fontSize=13.sp,color=secondary,lineHeight=17.sp)
                }
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight,null,Modifier.size(18.dp),tint=secondary)
            }
        }
        if(!more && rows.size>4)TextButton({more=true},Modifier.padding(start=8.dp)){
            Text("Show more matches")
        }
    }
}

@Composable
private fun PortField(label:String,value:String,clock:AirportMoment?,change:(String)->Unit) {
    val n=nav
    val index=n.repo.index
    val port=index[value.trim()]
    var focus by remember{mutableStateOf(false)}
    // A city can also begin with a valid airport code. Wait until editing
    // finishes before capitalizing a code so "Portland" stays intact.
    EditField(value,{change(it.take(72))},label.substringBefore(" ·")+" · Airport or code",
        Modifier.onFocusChanged{
            if(focus && !it.hasFocus && port!=null)change(value.trim().uppercase(Locale.US))
            focus=it.hasFocus
        },tag=label,caps=KeyboardCapitalization.Words)
    if(port!=null)Label(port.name+(clock?.let{" · "+it.label}?:""), Modifier.padding(start=4.dp))
    else if(value.isNotBlank()){
        val matches=remember(index,value){index.search(value.trim(),9)}
        if(matches.isEmpty())Label("Search by airport name, city or code.",color=secondary)
        else if(focus)SuggestedEntries(value,matches,Icons.Rounded.LocationOn,
            {it.code+" · "+it.city},{it.name}){change(it.code)}
    }
}

@Composable internal fun TimeChoice(
    kind:String, airport:Airport?, options:List<AirportMoment>, choice:AirportMoment?, change:(Long)->Unit,
) {
    if(airport==null || options.size==1)return
    if(options.isEmpty()) {
        val known=runCatching{ZoneId.of(airport.zoneName)}.isSuccess
        Text(if(known)"This time is skipped at ${airport.code} when the clocks change. Choose another time."
            else "Time zone unavailable for ${airport.code}. Check the airport.",
            color=red,fontSize=14.sp)
        return
    }
    Column(Modifier.fillMaxWidth().background(paper,RoundedCornerShape(15.dp)).padding(vertical=10.dp)) {
        Text("The clock repeats this hour at ${airport.code}. Choose the $kind time.",
            Modifier.padding(horizontal=14.dp),color=ink,fontSize=14.sp)
        options.forEachIndexed { index,item ->
            val selected=item==choice
            val name=if(index==0)"First" else "Second"
            Row(Modifier.fillMaxWidth().selectable(selected=selected,role=Role.RadioButton,onClick={change(item.at)})
                .heightIn(min=48.dp).padding(horizontal=14.dp,vertical=4.dp),
                verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(11.dp)) {
                RadioButton(selected,onClick=null,colors=RadioButtonDefaults.colors(selectedColor=tint))
                FitLine(name+" · "+item.label,15,if(selected)tint else ink,weight=FontWeight.Medium)
            }
        }
    }
}

@Composable
private fun TimeEntry(
    title: String,
    date: String,
    time: String,
    updateDate: (String) -> Unit,
    updateTime: (String) -> Unit,
    showClock:Boolean=true,
) {
    val context = LocalContext.current
    val clock24 = prefs.clock24
    val local = LocalDate.parse(date)
    val clock = LocalTime.parse(time)
    var calendar by remember {mutableStateOf(false)}
    if (calendar) TravelCalendarSheet(title,local,{ calendar=false }) {updateDate(it.toString())}
    Label(title)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Surface(
            { calendar=true },
            Modifier.weight(1.35f),
            shape = RoundedCornerShape(14.dp),
            color = paper,
        ) {
            Row(
                Modifier.padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                Icon(Icons.Rounded.CalendarMonth, "$title date", Modifier.size(18.dp), tint = tint)
                FitLine(local.format(DateTimeFormatter.ofPattern("MMM d, yyyy",Locale.US)),
                    15,ink,Modifier.weight(1f),FontWeight.Medium)
            }
        }
        if(showClock)Surface(
            { pickTime(context, clock, clock24) { updateTime(it.toString()) } },
            Modifier.weight(1f),
            shape = RoundedCornerShape(14.dp),
            color = paper,
        ) {
            Row(
                Modifier.padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                Icon(Icons.Rounded.Schedule, "$title time", Modifier.size(18.dp), tint = tint)
                FitLine(clock.format(DateTimeFormatter.ofPattern(if(clock24)"HH:mm" else "h:mm a",Locale.US)),
                    15,ink,Modifier.weight(1f),FontWeight.Medium)
            }
        }
    }
}

internal fun manualDepartureDay(selected:String,airport:Airport?,opened:Long):LocalDate {
    if(selected.isNotBlank())return LocalDate.parse(selected)
    return Instant.ofEpochMilli(opened).atZone(airport?.zone?:ZoneId.systemDefault()).toLocalDate().minusDays(1)
}

@Composable
fun ManualScreen(page:Page.Manual) {
    val n=nav
    val ui=state
    val cloud=ui.library.cloud
    val current=now
    // An untouched form starts yesterday in the departure airport's time
    // zone. Freeze the opening instant so crossing midnight cannot move it.
    val opened=rememberSaveable {current}
    val catalog=remember(cloud,n.repo.index){SearchCatalog(cloud,n.repo.index)}
    var syncEntry by rememberSaveable {mutableStateOf(ui.connected)}
    val manualId=rememberSaveable {java.util.UUID.randomUUID().toString()}
    var role by rememberSaveable {mutableIntStateOf(if(n.tab==Section.FRIENDS)1 else 0)}
    var code by rememberSaveable {mutableStateOf(page.number)}
    var from by rememberSaveable {mutableStateOf(page.from)}
    var to by rememberSaveable {mutableStateOf(page.to)}
    val a=n.repo.index[from.trim()]
    val b=n.repo.index[to.trim()]
    var selectedDeparture by rememberSaveable {mutableStateOf(page.date)}
    var selectedArrival by rememberSaveable {mutableStateOf("")}
    val day=remember(selectedDeparture,a,opened){manualDepartureDay(selectedDeparture,a,opened)}
    val depDate=day.toString()
    val arrDate=selectedArrival.ifBlank{depDate}
    var timed by rememberSaveable {mutableStateOf(day>=(a?.date(opened)?:LocalDate.now()))}
    var depTime by rememberSaveable {mutableStateOf("09:00")}
    var arrTime by rememberSaveable {mutableStateOf("16:30")}
    var seat by rememberSaveable {mutableStateOf("")}
    var note by rememberSaveable {mutableStateOf("")}
    var booking by rememberSaveable {mutableStateOf("")}
    var extras by rememberSaveable {mutableStateOf(false)}
    var fromGate by rememberSaveable {mutableStateOf("")}
    var toGate by rememberSaveable {mutableStateOf("")}
    var fromTerminal by rememberSaveable {mutableStateOf("")}
    var toTerminal by rememberSaveable {mutableStateOf("")}
    var cancelled by rememberSaveable {mutableStateOf(false)}
    var tail by rememberSaveable {mutableStateOf("")}
    var type by rememberSaveable {mutableStateOf("")}
    var requestModel by remember{mutableStateOf(false)}
    if(requestModel)FeedbackSheet(RequestForm(RequestKind.AIRCRAFT,name=type.trim())){requestModel=false}
    var writing by remember {mutableStateOf(false)}
    val toAccount=ui.connected && syncEntry && role==0
    val sample=prefs.sample
    val departures=remember(a,depDate,depTime,timed){if(timed)a?.clockChoices(depDate,depTime).orEmpty() else emptyList()}
    val arrivals=remember(b,arrDate,arrTime,timed){if(timed)b?.clockChoices(arrDate,arrTime).orEmpty() else emptyList()}
    var chosenDep by rememberSaveable(a,depDate,depTime,timed){mutableStateOf<Long?>(null)}
    var chosenArr by rememberSaveable(b,arrDate,arrTime,timed){mutableStateOf<Long?>(null)}
    val departure=departures.moment(chosenDep)
    val arrival=arrivals.moment(chosenArr)
    val start=if(timed)departure?.at else a?.let{day.departureMarker(it)}
    val end=arrival?.at
    val parsed=remember(code,catalog){catalog.detect(code) as? Lookup.Number}
    val number=parsed?.let{it.carrier+it.digits}?:code.trim()
    var chosen by rememberSaveable(stateSaver=aircraftTypeSaver){mutableStateOf<Equipment?>(null)}
    val directory=remember(cloud,chosen){AircraftDirectory(cloud,chosen)}
    val models=remember(type,directory){directory.search(type)}
    val model=remember(chosen,directory,type){
        chosen?.takeIf{it.model.equals(type,true)}?:directory.matching(type)
    }
    val error=when{
        a==null || b==null->null
        day.year<1900 -> "Choose a departure from 1900 onward."
        timed && ((start==null && departures.size>1) || (end==null && arrivals.size>1)) ->
            "Choose which time you mean for the repeated hour."
        start==null || timed && end==null -> "This local date or time doesn’t exist. Check the time zone change."
        !timed && day>=a.date(current) -> "Choose an earlier departure date or enter the times."
        timed && end!!<=start -> "Arrival must be after departure. Check the local dates and times."
        timed && end!!-start>48*HOUR -> "Arrival must be within 48 hours of departure."
        toAccount && timed && end!!>current -> "Use flight search for upcoming flights. Manual account entries are for past trips."
        toAccount && (cloud.airportIds[a.code].isNullOrBlank() || cloud.airportIds[b.code].isNullOrBlank()) ->
            "An airport isn’t in the synced directory. Refresh the account or save on this phone."
        toAccount && parsed!=null && cloud.carriers.filter{it.code==parsed.carrier}.map{it.id}.distinct().size!=1 ->
            "This airline isn’t in the synced directory. Check its code or leave the flight number blank."
        toAccount && type.isNotBlank() && model==null -> "Pick an aircraft from the list, or clear the aircraft field."
        else->null
    }
    val f=if(error==null && a!=null && b!=null && start!=null) {
        val raw=manualFlight(number,a,b,start,end,role==0,if(role==0)seat else "",note,
            parsed?.let{catalog.carrier(it.carrier)?.name}.orEmpty())
        raw.copy(
            dep=raw.dep.copy(gate=fromGate.trim(),terminal=fromTerminal.trim()),
            arr=raw.arr.copy(gate=toGate.trim(),terminal=toTerminal.trim()),
            ticket=raw.ticket.copy(booking=if(role==0)booking.trim() else ""),
            cancelled=cancelled,
            equipment=Equipment(model?.model?:type.trim(),tail.trim(),icao=model?.icao.orEmpty(),
                manufacturer=model?.manufacturer.orEmpty(),statsName=model?.statsName.orEmpty(),
                iata=model?.iata.orEmpty(),modelId=model?.modelId.orEmpty())
        )
    }else null
    val duplicate=f!=null && ui.library.visible.any{
        it.key==f.key || it.mine==f.mine && !it.sharedTraveler && it.sameManualEntry(f)
    }
    val enabled=f!=null && !duplicate && !writing && ui.library.pendingChanges.none{it.edit.id==manualId}
    val saveLabel=when{
        sample->"Save to sample trips"
        toAccount && !ui.online->"Add and sync when online"
        toAccount->"Add to Flighty"
        else->"Save on device"
    }
    fun save(){
        if(f!=null && !writing){
            writing=true
            val source=n.stack.last()
            n.run{
                try {
                    if(toAccount){
                        val request=f.copy(id=manualId,user="",ticket=Ticket())
                        n.repo.enqueue(FlightEdit(cloud.accountId,request,ChangeKind.MANUAL,ticket=f.ticket))
                    }else n.repo.modify{it.add(f)}
                    if(n.stack.last()==source){
                        val stored=if(toAccount)n.repo.ui.value.library.visible.firstOrNull{
                            it.user==cloud.accountId && it.id==manualId
                        }else f
                        n.home(if(!f.mine)Section.FRIENDS else if(!f.onTripList(current))Section.PASSPORT else Section.TRIPS)
                        stored?.let(n::detail)
                    }
                }finally{writing=false}
            }
        }
    }
    // The form can be long, especially with a keyboard and enlarged type.
    // Give Save a stable hit area independent of IME and scroll restoration.
    Column(Modifier.fillMaxSize().navigationBarsPadding().imePadding()) {
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(start=6.dp,end=15.dp,top=6.dp,bottom=8.dp),
            verticalAlignment=Alignment.CenterVertically) {
            IconButton({n.back()}){Icon(Icons.AutoMirrored.Rounded.ArrowBack,"Back")}
            Column(Modifier.weight(1f).padding(start=4.dp,end=6.dp)) {
                FitLine("Add manually",23,ink,weight=FontWeight.Bold,minimum=16)
                FitLine(when{
                    sample->"Sample trips"
                    toAccount && !ui.online->"Flighty · sync later"
                    toAccount->"Flighty · My Flights"
                    else->"This phone only"
                },14,secondary,weight=FontWeight.Medium)
            }
            Button({save()},Modifier.heightIn(min=44.dp).semantics{contentDescription=saveLabel},
                enabled=enabled,contentPadding=PaddingValues(horizontal=19.dp,vertical=7.dp)) {
                Text(if(toAccount)"Add" else "Save",fontSize=16.sp,fontWeight=FontWeight.Bold)
            }
        }
        // Keep the reason Save is disabled visible alongside that action,
        // including when the optional details extend below the keyboard.
        if(duplicate || error!=null)Text(error?:"This flight is already in the library.",
            Modifier.padding(start=18.dp,end=18.dp,bottom=10.dp),fontSize=14.sp,lineHeight=18.sp,
            color=if(duplicate)amber else red)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal=16.dp),
            verticalArrangement=Arrangement.spacedBy(13.dp)) {
            Switcher(listOf("My flight","Following"),role){role=it}
            if(ui.connected && role==0)SettingSwitch("Save to Flighty",syncEntry){syncEntry=it}
            PortField("From · IATA",from,departure){from=it}
            PortField("To · IATA",to,arrival){to=it}
            TimeEntry("Departure",depDate,depTime,{
                if(arrDate==depDate)selectedArrival=""
                selectedDeparture=it
            },{depTime=it},timed)
            if(timed) {
                TimeChoice("departure",a,departures,departure){chosenDep=it}
                TimeEntry("Arrival",arrDate,arrTime,{selectedArrival=it},{arrTime=it})
                TimeChoice("arrival",b,arrivals,arrival){chosenArr=it}
            }
            SettingSwitch("Include flight times",timed){timed=it}
            if(f!=null)Chip((if(timed)duration(f.end-f.start)+" · " else "")+milesText(f.miles),tint)
            Label(if(timed)"Use the local time at each airport."
                else "Only the route and departure date are required. Trips without times count toward distance and flights.")
            EditField(code,{code=it.uppercase(Locale.US).take(15)},"Flight number (optional)",
                tag="manual-number",caps=KeyboardCapitalization.Characters)
            if(parsed!=null)catalog.carrier(parsed.carrier)?.name?.let{Label(it)}
            if(role==0)EditField(seat,{seat=it.uppercase(Locale.US).take(10)},"Seat (optional)",tag="manual-seat")
            EditField(note,{note=it.take(4000)},"Notes (optional)",tag="manual-note",multiLine=true)
            TextButton({extras=!extras}){
                Icon(if(extras)Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,null)
                Text(if(extras)"Fewer details" else "More details")
            }
            if(extras){
                if(role==0)EditField(booking,{booking=it.uppercase(Locale.US).take(32)},
                    "Booking code",tag="manual-booking")
                @Composable fun stations(departure:Boolean) {
                    Label(if(departure)"Departure" else "Arrival")
                    Row(horizontalArrangement=Arrangement.spacedBy(9.dp)) {
                        EditField(if(departure)fromTerminal else toTerminal,{
                            if(departure)fromTerminal=it.take(28) else toTerminal=it.take(28)
                        },"Terminal",Modifier.weight(1f),tag=if(departure)"manual-from-terminal" else "manual-to-terminal")
                        EditField(if(departure)fromGate else toGate,{
                            if(departure)fromGate=it.uppercase(Locale.US).take(18) else toGate=it.uppercase(Locale.US).take(18)
                        },"Gate",Modifier.weight(1f),tag=if(departure)"manual-from-gate" else "manual-to-gate")
                    }
                }
                stations(true)
                stations(false)
                if(!toAccount || !directory.empty || type.isNotBlank()) {
                    var fieldFocused by remember{mutableStateOf(false)}
                    EditField(type,{chosen=null;type=it.take(64)},"Aircraft type",
                        Modifier.onFocusChanged{fieldFocused=it.hasFocus},tag="manual-type")
                    if(fieldFocused && models.isNotEmpty() && model==null) {
                        SuggestedEntries(type,models,Icons.Rounded.AirplanemodeActive,{it.model},
                            {e->listOf(e.icao,e.iata,e.manufacturer).filter{it.isNotBlank()}.distinct().joinToString(" · ")}){entry->
                            chosen=entry
                            type=entry.model
                        }
                    }
                }
                if(toAccount && model==null && (type.isNotBlank() || directory.empty))
                    TextButton({requestModel=true}){Text("Request an aircraft type")}
                EditField(tail,{tail=it.uppercase(Locale.US).trimStart().take(18)},"Tail number",tag="manual-tail")
                if(toAccount)RegistrationLookup(tail,day){chosen=it;type=it.model}
                SettingSwitch("Canceled flight",cancelled){cancelled=it}
            }
            if(toAccount && !timed)Label("Flighty will record a midnight departure and no arrival time.")
            Spacer(Modifier.height(30.dp))
        }
    }
}
