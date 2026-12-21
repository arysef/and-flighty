package dev.airframe

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.*
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.*
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import kotlin.math.*

private class FriendDrag(val id:String,initial:Float) {
    var center by mutableFloatStateOf(initial)
}

// A move changes which row occupies the first visible slot. Pin the slot
// after the new keys have committed. A request issued from the input event
// alone can be spent on the old keys by a concurrent layout or menu exit.
private class FriendListAnchor {
    var slot:Pair<Int,Int>?=null
}

private val LazyListItemInfo.mid get()=offset+size*.5f

internal data class FriendPanel(val account:String,val presenter:String,val edit:Boolean,val selected:String)
internal data class FriendJump(val account:String,val id:String)

internal class FriendChooser {
    var request by mutableStateOf<FriendPanel?>(null)
    var result by mutableStateOf<FriendJump?>(null)
}

/** Keep the scrim, keyboard and draggable list on the same surface as
 * Friends. A restored selection must still be accessible on this account. */
@Composable internal fun FriendChooserHost() {
    val n=nav
    val chooser=n.chooser
    val pending=chooser.request
    var last by remember{mutableStateOf(pending)}
    if(pending==null && last==null)return
    val account=state.library.cloud.accountId
    val shown=pending?:last?:return
    if(shown.account!=account || shown.presenter!=n.stack.last().id ||
        n.page==Page.Home && n.tab!=Section.FRIENDS) {
        SideEffect{chooser.request=null;chooser.result=null;last=null}
        return
    }
    if(pending!=null && pending!==last)SideEffect{last=pending}
    val active=pending!=null
    val transition=remember{MutableTransitionState(false)}
    transition.targetState=active
    val motion=rememberTransition(transition,label="Friend picker")
    val slide=motion.animateFloat(transitionSpec={
        if(targetState)tween(309,easing=CubicBezierEasing(.19f,.84f,.22f,1f))
        else tween(242,easing=FastOutSlowInEasing)
    },label="Pick friend"){if(it)1f else 0f}
    if(!active && transition.isIdle){
        SideEffect{last=null}
        return
    }
    val scope=rememberCoroutineScope()
    val density=LocalDensity.current.density
    val height=LocalWindowInfo.current.containerSize.height
    val focus=LocalFocusManager.current
    val keyboard=LocalSoftwareKeyboardController.current
    val close:()->Unit=remember(chooser,shown,focus,keyboard) {{
        if(chooser.request==shown){
            focus.clearFocus()
            keyboard?.hide()
            chooser.request=null
        }
    }}
    val pull=remember(height,density,close){SearchPull(scope,density,(height*.65f).coerceAtLeast(1f),close)}
    BackHandler(active,onBack=close)
    Box(Modifier.fillMaxSize().drawBehind {
        drawRect(Color.Black,alpha=.42f*slide.value*(1f-pull.fraction))
    }.clickable(interactionSource=null,indication=null,onClick=close).clearAndSetSemantics{})
    Box(Modifier.fillMaxSize(),contentAlignment=Alignment.BottomCenter){
        val semantics=if(active)Modifier.semantics {paneTitle=if(shown.edit)"Reorder Friends" else "Jump to Friend"
            dismiss{close();true}} else Modifier.clearAndSetSemantics{}
        Box(Modifier.widthIn(max=640.dp).fillMaxWidth().statusBarsPadding().padding(top=10.dp)
            .then(semantics).graphicsLayer{translationY=(size.height+2f)*(1f-slide.value)+pull.distance}
            .clip(RoundedCornerShape(topStart=29.dp,topEnd=29.dp)).background(canvas).nestedScroll(pull)
            .pointerInput(Unit){awaitPointerEventScope{while(true)awaitPointerEvent()}}
            .testTag("friend-chooser")) {
            FriendPicker(shown.edit,pull,close,shown.selected){id->
                if(active && chooser.request==shown)chooser.result=FriendJump(account,id)
            }
        }
        // After dismissal, absorb taps on the receding card until it is gone.
        if(!active)Box(Modifier.matchParentSize().pointerInput(Unit){awaitPointerEventScope{while(true)awaitPointerEvent()}})
    }
}

/** Do not freeze the set of available friends during a drag. Resolve the
 * draft against each new library and save only on explicit confirmation. */
@Composable private fun FriendPicker(
    edit:Boolean,pull:SearchPull,close:()->Unit,selected:String,choose:(String)->Unit,
) {
    val n=nav
    val library=state.library
    val account=library.cloud.accountId
    val people=remember(library){library.travelFriends().filter{it.accessible}}
    if(people.isEmpty()) {
        LaunchedEffect(Unit){close()}
        return
    }
    var sorting by rememberSaveable(account){mutableStateOf(edit)}
    var draft by rememberSaveable(account){mutableStateOf<ArrayList<String>?>(null)}
    var text by rememberSaveable(account){mutableStateOf("")}
    val all=remember(people,draft){draft?.let{people.arranged(it)}?:people}
    val shown=remember(all,sorting,text){
        val q=text.trim()
        if(sorting || q.isEmpty())all else all.filter{it.name.contains(q,true) || it.first.contains(q,true)}
    }
    val ids=remember(shown){shown.map{it.id}}
    val t=now
    val next=remember(library,t/MINUTE){
        library.friendsFlights("",false,false).asSequence().filter{it.onTripList(t) && !it.cancelled}
            .sortedBy{it.start}.distinctBy{it.user}.associateBy{it.user}
    }
    val focus=LocalFocusManager.current
    val list=rememberLazyListState()
    val anchor=remember(list){FriendListAnchor()}
    SideEffect {
        anchor.slot?.let{(index,offset)->
            anchor.slot=null
            if(sorting && ids.isNotEmpty())list.requestScrollToItem(index.coerceAtMost(ids.lastIndex),offset)
        }
    }
    val haptic=LocalHapticFeedback.current
    val scale=LocalDensity.current.density
    var drag by remember(account){mutableStateOf<FriendDrag?>(null)}
    val freshIds by rememberUpdatedState(ids)
    val currentChoose by rememberUpdatedState(choose)

    fun move(id:String,destination:Int) {
        val from=freshIds.indexOf(id)
        val order=freshIds.moveFriend(id,destination)
        if(order==freshIds || draft==order)return
        if(list.firstVisibleItemIndex in min(from,destination)..max(from,destination))
            anchor.slot=list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset
        draft=ArrayList(order)
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }

    fun shift(d:FriendDrag) {
        val entries=list.layoutInfo.visibleItemsInfo
        val item=entries.firstOrNull{it.key==d.id}?:return
        // Make room before two names completely cover each other. Leaving
        // a gap between the forward and reverse thresholds prevents bouncing
        // between positions when the finger stops on the divider.
        val target=if(d.center>=item.mid)
            entries.lastOrNull{it.index>item.index && it.mid-.405f*min(it.size,item.size)<=d.center}
            else entries.firstOrNull{it.index<item.index && it.mid+.405f*min(it.size,item.size)>=d.center}
        if(target!=null && freshIds.getOrNull(item.index)==d.id)move(d.id,target.index)
    }

    // Auto-scroll only near the top or bottom of the scrollable list.
    LaunchedEffect(drag,sorting){
        val d=drag?:return@LaunchedEffect
        var time=withFrameNanos{it}
        while(drag===d && sorting){
            val tick=withFrameNanos{it}
            val sec=((tick-time)/1e9f).coerceIn(0f,.05f)
            time=tick
            val layout=list.layoutInfo
            val margin=min(54f*scale,layout.viewportSize.height*.27f)
            val edge=d.center.coerceIn(layout.viewportStartOffset+margin,layout.viewportEndOffset-margin)
            val delta=((d.center-edge)*6f).coerceIn(-600f*scale,600f*scale)
            if(abs(delta)>1f)list.scrollBy(delta*sec)
            shift(d)
        }
    }
    LaunchedEffect(ids){if(drag?.id?.let{it !in ids}==true)drag=null}
    LaunchedEffect(sorting,text){if(drag==null && list.firstVisibleItemIndex>0)list.scrollToItem(0)}

    fun cancel(){
        if(sorting && !edit){draft=null;sorting=false} else close()
    }
    fun save(){
        val order=draft?.toList()
        if(order!=null)n.run{n.repo.modify{it.reorderFriends(account,order)}}
        close()
    }
    Column(Modifier.fillMaxWidth().navigationBarsPadding().imePadding().padding(bottom=12.dp)) {
        Box(Modifier.fillMaxWidth().height(25.dp).searchHandle(pull).testTag("friend-grab"),contentAlignment=Alignment.Center) {
            Box(Modifier.size(38.dp,5.dp).background(secondary.copy(.49f),CircleShape))
        }
        Row(Modifier.fillMaxWidth().searchHandle(pull).padding(start=15.dp,end=11.dp,bottom=8.dp),
            verticalAlignment=Alignment.CenterVertically) {
            Text(if(sorting)"Reorder Friends" else "Jump to Friend",Modifier.weight(1f),
                fontWeight=FontWeight.Bold,fontSize=23.sp,lineHeight=26.sp,
                letterSpacing=(-.63).sp,maxLines=2)
            if(sorting) {
                TextButton({save()},enabled=drag==null) {Text("Done",fontSize=16.sp,fontWeight=FontWeight.SemiBold)}
            } else if(people.size>1) {
                RoundIcon(Icons.Rounded.Reorder,"Reorder Friends",{
                    focus.clearFocus();text="";sorting=true
                },size=38,fill=divider)
                Spacer(Modifier.width(8.dp))
            }
            RoundIcon(Icons.Rounded.Close,if(sorting)"Cancel reordering" else "Close friends",::cancel,size=38,fill=divider)
        }
        if(!sorting && (all.size>6 || text.isNotEmpty())) {
            FriendQuery(text){text=it}
        } else if(sorting) {
            Label("Drag to change the order on this phone.",Modifier.padding(start=17.dp,end=16.dp,bottom=12.dp))
        }
        LazyColumn(Modifier.fillMaxWidth().weight(1f,fill=false).testTag("jump-list")
            .onSizeChanged{pull.listHeight(it.height)}.padding(horizontal=13.dp)
            .clip(RoundedCornerShape(20.dp)).background(paper),state=list) {
            itemsIndexed(shown,key={_,p->p.id}){index,p->
                val moving=drag?.takeIf{it.id==p.id}
                val placement=if(moving!=null)Modifier.zIndex(1f).graphicsLayer{
                    val viewport=list.layoutInfo
                    val row=viewport.visibleItemsInfo.firstOrNull{it.key==p.id}
                    val margin=min(size.height,viewport.viewportSize.height.toFloat())*.5f
                    translationY=if(row==null)0f else
                        moving.center.coerceIn(margin,viewport.viewportSize.height-margin)-row.mid
                } else Modifier.animateItem(fadeInSpec=null,fadeOutSpec=null,
                    placementSpec=spring(dampingRatio=.92f,stiffness=Spring.StiffnessMediumLow))
                val surface=if(moving!=null)Modifier.background(androidx.compose.ui.graphics.lerp(paper,iris,.17f))
                    else Modifier.background(paper)
                Column(Modifier.fillMaxWidth().then(placement).then(surface)) {
                    if(index>0)Rule(63)
                    Row(Modifier.fillMaxWidth().then(if(sorting)Modifier else Modifier.clickable {
                        if(n.repo.ui.value.library.let{lib->lib.cloud.accountId==account &&
                                lib.travelFriends().any{it.id==p.id && it.accessible}})currentChoose(p.id)
                        close()
                    }).heightIn(min=63.dp).padding(start=13.dp,end=8.dp,top=5.dp,bottom=5.dp),
                        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(11.dp)){
                        TravellerImage(p.id,p.first,38)
                        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(2.dp)) {
                            Text(p.name,fontWeight=FontWeight.SemiBold,fontSize=17.sp,lineHeight=20.sp,
                                maxLines=2,overflow=TextOverflow.Ellipsis)
                            val f=next[p.id]
                            if(!sorting && f!=null)Label(f.from.code+" → "+f.destination.code+"  ·  "+
                                f.from.format(f.start,"MMM d"),color=if(f.phase(t).flying)jade else secondary)
                        }
                        if(sorting) {
                            val up=index>0
                            val down=index<shown.lastIndex
                            var menu by remember{mutableStateOf(false)}
                            val steps=buildList {
                                if(index>1)add("Move to top" to 0)
                                if(up)add("Move up" to index-1)
                                if(down)add("Move down" to index+1)
                                if(index<shown.lastIndex-1)add("Move to bottom" to shown.lastIndex)
                            }
                            Box(contentAlignment=Alignment.Center) {
                                Box(Modifier.size(48.dp).clip(CircleShape).pointerInput(p.id,list) {
                                    detectDragGestures(onDragStart={
                                        val row=list.layoutInfo.visibleItemsInfo.firstOrNull{it.key==p.id}
                                        if(row!=null) {
                                            drag=FriendDrag(p.id,row.mid)
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        }
                                    },onDragEnd={drag=null},onDragCancel={drag=null}){change,delta->
                                        val d=drag
                                        if(d!=null && d.id==p.id) {
                                            change.consume()
                                            d.center=(d.center+delta.y).coerceIn(0f,list.layoutInfo.viewportSize.height.toFloat())
                                            shift(d)
                                        }
                                    }
                                }.semantics{customActions=steps.map{(label,to)->CustomAccessibilityAction(label){move(p.id,to);true}}}
                                    .clickable(interactionSource=null,indication=null,enabled=steps.isNotEmpty()){menu=true},
                                    contentAlignment=Alignment.Center) {
                                    Icon(Icons.Rounded.DragHandle,"Reorder "+p.name,Modifier.size(27.dp),tint=secondary)
                                }
                                DropdownMenu(menu,{menu=false},shape=RoundedCornerShape(17.dp)){
                                    steps.forEach{(label,to)->
                                        DropdownMenuItem({Text(label)},{menu=false;move(p.id,to)})
                                    }
                                }
                            }
                        }else if(selected==p.id) {
                            Icon(Icons.Rounded.Check,"Selected",Modifier.padding(end=7.dp),tint=iris)
                        }
                    }
                }
            }
            if(shown.isEmpty())item {
                Label("No matching friends",Modifier.padding(20.dp))
            }
        }
        if(sorting)TextButton({
            anchor.slot=0 to 0
            draft=arrayListOf()
            list.requestScrollToItem(0)
        },enabled=drag==null,modifier=Modifier.padding(start=9.dp)){
            Text("Sort alphabetically")
        }
    }
}

@Composable private fun FriendQuery(query:String,change:(String)->Unit) {
    val tone=ink
    val hint=secondary
    Row(Modifier.fillMaxWidth().padding(horizontal=14.dp).padding(bottom=12.dp)
        .background(divider,RoundedCornerShape(15.dp)).padding(horizontal=11.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(7.dp)){
        Icon(Icons.Rounded.Search,null,Modifier.size(21.dp),tint=hint)
        BasicTextField(query,change,Modifier.weight(1f).heightIn(min=46.dp).testTag("jump-query"),
            textStyle=TextStyle(color=tone,fontSize=17.sp),cursorBrush=SolidColor(iris),singleLine=true,
            decorationBox={input->
                Box(Modifier.fillMaxWidth(),contentAlignment=Alignment.CenterStart){
                    if(query.isEmpty())Text("Search friends",color=hint,fontSize=17.sp)
                    input()
                }
            })
        if(query.isNotEmpty())IconButton({change("")}){Icon(Icons.Rounded.Cancel,"Clear friends search",tint=hint)}
    }
}
