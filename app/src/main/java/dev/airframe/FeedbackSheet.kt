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
import androidx.compose.ui.text.input.KeyboardCapitalization

@Composable internal fun ReportProblem(f:Flight,close:()->Unit) {
    FeedbackSheet(RequestForm(RequestKind.ISSUE,flight=f),close)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun FeedbackSheet(initial:RequestForm,close:()->Unit){
    val n=nav
    val ui=state
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    val owner=remember{ui.library.cloud.accountId}
    val keyboard=LocalSoftwareKeyboardController.current
    val focus=LocalFocusManager.current
    var form by remember{mutableStateOf(initial)}
    var reviewing by remember{mutableStateOf(false)}
    var editing by remember{mutableStateOf(false)}
    var sending by remember{mutableStateOf(false)}
    var sent by remember{mutableStateOf(false)}
    var unknown by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf("")}
    val page=rememberScrollState()
    LaunchedEffect(form.kind,reviewing,sent){page.scrollTo(0)}
    val kind=form.kind
    val owned=form.flight?.let{ f->
        f.user==owner && !f.manual && !f.random && f.recordId.isNotBlank() &&
            ui.library.cloud.own(f.id)?.recordId==f.recordId
    }?:true
    val direct=kind!=RequestKind.GENERAL && owned && ui.connected &&
        !ui.settings.sample && owner.isNotBlank() && owner==ui.library.cloud.accountId
    val problem=remember(form,n.repo.index){form.invalid(n.repo.index)}
    fun change(changed:RequestForm){form=changed;editing=true;error=""}
    fun send(){
        if(sending || sent || unknown || !direct || !reviewing || problem!=null || !ui.online)return
        val request=FlightFeedback(owner,form)
        error=""
        sending=true
        scope.launch{
            try {
                n.repo.sendFeedback(request)
                sent=true
            } catch(e:CancellationException){throw e}
            catch(e:AccessProblem){
                unknown=e.reason==AccessProblem.Reason.UNVERIFIED
                error=if(unknown)"The request may have arrived. It won’t be sent again automatically." else e.reason.text
            }
            catch(_:Exception){
                unknown=true
                error="Couldn’t confirm receipt. The request won’t be sent again automatically."
            } finally{sending=false}
        }
    }
    fun share(){
        val intent=Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT,kind.label).putExtra(Intent.EXTRA_TEXT,form.summary())
        runCatching{context.startActivity(Intent.createChooser(intent,"Share feedback"))}
            .onFailure{error="No sharing app available."}
    }
    AppBottomSheet(onDismissRequest={if(!sending)close()},containerColor=canvas,
        sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true,
            confirmValueChange={ !sending || it!=SheetValue.Hidden })){
        Column(Modifier.fillMaxWidth().navigationBarsPadding().imePadding().padding(horizontal=17.dp)){
            Row(Modifier.fillMaxWidth().padding(bottom=13.dp),verticalAlignment=Alignment.CenterVertically) {
                Text(when{
                    sent->"Request submitted"
                    reviewing->"Review report"
                    else->kind.label
                },Modifier.weight(1f),fontSize=23.sp,fontWeight=FontWeight.Bold,letterSpacing=(-.55).sp)
                if(!sending)RoundIcon(Icons.Rounded.Close,"Close feedback",close,size=37,fill=divider)
            }
            Column(Modifier.weight(1f,fill=false).verticalScroll(page).padding(bottom=18.dp),
                verticalArrangement=Arrangement.spacedBy(11.dp)){
                when{
                    sent->{
                        Icon(Icons.Rounded.CheckCircle,null,tint=jade,modifier=Modifier.size(54.dp))
                        Text("Flighty acknowledged the request. A data update can take longer.",fontSize=17.sp)
                        Action("Done"){close()}
                    }
                    reviewing->{
                        SheetCard{
                            Text(form.summary(),Modifier.padding(16.dp),fontSize=16.sp,lineHeight=23.sp)
                        }
                        Label(when{
                            direct && kind==RequestKind.ISSUE->"Flighty will receive this report and the flight ID from your signed-in account."
                            direct->"Flighty will receive the details above from your signed-in account. Your saved flights stay unchanged."
                            else->"Choose a recipient in another app. Only the text above will be shared."
                        })
                        if(direct && !ui.online)Label("You’re offline. You can share the text or send when online.",color=amber)
                        if(error.isNotEmpty())Text(error,color=amber)
                        if(direct && !unknown)
                            Action(if(sending)"Submitting…" else "Send to Flighty",!sending && ui.online){send()}
                        if(!sending){
                            if(!unknown)TextButton({reviewing=false;error=""}){Text("Edit report")}
                            TextButton({share()}){Text("Share report")}
                        }
                    }
                    else->{
                        if(kind==RequestKind.GENERAL) {
                            Label("For flight data, open a saved flight and choose Report Data Issue. For a missing entry, choose a request below.")
                            SheetCard{
                                for(k in listOf(RequestKind.SCHEDULE,RequestKind.AIRPORT,RequestKind.AIRLINE,RequestKind.AIRCRAFT)){
                                    if(k!=RequestKind.SCHEDULE)Rule(52)
                                    Line(when(k){
                                        RequestKind.AIRPORT->Icons.Rounded.LocationOn
                                        RequestKind.SCHEDULE->Icons.Rounded.Event
                                        RequestKind.AIRLINE->Icons.Rounded.ConnectingAirports
                                        else->Icons.Rounded.Flight
                                    },k.label){form=RequestForm(k);editing=false}
                                }
                            }
                        } else if(kind==RequestKind.ISSUE){
                            form.flight?.let{Text("${it.code} · ${it.from.code} → ${it.to.code} · ${it.travelDate}",color=secondary)}
                            Label("Select all that apply")
                            FlowRow(horizontalArrangement=Arrangement.spacedBy(7.dp)) {
                                FlightProblem.entries.forEach{choice->
                                    val on=choice in form.issues
                                    FilterChip(on,{
                                        val keep=when(choice){
                                            FlightProblem.CANCEL_WRONG->form.issues-FlightProblem.CANCEL_MISSING
                                            FlightProblem.CANCEL_MISSING->form.issues-FlightProblem.CANCEL_WRONG
                                            else->form.issues
                                        }
                                        change(form.copy(issues=if(on)keep-choice else keep+choice))
                                    },label={Text(choice.label)},leadingIcon=if(on){{
                                        Icon(Icons.Rounded.Check,null,Modifier.size(17.dp))
                                    }}else null)
                                }
                            }
                        }else {
                            if(kind==RequestKind.SCHEDULE){
                                EditField(form.name,{change(form.copy(name=it.uppercase(Locale.US).take(12)))},"Flight number",
                                    tag="request-name",caps=KeyboardCapitalization.Characters)
                                Row(horizontalArrangement=Arrangement.spacedBy(10.dp)){
                                    EditField(form.from,{change(form.copy(from=it.uppercase(Locale.US).take(4)))},"From",Modifier.weight(1f),
                                        caps=KeyboardCapitalization.Characters)
                                    EditField(form.to,{change(form.copy(to=it.uppercase(Locale.US).take(4)))},"To",Modifier.weight(1f),
                                        caps=KeyboardCapitalization.Characters)
                                }
                                Label("Use each airport’s local date and 24-hour time, for example 2026-12-19 17:30.")
                                EditField(form.departure,{change(form.copy(departure=it.take(16)))},"Scheduled departure")
                                EditField(form.arrival,{change(form.copy(arrival=it.take(16)))},"Scheduled arrival")
                            }else{
                                val name=when(kind){
                                    RequestKind.AIRCRAFT->"Manufacturer and model"
                                    RequestKind.AIRPORT->"Airport name"
                                    else->"Airline name"
                                }
                                EditField(form.name,{change(form.copy(name=it.take(120)))},name,tag="request-name")
                                Label("Add codes if you know them.")
                                Row(horizontalArrangement=Arrangement.spacedBy(10.dp)){
                                    EditField(form.iata,{change(form.copy(iata=it.uppercase(Locale.US).trim().take(3)))},"IATA",
                                        Modifier.weight(1f),caps=KeyboardCapitalization.Characters)
                                    EditField(form.icao,{change(form.copy(icao=it.uppercase(Locale.US).trim().take(4)))},"ICAO",
                                        Modifier.weight(1f),caps=KeyboardCapitalization.Characters)
                                }
                            }
                            SettingSwitch("Private aviation",form.privateFlight){change(form.copy(privateFlight=it))}
                            EditField(form.email,{change(form.copy(email=it.trim().take(254)))},"Email for updates (optional)")
                        }
                        EditField(form.message,{change(form.copy(message=it.take(1800)))},
                            if(kind==RequestKind.GENERAL)"Your feedback" else "Additional details",tag="feedback-comment",multiLine=true)
                        Label("Leave out personal details and booking codes.")
                        if(editing && problem!=null)Text(problem,color=amber,fontSize=14.sp)
                        Action("Review report",problem==null){
                            focus.clearFocus()
                            keyboard?.hide()
                            reviewing=true
                        }
                        TextButton({launchHelp(context,n,if(kind==RequestKind.ISSUE)"wrong-data" else if(kind==RequestKind.GENERAL)"" else "using-search")}){
                            Text("Flighty help center")
                        }
                    }
                }
            }
        }
    }
}
