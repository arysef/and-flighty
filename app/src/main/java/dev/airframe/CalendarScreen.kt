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

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings as AndroidSettings
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.selection.selectable
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect

@Composable internal fun calendarSummary(config:CalendarConfig):String? {
    if(!config.active)return null
    val sync=nav.repo.calendars
    fun label()=when {
        !sync.permitted()->"Paused"
        config.exporting && !sync.permitted(true)->if(config.importing)"Read only" else "Paused"
        else->"On"
    }
    var value by remember(sync,config){mutableStateOf(label())}
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME){value=label()}
    return value
}

private enum class CalendarPick { Read,Write }

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun CalendarScreen() {
    val n=nav
    val config=prefs.calendars
    val context=LocalContext.current
    val sync=n.repo.calendars
    val result by sync.status.collectAsState()
    val connected=state.connected && !prefs.sample
    val scope=rememberCoroutineScope()
    var calendars by remember { mutableStateOf<List<TripCalendar>?>(null) }
    var picking by rememberSaveable { mutableStateOf<CalendarPick?>(null) }
    var requesting by rememberSaveable { mutableStateOf<CalendarPick?>(null) }
    var granted by remember {mutableStateOf(sync.permitted())}
    var writable by remember {mutableStateOf(sync.permitted(true))}
    var saving by remember {mutableStateOf(false)}
    var explanation by remember {mutableStateOf<String?>(null)}
    var confirmDeletions by remember {mutableStateOf(false)}
    var about by remember {mutableStateOf(false)}
    var review by remember(config,connected,granted){mutableStateOf(false)}
    fun readCalendars() {
        val read=sync.permitted()
        val write=sync.permitted(true)
        val changed=read!=granted || write!=writable
        granted=read
        writable=write
        if(changed) {
            // A permission dialog can pause and resume this screen without
            // stopping the activity or changing the calendar selection.
            explanation=null
            if(config.active)sync.onForeground()
        }
        if(!read){calendars=null;return}
        scope.launch {
            calendars=try {withContext(Dispatchers.IO){sync.lists()}}
                catch(e:CancellationException){throw e}
                catch(_:Exception){explanation="Android couldn’t read calendars. Check calendar permissions.";null}
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME){readCalendars()}
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val target=requesting
        requesting=null
        if(target!=null && sync.permitted(target==CalendarPick.Write)){
            readCalendars()
            picking=target
            explanation=null
        } else explanation="Allow calendar access in Android Settings to use sync. Your saved flights are still available."
    }
    fun choose(target:CalendarPick){
        if(!connected){n.message("Connect Flighty to use calendar sync.");return}
        val write=target==CalendarPick.Write
        if(sync.permitted(write)){readCalendars();picking=target;explanation=null}
        else {
            requesting=target
            permission.launch(if(write)arrayOf(Manifest.permission.READ_CALENDAR,Manifest.permission.WRITE_CALENDAR)
                else arrayOf(Manifest.permission.READ_CALENDAR))
        }
    }
    fun update(change:(CalendarConfig)->CalendarConfig){
        n.run{
            saving=true
            try{n.repo.settings{it.copy(calendars=change(it.calendars))}}
            finally{saving=false}
        }
    }
    fun title(refs:Set<CalendarRef>):String = when {
        refs.isEmpty()->"Select"
        !granted->"Access needed"
        refs.size>1->"${refs.size} calendars"
        calendars==null->""
        else->calendars?.firstOrNull{it.ref==refs.first()}?.name?:"Unavailable"
    }
    PageColumn("Calendar Sync",action={
        IconButton({about=true}){Icon(Icons.AutoMirrored.Rounded.HelpOutline,"Calendar help")}
    }){
        Text("Add flights from your calendar",fontSize=24.sp,lineHeight=28.sp,
            fontWeight=FontWeight.Medium,letterSpacing=(-.46).sp)
        Text("Import bookings automatically and keep your calendar up to date with gates and flight times.",
            color=secondary,fontSize=17.sp,lineHeight=23.sp)
        if(!connected)Line(Icons.Rounded.Link,"Connect Flighty","Use your own profile for calendar sync"){n.go(Page.Settings)}
        if(connected && config.active && (!granted || config.exporting && !writable)) {
            val reason=when {
                !granted -> "Calendar sync is paused. Allow Calendar in Permissions to resume."
                config.importing -> "Export is paused. You can still import flights."
                else -> "Export is paused. Allow Calendar in Permissions to resume."
            }
            Spacer(Modifier.height(8.dp))
            SheetCard {
                Line(Icons.Rounded.LockOpen,"Open Android Settings",reason,color=amber) {
                    val app=Uri.fromParts("package",context.packageName,null)
                    runCatching{context.startActivity(Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS,app))}
                        .onFailure{n.message("Open Settings → Apps → Airframe → Permissions.")}
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        SheetCard {
            SettingSwitch("Import Flights",config.importFlights,connected && !saving) {
                if(it)choose(CalendarPick.Read) else update {cfg->cfg.copy(importFlights=false,syncDeletions=false)}
            }
            Rule()
            Line(Icons.Rounded.CalendarMonth,"Choose Calendars",title(config.sources),
                value=if(!config.importing)null else if(config.includePastImports)"All dates" else "Upcoming",
                color=ink){choose(CalendarPick.Read)}
            Rule()
            Line(Icons.Rounded.DeleteOutline,"Sync Deletions",value=if(config.syncDeletions)"On" else "Off",
                color=if(config.importing)ink else secondary){
                if(config.syncDeletions)update{it.copy(syncDeletions=false)}
                else if(config.importing)confirmDeletions=true
                else n.message("Choose an import calendar first.")
            }
        }
        Label("For Gmail bookings, choose the calendar where Google adds your flights. Android may delay background checks to save battery.")
        if(config.importing)Label("Removing a calendar event keeps your flight unless Sync Deletions is on.")
        Spacer(Modifier.height(3.dp))
        SheetCard {
            SettingSwitch("Export Flights",config.exportFlights,connected && !saving){
                if(it)choose(CalendarPick.Write) else update{cfg->cfg.copy(exportFlights=false)}
            }
            Rule()
            Line(Icons.Rounded.Event,"Choose Calendar",title(setOfNotNull(config.target)),color=ink){choose(CalendarPick.Write)}
            if(config.exporting){
                Rule()
                SettingSwitch("Friends’ Flights",config.includeFriends,!saving){on->update{it.copy(includeFriends=on)}}
                Rule()
                SettingSwitch("Seat and booking code",config.reservations,!saving){on->update{it.copy(reservations=on)}}
                Rule()
                SettingSwitch("Include past flights",config.history,!saving){on->update{it.copy(history=on)}}
            }
        }
        if(config.exporting)Label("Friends’ events leave you free. People with access to the calendar can see exported details. Stopping export keeps existing events.")
        if(config.active) {
            val clock24=prefs.clock24
            val library=state.library
            val last=remember(library,config,connected,granted) {
                if(connected && granted)library.latestCalendarImport(config) else null
            }
            fun stamp(at:Long):String {
                val time=Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault())
                val date=if(time.year==LocalDate.now().year)"MMM d" else "MMM d, yyyy"
                return time.format(DateTimeFormatter.ofPattern(date+if(clock24)", HH:mm" else ", h:mm\u00a0a",Locale.US))
            }
            val whenText=if(result.time>0)stamp(result.time) else ""
            SectionTitle("Calendar activity")
            SheetCard {
                val detail=when {
                    result.error!=null->result.error
                    !granted->"Calendar permission needed"
                    result.time==0L->"Automatic checks are enabled"
                    else -> listOfNotNull(whenText,
                        if(config.importing)"${result.linked} matched" else null,
                        if(config.exporting)"${result.exported} exported" else null).joinToString(" · ")
                }
                Line(Icons.Rounded.Sync,if(result.busy)"Checking calendars" else "Sync now",detail) {
                    if(!granted || config.exporting && !writable)choose(if(config.exporting)CalendarPick.Write else CalendarPick.Read)
                    else if(!result.busy)scope.launch{sync.sync(retry=true)}
                }
                if(last!=null) {
                    Rule(52)
                    val f=last.flight
                    Line(Icons.Rounded.Flight,"Last import · ${f.code}",
                        "${f.from.code} → ${f.to.code} · ${stamp(last.time)}"){n.detail(f)}
                }
                if(granted && connected && config.importing && result.unmatched.isNotEmpty()) {
                    Rule(52)
                    Line(Icons.Rounded.Search,"Review possible flights",value=result.unmatched.size.toString()){review=true}
                }
            }
            if(result.waiting>0)Label(if(result.waiting==1)"1 flight is waiting for another check."
                else "${result.waiting} flights are waiting for another check.")
            if(result.conflicts>0)Label("${result.conflicts} items were left unchanged. An event or a flight was edited separately.")
        }
        explanation?.let{Text(it,color=amber,fontSize=15.sp)}
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(17.dp)).background(jade.copy(.105f)).padding(15.dp),
            verticalAlignment=Alignment.Top,horizontalArrangement=Arrangement.spacedBy(10.dp)){
            Icon(Icons.Rounded.Shield,null,Modifier.size(20.dp),tint=jade)
            Text("Airframe reads only calendars you select. Flight searches send the airline, number and date to Flighty. Event text stays on this phone.",
                color=jade,fontSize=14.sp,lineHeight=19.sp)
        }
    }
    if(confirmDeletions)AlertDialog(onDismissRequest={confirmDeletions=false},
        title={Text("Remove flights when calendar events disappear?")},
        text={Text("Only upcoming flights added by this phone from the selected calendars qualify. A second check after 15 minutes must confirm deletion. Flights with edited tickets or departure plans stay in your account.")},
        confirmButton={TextButton({confirmDeletions=false;update{it.copy(syncDeletions=true)}}){Text("Sync deletions",color=red)}},
        dismissButton={TextButton({confirmDeletions=false}){Text("Keep flights")}})
    if(about)AlertDialog(onDismissRequest={about=false},title={Text("How calendar sync works")},
        text={Text("Choose a calendar on this phone. Airframe checks it when the app opens and asks Android to check after calendar changes. A backup check runs about every 15 minutes. Android can delay both.\n\nA flight number and departure airport give the best matches. Check uncertain flights in Review. Crew duty and deadhead labels mark new trips as Crew.")},
        confirmButton={TextButton({about=false}){Text("Done")}})
    if(review) {
        val issues=result.unmatched
        if(issues.isEmpty())LaunchedEffect(Unit){review=false}
        else BookingReviewSheet(issues,{review=false}) {item->
            review=false
            // If a leg lacks a reliable clock, open the calendar near
            // the trip. Wait for an explicit date before querying a schedule.
            n.go(Page.CalendarSearch(item.code,item.day.toString(),confirmDate=item.leg?.hasTime==false))
        }
    }
    picking?.let{mode->
        val writing=mode==CalendarPick.Write
        var selected by remember(mode){mutableStateOf(if(writing)setOfNotNull(config.target) else config.sources)}
        val options=calendars?.filter{it.writable || !writing}
        var past by rememberSaveable(mode){mutableStateOf(config.sources.isNotEmpty() && config.includePastImports)}
        val confirmed=selected.filterTo(mutableSetOf()){s->options?.any{it.ref==s}==true}
        var inspection by remember(mode,confirmed){mutableStateOf<ImportPreview?>(null)}
        var failed by remember(mode,confirmed){mutableStateOf(false)}
        var attempt by remember{mutableIntStateOf(0)}
        LaunchedEffect(mode,confirmed,attempt){
            if(!writing && confirmed.isNotEmpty()){
                failed=false
                delay(160)
                try{ inspection=sync.preview(confirmed) }
                catch(e:CancellationException){throw e}
                catch(_:Exception){failed=true}
            }
        }
        AppBottomSheet(onDismissRequest={picking=null},modifier=Modifier.statusBarsPadding(),containerColor=canvas,
            sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true)) {
            val short=with(LocalDensity.current){
                LocalWindowInfo.current.containerSize.height.toDp()<430.dp+134.dp*(fontScale-1f).coerceAtLeast(0f)
            }
            val resultPreview=inspection
            val showResult=!writing && confirmed.isNotEmpty()
            val action=if(writing)"Start export" else if(config.importing)"Save changes" else "Start import"
            val resultLabel=resultPreview?.let{bookingHeadline(it.total(past))}
            val fullLabel=if(short && showResult && resultLabel!=null)"$action · $resultLabel" else action
            Column(Modifier.padding(horizontal=18.dp).navigationBarsPadding().padding(bottom=14.dp),
                verticalArrangement=Arrangement.spacedBy(if(short)4.dp else 11.dp)) {
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                    Text(if(writing)"Export to" else "Import from",Modifier.weight(1f),
                        fontSize=23.sp,fontWeight=FontWeight.Bold,letterSpacing=(-.42).sp)
                    TextButton({picking=null}){Text("Cancel")}
                }
                LazyColumn(Modifier.fillMaxWidth().weight(1f,fill=false).testTag("calendar-list")){
                    item {
                        Label(if(writing)"Select a private calendar for reservation details."
                            else "Select the calendar where new bookings appear. Only the airline, flight number and date are used to check schedules.")
                        if(options!=null && options.isEmpty())Text(if(writing)"No writable calendars on this phone."
                            else "No synced calendars on this phone. Turn on sync for a calendar in Android settings.")
                    }
                    items(options.orEmpty(),key={it.ref.id}){cal->
                        val on=cal.ref in selected
                        val toggle=if(writing)Modifier.selectable(on,role=Role.RadioButton){selected=setOf(cal.ref)}
                            else Modifier.toggleable(on,role=Role.Checkbox){checked->
                                selected=if(checked)selected+cal.ref else selected-cal.ref
                            }
                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(13.dp)).then(toggle)
                            .padding(horizontal=6.dp,vertical=13.dp),
                            horizontalArrangement=Arrangement.spacedBy(11.dp),verticalAlignment=Alignment.CenterVertically){
                            Box(Modifier.size(15.dp).background(Color(cal.color),CircleShape))
                            Column(Modifier.weight(1f)){
                                Text(cal.name,fontWeight=FontWeight.Medium)
                                if(cal.name!=cal.ref.account)Label(cal.ref.account)
                            }
                            Icon(if(on)Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                                null,Modifier.size(22.dp),tint=if(on)tint else secondary.copy(.6f))
                        }
                    }
                    if(!writing)item {
                        SheetCard {SettingSwitch("Include past flights",past){past=it}}
                        if(short && showResult)BookingPreview(resultPreview,past,failed){attempt++}
                    }
                }
                if(!short && showResult)BookingPreview(resultPreview,past,failed){attempt++}
                Action(fullLabel,confirmed.isNotEmpty() && !saving && (writing || resultPreview!=null)){
                    picking=null
                    update { old->if(writing)old.copy(exportFlights=true,target=confirmed.single())
                        else old.copy(importFlights=true,sources=confirmed,includePastImports=past,
                            syncDeletions=old.syncDeletions && confirmed==old.sources) }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun BookingReviewSheet(items:List<BookingReview>,dismiss:()->Unit,choose:(BookingReview)->Unit){
    val repo=nav.repo
    val use24=prefs.clock24
    val today=LocalDate.now()
    val day=remember{DateTimeFormatter.ofPattern("EEE, MMM d",Locale.US)}
    val year=remember{DateTimeFormatter.ofPattern("MMM d, yyyy",Locale.US)}
    val time=remember(use24){DateTimeFormatter.ofPattern(if(use24)"HH:mm z" else "h:mm a z",Locale.US)}
    AppBottomSheet(onDismissRequest=dismiss,modifier=Modifier.statusBarsPadding(),containerColor=canvas,
        sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true)) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal=16.dp)) {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Text("Review flights",Modifier.weight(1f),fontSize=25.sp,lineHeight=28.sp,
                    fontWeight=FontWeight.Bold,letterSpacing=(-.5).sp)
                IconButton(dismiss,Modifier.size(42.dp)) {
                    Box(Modifier.size(30.dp).background(secondary.copy(.13f),CircleShape),contentAlignment=Alignment.Center){
                        Icon(Icons.Rounded.Close,"Close flight review",Modifier.size(18.dp))
                    }
                }
            }
            val group=items.all{it.issue==BookingIssue.ITINERARY}
            Text(if(group)"Check each leg before adding it to My Flights."
                else "Select a booking to check its schedule.",Modifier.padding(top=2.dp,bottom=15.dp),
                color=secondary,fontSize=15.sp,lineHeight=20.sp)
            LazyColumn(Modifier.fillMaxWidth().weight(1f,fill=false).testTag("booking-review"),
                contentPadding=PaddingValues(bottom=16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                items(items){item->
                    val from=repo.index[item.from]
                    val date=item.day.format(if(today.year==item.day.year)day else year)
                    val leg=item.leg
                    val unknown=leg?.hasTime==false
                    val part=leg?.takeIf{it.total>1}?.let{"Leg "+it.number+" of "+it.total}
                    val local=from?.takeUnless{unknown}?.let{time.format(Instant.ofEpochMilli(item.at).atZone(it.zone)).replace(' ','\u00a0')}
                    val route=when {
                        item.from.isNotBlank() && item.to.isNotBlank()->"${item.from} → ${item.to}"
                        item.from.isNotBlank()->"From ${item.from}"
                        item.to.isNotBlank()->"To ${item.to}"
                        else->null
                    }
                    val (symbol,reason)=when(item.issue){
                        BookingIssue.MISSING->Icons.Rounded.Schedule to
                            if(item.at<=now)"No schedule found." else "No schedule yet. Airframe will check again."
                        BookingIssue.MULTIPLE->Icons.Rounded.ConnectingAirports to "More than one flight matches."
                        BookingIssue.TIME_OR_ROUTE->Icons.Rounded.Route to "Check the time and route."
                        BookingIssue.AIRLINE->Icons.Rounded.SearchOff to "Check the airline code."
                        BookingIssue.REVIEW->Icons.Rounded.FlightTakeoff to "Confirm this is a flight."
                        BookingIssue.ITINERARY->Icons.Rounded.ConnectingAirports to when {
                            unknown -> "Choose departure date"
                            part!=null -> "$part · Check schedule"
                            else -> "Check this leg’s schedule"
                        }
                    }
                    val accent=if(item.issue==BookingIssue.MISSING)tint else amber
                    SheetCard(click={choose(item)}) {
                        Row(Modifier.padding(start=15.dp,end=11.dp,top=14.dp,bottom=14.dp),
                            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
                            Box(Modifier.size(37.dp).background(accent.copy(.125f),CircleShape),
                                contentAlignment=Alignment.Center){
                                Icon(symbol,null,tint=accent,modifier=Modifier.size(21.dp))
                            }
                            Column(Modifier.weight(1f)){
                                Text(listOfNotNull(item.code,route).joinToString(" · "),
                                    fontSize=17.sp,lineHeight=21.sp,fontWeight=FontWeight.SemiBold)
                                val timing=if(unknown)part?:"Part of an itinerary" else listOfNotNull(date,local).joinToString(", ")
                                Text(timing,color=secondary,
                                    fontSize=14.sp,lineHeight=19.sp,modifier=Modifier.padding(top=2.dp))
                                Text(reason,Modifier.padding(top=5.dp),fontSize=14.sp,lineHeight=18.sp,color=accent)
                            }
                            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight,null,tint=secondary,modifier=Modifier.size(19.dp))
                        }
                    }
                }
            }
        }
    }
}

private fun bookingHeadline(total:Int)=when(total){
    0->"Ready for new bookings"
    1->"1 flight recognized"
    else->"$total flights recognized"
}

@Composable private fun BookingPreview(summary:ImportPreview?,past:Boolean,failed:Boolean,retry:()->Unit){
    Column(Modifier.fillMaxWidth().semantics{liveRegion=LiveRegionMode.Polite}
        .padding(horizontal=4.dp,vertical=3.dp),verticalArrangement=Arrangement.spacedBy(3.dp)){
        if(failed) {
            Label("Couldn’t read the selection. Check calendar access.",color=amber)
            TextButton(retry){Text("Try again")}
        } else if(summary==null)Label("Checking this phone…")
        else {
            val total=summary.total(past)
            val saved=summary.saved(past)
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(7.dp)){
                Icon(if(total==0)Icons.Rounded.AutoAwesome else Icons.Rounded.FlightTakeoff,
                    null,Modifier.size(19.dp),tint=tint)
                Text(bookingHeadline(total),color=ink,fontWeight=FontWeight.SemiBold,fontSize=16.sp,lineHeight=20.sp)
            }
            Label(when{
                total==0&&!past && summary.previous>0->"Only new and upcoming flights will be added."
                total==0->"No matching events yet. New bookings will be checked automatically."
                saved==total->if(total==1)"Already in Airframe" else "All flights already saved"
                saved==0->"Confirmed matches will appear in My Flights."
                else->"$saved already saved · "+(total-saved)+" to check"
            })
            if(!past && summary.previous>0)
                Label(if(summary.previous==1)"1 past flight excluded" else "${summary.previous} past flights excluded")
        }
    }
}
