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


@Composable internal fun InvitationPage(supplied:String?=null){
    val n=nav
    val cloud=state.library.cloud
    val owner=cloud.accountId
    val connected=state.connected
    val online=state.online
    // Invitations are short lived. They stay out of saved state, disk and navigation arguments.
    var input by remember(owner,supplied){mutableStateOf(supplied.orEmpty())}
    var preview by remember(owner){mutableStateOf<InvitePreview?>(null)}
    var link by remember(owner){mutableStateOf<InviteLink?>(null)}
    var busy by remember {mutableStateOf(false)}
    var confirm by remember {mutableStateOf(false)}
    val entry=remember {n.stack.last()}
    fun useConnection(block:suspend ()->Unit){
        if(busy || !connected || !online)return
        busy=true
        n.run { try{block()}finally {busy=false} }
    }
    PageColumn("Add Friend"){
        Column(Modifier.fillMaxWidth().padding(top=6.dp,bottom=8.dp),
            horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(10.dp)){
            Row(Modifier.padding(vertical=12.dp),horizontalArrangement=Arrangement.spacedBy((-10).dp)){
                TravellerImage(owner,cloud.initial.ifBlank{"M"},70)
                Box(Modifier.size(70.dp).background(tint,CircleShape).border(3.dp,canvas,CircleShape),
                    contentAlignment=Alignment.Center){
                    Icon(Icons.Rounded.PersonAdd,null,Modifier.size(34.dp),tint=Color.White)
                }
            }
            Text("Fly together",fontSize=26.sp,fontWeight=FontWeight.Bold,letterSpacing=(-.6).sp)
            Text("Connect to see each other’s flights, upcoming trips and flight history.",color=secondary,
                fontSize=16.sp,lineHeight=21.sp,textAlign=TextAlign.Center,modifier=Modifier.padding(horizontal=12.dp))
        }
        if(!connected){
            SheetCard{Line(Icons.Rounded.AccountCircle,"Connect Flighty","Invitations need a connected account"){n.go(Page.Settings)}}
        }else{
            if(!online)Label("Reconnect to create or review an invitation.",color=amber)
            val created=link
            if(created==null || (created.expires?:Long.MAX_VALUE)<=now){
                Action("Create invitation",enabled=!busy && online,icon=Icons.Rounded.Link){
                    useConnection {link=n.repo.createInvitation()}
                }
                Label("Share the link only with people you trust. You choose who receives it.")
            }else{
                val share=airportShare("Invite a friend","Join me on Flighty\n"+created.url)
                Action("Share invitation",enabled=!busy,icon=Icons.Rounded.IosShare){share()}
                val line=buildList{
                    created.expires?.let{add("Expires "+Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault())
                        .format(DateTimeFormatter.ofPattern("MMM d, h:mm a",Locale.US)))}
                    created.remaining?.let{add(if(it==1)"One use left" else "$it uses left")}
                }.joinToString(" · ")
                Label(line.ifEmpty{"The link is ready. Share only with people you trust."})
            }
            SectionTitle("Have an invitation?")
            OutlinedTextField(input,{input=it.take(2048);preview=null},Modifier.fillMaxWidth().testTag("invitation"),
                singleLine=true,enabled=!busy,placeholder={Text("Paste the invitation link or code")},shape=RoundedCornerShape(16.dp))
            val received=preview
            if(received==null){
                OutlinedButton({useConnection {preview=n.repo.previewInvitation(input)}},
                    Modifier.fillMaxWidth().heightIn(min=51.dp),enabled=!busy && online && invitationCode(input)!=null){
                    Text("Review invitation")
                }
                if(input.isNotBlank() && invitationCode(input)==null)Label("Use a Flighty invitation link or an invitation code.")
            }else{
                val issue=received.issue(now,owner)
                val known=cloud.friends.firstOrNull{it.id==received.personId}
                when{
                    issue!=null->Label(issue,color=red)
                    known!=null->SheetCard{Line(Icons.Rounded.People,known.name,"Already connected"){n.go(Page.People(known.id))}}
                    else -> SheetCard{
                        Line(Icons.Rounded.Person,received.name,"Invited you to connect")
                        Box(Modifier.padding(12.dp)){
                            Action("Accept invitation",enabled=!busy && online){confirm=true}
                        }
                    }
                }
            }
            if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        SectionTitle("Follow a single flight")
        SheetCard{Line(Icons.Rounded.Search,"Find a flight","Follow a trip without sharing your own flights"){
            n.home(Section.FRIENDS);n.go(Page.Search)
        }}
    }
    if(confirm)preview?.let {invitation->
        AlertDialog(onDismissRequest={confirm=false},
            title={Text("Connect with ${invitation.name}?")},
            text={Text("You’ll be able to see each other’s flights and flight history. You can change access in Manage Friends.")},
            confirmButton={TextButton({
                confirm=false
                useConnection {
                    n.repo.acceptInvitation(owner,invitation)
                    if(n.stack.last()==entry){n.back();n.go(Page.People(invitation.personId))}
                }
            }){Text("Connect")}},dismissButton={TextButton({confirm=false}){Text("Cancel")}})
    }
}
