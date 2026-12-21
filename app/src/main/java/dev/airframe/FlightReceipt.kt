package dev.airframe

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

/** Keep a key, never a snapshot of a ticket or of a provisional membership. */
internal data class FlightReceipt(val key:String, val mine:Boolean, val moved:Boolean) : SnackbarVisuals {
    val prefix get()=if(moved)"Moved to " else "Added to "
    override val message get()=prefix + mine.flightListTitle
    override val actionLabel get()="Flight options"
    override val withDismissAction=false
    // The timeout pauses while the menu or the removal confirmation is open.
    override val duration=SnackbarDuration.Indefinite

    fun resolve(library:Library):Flight? = library.visible.firstOrNull{
        it.key==key && it.mine==mine && it.user==library.cloud.accountId
    }
}

/** Keep the options in the same Android window as the pill. A transient
 * overlay intercepts outside taps without sending them to the itinerary. */
@Composable
internal fun BoxScope.ReceiptBarrier() {
    val n=nav
    val open=n.receiptOptions!=null && n.receiptOptions===n.snackbar.currentSnackbarData
    if(open)Box(Modifier.matchParentSize()
        .background(Color.Black.copy(alpha=if(night).25f else .12f))
        .clickable(interactionSource=null,indication=null,onClickLabel="Dismiss flight options"){
            n.receiptOptions=null
        }.semantics{contentDescription="Dismiss flight options"})
}

@OptIn(ExperimentalAnimationApi::class)
@Composable
internal fun ReceiptPill(receipt:FlightReceipt,notice:SnackbarData) {
    val n=nav
    val ui=state
    val flight=remember(ui.library,receipt){receipt.resolve(ui.library)}
    val menu=n.receiptOptions===notice
    val close={if(n.receiptOptions===notice)n.receiptOptions=null}
    DisposableEffect(notice) { onDispose {close()} }
    // The review belongs to the pill, even while a slow add is pending.
    // Freeze the reviewed record so a later replacement cannot be removed.
    var review by remember(notice){mutableStateOf<RemovalReview?>(null)}
    val source=remember(notice){MutableInteractionSource()}
    val pressed by source.collectIsPressedAsState()
    val timeout=LocalAccessibilityManager.current?.calculateRecommendedTimeoutMillis(
        4_000,containsIcons=true,containsText=true,containsControls=true)?:4_000
    val visible=flight!=null && ui.connected && n.page==Page.Home
    LaunchedEffect(visible,menu,pressed,notice,timeout) {
        if(visible && (menu || pressed))return@LaunchedEffect
        if(visible) delay(timeout)
        else if(n.page==Page.Home && ui.connected){
            // Navigation can publish the new receipt one frame before the
            // activity collects the journal revision. Only the repository can
            // confirm removal. Rendering the matching row cancels this wait
            // and starts the normal lifetime from the first visible frame.
            n.repo.ui.first{!it.connected || receipt.resolve(it.library)==null}
        }
        notice.dismiss()
    }
    if(!visible)return
    BackHandler(menu){close()}
    Column(horizontalAlignment=Alignment.CenterHorizontally) {
        val pivot=TransformOrigin(.5f,1f)
        AnimatedVisibility(menu,modifier=Modifier.weight(1f,fill=false),
            enter=scaleIn(tween(168),initialScale=.84f,transformOrigin=pivot)+fadeIn(tween(96)),
            exit=scaleOut(tween(105),targetScale=.92f,transformOrigin=pivot)+fadeOut(tween(82))){
            val shape=RoundedCornerShape(21.dp)
            Column(Modifier.padding(bottom=9.dp).width(246.dp).shadow(12.dp,shape)
                .clip(shape).background(paper).border(1.dp,divider,shape).verticalScroll(rememberScrollState())
                .padding(vertical=5.dp).semantics{paneTitle="Flight options"}){
                val confirm=updateTransition(review,label="Review flight removal")
                confirm.Crossfade(animationSpec=tween(146)) { target->
                    if(target==null)FlightActionItems(flight,close,true,true,{
                        if(n.receiptOptions===notice)review=RemovalReview.from(flight,ui.library)
                    },true,null)
                    else ReceiptRemoval(target.trip,close,confirm.currentState==target && !confirm.isRunning){
                        if(n.receiptOptions===notice && review===target && confirm.currentState==target) {
                            close()
                            n.run {n.repo.confirmRemoval(target)}
                        }
                    }
                }
            }
        }
        Row(Modifier.testTag("flight-receipt")
            .shadow(if(night)0.dp else 5.dp,CircleShape)
            .background(if(night)Color(0xff2a2a2e) else paper,CircleShape)
            .clip(CircleShape)
            .clickable(interactionSource=source,indication=RowPress,
                role=Role.Button,onClickLabel="Flight options"){
                if(menu)close() else if(n.snackbar.currentSnackbarData===notice) {
                    review=null
                    n.receiptOptions=notice
                }
            }
            .semantics{liveRegion=LiveRegionMode.Polite}
            .heightIn(min=48.dp).padding(start=19.dp,end=14.dp,top=10.dp,bottom=10.dp),
            verticalAlignment=Alignment.CenterVertically) {
            BasicText(buildAnnotatedString {
                withStyle(SpanStyle(color=secondary,fontWeight=FontWeight.Medium)) {append(receipt.prefix)}
                withStyle(SpanStyle(color=ink,fontWeight=FontWeight.SemiBold)) {append(receipt.mine.flightListTitle)}
            },modifier=Modifier.weight(1f,fill=false),style=LocalTextStyle.current.copy(fontSize=16.sp,lineHeight=20.sp),
                autoSize=TextAutoSize.StepBased(14.sp,16.sp,.5.sp),maxLines=2)
            Spacer(Modifier.width(4.dp))
            Icon(if(menu)Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,null,Modifier.size(23.dp))
        }
    }
}

@Composable
internal fun FlightActions(f:Flight,opened:Boolean,dismiss:()->Unit,own:Boolean,canDelete:Boolean,
                           remove:()->Unit,archive:(()->Unit)?=null) {
    DropdownMenu(opened,dismiss,shape=RoundedCornerShape(21.dp),containerColor=paper) {
        FlightActionItems(f,dismiss,own,canDelete,remove,false,archive)
    }
}

@Composable
private fun FlightActionItems(f:Flight,dismiss:()->Unit,own:Boolean,canDelete:Boolean,
                              remove:()->Unit,inReceipt:Boolean,archive:(()->Unit)?) {
    val n=nav
    val ui=state
    Column {
        DropdownMenuItem({Text("Flight details")},{dismiss();n.detail(f)},
            trailingIcon={Icon(Icons.Rounded.Info,null)})
        DropdownMenuItem({Text("Open route map")},{dismiss();n.go(Page.MapView(listOf(f)))},
            trailingIcon={Icon(Icons.Rounded.Public,null)})
        if(own && !f.manual)
            DropdownMenuItem({Text(if(f.mine)"Move to Friends" else "Move to My Flights")},{
                dismiss()
                val section=n.tab
                n.run {
                    if(inReceipt)n.movingFrom=section
                    try {
                        n.repo.enqueue(FlightEdit(ui.library.cloud.accountId,f,
                            if(f.mine) ChangeKind.FOLLOWING else ChangeKind.MINE))
                        if(inReceipt && n.tab==section && n.page==Page.Home)
                            n.repo.ui.value.library.visible.firstOrNull{it.key==f.key && it.mine!=f.mine}
                                ?.let{n.revealAdded(it,moved=true)}
                    } finally {
                        if(inReceipt)n.movingFrom=null
                    }
                }
            },trailingIcon={Icon(if(f.mine)Icons.Rounded.PeopleAlt else Icons.Rounded.Person,null)})
        if(archive!=null)
            DropdownMenuItem({Text("Archive flight")},archive,trailingIcon={Icon(Icons.Rounded.Archive,null)})
        if(canDelete) {
            HorizontalDivider(color=divider)
            DropdownMenuItem({Text("Remove flight",color=red)},{if(!inReceipt)dismiss();remove()},
                trailingIcon={Icon(Icons.Rounded.DeleteOutline,null,tint=red)})
        }
    }
}

@Composable
private fun ReceiptRemoval(f:Flight,cancel:()->Unit,ready:Boolean,remove:()->Unit) {
    Column(Modifier.fillMaxWidth().semantics{paneTitle="Confirm removal"}.padding(top=10.dp),
        horizontalAlignment=Alignment.CenterHorizontally) {
        Text("Remove ${f.code}?",fontWeight=FontWeight.SemiBold,fontSize=17.sp,
            lineHeight=21.sp,modifier=Modifier.padding(horizontal=13.dp))
        Text("${f.from.code} → ${f.to.code} · ${f.travelDate}",color=secondary,
            fontSize=14.sp,lineHeight=18.sp,modifier=Modifier.padding(top=3.dp))
        Text("Removes this flight from Flighty on all your devices. Your booking stays intact.",
            color=secondary,fontSize=14.sp,lineHeight=18.sp,
            textAlign=androidx.compose.ui.text.style.TextAlign.Center,
            modifier=Modifier.padding(horizontal=15.dp,vertical=12.dp))
        HorizontalDivider(color=divider)
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            TextButton(cancel,Modifier.weight(1f).heightIn(min=48.dp)) {
                Text("Cancel",fontWeight=FontWeight.SemiBold)
            }
            Box(Modifier.width(1.dp).height(30.dp).background(divider))
            TextButton(remove,Modifier.weight(1f).heightIn(min=48.dp),enabled=ready) {
                Text("Remove",color=red.copy(alpha=if(ready)1f else .46f),fontWeight=FontWeight.SemiBold)
            }
        }
    }
}

@Composable
internal fun RemoveConfirmation(f:Flight,own:Boolean,dismiss:()->Unit) {
    val n=nav
    val account=state.library.cloud.accountId
    AlertDialog(
        onDismissRequest=dismiss,
        title={ Text("Remove ${f.code}?") },
        text={ Text("${f.from.code} → ${f.to.code} · ${f.travelDate}\n\n"+
            if(own) "This removes the record from Flighty on all your devices. Your reservation stays intact."
            else "This removes the local entry from this phone.") },
        confirmButton={TextButton({dismiss();n.run {
            if(own) n.repo.enqueue(FlightEdit(account,f,ChangeKind.REMOVE))
            else n.repo.modify {it.drop(f.key)}
        }}){Text("Remove",color=red)}},
        dismissButton={TextButton(dismiss){Text("Cancel")}}
    )
}
