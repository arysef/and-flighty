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


import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PersistableBundle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.window.SecureFlagPolicy

private fun Airport.windowTime(stamp:Long,clock24:Boolean) =
    format(stamp,"EEE, MMM d")+" · "+clock(stamp,clock24)+" "+format(stamp,"z")

@Composable internal fun CheckInEntry(f:Flight,window:CheckInWindow,show:()->Unit){
    val time=window.highlight
    val caption=when{
        time!=null->f.from.windowTime(time,prefs.clock24)
        f.operatingCode.isNotBlank() && f.operatingCarrier!=f.carrier->"Operated as "+f.operatingCode
        else->f.airlineName
    }
    Line(Icons.AutoMirrored.Rounded.AirplaneTicket,window.state.label,caption,click=show)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun CheckInSheet(f:Flight,close:()->Unit) {
    val ctx=LocalContext.current
    val n=nav
    val window=f.checkInWindow(now)
    val code=if(window!=null)f.ticket.booking.trim() else ""
    val airlines=state.library.cloud.carriers
    val current=state
    val targets=remember(f,airlines){n.repo.checkIn.targets(f,airlines)}
    var copied by remember(code){mutableStateOf(false)}
    var failed by remember(f.key){mutableStateOf("")}
    val online=state.online
    val sample=prefs.sample
    val sheet=rememberModalBottomSheetState(skipPartiallyExpanded=true)
    val screen=if(code.isNotEmpty() && !sample)SecureFlagPolicy.SecureOn else SecureFlagPolicy.Inherit
    AppBottomSheet(close,Modifier.statusBarsPadding(),sheetState=sheet,containerColor=canvas,
        properties=ModalBottomSheetProperties(securePolicy=screen)){
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(start=17.dp,end=17.dp,bottom=21.dp),verticalArrangement=Arrangement.spacedBy(13.dp)) {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                CarrierBadge(f.carrier,29)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("Airline check-in",fontSize=24.sp,fontWeight=FontWeight.Bold,
                        lineHeight=28.sp,letterSpacing=(-.5).sp)
                    Text(f.code+"  ·  "+f.from.code+" → "+f.to.code,color=secondary,
                        fontWeight=FontWeight.Medium,fontSize=15.sp)
                }
                IconButton(close){Icon(Icons.Rounded.Close,"Close check-in")}
            }
            if(window==null) {
                Label("Check-in details are no longer available. Check the latest status with the airline.")
                return@Column
            }
            if(sample)Label("Sample flight",color=amber)
            if(!online || current.issue!=null)
                Label("Showing saved information. Confirm times with the airline.",color=amber)
            val open=window.open
            val end=window.close
            SheetCard {
                Column(Modifier.fillMaxWidth().padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                    Text(f.from.windowTime(f.originalStart,prefs.clock24),fontSize=17.sp,
                        lineHeight=22.sp,fontWeight=FontWeight.SemiBold)
                    if(open!=null || end!=null) {
                        HorizontalDivider(color=divider)
                        for((event,at)in listOf("Opens" to open,"Deadline" to end)){
                            if(at==null)continue
                            val urgent=at==end && at-now<HOUR*2
                            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                                Text(event,color=secondary,fontSize=14.sp)
                                Spacer(Modifier.width(10.dp))
                                Text(f.from.windowTime(at,prefs.clock24),color=if(urgent)amber else ink,
                                    fontWeight=FontWeight.SemiBold,textAlign=TextAlign.End,fontSize=15.sp,
                                    modifier=Modifier.weight(1f))
                            }
                        }
                    }
                    if(window.state==CheckInState.ENDED)
                        Text("The listed check-in deadline has passed. Contact the airline.",color=amber)
                    else if(end==null)Label("Confirm the check-in deadline with the airline.")
                }
            }
            if(code.isNotBlank())SheetCard {
                Row(Modifier.fillMaxWidth().padding(start=15.dp,end=9.dp,top=10.dp,bottom=10.dp),
                    verticalAlignment=Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)){
                        Label("Booking code")
                        Text(code,fontSize=23.sp,fontWeight=FontWeight.SemiBold,
                            fontFamily=FontFamily.Monospace,letterSpacing=1.1.sp)
                    }
                    TextButton(onClick={
                        try{
                            val clip=ClipData.newPlainText("Booking code",code)
                            clip.description.extras=PersistableBundle().apply{
                                putBoolean("android.content.extra.IS_SENSITIVE",true)
                            }
                            ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
                            copied=true
                        }catch(_:RuntimeException){failed="Couldn’t copy the booking code."}
                    }) {
                        Icon(if(copied)Icons.Rounded.Check else Icons.Rounded.ContentCopy,null,Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if(copied)"Copied" else "Copy")
                    }
                }
            }
            if(f.operatingCarrier!=f.carrier)Label("Operated as "+f.operatingCode+". The operating airline may use a separate booking code.")
            if(targets.isNotEmpty()){
                SheetCard{
                    targets.forEachIndexed{i,site->
                        if(i>0)Rule(53)
                        Line(Icons.AutoMirrored.Rounded.OpenInNew,site.page.label+"  ·  "+site.name,site.host) {
                            val request=Intent(Intent.ACTION_VIEW,Uri.parse(site.address)).addCategory(Intent.CATEGORY_BROWSABLE)
                            try{ctx.startActivity(request)}catch(_:RuntimeException){failed="Couldn’t open the airline website."}
                        }
                    }
                }
                Label("The airline link doesn’t include your booking code.")
            }else Label("No check-in link is listed for this airline. Use the airline’s app or the airport counter.")
            if(failed.isNotBlank())Label(failed,color=red)
        }
    }
}
