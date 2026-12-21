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

@Composable internal fun SharedInputPage(input:SharedInput){
    val ui=state
    val n=nav
    val ctx=LocalContext.current
    val owner=ui.library.cloud.accountId
    val connected=ui.connected && !ui.settings.sample
    val online=ui.online
    val link=input.live
    val code=input.invitation
    val list=ui.library.visible
    val entry=remember{n.stack.last()}
    var confirm by remember(owner,input){mutableStateOf(false)}
    var following by remember(owner,input){mutableStateOf(false)}
    var uncertain by remember(owner,input){mutableStateOf(false)}
    val current=remember(link,list,owner) {
        if(link==null)emptyList() else list.filter{it.user==owner && it.inLog && link.matches(it)}
    }
    val directory=remember(ui.library.cloud.carriers,ui.library.cloud.metros,ui.library.cloud.airportIds,n.repo.index){
        SearchCatalog(ui.library.cloud,n.repo.index)
    }
    val searches=remember(directory,input){
        input.codes.mapNotNull{directory.detect(it)}.distinct()
    }
    val cached=remember(directory,list,searches,input.date,current) {
        list.filter{f->f !in current && f.inLog && (input.date==null || f.travelDate==input.date) &&
            searches.any{term->directory.matches(term,f)}
        }.sortedByDescending{it.originalStart}.take(8)
    }
    PageColumn("Shared with you"){
        Row(Modifier.fillMaxWidth().padding(top=7.dp),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(14.dp)){
            Box(Modifier.size(50.dp).background(tint.copy(.15f),CircleShape),contentAlignment=Alignment.Center){
                Icon(if(code!=null)Icons.Rounded.PersonAdd else Icons.Rounded.FlightTakeoff,null,
                    Modifier.size(26.dp),tint=tint)
            }
            Column(Modifier.weight(1f)){
                Text(when{
                    code!=null->"Flighty invitation"
                    link!=null->"Live flight link"
                    searches.isEmpty()->"Find a flight"
                    searches.size==1->"Check the departure"
                    else->"Choose a flight"
                },fontSize=22.sp,lineHeight=25.sp,fontWeight=FontWeight.SemiBold,letterSpacing=(-.5).sp)
                if(!online)Text("Offline",color=amber,fontWeight=FontWeight.Medium,fontSize=14.sp)
            }
        }
        if(code!=null){
            SheetCard{
                Line(Icons.Rounded.GroupAdd,"Review invitation","Check who sent it before sharing flights"){
                    n.go(Page.ReceivedInvitation(code))
                }
            }
        }
        if(current.isNotEmpty() || cached.isNotEmpty()){
            SectionTitle("In your library")
            SheetCard{
                for((i,f)in (current+cached).distinctBy{it.key}.withIndex()) {
                    if(i!=0)HorizontalDivider(color=divider)
                    Line(Icons.Rounded.Flight,f.code+"    "+f.from.code+" → "+f.destination.code,
                        f.from.format(f.originalStart,"EEE, MMM d, yyyy")+
                            if(f.mine)"  ·  My Flights" else "  ·  Friends"){n.detail(f)}
                }
            }
        }
        if(searches.isNotEmpty()){
            SectionTitle("Flight search")
            val day=input.date
            SheetCard{
                for((i,term)in searches.withIndex()){
                    if(i>0)HorizontalDivider(color=divider)
                    val label=when(term){
                        is Lookup.Number->"${term.carrier} ${term.digits}"
                        is Lookup.Route->"${term.from} → ${term.to}"
                    }
                    val date=day?.format(DateTimeFormatter.ofPattern("EEE, MMM d, yyyy",Locale.US))
                    Line(Icons.Rounded.Search,label,date?:"Choose departure date"){
                        val number=when(term){
                            is Lookup.Number->term.carrier+term.digits
                            is Lookup.Route->term.asText()
                        }
                        val route=term as? Lookup.Route
                        n.go(Page.CalendarSearch(number,day?.toString().orEmpty(),link!=null || n.tab==Section.FRIENDS,
                            fromCity=route?.fromCity==true,toCity=route?.toCity==true))
                    }
                }
            }
            if(day!=null)Label("Check the date at the departure airport. You can change it in search.")
        }
        if(link!=null) {
            SheetCard {
                Line(Icons.AutoMirrored.Rounded.OpenInNew,"View on Flighty",Uri.parse(link.url).host.orEmpty()){
                    runCatching{ctx.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(link.url)))}
                        .onFailure{n.message("Couldn’t open a browser.")}
                }
            }
            if(current.isEmpty()){
                if(connected) {
                    Label("A link can contain several flights. Open it on Flighty to check the list before following.")
                    if(uncertain){
                        Label("Follow unconfirmed. Refresh your Friends list before trying again.",color=amber)
                        Action("Check Friends",icon=Icons.Rounded.Refresh){
                            n.home(Section.FRIENDS)
                            n.run{n.repo.refresh(manual=true)}
                        }
                    }else Action(if(following)"Following…" else "Follow shared flights",
                        enabled=!following && online,icon=Icons.Rounded.PersonAdd){confirm=true}
                }else Label("Connect your Flighty account to follow this link in Friends.")
            }
        }
        if(link==null && code==null && searches.isEmpty())
            Label("No flight found. Share a flight number like AA 100, two airport codes, or a Flighty link.")
        if(searches.isEmpty() || link!=null)SheetCard {
            Line(Icons.Rounded.Search,"Search by number or route"){n.go(Page.Search)}
        }
    }
    if(confirm && link!=null && connected)AlertDialog(onDismissRequest={confirm=false},
        title={Text("Follow all flights on this link?")},
        text={Text("Flighty will add the shared flights to Friends. This may be more than one flight. It won’t share your trips with anyone.")},
        confirmButton={TextButton(enabled=online && !following,onClick={
            confirm=false;following=true
            n.run{
                try{
                    n.repo.followShared(owner,link)
                    if(n.stack.last()==entry)n.home(Section.FRIENDS)
                    n.message("Shared flights are in Friends")
                }catch(e:AccessProblem) {
                    if(e.reason==AccessProblem.Reason.UNVERIFIED)uncertain=true
                    throw e
                }finally{following=false}
            }
        }){Text("Follow")}},
        dismissButton={TextButton({confirm=false}){Text("Cancel")}})
}
