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


/** Shares are composed on screen. Opening this sheet never publishes a link. */
@Composable internal fun LiveGroupSheet(rows:List<Flight>,close:()->Unit) {
    val n=nav
    val ctx=LocalContext.current
    val s=state
    val account=s.library.cloud.accountId
    val scope=rememberCoroutineScope()
    val scheduled=rows.filter{it.user==account && !it.sharedTraveler && !it.archived && !it.random &&
        it.liveUrl()?.let(LiveFlightLink::from)!=null}
    val identity=scheduled.map{listOf(it.key,it.recordId,it.liveUrl(),it.travelDate.toString())}
    var selected by remember(account){mutableStateOf<Set<String>>(emptySet())}
    val choices=scheduled.filter{it.key in selected}
    var sending by remember{mutableStateOf(false)}
    var issue by remember{mutableStateOf("")}
    var share by remember{mutableStateOf<Pair<List<List<String?>>,String>?>(null)}
    val result=share?.takeIf{it.first==identity}?.second
    val links=choices.mapNotNull{it.liveUrl()?.let(LiveFlightLink::from)?.url}
    val text=when{
        result!=null->result
        links.size==1->links.first()
        else->null
    }
    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal=17.dp).padding(bottom=16.dp),
        verticalArrangement=Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically) {
            Text("Live Share",Modifier.weight(1f),fontSize=24.sp,fontWeight=FontWeight.Bold)
            RoundIcon(Icons.Rounded.Close,"Close live sharing",close,size=36,fill=divider)
        }
        Label("Anyone with the link can see the flight status and route for each selected flight.")
        if(scheduled.isEmpty())Text("These flights are no longer available to share.",color=amber)
        else LazyColumn(Modifier.fillMaxWidth().weight(1f,fill=false).clip(RoundedCornerShape(17.dp)).background(paper)) {
            itemsIndexed(scheduled,key={_,f->f.key}){i,f->
                if(i>0)Rule(51)
                val on=f.key in selected
                Row(Modifier.fillMaxWidth().testTag("share-leg-"+f.id)
                    .clickable(enabled=!sending,role=androidx.compose.ui.semantics.Role.Checkbox){
                        selected=if(on)selected-f.key else selected+f.key
                        share=null
                        issue=""
                    }.semantics{stateDescription=if(on)"Selected" else "Not selected"}
                    .padding(start=14.dp,end=11.dp,top=13.dp,bottom=13.dp),
                    verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
                    Icon(if(on)Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,null,
                        Modifier.size(23.dp),tint=if(on)tint else secondary)
                    Column(Modifier.weight(1f)){
                        Text(f.from.code+" → "+f.to.code,fontWeight=FontWeight.SemiBold,fontSize=18.sp)
                        Text(f.code+" · "+f.from.format(f.originalStart,"EEE, MMM d")+
                            if(f.dateOnly)"" else " · "+f.from.clock(f.start,prefs.clock24),
                            color=secondary,fontSize=14.sp,lineHeight=18.sp)
                    }
                }
            }
        }
        if(issue.isNotEmpty()) Text(issue,color=amber,fontSize=14.sp)
        when{
            text!=null->{
                val deliver=airportShare("Share live flight",text)
                Action(if(result!=null)"Share live link" else "Share this flight",icon=Icons.Rounded.IosShare){
                    deliver()
                    close()
                }
                TextButton({
                    val clip=android.content.ClipData.newPlainText("Flight link",text)
                    if(android.os.Build.VERSION.SDK_INT>=33)clip.description.extras=android.os.PersistableBundle().apply{
                        putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE,true)
                    }
                    ctx.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(clip)
                    close()
                    if(android.os.Build.VERSION.SDK_INT<33)n.message("Link copied")
                },Modifier.align(Alignment.CenterHorizontally)){Text("Copy link")}
            }
            else->{
                val ready=links.size>1 && links.distinct().size==choices.size
                Label(if(links.size<2)"Select the flights you want to share."
                    else if(!s.online)"You can share the individual links while offline."
                    else "Create a single link with Flighty, then choose where to share it.")
                Action(if(sending)"Creating link…" else "Create one live link",ready && s.online && !sending){
                    if(!sending){
                        sending=true
                        val selection=LiveSelection(account,choices)
                        issue=""
                        scope.launch{
                            try { share=identity to n.repo.shareFlights(selection) }
                            catch(e:CancellationException){throw e}
                            catch(e:Exception){
                                issue=when((e as? AccessProblem)?.reason){
                                    AccessProblem.Reason.SESSION->AccessProblem.Reason.SESSION.text
                                    AccessProblem.Reason.CONFLICT->"The selected flights changed. Check them again."
                                    else->"No confirmed group link. You can share the individual links."
                                }
                            }finally{sending=false}
                        }
                    }
                }
                if(ready) {
                    val separate=airportShare("Share live flights",choices.joinToString("\n\n"){
                        it.code+" · "+it.from.code+" → "+it.to.code+"\n"+it.liveUrl()
                    })
                    TextButton({separate();close()},Modifier.align(Alignment.CenterHorizontally),enabled=!sending){
                        Text("Share individual links")
                    }
                }
            }
        }
    }
}
