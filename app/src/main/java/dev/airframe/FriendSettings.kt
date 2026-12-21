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


private val alertNames=listOf("None","Landed","Basics","Everything")
private val alertHints=listOf("Mute flight updates","When the flight lands","Departures, arrivals and major changes","All available flight updates")

@Composable private fun PermissionChoice(icon:ImageVector,title:String,hint:String,selected:Boolean,
    enabled:Boolean,onChoose:()->Unit){
    SheetCard(modifier=Modifier.semantics{this.selected=selected},click=if(enabled)onChoose else null){
        Row(Modifier.fillMaxWidth().padding(16.dp),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(13.dp)){
            Icon(icon,null,Modifier.size(24.dp))
            Column(Modifier.weight(1f)){
                Text(title,fontWeight=FontWeight.SemiBold,fontSize=17.sp)
                Text(hint,fontSize=15.sp,lineHeight=20.sp,color=secondary)
            }
            Icon(if(selected)Icons.Rounded.CheckCircle else Icons.Rounded.Circle,null,
                tint=if(selected)tint else divider,modifier=Modifier.size(27.dp))
        }
    }
}

@Composable internal fun FriendSettings(person:TravelFriend) {
    val n=nav
    val lib=state.library
    val linked=state.connected
    val available=linked && state.online
    val id=person.id
    val entry=remember{n.stack.last()}
    val account=lib.cloud.accountId
    var busy by remember{mutableStateOf(false)}
    var requested by remember{mutableStateOf<PeopleChange.Friend?>(null)}
    var alerts by rememberSaveable{mutableStateOf(false)}
    fun apply(edit:PeopleChange.Friend) {
        if(busy || !available)return
        busy=true
        n.run{
            try {
                n.repo.savePeople(edit)
                if(edit.choice==FriendChoice.Remove && n.stack.last()==entry)n.back()
                if(edit.choice is FriendChoice.Alerts)alerts=false
            } finally {busy=false}
        }
    }
    fun request(choice:FriendChoice){
        requested=PeopleChange.Friend(account,person,choice)
    }
    PageColumn("Manage Friend"){
        Column(Modifier.fillMaxWidth().padding(vertical=8.dp),horizontalAlignment=Alignment.CenterHorizontally,
            verticalArrangement=Arrangement.spacedBy(5.dp)){
            TravellerImage(id,person.first,78)
            Text(person.name,fontSize=24.sp,fontWeight=FontWeight.Bold)
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)){
                Icon(if(person.accessible)Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff,
                    null,Modifier.size(18.dp),tint=secondary)
                Text(if(person.accessible)"Sharing their flights with you" else "Not currently sharing flights",
                    color=secondary,fontSize=15.sp)
            }
        }
        if(linked && !available)Label("Reconnect before changing permissions.")
        if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
        if(person.sends) {
            SectionTitle("Permissions")
            if(person.outgoingManaging)SheetCard {
                Line(Icons.Rounded.ManageAccounts,"Can manage flights","Review management access in Flighty.")
            }else{
                PermissionChoice(Icons.Rounded.VisibilityOff,"None","${person.first} can’t see your flights",
                    person.outgoingHidden,available && !busy && !person.outgoingHidden){request(FriendChoice.Hidden(true))}
                PermissionChoice(Icons.Rounded.Visibility,"View Only","${person.first} can see your flights",
                    !person.outgoingHidden,available && !busy && person.outgoingHidden){request(FriendChoice.Hidden(false))}
            }
            Label("These settings control what ${person.first} can see. Their sharing preferences stay the same.")
        }
        SectionTitle("Custom Settings")
        SheetCard {
            if(person.receives && linked){
                Line(Icons.Rounded.Notifications,"Alerts",
                    value=person.alerts?.let{alertNames.getOrNull(it.tier)}?:"Default"){alerts=true}
                if(person.accessible)Rule(52)
            }
            if(person.accessible)Line(Icons.Rounded.Book,"View Passport","${person.first}’s shared flight history"){
                n.go(Page.FriendPassports(id))}
        }
        val flights=remember(lib,id){lib.friendsFlights(id,false,false).sortedBy{it.start}}
        val upcoming=flights.filter{it.onTripList(now)}
        if(upcoming.isNotEmpty()) {
            SectionTitle("Upcoming flights")
            upcoming.forEach{f->CompactFlight(f){n.detail(f)}}
        }
        if(linked) {
            Spacer(Modifier.height(10.dp))
            TextButton({request(FriendChoice.Remove)},Modifier.fillMaxWidth().heightIn(min=51.dp),
                enabled=available && !busy,shape=RoundedCornerShape(16.dp),
                colors=ButtonDefaults.textButtonColors(contentColor=red,containerColor=red.copy(.12f))){
                Text("Remove Friend",fontSize=17.sp,fontWeight=FontWeight.Medium)
            }
        }
    }
    requested?.let{edit->
        val hide=(edit.choice as? FriendChoice.Hidden)?.hide
        val first=edit.before.first
        val title=when(hide){true->"Hide your flights?";false->"Share your flights?";null->"Remove $first?"}
        val action=when(hide){true->"Hide flights";false->"Share flights";null->"Remove Friend"}
        val message=when(hide){
            true->"$first will stop seeing your flights. You’ll stay connected."
            false->"$first will be able to see your flight history and future trips."
            null->"This ends sharing in both directions. You’ll need a new invitation to reconnect."
        }
        AlertDialog(onDismissRequest={requested=null},title={Text(title)},text={Text(message)},
            confirmButton={TextButton({requested=null;apply(edit)},enabled=available && !busy){
                Text(action,color=if(hide==null)red else tint)
            }},dismissButton={TextButton({requested=null}){Text("Cancel")}})
    }
    if(alerts)FriendAlertEditor(person,available && !busy,{alerts=false}){edit->apply(edit)}
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun FriendAlertEditor(person:TravelFriend,enabled:Boolean,close:()->Unit,
                                          submit:(PeopleChange.Friend)->Unit) {
    val account=state.library.cloud.accountId
    val before=remember{person}
    val start=before.alerts?:FriendAlerts(2,false,true)
    var tier by remember{mutableIntStateOf(start.tier)}
    var notify by remember{mutableStateOf(start.newTrips)}
    AppBottomSheet(close,containerColor=canvas,sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true)){
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement=Arrangement.spacedBy(12.dp)){
            Text("${person.first}’s Flight Alerts",fontSize=24.sp,fontWeight=FontWeight.Bold)
            SheetCard{
                alertNames.forEachIndexed{i,label->
                    if(i!=0)Rule(52)
                    Row(Modifier.fillMaxWidth().clickable{tier=i}.padding(14.dp),
                        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
                        RadioButton(tier==i,null)
                        Column(Modifier.weight(1f)){Text(label,fontWeight=FontWeight.SemiBold);Label(alertHints[i])}
                    }
                }
            }
            SheetCard{
                Row(Modifier.fillMaxWidth().padding(15.dp),verticalAlignment=Alignment.CenterVertically){
                    Text("New flights",Modifier.weight(1f),fontWeight=FontWeight.Medium)
                    Switch(notify,{notify=it})
                }
            }
            Label("Updates your friend alert preferences in Flighty. Android delivery also depends on this phone’s alert settings.")
            Action("Save alerts",enabled && (tier!=start.tier || notify!=start.newTrips || start.default)){
                submit(PeopleChange.Friend(account,before,FriendChoice.Alerts(FriendAlerts(tier,notify))))
            }
        }
    }
}
