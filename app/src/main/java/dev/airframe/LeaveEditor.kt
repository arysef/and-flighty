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

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

private fun Flight.defaultPlan(cloud:Boolean,local:LocalLeavePlan?):PlanOptions {
    val suggested=if(from.country==to.country)7200L else 10800L
    val stop=from.pos?.let{PlanPlace(it.lat,it.lon,from.name,from.zoneName,from.country,1,2)}
    return leavePlan?.inputs ?: PlanOptions(
        mode=if(cloud && local==null)3 else 2,travelSeconds=(local?.travel ?:60)*60L,
        airportSeconds=local?.airport?.times(60L) ?:suggested,bufferSeconds=(local?.margin ?:0)*60L,
        activities=local?.activities.orEmpty(),destination=stop,traffic=cloud && local==null,reminders=cloud)
}

private class PlanDraft(val original:Flight,initial:PlanOptions) {
    var options by mutableStateOf(initial)
    var estimate by mutableStateOf(original.leavePlan?.traffic)
    var estimateFor by mutableStateOf<PlanOptions?>(initial)
    var error by mutableStateOf("")
    var working by mutableStateOf(false)
    var writing by mutableStateOf(false)
    var pick by mutableStateOf(false)
    var buffer by mutableStateOf(false)
    var adding by mutableStateOf(false)
    var deleting by mutableStateOf(false)
    var lastActivities=initial.activities
    fun change(next:PlanOptions){
        error=""
        options=next
    }
    fun toggleItems(){
        if(options.itemized) {
            lastActivities=options.activities
            change(options.copy(activities=emptyList()))
        }else change(options.copy(activities=lastActivities.ifEmpty{
            listOf(AirportActivity(3,1800),AirportActivity(6,1800))
        }))
    }
    fun remove(kind:Int) {
        val remaining=options.activities.filterNot{it.kind==kind}
        if(remaining.isEmpty())lastActivities=emptyList()
        change(options.copy(activities=remaining))
    }
    val usableEstimate get()=estimate.takeIf {
        options.sameAs(estimateFor) || options.copy(traffic=estimateFor?.traffic?:false,
            reminders=estimateFor?.reminders?:false).sameAs(estimateFor)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun LeaveEditor(f:Flight,close:()->Unit) {
    val n=nav
    val ui=state
    val lib=ui.library
    val remote=ui.connected && !ui.settings.sample && f.user==lib.cloud.accountId && f.mine &&
        f.recordId.isNotBlank() && !f.manual && !f.archived && !f.cancelled
    val local=lib.localPlans[f.key]
    val draft=remember(f.key){PlanDraft(f,f.defaultPlan(remote,local))}
    val original=draft.original
    val existing=original.leavePlan
    val options=draft.options
    val suggested=if(f.from.country==f.to.country)7200L else 10800L
    val changeable=existing?.collision!=true && (existing==null || existing.inputs.valid()) &&
        (existing!=null || !remote || original.leaveAt==null || local!=null)
    val originalEstimate=existing!=null && options.sameAs(existing.inputs)
    val display=if(originalEstimate)f.leavePlan?.displayed ?: options.leave(f,draft.usableEstimate)
        else options.leave(f,draft.usableEstimate)
    val enabled=changeable && options.valid() && display!=null && !draft.writing &&
        !draft.working && (!options.drive || remote)
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    val initial=rememberModalBottomSheetState(skipPartiallyExpanded=true)
    val scroll=rememberScrollState()
    var holidays by remember(f.id){mutableStateOf(emptyList<PlanHoliday>())}
    LaunchedEffect(f.id,remote,ui.online){
        if(remote && ui.online)try {
            holidays=n.repo.holidays(f).filter {it.date==f.travelDate}
        }catch(e:CancellationException){throw e}catch(_:Exception){}
    }
    val estimate:()->Unit={
        if(!draft.working && remote && options.valid()){
            draft.working=true
            draft.error=""
            scope.launch{
                try{
                    val updated=n.repo.travelEstimate(f,options)
                    draft.estimate=updated
                    draft.estimateFor=options
                }catch(e:CancellationException){throw e}catch(e:Exception){
                    draft.error=when(e) {
                        is PlanEstimateProblem->e.text
                        is AccessProblem->when(e.status) {
                            204->"No drive time available for this route. Try a street address or manual travel time."
                            400,422->"Flighty couldn’t use these route details (${e.status}). Try a different starting point."
                            404->"Driving estimates aren’t available for this flight."
                            null->e.reason.text
                            else->"Driving estimates are unavailable (${e.status}). Try again later."
                        }
                        else->"No driving estimate for this trip. Try a different start or enter a travel time."
                    }
                }finally{draft.working=false}
            }
        }
    }
    fun save(delete:Boolean=false) {
        if(draft.writing || (!delete && !enabled))return
        draft.writing=true
        val value=if(options.drive)options else options.copy(origin=null,destination=null,traffic=false)
        val serverWrite=remote && (!delete || existing!=null)
        scope.launch {
            try {
                if(serverWrite) {
                    val id=existing?.id ?:java.util.UUID.randomUUID().toString()
                    val payload=PlanMutation(id,if(delete)null else value,if(delete)null else draft.usableEstimate)
                    n.repo.enqueue(FlightEdit(lib.cloud.accountId,original,ChangeKind.LEAVE,plan=payload))
                } else n.repo.modify {l->
                    if(l.visible.none{it.key==f.key})throw AccessProblem(AccessProblem.Reason.CONFLICT)
                    val plan=LocalLeavePlan((value.travelSeconds/60).toInt(),(value.allowance/60).toInt(),
                        (value.bufferSeconds/60).toInt(),value.activities)
                    l.copy(localPlans=if(delete) l.localPlans-f.key else l.localPlans+(f.key to plan))
                }
                close()
            }catch(e:CancellationException){throw e}catch(e:Exception){
                draft.error=(e as? AccessProblem)?.reason?.text ?:"Couldn’t save the plan on this phone."
                scroll.animateScrollTo(0)
            }finally{draft.writing=false}
        }
    }
    fun dismiss(){if(draft.pick)draft.pick=false else if(!draft.writing)close()}
    val topGap=WindowInsets.statusBars.asPaddingValues().calculateTopPadding()+12.dp
    AppBottomSheet(onDismissRequest=close,modifier=Modifier.padding(top=topGap),
        sheetState=initial,dragHandle=null,containerColor=canvas) {
        BackHandler(draft.pick){draft.pick=false}
        Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
            if(draft.pick) StartingPoint({origin->
                draft.change(options.copy(origin=origin))
                draft.pick=false
            },{draft.pick=false})
            else {
                Row(Modifier.fillMaxWidth().padding(horizontal=11.dp,vertical=15.dp),
                    verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                    RoundIcon(Icons.Rounded.Close,"Close plan",{dismiss()},size=40,fill=divider,fg=ink)
                    Column(Modifier.weight(1f)){
                        Text("Plan When to Leave",fontSize=18.sp,fontWeight=FontWeight.Bold,lineHeight=21.sp,
                            letterSpacing=(-.35).sp)
                        Text(f.from.code+" → "+f.destination.code+" · "+f.from.format(f.originalStart,"EEE, MMM d")
                            .uppercase(Locale.getDefault()),fontSize=13.sp,fontWeight=FontWeight.Medium,color=secondary)
                    }
                    IconButton({save()},Modifier.size(42.dp).background(if(enabled)tint else divider,CircleShape),
                        enabled=enabled) {
                        Icon(Icons.Rounded.Check,if(remote)"Save plan to Flighty" else "Save plan on this phone",
                            tint=if(enabled)Color.White else secondary)
                    }
                }
                BoxWithConstraints(Modifier.fillMaxWidth().weight(1f,fill=false)) {
                    val rail=(maxWidth*.329f).coerceIn(94.dp,145.dp)
                    Column(Modifier.fillMaxWidth().verticalScroll(scroll).testTag("leave-timeline")
                        .padding(start=15.dp,end=15.dp,top=13.dp,bottom=26.dp),
                        verticalArrangement=Arrangement.spacedBy(11.dp)) {
                        if(!changeable)Text("This saved plan has details that this version cannot safely change.",color=amber)
                        if(draft.error.isNotBlank())Text(draft.error,color=amber,fontSize=15.sp)
                        PlanTimeRow(f,display,"Leave",rail){
                            if(remote)TravelModeControl(options.drive){drive->
                                val target=options.destination ?: f.defaultPlan(true,null).destination ?:
                                    f.from.pos?.let{PlanPlace(it.lat,it.lon,f.from.name,f.from.zoneName,f.from.country,1,2)}
                                draft.change(options.copy(mode=if(drive)3 else 2,traffic=drive && options.traffic,
                                    destination=target,travelSeconds=options.travelSeconds.takeIf{it>0}?:3600L))
                            }
                        }
                        val indent=Modifier.padding(start=rail)
                        if(options.drive) DriveCard(draft,indent,estimate,ui.online)
                        else TimeBlock("Travel",Icons.Rounded.Route,options.travelSeconds,{
                            draft.change(options.copy(travelSeconds=it,mode=2))
                        },indent,limit=720){
                            Text("To the Airport",fontSize=15.sp,lineHeight=19.sp,color=secondary)
                        }
                        if(options.bufferSeconds>0) TimeBlock("Extra time",Icons.Rounded.MoreTime,options.bufferSeconds,
                            {draft.change(options.copy(bufferSeconds=it))},indent,compact=true,limit=240,
                            remove={draft.change(options.copy(bufferSeconds=0L))})
                        PlanTimeRow(f,options.target(f),"Arrive",rail,Modifier.padding(top=12.dp)){
                            RoundIcon(if(options.itemized)Icons.Rounded.Add else Icons.Rounded.ViewAgenda,
                                if(options.itemized)"Add airport activity" else "Itemize airport time",
                                {if(options.itemized)draft.adding=true else draft.toggleItems()},size=37,fill=divider,fg=ink)
                        }
                        Text(f.from.name+f.dep.terminal.takeIf{it.isNotBlank()}?.let{" · Terminal "+it}.orEmpty(),
                            indent,color=secondary,fontSize=16.sp,lineHeight=22.sp)
                        for(day in holidays) Text(day.name+if(day.observed)" (observed)" else "",
                            indent,color=amber,fontWeight=FontWeight.SemiBold,fontSize=14.sp)
                        AirportBlocks(draft,indent,suggested)
                        PlanTimeRow(f,f.originalStart,"Scheduled departure",rail,Modifier.padding(top=11.dp))
                        if(f.start<f.originalStart)
                            Text("This plan uses the earlier expected departure.",indent,color=amber,fontSize=14.sp)
                        PlanFooter(draft,f,remote,local!=null,enabled,ctx,n,{save()})
                    }
                }
            }
        }
    }
    if(draft.buffer)DurationPicker("Extra time",options.bufferSeconds,0,240,
        save={draft.change(options.copy(bufferSeconds=it));draft.buffer=false},cancel={draft.buffer=false})
    if(draft.adding)ActivityPicker(draft)
    if(draft.deleting)AlertDialog(onDismissRequest={draft.deleting=false},title={Text("Remove this plan?")},
        text={Text(if(remote && existing!=null)"The departure plan will be removed from Flighty on your devices."
            else "This removes the departure plan from this phone.")},
        confirmButton={TextButton({draft.deleting=false;save(true)}){Text("Remove",color=red)}},
        dismissButton={TextButton({draft.deleting=false}){Text("Cancel")}})
}

@Composable private fun AirportBlocks(draft:PlanDraft,modifier:Modifier,suggested:Long) {
    val options=draft.options
    val total=options.allowance
    @Composable fun Hint() {
        val suggestedText=planDuration(suggested)
        val gap=when{
            total<suggested->"Shorter than suggested $suggestedText"
            total>suggested->"Longer than suggested $suggestedText"
            suggested==7200L->"Matches suggestion for domestic flights"
            else->"Matches suggestion for international flights"
        }
        Text(gap,color=when{total<suggested->amber;total==suggested->jade;else->secondary},
            fontSize=15.sp,lineHeight=20.sp)
    }
    if(!options.itemized)TimeBlock("Airport",Icons.Rounded.LocalAirport,total,
        {draft.change(options.copy(airportSeconds=it))},modifier,limit=720){Hint()}
    else {
        for(activity in options.activities) key(activity.kind){
            TimeBlock(airportActivities[activity.kind]?:"Other",airportTaskIcon(activity.kind),activity.seconds,
                {seconds->draft.change(options.copy(activities=options.activities.map {
                    if(it.kind==activity.kind)it.copy(seconds=seconds) else it
                }))},modifier,compact=true,limit=240,remove={draft.remove(activity.kind)})
        }
        Column(modifier,verticalArrangement=Arrangement.spacedBy(5.dp)){
            Text("Airport Time  "+planDuration(total),fontWeight=FontWeight.SemiBold,
                fontSize=17.sp,lineHeight=21.sp)
            Hint()
            TextButton({draft.toggleItems()}) {Text("Use a single block")}
        }
    }
}

@Composable private fun ActivityPicker(draft:PlanDraft){
    val options=draft.options
    Dialog(onDismissRequest={draft.adding=false},properties=DialogProperties(usePlatformDefaultWidth=false)){
        Column(Modifier.widthIn(max=420.dp).fillMaxWidth().padding(18.dp).clip(RoundedCornerShape(24.dp))
            .background(canvas).verticalScroll(rememberScrollState()).padding(14.dp)){
            Row(verticalAlignment=Alignment.CenterVertically) {
                Text("Select Activities",Modifier.weight(1f).padding(start=9.dp),fontSize=21.sp,fontWeight=FontWeight.Bold)
                IconButton({draft.adding=false}){Icon(Icons.Rounded.Close,"Close activities")}
            }
            for((kind,title)in airportActivities){
                val selected=options.activities.any{it.kind==kind}
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable {
                    if(selected)draft.remove(kind) else {
                        val sequence=airportActivities.keys.toList()
                        val rows=(options.activities+AirportActivity(kind,if(kind==8)3600 else 1800))
                            .sortedBy {sequence.indexOf(it.kind)}
                        draft.change(options.copy(activities=rows))
                    }
                    draft.adding=false
                }.padding(horizontal=11.dp,vertical=14.dp),verticalAlignment=Alignment.CenterVertically,
                    horizontalArrangement=Arrangement.spacedBy(12.dp)){
                    Icon(airportTaskIcon(kind),null,Modifier.size(23.dp))
                    Text(title,Modifier.weight(1f),fontSize=16.sp)
                    Icon(if(selected)Icons.Rounded.CheckCircle else Icons.Rounded.AddCircle,
                        if(selected)"Remove "+title else "Add "+title,tint=if(selected)jade else tint)
                }
            }
        }
    }
}

@Composable private fun DriveCard(draft:PlanDraft,modifier:Modifier,estimate:()->Unit,online:Boolean) {
    val options=draft.options
    val travel=draft.usableEstimate
    val origin=options.origin
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(paper)
        .border(.8.dp,divider,RoundedCornerShape(16.dp)).padding(14.dp),
        verticalArrangement=Arrangement.spacedBy(10.dp)){
        Row(verticalAlignment=Alignment.CenterVertically) {
            Icon(Icons.Rounded.Route,null,Modifier.size(21.dp))
            Text("Drive",Modifier.weight(1f).padding(start=7.dp),fontSize=18.sp,fontWeight=FontWeight.SemiBold)
            Icon(Icons.Rounded.DirectionsCar,null,Modifier.size(25.dp),tint=tint)
        }
        if(origin==null) {
            Text("Location needed for drive estimates and traffic updates",color=secondary,
                fontSize=15.sp,lineHeight=20.sp)
            Button({draft.pick=true},Modifier.fillMaxWidth()){
                Text("Add Starting Location",textAlign=TextAlign.Center,fontSize=16.sp,
                    fontWeight=FontWeight.SemiBold,lineHeight=19.sp)
            }
        }else{
            if(travel?.duration!=null)Text(planDuration(travel.duration),fontWeight=FontWeight.Bold,fontSize=26.sp)
            Text(origin.name,Modifier.clickable{draft.pick=true},fontSize=16.sp,fontWeight=FontWeight.Medium,
                color=tint,maxLines=3,overflow=TextOverflow.Ellipsis)
            TextButton({draft.pick=true},enabled=!draft.working,contentPadding=PaddingValues(0.dp)){
                Text("Change starting point")
            }
            if(travel!=null){
                val level=when(travel.trafficLevel){1->"Light traffic";2->"Moderate traffic";3->"Heavy traffic";else->"Drive estimate"}
                Text(level,color=when(travel.trafficLevel){1->jade;2->amber;3->red;else->secondary},fontSize=15.sp)
                travel.distance?.let {
                    Label(distanceText(it/1000.0,prefs.kilometers))
                }
                travel.checked?.let {Label("Checked "+draft.original.from.format(it,if(prefs.clock24)"HH:mm z" else "h:mm a z"))}
            }
            if(!online)Label("Offline · Driving estimates need a connection.")
            else {
                Label("Send these locations and flight times to Flighty for a drive estimate.")
                Button(estimate,enabled=options.valid() && !draft.working,modifier=Modifier.fillMaxWidth()) {
                    Text(when{
                        draft.working->"Checking drive…"
                        travel==null->"Get estimate"
                        else->"Refresh estimate"
                    },textAlign=TextAlign.Center)
                }
                if(travel==null && options.destination!=null) StreetPreview(draft,origin,options.destination)
            }
        }
    }
}

@Composable private fun PlanFooter(
    d:PlanDraft, f:Flight, remote:Boolean,hasLocal:Boolean,enabled:Boolean,ctx:Context,n:Navigation,save:()->Unit
){
    val existing=f.leavePlan
    val options=d.options
    Spacer(Modifier.height(2.dp))
    SheetCard {
        Line(Icons.Rounded.MoreTime,"Extra time",if(options.bufferSeconds==0L)"None" else planDuration(options.bufferSeconds)){
            d.buffer=true
        }
        Rule()
        Line(Icons.Rounded.DirectionsCar,"Get directions",f.from.name){openMaps(ctx,n,f.dep)}
        if(remote){
            Rule()
            SettingSwitch("Leave reminder",options.reminders){d.change(options.copy(reminders=it))}
        }
        if(remote && options.drive){
            Rule()
            SettingSwitch("Traffic updates",options.traffic){d.change(options.copy(traffic=it))}
        }
    }
    if(existing!=null && existing.inputs.drive) {
        val status=when {
            existing.failure>0->"The last traffic check failed"
            existing.freshness==2->"Traffic estimate may be out of date"
            existing.monitoring==3->"Flighty is monitoring traffic"
            existing.monitoring==4->"Limited traffic monitoring"
            existing.monitoring==5->"Traffic monitoring unavailable"
            existing.verification==5->"Traffic checks start closer to departure"
            else->""
        }
        if(status.isNotBlank())Label(status)
        if(existing.increase>0)Text("Traffic added "+planDuration(existing.increase),color=amber)
    }
    Label(if(remote) {
        if(options.drive)"Saving shares the start, destination and timing with Flighty. Traffic monitoring does not enable Android push notifications."
        else "This plan and reminder setting sync with Flighty. Times use the departure airport’s time zone."
    } else "Saved on this phone. All times use the departure airport’s time zone.")
    Action(if(remote)"Save to Flighty" else "Save on this phone",enabled,Icons.Rounded.Check,save)
    if(existing!=null || hasLocal) Box(Modifier.fillMaxWidth(),contentAlignment=Alignment.Center){
        TextButton({d.deleting=true},enabled=!d.writing && existing?.collision!=true){Text("Remove plan",color=red)}
    }
}

@Composable private fun StreetPreview(draft:PlanDraft,start:PlanPlace,end:PlanPlace) {
    val scope=rememberCoroutineScope()
    val ctx=LocalContext.current
    val n=nav
    var opened by remember(start,end){mutableStateOf(false)}
    var result by remember(start,end){mutableStateOf<DriveEstimate?>(null)}
    var busy by remember(start,end){mutableStateOf(false)}
    var failed by remember(start,end){mutableStateOf("")}
    fun link(url:String){
        runCatching{ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,android.net.Uri.parse(url)))}
            .onFailure{n.message("No browser available.")}
    }
    TextButton({opened=true},enabled=!draft.working){Text("Estimate without traffic",textAlign=TextAlign.Center)}
    if(opened)AlertDialog(onDismissRequest={opened=false},containerColor=canvas,
        title={Text("Drive time without traffic",fontWeight=FontWeight.Bold)},
        text={
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(11.dp)) {
                val p=result
                if(p!=null){
                    Text(planDuration(p.minutes*60L),fontSize=30.sp,fontWeight=FontWeight.Bold)
                    Text(distanceText(p.metres/1000.0,prefs.kilometers)+" · Rounded up to 5 min")
                    Label("This is an estimate to the airport area. Check the terminal entrance and allow extra time for traffic.")
                    if(p.snapped>=300)Label("The nearest mapped road is up to "+p.snapped.roundToInt()+" m from one of the locations.")
                }else {
                    Text("OSRM will receive the two locations rounded to three decimal places. Its public server logs route requests.")
                    Label("Your account, address labels and flight times stay on this device. This estimate has no live traffic.")
                    if(failed.isNotBlank())Text(failed,color=amber)
                }
                Text("© OpenStreetMap contributors",Modifier.clickable{link("https://www.openstreetmap.org/copyright")},color=tint,fontSize=14.sp)
                Row(horizontalArrangement=Arrangement.spacedBy(18.dp)){
                    Text("Fix the map",Modifier.clickable{link("https://www.openstreetmap.org/fixthemap")},color=tint,fontSize=14.sp)
                    Text("OSRM service",Modifier.clickable{link("https://routing.openstreetmap.de/about.html")},color=tint,fontSize=14.sp)
                }
            }
        },
        confirmButton={
            val r=result
            if(r!=null)Button({
                draft.change(draft.options.copy(mode=2,traffic=false,travelSeconds=r.minutes*60L))
                opened=false
            }){Text("Use travel time")}
            else Button({
                busy=true
                failed=""
                scope.launch{
                    try {
                        result=StreetRouting.estimate(start,end)
                    }catch(e:PlanEstimateProblem){failed=e.text}finally{busy=false}
                }
            },enabled=!busy){
                Text(if(busy)"Finding route…" else "Request estimate")
            }
        },
        dismissButton={TextButton({opened=false}){Text("Cancel")}}
    )
}
