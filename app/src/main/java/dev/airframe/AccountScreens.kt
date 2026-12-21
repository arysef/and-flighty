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
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect

internal fun launchHelp(context:android.content.Context,n:Navigation,path:String) {
    val link=Uri.parse("https://flighty.com/help"+if(path.isBlank())"" else "/"+Uri.encode(path))
    runCatching{context.startActivity(Intent(Intent.ACTION_VIEW,link))}
        .onFailure{n.message("Couldn’t open the Flighty help center.")}
}

@Composable private fun SummaryText(text:String,muted:Boolean=false) {
    Text(text,color=if(muted)secondary else ink,fontSize=if(muted)15.sp else 18.sp,
        lineHeight=if(muted)21.sp else 25.sp,letterSpacing=(-.21).sp)
}

@Composable private fun AccountHelp(title:String,slug:String) {
    val n=nav
    val c=LocalContext.current
    Text(title,color=tint,fontWeight=FontWeight.Medium,fontSize=15.sp,modifier=Modifier.clip(CircleShape)
        .clickable{launchHelp(c,n,slug)}.padding(horizontal=5.dp,vertical=10.dp))
}

private data class MailForm(val kind:MailKind,val service:ImportProvider?=null,val row:ForwardingAddress?=null) {
    val title get()=when(kind) {
        MailKind.LINK->"Add Email Address"
        MailKind.UNLINK->"Remove Email Address"
        MailKind.RESEND->"Resend Verification"
        MailKind.EXPORT->"Export Your Flights"
        MailKind.IMPORT->"Start Your Import"
    }
    val description get()=when(kind) {
        MailKind.LINK->"Enter the address you’ll forward flight confirmations from. Flighty will send you a verification email."
        MailKind.UNLINK->"Flighty will stop accepting forwarded trips from this address. Your saved flights will stay in your account."
        MailKind.RESEND->"Ask Flighty to send a new verification email to this address."
        MailKind.EXPORT->"Flighty will send your flight history to this address. Use a private inbox. The export can include trip and ticket details."
        MailKind.IMPORT->"Flighty will email you the instructions for "+service!!.label+". Follow them with an unmodified export from that service."
    }
    val button get()=when(kind) {
        MailKind.LINK->"Send verification"
        MailKind.UNLINK->"Remove address"
        MailKind.RESEND->"Resend verification"
        MailKind.EXPORT->"Request export"
        MailKind.IMPORT->"Send import guide"
    }
    fun sent()=when(kind){
        MailKind.UNLINK->"Forwarding address removed"
        MailKind.LINK->"Address added. Check your inbox for verification."
        MailKind.RESEND->"Verification requested. Check your inbox."
        MailKind.EXPORT->"Export requested. Check your inbox."
        MailKind.IMPORT->"Import guide requested. Check your inbox."
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun MailSheet(form:MailForm,close:()->Unit) {
    val ui=state
    val n=nav
    val owner=remember{ui.library.cloud.accountId}
    val scope=rememberCoroutineScope()
    var input by remember{mutableStateOf(form.row?.address.orEmpty())}
    var review by remember{mutableStateOf(form.row!=null)}
    var busy by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf("")}
    var uncertain by remember{mutableStateOf(false)}
    val focus=LocalFocusManager.current
    val focusInput=remember{FocusRequester()}
    val keyboard=LocalSoftwareKeyboardController.current
    val address=input.trim()
    val valid=address.validAddress()
    val existing=form.kind==MailKind.LINK && ui.library.cloud.forwarding.any{it.address.equals(address,true)}
    val removing=form.kind==MailKind.UNLINK
    val allowed=ui.connected && ui.online && owner.isNotBlank() && owner==ui.library.cloud.accountId
    val bottom=rememberModalBottomSheetState(skipPartiallyExpanded=true,confirmValueChange={!busy || it!=SheetValue.Hidden})
    AppBottomSheet(onDismissRequest={if(!busy)close()},containerColor=canvas,sheetState=bottom,
        properties=ModalBottomSheetProperties(securePolicy=SecureFlagPolicy.SecureOn,shouldDismissOnBackPress=!busy)) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().imePadding().verticalScroll(rememberScrollState())
            .padding(start=19.dp,end=19.dp,bottom=23.dp),verticalArrangement=Arrangement.spacedBy(15.dp)) {
            Row(verticalAlignment=Alignment.CenterVertically) {
                val symbol=when(form.kind) {
                    MailKind.EXPORT->Icons.Rounded.IosShare
                    MailKind.IMPORT->Icons.Rounded.MoveToInbox
                    MailKind.UNLINK->Icons.Rounded.LinkOff
                    else->Icons.Rounded.MailOutline
                }
                Icon(symbol,null,Modifier.size(27.dp),tint=if(removing)red else secondary)
                if(form.service!=null)Text(form.service.label,Modifier.padding(start=9.dp),color=secondary)
                Spacer(Modifier.weight(1f))
                IconButton({close()},enabled=!busy,modifier=Modifier.size(40.dp).background(divider.copy(.53f),CircleShape)){
                    Icon(Icons.Rounded.Close,"Cancel")
                }
            }
            Text(form.title,fontSize=25.sp,fontWeight=FontWeight.Bold,lineHeight=29.sp,letterSpacing=(-.46).sp)
            SummaryText(form.description,true)
            if(review) {
                SheetCard {
                    Row(Modifier.padding(16.dp),verticalAlignment=Alignment.CenterVertically) {
                        Text(address,modifier=Modifier.weight(1f),fontWeight=FontWeight.Medium,fontSize=18.sp,softWrap=true)
                        if(form.row==null && !busy && !uncertain)TextButton({review=false;error=""}){Text("Edit")}
                    }
                }
            }else{
                OutlinedTextField(input,{input=it.take(254);error=""},Modifier.fillMaxWidth().focusRequester(focusInput)
                    .testTag("account-email"),shape=RoundedCornerShape(16.dp),label={Text("Your email address")},
                    keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Email,autoCorrectEnabled=false),singleLine=true)
                LaunchedEffect(Unit){delay(160);focusInput.requestFocus()}
            }
            when {
                existing->Label("This address is already linked.",color=amber)
                !ui.connected->Label("Connect your account to continue.",color=amber)
                !ui.online->Label("Go online to continue.",color=amber)
                error.isNotEmpty()->Text(error,color=amber,fontSize=15.sp)
            }
            if(uncertain)Action("Done"){close()}
            else Action(if(busy)"Submitting…" else if(review)form.button else "Review address",
                allowed && valid && !busy && !existing) {
                focus.clearFocus();keyboard?.hide()
                if(!review)review=true
                else if(!busy){
                    busy=true
                    error=""
                    scope.launch {
                        try {
                            n.repo.accountRequest(AccountRequest(owner,form.kind,address,form.service,form.row))
                            close()
                            n.message(form.sent())
                        }catch(e:CancellationException){throw e}
                        catch(e:AccessProblem){
                            uncertain=e.reason==AccessProblem.Reason.UNVERIFIED
                            error=if(uncertain)"No confirmation received. Check your account and inbox before trying again." else e.reason.text
                        }catch(_:Exception){uncertain=true;error="Check your account before requesting this again."}
                        finally{busy=false}
                    }
                }
            }
        }
    }
}

@Composable internal fun ForwardingScreen(){
    val n=nav
    val ui=state
    val data=ui.library.cloud.forwarding
    var form by remember{mutableStateOf<MailForm?>(null)}
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME){if(ui.connected)n.run{n.repo.refresh(false,30000)}}
    PageColumn("Add Flights via Email",action={
        IconButton({n.run{n.repo.refresh()}},enabled=ui.online && !ui.syncing){Icon(Icons.Rounded.Refresh,"Refresh addresses")}
    }){
        SummaryText("Forward a booking confirmation from a verified address and Flighty can add the flight for you.")
        SectionTitle("Your email addresses")
        SheetCard {
            for(item in data){
                val badge=when {item.active->"Verified";item.pending->"Awaiting verification";else->"Check status"}
                Line(if(item.active)Icons.Rounded.Verified else Icons.Rounded.Schedule,item.address,badge,
                    color=if(item.active)jade else amber)
                Row(Modifier.fillMaxWidth().padding(horizontal=10.dp),horizontalArrangement=Arrangement.spacedBy(9.dp)){
                    if(item.pending)TextButton({form=MailForm(MailKind.RESEND,row=item)}){Text("Resend verification")}
                    TextButton({form=MailForm(MailKind.UNLINK,row=item)}){Text("Remove",color=red)}
                }
                Rule(51)
            }
            Line(Icons.Rounded.Add,if(data.isEmpty())"Get Started" else "Add Email Address") {form=MailForm(MailKind.LINK)}
        }
        if(data.any{it.active})SummaryText("Use the forwarding address in Flighty’s verification instructions. Original confirmations from the airline work best.",true)
        Label("Airframe has no inbox access. Only forward messages you want Flighty to process.")
        AccountHelp("Email forwarding help","email-forwarding")
    }
    form?.let{MailSheet(it){form=null}}
}

@Composable internal fun ImportServiceScreen() {
    var selected by remember{mutableStateOf<ImportProvider?>(null)}
    PageColumn("Import Flights"){
        SummaryText("Choose the service where your flight history is stored.")
        ImportProvider.entries.forEachIndexed{i,p->
            val mark=when(p){
                ImportProvider.Flighty->Icons.Rounded.Flight
                ImportProvider.Radar->Icons.Rounded.Radar
                ImportProvider.Open->Icons.Rounded.Public
                ImportProvider.Air->Icons.Rounded.AirplanemodeActive
                ImportProvider.Log->Icons.AutoMirrored.Rounded.MenuBook
                ImportProvider.Jet->Icons.Rounded.Favorite
                ImportProvider.Memory->Icons.Rounded.PhotoAlbum
            }
            SheetCard { Line(mark,p.label,color=listOf(ink,tint,iris,jade,tint,red,amber)[i]){selected=p} }
        }
        SummaryText("These imports update your Flighty account. To preview a Flighty CSV on just this phone, choose Import Flighty CSV in Settings.",true)
        AccountHelp("Supported files and import help","importing-flights")
    }
    selected?.let{MailSheet(MailForm(MailKind.IMPORT,it)){selected=null}}
}

@Composable internal fun TripItScreen() {
    val ui=state
    val n=nav
    var remove by remember{mutableStateOf<TripLink?>(null)}
    var working by remember{mutableStateOf(false)}
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME){if(ui.connected)n.run{n.repo.refresh(false,30000)}}
    PageColumn("TripIt Sync",action={
        IconButton({n.run{n.repo.refresh()}},enabled=ui.online && !ui.syncing){
            Icon(Icons.Rounded.Refresh,"Check TripIt connection")
        }
    }){
        SummaryText("Flights added through a linked TripIt account appear in My Flights. Changes in Flighty don’t sync back to TripIt.")
        if(ui.library.cloud.tripit.isNotEmpty()){
            SheetCard {
                for(link in ui.library.cloud.tripit){
                    Line(Icons.Rounded.Link,link.username.ifEmpty{"TripIt"},if(link.connected)"Connected" else "Reconnect using Flighty",
                        color=if(link.connected)jade else amber)
                    if(ui.library.cloud.tripit.size==1)Line(Icons.Rounded.LinkOff,"Disconnect TripIt",color=red){remove=link}
                }
            }
        }else{
            SectionTitle("Connect your account")
            SheetCard {
                Line(Icons.Rounded.PhoneIphone,"Link with Flighty on iPhone",
                    "Open Settings, then TripIt Sync, and choose Connect TripIt Account. Return here and check the connection.",color=ink)
                Rule(52)
                Line(Icons.Rounded.Refresh,"Check connection") {
                    n.run {
                        if(n.repo.refresh())n.message(if(n.repo.ui.value.library.cloud.tripit.isEmpty())"No linked TripIt account yet." else "TripIt linked")
                        else n.message("Couldn’t refresh the account.")
                    }
                }
            }
        }
        AccountHelp("TripIt Sync help","tripit-sync")
        SectionTitle("Use your calendar")
        SheetCard {
            Line(Icons.Rounded.CalendarMonth,"Import from a TripIt calendar",
                "If your TripIt calendar is on this phone, select it as an import source.") {n.go(Page.Calendars)}
        }
        Label("Removing a trip in TripIt doesn’t delete the corresponding flight in Flighty.")
    }
    remove?.let { link->
        AlertDialog(onDismissRequest={if(!working)remove=null},title={Text("Disconnect TripIt?")},
            text={Text("New trips will stop syncing with your Flighty account on every device.")},
            confirmButton={TextButton({
                working=true
                val action=UnlinkTrip(ui.library.cloud.accountId,link)
                n.run{try{n.repo.unlink(action);remove=null;n.message("TripIt disconnected")}finally{working=false}}
            },enabled=ui.online && !working){Text("Disconnect",color=red)}},
            dismissButton={TextButton({remove=null},enabled=!working){Text("Cancel")}})
    }
}

@Composable internal fun AccountDataScreen() {
    val n=nav
    val ui=state
    val scope=rememberCoroutineScope()
    val context=LocalContext.current
    var mail by remember{mutableStateOf(false)}
    var details by remember{mutableStateOf(false)}
    var writing by remember{mutableStateOf(false)}
    var review by remember{mutableStateOf<EraseReview?>(null)}
    var loading by remember{mutableStateOf(false)}
    var exportOwner by rememberSaveable{mutableStateOf<String?>(null)}
    var includePrivate by rememberSaveable{mutableStateOf(false)}
    val rows=remember(ui.library){ui.library.exportable()}
    val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")){uri->
        val owner=exportOwner
        val privateData=includePrivate
        exportOwner=null
        includePrivate=false
        if(uri!=null && !writing){
            if(owner==null || owner!=n.repo.ui.value.library.cloud.accountId){
                n.message("Profile changed. Start the export again.")
            }else{
                writing=true
                scope.launch {
                    try{
                        withContext(Dispatchers.IO){
                            check(uri.scheme=="content")
                            checkNotNull(context.contentResolver.openOutputStream(uri,"wt")).bufferedWriter().use{
                                writeHistory(it,rows,privateData)
                            }
                        }
                        n.message("Saved ${rows.size.flightCountText()}")
                    }catch(e:CancellationException){throw e}
                    catch(_:Exception){n.message("Couldn’t finish the export. Choose another location.")}
                    finally{writing=false}
                }
            }
        }
    }
    fun erase(kind:EraseKind){
        if(loading || review!=null)return
        if(!ui.online){n.message("Connect to the internet to review your account.");return}
        if(ui.library.pendingChanges.isNotEmpty() || ui.library.airportEdits.isNotEmpty()){
            n.message("Resolve pending changes in Settings first.");return
        }
        loading=true
        scope.launch{
            try{
                val owner=ui.library.cloud.accountId
                val ok=n.repo.refresh()
                val fresh=n.repo.ui.value
                if(!ok || !fresh.connected || fresh.library.cloud.accountId!=owner || fresh.library.cloud.skipped!=0)
                    n.message("Couldn’t confirm the current account. Nothing was deleted.")
                else review=EraseReview(fresh.library.cloud,kind,System.currentTimeMillis())
            }catch(e:CancellationException){throw e}
            catch(_:Exception){n.message("Couldn’t refresh. Nothing was deleted.")}
            finally{loading=false}
        }
    }
    PageColumn("Account Data") {
        SummaryText("Export your travel history or manage your flight records.",true)
        SectionTitle("Export")
        SheetCard {
            if(ui.connected){
                Line(Icons.Rounded.IosShare,"Export Your Flights","Request an email from Flighty"){mail=true}
                Rule(53)
            }
            Line(Icons.Rounded.SaveAlt,if(writing)"Saving…" else "Save a CSV",value=rows.size.flightCountText()){
                if(!writing && rows.isNotEmpty())details=true
                else if(!writing)n.message("No personal flights to export.")
            }
        }
        Label("The CSV contains your saved flights. Friends and followed flights are excluded. The account export may include additional service data.")
        if(ui.connected){
            SectionTitle("Delete flights")
            SheetCard {
                Line(Icons.Rounded.DeleteOutline,"All Flights"){erase(EraseKind.ALL)}
                Rule(52)
                Line(Icons.Rounded.Schedule,"Flights Added in Last 24 Hours"){erase(EraseKind.RECENT)}
            }
            Label("These apply across your Flighty account, including flights you follow. You’ll review the records before anything is removed.")
            SectionTitle("Danger zone")
            SheetCard {Line(Icons.Rounded.WarningAmber,"Delete Your Account",color=red){erase(EraseKind.ACCOUNT)}}
            if(loading)LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
    if(mail)MailSheet(MailForm(MailKind.EXPORT)){mail=false}
    if(details)AlertDialog(onDismissRequest={details=false;includePrivate=false},title={Text("Save ${rows.size.flightCountText()}?")},
        text={Column(verticalArrangement=Arrangement.spacedBy(10.dp)){
            Text("This creates an unencrypted file. Save it somewhere private.")
            SettingSwitch("Include tickets and notes",includePrivate,true){includePrivate=it}
            if(includePrivate)Label("Seat, cabin, booking reference and notes will be included.",color=amber)
        }},confirmButton={TextButton({
            details=false
            exportOwner=ui.library.cloud.accountId
            runCatching{export.launch("Airframe-${LocalDate.now()}.csv")}.onFailure{
                exportOwner=null;includePrivate=false;n.message("No file picker available.")
            }
        }){Text("Choose location")}},dismissButton={TextButton({details=false;includePrivate=false}){Text("Cancel")}})
    review?.let{plan->EraseDialog(plan){review=null}}
}

@Composable private fun EraseDialog(plan:EraseReview,close:()->Unit) {
    val n=nav
    val ui=state
    var typed by remember(plan){mutableStateOf("")}
    var confirm by remember(plan){mutableStateOf(false)}
    var busy by remember{mutableStateOf(false)}
    var problem by remember{mutableStateOf("")}
    val connected=ui.connected && ui.library.cloud.accountId==plan.owner
    val calendar=ui.settings.calendars.active
    BackHandler(busy){}
    AlertDialog(onDismissRequest={if(!busy)close()},icon={Icon(Icons.Rounded.WarningAmber,null,tint=red)},
        title={Text(if(busy)"Waiting for Flighty" else if(confirm)"Confirm deletion" else plan.kind.label)},
        text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(14.dp)){
            Text(plan.explanation)
            if(calendar)Text("Pause Calendar Sync before deletion so it can’t reimport trips or change exported events.",color=amber)
            if(!connected)Text("Account changed. Start again.",color=amber)
            if(plan.ready && !calendar && connected && !busy && problem.isEmpty()){
                if(!confirm){
                    Text("Type ${plan.kind.phrase} to continue.",fontWeight=FontWeight.Medium)
                    EditField(typed,{typed=it.take(32)},"Confirmation",tag="erase-confirmation")
                }else Text("This affects every device using this account.",color=red,fontWeight=FontWeight.Bold)
            }
            if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
            if(problem.isNotEmpty())Text(problem,color=amber)
        }},
        confirmButton={
            if(plan.ready && !calendar && connected && problem.isEmpty())TextButton({
                if(!confirm)confirm=true
                else if(!busy){
                    busy=true
                    n.run{
                        try{
                            n.repo.eraseAccountData(plan,typed)
                            close()
                            n.home(Section.TRIPS)
                            n.message(if(plan.kind==EraseKind.ACCOUNT)"Deletion request accepted. Account disconnected." else "Flighty confirmed the removal.")
                        }catch(e:CancellationException){throw e}
                        catch(_:Exception){problem="Couldn’t confirm deletion. Check your account before taking further action."}
                        finally{busy=false;typed=""}
                    }
                }
            },enabled=typed==plan.kind.phrase && !busy && ui.online){
                Text(if(confirm)"Permanently delete" else "Review",color=if(typed==plan.kind.phrase)red else secondary)
            }else if(calendar)TextButton({close();n.go(Page.Calendars)}){Text("Calendar Sync")}
        },
        dismissButton={TextButton({close()},enabled=!busy){Text(if(problem.isBlank())"Cancel" else "Done")}})
}
